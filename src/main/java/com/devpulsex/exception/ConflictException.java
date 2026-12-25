package com.devpulsex.exception;

/** The request clashes with data that already exists. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
