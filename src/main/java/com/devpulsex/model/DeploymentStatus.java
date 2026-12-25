package com.devpulsex.model;

public enum DeploymentStatus {
    PENDING,
    IN_PROGRESS,
    SUCCESS,
    FAILED;

    public boolean isFinished() {
        return this == SUCCESS || this == FAILED;
    }

    public String label() {
        return name().toLowerCase().replace('_', ' ');
    }
}
