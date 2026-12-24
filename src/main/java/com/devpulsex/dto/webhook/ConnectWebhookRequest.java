package com.devpulsex.dto.webhook;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ConnectWebhookRequest(
        @NotBlank
        @Size(max = 200)
        @Pattern(regexp = "[A-Za-z0-9-]+/[A-Za-z0-9._-]+", message = "must look like owner/name")
        String repo,
        /** Optional. By default any environment whose name starts with "prod" counts. */
        @Size(max = 255)
        String productionEnvironment) {}
