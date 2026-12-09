/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;
import com.amazon.lending.model.RepaymentStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Marks installment 1 PAID with {@code updateRepaymentSchedule}, reconciling a failed update by GET; on a 3PAR loan,
 * sends nothing, as Amazon collects its repayments.
 */
public final class PayInstallment implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String id = Support.require(name(), "repaymentScheduleId", state.ids().repaymentScheduleId());
        if (ChosenTerms.automated(state)) {
            return Outcome.skipped(state, "not sent: Amazon collects a 3PAR loan's repayments, so you report none"
                    + " paid");
        }
        RepaymentSchedule schedule = ctx.client().getRepaymentSchedule(id);
        List<Repayment> repayments = new ArrayList<>(Installments.of(schedule));
        if (repayments.isEmpty()) {
            return Outcome.failed(state, "repayment schedule has no installments");
        }
        if (firstStatus(schedule).filter(RepaymentStatus.PAID::equals).isPresent()) {
            return Outcome.ok(state, "installment 1 already PAID version=" + schedule.getVersion());
        }
        repayments.set(0, Installments.paid(repayments.get(0), Support.now(ctx)));
        RepaymentSchedule paid = Installments.withRepayments(schedule, repayments);

        Support.Transition<RepaymentSchedule> update = Support.transition(name(),
                () -> ctx.client().updateRepaymentSchedule(paid), () -> ctx.client().getRepaymentSchedule(id),
                s -> firstStatus(s).filter(RepaymentStatus.PAID::equals).isPresent());
        RepaymentSchedule updated = update.value();
        return Outcome.ok(state, "installment 1 sent PAID version=" + updated.getVersion() + " (LPG answered "
                + firstStatus(updated).map(Enum::name).orElse("no status") + ")" + update.note());
    }

    static Optional<RepaymentStatus> firstStatus(RepaymentSchedule schedule) {
        return Installments.of(schedule).stream().findFirst().map(Repayment::getRepaymentStatus);
    }
}
