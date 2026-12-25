package com.devpulsex.dto.webhook;

import java.util.List;

/** What the user pastes into the repository's webhook settings. The secret is never returned again. */
public record ConnectWebhookResponse(String repo, String path, String secret, List<String> events) {}
