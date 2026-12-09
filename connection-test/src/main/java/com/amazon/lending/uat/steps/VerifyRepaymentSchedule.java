/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;
import com.amazon.lending.model.RepaymentStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;

/**
 * Reads the repayment schedule back and checks that installment 1 is PAID in full and the others are UNPAID; on a
 * 3PAR loan, that each is UNPAID, or PAID by Amazon.
 */
public final class VerifyRepaymentSchedule implements Step {
    private record Paid(String field, Function<Repayment, BigDecimal> paid, Function<Repayment, BigDecimal> due) {
    }

    private static final List<Paid> PAID_FIELDS = List.of(
            new Paid("principalPaidAmount", Repayment::getPrincipalPaidAmount, Repayment::getPrincipalDueAmount),
            new Paid("interestPaidAmount", Repayment::getInterestPaidAmount, Repayment::getInterestDueAmount),
            new Paid("feePaidAmount", Repayment::getFeePaidAmount, Repayment::getFeeDueAmount),
            new Paid("totalPaidAmount", Repayment::getTotalPaidAmount, Repayment::getTotalDueAmount));

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String id = Support.require(name(), "repaymentScheduleId", state.ids().repaymentScheduleId());
        RepaymentSchedule schedule = ctx.client().getRepaymentSchedule(id);
        List<Repayment> repayments = Installments.of(schedule);
        if (repayments.isEmpty()) {
            return Outcome.failed(state, "repayment schedule has no installments");
        }
        if (ChosenTerms.automated(state)) {
            // Nothing is reported paid on a 3PAR loan: each installment is UNPAID, or PAID by Amazon's collection.
            for (int i = 0; i < repayments.size(); i++) {
                RepaymentStatus status = repayments.get(i).getRepaymentStatus();
                if (status != RepaymentStatus.UNPAID && status != RepaymentStatus.PAID) {
                    return Outcome.failed(state, "installment " + (i + 1) + " repaymentStatus expected UNPAID (or"
                            + " PAID by Amazon), got " + status);
                }
            }
            return Outcome.ok(state, Installments.summary(repayments));
        }
        for (int i = 0; i < repayments.size(); i++) {
            Repayment r = repayments.get(i);
            RepaymentStatus expected = i == 0 ? RepaymentStatus.PAID : RepaymentStatus.UNPAID;
            if (r.getRepaymentStatus() != expected) {
                return Outcome.failed(state, "installment " + (i + 1) + " repaymentStatus expected " + expected
                        + ", got " + r.getRepaymentStatus());
            }
        }
        Repayment first = repayments.get(0);
        for (Paid f : PAID_FIELDS) {
            BigDecimal paid = f.paid().apply(first);
            BigDecimal due = f.due().apply(first);
            if (paid == null || due == null || paid.compareTo(due) != 0) {
                return Outcome.failed(state, "installment 1 " + f.field() + " expected " + due + ", got " + paid);
            }
        }
        return Outcome.ok(state, Installments.summary(repayments));
    }
}
