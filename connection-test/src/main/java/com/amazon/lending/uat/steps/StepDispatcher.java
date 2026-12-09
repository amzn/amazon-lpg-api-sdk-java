/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.uat.config.RunParameters;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** Maps step names to steps and runs one, recording its result with merchant tokens masked. */
public final class StepDispatcher {
    static final String FAIL_AFTER_STEP = "failAfterStep requested";
    /** How the loseAnswerAfterStep hook's row starts; the seller view reads a CreateOffer row of it as a lost offer. */
    public static final String LOSE_ANSWER = "loseAnswerAfterStep requested";
    static final String MASKED_TOKEN = "<merchant token>";
    static final int MIN_PARTIAL_TOKEN = 4;

    private final Map<String, Step> steps;

    private StepDispatcher(Map<String, Step> byName) {
        this.steps = Map.copyOf(byName);
    }

    /** Returns a dispatcher with every plan step, Cleanup and CleanupOnly. */
    public static StepDispatcher defaultSteps() {
        return of(List.of(new Preflight(), new CreateOffer(), new InquireOffer(), new CreateApplication(),
                new ReceiveApplication(), new ApproveApplication(), new ConfirmApplication(),
                new LockAccountAndConfirm(), new ConfirmAccountLock(), new CreateCreditApproval(), new CreateLoan(),
                new CreateRepaymentSchedule(), new PayInstallment(), new VerifyRepaymentSchedule(),
                new GetRepaymentDetail(), new ReportLoanData(), EndApplication.reject(),
                new VerifyEnded(ApplicationStatus.REJECTED), EndApplication.abandon(),
                new VerifyEnded(ApplicationStatus.ABANDONED), new Cleanup(), new CleanupOnly(),
                new ScenarioStart(StepPlan.HAPPY), new ScenarioStart(StepPlan.REJECT),
                new ScenarioStart(StepPlan.ABANDON), new StartFromId()));
    }

    /** A dispatcher over the given steps, each under its {@link Step#name()}. */
    public static StepDispatcher of(List<Step> steps) {
        return new StepDispatcher(steps.stream().collect(Collectors.toMap(Step::name, step -> step)));
    }

    /** Returns the step registered under this name. */
    public Step get(String name) {
        Step step = steps.get(name);
        if (step == null) {
            throw new IllegalArgumentException("Unknown step: " + name);
        }
        return step;
    }

    /** Runs a step this dispatcher returned from {@link #get}; one that {@link #passesThrough} returns the state as is. */
    public RunState run(Step step, RunnerContext ctx, RunState state) {
        if (passesThrough(step.name(), state)) {
            return state;
        }
        return execute(step.name(), step, ctx, state);
    }

    /**
     * Whether the step is skipped without a row: it is not a cleanup step, and the run has failed or the partner's
     * resource a run from an LPG id starts from has done it already. A cleanup step always runs.
     */
    public static boolean passesThrough(String name, RunState state) {
        return !StepResult.isCleanupStep(name) && (state.hasFailed() || state.doneSteps().contains(name));
    }

    static RunState execute(String name, Step step, RunnerContext ctx, RunState state) {
        long start = System.nanoTime();
        UnaryOperator<String> mask = message -> message == null ? null : masked(message, ctx.config().merchantTokens());
        Step.Outcome outcome;
        try {
            outcome = step.run(ctx, state);
        } catch (StepFailedException e) {
            throw e.finished(name, elapsedMs(start), ctx.clock().instant(), mask, state.idFor(name).orElse(null));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                // The step fails, but whoever interrupted the thread must still see it.
                Thread.currentThread().interrupt();
            }
            throw new StepFailedException(name, e).finished(name, elapsedMs(start), ctx.clock().instant(), mask,
                    state.idFor(name).orElse(null));
        }
        boolean cleanup = StepResult.isCleanupStep(name);
        if (!cleanup && StepResult.SUCCEEDED.equals(outcome.status())) {
            outcome = hooked(name, outcome, ctx.parameters().hooks());
        }
        boolean failed = !cleanup && StepResult.FAILED.equals(outcome.status());
        // A cleanup step's FAILED outcome ends the run in CleanupFailed.
        boolean cleanupFailed = cleanup
                && (outcome.state().hasCleanupFailed() || StepResult.FAILED.equals(outcome.status()));
        String status = cleanupFailed ? StepResult.FAILED : outcome.status();
        // Masks every row the step added, not just its own.
        RunState produced = outcome.state().withMessages(state.results().size(), mask);
        RunState next = produced;
        if (failed) {
            next = produced.withFailed();
        } else if (cleanupFailed) {
            next = produced.withCleanupFailed(true);
        }
        return next.withResult(new StepResult(name, status, elapsedMs(start), mask.apply(outcome.message()))
                .withId(next.idFor(name).orElse(null)).finishedAt(ctx.clock().instant()));
    }

    /** Turns a step's success into a failure when a test hook names the step. */
    private static Step.Outcome hooked(String name, Step.Outcome outcome, RunParameters.Hooks hooks) {
        if (hooks.loseAnswerAfterStep().filter(name::equals).isPresent()) {
            String field = RunState.ID_BY_STEP.get(name);
            return Step.Outcome.failed(outcome.state().withoutId(field),
                    LOSE_ANSWER + " (" + outcome.message() + "; " + field + " dropped)");
        }
        if (hooks.failAfterStep().filter(name::equals).isPresent()) {
            return Step.Outcome.failed(outcome.state(), FAIL_AFTER_STEP + " (" + outcome.message() + ")");
        }
        return outcome;
    }

    static String masked(String message, List<String> tokens) {
        String out = message;
        // Longest first, so a token that starts with another is replaced whole.
        List<String> longestFirst = tokens.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (String token : longestFirst) {
            out = out.replace(token, MASKED_TOKEN);
        }
        // A capped message can end in the first part of a token.
        for (String token : longestFirst) {
            for (int k = token.length() - 1; k >= MIN_PARTIAL_TOKEN; k--) {
                if (out.endsWith(token.substring(0, k))) {
                    return out.substring(0, out.length() - k) + MASKED_TOKEN;
                }
            }
        }
        return out;
    }

    /** Milliseconds since {@code start}, a {@link System#nanoTime} reading. */
    public static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
