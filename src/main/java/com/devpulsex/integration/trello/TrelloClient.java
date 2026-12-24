package com.devpulsex.integration.trello;

import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Low-level Trello API client with simple rate limit handling.
 */
@Component
public class TrelloClient {

    private static final Logger log = LoggerFactory.getLogger(TrelloClient.class);

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    @Value("${trello.api.base-url}")
    private String baseUrl;
    @Value("${trello.api.key}")
    private String apiKey;

    @Value("${trello.rate.limit.requests}")
    private int softLimitRequests;
    @Value("${trello.rate.limit.window-seconds}")
    private int softLimitWindowSeconds;

    private int windowCount = 0;
    private Instant windowStart = Instant.now();

    public TrelloClient() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(5_000);
        requestFactory.setReadTimeout(15_000);
        this.restTemplate = new RestTemplate(requestFactory);
        this.objectMapper = new ObjectMapper();
    }

    public JsonNode getBoards(String token) { return performGetJson("/members/me/boards", token); }
    public JsonNode getLists(String boardId, String token) { return performGetJson("/boards/" + requireId(boardId) + "/lists", token); }
    public JsonNode getCards(String listId, String token) { return performGetJson("/lists/" + requireId(listId) + "/cards", token); }

    public JsonNode getMemberProfile(String token) { return performGetJson("/members/me", token); }

    @SuppressWarnings("null")
    public void revokeToken(String token) {
        applySoftWindowLimit();
        String url = buildUrl("/tokens/" + token, token);
        HttpHeaders headers = new HttpHeaders();
        HttpEntity<Void> entity = new HttpEntity<>(headers);
        try {
            restTemplate.exchange(url, HttpMethod.DELETE, entity, String.class);
        } catch (RestClientException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("404")) {
                return; // Already revoked or invalid
            }
            throw ex;
        }
    }

    /** Ids go into the URL path, so anything but a plain Trello id is refused. */
    private static String requireId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("Invalid Trello id");
        }
        return id;
    }

    private void sleepForRetry(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private void applySoftWindowLimit() {
        long sleepMs = calculateSleepTime();
        if (sleepMs > 0) {
            log.info("Trello API rate limit pause");
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private synchronized long calculateSleepTime() {
        Instant now = Instant.now();
        if (windowStart.plusSeconds(softLimitWindowSeconds).isBefore(now)) {
            windowStart = now;
            windowCount = 0;
        }
        windowCount++;
        if (windowCount >= softLimitRequests) {
            long sleepMs = Duration.between(now, windowStart.plusSeconds(softLimitWindowSeconds)).toMillis();
            windowStart = Instant.now();
            windowCount = 0;
            return sleepMs;
        }
        return 0;
    }

    @SuppressWarnings("null")
    private JsonNode performGetJson(String path, String token) {
        applySoftWindowLimit();
        String url = buildUrl(path, token);

        HttpHeaders headers = new HttpHeaders();
        HttpEntity<Void> entity = new HttpEntity<>(headers);
        int attempt = 0;
        while (attempt < 3) {
            attempt++;
            try {
                ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                handleRateLimitHeaders(response.getHeaders());
                return objectMapper.readTree(response.getBody());
            } catch (RestClientException ex) {
                String errorMsg = ex.getMessage() != null ? ex.getMessage() : "Unknown error";
                log.error("Trello API request failed");
                
                if (errorMsg.contains("429") && attempt < 3) {
                    log.warn("Trello API rate limited");
                    sleepForRetry(1500L * attempt);
                    continue;
                }
                
                // For 401/403, don't retry - token is likely invalid
                if (errorMsg.contains("401") || errorMsg.contains("403")) {
                    log.error("Trello API authentication failed");
                    throw new RestClientException("Trello authentication failed. Please re-link your account.", ex);
                }
                
                throw ex;
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                log.error("Trello API response parsing failed");
                throw new RestClientException("Failed to parse Trello response", e);
            }
        }
        throw new RestClientException("Trello API request failed");
    }

    private String buildUrl(String path, String token) {
        return UriComponentsBuilder.fromUriString(baseUrl + path)
                .queryParam("key", apiKey)
                .queryParam("token", token)
                .build().toUriString();
    }

    private void handleRateLimitHeaders(HttpHeaders headers) {
        String remaining = headers.getFirst("x-ratelimit-remaining");
        String reset = headers.getFirst("x-ratelimit-reset");
        if (remaining != null && reset != null) {
            try {
                int rem = Integer.parseInt(remaining);
                long resetEpoch = Long.parseLong(reset);
                if (rem <= 0) {
                    long sleepMs = (resetEpoch * 1000L) - System.currentTimeMillis();
                    if (sleepMs > 0) {
                        log.info("Trello hard limit reached. Sleeping {} ms until reset.", sleepMs);
                        try { Thread.sleep(sleepMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    }
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed headers
            }
        }
    }
}
