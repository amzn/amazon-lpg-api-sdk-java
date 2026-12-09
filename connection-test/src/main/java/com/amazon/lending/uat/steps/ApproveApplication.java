/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.uat.config.RunParameters;

import java.util.Date;
import java.util.Optional;
import java.util.Set;

/**
 * {@code approveApplication} with the run's chosen terms and approval flags, setting {@code accountLockRequired} for
 * the state machine's lock Choice. An application LPG confirms as it approves it (and may lock) is marked so, with its
 * lock; the run's own confirm and lock steps then pass without a call.
 */
public final class ApproveApplication implements Step {
    /** What a confirm or lock step LPG did on approval says, with no call made. */
    public static final String DONE_BY_LPG = "on approval: no call";
    private static final Set<ApplicationStatus> APPROVED_OR_CONFIRMED = Set.of(ApplicationStatus.APPROVED,
            ApplicationStatus.CONFIRMED);

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        ChosenTerms.Values terms = state.termsOr(ctx.parameters()).values();
        RunParameters.Approval flags = ctx.parameters().approval();
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        Boolean automated = state.termsOr(ctx.parameters()).automatedRepayments();
        Support.Transition<Application> approved = Support.transition(name(), () -> approve(ctx, applicationId, terms,
                automated),
                () -> ctx.client().getApplication(applicationId),
                a -> APPROVED_OR_CONFIRMED.contains(a.getApplicationStatus()));
        Application application = approved.value();
        boolean lockRequired = Optional.ofNullable(application.getDetails())
                .map(ApplicationDetails::getAccountLockRequired).orElse(flags.accountLockRequired());
        if (!APPROVED_OR_CONFIRMED.contains(application.getApplicationStatus())) {
            return Support.noted(Support.check(state, "application", ApplicationStatus.APPROVED,
                    application.getApplicationStatus()), approved.note());
        }
        boolean confirmed = application.getApplicationStatus() == ApplicationStatus.CONFIRMED;
        Optional<String> lockId = confirmed ? LockAccountAndConfirm.lockId(application) : Optional.empty();
        RunState next = lockId.map(state::withAccountLockId).orElse(state).withAccountLockRequired(lockRequired);
        next = confirmed ? next.withConfirmedOnApproval() : next;
        Optional<String> problem = (confirmed ? confirmedProblem(lockRequired, lockId) : Optional.<String>empty())
                .or(() -> lockProblem(ctx, lockRequired));
        String done = confirmed ? "CONFIRMED (by LPG on approval" + (lockRequired ? ", with its account lock"
                : lockId.isPresent() ? ", naming a lock it does not require: cleanup unlocks it" : "") + ")"
                : ApplicationStatus.APPROVED.name();
        RunState after = next;
        return Support.noted(problem.map(m -> Outcome.failed(after, m)).orElseGet(() -> Outcome.ok(after, done)),
                approved.note());
    }

    /**
     * The approval, by the SDK overload for the product: by APR, or by repayment rate with the APR as interest; with
     * automatedRepaymentsEnabled only for an offer that requires automated repayments (else it must be absent).
     */
    private static Application approve(RunnerContext ctx, String id, ChosenTerms.Values t, Boolean automated)
            throws Exception {
        RunParameters.Approval f = ctx.parameters().approval();
        Date now = Support.now(ctx);
        if (t.repaymentRate() == null) {
            return automated == null ? ctx.client().approveApplication(id, now, t.term(), t.termUnit(), t.amount(),
                    t.apr(), f.accountLockRequired(), f.accountChangeRequired()) : ctx.client().approveApplication(id,
                    now, t.term(), t.termUnit(), t.amount(), t.apr(), f.accountLockRequired(),
                    f.accountChangeRequired(), automated);
        }
        return automated == null ? ctx.client().approveApplication(id, now, t.term(), t.termUnit(),
                t.repaymentRate(), t.amount(), t.apr(), f.accountLockRequired(), f.accountChangeRequired())
                : ctx.client().approveApplication(id, now, t.term(), t.termUnit(), t.repaymentRate(), t.amount(),
                        t.apr(), f.accountLockRequired(), f.accountChangeRequired(), automated);
    }

    /** Why the run cannot go on from LPG's lock answer: a lock the run asked for and LPG needs none, or a dead hook. */
    private static Optional<String> lockProblem(RunnerContext ctx, boolean lockRequired) {
        if (ctx.parameters().approval().accountLockRequired() && !lockRequired) {
            return Optional.of("the run asked for the account-lock path, and LPG's answer requires no lock");
        }
        return ctx.parameters().hookSkippedOn(lockRequired).map(step -> "LPG's answer requires an account lock, so"
                + " the hook on " + step + " would never fire");
    }

    /** Why a run cannot go on from an application LPG confirmed: a lock it requires and does not name. */
    private static Optional<String> confirmedProblem(boolean lockRequired, Optional<String> lockId) {
        return lockRequired && lockId.isEmpty() ? Optional.of("LPG confirmed the application on approval and"
                + " requires an account lock, but names none") : Optional.empty();
    }
}
