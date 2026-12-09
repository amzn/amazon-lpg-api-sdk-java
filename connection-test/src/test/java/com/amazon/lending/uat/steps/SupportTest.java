/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.LpgErrors.http;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.model.OfferStatus;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

class SupportTest {
    private final RunnerContext ctx = TestContexts.context(null);

    @Test
    void eachCallerGetsItsOwnMapper() throws Exception {
        Support.mapper().enable(SerializationFeature.INDENT_OUTPUT);

        assertNotSame(Support.mapper(), Support.mapper());
        assertEquals("{\"a\":1}", Support.mapper().writeValueAsString(Map.of("a", 1)));
        assertFalse(Support.mapper().isEnabled(SerializationFeature.INDENT_OUTPUT));
    }

    @Test
    void isoIsUtcWithMilliseconds() {
        assertEquals("2026-10-12T09:38:47.120Z", Support.iso(Instant.parse("2026-10-12T09:38:47.12Z")));
        assertEquals("2026-10-12T09:38:47.000Z", Support.iso(Instant.parse("2026-10-12T09:38:47Z")));
    }

    @Test
    void idempotencyKeyIsStablePerPartnerRunAndStep() {
        String key = Support.idempotencyKey(ctx, "run-1", "CreateOffer");

        assertEquals(StepsTest.key("CreateOffer"), key);
        assertEquals(key, Support.idempotencyKey(ctx, "run-1", "CreateOffer"));
        assertNotEquals(key, Support.idempotencyKey(ctx, "run-1", "CreateLoan"));
        assertNotEquals(key, Support.idempotencyKey(ctx, "run-2", "CreateOffer"));
        assertEquals('3', key.charAt(14));
    }

    @Test
    void idempotencyKeyNeedsTheRunId() {
        for (String runId : new String[] {null, " "}) {
            StepFailedException missing = assertThrows(StepFailedException.class,
                    () -> Support.idempotencyKey(ctx, runId, "CreateLoan"));
            assertEquals("CreateLoan failed: missing runId", missing.getMessage());
        }
    }

    @Test
    void aTransitionWhoseAnswerArrivedIsSentOnce() throws Exception {
        List<String> calls = new ArrayList<>();

        Support.Transition<String> t = Support.transition("Step", () -> record(calls, "send", "RECEIVED"),
                () -> record(calls, "get", "RECEIVED"), "RECEIVED"::equals);

        assertEquals("RECEIVED", t.value());
        assertEquals("", t.note());
        assertEquals(List.of("send"), calls);
    }

    @Test
    void aLostAnswerWhoseWriteHappenedIsReadNotRepeated() throws Exception {
        List<String> calls = new ArrayList<>();

        Support.Transition<String> t = Support.transition("Step", () -> {
            calls.add("send");
            throw new IOException(new SocketTimeoutException("Read timed out"));
        }, () -> record(calls, "get", "RECEIVED"), "RECEIVED"::equals);

        assertEquals("RECEIVED", t.value());
        assertEquals(" (answer lost: IOException (cause SocketTimeoutException); GET shows it done)", t.note());
        assertEquals(List.of("send", "get"), calls);
    }

    @Test
    void aFailedRepeatIsReadOnceMore() throws Exception {
        Exception lost = new IOException(new SocketTimeoutException("Read timed out"));
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");
        String[] status = {"CREATED", "RECEIVED"};
        int[] reads = {0};

        Support.Transition<String> landed = Support.transition("Step", () -> {
            throw reads[0] == 0 ? lost : refused;
        }, () -> status[Math.min(reads[0]++, 1)], "RECEIVED"::equals);
        StepFailedException e = assertThrows(StepFailedException.class, () -> Support.transition("Step", () -> {
            throw lost;
        }, () -> "CREATED", "RECEIVED"::equals));

        assertEquals("RECEIVED", landed.value());
        assertEquals(" (retried: IOException (cause SocketTimeoutException), then LPGInvalidRequestException; GET"
                + " shows it done)", landed.note());
        assertEquals("Step failed: not done after a retry (IOException (cause SocketTimeoutException), then"
                + " IOException (cause SocketTimeoutException))", e.getMessage());
    }

    @Test
    void aRefusedRepeatThrowsTheRefusal() {
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");
        int[] sends = {0};

        Exception e = assertThrows(LPGInvalidRequestException.class, () -> Support.transition("Step", () -> {
            if (sends[0]++ == 0) {
                throw new LPGNonTransientServiceException("500", http(500));
            }
            throw refused;
        }, () -> "CREATED", "RECEIVED"::equals));

        assertSame(refused, e);
    }

