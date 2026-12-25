package com.devpulsex.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.devpulsex.dto.trello.TrelloSyncResult;
import com.devpulsex.service.TrelloSyncService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/trello")
@Tag(name = "Trello Sync", description = "Sync Trello cards to DevPulseX tasks")
public class TrelloSyncController {

    private final TrelloSyncService trelloSyncService;

    public TrelloSyncController(TrelloSyncService trelloSyncService) {
        this.trelloSyncService = trelloSyncService;
    }

    @PostMapping("/project/{projectId}/sync-tasks")
    @PreAuthorize("hasRole('ADMIN') or hasRole('MANAGER')")
    @Operation(summary = "Sync Trello cards into DevPulseX tasks (admin/manager only)")
    public TrelloSyncResult syncTasks(@PathVariable Long projectId, Authentication authentication) {
        return trelloSyncService.sync(projectId, authentication);
    }
}
