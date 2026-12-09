/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

class RunStateTest {
    private static final Instant NOW = Instant.parse("2026-09-29T10:15:30Z");
    private final ObjectMapper mapper = Support.mapper();

    @Test
    void aRunFromAnIdKeepsWhatItWasGivenThroughEveryChangeAndAnOlderStateLoadsWithout() throws Exception {
        ObjectMapper mapper = Support.mapper();
        RunState.FromId from = new RunState.FromId("amzn1.lending.offer.us.o1", "offer", "OPEN", "Offer",
                List.of("CreateOffer"), RunState.Ids.NONE.with("offerId", "amzn1.lending.offer.us.o1"));
        RunState state = new RunState("r", null, null, null, from).withOfferId("o2").withFailed()
                .withCleanupFailed(true).withAccountLockRequired(true).withResult(new StepResult("X",
                        StepResult.SUCCEEDED, 1, "m")).withMessages(0, m -> m);

        String json = mapper.writeValueAsString(state);
        RunState read = mapper.readValue(json, RunState.class);

        assertEquals(from, read.fromId(), json);
        assertEquals(List.of("CreateOffer"), read.doneSteps());
        assertTrue(json.contains("\"fromId\":{\"id\":\"amzn1.lending.offer.us.o1\",\"type\":\"offer\""), json);
        RunState old = mapper.readValue("{\"runId\":\"r\",\"offerId\":\"o\",\"results\":[]}", RunState.class);
        assertNull(old.fromId());
        assertEquals(List.of(), old.doneSteps());
        assertFalse(mapper.writeValueAsString(old).contains("fromId"), "absent stays absent");
        assertEquals(List.of(), mapper.readValue("{\"fromId\":{\"id\":\"\"}}", RunState.class).fromId()
                .doneSteps());
    }

    @Test
    void theChosenTermsRoundTripThroughJsonAndAStateWithoutThemFallsBackToTheRunsOwn() throws Exception {
        RunParameters run = RunParameters.from(Map.of("apr", "0.09"));
        ChosenTerms terms = ChosenTerms.given(run);
        RunState state = RunState.empty().withTerms(terms).withOfferId("o").withFailed();

        String json = mapper.writeValueAsString(state);

        assertEquals(state, mapper.readValue(json, RunState.class));
        assertTrue(json.contains("\"terms\":{\"values\":{\"amount\":10000,\"apr\":0.09,\"term\":12,"
                + "\"termUnit\":\"MONTH\",\"processingFee\":0},\"from\":{\"amount\":\"default\",\"apr\":"
                + "\"run option\""), json);
        assertEquals(terms, state.termsOr(RunParameters.defaults()));
        assertEquals(ChosenTerms.given(run), RunState.empty().termsOr(run));
        assertNull(mapper.readValue("{\"runId\":\"r\"}", RunState.class).terms(), "an older state has none");
    }

    @Test
    void roundTripsThroughJson() throws Exception {
        RunState state = RunState.empty().withFailed()
                .withResult(new StepResult("Preflight", StepResult.FAILED, 3, "LPGForbiddenException status=403")
                        .finishedAt(NOW));

        assertEquals(state, mapper.readValue(mapper.writeValueAsString(state), RunState.class));
    }

    @Test
    void writesTheJsonTheStateMachineReads() throws Exception {
        RunState state = RunState.empty().withFailed()
                .withResult(new StepResult("Preflight", StepResult.FAILED, 3, "x").finishedAt(NOW))
                .withResult(new StepResult("Next", StepResult.SKIPPED, 0, null));

        assertEquals("{\"failed\":true,\"results\":[{\"step\":\"Preflight\",\"status\":\"FAILED\",\"durationMs\":3,"
                + "\"message\":\"x\",\"at\":\"2026-09-29T10:15:30.000Z\"},{\"step\":\"Next\",\"status\":\"SKIPPED\","
                + "\"durationMs\":0}]}", mapper.writeValueAsString(state));
    }

    @Test
    void emptyStateRoundTripsAndOmitsNulls() throws Exception {
        String json = mapper.writeValueAsString(RunState.empty());

        assertEquals("{\"results\":[]}", json);
        assertEquals(RunState.empty(), mapper.readValue(json, RunState.class));
        assertEquals(RunState.empty(), mapper.readValue("{}", RunState.class));
    }

    @Test
    void ignoresUnknownFields() throws Exception {
        RunState state = mapper.readValue("{\"failed\":true,\"extra\":1,\"results\":[{\"step\":\"Preflight\","
                + "\"status\":\"SKIPPED\",\"durationMs\":0,\"other\":\"x\"}]}", RunState.class);

        assertEquals(RunState.empty().withFailed()
                .withResult(new StepResult("Preflight", StepResult.SKIPPED, 0, null)), state);
        assertEquals("i", mapper.readValue("{\"fromId\":{\"id\":\"i\",\"extra\":1}}", RunState.class).fromId().id(),
                "a field a later runner adds to fromId is ignored too");
    }

