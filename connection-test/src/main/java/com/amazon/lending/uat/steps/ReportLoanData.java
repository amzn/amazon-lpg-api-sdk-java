/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.model.CreateLenderLoanDataRequest;
import com.amazon.lending.model.LenderLoanAggregatedData;
import com.amazon.lending.model.LenderLoanData;
import com.amazon.lending.model.LenderLoanSnapshotData;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.uat.config.Product;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;

/**
 * {@code createLenderLoanData} with a minimal valid payload for this run's loan, retried once with the same request
 * when the answer is lost.
 */
public final class ReportLoanData implements Step {
    static final String CREATED_BY = "lpg-uat-runner";
    static final String MISMATCH = "LPG returned a loan data record that does not match this run's loan; it is not"
            + " used. Re-run.";

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        if (ctx.parameters().scope().skipReporting()) {
            return Outcome.skipped(state, "skipReporting");
        }
        Product product = ctx.config().product();
        String loanId = Support.require(name(), "loanId", state.ids().loanId());
        Loan loan = ctx.client().getLoan(loanId);
        if (loan.getLoanStatus() != LoanStatus.ACTIVE) {
            return Support.check(state, "loan", LoanStatus.ACTIVE, loan.getLoanStatus());
        }

        Instant snapshot = ctx.clock().instant().minus(1, ChronoUnit.MINUTES);
        Instant end = snapshot.truncatedTo(ChronoUnit.DAYS);
        Instant createdOn = Optional.ofNullable(loan.getDetails()).map(LoanDetails::getCreatedOn).map(Date::toInstant)
                .orElse(end).truncatedTo(ChronoUnit.DAYS);
        Instant start = createdOn.isAfter(end) ? end : createdOn;

        CreateLenderLoanDataRequest request = CreateLenderLoanDataRequest.builder()
                .idempotencyKey(Support.idempotencyKey(ctx, state.runId(), name()))
                .loanId(loanId)
                .marketplaceCountry(product.marketplace())
                .partnerCode(product.partnerCode())
                .productCode(product.productCode())
                .currencyCode(Optional.ofNullable(loan.getDetails()).map(LoanDetails::getCurrency)
                        .orElse(product.currency()))
                .snapshotDate(Date.from(snapshot))
                .createdBy(CREATED_BY)
                .lenderLoanSnapshotData(LenderLoanSnapshotData.builder().loanStatus(LoanStatus.ACTIVE).build())
                .lenderLoanAggregatedData(LenderLoanAggregatedData.builder()
                        .aggregationIntervalStartDate(Date.from(start))
                        .aggregationIntervalEndDate(Date.from(end))
                        .build())
                .build();
        LenderLoanData data;
        try {
            data = ctx.client().createLenderLoanData(request);
        } catch (Exception first) {
            if (!Failures.answerLost(first)) {
                throw first;
            }
            // Same request and interval; a retry that finds the interval already reported counts as reported.
            try {
                data = ctx.client().createLenderLoanData(request);
            } catch (LPGRequestException e) {
                if (Failures.lpgSays(e, 400, ErrorTexts.OVERLAP)) {
                    return Outcome.ok(state, "REPORTED (" + Failures.describe(first)
                            + "; the retry found it reported)");
                }
                throw e;
            }
            return reported(state, data, " (retried: " + Failures.describe(first) + ")");
        }
        return reported(state, data, "");
    }

    private static Outcome reported(RunState state, LenderLoanData data, String note) {
        if (data.getLoanId() != null && !data.getLoanId().equals(state.ids().loanId())) {
            return Outcome.failed(state, MISMATCH);
        }
        return Outcome.ok(state, "REPORTED lenderLoanDataId=" + data.getLenderLoanDataId() + note);
    }
}
