package com.devpulsex.exception;

/** The user has no usable GitHub token: never linked, or revoked on GitHub. */
public class GitHubNotLinkedException extends RuntimeException {
    public GitHubNotLinkedException() {
        super("GitHub account not linked");
    }
}
