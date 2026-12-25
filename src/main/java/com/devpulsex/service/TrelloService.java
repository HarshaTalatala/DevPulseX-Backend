package com.devpulsex.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.devpulsex.dto.trello.TrelloBoardView;
import com.devpulsex.dto.trello.TrelloBoardView.CardView;
import com.devpulsex.dto.trello.TrelloBoardView.ListView;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.integration.trello.TrelloClient;
import com.devpulsex.integration.trello.TrelloTokenEncryptor;
import com.devpulsex.model.Project;
import com.devpulsex.model.User;
import com.devpulsex.repository.ProjectRepository;
import com.devpulsex.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;

/** Reads Trello with the token of the signed-in user, so everyone sees only their own boards. */
@Service
public class TrelloService {

    private static final Logger log = LoggerFactory.getLogger(TrelloService.class);

    private final TrelloClient trelloClient;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final TrelloTokenEncryptor tokenEncryptor;
    private final AuthorizationScopeService authorizationScopeService;

    public TrelloService(TrelloClient trelloClient, ProjectRepository projectRepository,
                         UserRepository userRepository, TrelloTokenEncryptor tokenEncryptor,
                         AuthorizationScopeService authorizationScopeService) {
        this.trelloClient = trelloClient;
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.tokenEncryptor = tokenEncryptor;
        this.authorizationScopeService = authorizationScopeService;
    }

    public JsonNode getUserBoards(Authentication authentication) {
        return trelloClient.getBoards(requireUserToken(authentication));
    }

    public JsonNode getBoardLists(String boardId, Authentication authentication) {
        return trelloClient.getLists(boardId, requireUserToken(authentication));
    }

    public JsonNode getListCards(String listId, Authentication authentication) {
        return trelloClient.getCards(listId, requireUserToken(authentication));
    }

    /** Open lists with their open cards, both in the order Trello shows them. */
    public TrelloBoardView getBoard(String boardId, Authentication authentication) {
        JsonNode board = trelloClient.getBoard(boardId, requireUserToken(authentication));

        Map<String, String> memberNames = new HashMap<>();
        for (JsonNode member : board.path("members")) {
            memberNames.put(member.path("id").asText(), member.path("fullName").asText(member.path("username").asText()));
        }
        Map<String, List<CardView>> cardsByList = new HashMap<>();
        for (JsonNode card : byPosition(board.path("cards"))) {
            cardsByList.computeIfAbsent(card.path("idList").asText(), key -> new ArrayList<>()).add(toCard(card, memberNames));
        }
        List<ListView> lists = byPosition(board.path("lists")).stream()
                .map(list -> new ListView(list.path("id").asText(), list.path("name").asText(),
                        cardsByList.getOrDefault(list.path("id").asText(), List.of())))
                .toList();
        return new TrelloBoardView(lists);
    }

    public TrelloBoardView getProjectBoard(Long projectId, Authentication authentication) {
        return getBoard(requireBoardId(projectId), authentication);
    }

    /** The board linked to a project the caller may access. */
    @SuppressWarnings("null")
    public String requireBoardId(Long projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
        authorizationScopeService.requireProjectAccess(project);
        if (project.getTrelloBoardId() == null || project.getTrelloBoardId().isBlank()) {
            throw new IllegalArgumentException("Link a Trello board to this project first");
        }
        return project.getTrelloBoardId();
    }

    private static List<JsonNode> byPosition(JsonNode nodes) {
        return StreamSupport.stream(nodes.spliterator(), false)
                .sorted(Comparator.comparingDouble(node -> node.path("pos").asDouble()))
                .toList();
    }

    private static CardView toCard(JsonNode card, Map<String, String> memberNames) {
        List<String> labels = new ArrayList<>();
        for (JsonNode label : card.path("labels")) {
            String name = label.path("name").asText("");
            labels.add(name.isBlank() ? label.path("color").asText("") : name);
        }
        List<String> members = new ArrayList<>();
        for (JsonNode id : card.path("idMembers")) {
            members.add(memberNames.getOrDefault(id.asText(), "Former member"));
        }
        return new CardView(card.path("id").asText(), card.path("name").asText(), card.path("desc").asText(""), labels, members);
    }

    private String requireUserToken(Authentication authentication) {
        User user = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (user.getTrelloAccessToken() == null || user.getTrelloAccessToken().isBlank()) {
            throw new IllegalArgumentException("Trello token missing. Please re-link your Trello account.");
        }
        try {
            return tokenEncryptor.decrypt(user.getTrelloAccessToken());
        } catch (RuntimeException ex) {
            log.error("Stored Trello token of user {} cannot be decrypted", user.getId());
            throw new IllegalArgumentException("Trello token cannot be read. Please re-link your Trello account.", ex);
        }
    }
}
