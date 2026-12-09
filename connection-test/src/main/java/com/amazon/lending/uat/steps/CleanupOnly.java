/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Locale;
import java.util.regex.Pattern;

/** Step that cleans up a crashed or failed run from an operator input holding its runId and validated resource ids. */
public final class CleanupOnly implements Step {
    static final String NO_IDS = "no ids to clean; copy the runId and ids from the run's Fail cause or last task"
            + " output";

    /** A run id: the execution name, a UUID, then the scenario. */
    static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9_-]{1,80}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}"
            + "-[0-9a-f]{12}-(" + String.join("|", StepPlan.ALL_SCENARIOS) + ")");
    private static final int MAX_ID = 200;
    private final Cleanup cleanup = new Cleanup();

    @Override
    public Outcome run(RunnerContext ctx, RunState state) {
        // A schedule id alone gives cleanup nothing to act on.
        if (state.ids().with("repaymentScheduleId", null).none()) {
            throw new StepFailedException(name(), NO_IDS);
        }
        for (String field : RunState.ID_BY_STEP.values()) {
            if (state.ids().get(field).filter(id -> !idForm(field).matcher(id).matches()).isPresent()) {
                throw new StepFailedException(name(), field + " is not an LPG " + kind(field) + " id (not shown)");
            }
        }
        if (state.runId() != null && !RUN_ID.matcher(state.runId()).matches()) {
            throw new StepFailedException(name(), "runId is not a run's id (not shown)");
        }
        // A false accountLockRequired in hand-typed input must not switch off the lock search; a true one is kept.
        Boolean lock = Boolean.TRUE.equals(state.accountLockRequired()) ? Boolean.TRUE : null;
        RunState input = new RunState(state.runId(), state.ids(), lock, state.failed(), state.cleanupFailed(),
                state.results());
        return cleanup.run(ctx, input);
    }

    private static String kind(String field) {
        return field.substring(0, field.length() - "Id".length()).toLowerCase(Locale.ROOT);
    }

    /** The expected form of an id for {@code field}: lending prefix, kind, marketplace, then the token text. */
    static Pattern idForm(String field) {
        return Pattern.compile(Pattern.quote(Failures.TOKEN_PREFIX + kind(field) + ".") + "[a-z]{2}\\.[A-Za-z0-9._-]{1,"
                + MAX_ID + "}");
    }
}
