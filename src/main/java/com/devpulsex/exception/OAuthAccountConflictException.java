package com.devpulsex.exception;

/** An OAuth identity cannot be safely attached to an existing account. */
public class OAuthAccountConflictException extends ConflictException {
    public OAuthAccountConflictException(String message) {
        super(message);
    }
}
