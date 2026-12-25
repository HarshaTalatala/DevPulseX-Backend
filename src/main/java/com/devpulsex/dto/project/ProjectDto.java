package com.devpulsex.dto.project;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectDto {
    private Long id;
    @NotBlank
    private String name;
    @NotNull
    private Long teamId;
    // Optional Trello board linkage
    private String trelloBoardId;

    // Read-only: changed through /api/projects/{id}/github-webhook
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String githubRepo;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String productionEnvironment;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Instant lastWebhookAt;
}
