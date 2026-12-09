/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Locale;
import java.util.Optional;

/**
 * The first step of every scenario, which gives the scenario its own run id and clears the previous scenario's ids; a
 * run from an LPG id keeps its ids and what Start from id found, as it has one scenario, on the partner's resources.
 */
public final class ScenarioStart implements Step {
    private static final String PREFIX = "Start";

    private final String scenario;

    /** The start step of {@code scenario}. */
    public ScenarioStart(String scenario) {
        this.scenario = scenario;
    }

    /** The step name for {@code scenario}, such as {@code StartReject} for {@code reject}. */
    public static String stepName(String scenario) {
        return PREFIX + scenario.substring(0, 1).toUpperCase(Locale.ROOT) + scenario.substring(1);
    }

    /** The scenario a start step begins; empty for any other step name. */
    public static Optional<String> scenarioOf(String step) {
        return StepPlan.ALL_SCENARIOS.stream().filter(name -> stepName(name).equals(step)).findFirst();
    }

    /** Whether a report hides a row: a scenario's start row, unless it failed. */
    public static boolean hidden(String step, String status) {
        return scenarioOf(step).isPresent() && !StepResult.FAILED.equals(status);
    }

    @Override
    public String name() {
        return stepName(scenario);
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState state) {
        String runId = Support.require(name(), "runId", state.runId());
        // A failed run passes through StepDispatcher.run before this, so the failed check guards a direct call;
        // either way a failure is never cleared.
        if (state.failed() != null || state.cleanupFailed() != null) {
            throw new StepFailedException(name(), "the previous scenario failed or did not clean up");
        }
        // Strip the previous scenario's suffix, once: r-happy → r-reject.
        String base = StepPlan.ALL_SCENARIOS.stream().map(name -> "-" + name).filter(runId::endsWith).findFirst()
                .map(suffix -> runId.substring(0, runId.length() - suffix.length())).orElse(runId);
        // A run from an id has one scenario, on the partner's resources: their ids, what was found and its terms stay.
        RunState next = state.fromId() == null
                ? new RunState(base + "-" + scenario, RunState.Ids.NONE, null, null, null, state.results())
                : new RunState(base + "-" + scenario, state.ids(), new RunState.Flags(state.accountLockRequired(),
                        null, null), state.results(), state.fromId(), state.terms());
        return Outcome.ok(next, "scenario " + scenario);
    }
}
