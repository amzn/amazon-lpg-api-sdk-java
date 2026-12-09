/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGForbiddenException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

class StepDispatcherTest {
    private static final long SLOW_MS = 50;
    private final RunnerContext ctx = TestContexts.context(mock(LendingPartnerGatewayClient.class));
    private final RunState before = RunState.empty()
            .withResult(new StepResult("Earlier", StepResult.SUCCEEDED, 0, "kept"));

    @Test
    void theDefaultStepsAreThePlannedOnes() {
        StepDispatcher steps = StepDispatcher.defaultSteps();
        assertInstanceOf(Preflight.class, steps.get("Preflight"));
        assertInstanceOf(Cleanup.class, steps.get(StepPlan.CLEANUP));
        assertInstanceOf(CleanupOnly.class, steps.get(StepPlan.CLEANUP_ONLY));
        StepPlan.stepNames().forEach(name -> assertEquals(name, steps.get(name).name()));
    }

    @Test
    void aRowCarriesTheIdItsStepCreated() {
        RunState next = StepDispatcher.execute("CreateOffer", step("CreateOffer",
                (c, s) -> Step.Outcome.ok(s.withOfferId("offer-1"), "OPEN")), ctx, before);

        assertEquals("offer-1", next.ids().offerId());
        assertEquals("offer-1", TestContexts.last(next).id());
        assertNull(next.failed());
    }

    @Test
    void failAfterStepTurnsThatStepsSuccessIntoAFailureAndKeepsItsId() {
        RunnerContext hooked = TestContexts.context(ctx.client(), Map.of("failAfterStep", "CreateOffer"));

        RunState next = StepDispatcher.execute("CreateOffer", step("CreateOffer",
                (c, s) -> Step.Outcome.ok(s.withOfferId("offer-1"), "OPEN")), hooked, before);

        assertTrue(next.failed());
        assertEquals("offer-1", next.ids().offerId());
        assertEquals(StepResult.FAILED, TestContexts.last(next).status());
        assertEquals("failAfterStep requested (OPEN)", TestContexts.last(next).message());
    }

    @Test
    void loseAnswerAfterStepDropsTheIdAndFails() {
        RunnerContext hooked = TestContexts.context(ctx.client(), Map.of("loseAnswerAfterStep", "CreateOffer",
                "failAfterStep", "CreateOffer"));

        RunState next = StepDispatcher.execute("CreateOffer", step("CreateOffer",
                (c, s) -> Step.Outcome.ok(s.withOfferId("offer-1"), "OPEN")), hooked, before);

        assertTrue(next.failed());
        assertNull(next.ids().offerId());
        assertNull(TestContexts.last(next).id());
        assertEquals("loseAnswerAfterStep requested (OPEN; offerId dropped)", TestContexts.last(next).message());
    }

    @Test
    void aHookLeavesOtherStepsAndOutcomesAlone() {
        RunnerContext hooked = TestContexts.context(ctx.client(), Map.of("failAfterStep", "InquireOffer",
                "loseAnswerAfterStep", "CreateLoan"));

        RunState other = StepDispatcher.execute("CreateOffer", step("CreateOffer",
                (c, s) -> Step.Outcome.ok(s.withOfferId("offer-1"), "OPEN")), hooked, before);
        RunState skipped = StepDispatcher.execute("InquireOffer", step("InquireOffer",
                (c, s) -> Step.Outcome.skipped(s, "why")), hooked, before);

        assertNull(other.failed());
        assertEquals(StepResult.SUCCEEDED, TestContexts.last(other).status());
        assertEquals(StepResult.SKIPPED, TestContexts.last(skipped).status());
    }

    @Test
    void cleanupsRowIsFailedWhenAnActionFailedAndItsRowsAreMasked() {
        RunnerContext hooked = TestContexts.context(ctx.client(), Map.of("failAfterStep", "CreateOffer"));
        RunState withOffer = before.withOfferId("offer-1");

        RunState next = StepDispatcher.execute(StepPlan.CLEANUP, step(StepPlan.CLEANUP, (c, s) -> Step.Outcome.ok(
                s.withResult(new StepResult("Cleanup.offer", StepResult.FAILED, 0,
                        "LPG said fake-merchant-token-1")).withCleanupFailed(true), "1 cleanup action(s) failed")),
                hooked, withOffer);

        assertNull(next.failed());
        assertTrue(next.cleanupFailed());
        assertEquals("LPG said <merchant token>", next.results().get(1).message());
        assertEquals("kept", next.results().get(0).message());
        StepResult row = TestContexts.last(next);
        assertEquals(StepResult.FAILED, row.status());
        assertNull(row.id());
    }

