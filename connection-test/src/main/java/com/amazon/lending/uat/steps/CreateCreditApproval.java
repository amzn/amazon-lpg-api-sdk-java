/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.uat.config.RunParameters;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code createCreditApproval} with the approved application's values, reconciling a lost answer by reading the
 * application.
 */
public final class CreateCreditApproval implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        Application application = ctx.client().getApplication(applicationId);
        CreditApproval ca;
        String recovered = "";
        try {
            ca = create(ctx, applicationId, application.getDetails());
        } catch (Exception first) {
            if (!Failures.answerLost(first)
                    || ctx.client().getApplication(applicationId).getApplicationStatus() != ApplicationStatus.CLOSED) {
                throw first;
            }
            try {
                ca = create(ctx, applicationId, application.getDetails());
            } catch (Exception second) {
                throw new StepFailedException(name(), ErrorHints.ANSWER_LOST + Failures.describe(first) + "), the"
                        + " application reads CLOSED, and creating again failed (" + Failures.describe(second) + ");"
                        + " cleanup finds the credit approval through applicationId=" + applicationId);
            }
            if (ca.getApplicationId() != null && !ca.getApplicationId().equals(applicationId)) {
                throw new StepFailedException(name(), ErrorHints.ANSWER_LOST + Failures.describe(first) + "), and"
                        + " creating again returned another application's credit approval; applicationId="
                        + applicationId);
            }
            recovered = " (answer lost: " + Failures.describe(first) + "; the application reads CLOSED, and creating"
                    + " again returned its credit approval)";
        }
        String creditApprovalId = Support.require(name(), "creditApprovalId", ca.getCreditApprovalId());
        if (ca.getApplicationId() != null && !ca.getApplicationId().equals(applicationId)) {
            throw new StepFailedException(name(), "LPG returned credit approval " + creditApprovalId + " of another"
                    + " application; applicationId=" + applicationId);
        }
        // LPG's approval decides the pricing; a rate the run chose but the approval lacks is said, not sent.
        boolean unrated = state.termsOr(ctx.parameters()).values().repaymentRate() != null && application.getDetails()
                != null && ChosenTerms.positiveRate(application.getDetails().getApprovedRepaymentRate()).isEmpty();
        return Support.noted(Support.check(state.withCreditApprovalId(creditApprovalId), "credit approval",
                CreditApprovalStatus.ACTIVE, ca.getCreditApprovalStatus()), recovered + (unrated ? " (LPG's approval"
                + " carries no repayment rate: the credit approval is priced by APR)" : ""));
    }

    static CreditApproval create(RunnerContext ctx, String applicationId, ApplicationDetails details)
            throws Exception {
        RunParameters.Terms terms = ctx.parameters().terms();
        ApplicationDetails d = Objects.requireNonNullElseGet(details, ApplicationDetails::new);
        int term = d.getApprovedTerm() > 0 ? d.getApprovedTerm() : terms.term();
        String termUnit = Objects.requireNonNullElse(d.getApprovedTermUnit(), terms.termUnit());
        BigDecimal apr = ChosenTerms.firstOf(d.getApprovedApr(), d.getApprovedInterest(), terms.apr()).orElseThrow();
        BigDecimal amount = Objects.requireNonNullElse(d.getApprovedAmount(), terms.amount());
        String currency = Objects.requireNonNullElse(d.getCurrency(), ctx.config().product().currency());
        // An application approved with a repayment rate gets one, and its APR as interest (the SDK's overload).
        Optional<BigDecimal> rate = ChosenTerms.positiveRate(d.getApprovedRepaymentRate());
        return rate.isEmpty() ? ctx.client().createCreditApproval(applicationId, term, termUnit, apr, amount, currency,
                terms.processingFee()) : ctx.client().createCreditApproval(applicationId, term, termUnit, rate.get(),
                Objects.requireNonNullElse(d.getApprovedInterest(), apr), amount, currency, terms.processingFee());
    }
}
