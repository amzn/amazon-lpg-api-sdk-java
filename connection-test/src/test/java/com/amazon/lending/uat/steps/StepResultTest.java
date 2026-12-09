/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.time.Instant;

class StepResultTest {

    @Test
    void aResultRecordsWhenItFinishedInUtcMilliseconds() {
        StepResult result = new StepResult("Preflight", StepResult.SUCCEEDED, 12, "ok");

        assertNull(result.at());
        assertEquals(new StepResult("Preflight", StepResult.SUCCEEDED, 12, "ok", "2026-09-29T10:15:30.007Z", "offer-1"),
                result.withId("offer-1").finishedAt(Instant.parse("2026-09-29T10:15:30.007Z")));
    }

    @Test
    void onlyAFailedRowIsFailed() {
        assertTrue(new StepResult("A", StepResult.FAILED, 0, null).isFailed());
        assertFalse(new StepResult("A", StepResult.SKIPPED, 0, null).isFailed());
        assertFalse(new StepResult("A", StepResult.SUCCEEDED, 0, null).isFailed());
    }

    @Test
    void theCleanupStepsAndTheirActionRowsAreCleanup() {
        assertTrue(StepResult.isCleanupStep("Cleanup"));
        assertTrue(StepResult.isCleanupStep("CleanupOnly"));
        assertTrue(StepResult.isCleanupStep("Cleanup.closeLoan"));
        assertFalse(StepResult.isCleanupStep("CreateLoan"));
    }

    @Test
    void withMessageKeepsEverythingElse() {
        StepResult row = new StepResult("A", StepResult.FAILED, 3, "x").withId("id").finishedAt(Instant.EPOCH);

        assertEquals(new StepResult("A", StepResult.FAILED, 3, "y", row.at(), "id"), row.withMessage("y"));
    }
}
