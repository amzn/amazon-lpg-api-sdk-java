/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationStatus;

/**
 * {@code receiveApplication} with the run's chosen terms, expecting the application RECEIVED and reconciling a lost
 * answer by GET.
 */
public final class ReceiveApplication implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        ChosenTerms.Values terms = state.termsOr(ctx.parameters()).values();
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        // A product priced by a repayment rate gets the rate, and its APR as interest (the SDK's overload for it).
        Support.Transition<Application> application = Support.transition(name(), () -> terms.repaymentRate() == null
                ? ctx.client().receiveApplication(applicationId, Support.now(ctx), terms.term(), terms.termUnit(),
                        terms.amount(), terms.apr())
                : ctx.client().receiveApplication(applicationId, Support.now(ctx), terms.term(), terms.termUnit(),
                        terms.repaymentRate(), terms.amount(), terms.apr()),
                () -> ctx.client().getApplication(applicationId),
                a -> a.getApplicationStatus() == ApplicationStatus.RECEIVED);
        return Support.noted(Support.check(state, "application", ApplicationStatus.RECEIVED,
                application.value().getApplicationStatus()), application.note());
    }
}
