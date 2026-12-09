/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class StepTest {
    private final RunState state = RunState.empty();

    static final class CheckAccess implements Step {
        @Override
        public Outcome run(RunnerContext ctx, RunState before) {
            return Outcome.ok(before, "ok");
        }
    }

    @Test
    void aStepIsNamedAfterItsClass() {
        assertEquals("CheckAccess", new CheckAccess().name());
    }

    @Test
    void outcomesCarryTheirStatus() {
        assertEquals(new Step.Outcome(state, StepResult.SUCCEEDED, "OPEN"), Step.Outcome.ok(state, "OPEN"));
        assertEquals(new Step.Outcome(state, StepResult.SKIPPED, "skipPreflight"),
                Step.Outcome.skipped(state, "skipPreflight"));
        assertEquals(new Step.Outcome(state, StepResult.FAILED, "status expected OPEN, got CLOSED"),
                Step.Outcome.failed(state, "status expected OPEN, got CLOSED"));
    }

    @Test
    void anOutcomeHasOneOfTheThreeStatuses() {
        assertEquals("Unknown step status: SUCCESS", assertThrows(IllegalArgumentException.class,
                () -> new Step.Outcome(state, "SUCCESS", "ok")).getMessage());
        assertEquals("Unknown step status: null", assertThrows(IllegalArgumentException.class,
                () -> new Step.Outcome(state, null, "ok")).getMessage());
    }
}