    @Test
    void theCleanupFlagAndTheFailedFlagEachBelongToTheirOwnKindOfStep() {
        RunState flagged = before.withCleanupFailed(true);

        RunState step = StepDispatcher.execute("Ping", step("Ping", (c, s) -> Step.Outcome.ok(s, "OK")), ctx, flagged);
        RunState cleanup = StepDispatcher.execute(StepPlan.CLEANUP, step(StepPlan.CLEANUP,
                (c, s) -> Step.Outcome.failed(s, "x")), ctx, before);

        assertEquals(StepResult.SUCCEEDED, TestContexts.last(step).status());
        assertNull(cleanup.failed());
        assertEquals(StepResult.FAILED, TestContexts.last(cleanup).status());
    }

    @Test
    void aCleanCleanupSucceeds() {
        RunState next = StepDispatcher.execute(StepPlan.CLEANUP_ONLY, step(StepPlan.CLEANUP_ONLY,
                (c, s) -> Step.Outcome.ok(s.withCleanupFailed(false), "clean")), ctx, before);

        assertNull(next.cleanupFailed());
        assertEquals(StepResult.SUCCEEDED, TestContexts.last(next).status());
    }

    @Test
    void aCleanupStepsFailedOutcomeSetsCleanupFailed() {
        RunState next = StepDispatcher.execute("Cleanup", step("Cleanup",
                (c, s) -> Step.Outcome.failed(s, "could not clean")), ctx, before);

        assertEquals(Boolean.TRUE, next.cleanupFailed());
        assertNull(next.failed());
        assertEquals(StepResult.FAILED, TestContexts.last(next).status());
    }

    @Test
    void aTokenThatStartsWithAnotherIsMaskedWhole() {
        assertEquals("<merchant token> and <merchant token>",
                StepDispatcher.masked("token-ab and token-a", List.of("token-a", "token-ab")));
    }

    @Test
    void aMessageEndingInPartOfATokenHasThatPartMasked() {
        assertEquals("cut at <merchant token>", StepDispatcher.masked("cut at token-a", List.of("token-ab")));
        assertEquals("ends in tok", StepDispatcher.masked("ends in tok", List.of("token-ab")));
        assertEquals("ends in <merchant token>", StepDispatcher.masked("ends in toke", List.of("token-ab")));
    }

