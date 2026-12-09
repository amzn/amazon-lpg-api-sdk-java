/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;

class StepFailedExceptionTest {
    private static final Instant NOW = Instant.parse("2026-09-29T10:15:30Z");

    @Test
    void namesTheStepAndTheReason() {
        StepFailedException e = new StepFailedException("Preflight", "missing roleArn");

        assertEquals("Preflight failed: missing roleArn", e.getMessage());
        assertEquals(new StepResult("Preflight", StepResult.FAILED, 0, "missing roleArn"), e.result());
    }

    @Test
    void anExceptionIsDescribedNotAttached() {
        IOException failure = new IOException("response body with payload");
        StepFailedException e = new StepFailedException("Preflight", failure);

        assertEquals("Preflight failed: IOException", e.getMessage());
        assertNull(e.getCause());
        assertArrayEquals(failure.getStackTrace(), e.getStackTrace(), "frames name no value, so they are kept");
    }

    @Test
    void finishedKeepsTheReasonAndAddsTheRunnersNameDurationAndTime() {
        StepFailedException thrown = new StepFailedException("Preflite", "missing roleArn");

        StepFailedException e = thrown.finished("Preflight", 42, NOW, message -> message.replace("roleArn", "<x>"),
                "offer-1");

        assertEquals("Preflight failed: missing <x>", e.getMessage());
        assertEquals(new StepResult("Preflight", StepResult.FAILED, 42, "missing <x>", "2026-09-29T10:15:30.000Z",
                "offer-1"), e.result());
        assertArrayEquals(thrown.getStackTrace(), e.getStackTrace());
    }
}
