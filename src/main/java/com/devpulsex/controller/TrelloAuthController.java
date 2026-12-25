package com.devpulsex.controller;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.devpulsex.config.security.JwtUtil;
import com.devpulsex.dto.auth.AuthResponse;
import com.devpulsex.dto.trello.TrelloAuthRequest;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.User;
import com.devpulsex.repository.UserRepository;
import com.devpulsex.integration.trello.TrelloClient;
import com.devpulsex.integration.trello.TrelloTokenEncryptor;
import com.devpulsex.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Trello OAuth", description = "Link Trello account to DevPulseX user")
public class TrelloAuthController {

    private static final Logger log = LoggerFactory.getLogger(TrelloAuthController.class);

    private final UserRepository userRepository;
    private final JwtUtil jwtUtil;
    private final UserService userService;
    private final TrelloClient trelloClient;
    private final TrelloTokenEncryptor tokenEncryptor;

    public TrelloAuthController(UserRepository userRepository,
                                JwtUtil jwtUtil,
                                UserService userService,
                                TrelloClient trelloClient,
                                TrelloTokenEncryptor tokenEncryptor) {
        this.userRepository = userRepository;
        this.jwtUtil = jwtUtil;
        this.userService = userService;
        this.trelloClient = trelloClient;
        this.tokenEncryptor = tokenEncryptor;
    }

    /**
     * The state is checked in the browser that started the flow: the frontend is on another domain,
     * so a cookie set there never reaches this API.
     */
    @PostMapping("/trello/link")
    @Operation(summary = "Link Trello account to authenticated user (manual token)")
    public ResponseEntity<AuthResponse> linkTrelloAccount(@Valid @RequestBody TrelloAuthRequest request,
                                                          Authentication authentication) {
        // Also proves that the token works: a link that cannot read Trello is not stored.
        JsonNode profile = trelloClient.getMemberProfile(request.getToken());

        User user = currentUser(authentication);
        user.setTrelloId(profile.path("id").asText());
        user.setTrelloUsername(profile.path("username").asText());
        user.setTrelloAccessToken(tokenEncryptor.encrypt(request.getToken()));
        userRepository.save(user);
        log.info("Trello account linked for user {}", user.getId());

        return ResponseEntity.ok(AuthResponse.builder()
                .token(jwtUtil.generateToken(user.getEmail(), Map.of("role", user.getRole().name())))
                .user(userService.toDto(user))
                .build());
    }

    @PostMapping("/trello/unlink")
    @Operation(summary = "Unlink Trello account and revoke token")
    public ResponseEntity<Void> unlinkTrelloAccount(Authentication authentication) {
        User user = currentUser(authentication);
        if (user.getTrelloAccessToken() != null && !user.getTrelloAccessToken().isBlank()) {
            try {
                trelloClient.revokeToken(tokenEncryptor.decrypt(user.getTrelloAccessToken()));
            } catch (RuntimeException ex) {
                // The token is forgotten here either way, and expires on Trello by itself.
                log.warn("Trello token of user {} could not be revoked: {}", user.getId(), ex.getClass().getSimpleName());
            }
        }

        user.setTrelloAccessToken(null);
        user.setTrelloId(null);
        user.setTrelloUsername(null);
        userRepository.save(user);
        return ResponseEntity.noContent().build();
    }

    private User currentUser(Authentication authentication) {
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
