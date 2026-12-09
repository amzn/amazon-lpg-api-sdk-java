/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Loan;
import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;

import java.util.Date;
import java.util.List;

/**
 * Repayments step 1: {@code createRepaymentSchedule} with {@link Installments#plan}, keeping the schedule id in the
 * state before any check, and the loan's 3PAR flag in its terms (read once here; the later steps go by it).
 */
public final class CreateRepaymentSchedule implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String loanId = Support.require(name(), "loanId", state.ids().loanId());
        Loan loan = ctx.client().getLoan(loanId);
        Date now = Support.now(ctx);
        List<Repayment> planned = Installments.plan(loan, now);
        Support.Transition<RepaymentSchedule> created = Support.resendLost(name(),
                () -> ctx.client().createRepaymentSchedule(loanId, now, planned));
        RepaymentSchedule schedule = created.value();
        String id = Support.require(name(), "repaymentScheduleId", schedule.getRepaymentScheduleId());
        if (schedule.getLoanId() != null && !schedule.getLoanId().equals(loanId)) {
            throw new StepFailedException(name(), "LPG returned repayment schedule " + id + " of another loan"
                    + created.note() + "; loanId=" + loanId);
        }
        RunState next = state.withRepaymentScheduleId(id);
        if (Installments.automated(loan) && !ChosenTerms.automated(next)) {
            ChosenTerms terms = next.termsOr(ctx.parameters());
            next = next.withTerms(new ChosenTerms(terms.values(), terms.from(), true));
        }
        int got = Installments.of(schedule).size();
        if (got != planned.size()) {
            return Outcome.failed(next, "repayment schedule has " + got + " installment(s), expected "
                    + planned.size());
        }
        return Outcome.ok(next, "CREATED repaymentScheduleId=" + id + " installments=" + got + created.note());
    }
}
