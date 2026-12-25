package com.devpulsex.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import com.devpulsex.dto.github.GithubInsightsResponse;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Reads from the GitHub API. Any failed call fails the whole fetch: returning zeros
 * instead would cache a wrong answer and hide the outage from ResilientGitHubService.
 */
@Service
public class GitHubService {

    private static final Logger log = LoggerFactory.getLogger(GitHubService.class);
    private static final String API = "https://api.github.com";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final WebClient webClient;

    public GitHubService(@Qualifier("githubWebClient") WebClient webClient) {
        this.webClient = webClient;
    }

    @Cacheable(value = "githubInsights", key = "#username")
    public GithubInsightsResponse fetchInsights(String username, String accessToken) {
        String weekAgo = LocalDate.now(ZoneOffset.UTC).minusDays(7).toString();

        JsonNode profile = get("/users/" + username, accessToken);
        JsonNode repos = get("/user/repos?per_page=100", accessToken);
        JsonNode events = get("/users/" + username + "/events?per_page=100", accessToken);
        int totalIssues = searchCount("issues", "type:issue+author:" + username, accessToken);
        int openIssues = searchCount("issues", "type:issue+author:" + username + "+state:open", accessToken);

        int stars = 0;
        for (JsonNode repo : repos) {
            stars += repo.path("stargazers_count").asInt(0);
        }

        GithubInsightsResponse insights = GithubInsightsResponse.builder()
                .username(username)
                .repoCount(repos.size())
                .totalPullRequests(searchCount("issues", "type:pr+author:" + username, accessToken))
                // Commit search, not push events: those no longer carry commit counts.
                .recentCommits(searchCount("commits", "author:" + username + "+author-date:>=" + weekAgo, accessToken))
                .totalIssues(totalIssues)
                .openIssues(openIssues)
                .closedIssues(Math.max(0, totalIssues - openIssues))
                .totalStars(stars)
                .followers(profile.path("followers").asInt(0))
                .following(profile.path("following").asInt(0))
                .publicGists(profile.path("public_gists").asInt(0))
                .recentPRs(searchCount("issues", "type:pr+author:" + username + "+created:>=" + weekAgo, accessToken))
                .recentIssues(searchCount("issues", "type:issue+author:" + username + "+created:>=" + weekAgo, accessToken))
                .mostActiveRepo(mostActiveRepo(events))
                .profileUrl("https://github.com/" + username)
                .build();
        log.info("GitHub insights fetch succeeded");
        return insights;
    }

    /** Keyed by username: a token's hashCode can collide and show one user another's repositories. */
    @Cacheable(value = "githubRepositories", key = "#username")
    public JsonNode fetchRepositories(String username, String accessToken) {
        JsonNode repos = get("/user/repos?per_page=100&sort=updated", accessToken);
        log.info("GitHub repositories fetch succeeded");
        return repos;
    }

    private String mostActiveRepo(JsonNode events) {
        Instant cutoff = Instant.now().minus(30, ChronoUnit.DAYS);
        Map<String, Integer> activity = new HashMap<>();
        for (JsonNode event : events) {
            String createdAt = event.path("created_at").asText("");
            String repo = event.path("repo").path("name").asText("");
            if (!createdAt.isEmpty() && !repo.isEmpty() && Instant.parse(createdAt).isAfter(cutoff)) {
                activity.merge(repo, 1, Integer::sum);
            }
        }
        return activity.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("");
    }

    private int searchCount(String type, String query, String accessToken) {
        JsonNode result = get("/search/" + type + "?per_page=1&q=" + query, accessToken);
        if (!result.has("total_count")) {
            throw new IllegalStateException("GitHub search response has no total_count");
        }
        return result.get("total_count").asInt();
    }

    private JsonNode get(String pathAndQuery, String accessToken) {
        JsonNode body = webClient.get()
                .uri(API + pathAndQuery)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .block(TIMEOUT);
        if (body == null) {
            throw new IllegalStateException("GitHub returned an empty response");
        }
        return body;
    }
}
