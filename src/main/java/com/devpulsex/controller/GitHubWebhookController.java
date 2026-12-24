package com.devpulsex.controller;

import java.io.IOException;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.devpulsex.dto.webhook.ConnectWebhookRequest;
import com.devpulsex.dto.webhook.ConnectWebhookResponse;
import com.devpulsex.service.GitHubWebhookService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@Tag(name = "GitHub webhooks", description = "Connect repositories and receive their events")
public class GitHubWebhookController {

    /** This endpoint is public, so never buffer an unlimited body. */
    private static final int MAX_BODY_BYTES = 5 * 1024 * 1024;

    private final GitHubWebhookService webhookService;

    public GitHubWebhookController(GitHubWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/api/projects/{id}/github-webhook")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @Operation(summary = "Connect a repository; returns the webhook secret once")
    public ConnectWebhookResponse connect(@PathVariable Long id, @Valid @RequestBody ConnectWebhookRequest request) {
        return webhookService.connect(id, request);
    }

    @DeleteMapping("/api/projects/{id}/github-webhook")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Disconnect the repository")
    public void disconnect(@PathVariable Long id) {
        webhookService.disconnect(id);
    }

    // The signature covers the exact bytes, so the body is read raw instead of being bound to an object.
    @PostMapping("/api/webhooks/github/{projectId}")
    @Operation(summary = "Receive a GitHub delivery, authenticated by its HMAC signature")
    public ResponseEntity<Map<String, String>> receive(
            @PathVariable Long projectId,
            @RequestHeader(value = "X-GitHub-Event", required = false) String event,
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String deliveryId,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("result", "payload too large"));
        }
        return ResponseEntity.ok(Map.of("result", webhookService.receive(projectId, event, deliveryId, signature, body)));
    }
}
