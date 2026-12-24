package com.devpulsex.service;

import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import com.devpulsex.config.CacheConfig;
import com.devpulsex.dto.github.GithubInsightsResponse;
import com.devpulsex.exception.GitHubNotLinkedException;
import com.devpulsex.exception.GitHubUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Serves GitHub data through outages and rate limits.
 *
 * GitHubService caches fresh results for five minutes. Each success is also kept here
 * for a day, so a later failure returns the last good result, marked as stale.
 * With no earlier result the request fails: we never report made-up zeros.
 */
@Service
public class ResilientGitHubService {

    private static final Logger log = LoggerFactory.getLogger(ResilientGitHubService.class);

    /** A result, and whether it is an older one served because GitHub is unavailable. */
    public record Result<T>(T data, boolean stale) {}

    private final GitHubService gitHubService;
    private final Cache lastGood;

    public ResilientGitHubService(GitHubService gitHubService, CacheManager cacheManager) {
        this.gitHubService = gitHubService;
        this.lastGood = cacheManager.getCache(CacheConfig.GITHUB_LAST_GOOD);
    }

    public Result<GithubInsightsResponse> fetchInsightsWithFallback(String username, String accessToken) {
        return withFallback("insights:" + username, GithubInsightsResponse.class,
                () -> gitHubService.fetchInsights(username, accessToken));
    }

    public Result<JsonNode> fetchRepositoriesWithFallback(String username, String accessToken) {
        return withFallback("repositories:" + username, JsonNode.class,
                () -> gitHubService.fetchRepositories(username, accessToken));
    }

    private <T> Result<T> withFallback(String key, Class<T> type, Supplier<T> fetch) {
        try {
            T fresh = fetch.get();
            lastGood.put(key, fresh);
            return new Result<>(fresh, false);
        } catch (WebClientResponseException.Unauthorized e) {
            // The user revoked access, so showing older data would be wrong too.
            lastGood.evict(key);
            log.warn("GitHub rejected the stored token");
            throw new GitHubNotLinkedException();
        } catch (RuntimeException e) {
            T previous = lastGood.get(key, type);
            log.warn("GitHub fetch failed ({}), {}", e.getClass().getSimpleName(),
                    previous != null ? "serving last good result" : "no earlier result to serve");
            if (previous == null) {
                throw new GitHubUnavailableException(e);
            }
            return new Result<>(previous, true);
        }
    }
}
