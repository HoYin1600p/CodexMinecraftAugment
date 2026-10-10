package com.hoyin1600p.cma.edition.plan;

public enum PlanStatus {
    ACCEPTED,
    RUNNING,
    CANCELLING,
    CLEANING_UP,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    NEEDS_ATTENTION;

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == NEEDS_ATTENTION;
    }
}
