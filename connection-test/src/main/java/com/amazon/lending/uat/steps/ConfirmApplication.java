/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationStatus;

/**
 * {@code confirmApplication} as the simulated seller, expecting the application CONFIRMED; a lost answer is reconciled
 * by GET. An application LPG confirmed on approval passes, with no call.
 */
public final class ConfirmApplication implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        if (Boolean.TRUE.equals(state.confirmedOnApproval())) {
            return Outcome.ok(state, "CONFIRMED (by LPG " + ApproveApplication.DONE_BY_LPG + ")");
        }
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        Support.Transition<Application> application = Support.transition(name(),
                () -> ctx.client().confirmApplication(applicationId, Support.now(ctx)),
                () -> ctx.client().getApplication(applicationId),
                a -> a.getApplicationStatus() == ApplicationStatus.CONFIRMED);
        return Support.noted(Support.check(state, "application", ApplicationStatus.CONFIRMED,
                application.value().getApplicationStatus()), application.note());
    }
}
