/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.model.LoanRepaymentDetail;

/**
 * Repayments step 4, informational: {@code getLoanRepaymentDetail(loanId)}, which never fails the run and counts for no
 * check. On a 3PAR loan it is the evidence of Amazon's collection: none yet (a test endpoint may collect none) passes.
 */
public final class GetRepaymentDetail implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) {
        String loanId = Support.require(name(), "loanId", state.ids().loanId());
        boolean automated = ChosenTerms.automated(state);
        String none = automated ? "none yet" : "none";
        String shown = "Amazon-collected repayments (" + (automated ? "3PAR" : "informational") + "): ";
        try {
            LoanRepaymentDetail detail = ctx.client().getLoanRepaymentDetail(loanId);
            int count = detail == null || detail.getRepayments() == null ? 0 : detail.getRepayments().size();
            return Outcome.ok(state, shown + (count == 0 ? none : count));
        } catch (Exception e) {
            boolean notFound = e instanceof LPGRequestException lpg && Failures.lpgAnswered(lpg, 404);
            if (notFound && automated) {
                return Outcome.ok(state, shown + none + " (404: " + Failures.describe(e) + ")");
            }
            return Outcome.skipped(state, (notFound ? "none (404)" : "unavailable") + ": " + Failures.describe(e));
        }
    }
}
