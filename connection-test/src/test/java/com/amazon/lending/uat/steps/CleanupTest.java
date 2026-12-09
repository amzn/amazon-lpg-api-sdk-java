/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGForbiddenException;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.model.AccountLock;
import com.amazon.lending.model.AccountLockStatus;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationAbandonCode;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.amazon.lending.model.OfferStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import java.util.stream.Collectors;

class CleanupTest {
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);
    private final RunState afterOffer = state(new RunState.Ids("offer-1", null, null, null, null, null));
    private final RunState afterConfirm = state(new RunState.Ids("offer-1", "app-1", null, null, null, null));
    private final RunState afterCa = state(new RunState.Ids("offer-1", "app-1", null, "ca-1", null, null));
    private final RunState afterLoan = state(new RunState.Ids("offer-1", "app-1", null, "ca-1", "loan-1", null));
    private final RunState afterLock = state(new RunState.Ids("offer-1", "app-1", "lock-1", null, null, null));
    private final RunState afterLockAndCa = state(new RunState.Ids("offer-1", "app-1", "lock-1", "ca-1", null, null));

    private final List<Duration> pauses = new ArrayList<>();

    private static RunState state(RunState.Ids ids) {
        return new RunState("run-1", ids, null, null, null, List.of());
    }

    private RunState run(RunState state) {
        return StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), ctx, state);
    }

    private static String statuses(RunState state) {
        return state.results().stream().map(r -> r.step() + "=" + r.status()).collect(Collectors.joining(" "));
    }

    private static StepResult row(RunState state, String step) {
        return state.results().stream().filter(r -> step.equals(r.step())).findFirst().orElseThrow();
    }

    private static String message(RunState state, String step) {
        return row(state, step).message();
    }

    private static StepResult last(RunState state) {
        return state.results().get(state.results().size() - 1);
    }

    private static Offer offer(OfferStatus status) {
        return Offer.builder().offerId("offer-1").offerStatus(status).build();
    }

    private static Application application(ApplicationStatus status) {
        return Application.builder().applicationId("app-1").applicationStatus(status).build();
    }

    private static CreditApproval creditApproval(CreditApprovalStatus status) {
        return CreditApproval.builder().creditApprovalId("ca-1").creditApprovalStatus(status).build();
    }

    private static Loan loan(LoanStatus status) {
        return Loan.builder().loanId("loan-1").loanStatus(status).build();
    }

    private static LPGForbiddenException forbidden(String message) {
        return new LPGForbiddenException("403 Forbidden", LpgErrors.http(403, "{\"message\":\"" + message + "\"}"));
    }

    private static AccountLock accountLock(AccountLockStatus status) {
        return AccountLock.builder().accountLockId("lock-1").accountLockStatus(status).build();
    }

    private static LPGInvalidRequestException lockNotFound(int status) {
        return new LPGInvalidRequestException(String.valueOf(status),
                LpgErrors.http(status, "{\"message\":\"Resource ACCOUNT_LOCK is not found\"}"));
    }

    private static Application withDetails(ApplicationStatus status, String lockId, Boolean lockRequired) {
        Application app = application(status);
        app.setDetails(ApplicationDetails.builder().accountLockId(lockId).accountLockRequired(lockRequired).build());
        return app;
    }

    private static LPGForbiddenException loanActive() {
        return forbidden("Resource LOAN is in invalid ACTIVE state, expected states: [CLOSED]");
    }

    private void closedCaStubs() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
    }

    @Test
    void afterOfferTheOfferIsLeftToExpire() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.INQUIRED));

        RunState out = run(afterOffer);

        assertEquals("Cleanup.offer=SKIPPED Cleanup.verify=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals(Cleanup.OFFER_LEFT.replace(Cleanup.DATE, Cleanup.NO_EXPIRY), message(out, "Cleanup.offer"));
        assertEquals("offer-1", row(out, "Cleanup.offer").id());
        assertEquals("nothing to verify", message(out, "Cleanup.verify"));
        assertNull(row(out, "Cleanup.verify").id());
        assertEquals("clean", last(out).message());
        assertNull(last(out).id(), "the Cleanup row names no single resource");
        assertNull(out.cleanupFailed());
        verify(client, never()).createApplication(anyString(), any());
    }

    @Test
    void anOfferLeftToExpireNamesItsExpiryDateInUtcWhateverTheHostsZone() throws Exception {
        TimeZone zone = TimeZone.getDefault();
        // West of UTC, 00:30Z is still the day before: the date must be UTC's.
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
        try {
            when(client.getOffer("offer-1")).thenReturn(Offer.builder().offerId("offer-1")
                    .offerStatus(OfferStatus.INQUIRED).details(OfferDetails.builder()
                            .expireOn(Date.from(Instant.parse("2026-12-11T00:30:00Z"))).build()).build());

            RunState out = run(afterOffer);

            assertEquals(Cleanup.OFFER_LEFT.replace(Cleanup.DATE, "2026-12-11"), message(out, "Cleanup.offer"));
        } finally {
            TimeZone.setDefault(zone);
        }
    }

    @Test
    void withNoIdsThereIsNothingToCleanOrVerify() throws Exception {
        RunState out = run(state(null));

        assertEquals("Cleanup.verify=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertNull(out.cleanupFailed());
        verify(client, never()).getOffer(anyString());
    }

    @Test
    void aLostCreateAgainAnswerIsSentOnceMore() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.APPLIED));
        when(client.createApplication(eq("offer-1"), any())).thenThrow(new SocketTimeoutException("Read timed out"))
                .thenReturn(application(ApplicationStatus.CREATED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));

        RunState out = run(afterOffer);

        assertEquals("app-1", out.ids().applicationId());
        verify(client, times(2)).createApplication(eq("offer-1"), any());
    }

    @Test
    void aFailedApplicationGetFailsTheAbandonAndTheVerify() throws Exception {
        when(client.getApplication("app-1")).thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)));

        RunState out = run(afterConfirm);

        assertEquals("Cleanup.readApplication=FAILED Cleanup.abandonApplication=FAILED Cleanup.verifyApplication=FAILED"
                + " Cleanup=FAILED", statuses(out));
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        verify(client, never()).abandonApplication(anyString(), any(), any());
    }

    @Test
    void anAppliedOfferWithoutAnApplicationIdHasItsApplicationFoundAndAbandoned() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.APPLIED));
        when(client.createApplication(eq("offer-1"), any())).thenReturn(Application.builder().applicationId("app-1")
                .offerId("offer-1").applicationStatus(ApplicationStatus.CREATED).build());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CREATED),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(eq("app-1"), any(), eq(ApplicationAbandonCode.UNFINISHED_APPLICATION)))
                .thenReturn(application(ApplicationStatus.ABANDONED));

        RunState out = run(afterOffer);

        assertEquals("Cleanup.offer=SUCCEEDED Cleanup.readApplication=SUCCEEDED Cleanup.abandonApplication=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("APPLIED; its application app-1 is cleaned up below", message(out, "Cleanup.offer"));
        assertEquals("CREATED", message(out, "Cleanup.readApplication"));
        assertEquals("CREATED -> ABANDONED", message(out, "Cleanup.abandonApplication"));
        assertEquals("app-1", row(out, "Cleanup.abandonApplication").id());
        assertEquals("app-1", out.ids().applicationId());
        assertNull(out.cleanupFailed());
        verify(client, times(2)).getApplication("app-1");
    }

    @Test
    void anAppliedOfferWhoseApplicationHasNoIdFails() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.APPLIED));
        when(client.createApplication(eq("offer-1"), any())).thenReturn(Application.builder().build());

        RunState out = run(afterOffer);

        assertEquals("Cleanup.offer=FAILED Cleanup.verify=SUCCEEDED Cleanup=FAILED", statuses(out));
        assertEquals(Cleanup.NOT_REUSABLE + "offerId=offer-1 (it is APPLIED, and its application could not be found:"
                + " missing applicationId)", message(out, "Cleanup.offer"));
        assertNull(out.ids().applicationId());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void anotherOffersApplicationIsNotTouched() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.APPLIED));
        when(client.createApplication(eq("offer-1"), any())).thenReturn(Application.builder().applicationId("app-9")
                .offerId("offer-9").build());

        RunState out = run(afterOffer);

        assertEquals(Cleanup.NOT_REUSABLE + "offerId=offer-1 (creating again returned another offer's application; it"
                + " was not touched)", message(out, "Cleanup.offer"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.offer").status());
        assertNull(out.ids().applicationId());
        verify(client, never()).abandonApplication(anyString(), any(), any());
        verify(client, never()).getApplication(anyString());
    }

    @Test
    void anApplicationThatNamesNoOfferIsTheOffers() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.APPLIED));
        when(client.createApplication(eq("offer-1"), any())).thenReturn(application(ApplicationStatus.CREATED));

        assertEquals("app-1", run(afterOffer).ids().applicationId());
    }

    @Test
    void anApplicationWithoutAStatusIsStillOpen() throws Exception {
        when(client.getApplication("app-1")).thenReturn(Application.builder().applicationId("app-1").build());
        when(client.abandonApplication(eq("app-1"), any(), any())).thenReturn(Application.builder().build());

        RunState out = run(state(new RunState.Ids("offer-1", "app-1", null, null, null, null)));

        assertEquals("null -> null", message(out, "Cleanup.abandonApplication"));
        assertEquals("application=null still open", message(out, "Cleanup.verifyApplication"));
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void anOfferWhoseApplicationEndedIsSkippedAndOtherOfferErrorsFail() throws Exception {
        when(client.getOffer("offer-1")).thenThrow(forbidden("Resource APPLICATION has expired"),
                forbidden("Access denied"));

        RunState ended = run(afterOffer);
        RunState denied = run(afterOffer);

        assertEquals("Cleanup.offer=SKIPPED Cleanup.verify=SUCCEEDED Cleanup=SUCCEEDED", statuses(ended));
        assertEquals("offer ended", message(ended, "Cleanup.offer"));
        assertNull(ended.cleanupFailed());
        assertEquals("Cleanup.offer=FAILED Cleanup.verify=SUCCEEDED Cleanup=FAILED", statuses(denied));
        assertEquals("LPGForbiddenException status=403 message=Access denied", message(denied, "Cleanup.offer"));
        assertEquals("1 cleanup action(s) failed", last(denied).message());
        assertNull(denied.ids().applicationId());
        verify(client, never()).createApplication(anyString(), any());
    }

    @Test
    void afterConfirmAbandonsTheApplicationItReadOnce() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(eq("app-1"), any(), eq(ApplicationAbandonCode.UNFINISHED_APPLICATION)))
                .thenReturn(application(ApplicationStatus.ABANDONED));

        RunState out = run(afterConfirm);

        assertEquals("Cleanup.readApplication=SUCCEEDED Cleanup.abandonApplication=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("CONFIRMED -> ABANDONED", message(out, "Cleanup.abandonApplication"));
        assertEquals("application=ABANDONED", message(out, "Cleanup.verifyApplication"));
        assertNull(out.cleanupFailed());
        verify(client, times(2)).getApplication("app-1");
        verify(client, never()).getOffer(anyString());
    }

    @Test
    void alreadyEndedApplicationsAreSkipped() throws Exception {
        for (ApplicationStatus status : List.of(ApplicationStatus.ABANDONED, ApplicationStatus.REJECTED)) {
            when(client.getApplication("app-1")).thenReturn(application(status));

            RunState out = run(afterConfirm);

            assertEquals(StepResult.SKIPPED, row(out, "Cleanup.abandonApplication").status(), status.name());
            assertEquals("application already " + status, message(out, "Cleanup.abandonApplication"));
            assertNull(out.cleanupFailed(), status.name());
        }
        verify(client, never()).abandonApplication(anyString(), any(), any());
    }

    @Test
    void anApplicationStillOpenAfterAbandonFailsVerification() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.CONFIRMED));

        RunState out = run(afterConfirm);

        assertEquals("application=CONFIRMED still open", message(out, "Cleanup.verifyApplication"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.verifyApplication").status());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        assertEquals(StepResult.FAILED, last(out).status());
    }

    @Test
    void aFailedReadIsRecordedAndAbandonReadsAgain() throws Exception {
        when(client.getApplication("app-1")).thenThrow(new LPGNonTransientServiceException("500"))
                .thenReturn(application(ApplicationStatus.CONFIRMED), application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));

        RunState out = run(afterConfirm);

        assertEquals("Cleanup.readApplication=FAILED Cleanup.abandonApplication=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=FAILED", statuses(out));
        assertEquals("CONFIRMED -> ABANDONED", message(out, "Cleanup.abandonApplication"));
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        verify(client, never()).createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(),
                any());
    }

    @Test
    void afterCaWithoutALockIdReadsTheApplicationThenClosesTheCreditApproval() throws Exception {
        closedCaStubs();

        RunState out = run(afterCa);

        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.closeCreditApproval=SUCCEEDED Cleanup.verifyCreditApproval=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("ACTIVE -> CLOSED", message(out, "Cleanup.closeCreditApproval"));
        assertEquals("ca-1", row(out, "Cleanup.closeCreditApproval").id());
        verify(client, never()).abandonApplication(anyString(), any(), any());
        // Read once for the lock id and once to verify.
        verify(client, times(2)).getApplication("app-1");
        verify(client, never()).createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(),
                any());
        assertTrue(pauses.isEmpty());
    }

    @Test
    void aCreditApprovalStillOpenAfterCloseFails() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(anyString(), any())).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterCa);

        assertEquals("creditApproval=ACTIVE still open after close", message(out, "Cleanup.closeCreditApproval"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.closeCreditApproval").status());
        assertEquals("creditApproval=ACTIVE still open", message(out, "Cleanup.verifyCreditApproval"));
        assertEquals("2 cleanup action(s) failed", last(out).message());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void aCreditApprovalCloseRefusedForAnotherReasonFailsWithoutARetry() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(anyString(), any())).thenThrow(forbidden("Access denied"));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterCa);

        assertEquals("LPGForbiddenException status=403 message=Access denied",
                message(out, "Cleanup.closeCreditApproval"));
        verify(client, times(1)).closeCreditApproval(eq("ca-1"), any());
        verify(client, never()).createLoan(any(Loan.class));
        assertTrue(pauses.isEmpty());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void afterLoanClosesLoanThenCreditApproval() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        closedCaStubs();

        RunState out = run(afterLoan);

        InOrder order = inOrder(client);
        order.verify(client).updateLoan(any());
        order.verify(client).closeCreditApproval(eq("ca-1"), any());
        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.closeLoan=SUCCEEDED Cleanup.closeCreditApproval=SUCCEEDED Cleanup.verifyLoan=SUCCEEDED"
                + " Cleanup.verifyCreditApproval=SUCCEEDED Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED",
                statuses(out));
        assertEquals("ACTIVE -> CLOSED", message(out, "Cleanup.closeLoan"));
        assertEquals("loan=CLOSED", message(out, "Cleanup.verifyLoan"));
        assertEquals("creditApproval=CLOSED", message(out, "Cleanup.verifyCreditApproval"));
        assertEquals("application=CLOSED", message(out, "Cleanup.verifyApplication"));
        assertNull(out.cleanupFailed());
    }

    @Test
    void closesLoanViaUpdateLoanWithZeroBalances() throws Exception {
        Loan active = Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE).details(LoanDetails.builder()
                .amount(new BigDecimal("20000")).outstandingPrincipalBalance(new BigDecimal("20000"))
                .pastDueAmount(new BigDecimal("5")).pastDuePeriod(3).currency("CNY")
                .createdOn(Date.from(TestContexts.NOW.minusSeconds(60))).build()).build();
        when(client.getLoan("loan-1")).thenReturn(active, loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));

        RunState out = run(state(new RunState.Ids(null, null, null, null, "loan-1", null)));

        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client).updateLoan(sent.capture());
        verify(client, never()).closeLoan(anyString(), any());
        Loan update = sent.getValue();
        assertEquals("loan-1", update.getLoanId());
        assertEquals(LoanStatus.CLOSED, update.getLoanStatus());
        // The scale is compared too: the balance is sent with two decimals.
        assertEquals(new BigDecimal("0.00"), update.getDetails().getOutstandingPrincipalBalance());
        assertEquals(new BigDecimal("0.00"), update.getDetails().getPastDueAmount());
        assertEquals(0, update.getDetails().getPastDuePeriod());
        assertEquals(Date.from(TestContexts.NOW.minusSeconds(5)), update.getDetails().getClosedOn(),
                "createdOn a minute ago: now - 5 s is the later bound");
        assertEquals(new BigDecimal("20000"), update.getDetails().getAmount());
        assertEquals("CNY", update.getDetails().getCurrency());
        assertEquals("Cleanup.closeLoan=SUCCEEDED Cleanup.verifyLoan=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertNull(out.cleanupFailed());
    }

    @Test
    void closedOnIsStrictlyAfterCreatedOn() {
        Date justCreated = Date.from(TestContexts.NOW.minusSeconds(3));
        Loan loan = Loan.builder().loanStatus(LoanStatus.ACTIVE)
                .details(LoanDetails.builder().createdOn(justCreated).build()).build();

        assertEquals(Date.from(TestContexts.NOW.minusSeconds(2)),
                Cleanup.closing(loan, Date.from(TestContexts.NOW)).getDetails().getClosedOn());
        Loan withoutDetails = Cleanup.closing(Loan.builder().build(), Date.from(TestContexts.NOW));
        assertEquals(LoanStatus.CLOSED, withoutDetails.getLoanStatus());
        assertEquals(Date.from(TestContexts.NOW.minusSeconds(5)), withoutDetails.getDetails().getClosedOn());
        Loan young = Loan.builder().details(LoanDetails.builder()
                .createdOn(Date.from(TestContexts.NOW.minusMillis(500))).build()).build();
        assertEquals(Date.from(TestContexts.NOW), Cleanup.closing(young, Date.from(TestContexts.NOW)).getDetails()
                .getClosedOn());
    }

    @Test
    void closingCopiesAndLeavesTheReadLoanUnchanged() {
        Loan read = Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE)
                .details(LoanDetails.builder().outstandingPrincipalBalance(new BigDecimal("123.45"))
                        .currency("CNY").build()).build();

        Loan closed = Cleanup.closing(read, Date.from(TestContexts.NOW));

        assertEquals(LoanStatus.CLOSED, closed.getLoanStatus());
        assertEquals("CNY", closed.getDetails().getCurrency());
        assertEquals("loan-1", closed.getLoanId());
        assertEquals(LoanStatus.ACTIVE, read.getLoanStatus());
        assertEquals(new BigDecimal("123.45"), read.getDetails().getOutstandingPrincipalBalance());
        assertNull(read.getDetails().getClosedOn());
    }

    @Test
    void alreadyCleanIsSkippedAndIdempotent() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState first = run(afterLoan);
        RunState second = run(afterLoan);

        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.closeLoan=SKIPPED Cleanup.closeCreditApproval=SKIPPED Cleanup.verifyLoan=SUCCEEDED"
                + " Cleanup.verifyCreditApproval=SUCCEEDED Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED",
                statuses(first));
        assertEquals("loan already CLOSED", message(first, "Cleanup.closeLoan"));
        assertEquals("credit approval already CLOSED", message(first, "Cleanup.closeCreditApproval"));
        assertEquals(statuses(first), statuses(second));
        verify(client, never()).updateLoan(any());
        verify(client, never()).closeCreditApproval(anyString(), any());
    }

    @Test
    void failuresAreRecordedAndEveryActionIsAttempted() throws Exception {
        // A fresh object per GET, since Cleanup edits the one it sends.
        when(client.getLoan("loan-1")).thenAnswer(call -> loan(LoanStatus.ACTIVE));
        when(client.updateLoan(any())).thenThrow(new LPGInvalidRequestException("400 Bad Request",
                LpgErrors.http(400, "{\"message\":\"Illegal argument(s) from the client\"}")));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(anyString(), any())).thenThrow(new LPGInvalidRequestException("400"));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.closeLoan=FAILED Cleanup.closeCreditApproval=FAILED Cleanup.verifyLoan=FAILED"
                + " Cleanup.verifyCreditApproval=FAILED Cleanup.verifyApplication=SUCCEEDED Cleanup=FAILED",
                statuses(out));
        assertEquals("LPGInvalidRequestException status=400 message=Illegal argument(s) from the client",
                message(out, "Cleanup.closeLoan"));
        assertEquals("loan=ACTIVE still open", message(out, "Cleanup.verifyLoan"));
        assertEquals("4 cleanup action(s) failed", last(out).message());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        assertNull(out.failed(), "a cleanup failure is not a step failure");
        assertFalse(Thread.currentThread().isInterrupted(), "only an interrupt sets the thread's flag");
    }

    @Test
    void oneFailingVerifyGetDoesNotHideTheOthers() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED))
                .thenThrow(new LPGNonTransientServiceException("500 Internal Server Error"));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertEquals("LPGNonTransientServiceException", message(out, "Cleanup.verifyLoan"));
        assertEquals("creditApproval=CLOSED", message(out, "Cleanup.verifyCreditApproval"));
        assertEquals("application=CLOSED", message(out, "Cleanup.verifyApplication"));
        assertEquals("1 cleanup action(s) failed", last(out).message());
    }

    @Test
    void aCreditApprovalTheRunHasNoIdForIsFoundAndClosed() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(CreditApproval.builder().creditApprovalId("ca-1").applicationId("app-1")
                        .creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));

        RunState out = run(afterConfirm);

        assertEquals("Cleanup.readApplication=SUCCEEDED Cleanup.findCreditApproval=SUCCEEDED"
                + " Cleanup.closeCreditApproval=SUCCEEDED Cleanup.verifyCreditApproval=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("CLOSED", message(out, "Cleanup.readApplication"));
        assertEquals("application CLOSED: its credit approval ca-1 is closed below",
                message(out, "Cleanup.findCreditApproval"));
        assertEquals("app-1", row(out, "Cleanup.findCreditApproval").id());
        assertEquals("ca-1", out.ids().creditApprovalId());
        assertNull(out.cleanupFailed());
        verify(client, never()).abandonApplication(anyString(), any(), any());
    }

    @Test
    void aCreditApprovalThatCannotBeFoundMakesTheSellerNotReusable() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(new LPGNonTransientServiceException("500 Internal Server Error"))
                .thenReturn(CreditApproval.builder().creditApprovalId("ca-x").applicationId("app-2").build())
                .thenReturn(CreditApproval.builder().applicationId("app-1").build());

        RunState failed = run(afterConfirm);
        RunState other = run(afterConfirm);
        RunState noId = run(afterConfirm);

        assertEquals(StepResult.FAILED, row(failed, "Cleanup.findCreditApproval").status());
        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (a credit approval exists that could not be found:"
                + " LPGNonTransientServiceException)", message(failed, "Cleanup.findCreditApproval"));
        assertEquals(Boolean.TRUE, failed.cleanupFailed());
        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (creating again returned another application's"
                + " credit approval)", message(other, "Cleanup.findCreditApproval"));
        assertNull(other.ids().creditApprovalId());
        assertEquals(Boolean.TRUE, other.cleanupFailed());
        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (a credit approval exists that could not be found:"
                + " missing creditApprovalId)", message(noId, "Cleanup.findCreditApproval"));
        for (RunState out : List.of(failed, other, noId)) {
            assertEquals("application already CLOSED", message(out, "Cleanup.abandonApplication"));
        }
        verify(client, never()).closeCreditApproval(anyString(), any());
    }

    @Test
    void aFoundCreditApprovalWithoutAnApplicationIdIsUsed() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        closedCaStubs();

        RunState out = run(afterConfirm);

        assertEquals("ca-1", out.ids().creditApprovalId());
        assertNull(out.cleanupFailed());
    }

    @Test
    void aLoanTheRunHasNoIdForIsFoundWithItsKeyAndClosedBeforeTheCreditApproval() throws Exception {
        // Read before the close, after its refusal, then by the verify.
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.ACTIVE), creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive())
                .thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.createLoan(any(Loan.class))).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .loanStatus(LoanStatus.ACTIVE).build());
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterCa);

        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.findLoan=SUCCEEDED Cleanup.closeLoan=SUCCEEDED Cleanup.closeCreditApproval=SUCCEEDED"
                + " Cleanup.verifyLoan=SUCCEEDED Cleanup.verifyCreditApproval=SUCCEEDED"
                + " Cleanup.verifyApplication=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client).createLoan(sent.capture());
        assertEquals(Support.idempotencyKey(ctx, "run-1", StepPlan.CREATE_LOAN), sent.getValue().getIdempotencyKey());
        assertEquals("ca-1", sent.getValue().getCreditApprovalId());
        assertEquals("loan-1", out.ids().loanId());
        assertEquals("ca-1", row(out, "Cleanup.findLoan").id());
        assertEquals("the run's loan key returned loan loan-1 on this credit approval (the lost one, or a new one if"
                + " the first create never reached LPG); closed below", message(out, "Cleanup.findLoan"));
        assertEquals("ACTIVE -> CLOSED (second try, once its loan read CLOSED)",
                message(out, "Cleanup.closeCreditApproval"));
        assertEquals(List.of(Cleanup.SETTLE), pauses);
        assertNull(out.cleanupFailed());
    }

    @Test
    void anotherCreditApprovalsLoanIsNotClosed() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.createLoan(any(Loan.class))).thenReturn(Loan.builder().loanId("loan-9").creditApprovalId("ca-9")
                .loanStatus(LoanStatus.ACTIVE).build());

        RunState out = run(afterCa);

        assertEquals(Cleanup.NOT_REUSABLE + "creditApprovalId=ca-1 (the run's loan key returned another credit"
                + " approval's loan; it was not closed)", message(out, "Cleanup.findLoan"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.findLoan").status());
        assertNull(out.ids().loanId());
        verify(client, never()).updateLoan(any());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void aLoanThatCannotBeFoundOrClosedMakesTheSellerNotReusable() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.createLoan(any(Loan.class))).thenThrow(new LPGInvalidRequestException("400 Bad Request"))
                .thenReturn(loan(LoanStatus.ACTIVE));
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE));
        when(client.updateLoan(any())).thenThrow(new LPGInvalidRequestException("400 Bad Request"));

        RunState noKey = run(new RunState(null, afterCa.ids(), null, null, null, List.of()));
        RunState notFound = run(afterCa);
        RunState notClosed = run(afterCa);

        assertEquals(Cleanup.NOT_REUSABLE + "creditApprovalId=ca-1 (it has an ACTIVE loan, and without the runId its"
                + " key cannot be rebuilt)", message(noKey, "Cleanup.findLoan"));
        assertEquals(Cleanup.NOT_REUSABLE + "creditApprovalId=ca-1 (it has an ACTIVE loan that could not be found:"
                + " LPGInvalidRequestException)", message(notFound, "Cleanup.findLoan"));
        assertEquals(StepResult.SUCCEEDED, row(notClosed, "Cleanup.findLoan").status());
        assertEquals(StepResult.FAILED, row(notClosed, "Cleanup.closeLoan").status());
        assertEquals("loan-1", notClosed.ids().loanId());
        assertFalse(statuses(noKey).contains("Cleanup.closeLoan"), statuses(noKey));
        assertFalse(statuses(notFound).contains("Cleanup.closeLoan"), statuses(notFound));
        for (RunState out : List.of(noKey, notFound, notClosed)) {
            assertEquals(StepResult.FAILED, row(out, "Cleanup.closeCreditApproval").status());
            assertTrue(message(out, "Cleanup.closeCreditApproval").contains(Cleanup.LOAN_ACTIVE),
                    message(out, "Cleanup.closeCreditApproval"));
            assertEquals(Boolean.TRUE, out.cleanupFailed());
        }
        verify(client, times(3)).closeCreditApproval(eq("ca-1"), any());
        assertTrue(pauses.isEmpty());
    }

    @Test
    void aCreditApprovalCloseRefusedRightAfterItsLoanClosedIsTriedOnceMore() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        // Read before the close, after its refusal, then by the verify.
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.ACTIVE), creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive())
                .thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertNull(out.cleanupFailed(), statuses(out));
        verify(client, times(2)).closeCreditApproval(eq("ca-1"), any());
        verify(client, never()).createLoan(any(Loan.class));
        assertEquals(List.of(Cleanup.SETTLE), pauses);
    }

    @Test
    void aSecondCreditApprovalCloseThatFailsOrLeavesItOpenFails() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive())
                .thenReturn(creditApproval(CreditApprovalStatus.ACTIVE)).thenThrow(loanActive(), loanActive());

        RunState stillOpen = run(afterLoan);
        RunState refusedAgain = run(afterLoan);

        assertEquals("creditApproval=ACTIVE still open after close", message(stillOpen, "Cleanup.closeCreditApproval"));
        assertEquals(StepResult.FAILED, row(stillOpen, "Cleanup.closeCreditApproval").status());
        assertEquals(StepResult.FAILED, row(refusedAgain, "Cleanup.closeCreditApproval").status());
        assertTrue(message(refusedAgain, "Cleanup.closeCreditApproval").startsWith("LPGForbiddenException status=403"));
        assertEquals(Boolean.TRUE, refusedAgain.cleanupFailed());
    }

    @Test
    void aLoansCreditApprovalTheRunHasNoIdForIsClosedAfterIt() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .loanStatus(LoanStatus.ACTIVE).build(), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        closedCaStubs();

        RunState out = run(state(new RunState.Ids(null, null, null, null, "loan-1", null)));

        assertEquals("ACTIVE -> CLOSED; its credit approval ca-1 is closed below", message(out, "Cleanup.closeLoan"));
        assertEquals("ACTIVE -> CLOSED", message(out, "Cleanup.closeCreditApproval"));
        assertNull(out.cleanupFailed(), statuses(out));
    }

    @Test
    void aKnownLoanNamesTheCreditApprovalSoTheApplicationIsNotProbed() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .loanStatus(LoanStatus.CLOSED).build());
        closedCaStubs();

        RunState out = run(state(new RunState.Ids(null, "app-1", null, null, "loan-1", null)));

        assertEquals("loan already CLOSED; its credit approval ca-1 is closed below",
                message(out, "Cleanup.closeLoan"));
        assertEquals("ACTIVE -> CLOSED", message(out, "Cleanup.closeCreditApproval"));
        assertNull(out.cleanupFailed(), statuses(out));
        verify(client, never()).createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(),
                any());
    }

    @Test
    void aCleanupWriteWhoseAnswerWasLostIsReconciledByGet() throws Exception {
        SocketTimeoutException lost = new SocketTimeoutException("Read timed out");
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.ACTIVE),
                loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenThrow(lost).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(lost);
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertEquals("ACTIVE -> CLOSED (retried: SocketTimeoutException)", message(out, "Cleanup.closeLoan"));
        assertEquals("ACTIVE -> CLOSED (answer lost: SocketTimeoutException; GET shows it done)",
                message(out, "Cleanup.closeCreditApproval"));
        assertNull(out.cleanupFailed(), statuses(out));

        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenThrow(lost);
        assertEquals("CONFIRMED -> ABANDONED (answer lost: SocketTimeoutException; GET shows it done)",
                message(run(afterConfirm), "Cleanup.abandonApplication"));
    }

    @Test
    void aLostAnswerIsResentOnlyWhenTheGetShowsItNotDone() throws Exception {
        SocketTimeoutException lost = new SocketTimeoutException("Read timed out");
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenThrow(lost);
        closedCaStubs();

        assertEquals("ACTIVE -> CLOSED (answer lost: SocketTimeoutException; GET shows it done)",
                message(run(afterLoan), "Cleanup.closeLoan"));
        verify(client, times(1)).updateLoan(any());

        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.CONFIRMED), application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenThrow(lost)
                .thenReturn(application(ApplicationStatus.ABANDONED));
        assertEquals("CONFIRMED -> ABANDONED (retried: SocketTimeoutException)",
                message(run(afterConfirm), "Cleanup.abandonApplication"));
    }

    @Test
    void aLoanThatIsNotThisRunsIsNotClosed() throws Exception {
        closedCaStubs();
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-9")
                .loanStatus(LoanStatus.ACTIVE).build(), Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .productCode("ANOTHER_PRODUCT").loanStatus(LoanStatus.ACTIVE).build());

        RunState otherCa = run(afterLoan);
        RunState otherProduct = run(afterLoan);

        assertEquals(Cleanup.NOT_REUSABLE + "loanId=loan-1 (it names another credit approval; it was not closed)",
                message(otherCa, "Cleanup.closeLoan"));
        assertEquals(Cleanup.NOT_REUSABLE + "loanId=loan-1 (it names another product; it was not closed)",
                message(otherProduct, "Cleanup.closeLoan"));
        assertEquals(StepResult.FAILED, row(otherProduct, "Cleanup.closeLoan").status());
        verify(client, never()).updateLoan(any());
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .productCode("YOUR_PRODUCT_CODE").loanStatus(LoanStatus.CLOSED).build());
        assertEquals("loan already CLOSED", message(run(afterLoan), "Cleanup.closeLoan"));
    }

    @Test
    void anApplicationThatClosedUnderTheAbandonMakesTheSellerNotReusable() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.CLOSED));

        RunState closed = run(afterConfirm);

        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (it read CLOSED after the abandon, so it has a credit"
                + " approval the run has no id for)", message(closed, "Cleanup.abandonApplication"));
        assertEquals(StepResult.FAILED, row(closed, "Cleanup.abandonApplication").status());

        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.REJECTED));
        when(client.abandonApplication(anyString(), any(), any())).thenThrow(new SocketTimeoutException("x"));
        assertEquals("CONFIRMED -> REJECTED (answer lost: SocketTimeoutException; GET shows it done)",
                message(run(afterConfirm), "Cleanup.abandonApplication"));
    }

    @Test
    void aClosedApplicationTheFirstReadMissedMakesTheSellerNotReusable() throws Exception {
        when(client.getApplication("app-1")).thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)))
                .thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterConfirm);

        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (it is CLOSED, so it has a credit approval the run"
                + " has no id for)", message(out, "Cleanup.abandonApplication"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.abandonApplication").status());
        verify(client, never()).abandonApplication(anyString(), any(), any());
    }

    @Test
    void aLostCloseRefusedOnItsRepeatForAnActiveLoanIsStillHandled() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.ACTIVE), creditApproval(CreditApprovalStatus.ACTIVE),
                creditApproval(CreditApprovalStatus.CLOSED));
        when(client.closeCreditApproval(eq("ca-1"), any()))
                .thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)), loanActive())
                .thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertEquals("ACTIVE -> CLOSED (second try, once its loan read CLOSED (answer lost:"
                + " LPGNonTransientServiceException status=500; GET shows it done))",
                message(out, "Cleanup.closeCreditApproval"));
        assertNull(out.cleanupFailed(), statuses(out));
    }

    @Test
    void aCreditApprovalCloseRefusedWhileTheLoanStillReadsActiveIsNotRetried() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.ACTIVE));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        verify(client, times(1)).closeCreditApproval(eq("ca-1"), any());
        assertEquals("ACTIVE -> ACTIVE", message(out, "Cleanup.closeLoan"));
        assertEquals("loan=ACTIVE still open", message(out, "Cleanup.verifyLoan"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.closeCreditApproval").status());
        assertTrue(pauses.isEmpty());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void anInterruptedPauseFailsTheCloseAndKeepsTheInterruptFlag() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        Cleanup interrupted = new Cleanup(duration -> {
            throw new InterruptedException("stop");
        });

        RunState out;
        try {
            out = StepDispatcher.execute("Cleanup", interrupted, ctx, afterLoan);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }

        assertEquals("InterruptedException", message(out, "Cleanup.closeCreditApproval"));
        assertEquals("Cleanup.readApplication=SUCCEEDED "
                + "Cleanup.closeLoan=SKIPPED Cleanup.closeCreditApproval=FAILED Cleanup.verifyLoan=SUCCEEDED"
                + " Cleanup.verifyCreditApproval=FAILED Cleanup.verifyApplication=SUCCEEDED Cleanup=FAILED",
                statuses(out));
        verify(client, times(1)).closeCreditApproval(eq("ca-1"), any());
    }

    /** With the interrupt flag already set, the real sleep throws at once. */
    @Test
    void theDefaultPauseSleepsAndAnInterruptStopsIt() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(loanActive());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out;
        Thread.currentThread().interrupt();
        try {
            out = StepDispatcher.execute("Cleanup", new Cleanup(), ctx, afterLoan);
        } finally {
            Thread.interrupted();
        }

        assertEquals("InterruptedException", message(out, "Cleanup.closeCreditApproval"));
    }

    @Test
    void everyActionRowNamesItsResource() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));

        RunState out = run(afterLoan);

        assertEquals("Cleanup.readApplication=app-1 "
                + "Cleanup.closeLoan=loan-1 Cleanup.closeCreditApproval=ca-1 Cleanup.verifyLoan=loan-1"
                + " Cleanup.verifyCreditApproval=ca-1 Cleanup.verifyApplication=app-1 Cleanup=null",
                out.results().stream().map(r -> r.step() + "=" + r.id()).collect(Collectors.joining(" ")));
    }

    @Test
    void closeToTheDeadlineNoFurtherActionStarts() throws Exception {
        Instant[] now = {TestContexts.NOW};
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        RunnerContext timed = new RunnerContext(client, ctx.config(), ctx.parameters(), clock,
                TestContexts.NOW.plusSeconds(60));
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE));
        when(client.updateLoan(any())).thenAnswer(call -> {
            now[0] = now[0].plusSeconds(31);
            return loan(LoanStatus.CLOSED);
        });

        RunState noLock = new RunState("run-1", afterLoan.ids(), false, null, null, List.of());

        RunState out = StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), timed, noLock);

        assertEquals("Cleanup.closeLoan=SUCCEEDED Cleanup.closeCreditApproval=FAILED Cleanup.verifyLoan=FAILED"
                + " Cleanup.verifyCreditApproval=FAILED Cleanup.verifyApplication=FAILED Cleanup=FAILED",
                statuses(out));
        assertEquals(Cleanup.NOT_STARTED, message(out, "Cleanup.closeCreditApproval"));
        assertEquals("ca-1", row(out, "Cleanup.closeCreditApproval").id());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        verify(client, never()).closeCreditApproval(any(), any());
        assertEquals("not started: under 30 s of the Lambda's time was left; run cleanupOnly with this run's ids",
                Cleanup.NOT_STARTED);
    }

    @Test
    void anActionStartsWithTheReserveLeft() throws Exception {
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.INQUIRED));
        RunnerContext timed = new RunnerContext(client, ctx.config(), ctx.parameters(), ctx.clock(),
                TestContexts.NOW.plus(Cleanup.RESERVE));

        RunState out = StepDispatcher.execute("Cleanup", new Cleanup(pauses::add), timed, afterOffer);

        assertEquals(StepResult.SKIPPED, row(out, "Cleanup.offer").status());
    }

    @Test
    void actionRowsAreMaskedForMerchantTokens() throws Exception {
        when(client.getOffer("offer-1")).thenThrow(forbidden("no access for fake-merchant-token-1"));

        RunState out = run(afterOffer);

        assertEquals("LPGForbiddenException status=403 message=no access for " + StepDispatcher.MASKED_TOKEN,
                message(out, "Cleanup.offer"));
    }

    @Test
    void afterLockWithoutCaAbandonsAndUnlocks() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1"))
                .thenReturn(accountLock(AccountLockStatus.PARTNER_CONFIRMED), accountLock(AccountLockStatus.UNLOCKED));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterLock);

        assertEquals("Cleanup.readApplication=SUCCEEDED Cleanup.abandonApplication=SUCCEEDED"
                + " Cleanup.unlockAccount=SUCCEEDED Cleanup.verifyApplication=SUCCEEDED"
                + " Cleanup.verifyAccountLock=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("PARTNER_CONFIRMED -> UNLOCKED", message(out, "Cleanup.unlockAccount"));
        assertEquals("lock-1", row(out, "Cleanup.unlockAccount").id());
        assertEquals("accountLock=UNLOCKED", message(out, "Cleanup.verifyAccountLock"));
        assertNull(out.cleanupFailed());
    }

    @Test
    void anAlreadyUnlockedLockIsSkipped() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterLock);

        assertEquals(StepResult.SKIPPED, row(out, "Cleanup.unlockAccount").status());
        assertEquals("account lock already UNLOCKED", message(out, "Cleanup.unlockAccount"));
        verify(client, never()).unlockAccount(anyString(), anyString());
    }

    @Test
    void aLockNotFoundOnTheGetCountsAsReleased() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenThrow(lockNotFound(400));

        RunState onGet = run(afterLock);

        assertEquals(StepResult.SKIPPED, row(onGet, "Cleanup.unlockAccount").status());
        assertEquals("account lock released (not found)", message(onGet, "Cleanup.unlockAccount"));
        assertEquals("accountLock=released (not found)", message(onGet, "Cleanup.verifyAccountLock"));
        assertNull(onGet.cleanupFailed());
        verify(client, never()).unlockAccount(anyString(), anyString());
    }

    @Test
    void aLockNotFoundOnTheUnlockCountsAsReleased() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(AccountLockStatus.LOCKED))
                .thenThrow(lockNotFound(404));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED")).thenThrow(lockNotFound(404));

        RunState onUnlock = run(afterLock);

        assertEquals("account lock released (not found)", message(onUnlock, "Cleanup.unlockAccount"));
        assertNull(onUnlock.cleanupFailed());
    }

    @Test
    void otherLockErrorsStillFail() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenThrow(forbidden("Resource ACCOUNT_LOCK is not found"));

        RunState out = run(afterLock);

        assertEquals(StepResult.FAILED, row(out, "Cleanup.unlockAccount").status());
        assertEquals(StepResult.FAILED, row(out, "Cleanup.verifyAccountLock").status());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void lockNotFoundIsClassifiedByStatusAndMessage() {
        assertTrue(Cleanup.isLockNotFound(lockNotFound(400)));
        assertTrue(Cleanup.isLockNotFound(lockNotFound(404)));
        assertFalse(Cleanup.isLockNotFound(new LPGInvalidRequestException("400",
                LpgErrors.http(400, "{\"message\":\"x\"}"))));
        assertFalse(Cleanup.isLockNotFound(forbidden("Resource ACCOUNT_LOCK is not found")));
    }

    @Test
    void aLockTheCreditApprovalCloseReleasedIsNotUnlocked() throws Exception {
        closedCaStubs();
        when(client.getAccountLock("lock-1")).thenThrow(lockNotFound(400));

        RunState out = run(afterLockAndCa);

        assertEquals("Cleanup.closeCreditApproval=SUCCEEDED Cleanup.unlockAccount=SKIPPED"
                + " Cleanup.verifyCreditApproval=SUCCEEDED Cleanup.verifyApplication=SUCCEEDED"
                + " Cleanup.verifyAccountLock=SUCCEEDED Cleanup=SUCCEEDED", statuses(out));
        assertEquals("account lock released (not found)", message(out, "Cleanup.unlockAccount"));
        assertEquals("lock-1", row(out, "Cleanup.unlockAccount").id());
        verify(client, never()).unlockAccount(anyString(), anyString());
    }

    @Test
    void anAlreadyUnlockedLockIsSkippedAfterTheCreditApprovalClose() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterLockAndCa);

        assertEquals("account lock already UNLOCKED", message(out, "Cleanup.unlockAccount"));
        assertEquals("accountLock=UNLOCKED", message(out, "Cleanup.verifyAccountLock"));
    }

    @Test
    void aLockStillHeldAfterTheCreditApprovalCloseIsUnlocked() throws Exception {
        closedCaStubs();
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(AccountLockStatus.PARTNER_CONFIRMED),
                accountLock(AccountLockStatus.UNLOCKED));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterLockAndCa);

        assertEquals("PARTNER_CONFIRMED -> UNLOCKED", message(out, "Cleanup.unlockAccount"));
        assertNull(out.cleanupFailed(), statuses(out));
    }

    @Test
    void aFailedCreditApprovalCloseStillUnlocks() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(anyString(), any())).thenThrow(new LPGInvalidRequestException("400"));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        when(client.getAccountLock("lock-1"))
                .thenReturn(accountLock(AccountLockStatus.PARTNER_CONFIRMED), accountLock(AccountLockStatus.UNLOCKED));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterLockAndCa);

        assertEquals("PARTNER_CONFIRMED -> UNLOCKED", message(out, "Cleanup.unlockAccount"));
        assertEquals(StepResult.FAILED, row(out, "Cleanup.closeCreditApproval").status());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    @Test
    void aLockTheRunHasNoIdForIsReadFromTheApplicationBeforeTheAbandon() throws Exception {
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.CONFIRMED, "lock-9", true),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-9")).thenReturn(accountLock(AccountLockStatus.PARTNER_CONFIRMED),
                accountLock(AccountLockStatus.UNLOCKED));
        when(client.unlockAccount("lock-9", "PARTNER_DENIED")).thenReturn(accountLock(AccountLockStatus.UNLOCKED));

        RunState out = run(afterConfirm);

        assertEquals("CONFIRMED; account lock lock-9 found", message(out, "Cleanup.readApplication"));
        assertEquals("lock-9", out.ids().accountLockId());
        assertEquals("PARTNER_CONFIRMED -> UNLOCKED", message(out, "Cleanup.unlockAccount"));
        assertEquals("lock-9", row(out, "Cleanup.verifyAccountLock").id());
        assertNull(out.cleanupFailed());
        // One read for the lock id and the abandon, one for the verify.
        verify(client, times(2)).getApplication("app-1");
    }

    @Test
    void aLockThatMayBeHeldButNoIdNamesIsNotReusable() throws Exception {
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.CONFIRMED, " ", true),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));

        RunState abandoned = run(afterConfirm);

        StepResult unlock = row(abandoned, "Cleanup.unlockAccount");
        assertEquals(StepResult.FAILED, unlock.status());
        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (an account lock may be held, and no account lock id"
                + " names it)", unlock.message());
        assertEquals("app-1", unlock.id());
        assertEquals(Boolean.TRUE, abandoned.cleanupFailed());
        verify(client, never()).getAccountLock(anyString());

        closedCaStubs();
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.CLOSED, null, true));

        assertEquals(StepResult.FAILED, row(run(afterCa), "Cleanup.unlockAccount").status());
    }

    @Test
    void theRunsLockBranchCountsAndAnApprovedApplicationHoldsNoLock() throws Exception {
        RunState lockRun = new RunState("run-1", afterConfirm.ids(), true, null, null, List.of());
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));

        assertEquals(StepResult.FAILED, row(run(lockRun), "Cleanup.unlockAccount").status());

        doThrow(new LPGNonTransientServiceException("500")).when(client).getApplication("app-1");
        RunState lockSent = lockRun.withResult(new StepResult("LockAccountAndConfirm", StepResult.FAILED, 1, "x"));
        assertEquals(StepResult.FAILED, row(run(lockSent), "Cleanup.unlockAccount").status());
        RunState notSent = run(lockRun);
        assertTrue(notSent.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())),
                statuses(notSent));

        doReturn(withDetails(ApplicationStatus.APPROVED, null, true), application(ApplicationStatus.ABANDONED))
                .when(client).getApplication("app-1");
        RunState approved = run(lockRun);
        assertTrue(approved.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())),
                statuses(approved));
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.INQUIRED));
        RunState offerOnly = run(new RunState("run-1", afterOffer.ids(), true, null, null, List.of()));
        assertTrue(offerOnly.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())),
                "no application: no lock");
    }

    @Test
    void anApplicationThatNeverReachedTheLockStepHoldsNoLock() throws Exception {
        RunState lockRun = new RunState("run-1", afterConfirm.ids(), true, null, null,
                List.of(new StepResult("ApproveApplication", StepResult.SUCCEEDED, 1, "APPROVED")));
        for (ApplicationStatus status : List.of(ApplicationStatus.REJECTED, ApplicationStatus.ABANDONED)) {
            when(client.getApplication("app-1")).thenReturn(withDetails(status, null, true));

            RunState out = run(lockRun);

            assertTrue(out.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())),
                    statuses(out));
            assertNull(out.cleanupFailed(), status + " " + statuses(out));
        }
    }

    @Test
    void aNoLockRunWithACreditApprovalIdDoesNotReadTheApplication() throws Exception {
        closedCaStubs();

        RunState out = run(new RunState("run-1", afterCa.ids(), false, null, null, List.of()));

        assertTrue(out.results().stream().noneMatch(r -> "Cleanup.readApplication".equals(r.step())),
                statuses(out));
        verify(client, times(1)).getApplication("app-1");
    }

    @Test
    void aRequiredLockNoIdNamesIsNotReusableWhenItsReleaseFailed() throws Exception {
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.CONFIRMED, null, true));
        when(client.abandonApplication(anyString(), any(), any())).thenThrow(new LPGNonTransientServiceException(
                "500"));

        RunState abandonFailed = run(afterConfirm);

        StepResult unlock = row(abandonFailed, "Cleanup.unlockAccount");
        assertEquals(StepResult.FAILED, unlock.status());
        assertEquals(Cleanup.NOT_REUSABLE + "applicationId=app-1 (an account lock may be held, and no account lock"
                + " id names it)", unlock.message());
        assertEquals(Boolean.TRUE, abandonFailed.cleanupFailed());

        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.CLOSED, null, true));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.closeCreditApproval(anyString(), any())).thenThrow(new LPGNonTransientServiceException("500"));

        assertEquals(StepResult.FAILED, row(run(afterCa), "Cleanup.unlockAccount").status());
    }

    @Test
    void anApplicationThatNeedsNoLockAddsNoUnlockRow() throws Exception {
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.ABANDONED, null, false),
                withDetails(ApplicationStatus.ABANDONED, null, null));

        RunState noLock = run(afterConfirm);
        RunState unknown = run(afterConfirm);

        assertTrue(noLock.results().stream().noneMatch(r -> r.step().equals("Cleanup.unlockAccount")));
        assertTrue(unknown.results().stream().noneMatch(r -> r.step().equals("Cleanup.unlockAccount")));
    }

    @Test
    void anUnlockThatFailsIsTriedOnceMoreKeepingTheFirstError() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(AccountLockStatus.LOCKED));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED"))
                .thenThrow(new LPGNonTransientServiceException("500 Internal Server Error"))
                .thenReturn(accountLock(AccountLockStatus.UNLOCKED))
                .thenThrow(new LPGNonTransientServiceException("500 Internal Server Error"));

        RunState second = run(afterLock);

        assertEquals("LOCKED -> UNLOCKED (second try; first: LPGNonTransientServiceException)",
                message(second, "Cleanup.unlockAccount"));
        assertEquals(StepResult.SUCCEEDED, row(second, "Cleanup.unlockAccount").status());
        RunState twice = run(afterLock);
        assertEquals(StepResult.FAILED, row(twice, "Cleanup.unlockAccount").status());
        assertEquals("LPGNonTransientServiceException (second try; first: LPGNonTransientServiceException)",
                message(twice, "Cleanup.unlockAccount"));
        assertEquals(List.of(Cleanup.SETTLE, Cleanup.SETTLE), pauses);
    }

    @Test
    void lockVerifyIsAPositiveCheck() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getAccountLock("lock-1")).thenReturn(accountLock(null));
        when(client.unlockAccount("lock-1", "PARTNER_DENIED")).thenReturn(accountLock(null));

        RunState out = run(afterLock);

        assertEquals("accountLock=null still open", message(out, "Cleanup.verifyAccountLock"));
        assertEquals(Boolean.TRUE, out.cleanupFailed());
    }

    /**
     * A lock refused with a 404 (the seller has no deposit account) is treated as never made: the run's own cleanup
     * ends clean, as a CleanupOnly of the same ids does.
     */
    @Test
    void aLockLpgRefusedMadeNothingToUnlock() throws Exception {
        StepResult refused = new StepResult("LockAccountAndConfirm", StepResult.FAILED, 1, "LPGInvalidRequestException"
                + " status=404 requestId=r-1 message=Resource Payment Account details is not found");
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.APPROVED, null, true),
                application(ApplicationStatus.ABANDONED));
        when(client.abandonApplication(anyString(), any(), any())).thenReturn(application(ApplicationStatus.ABANDONED));

        RunState out = run(afterConfirm.withResult(refused).withFailed());

        assertTrue(out.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())), statuses(out));
        assertNull(out.cleanupFailed(), statuses(out));
        StepResult lost = new StepResult("LockAccountAndConfirm", StepResult.FAILED, 1, "LPGNonTransientServiceException"
                + " status=503 requestId=r-2");
        when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.APPROVED, null, true),
                application(ApplicationStatus.ABANDONED));
        assertEquals(StepResult.FAILED, row(run(afterConfirm.withResult(lost).withFailed()), "Cleanup.unlockAccount")
                .status(), "a 5xx may have made the lock");
        // A retry's 4xx is recorded as LPG's answer alone, as Support.transition throws it: only a 404 made nothing.
        for (String status : List.of("409", "400")) {
            StepResult second = new StepResult("LockAccountAndConfirm", StepResult.FAILED, 1,
                    "LPGInvalidRequestException status=" + status + " requestId=r-3 message=Invalid state");
            when(client.getApplication("app-1")).thenReturn(withDetails(ApplicationStatus.APPROVED, null, true),
                    application(ApplicationStatus.ABANDONED));
            assertEquals(StepResult.FAILED, row(run(afterConfirm.withResult(second).withFailed()),
                    "Cleanup.unlockAccount").status(), "a " + status + " may be a retry finding the lock made");
        }
    }
}
