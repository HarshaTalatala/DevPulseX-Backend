package com.devpulsex.model;

public enum TaskStatus {
    TODO,
    IN_PROGRESS,
    REVIEW,
    DONE,
    BLOCKED;

    /** Work can go back a step, be blocked or be reopened, but it cannot skip straight to done. */
    public boolean canMoveTo(TaskStatus next) {
        return switch (this) {
            case TODO -> next == IN_PROGRESS || next == BLOCKED;
            case IN_PROGRESS -> next != this;
            case REVIEW -> next == IN_PROGRESS || next == DONE || next == BLOCKED;
            case BLOCKED -> next == TODO || next == IN_PROGRESS;
            case DONE -> next == IN_PROGRESS;
        };
    }

    public String label() {
        return name().toLowerCase().replace('_', ' ');
    }
}
