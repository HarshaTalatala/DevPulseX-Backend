package com.devpulsex.exception;

/** Also thrown for unknown projects, so that callers cannot find out which ones exist. */
public class InvalidWebhookSignatureException extends RuntimeException {
    public InvalidWebhookSignatureException() {
        super("Invalid webhook signature");
    }
}
