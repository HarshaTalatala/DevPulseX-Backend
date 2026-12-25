package com.devpulsex.controller;

import java.util.concurrent.TimeUnit;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.devpulsex.dto.github.GithubInsightsResponse;
import com.devpulsex.exception.GitHubNotLinkedException;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.integration.oauth.OAuthTokenEncryptor;
import com.devpulsex.model.User;
import com.devpulsex.repository.UserRepository;
import com.devpulsex.service.ResilientGitHubService;
import com.fasterxml.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/github")
@Tag(name = "GitHub Analytics", description = "Developer productivity metrics from GitHub")
@SecurityRequirement(name = "Bearer Authentication")
public class GitHubAnalyticsController {

    private final ResilientGitHubService resilientGitHubService;
    private final UserRepository userRepository;
    private final OAuthTokenEncryptor tokenEncryptor;

    public GitHubAnalyticsController(ResilientGitHubService resilientGitHubService,
                                     UserRepository userRepository,
                                     OAuthTokenEncryptor tokenEncryptor) {
        this.resilientGitHubService = resilientGitHubService;
        this.userRepository = userRepository;
        this.tokenEncryptor = tokenEncryptor;
    }

    @GetMapping("/insights")
    @Operation(summary = "Get GitHub analytics for authenticated user", 
               description = "Fetches developer productivity metrics including repos, commits, and PRs")
    public ResponseEntity<GithubInsightsResponse> getInsights(Authentication authentication) {
        User user = requireLinkedUser(authentication);
        var result = resilientGitHubService.fetchInsightsWithFallback(user.getGithubUsername(), githubToken(user));

        // Copy: the cached object is shared between requests.
        GithubInsightsResponse insights = result.data().toBuilder()
                .avatarUrl(user.getGithubAvatarUrl())
                .stale(result.stale())
                .build();
        return respond(insights, result.stale(), 5);
    }

    @GetMapping("/repositories")
    @Operation(summary = "Get GitHub repositories for authenticated user", 
               description = "Fetches all repositories from the authenticated user's GitHub account")
    public ResponseEntity<JsonNode> getRepositories(Authentication authentication) {
        User user = requireLinkedUser(authentication);
        var result = resilientGitHubService.fetchRepositoriesWithFallback(user.getGithubUsername(), githubToken(user));
        return respond(result.data(), result.stale(), 10);
    }

    private User requireLinkedUser(Authentication authentication) {
        User user = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (user.getGithubUsername() == null || user.getGithubUsername().isBlank()) {
            throw new GitHubNotLinkedException();
        }
        return user;
    }

    private String githubToken(User user) {
        String token = tokenEncryptor.decryptLenient(user.getGithubAccessToken());
        if (token == null || token.isBlank()) {
            throw new GitHubNotLinkedException();
        }
        return token;
    }

    /** Stale data must not be cached by the browser, or it would outlive the outage. */
    private <T> ResponseEntity<T> respond(T body, boolean stale, long maxAgeMinutes) {
        CacheControl cacheControl = stale
                ? CacheControl.noStore()
                : CacheControl.maxAge(maxAgeMinutes, TimeUnit.MINUTES).cachePrivate().mustRevalidate();
        return ResponseEntity.ok()
                .cacheControl(cacheControl)
                .header(HttpHeaders.VARY, "Accept-Encoding")
                .body(body);
    }
}
