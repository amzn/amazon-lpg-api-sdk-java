/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * The row one step adds to the run: its status, duration, message, finish time and resource id, never payloads or
 * secrets.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record StepResult(String step, String status, long durationMs, String message, String at, String id) {
    /** The step did what it checks. */
    public static final String SUCCEEDED = "SUCCEEDED";
    /** The step did not run, for the reason in its message. */
    public static final String SKIPPED = "SKIPPED";
    /** The step's check failed, or it could not proceed. */
    public static final String FAILED = "FAILED";
    /** Cleanup action rows are named {@code Cleanup.<action>}. */
    public static final String CLEANUP_ACTION = StepPlan.CLEANUP + ".";

    /** A row without its finish time and id; {@link #finishedAt} and {@link #withId} add them. */
    public StepResult(String step, String status, long durationMs, String message) {
        this(step, status, durationMs, message, null, null);
    }

    /** This row, finished at {@code finished}. */
    public StepResult finishedAt(Instant finished) {
        return new StepResult(step, status, durationMs, message, Support.iso(finished), id);
    }

    /** This row, naming the resource {@code value} (null: none). */
    public StepResult withId(String value) {
        return new StepResult(step, status, durationMs, message, at, value);
    }

    StepResult withMessage(String value) {
        return new StepResult(step, status, durationMs, value, at, id);
    }

    /** Whether this row is FAILED. */
    @JsonIgnore
    public boolean isFailed() {
        return FAILED.equals(status);
    }

    /** See {@link #isCleanupStep}. */
    @JsonIgnore
    public boolean isCleanup() {
        return isCleanupStep(step);
    }

    /** True for the Cleanup and CleanupOnly steps and their action rows ({@code Cleanup.closeLoan}, ...). */
    public static boolean isCleanupStep(String step) {
        return step.startsWith(StepPlan.CLEANUP);
    }
}
