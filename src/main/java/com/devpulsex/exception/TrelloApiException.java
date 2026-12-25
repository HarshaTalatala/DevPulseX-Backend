package com.devpulsex.exception;

import org.springframework.http.HttpStatus;

/** A failed Trello call, with the status and message our own API should answer with. */
public class TrelloApiException extends RuntimeException {
    private final HttpStatus status;

    public TrelloApiException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
