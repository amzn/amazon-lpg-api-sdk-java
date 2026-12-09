/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;

import java.util.Optional;

/**
 * {@code lockAccountAndConfirmApplication}, capturing the application's opaque {@code details.accountLockId}; a lost
 * answer is reconciled by GET. An application LPG confirmed and locked on approval passes, with no call.
 */
public final class LockAccountAndConfirm implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        if (Boolean.TRUE.equals(state.confirmedOnApproval())) {
            return Outcome.ok(state, "CONFIRMED and locked (by LPG " + ApproveApplication.DONE_BY_LPG + ")");
        }
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        Support.Transition<Application> locked = Support.transition(name(),
                () -> ctx.client().lockAccountAndConfirmApplication(applicationId),
                () -> ctx.client().getApplication(applicationId),
                a -> a.getApplicationStatus() == ApplicationStatus.CONFIRMED && lockId(a).isPresent());
        Application application = locked.value();
        Optional<String> accountLockId = lockId(application);
        if (accountLockId.isEmpty()) {
            return Outcome.failed(state, "missing details.accountLockId (application "
                    + application.getApplicationStatus() + "); an account lock may be held for this application");
        }
        return Support.noted(Support.check(state.withAccountLockId(accountLockId.get()), "application",
                ApplicationStatus.CONFIRMED, application.getApplicationStatus()), locked.note());
    }

    static Optional<String> lockId(Application application) {
        return Optional.ofNullable(application.getDetails()).map(ApplicationDetails::getAccountLockId)
                .filter(id -> !id.isBlank());
    }
}
