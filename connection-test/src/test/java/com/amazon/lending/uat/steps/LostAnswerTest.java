/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.LpgErrors.http;
import static com.amazon.lending.uat.steps.LpgModels.application;
import static com.amazon.lending.uat.steps.LpgModels.creditApproval;
import static com.amazon.lending.uat.steps.LpgModels.loan;
import static com.amazon.lending.uat.steps.LpgModels.offer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.LenderLoanData;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.amazon.lending.model.OfferStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

class LostAnswerTest {
    private static final SocketTimeoutException TIMEOUT = new SocketTimeoutException("Read timed out");
    private static final String RETRIED = " (retried: SocketTimeoutException)";

    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);
    private final RunState afterOffer = new RunState("run-1", null, null, null, null, List.of()).withOfferId("offer-1");
    private final RunState afterApplication = afterOffer.withApplicationId("app-1");

    private static Offer runOffer() {
        Offer offer = offer(OfferStatus.OPEN);
        offer.setPartnerCode("YOUR_PARTNER_CODE");
        offer.setProductCode("YOUR_PRODUCT_CODE");
        offer.setDetails(OfferDetails.builder().minAmount(new BigDecimal("10000.00")).maxAmount(new BigDecimal("10000"))
                .build());
        return offer;
    }

    private static Offer with(Offer offer, Consumer<Offer> change) {
        change.accept(offer);
        return offer;
    }

    @Test
    void createOfferIsSentAgainWithTheSameKeyAfterATimeout() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenThrow(TIMEOUT).thenReturn(runOffer());

        Step.Outcome out = new CreateOffer().run(ctx, afterOffer.withoutId("offerId"));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).createOffer(any(), eq(TestContexts.MERCHANT_TOKEN), keys.capture());
        assertEquals(List.of(StepsTest.key("CreateOffer"), StepsTest.key("CreateOffer")), keys.getAllValues());
        assertEquals("OPEN" + RETRIED, out.message());
        assertEquals("offer-1", out.state().ids().offerId());
    }

    @Test
    void createOfferDoesNotRetryOtherErrors() throws Exception {
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");
        when(client.createOffer(any(), anyString(), anyString())).thenThrow(refused);

        assertSame(refused, assertThrows(LPGInvalidRequestException.class,
                () -> new CreateOffer().run(ctx, afterOffer)));
        verify(client, times(1)).createOffer(any(), anyString(), anyString());
    }

    @Test
    void aCreateOfferWhoseOutcomeIsUnknownSaysAnOfferMayExist() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenThrow(TIMEOUT);

        StepFailedException e = assertThrows(StepFailedException.class,
                () -> new CreateOffer().run(ctx, afterOffer.withoutId("offerId")));

        assertEquals("CreateOffer failed: outcome unknown after a retry (SocketTimeoutException, then"
                + " SocketTimeoutException); an offer may exist; it ends when it expires, and a new run can still make its own offer ("
                + "if LPG refuses it for your product, use another seller until this one reads ended)",
                e.getMessage());
    }

    @Test
    void anOfferThatDoesNotMatchTheRequestIsNotUsed() throws Exception {
        for (Map.Entry<String, Offer> other : Map.of(
                "partner", with(runOffer(), o -> o.setPartnerCode("OTHER")),
                "product", with(runOffer(), o -> o.setProductCode("OTHER")),
                "min amount", with(runOffer(), o -> o.getDetails().setMinAmount(BigDecimal.ONE)),
                "max amount", with(runOffer(), o -> o.getDetails().setMaxAmount(BigDecimal.ONE))).entrySet()) {
            when(client.createOffer(any(), anyString(), anyString())).thenReturn(other.getValue());

            Step.Outcome out = new CreateOffer().run(ctx, afterOffer.withoutId("offerId"));

            assertEquals(StepResult.FAILED, out.status(), other.getKey());
            assertEquals(CreateOffer.MISMATCH, out.message());
            assertNull(out.state().ids().offerId(), other.getKey());
        }
    }

    @Test
    void anOfferThatEchoesNothingIsNotJudged() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.OPEN),
                with(runOffer(), o -> o.setDetails(OfferDetails.builder().build())), runOffer());

        assertEquals("OPEN", new CreateOffer().run(ctx, afterOffer).message());
        assertEquals("OPEN", new CreateOffer().run(ctx, afterOffer).message());
        assertEquals("OPEN", new CreateOffer().run(ctx, afterOffer).message());
    }

    @Test
    void aLostCreditApprovalAnswerIsFoundThroughTheClosedApplication() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(new LPGNonTransientServiceException("500", http(500)))
                .thenReturn(CreditApproval.builder().creditApprovalId("ca-1").applicationId("app-1")
                        .creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());

        Step.Outcome out = new CreateCreditApproval().run(ctx, afterApplication);

        assertEquals(StepResult.SUCCEEDED, out.status());
        assertEquals("ca-1", out.state().ids().creditApprovalId());
        assertEquals("ACTIVE (answer lost: LPGNonTransientServiceException status=500; the application reads CLOSED,"
                + " and creating again returned its credit approval)", out.message());
        verify(client, times(2)).createCreditApproval(eq("app-1"), eq(12), eq("MONTH"), eq(new BigDecimal("0.12")),
                eq(new BigDecimal("10000")), eq("USD"), eq(BigDecimal.ZERO));
    }

    @Test
    void aRecoveredCreditApprovalThatNamesNoApplicationIsTaken() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(new LPGNonTransientServiceException("500", http(500)))
                .thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));

        assertEquals("ca-1", new CreateCreditApproval().run(ctx, afterApplication).state().ids().creditApprovalId());
    }

    @Test
    void aRecoveredCreditApprovalOfAnotherApplicationIsNotTaken() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(new LPGNonTransientServiceException("500", http(500)))
                .thenReturn(CreditApproval.builder().creditApprovalId("ca-9").applicationId("app-9").build());

        StepFailedException e = assertThrows(StepFailedException.class,
                () -> new CreateCreditApproval().run(ctx, afterApplication));

        assertEquals("answer lost (LPGNonTransientServiceException status=500), and creating again returned another"
                + " application's credit approval; applicationId=app-1", e.result().message());
    }

    @Test
    void aFailedRecoveryCreateNamesWhereTheCreditApprovalIs() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED),
                application(ApplicationStatus.CLOSED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(new LPGNonTransientServiceException("500", http(500)), TIMEOUT);

        StepFailedException e = assertThrows(StepFailedException.class,
                () -> new CreateCreditApproval().run(ctx, afterApplication));

        assertEquals("answer lost (LPGNonTransientServiceException status=500), the application reads CLOSED, and"
                + " creating again failed (SocketTimeoutException); cleanup finds the credit approval through"
                + " applicationId=app-1", e.result().message());
    }

    @Test
    void aLostCreditApprovalAnswerOnAConfirmedApplicationIsNeverSentAgain() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(TIMEOUT);

        assertSame(TIMEOUT, assertThrows(SocketTimeoutException.class,
                () -> new CreateCreditApproval().run(ctx, afterApplication)));
        verify(client, times(1)).createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(),
                any());
        verify(client, times(2)).getApplication("app-1");
    }

    @Test
    void aRefusedCreditApprovalIsNotLookedFor() throws Exception {
        LPGInvalidRequestException refused = new LPGInvalidRequestException("400 Bad Request");
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenThrow(refused);

        assertSame(refused, assertThrows(LPGInvalidRequestException.class,
                () -> new CreateCreditApproval().run(ctx, afterApplication)));
        verify(client, times(1)).getApplication("app-1");
    }

    @Test
    void createLoanIsSentAgainWithTheSameRequestAfterATimeout() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any(Loan.class))).thenThrow(TIMEOUT).thenReturn(loan(LoanStatus.ACTIVE));

        Step.Outcome out = new CreateLoan().run(ctx, afterApplication.withCreditApprovalId("ca-1"));

        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client, times(2)).createLoan(sent.capture());
        assertSame(sent.getAllValues().get(0), sent.getAllValues().get(1));
        assertEquals("ACTIVE (matures 2027-09-29, as sent)" + RETRIED, out.message());
        assertEquals("loan-1", out.state().ids().loanId());
    }

    @Test
    void createLoanDoesNotRetryOtherErrors() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any(Loan.class))).thenThrow(new LPGInvalidRequestException("400"));

        assertThrows(LPGInvalidRequestException.class,
                () -> new CreateLoan().run(ctx, afterApplication.withCreditApprovalId("ca-1")));
        verify(client, times(1)).createLoan(any(Loan.class));
    }

    @Test
    void loanDataForAnotherLoanIsNotUsed() throws Exception {
        RunState afterLoan = afterApplication.withCreditApprovalId("ca-1").withLoanId("loan-1");
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE));
        when(client.createLenderLoanData(any())).thenReturn(
                LenderLoanData.builder().lenderLoanDataId("ld-1").loanId("someone-elses-loan").build())
                .thenThrow(TIMEOUT)
                .thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-2").loanId("someone-elses-loan").build())
                .thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-3").loanId("loan-1").build());

        Step.Outcome first = new ReportLoanData().run(ctx, afterLoan);
        Step.Outcome retried = new ReportLoanData().run(ctx, afterLoan);
        Step.Outcome ours = new ReportLoanData().run(ctx, afterLoan);

        assertEquals(StepResult.FAILED, first.status());
        assertEquals(ReportLoanData.MISMATCH, first.message());
        assertEquals(StepResult.FAILED, retried.status());
        assertEquals(ReportLoanData.MISMATCH, retried.message());
        assertEquals("REPORTED lenderLoanDataId=ld-3", ours.message());
    }

    @Test
    void everyTransitionReadsBeforeItSendsAgain() throws Exception {
        String note = " (answer lost: SocketTimeoutException; GET shows it done)";
        when(client.inquireOffer("offer-1")).thenThrow(TIMEOUT);
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.INQUIRED));
        assertEquals("INQUIRED" + note, new InquireOffer().run(ctx, afterOffer).message());

        when(client.receiveApplication(anyString(), any(), anyInt(), anyString(), any(), any())).thenThrow(TIMEOUT);
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.RECEIVED));
        assertEquals("RECEIVED" + note, new ReceiveApplication().run(ctx, afterApplication).message());

        when(client.approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(), anyBoolean(),
                anyBoolean())).thenThrow(TIMEOUT);
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("APPROVED" + note, new ApproveApplication().run(ctx, afterApplication).message());

        when(client.confirmApplication(eq("app-1"), any())).thenThrow(TIMEOUT);
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        assertEquals("CONFIRMED" + note, new ConfirmApplication().run(ctx, afterApplication).message());

        verify(client, times(1)).inquireOffer("offer-1");
        verify(client, times(1)).receiveApplication(anyString(), any(), anyInt(), anyString(), any(), any());
        verify(client, times(1)).approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(),
                anyBoolean(), anyBoolean());
        verify(client, times(1)).confirmApplication(eq("app-1"), any());
    }

    @Test
    void loseAnswerAfterStepDropsTheIdTheStepGotAndFailsIt() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval(eq("app-1"), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        RunnerContext losing = TestContexts.context(client, Map.of("loseAnswerAfterStep", "CreateCreditApproval"));

        RunState out = StepDispatcher.execute("CreateCreditApproval", new CreateCreditApproval(), losing,
                afterApplication);

        assertNull(out.ids().creditApprovalId());
        assertEquals("app-1", out.ids().applicationId());
        assertEquals(Boolean.TRUE, out.failed());
        StepResult row = TestContexts.last(out);
        assertEquals(StepResult.FAILED, row.status());
        assertEquals("loseAnswerAfterStep requested (ACTIVE; creditApprovalId dropped)", row.message());
        assertNull(row.id());
        RunState other = StepDispatcher.execute("CreateCreditApproval", new CreateCreditApproval(),
                TestContexts.context(client, Map.of("loseAnswerAfterStep", "CreateLoan")), afterApplication);
        assertEquals("ca-1", TestContexts.last(other).id());
        assertNull(other.failed());
        verify(client, never()).abandonApplication(anyString(), any(), any());
    }
}
