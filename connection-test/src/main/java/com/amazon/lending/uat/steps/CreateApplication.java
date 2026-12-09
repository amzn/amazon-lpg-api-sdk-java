/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationStatus;

/**
 * The {@code createApplication} step, which retries once on a lost answer and refuses an answer that names another
 * offer.
 */
public final class CreateApplication implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String offerId = Support.require(name(), "offerId", state.ids().offerId());
        Support.Transition<Application> created;
        try {
            created = Support.resendLost(name(), () -> ctx.client().createApplication(offerId, Support.now(ctx)));
        } catch (StepFailedException unknown) {
            // Both sends failed: name the offerId so cleanup can find an application that may exist.
            throw new StepFailedException(name(), unknown.result().message() + "; an application may exist for offerId="
                    + offerId);
        }
        Application application = created.value();
        String applicationId = Support.require(name(), "applicationId", application.getApplicationId());
        if (application.getOfferId() != null && !application.getOfferId().equals(offerId)) {
            throw new StepFailedException(name(), "LPG returned application " + applicationId + " of another offer"
                    + created.note() + "; offerId=" + offerId);
        }
        return Support.noted(Support.check(state.withApplicationId(applicationId), "application",
                ApplicationStatus.CREATED, application.getApplicationStatus()), created.note());
    }
}