    @Test
    void withResultAppendsAndLeavesOriginal() {
        RunState state = RunState.empty().withFailed();
        StepResult result = new StepResult("Preflight", StepResult.SUCCEEDED, 1, null);

        RunState next = state.withResult(result);

        assertEquals(List.of(result), next.results());
        assertTrue(next.failed());
        assertTrue(state.results().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> next.results().add(result));
    }

    @Test
    void withFailedMarksItAndKeepsTheRest() {
        RunState state = new RunState("run-1", new RunState.Ids("offer-1", null, null, null, null, null), null, null,
                true, List.of())
                .withResult(new StepResult("Preflight", StepResult.SUCCEEDED, 1, null));

        assertEquals(new RunState("run-1", state.ids(), null, true, true, state.results()), state.withFailed());
        assertNull(state.failed());
    }

    @Test
    void everyWitherKeepsAccountLockRequired() {
        RunState s = RunState.empty().withAccountLockRequired(true);
        StepResult r = new StepResult("Preflight", StepResult.SUCCEEDED, 1, "m");

        for (RunState next : List.of(s.withResult(r), s.withResults(List.of(r)), s.withFailed(),
                s.withCleanupFailed(true), s.withOfferId("o"), s.withAccountLockId("k"), s.withoutId("offerId"),
                s.withResult(r).withMessages(0, m -> m + "!"))) {
            assertEquals(Boolean.TRUE, next.accountLockRequired(), next.toString());
        }
        ChosenTerms terms = ChosenTerms.given(RunParameters.defaults());
        RunState t = s.withTerms(terms);
        for (RunState next : List.of(t.withResult(r), t.withFailed(), t.withCleanupFailed(true), t.withOfferId("o"),
                t.withAccountLockRequired(false), t.withMessages(0, m -> m), t.withFromId(null, RunState.Ids.NONE,
                null))) {
            assertEquals(terms, next.terms(), next.toString());
        }
    }

    @Test
    void aBlankIdIsNoId() {
        RunState.Ids ids = new RunState.Ids(" ", "", "\t", "ca-1", null, " ");

        assertEquals(new RunState.Ids(null, null, null, "ca-1", null, null), ids);
        assertFalse(ids.none());
        assertTrue(new RunState.Ids(null, " ", null, null, "", null).none());
        // The FromId machine sends '' for an id or expectStage not given: no id, and no plan to find again.
        RunState.FromId none = new RunState.FromId("", null, null, new RunState.FromId.Plan(null, null, ""), null, List.of());
        assertNull(none.id());
        assertNull(none.expect());
    }

    @Test
    void failedIsTrueOrAbsentNeverFalse() throws Exception {
        RunState read = mapper.readValue("{\"failed\":false}", RunState.class);

        assertNull(read.failed());
        assertEquals("{\"results\":[]}", mapper.writeValueAsString(read));
    }

    @Test
    void idsAreTopLevelFieldsInTheJson() throws Exception {
        RunState state = new RunState("run-1", new RunState.Ids("o", "a", "k", "c", "l", null), false, null, true,
                List.of());

        assertEquals("{\"runId\":\"run-1\",\"offerId\":\"o\",\"applicationId\":\"a\",\"accountLockId\":\"k\","
                + "\"creditApprovalId\":\"c\",\"loanId\":\"l\",\"accountLockRequired\":false,\"cleanupFailed\":true,"
                + "\"results\":[]}", mapper.writeValueAsString(state));
        assertEquals(state, mapper.readValue(mapper.writeValueAsString(state), RunState.class));
    }

    @Test
    void aCleanupOnlyInputReadsAsAState() throws Exception {
        RunState state = mapper.readValue("{\"mode\":\"cleanup\",\"runId\":\"r\",\"loanId\":\"l\"}", RunState.class);

        assertEquals(new RunState("r", new RunState.Ids(null, null, null, null, "l", null), null, null, null,
                List.of()), state);
    }

    @Test
    void eachIdWitherSetsOnlyItsId() {
        RunState state = new RunState("r", null, null, true, null, List.of());

        assertEquals(new RunState.Ids("o", null, null, null, null, null), state.withOfferId("o").ids());
        assertEquals(new RunState.Ids(null, "a", null, null, null, null), state.withApplicationId("a").ids());
        assertEquals(new RunState.Ids(null, null, "k", null, null, null), state.withAccountLockId("k").ids());
        assertEquals(new RunState.Ids(null, null, null, "c", null, null), state.withCreditApprovalId("c").ids());
        assertEquals(new RunState.Ids(null, null, null, null, "l", null), state.withLoanId("l").ids());
        assertEquals("r", state.withLoanId("l").runId());
        assertTrue(state.withLoanId("l").failed());
        assertEquals(Boolean.TRUE, state.withAccountLockRequired(true).accountLockRequired());
        assertEquals(state.ids(), state.withAccountLockRequired(true).ids());
        assertTrue(state.withAccountLockRequired(true).failed());
    }

