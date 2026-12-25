package com.devpulsex.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.DigestUtils;

import com.devpulsex.dto.trello.TrelloBoardView;
import com.devpulsex.dto.trello.TrelloBoardView.CardView;
import com.devpulsex.dto.trello.TrelloBoardView.ListView;
import com.devpulsex.dto.trello.TrelloSyncResult;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.Project;
import com.devpulsex.model.Task;
import com.devpulsex.model.TaskStatus;
import com.devpulsex.repository.ProjectRepository;
import com.devpulsex.repository.TaskRepository;

/**
 * Copies the cards of a project's Trello board into its tasks, one way. Each task remembers its card
 * and what Trello said last time. Only what changed on Trello since then is applied, so a sync never
 * undoes work done here on a card nobody touched.
 */
@Service
public class TrelloSyncService {

    private static final Logger log = LoggerFactory.getLogger(TrelloSyncService.class);

    // Whole words: "Abandoned" is not done, and "Incomplete" is not complete.
    private static final Pattern NOT_STARTED = Pattern.compile("\\bnot\\b");
    private static final Pattern DONE = Pattern.compile("\\b(done|completed?|finished|shipped|closed)\\b");
    private static final Pattern REVIEW = Pattern.compile("\\b((in)?review|reviewing|testing|qa)\\b");
    private static final Pattern IN_PROGRESS = Pattern.compile("\\b(doing|(in)?progress|wip)\\b");
    private static final Pattern BLOCKED = Pattern.compile("\\b(block|blocked|blockers?|on hold)\\b");

    private final TrelloService trelloService;
    private final ProjectRepository projectRepository;
    private final TaskRepository taskRepository;
    private final TransactionTemplate transaction;

    public TrelloSyncService(TrelloService trelloService, ProjectRepository projectRepository,
                             TaskRepository taskRepository, TransactionTemplate transaction) {
        this.trelloService = trelloService;
        this.projectRepository = projectRepository;
        this.taskRepository = taskRepository;
        this.transaction = transaction;
    }

    public TrelloSyncResult sync(Long projectId, Authentication authentication) {
        // Trello is read before the transaction starts: a slow reply must not hold a database lock.
        TrelloBoardView board = trelloService.getProjectBoard(projectId, authentication);
        TrelloSyncResult result = transaction.execute(status -> apply(projectId, board));
        log.info("Trello sync of project {}: {}", projectId, result);
        return result;
    }

    private TrelloSyncResult apply(Long projectId, TrelloBoardView board) {
        // Two syncs at once would otherwise both create the same tasks.
        Project project = projectRepository.findByIdForUpdate(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));

        Map<String, Task> tasksByCard = new HashMap<>();
        // Tasks imported before cards were tracked have no card id; they are recognised by their text.
        Map<String, List<Task>> untracked = new HashMap<>();
        for (Task task : taskRepository.findByProject_Id(projectId)) {
            if (task.getTrelloCardId() != null) {
                tasksByCard.put(task.getTrelloCardId(), task);
            } else {
                untracked.computeIfAbsent(textKey(task.getTitle(), task.getDescription()), key -> new ArrayList<>()).add(task);
            }
        }

        int created = 0;
        int updated = 0;
        int ignored = 0;
        for (ListView list : board.lists()) {
            TaskStatus status = statusOf(list.listName());
            for (CardView card : list.cards()) {
                String title = truncate(card.name(), 255);
                String description = truncate(card.desc(), 2000);
                String text = textKey(title, description);
                Task task = tasksByCard.get(card.id());
                if (task == null) {
                    List<Task> sameText = untracked.getOrDefault(text, List.of());
                    if (sameText.isEmpty()) {
                        task = Task.builder().project(project).title(title).description(description).status(status).build();
                        created++;
                    } else {
                        task = sameText.removeFirst();
                        ignored++;
                    }
                    task.setTrelloCardId(card.id());
                } else {
                    boolean moved = task.getTrelloStatus() != status;
                    boolean edited = !text.equals(task.getTrelloText());
                    if (moved) {
                        task.setStatus(status);
                    }
                    if (edited) {
                        task.setTitle(title);
                        task.setDescription(description);
                    }
                    if (moved || edited) {
                        updated++;
                    } else {
                        ignored++;
                    }
                }
                task.setTrelloStatus(status);
                task.setTrelloText(text);
                taskRepository.save(task);
            }
        }
        return new TrelloSyncResult(created, updated, ignored);
    }

    static TaskStatus statusOf(String listName) {
        String name = listName.toLowerCase().replace('_', ' ');
        if (NOT_STARTED.matcher(name).find()) return TaskStatus.TODO;
        if (DONE.matcher(name).find()) return TaskStatus.DONE;
        if (REVIEW.matcher(name).find()) return TaskStatus.REVIEW;
        if (IN_PROGRESS.matcher(name).find()) return TaskStatus.IN_PROGRESS;
        if (BLOCKED.matcher(name).find()) return TaskStatus.BLOCKED;
        return TaskStatus.TODO;
    }

    /** Trello allows longer text than the task columns. Never cuts an emoji in half. */
    static String truncate(String text, int max) {
        if (text.length() <= max) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }

    private static String textKey(String title, String description) {
        String text = title.trim() + "\n" + (description == null ? "" : description.trim());
        return DigestUtils.md5DigestAsHex(text.toLowerCase().getBytes(StandardCharsets.UTF_8));
    }
}
