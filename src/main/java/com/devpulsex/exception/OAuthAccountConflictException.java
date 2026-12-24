package com.devpulsex.exception;

/** An OAuth identity cannot be safely attached to an existing account. */
public class OAuthAccountConflictException extends RuntimeException {
    public OAuthAccountConflictException(String message) {
        super(message);
    }
}
