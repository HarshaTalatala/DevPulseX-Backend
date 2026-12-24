package com.devpulsex.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;

import com.devpulsex.exception.GitHubRateLimitException;

import reactor.core.publisher.Mono;

/**
 * Configuration for GitHub API WebClient with rate limit handling.
 */
@Configuration
public class GitHubWebClientConfig {
    
    private static final Logger log = LoggerFactory.getLogger(GitHubWebClientConfig.class);
    
    /**
     * Create a WebClient bean configured for GitHub API calls.
     * Includes rate limit detection and logging.
     * 
     * @return Configured WebClient
     */
    @Bean(name = "githubWebClient")
    @SuppressWarnings("null")
    public WebClient githubWebClient() {
        return WebClient.builder()
                .defaultHeader(org.springframework.http.HttpHeaders.USER_AGENT, "DevPulseX-Application")
                // 100 repositories or events exceed the 256 KB default.
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(8 * 1024 * 1024))
                .filter(rateLimitFilter())
                .filter(logRequest())
                .filter(logResponse())
                .build();
    }
    
    /**
     * Filter to detect and handle GitHub API rate limits.
     * 
     * GitHub returns HTTP 403 or 429 with specific headers when rate limited:
     * - X-RateLimit-Remaining: Number of requests remaining
     * - X-RateLimit-Reset: Unix timestamp when limit resets
     */
    private ExchangeFilterFunction rateLimitFilter() {
        return ExchangeFilterFunction.ofResponseProcessor(response -> {
            if (response.statusCode() == HttpStatus.FORBIDDEN || response.statusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                return response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .flatMap(body -> {
                            int remaining = parseIntHeader(response, "X-RateLimit-Remaining", -1);
                            long resetTime = parseLongHeader(response, "X-RateLimit-Reset", 0L);

                            // Secondary limits leave requests remaining but say so in the body.
                            if (response.statusCode() == HttpStatus.TOO_MANY_REQUESTS
                                    || remaining == 0
                                    || body.toLowerCase().contains("rate limit")) {
                                log.error("GitHub API rate limit exceeded");
                                return Mono.error(new GitHubRateLimitException(
                                        "GitHub API rate limit exceeded",
                                        remaining,
                                        resetTime
                                ));
                            }

                            // The body was consumed above, so put it back for the caller.
                            return Mono.just(response.mutate().body(body).build());
                        });
            }
            
            // Log rate limit info for successful requests
            int remaining = parseIntHeader(response, "X-RateLimit-Remaining", -1);
            if (remaining >= 0 && remaining < 100) {
                log.warn("GitHub API rate limit low: {} requests remaining", remaining);
            }
            
            return Mono.just(response);
        });
    }
    
    /**
     * Log outgoing requests (debug level).
     */
    private ExchangeFilterFunction logRequest() {
        return ExchangeFilterFunction.ofRequestProcessor(request -> {
            if (log.isDebugEnabled()) {
                log.debug("GitHub API request started");
            }
            return Mono.just(request);
        });
    }
    
    /**
     * Log incoming responses (debug level).
     */
    private ExchangeFilterFunction logResponse() {
        return ExchangeFilterFunction.ofResponseProcessor(response -> {
            if (log.isDebugEnabled()) {
                log.debug("GitHub API response received");
            }
            return Mono.just(response);
        });
    }
    
    /**
     * Parse integer header safely.
     */
    @SuppressWarnings("null")
    private int parseIntHeader(ClientResponse response, String headerName, int defaultValue) {
        try {
            String value = response.headers().asHttpHeaders().getFirst(headerName);
            return value != null ? Integer.parseInt(value) : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
    
    /**
     * Parse long header safely.
     */
    @SuppressWarnings("null")
    private long parseLongHeader(ClientResponse response, String headerName, long defaultValue) {
        try {
            String value = response.headers().asHttpHeaders().getFirst(headerName);
            return value != null ? Long.parseLong(value) : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