    @Test
    void withoutIdClearsTheIdAStepCreated() {
        RunState state = RunState.empty().withOfferId("o").withApplicationId("a").withAccountLockId("k")
                .withCreditApprovalId("c").withLoanId("l").withRepaymentScheduleId("s");

        RunState.ID_BY_STEP.forEach((step, field) -> {
            assertNull(state.withoutId(field).idFor(step).orElse(null), field);
            assertNotNull(state.idFor(step).orElse(null), field);
        });
        assertThrows(IllegalArgumentException.class, () -> state.withoutId("runId"));
        assertThrows(IllegalArgumentException.class, () -> state.ids().get("runId"));
    }

    @Test
    void theRepaymentScheduleIdIsATopLevelField() throws Exception {
        RunState state = RunState.empty().withLoanId("l").withRepaymentScheduleId("s");

        assertEquals("{\"loanId\":\"l\",\"repaymentScheduleId\":\"s\",\"results\":[]}",
                mapper.writeValueAsString(state));
        assertEquals(state, mapper.readValue(mapper.writeValueAsString(state), RunState.class));
        assertNull(state.withoutId("repaymentScheduleId").ids().repaymentScheduleId());
        assertEquals("l", state.withoutId("repaymentScheduleId").ids().loanId());
        assertEquals("s", state.idFor("CreateRepaymentSchedule").orElse(null));
        assertEquals("s", state.idFor("PayInstallment").orElse(null));
        assertEquals("s", state.idFor("VerifyRepaymentSchedule").orElse(null));
        assertEquals("l", state.idFor("GetRepaymentDetail").orElse(null));
    }

    @Test
    void everyStepThatCreatesAnIdIsInThePlan() {
        assertTrue(StepPlan.stepNames().containsAll(RunState.ID_BY_STEP.keySet()));
    }

    @Test
    void idForNamesTheResourceAStepCreatedOrActsOn() {
        RunState state = RunState.empty().withOfferId("o").withApplicationId("a").withAccountLockId("k")
                .withCreditApprovalId("c").withLoanId("l");

        assertEquals("o", state.idFor("CreateOffer").orElse(null));
        assertEquals("o", state.idFor("InquireOffer").orElse(null));
        assertEquals("a", state.idFor("CreateApplication").orElse(null));
        assertEquals("a", state.idFor("ReceiveApplication").orElse(null));
        assertEquals("a", state.idFor("ApproveApplication").orElse(null));
        assertEquals("a", state.idFor("ConfirmApplication").orElse(null));
        assertEquals("k", state.idFor("LockAccountAndConfirm").orElse(null));
        assertEquals("k", state.idFor("ConfirmAccountLock").orElse(null));
        for (String step : List.of("RejectApplication", "VerifyRejected", "AbandonApplication", "VerifyAbandoned")) {
            assertEquals("a", state.idFor(step).orElse(null), step);
        }
        assertEquals("c", state.idFor("CreateCreditApproval").orElse(null));
        assertEquals("l", state.idFor("CreateLoan").orElse(null));
        assertEquals("l", state.idFor("ReportLoanData").orElse(null));
        assertNull(state.idFor("Preflight").orElse(null));
        assertNull(state.idFor("Cleanup").orElse(null));
    }

    @Test
    void cleanupFailedIsTrueOrAbsentNeverFalse() throws Exception {
        RunState state = RunState.empty().withCleanupFailed(true);

        assertTrue(state.hasCleanupFailed());
        assertNull(state.withCleanupFailed(false).cleanupFailed());
        assertFalse(state.withCleanupFailed(false).hasCleanupFailed());
        assertNull(mapper.readValue("{\"cleanupFailed\":false}", RunState.class).cleanupFailed());
    }

    @Test
    void withMessagesCleansOnlyTheRowsFromTheIndexOn() {
        RunState state = RunState.empty().withResults(List.of(new StepResult("A", StepResult.SUCCEEDED, 0, "a"),
                new StepResult("B", StepResult.SUCCEEDED, 0, "b")));

        RunState cleaned = state.withMessages(1, String::toUpperCase);

        assertEquals(List.of("a", "B"), cleaned.results().stream().map(StepResult::message).toList());
        assertEquals(state, state.withMessages(5, String::toUpperCase));
    }
}
