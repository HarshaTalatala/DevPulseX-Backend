package com.devpulsex.model;

public enum IssueStatus {
    OPEN,
    IN_PROGRESS,
    RESOLVED,
    CLOSED;

    /** An issue has to be worked on before it is closed, and can always be reopened. */
    public boolean canMoveTo(IssueStatus next) {
        return switch (this) {
            case OPEN -> next == IN_PROGRESS;
            case IN_PROGRESS -> next != this;
            case RESOLVED -> next == IN_PROGRESS || next == CLOSED;
            case CLOSED -> next == OPEN;
        };
    }

    public String label() {
        return name().toLowerCase().replace('_', ' ');
    }
}
