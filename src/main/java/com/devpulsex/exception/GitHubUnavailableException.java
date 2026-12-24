package com.devpulsex.exception;

/** GitHub cannot be reached and there is no earlier result to serve instead. */
public class GitHubUnavailableException extends RuntimeException {
    public GitHubUnavailableException(Throwable cause) {
        super("GitHub data is temporarily unavailable. Please try again in a few minutes.", cause);
    }
}
