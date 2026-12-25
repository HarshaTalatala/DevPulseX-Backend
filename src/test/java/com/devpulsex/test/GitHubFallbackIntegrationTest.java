package com.devpulsex.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;

import com.devpulsex.config.GitHubWebClientConfig;
import com.devpulsex.dto.github.GithubInsightsResponse;
import com.devpulsex.exception.GitHubNotLinkedException;
import com.devpulsex.exception.GitHubUnavailableException;
import com.devpulsex.service.ResilientGitHubService;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Runs the real WebClient filters and caches against a fake GitHub. */
class GitHubFallbackIntegrationTest extends BaseIntegrationTest {

    private enum Mode { OK, RATE_LIMITED, SEARCH_LIMITED, FORBIDDEN, REVOKED }

    /** Bigger than WebClient's 256 KB default, like a real page of 100 repositories. */
    private static final String LARGE_FIELD = "x".repeat(400_000);
    private static final List<URI> requests = new CopyOnWriteArrayList<>();
    private static volatile Mode mode;
    private static HttpServer server;

    @TestBean(name = "githubWebClient")
    private WebClient gitHubWebClient;

    @Autowired private ResilientGitHubService service;
    @Autowired private CacheManager cacheManager;

    private final String username = "user-" + UUID.randomUUID();

    /** The production client, with requests redirected to a local server. */
    static WebClient gitHubWebClient() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", GitHubFallbackIntegrationTest::respond);
        server.start();
        return new GitHubWebClientConfig().githubWebClient().mutate()
                .filter((request, next) -> {
                    requests.add(request.url());
                    URI local = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + request.url().getRawPath());
                    return next.exchange(ClientRequest.from(request).url(local).build());
                })
                .build();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        switch (mode) {
            case RATE_LIMITED -> send(exchange, 403, "0", "{\"message\":\"API rate limit exceeded\"}");
            case FORBIDDEN -> send(exchange, 403, "4000", "{\"message\":\"Resource not accessible\"}");
            case REVOKED -> send(exchange, 401, "4000", "{\"message\":\"Bad credentials\"}");
            case SEARCH_LIMITED -> {
                if (path.startsWith("/search")) {
                    send(exchange, 403, "20", "{\"message\":\"You have exceeded a secondary rate limit\"}");
                } else {
                    send(exchange, 200, "4000", okBody(path));
                }
            }
            case OK -> send(exchange, 200, "4000", okBody(path));
        }
    }

    private static String okBody(String path) {
        return path.startsWith("/search") ? "{\"total_count\":42}"
                : path.endsWith("/repos") ? "[{\"stargazers_count\":5,\"description\":\"" + LARGE_FIELD + "\"}]"
                : path.endsWith("/events") ? "[]"
                : "{\"followers\":7}";
    }

    private static void send(HttpExchange exchange, int status, String remaining, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("X-RateLimit-Remaining", remaining);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @BeforeEach
    void reset() {
        mode = Mode.OK;
        requests.clear();
    }

    @Test
    void failureIsReportedAndNeverCachedAsZeros() {
        mode = Mode.RATE_LIMITED;
        assertThatThrownBy(this::insights).isInstanceOf(GitHubUnavailableException.class);

        mode = Mode.OK;
        assertThat(insights().data().getTotalPullRequests()).isEqualTo(42);
        assertThat(insights().stale()).isFalse();
    }

    @Test
    void servesLastGoodResultMarkedStaleDuringOutage() {
        insights();
        for (Mode failure : List.of(Mode.RATE_LIMITED, Mode.SEARCH_LIMITED, Mode.FORBIDDEN)) {
            expireFreshCache();
            mode = failure;
            var result = insights();
            assertThat(result.stale()).as(failure.name()).isTrue();
            assertThat(result.data().getTotalPullRequests()).isEqualTo(42);
        }
    }

    @Test
    void revokedTokenAsksToRelinkInsteadOfServingOldData() {
        insights();
        expireFreshCache();
        mode = Mode.REVOKED;
        assertThatThrownBy(this::insights).isInstanceOf(GitHubNotLinkedException.class);
    }

    @Test
    void repositoriesFallBackToo() {
        assertThat(service.fetchRepositoriesWithFallback(username, "t").stale()).isFalse();
        expireFreshCache();
        mode = Mode.RATE_LIMITED;
        assertThat(service.fetchRepositoriesWithFallback(username, "t").stale()).isTrue();
    }

    @Test
    void freshResultsAreCachedAndQueriesAreEncoded() {
        insights();
        int calls = requests.size();
        insights();
        assertThat(requests).hasSize(calls).hasSize(9);
        assertThat(requests).anyMatch(url -> url.toString()
                .contains("/search/commits?per_page=1&q=author:" + username + "+author-date:%3E%3D"));
    }

    private ResilientGitHubService.Result<GithubInsightsResponse> insights() {
        return service.fetchInsightsWithFallback(username, "token");
    }

    private void expireFreshCache() {
        cacheManager.getCache("githubInsights").clear();
        cacheManager.getCache("githubRepositories").clear();
    }
}