    @Test
    void anLpgErrorThatQuotesATokenIsMasked() {
        StepFailedException thrown = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Ping",
                step("Ping", (c, s) -> {
                    throw new LPGForbiddenException("403", LpgErrors.http(403,
                            "{\"message\":\"no access for fake-merchant-token-0\"}"));
                }), ctx, before));

        assertEquals("Ping failed: LPGForbiddenException status=403 message=no access for <merchant token>",
                thrown.getMessage());
    }

    @Test
    void everyMessageIsMaskedForTheSecretsMerchantTokens() {
        RunState ok = StepDispatcher.execute("Ping", step("Ping",
                (c, s) -> Step.Outcome.ok(s, "fake-merchant-token-0 and fake-merchant-token-1")), ctx, before);
        StepFailedException thrown = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Ping",
                step("Ping", (c, s) -> {
                    throw new StepFailedException("Ping", "no fake-merchant-token-0");
                }), ctx, before.withOfferId("offer-1")));

        assertEquals("<merchant token> and <merchant token>", TestContexts.last(ok).message());
        assertEquals("no <merchant token>", thrown.result().message());
        RunState none = StepDispatcher.execute("Ping", step("Ping", (c, s) -> Step.Outcome.ok(s, null)), ctx, before);
        assertNull(TestContexts.last(none).message());
    }

    @Test
    void aFailureNamesTheResourceItsStepActedOn() {
        StepFailedException e = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("InquireOffer",
                step("InquireOffer", (c, s) -> {
                    throw new IOException("x");
                }), ctx, before.withOfferId("offer-1")));

        assertEquals("offer-1", e.result().id());
    }

    @Test
    void elapsedIsInMilliseconds() {
        long ms = StepDispatcher.elapsedMs(System.nanoTime() - 2_000_000_000L);

        assertTrue(ms >= 2000 && ms < 3000, String.valueOf(ms));
    }

    @Test
    void anUnknownStepIsNamed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StepDispatcher.defaultSteps().get("DeleteEverything"));

        assertEquals("Unknown step: DeleteEverything", e.getMessage());
    }

    @Test
    void registersByNameAndRefusesTwoStepsWithOneName() {
        Step step = new Preflight();

        assertSame(step, StepDispatcher.of(List.of(step)).get("Preflight"));
        assertThrows(IllegalStateException.class, () -> StepDispatcher.of(List.of(step, new Preflight())));
    }

    @Test
    void aStepAfterAFailureAddsNoRowAndMakesNoClientCall() {
        StepDispatcher steps = StepDispatcher.defaultSteps();
        RunState failed = before.withOfferId("offer-1").withApplicationId("application-1")
                .withResult(new StepResult("CreateApplication", StepResult.FAILED, 0, "no")).withFailed();
        List<String> passing = StepPlan.stepNames(); // every step but cleanup
        assertTrue(passing.containsAll(List.of(StepPlan.PREFLIGHT, "CreateOffer", "StartReject", "ReportLoanData")));

        passing.forEach(name -> assertSame(failed, steps.run(steps.get(name), ctx, failed), name));
        verifyNoInteractions(ctx.client());
    }

    @Test
    void cleanupAfterAFailureStillRunsAndKeepsTheRunFailed() {
        RunState failed = before.withOfferId("offer-1").withFailed();
        for (String name : List.of(StepPlan.CLEANUP, StepPlan.CLEANUP_ONLY)) {
            StepDispatcher steps = StepDispatcher.of(List.of(step(name, (c, s) -> Step.Outcome.ok(s, "clean"))));

            RunState out = steps.run(steps.get(name), ctx, failed);

            assertEquals(List.of("Earlier", name), out.results().stream().map(StepResult::step).toList());
            assertTrue(out.hasFailed(), name);
        }
    }

    @Test
    void aScenarioStartPassesAFailureOnAndStillRefusesAFailedCleanup() {
        StepDispatcher steps = StepDispatcher.defaultSteps();
        Step start = steps.get(ScenarioStart.stepName(StepPlan.REJECT));
        RunState failed = runId("r-happy").withOfferId("offer-1").withFailed();

        RunState passed = steps.run(start, ctx, failed);

        assertTrue(passed.hasFailed(), "the failure stays, so the run stops before the next scenario");
        assertEquals("r-happy", passed.runId());
        assertEquals("offer-1", passed.ids().offerId());
        StepFailedException e = assertThrows(StepFailedException.class,
                () -> steps.run(start, ctx, runId("r-happy").withCleanupFailed(true)));
        assertTrue(e.getMessage().contains("did not clean up"), e.getMessage());
    }

    @Test
    void aHookFiresOnTheStepItNamesAndTheStepsAfterItPassThrough() {
        RunnerContext hooked = TestContexts.context(ctx.client(), Map.of("failAfterStep", "CreateOffer"));
        StepDispatcher steps = StepDispatcher.of(List.of(
                step("CreateOffer", (c, s) -> Step.Outcome.ok(s.withOfferId("offer-1"), "OPEN")),
                step("InquireOffer", (c, s) -> {
                    throw new AssertionError("passes through");
                })));

        RunState failed = steps.run(steps.get("CreateOffer"), hooked, before);
        RunState after = steps.run(steps.get("InquireOffer"), hooked, failed);

        assertTrue(failed.hasFailed());
        assertEquals("failAfterStep requested (OPEN)", TestContexts.last(failed).message());
        assertSame(failed, after);
        // A hook on a step that passes through does nothing either: no row, and no id dropped.
        RunnerContext onPassing = TestContexts.context(ctx.client(), Map.of("failAfterStep", "CreateOffer",
                "loseAnswerAfterStep", "CreateOffer"));
        assertSame(failed, steps.run(steps.get("CreateOffer"), onPassing, failed));
        assertEquals("offer-1", failed.ids().offerId());
    }

    @Test
    void aSucceedingStepAppendsItsRow() {
        StepDispatcher steps = StepDispatcher.of(List.of(step("Ping", (c, s) -> Step.Outcome.ok(s, "OK"))));
        RunState out = steps.run(steps.get("Ping"), ctx, before);

        assertNull(out.failed());
        assertEquals("kept", out.results().get(0).message());
        StepResult row = out.results().get(1);
        assertEquals("Ping", row.step());
        assertEquals(StepResult.SUCCEEDED, row.status());
        assertEquals("OK", row.message());
        assertEquals(Support.iso(TestContexts.NOW), row.at());
    }

    @Test
    void aFailedOutcomeMarksTheStateFailed() {
        RunState out = StepDispatcher.execute("Mismatch",
                step("Mismatch", (c, s) -> Step.Outcome.failed(s, "status expected OPEN, got CLOSED")), ctx, before);

        assertTrue(out.failed());
        assertEquals(StepResult.FAILED, out.results().get(1).status());
        assertEquals("status expected OPEN, got CLOSED", out.results().get(1).message());
    }

    @Test
    void aSkippedOutcomeIsNotAFailure() {
        RunState out = StepDispatcher.execute("Skip", step("Skip", (c, s) -> Step.Outcome.skipped(s, "why")), ctx,
                before);

        assertNull(out.failed());
        assertEquals(StepResult.SKIPPED, out.results().get(1).status());
    }

    @Test
    void aStepsOwnFailureGetsItsDurationAndTime() {
        StepFailedException e = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Ping",
                step("Ping", (c, s) -> {
                    throw new StepFailedException("Ping", "missing roleArn");
                }), ctx, before));

        assertEquals("Ping failed: missing roleArn", e.getMessage());
        assertEquals(Support.iso(TestContexts.NOW), e.result().at());
    }

    @Test
    void rowsCarryTheTimeTheStepTook() {
        RunState out = StepDispatcher.execute("Slow", step("Slow", (c, s) -> {
            Thread.sleep(SLOW_MS);
            return Step.Outcome.ok(s, "OK");
        }), ctx, before);
        StepFailedException e = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Slow",
                step("Slow", (c, s) -> {
                    Thread.sleep(SLOW_MS);
                    throw new StepFailedException("Slow", "late");
                }), ctx, before));

        assertTrue(out.results().get(1).durationMs() >= SLOW_MS, String.valueOf(out.results().get(1).durationMs()));
        assertTrue(e.result().durationMs() >= SLOW_MS, String.valueOf(e.result().durationMs()));
    }

    @Test
    void anInterruptedStepFailsAndKeepsTheInterrupt() {
        StepFailedException e = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Wait",
                step("Wait", (c, s) -> {
                    throw new InterruptedException("stop");
                }), ctx, before));

        assertTrue(Thread.interrupted(), "the interrupt flag is set again (and cleared here)");
        assertEquals("Wait failed: InterruptedException", e.getMessage());
    }

    @Test
    void anyOtherExceptionIsDescribed() {
        StepFailedException e = assertThrows(StepFailedException.class, () -> StepDispatcher.execute("Ping",
                step("Ping", (c, s) -> {
                    throw new IOException("response body with payload");
                }), ctx, before));

        assertEquals("Ping failed: IOException", e.getMessage());
        assertEquals(new StepResult("Ping", StepResult.FAILED, e.result().durationMs(), "IOException",
                Support.iso(TestContexts.NOW), null), e.result());
        assertFalse(Thread.currentThread().isInterrupted(), "only an interrupt sets the flag");
    }

    @FunctionalInterface
    private interface Body {
        Step.Outcome run(RunnerContext ctx, RunState state) throws Exception;
    }

    private RunState runId(String runId) {
        return new RunState(runId, RunState.Ids.NONE, null, null, null, before.results());
    }

    private static Step step(String name, Body body) {
        return new Step() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Outcome run(RunnerContext ctx, RunState state) throws Exception {
                return body.run(ctx, state);
            }
        };
    }
}
