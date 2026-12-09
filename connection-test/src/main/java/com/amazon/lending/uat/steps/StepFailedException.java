/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.time.Instant;
import java.util.function.UnaryOperator;

/**
 * A step could not proceed; the message names the step and the reason, and no cause is attached: SDK messages can
 * carry payloads.
 */
public final class StepFailedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private static final String SEPARATOR = " failed: ";

    private final transient StepResult result;

    /** A failure the step found itself, such as a missing input or id. */
    public StepFailedException(String step, String reason) {
        this(new StepResult(step, StepResult.FAILED, 0, reason));
    }

    /**
     * A failure from an exception, described by {@link Failures#describe}, keeping its stack frames but not its
     * message.
     */
    public StepFailedException(String step, Throwable failure) {
        this(step, Failures.describe(failure));
        setStackTrace(failure.getStackTrace());
    }

    private StepFailedException(StepResult result) {
        super(result.step() + SEPARATOR + result.message());
        this.result = result;
    }

    /** The step's FAILED row. */
    public StepResult result() {
        return result;
    }

    StepFailedException finished(String name, long durationMs, Instant at, UnaryOperator<String> clean, String id) {
        StepFailedException done = new StepFailedException(new StepResult(name, StepResult.FAILED, durationMs,
                clean.apply(result.message())).withId(id).finishedAt(at));
        done.setStackTrace(getStackTrace());
        return done;
    }
}
