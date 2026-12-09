/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanRepayment;
import com.amazon.lending.model.LoanRepaymentDetail;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;
import com.amazon.lending.model.RepaymentScheduleDetails;
import com.amazon.lending.model.RepaymentStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class RepaymentsTest {
    private static final Date CREATED = Date.from(TestContexts.NOW.minus(1, ChronoUnit.HOURS));
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);
    private final RunState afterLoan = new RunState("run-1", new RunState.Ids(null, null, null, "ca-1", "loan-1",
            null), null, null, null, List.of());
    private final RunState withSchedule = afterLoan.withRepaymentScheduleId("rs-1");
    private final List<Duration> pauses = new ArrayList<>();

    private RunState cleanup(RunState state) throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(CreditApproval.builder().creditApprovalId("ca-1")
                .creditApprovalStatus(CreditApprovalStatus.CLOSED).build());
        return StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), ctx, state);
    }

    private static StepResult closeLoan(RunState out) {
        return out.results().stream().filter(row -> "Cleanup.closeLoan".equals(row.step())).findFirst().orElseThrow();
    }

    private static Loan loan(String amount, String apr, int term) {
        return Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE).details(LoanDetails.builder()
                .amount(new BigDecimal(amount)).apr(new BigDecimal(apr)).term(term).createdOn(CREATED).build())
                .build();
    }

    private static RepaymentSchedule schedule(long version, List<Repayment> repayments) {
        return RepaymentSchedule.builder().repaymentScheduleId("rs-1").loanId("loan-1").version(version)
                .details(RepaymentScheduleDetails.builder().createdOn(CREATED).repayments(repayments).build())
                .build();
    }

    private static List<Repayment> planned() {
        return Installments.plan(loan("10000", "0.12", 12), CREATED);
    }

    private static LPGInvalidRequestException answered(int status, String message) {
        return new LPGInvalidRequestException(String.valueOf(status), LpgErrors.http(status,
                message == null ? null : "{\"message\":\"" + message + "\"}"));
    }

    private static List<Repayment> firstPaid() {
        List<Repayment> list = new ArrayList<>(planned());
        list.set(0, Installments.paid(list.get(0), CREATED));
        return list;
    }

    @Test
    void installmentCountFollowsTheTermUpToThree() {
        assertEquals(1, Installments.plan(loan("100", "0.1", 1), CREATED).size());
        assertEquals(3, Installments.plan(loan("100", "0.1", 6), CREATED).size());
        assertEquals(3, Installments.plan(loan("100", "0.1", 12), CREATED).size());
        assertEquals(1, Installments.plan(loan("100", "0.1", 0), CREATED).size());
    }

    @Test
    void principalSplitsEvenlyWithTheRemainderLastAndInterestIsMonthly() {
        List<Repayment> r = planned();

        assertEquals(List.of("3333.33", "3333.33", "3333.34"),
                r.stream().map(x -> x.getPrincipalDueAmount().toPlainString()).toList());
        for (Repayment x : r) {
            assertEquals("100.00", x.getInterestDueAmount().toPlainString());
            assertEquals("0.00", x.getFeeDueAmount().toPlainString());
            assertEquals(x.getPrincipalDueAmount().add(x.getInterestDueAmount()), x.getTotalDueAmount());
            assertEquals(RepaymentStatus.UNPAID, x.getRepaymentStatus());
        }
        assertEquals(new BigDecimal("10000.00"), r.stream().map(Repayment::getPrincipalDueAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    /** A loan made on 31 January for 2 months: installments on the last of February and of March, its maturity. */
    @Test
    void noInstallmentIsDueAfterTheLoanMatures() {
        Instant made = Instant.parse("2026-01-31T10:00:00Z");
        Loan loan = Loan.builder().details(LoanDetails.builder().amount(BigDecimal.TEN).term(2).termUnit("MONTH")
                .createdOn(Date.from(made)).build()).build();

        List<Repayment> r = Installments.plan(loan, Date.from(made));

        assertEquals(List.of(Instant.parse("2026-02-28T10:00:00Z"), Instant.parse("2026-03-31T10:00:00Z")), r.stream()
                .map(x -> x.getDueOn().toInstant()).toList());
        assertEquals(CreateLoan.maturity(made, 2, "MONTH").orElseThrow().toInstant(), r.get(1).getDueOn().toInstant());
    }

    @Test
    void everyDueDateIsAtLeastADayAfterTheLoanWasCreated() {
        List<Repayment> r = planned();
        for (int i = 0; i < r.size(); i++) {
            assertEquals(CREATED.toInstant().atZone(ZoneOffset.UTC).plusMonths(i + 1L).toInstant(), r.get(i).getDueOn()
                    .toInstant(), "a month apart, as the loan's term");
            assertTrue(r.get(i).getDueOn().toInstant().isAfter(CREATED.toInstant().plus(1, ChronoUnit.DAYS)));
        }
        Loan bare = Loan.builder().details(null).build();
        Repayment only = Installments.plan(bare, CREATED).get(0);
        assertEquals(CREATED.toInstant().atZone(ZoneOffset.UTC).plusMonths(1).toInstant(), only.getDueOn().toInstant());
        assertEquals("0.00", only.getTotalDueAmount().toPlainString());
        assertEquals("1 UNPAID 0/?", Installments.summary(List.of(Repayment.builder()
                .repaymentStatus(RepaymentStatus.UNPAID).build())));
    }

    @Test
    void createUploadsThePlanAndKeepsItsId() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList())).thenReturn(schedule(1, planned()));

        Step.Outcome out = new CreateRepaymentSchedule().run(ctx, afterLoan);

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        assertEquals("CREATED repaymentScheduleId=rs-1 installments=3", out.message());
        assertEquals("rs-1", out.state().ids().repaymentScheduleId());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Repayment>> sent = ArgumentCaptor.forClass(List.class);
        verify(client).createRepaymentSchedule(eq("loan-1"), eq(Date.from(TestContexts.NOW)), sent.capture());
        assertEquals(planned(), sent.getValue());
    }

    @Test
    void createWithAnUnexpectedAnswerKeepsTheNewId() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList()))
                .thenReturn(schedule(1, planned().subList(0, 2)),
                        RepaymentSchedule.builder().repaymentScheduleId("rs-1").build());

        Step.Outcome two = new CreateRepaymentSchedule().run(ctx, afterLoan);
        assertEquals(StepResult.FAILED, two.status());
        assertEquals("repayment schedule has 2 installment(s), expected 3", two.message());
        assertEquals("rs-1", two.state().ids().repaymentScheduleId());

        Step.Outcome none = new CreateRepaymentSchedule().run(ctx, afterLoan);
        assertEquals("repayment schedule has 0 installment(s), expected 3", none.message());
        assertEquals("rs-1", none.state().ids().repaymentScheduleId());

        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList())).thenReturn(schedule(1, null));
        assertEquals(StepResult.FAILED, new CreateRepaymentSchedule().run(ctx, afterLoan).status());
    }

    @Test
    void createRefusesAnotherLoansSchedule() throws Exception {
        RepaymentSchedule other = schedule(1, planned());
        other.setLoanId("loan-9");
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.createRepaymentSchedule(eq("loan-1"), any(), any())).thenReturn(other);

        StepFailedException e = assertThrows(StepFailedException.class,
                () -> new CreateRepaymentSchedule().run(ctx, afterLoan));

        assertEquals("LPG returned repayment schedule rs-1 of another loan; loanId=loan-1", e.result().message());
    }

    @Test
    void createNeedsALoanAndAScheduleId() throws Exception {
        assertThrows(StepFailedException.class, () -> new CreateRepaymentSchedule().run(ctx, RunState.empty()));
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList()))
                .thenReturn(RepaymentSchedule.builder().build());
        assertThrows(StepFailedException.class, () -> new CreateRepaymentSchedule().run(ctx, afterLoan));
        doThrow(answered(400, "Illegal argument(s) from the client")).when(client)
                .createRepaymentSchedule(eq("loan-1"), any(), anyList());
        assertThrows(LPGInvalidRequestException.class, () -> new CreateRepaymentSchedule().run(ctx, afterLoan));
    }

    @Test
    void createRetriesALostAnswerWithTheSamePlan() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList()))
                .thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)))
                .thenReturn(schedule(1, planned()));

        Step.Outcome out = new CreateRepaymentSchedule().run(ctx, afterLoan);

        assertEquals("CREATED repaymentScheduleId=rs-1 installments=3 (retried: LPGNonTransientServiceException"
                + " status=500)", out.message());
        verify(client, times(2)).createRepaymentSchedule(eq("loan-1"), eq(Date.from(TestContexts.NOW)),
                eq(planned()));
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500))).when(client)
                .createRepaymentSchedule(eq("loan-1"), any(), anyList());
        assertEquals("CreateRepaymentSchedule failed: outcome unknown after a retry (LPGNonTransientServiceException"
                + " status=500, then LPGNonTransientServiceException status=500)", assertThrows(
                StepFailedException.class, () -> new CreateRepaymentSchedule().run(ctx, afterLoan)).getMessage());
    }

    @Test
    void payReconcilesALostAnswerByGet() throws Exception {
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()), schedule(4, firstPaid()));
        when(client.updateRepaymentSchedule(any()))
                .thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)));

        Step.Outcome out = new PayInstallment().run(ctx, withSchedule);

        assertEquals("installment 1 sent PAID version=4 (LPG answered PAID) (answer lost:"
                + " LPGNonTransientServiceException status=500; GET shows it done)", out.message());
        verify(client, times(1)).updateRepaymentSchedule(any());

        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()));
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500))).doReturn(schedule(5, firstPaid()))
                .when(client).updateRepaymentSchedule(any());
        assertEquals("installment 1 sent PAID version=5 (LPG answered PAID) (retried:"
                + " LPGNonTransientServiceException status=500)", new PayInstallment().run(ctx, withSchedule)
                .message());
    }

    @Test
    void payMarksInstallmentOnePaidAtTheVersionItRead() throws Exception {
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(7, planned()));
        when(client.updateRepaymentSchedule(any())).thenReturn(schedule(2, firstPaid()));

        Step.Outcome out = new PayInstallment().run(ctx, withSchedule);

        assertEquals("installment 1 sent PAID version=2 (LPG answered PAID)", out.message());
        ArgumentCaptor<RepaymentSchedule> sent = ArgumentCaptor.forClass(RepaymentSchedule.class);
        verify(client).updateRepaymentSchedule(sent.capture());
        assertEquals(7L, sent.getValue().getVersion(), "the schedule's current version, not the state's");
        List<Repayment> repayments = sent.getValue().getDetails().getRepayments();
        Repayment first = repayments.get(0);
        assertEquals(RepaymentStatus.PAID, first.getRepaymentStatus());
        assertEquals(Date.from(TestContexts.NOW), first.getPaidOn());
        assertEquals(first.getPrincipalDueAmount(), first.getPrincipalPaidAmount());
        assertEquals(first.getInterestDueAmount(), first.getInterestPaidAmount());
        assertEquals(first.getFeeDueAmount(), first.getFeePaidAmount());
        assertEquals(first.getTotalDueAmount(), first.getTotalPaidAmount());
        assertEquals(planned().subList(1, 3), repayments.subList(1, 3));
        assertEquals(CREATED, sent.getValue().getDetails().getCreatedOn());
    }

    @Test
    void firstStatusIsEmptyForAnEmptyScheduleOrNoStatus() {
        List<Repayment> paid = new ArrayList<>(planned());
        paid.set(0, Installments.paid(paid.get(0), Date.from(TestContexts.NOW)));
        List<Repayment> noStatus = new ArrayList<>(planned());
        noStatus.set(0, Repayment.builder().build());

        assertEquals(Optional.of(RepaymentStatus.PAID), PayInstallment.firstStatus(schedule(1, paid)));
        assertEquals(Optional.of(RepaymentStatus.UNPAID), PayInstallment.firstStatus(schedule(1, planned())));
        assertEquals(Optional.empty(), PayInstallment.firstStatus(schedule(1, null)));
        assertEquals(Optional.empty(), PayInstallment.firstStatus(RepaymentSchedule.builder().build()));
        assertEquals(Optional.empty(), PayInstallment.firstStatus(schedule(1, noStatus)));
    }

    @Test
    void anInstallmentAlreadyPaidIsNotSentAgain() throws Exception {
        List<Repayment> paid = new ArrayList<>(planned());
        paid.set(0, Installments.paid(paid.get(0), Date.from(TestContexts.NOW)));
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(2, paid));

        Step.Outcome out = new PayInstallment().run(ctx, withSchedule);

        assertEquals("installment 1 already PAID version=2", out.message());
        verify(client, never()).updateRepaymentSchedule(any());
    }

    @Test
    void payRecordsLpgsAnswerAndLeavesTheCheckToVerifyButFailsOnAnEmptySchedule() throws Exception {
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()));
        when(client.updateRepaymentSchedule(any())).thenReturn(schedule(2, planned()), schedule(3, null));

        Step.Outcome unpaid = new PayInstallment().run(ctx, withSchedule);
        assertEquals(StepResult.SUCCEEDED, unpaid.status());
        assertEquals("installment 1 sent PAID version=2 (LPG answered UNPAID)", unpaid.message());
        assertEquals("installment 1 sent PAID version=3 (LPG answered no status)",
                new PayInstallment().run(ctx, withSchedule).message());

        when(client.getRepaymentSchedule("rs-1")).thenReturn(RepaymentSchedule.builder().build());
        assertEquals("repayment schedule has no installments", new PayInstallment().run(ctx, withSchedule)
                .message());
        assertThrows(StepFailedException.class, () -> new PayInstallment().run(ctx, afterLoan));
    }

    @Test
    void verifyPassesAndSummarisesEachInstallment() throws Exception {
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(2, firstPaid()));

        Step.Outcome out = new VerifyRepaymentSchedule().run(ctx, withSchedule);

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        assertEquals("1 PAID 3433.33/3433.33 due 2026-10-29; 2 UNPAID 0/3433.33 due 2026-11-29; 3 UNPAID"
                + " 0/3433.34 due 2026-12-29", out.message());
    }

    @Test
    void verifyMismatchNamesTheInstallmentAndField() throws Exception {
        List<Repayment> wrongPaid = firstPaid();
        wrongPaid.get(0).setInterestPaidAmount(BigDecimal.ONE);
        List<Repayment> secondPaid = firstPaid();
        secondPaid.set(1, Installments.paid(secondPaid.get(1), CREATED));
        List<Repayment> noTotal = firstPaid();
        noTotal.get(0).setTotalPaidAmount(null);
        List<Repayment> noDue = firstPaid();
        noDue.get(0).setFeeDueAmount(null);
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(2, planned()), schedule(2, wrongPaid),
                schedule(2, secondPaid), schedule(2, noTotal), schedule(2, noDue), schedule(2, List.of()));
        VerifyRepaymentSchedule verify = new VerifyRepaymentSchedule();

        assertEquals("installment 1 repaymentStatus expected PAID, got UNPAID", verify.run(ctx, withSchedule)
                .message());
        assertEquals("installment 1 interestPaidAmount expected 100.00, got 1", verify.run(ctx, withSchedule)
                .message());
        assertEquals("installment 2 repaymentStatus expected UNPAID, got PAID", verify.run(ctx, withSchedule)
                .message());
        assertEquals("installment 1 totalPaidAmount expected 3433.33, got null", verify.run(ctx, withSchedule)
                .message());
        assertEquals("installment 1 feePaidAmount expected null, got 0.00", verify.run(ctx, withSchedule)
                .message());
        assertEquals("repayment schedule has no installments", verify.run(ctx, withSchedule).message());
        assertThrows(StepFailedException.class, () -> verify.run(ctx, afterLoan));
    }

    @Test
    void repaymentDetailIsInformationalOnly() throws Exception {
        LoanRepayment one = LoanRepayment.builder().repaymentId("r").status("COMPLETED").build();
        when(client.getLoanRepaymentDetail("loan-1")).thenReturn(
                LoanRepaymentDetail.builder().repayments(List.of(one)).build(),
                LoanRepaymentDetail.builder().build(), null);
        GetRepaymentDetail detail = new GetRepaymentDetail();

        assertEquals("Amazon-collected repayments (informational): 1", detail.run(ctx, afterLoan).message());
        assertEquals("Amazon-collected repayments (informational): none", detail.run(ctx, afterLoan).message());
        assertEquals(StepResult.SUCCEEDED, detail.run(ctx, afterLoan).status());

        doThrow(answered(404, "Resource REPAYMENT_DETAIL is not found"), answered(400, null),
                new LPGNonTransientServiceException("500", LpgErrors.http(500)), new IOException("x"))
                .when(client).getLoanRepaymentDetail("loan-1");
        Step.Outcome missing = detail.run(ctx, afterLoan);
        assertEquals(StepResult.SKIPPED, missing.status());
        assertTrue(missing.message().startsWith("none (404): "), missing.message());
        assertEquals("unavailable: LPGInvalidRequestException status=400", detail.run(ctx, afterLoan).message());
        assertEquals("unavailable: LPGNonTransientServiceException status=500", detail.run(ctx, afterLoan)
                .message());
        assertEquals("unavailable: IOException", detail.run(ctx, afterLoan).message());
        assertThrows(StepFailedException.class, () -> detail.run(ctx, RunState.empty()));
    }

    /** A 3PAR loan: Amazon collects, so no payment is sent, the schedule reads back as LPG holds it, none yet passes. */
    @Test
    void aThreeParLoanSendsNoPaymentAndShowsAmazonsCollection() throws Exception {
        RunState automated = withSchedule.withTerms(new ChosenTerms(new ChosenTerms.Values(null, null, null, null,
                null), Map.of(), true));

        Step.Outcome pay = new PayInstallment().run(ctx, automated);
        assertEquals(StepResult.SKIPPED, pay.status());
        assertEquals("not sent: Amazon collects a 3PAR loan's repayments, so you report none paid", pay.message());
        verify(client, never()).getRepaymentSchedule(any());
        verify(client, never()).updateRepaymentSchedule(any());

        List<Repayment> noStatus = new ArrayList<>(planned());
        noStatus.set(1, Repayment.builder().totalDueAmount(BigDecimal.ONE).build());
        List<Repayment> collected = new ArrayList<>(planned());
        collected.set(0, Installments.paid(collected.get(0), CREATED));
        List<Repayment> removed = new ArrayList<>(planned());
        removed.set(2, Repayment.builder().repaymentStatus(RepaymentStatus.REMOVED).build());
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()), schedule(1, collected),
                schedule(1, noStatus), schedule(1, removed), schedule(1, List.of()));
        VerifyRepaymentSchedule verify = new VerifyRepaymentSchedule();
        Step.Outcome read = verify.run(ctx, automated);
        assertEquals(StepResult.SUCCEEDED, read.status(), read.message());
        assertEquals(Installments.summary(planned()), read.message(), "the summary the report reads the schedule from");
        assertEquals(StepResult.SUCCEEDED, verify.run(ctx, automated).status(), "PAID by Amazon's collection");
        assertEquals("installment 2 repaymentStatus expected UNPAID (or PAID by Amazon), got null", verify.run(ctx,
                automated).message());
        assertEquals("installment 3 repaymentStatus expected UNPAID (or PAID by Amazon), got REMOVED", verify.run(ctx,
                automated).message());
        assertEquals("repayment schedule has no installments", verify.run(ctx, automated).message());

        when(client.getLoanRepaymentDetail("loan-1")).thenReturn(LoanRepaymentDetail.builder().build(),
                LoanRepaymentDetail.builder().repayments(List.of(LoanRepayment.builder().build())).build());
        GetRepaymentDetail detail = new GetRepaymentDetail();
        Step.Outcome none = detail.run(ctx, automated);
        assertEquals(List.of(StepResult.SUCCEEDED, "Amazon-collected repayments (3PAR): none yet"), List.of(
                none.status(), none.message()));
        assertEquals("Amazon-collected repayments (3PAR): 1", detail.run(ctx, automated).message());
        doThrow(answered(404, "Resource REPAYMENT_DETAIL is not found"), answered(400, null)).when(client)
                .getLoanRepaymentDetail("loan-1");
        Step.Outcome missing = detail.run(ctx, automated);
        assertEquals(StepResult.SUCCEEDED, missing.status(), "none yet, as LPG says it");
        assertTrue(missing.message().startsWith("Amazon-collected repayments (3PAR): none yet (404: "
                + "LPGInvalidRequestException status=404"), missing.message());
        assertEquals(StepResult.SKIPPED, detail.run(ctx, automated).status(), "any other failure: informational");
    }

    @Test
    void aLoanWithTermsButNoAutomatedRepaymentsIsPaidAsBefore() throws Exception {
        RunState own = withSchedule.withTerms(new ChosenTerms(new ChosenTerms.Values(null, null, null, null, null),
                Map.of()));
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, List.of()));

        assertEquals("repayment schedule has no installments", new PayInstallment().run(ctx, own).message());
    }

    @Test
    void cleanupPaysOffTheScheduleWhenTheLoanCloseIsRejected() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"))
                .thenReturn(Loan.builder().loanStatus(LoanStatus.CLOSED).build());
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(2, firstPaid()));

        RunState out = cleanup(withSchedule);

        StepResult close = closeLoan(out);
        assertEquals(StepResult.SUCCEEDED, close.status(), close.message());
        assertEquals("ACTIVE -> CLOSED (after marking 2 installment(s) paid; first close:"
                + " LPGInvalidRequestException status=400 message=unpaid installments)", close.message());
        ArgumentCaptor<RepaymentSchedule> sent = ArgumentCaptor.forClass(RepaymentSchedule.class);
        verify(client).updateRepaymentSchedule(sent.capture());
        assertTrue(sent.getValue().getDetails().getRepayments().stream()
                .allMatch(r -> r.getRepaymentStatus() == RepaymentStatus.PAID));
        assertEquals(2L, sent.getValue().getVersion());
        assertEquals(firstPaid().get(0), sent.getValue().getDetails().getRepayments().get(0));
        ArgumentCaptor<Loan> closes = ArgumentCaptor.forClass(Loan.class);
        verify(client, times(2)).updateLoan(closes.capture());
        assertEquals(LoanStatus.CLOSED, closes.getAllValues().get(1).getLoanStatus());
    }

    /** A 3PAR loan's installments are Amazon's to collect: cleanup never reports them paid to close the loan. */
    @Test
    void cleanupNeverPaysOffAThreeParLoansSchedule() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE)
                .details(LoanDetails.builder().amount(new BigDecimal("10000")).apr(new BigDecimal("0.12")).term(12)
                        .createdOn(CREATED).automatedRepaymentsEnabled(true).build()).build());
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"));

        StepResult close = closeLoan(cleanup(withSchedule));

        assertTrue(close.message().startsWith(Cleanup.NOT_REUSABLE + "loanId=loan-1 (LPG refused the close of a 3PAR"
                + " loan, whose installments are Amazon's to collect, so none was reported paid; first close:"
                + " LPGInvalidRequestException status=400"), close.message());
        assertTrue(closeLoan(cleanup(afterLoan)).message().startsWith(Cleanup.NOT_REUSABLE), "with no schedule id"
                + " known too (a run from an id's cleanup)");
        doThrow(new com.amazon.lending.http.exception.LPGForbiddenException("403", LpgErrors.http(403))).when(client)
                .updateLoan(any());
        StepResult failed = closeLoan(cleanup(afterLoan));
        assertEquals(StepResult.FAILED, failed.status(), "any other failure is the step's, as for any loan");
        assertFalse(failed.message().startsWith(Cleanup.NOT_REUSABLE), failed.message());
        verify(client, never()).updateRepaymentSchedule(any());

        doReturn(Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE).details(LoanDetails.builder()
                .amount(new BigDecimal("10000")).apr(new BigDecimal("0.12")).term(12).createdOn(CREATED)
                .automatedRepaymentsEnabled(true).build()).build()).when(client).getLoan("loan-1");
        when(client.createRepaymentSchedule(eq("loan-1"), any(), anyList())).thenReturn(schedule(0, planned()));
        RunState created = new CreateRepaymentSchedule().run(ctx, afterLoan).state();
        assertTrue(ChosenTerms.automated(created), "the loan's own flag, read once, when the run's terms do not say");
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()));
        Step.Outcome pay = new PayInstallment().run(ctx, created);
        assertEquals(StepResult.SKIPPED, pay.status());
        verify(client, never()).updateRepaymentSchedule(any());
        Step.Outcome read = new VerifyRepaymentSchedule().run(ctx, created);
        assertEquals(StepResult.SUCCEEDED, read.status(), "and the read-back expects none paid: " + read.message());
        assertEquals("Amazon-collected repayments (3PAR): none yet", new GetRepaymentDetail().run(ctx, created)
                .message(), "and the detail is the 3PAR evidence");
    }

    @Test
    void cleanupFindsAScheduleWhoseCreateAnswerWasLost() throws Exception {
        RunState lost = afterLoan.withResult(new StepResult("CreateRepaymentSchedule", StepResult.FAILED, 1,
                "loseAnswerAfterStep requested"));
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"))
                .thenReturn(Loan.builder().loanStatus(LoanStatus.CLOSED).build());
        when(client.createRepaymentSchedule(eq("loan-1"), any(), any())).thenReturn(schedule(1, planned()));
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()));

        RunState out = cleanup(lost);

        assertEquals(StepResult.SUCCEEDED, closeLoan(out).status(), closeLoan(out).message());
        assertEquals("rs-1", out.ids().repaymentScheduleId());
        verify(client).createRepaymentSchedule(eq("loan-1"), any(), eq(planned()));

        when(client.createRepaymentSchedule(eq("loan-1"), any(), any()))
                .thenReturn(RepaymentSchedule.builder().build());
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"));
        assertEquals("missing repaymentScheduleId (first close: LPGInvalidRequestException status=400 message=unpaid"
                + " installments)", closeLoan(cleanup(lost)).message());
    }

    @Test
    void cleanupLooksForAScheduleWhenTheRunIncludesRepayments() throws Exception {
        RunState noRow = afterLoan.withResult(new StepResult("CreateLoan", StepResult.SUCCEEDED, 1, "ACTIVE"));
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        doThrow(answered(400, "unpaid installments")).when(client).updateLoan(any());

        assertEquals(StepResult.FAILED, closeLoan(cleanup(noRow)).status());
        StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), TestContexts.context(client,
                Map.of("includeRepayments", true)), noRow.withFailed());
        StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), TestContexts.context(client,
                Map.of("includeRepayments", true)), afterLoan);
        verify(client, never()).createRepaymentSchedule(any(), any(), any());

        doThrow(answered(400, "unpaid installments")).doReturn(Loan.builder().loanStatus(LoanStatus.CLOSED).build())
                .when(client).updateLoan(any());
        when(client.createRepaymentSchedule(eq("loan-1"), any(), any())).thenReturn(schedule(1, planned()));
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(1, planned()));
        RunState out = StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), TestContexts.context(client,
                Map.of("includeRepayments", true)), noRow);

        assertEquals(StepResult.SUCCEEDED, closeLoan(out).status(), closeLoan(out).message());
        assertEquals("rs-1", out.ids().repaymentScheduleId());
    }

    @Test
    void cleanupWithoutAScheduleOrWithNothingUnpaidChangesNoSchedule() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, null));

        RunState out = cleanup(afterLoan);
        assertEquals(StepResult.FAILED, closeLoan(out).status());
        assertEquals("LPGInvalidRequestException status=400", closeLoan(out).message());
        verify(client, never()).getRepaymentSchedule(any());

        List<Repayment> allPaid = new ArrayList<>(planned());
        allPaid.replaceAll(r -> Installments.paid(r, CREATED));
        RepaymentSchedule noLoan = schedule(3, allPaid);
        noLoan.setLoanId(null);
        when(client.getRepaymentSchedule("rs-1")).thenReturn(noLoan);
        assertEquals(0, Cleanup.payOffSchedule(client, "rs-1", "loan-1", Date.from(TestContexts.NOW)));
        verify(client, never()).updateRepaymentSchedule(any());
    }

    @Test
    void cleanupOnlyInputCarriesTheScheduleId() throws Exception {
        String loanId = CleanupOnlyTest.id("loan");
        String scheduleId = CleanupOnlyTest.id("repaymentschedule");
        RunState input = Support.mapper().convertValue(Map.of("mode", "cleanup", "loanId", loanId,
                "repaymentScheduleId", scheduleId), RunState.class);
        RepaymentSchedule schedule = schedule(2, planned());
        schedule.setLoanId(loanId);
        when(client.getLoan(loanId)).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, null))
                .thenReturn(Loan.builder().loanStatus(LoanStatus.CLOSED).build());
        when(client.getRepaymentSchedule(scheduleId)).thenReturn(schedule);

        RunState out = StepDispatcher.execute(StepPlan.CLEANUP_ONLY, new CleanupOnly(), ctx, input);

        assertEquals(scheduleId, input.ids().repaymentScheduleId());
        assertTrue(out.results().get(0).message().contains("(after marking 3 installment(s) paid; first close:"),
                out.results().get(0).message());
    }

    @Test
    void cleanupPaysOffOnlyWhenLpgRejectsTheCloseAsInvalid() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)));
        RunState serverError = cleanup(withSchedule);
        doThrow(answered(404, null)).when(client).updateLoan(any());
        RunState notFound = cleanup(withSchedule);

        assertTrue(closeLoan(serverError).message().contains("not done after a retry"),
                closeLoan(serverError).message());
        assertEquals(StepResult.FAILED, closeLoan(serverError).status());
        assertEquals("LPGInvalidRequestException status=404", closeLoan(notFound).message());
        assertEquals(StepResult.FAILED, closeLoan(notFound).status());
        verify(client, never()).getRepaymentSchedule(any());
        verify(client, times(3)).updateLoan(any());
        assertTrue(pauses.isEmpty());
    }

    @Test
    void cleanupLeavesAnotherLoansScheduleAlone() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"));
        RepaymentSchedule other = schedule(2, planned());
        other.setLoanId("loan-9");
        when(client.getRepaymentSchedule("rs-1")).thenReturn(other);

        StepResult close = closeLoan(cleanup(withSchedule));

        assertEquals(StepResult.FAILED, close.status());
        assertEquals(Cleanup.NOT_REUSABLE + "loanId=loan-1 (repayment schedule rs-1 names another loan; it was not"
                + " changed) (first close: LPGInvalidRequestException status=400 message=unpaid installments)",
                close.message());
        verify(client, never()).updateRepaymentSchedule(any());
    }

    @Test
    void aFailedSecondCloseKeepsTheFirstError() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan("10000", "0.12", 12));
        when(client.updateLoan(any())).thenThrow(answered(400, "unpaid installments"), answered(400, "still"));
        when(client.getRepaymentSchedule("rs-1")).thenReturn(schedule(2, planned()));

        StepResult close = closeLoan(cleanup(withSchedule));

        assertEquals(StepResult.FAILED, close.status());
        assertEquals("LPGInvalidRequestException status=400 message=still (first close: LPGInvalidRequestException"
                + " status=400 message=unpaid installments)", close.message());
    }
}
