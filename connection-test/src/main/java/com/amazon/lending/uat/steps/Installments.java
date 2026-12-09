/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;
import com.amazon.lending.model.RepaymentScheduleDetails;
import com.amazon.lending.model.RepaymentStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

final class Installments {
    static final int MAX = 3;
    private static final DateTimeFormatter DUE_DATE = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC);
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);

    private Installments() {
    }

    static List<Repayment> plan(Loan loan, Date fallbackCreatedOn) {
        LoanDetails details = Objects.requireNonNullElseGet(loan.getDetails(), LoanDetails::new);
        BigDecimal amount = Objects.requireNonNullElse(details.getAmount(), BigDecimal.ZERO);
        BigDecimal apr = Objects.requireNonNullElse(details.getApr(), BigDecimal.ZERO);
        int n = Math.max(1, Math.min(details.getTerm(), MAX));
        Instant base = Objects.requireNonNullElse(details.getCreatedOn(), fallbackCreatedOn).toInstant();

        BigDecimal principal = amount.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP);
        BigDecimal interest = amount.multiply(apr).divide(MONTHS, 2, RoundingMode.HALF_UP);
        List<Repayment> repayments = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            BigDecimal p = i < n ? principal : amount.subtract(principal.multiply(BigDecimal.valueOf(n - 1L)))
                    .setScale(2, RoundingMode.HALF_UP);
            repayments.add(Repayment.builder()
                    .dueOn(Date.from(base.atZone(ZoneOffset.UTC).plusMonths(i).toInstant()))
                    .principalDueAmount(p)
                    .interestDueAmount(interest)
                    .feeDueAmount(Cleanup.ZERO)
                    .totalDueAmount(p.add(interest))
                    .repaymentStatus(RepaymentStatus.UNPAID)
                    .build());
        }
        return repayments;
    }

    static Repayment paid(Repayment r, Date paidOn) {
        return Repayment.builder()
                .dueOn(r.getDueOn())
                .principalDueAmount(r.getPrincipalDueAmount())
                .interestDueAmount(r.getInterestDueAmount())
                .feeDueAmount(r.getFeeDueAmount())
                .totalDueAmount(r.getTotalDueAmount())
                .repaymentStatus(RepaymentStatus.PAID)
                .paidOn(paidOn)
                .principalPaidAmount(r.getPrincipalDueAmount())
                .interestPaidAmount(r.getInterestDueAmount())
                .feePaidAmount(r.getFeeDueAmount())
                .totalPaidAmount(r.getTotalDueAmount())
                .build();
    }

    static String summary(List<Repayment> repayments) {
        return IntStream.range(0, repayments.size()).mapToObj(i -> {
            Repayment r = repayments.get(i);
            return (i + 1) + " " + r.getRepaymentStatus() + " "
                    + plain(Objects.requireNonNullElse(r.getTotalPaidAmount(), BigDecimal.ZERO)) + "/"
                    + plain(r.getTotalDueAmount())
                    + (r.getDueOn() == null ? "" : " due " + DUE_DATE.format(r.getDueOn().toInstant()));
        }).collect(Collectors.joining("; "));
    }

    /** Whether {@code loan} has automated repayments (3PAR): Amazon collects its installments, not the partner. */
    static boolean automated(Loan loan) {
        return loan != null && loan.getDetails() != null
                && Boolean.TRUE.equals(loan.getDetails().getAutomatedRepaymentsEnabled());
    }

    static List<Repayment> of(RepaymentSchedule schedule) {
        return schedule.getDetails() == null || schedule.getDetails().getRepayments() == null
                ? List.of()
                : schedule.getDetails().getRepayments();
    }

    static RepaymentSchedule withRepayments(RepaymentSchedule schedule, List<Repayment> repayments) {
        RepaymentSchedule copy = Support.mapper().convertValue(schedule, RepaymentSchedule.class);
        copy.setDetails(RepaymentScheduleDetails.builder()
                .createdOn(schedule.getDetails().getCreatedOn()).repayments(repayments).build());
        return copy;
    }

    private static String plain(BigDecimal value) {
        return value == null ? "?" : value.stripTrailingZeros().toPlainString();
    }
}
