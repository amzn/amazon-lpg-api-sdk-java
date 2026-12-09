/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.List;

/** One step of a UAT run. */
public interface Step {

    /** The step's name, by default its class's simple name. */
    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * Runs the step; a failed check returns {@code Outcome.failed} with the ids already created in its state, and a step
     * that cannot proceed with no id to keep (a missing input, a lost answer, no id in LPG's answer) throws
     * {@link StepFailedException}. Once LPG has returned an id, return {@code Outcome.failed} rather than throw: a
     * thrown failure keeps only the previous state, so cleanup could not reach what was created.
     */
    Outcome run(RunnerContext ctx, RunState state) throws Exception;

    /**
     * What a step returns: its new state, a status and a short message, in its own words or an error line with tokens
     * masked.
     */
    record Outcome(RunState state, String status, String message) {
        private static final List<String> STATUSES =
                List.of(StepResult.SUCCEEDED, StepResult.SKIPPED, StepResult.FAILED);

        /** Checks that the status is SUCCEEDED, SKIPPED or FAILED. */
        public Outcome {
            if (status == null || !STATUSES.contains(status)) {
                throw new IllegalArgumentException("Unknown step status: " + status);
            }
        }

        /** The step did what it checks. */
        public static Outcome ok(RunState state, String message) {
            return new Outcome(state, StepResult.SUCCEEDED, message);
        }

        /** The step did not run, for the reason in {@code message}. */
        public static Outcome skipped(RunState state, String message) {
            return new Outcome(state, StepResult.SKIPPED, message);
        }

        /**
         * The step's check failed; {@code state} must already hold any returned id so cleanup can reach the resource.
         */
        public static Outcome failed(RunState state, String message) {
            return new Outcome(state, StepResult.FAILED, message);
        }
    }
}
