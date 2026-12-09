/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.CreditApprovalDetails;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.uat.config.Product;
import com.amazon.lending.uat.config.RunParameters;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code createLoan(Loan)} with a full loan built from the credit approval's values, sent once more with the same
 * request when the answer is lost.
 */
public final class CreateLoan implements Step {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC);

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String creditApprovalId = Support.require(name(), "creditApprovalId", state.ids().creditApprovalId());
        Loan request = request(ctx, state.runId(), creditApprovalId,
                ctx.client().getCreditApproval(creditApprovalId).getDetails());
        Support.Transition<Loan> created = Support.resendLost(name(), () -> ctx.client().createLoan(request));
        Loan loan = created.value();
        String loanId = Support.require(name(), "loanId", loan.getLoanId());
        if (loan.getCreditApprovalId() != null && !loan.getCreditApprovalId().equals(creditApprovalId)) {
            throw new StepFailedException(name(), "LPG returned loan " + loanId + " of another credit approval"
                    + created.note() + "; creditApprovalId=" + creditApprovalId);
        }
        Outcome checked = Support.check(state.withLoanId(loanId), "loan", LoanStatus.ACTIVE, loan.getLoanStatus());
        return Support.noted(checked, (checked.status().equals(StepResult.SUCCEEDED) ? maturity(loan, request) : "")
                + created.note());
    }

    /** When the loan matures, in words: as LPG's answer says, else as the request said. */
    private static String maturity(Loan loan, Loan request) {
        Date answered = Optional.ofNullable(loan.getDetails()).map(LoanDetails::getMatureOn).orElse(null);
        Date matures = answered == null ? request.getDetails().getMatureOn() : answered;
        return " (matures " + DAY.format(matures.toInstant()) + (answered == null ? ", as sent)" : ")");
    }

    /**
     * {@code made} plus {@code term} {@code termUnit}s (DAY, WEEK or MONTH, in any case), in UTC: when a loan made then
     * matures; empty for a unit this tool does not know.
     */
    static Optional<Date> maturity(Instant made, int term, String termUnit) {
        ZonedDateTime now = made.atZone(ZoneOffset.UTC);
        return Optional.ofNullable(switch (unit(termUnit)) {
            case "DAY" -> now.plusDays(term);
            case "WEEK" -> now.plusWeeks(term);
            case "MONTH" -> now.plusMonths(term);
            default -> null;
        }).map(matures -> Date.from(matures.toInstant()));
    }

    /** LPG's term unit as this tool names it (DAY, WEEK or MONTH): LPG may give it in any case. */
    static String unit(String termUnit) {
        return termUnit.toUpperCase(Locale.ROOT);
    }

    /**
     * The loan request for {@code creditApprovalId} with this run's key; cleanup sends it again to find a loan whose
     * create answer was lost.
     */
    static Loan request(RunnerContext ctx, String runId, String creditApprovalId, CreditApprovalDetails details) {
        Product product = ctx.config().product();
        RunParameters.Terms terms = ctx.parameters().terms();
        CreditApprovalDetails ca = Objects.requireNonNullElseGet(details, CreditApprovalDetails::new);
        int term = ca.getTerm() > 0 ? ca.getTerm() : terms.term();
        String termUnit = Objects.requireNonNullElse(ca.getTermUnit(), terms.termUnit());
        Instant made = ctx.clock().instant();
        Optional<BigDecimal> rate = ChosenTerms.positiveRate(ca.getRepaymentRate());
        return Loan.builder()
                .partnerCode(product.partnerCode())
                .productCode(product.productCode())
                .marketplaceCountry(product.marketplace())
                .creditApprovalId(creditApprovalId)
                .loanStatus(LoanStatus.ACTIVE)
                .idempotencyKey(Support.idempotencyKey(ctx, runId, StepPlan.CREATE_LOAN))
                .details(LoanDetails.builder()
                        .term(term)
                        .termUnit(termUnit)
                        .processingFee(Objects.requireNonNullElse(ca.getProcessingFee(), terms.processingFee()))
                        .createdOn(Support.now(ctx))
                        // LPG's unit; one this tool does not know matures as the run's own (checked) unit would.
                        .matureOn(maturity(made, term, termUnit).or(() -> maturity(made, term, terms.termUnit()))
                                .orElseThrow())
                        .totalPrincipalRepaid(BigDecimal.ZERO)
                        .totalInterestRepaid(BigDecimal.ZERO)
                        .totalFeesRepaid(BigDecimal.ZERO)
                        .pastDueAmount(BigDecimal.ZERO)
                        .amount(Objects.requireNonNullElse(ca.getAmount(), terms.amount()))
                        .apr(ChosenTerms.firstOf(ca.getApr(), ca.getInterest(), terms.apr()).orElseThrow())
                        // Only a credit approval priced by a rate passes its rate and interest on.
                        .interest(rate.flatMap(r -> ChosenTerms.firstOf(ca.getInterest(), ca.getApr(), terms.apr()))
                                .orElse(null))
                        .repaymentRate(rate.orElse(null))
                        .currency(Objects.requireNonNullElse(ca.getCurrency(), product.currency()))
                        .build())
                .build();
    }
}