    @Test
    void aFailedGetAfterAFailedSendNamesBoth() {
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");
        Exception lost = new IOException(new SocketTimeoutException("Read timed out"));
        int[] sends = {0};
        int[] reads = {0};

        StepFailedException first = assertThrows(StepFailedException.class, () -> Support.transition("Step", () -> {
            throw refused;
        }, () -> {
            throw new LPGNonTransientServiceException("500", http(500));
        }, "RECEIVED"::equals));
        StepFailedException afterRepeat = assertThrows(StepFailedException.class, () -> Support.transition("Step",
                () -> {
                    throw sends[0]++ == 0 ? lost : refused;
                }, () -> {
                    if (reads[0]++ == 0) {
                        return "CREATED";
                    }
                    throw new LPGNonTransientServiceException("500", http(500));
                }, "RECEIVED"::equals));

        assertEquals("Step failed: outcome unknown: the send failed (LPGInvalidRequestException), then the GET"
                + " (LPGNonTransientServiceException status=500)", first.getMessage());
        assertEquals("Step failed: outcome unknown: the send failed (IOException (cause SocketTimeoutException), then"
                + " LPGInvalidRequestException), then the GET (LPGNonTransientServiceException status=500)",
                afterRepeat.getMessage());
    }

    @Test
    void aLostAnswerWhoseWriteDidNotHappenIsSentOnceMore() throws Exception {
        List<String> calls = new ArrayList<>();
        int[] sends = {0};

        Support.Transition<String> t = Support.transition("Step", () -> {
            calls.add("send");
            if (sends[0]++ == 0) {
                throw new LPGNonTransientServiceException("500", http(500));
            }
            return "RECEIVED";
        }, () -> record(calls, "get", "CREATED"), "RECEIVED"::equals);

        assertEquals("RECEIVED", t.value());
        assertEquals(" (retried: LPGNonTransientServiceException status=500)", t.note());
        assertEquals(List.of("send", "get", "send"), calls);
    }

    @Test
    void aRefusedTransitionIsReadButNotRepeated() throws Exception {
        List<String> calls = new ArrayList<>();
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");

        Exception e = assertThrows(LPGInvalidRequestException.class, () -> Support.transition("Step", () -> {
            calls.add("send");
            throw refused;
        }, () -> record(calls, "get", "CREATED"), "RECEIVED"::equals));
        Support.Transition<String> done = Support.transition("Step", () -> {
            throw refused;
        }, () -> "RECEIVED", "RECEIVED"::equals);

        assertSame(refused, e);
        assertEquals(List.of("send", "get"), calls);
        assertEquals("RECEIVED", done.value());
        assertEquals(" (refused: LPGInvalidRequestException; GET shows it done)", done.note());
    }

    @Test
    void notedAppendsOnlyANonEmptyNote() {
        Step.Outcome outcome = Step.Outcome.failed(RunState.empty(), "OPEN");

        assertSame(outcome, Support.noted(outcome, ""));
        Step.Outcome noted = Support.noted(outcome, " (x)");
        assertEquals("OPEN (x)", noted.message());
        assertEquals(StepResult.FAILED, noted.status());
        assertSame(outcome.state(), noted.state());
    }

    @Test
    void datesComeFromTheContextsClock() {
        assertEquals(Date.from(TestContexts.NOW), Support.now(ctx));
        assertEquals(Date.from(TestContexts.NOW.plus(3, ChronoUnit.DAYS)), Support.daysFromNow(ctx, 3));
    }

    @Test
    void checkPassesOnTheExpectedStatusAndFailsOtherwise() {
        RunState next = RunState.empty().withOfferId("offer-1");

        Step.Outcome ok = Support.check(next, "offer", OfferStatus.OPEN, OfferStatus.OPEN);
        Step.Outcome failed = Support.check(next, "offer", OfferStatus.OPEN, OfferStatus.APPLIED);
        Step.Outcome none = Support.check(next, "offer", OfferStatus.OPEN, null);

        assertEquals(List.of(StepResult.SUCCEEDED, "OPEN"), List.of(ok.status(), ok.message()));
        assertEquals(List.of(StepResult.FAILED, "offer status expected OPEN, got APPLIED"),
                List.of(failed.status(), failed.message()));
        assertEquals("offer status expected OPEN, got null", none.message());
        assertSame(next, ok.state());
        assertSame(next, failed.state());
    }

    @Test
    void requireReturnsAValueAndNamesAMissingOne() {
        assertEquals("x", Support.require("Step", "id", "x"));
        assertEquals(7, Support.require("Step", "count", 7));
        assertEquals("Step failed: missing id",
                assertThrows(StepFailedException.class, () -> Support.require("Step", "id", null)).getMessage());
        assertEquals("Step failed: missing id",
                assertThrows(StepFailedException.class, () -> Support.require("Step", "id", " ")).getMessage());
    }

    private static String record(List<String> calls, String call, String value) {
        calls.add(call);
        return value;
    }
}
