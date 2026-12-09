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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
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
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreateLenderLoanDataRequest;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalDetails;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.LenderLoanData;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class StepsTest {
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);
    private final RunState afterOffer = new RunState("run-1", null, null, null, null, List.of()).withOfferId("offer-1");
    private final RunState afterApplication = afterOffer.withApplicationId("app-1");

    @Test
    void theIdempotencyKeyIsUuidThreeOfPartnerRunAndStep() {
        assertEquals("4c54d2d1-d48d-3d03-a66d-40594f42a4be", Support.idempotencyKey(ctx, "run-1", "CreateOffer"));
        assertEquals(key("CreateOffer"), Support.idempotencyKey(ctx, "run-1", "CreateOffer"));
    }

    static String key(String step) {
        return UUID.nameUUIDFromBytes(("YOUR_PARTNER_CODE/run-1/" + step).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    private StepFailedException fails(Step step, RunState state) {
        return assertThrows(StepFailedException.class, () -> step.run(ctx, state));
    }

    private Step.Outcome mismatch(Step step, RunState state) throws Exception {
        Step.Outcome out = step.run(ctx, state);
        assertEquals(StepResult.FAILED, out.status(), out.message());
        return out;
    }

    @Test
    void createOfferSendsTheRunsTermsAndTheProductsCurrencyForTheFirstToken() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.OPEN));

        Step.Outcome out = new CreateOffer().run(ctx, afterOffer.withoutId("offerId"));

        ArgumentCaptor<Offer> sent = ArgumentCaptor.forClass(Offer.class);
        verify(client).createOffer(sent.capture(), eq(TestContexts.MERCHANT_TOKEN), eq(key("CreateOffer")));
        Offer request = sent.getValue();
        assertEquals(List.of("YOUR_PARTNER_CODE", "YOUR_PRODUCT_CODE", "US"),
                List.of(request.getPartnerCode(), request.getProductCode(), request.getMarketplaceCountry()));
        assertEquals(List.of(new BigDecimal("10000"), new BigDecimal("10000"), new BigDecimal("0.12"),
                new BigDecimal("0.12"), "USD", 12, "MONTH"), List.of(request.getDetails().getMinAmount(),
                request.getDetails().getMaxAmount(), request.getDetails().getMinApr(),
                request.getDetails().getMaxApr(), request.getDetails().getCurrency(), request.getDetails().getTerm(),
                request.getDetails().getTermUnit()));
        assertNull(request.getDetails().getMinRepaymentRate(), "an APR product's offer carries no rate");
        assertNull(request.getDetails().getMaxRepaymentRate());
        assertEquals(Date.from(TestContexts.NOW.plus(7, ChronoUnit.DAYS)), request.getDetails().getExpireOn());
        assertEquals("offer-1", out.state().ids().offerId());
        assertEquals(StepResult.SUCCEEDED, out.status());
        assertEquals("OPEN", out.message());
    }

    @Test
    void createOfferUsesTheRunsOptions() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.OPEN));
        RunnerContext run = TestContexts.context(client, Map.of("merchantIndex", 1, "amount", "500", "apr", "0.2",
                "term", "6", "termUnit", "week", "offerExpiryDays", "3"));

        new CreateOffer().run(run, afterOffer);

        ArgumentCaptor<Offer> sent = ArgumentCaptor.forClass(Offer.class);
        verify(client).createOffer(sent.capture(), eq("fake-merchant-token-1"), eq(key("CreateOffer")));
        assertEquals(List.of(new BigDecimal("500"), new BigDecimal("500"), new BigDecimal("0.2"),
                new BigDecimal("0.2"), 6, "WEEK"), List.of(sent.getValue().getDetails().getMinAmount(),
                sent.getValue().getDetails().getMaxAmount(), sent.getValue().getDetails().getMinApr(),
                sent.getValue().getDetails().getMaxApr(), sent.getValue().getDetails().getTerm(),
                sent.getValue().getDetails().getTermUnit()));
        assertEquals(Date.from(TestContexts.NOW.plus(3, ChronoUnit.DAYS)), sent.getValue().getDetails().getExpireOn());
    }

    /** The offer records the terms it sent; the application's steps send those, not the run's options again. */
    @Test
    void theOffersTermsAreRecordedAndTheApplicationsStepsSendTheStatesTerms() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.OPEN));
        RunnerContext run = TestContexts.context(client, Map.of("amount", "500"));
        assertEquals("amount 500 (run option) · apr 0.12 (default) · term 12 (default) · termUnit MONTH (default) ·"
                + " processingFee 0 (default)", new CreateOffer().run(run, afterOffer).state().terms().line());

        ChosenTerms chosen = new ChosenTerms(new ChosenTerms.Values(new BigDecimal("40000"), new BigDecimal("0.07"), 3,
                "WEEK", BigDecimal.ONE), Map.of());
        RunState held = afterApplication.withTerms(chosen);
        when(client.receiveApplication("app-1", Date.from(TestContexts.NOW), 3, "WEEK", new BigDecimal("40000"),
                new BigDecimal("0.07"))).thenReturn(application(ApplicationStatus.RECEIVED));
        assertEquals("RECEIVED", new ReceiveApplication().run(ctx, held).message());
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 3, "WEEK", new BigDecimal("40000"),
                new BigDecimal("0.07"), false, false)).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("APPROVED", new ApproveApplication().run(ctx, held).message());
    }

    @Test
    void createOfferNeedsTheRunIdAndATokenAtTheMerchantIndex() throws Exception {
        assertEquals("CreateOffer failed: missing runId", fails(new CreateOffer(), RunState.empty()).getMessage());

        RunnerContext third = TestContexts.context(client, Map.of("merchantIndex", 2));
        assertEquals("Invalid run option: merchantIndex (the secret has 2 token(s))", assertThrows(
                StepFailedException.class, () -> StepDispatcher.execute("CreateOffer", new CreateOffer(), third,
                        afterOffer)).result().message());
        verify(client, never()).createOffer(any(), anyString(), anyString());
    }

    @Test
    void createOfferStatusMismatchKeepsTheOffer() throws Exception {
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.INQUIRED));

        Step.Outcome out = mismatch(new CreateOffer(), afterOffer.withoutId("offerId"));

        assertEquals("offer status expected OPEN, got INQUIRED", out.message());
        assertEquals("offer-1", out.state().ids().offerId());
    }

    @Test
    void createOfferWithoutIdFails() throws Exception {
        when(client.createOffer(any(), anyString(), anyString()))
                .thenReturn(Offer.builder().offerStatus(OfferStatus.OPEN).build());

        assertEquals("CreateOffer failed: missing offerId",
                fails(new CreateOffer(), afterOffer.withoutId("offerId")).getMessage());
    }

    @Test
    void inquireOffer() throws Exception {
        when(client.inquireOffer("offer-1")).thenReturn(offer(OfferStatus.INQUIRED));
        assertEquals("INQUIRED", new InquireOffer().run(ctx, afterOffer).message());

        when(client.inquireOffer("offer-1")).thenReturn(offer(OfferStatus.OPEN));
        assertEquals("offer status expected INQUIRED, got OPEN", mismatch(new InquireOffer(), afterOffer).message());
        verify(client, never()).getOffer(anyString());
    }

    @Test
    void eachStepNamesTheIdItLacks() {
        assertEquals("InquireOffer failed: missing offerId", fails(new InquireOffer(), RunState.empty()).getMessage());
        assertEquals("CreateApplication failed: missing offerId",
                fails(new CreateApplication(), RunState.empty()).getMessage());
        for (Step step : List.of(new ReceiveApplication(), new ApproveApplication(), new ConfirmApplication(),
                new LockAccountAndConfirm(), new CreateCreditApproval())) {
            assertEquals(step.name() + " failed: missing applicationId", fails(step, afterOffer).getMessage());
        }
        assertEquals("ConfirmAccountLock failed: missing accountLockId",
                fails(new ConfirmAccountLock(), afterApplication).getMessage());
        assertEquals("CreateLoan failed: missing creditApprovalId",
                fails(new CreateLoan(), afterApplication).getMessage());
        assertEquals("ReportLoanData failed: missing loanId",
                fails(new ReportLoanData(), afterApplication).getMessage());
    }

    @Test
    void createApplication() throws Exception {
        when(client.createApplication("offer-1", Date.from(TestContexts.NOW)))
                .thenReturn(application(ApplicationStatus.CREATED));
        Step.Outcome out = new CreateApplication().run(ctx, afterOffer);
        assertEquals("app-1", out.state().ids().applicationId());
        assertEquals("CREATED", out.message());

        when(client.createApplication(anyString(), any())).thenReturn(application(ApplicationStatus.RECEIVED));
        Step.Outcome failed = mismatch(new CreateApplication(), afterOffer);
        assertEquals("application status expected CREATED, got RECEIVED", failed.message());
        assertEquals("app-1", failed.state().ids().applicationId());
    }

    @Test
    void createApplicationRefusesAnotherOffersApplication() throws Exception {
        when(client.createApplication(eq("offer-1"), any())).thenReturn(Application.builder().applicationId("app-9")
                .offerId("offer-9").applicationStatus(ApplicationStatus.CREATED).build());

        StepFailedException e = fails(new CreateApplication(), afterOffer);

        assertEquals("CreateApplication failed: LPG returned application app-9 of another offer; offerId=offer-1",
                e.getMessage());
        when(client.createApplication(eq("offer-1"), any())).thenReturn(Application.builder().applicationId("app-1")
                .offerId("offer-1").applicationStatus(ApplicationStatus.CREATED).build());
        assertEquals("app-1", new CreateApplication().run(ctx, afterOffer).state().ids().applicationId());
    }

    @Test
    void createApplicationWithoutIdFails() throws Exception {
        when(client.createApplication(anyString(), any()))
                .thenReturn(Application.builder().applicationStatus(ApplicationStatus.CREATED).build());

        assertEquals("CreateApplication failed: missing applicationId",
                fails(new CreateApplication(), afterOffer).getMessage());
    }

    @Test
    void createApplicationRetriesOnceAfterTimeout() throws Exception {
        when(client.createApplication(eq("offer-1"), any()))
                .thenThrow(new SocketTimeoutException("Read timed out"))
                .thenReturn(application(ApplicationStatus.CREATED));

        Step.Outcome out = new CreateApplication().run(ctx, afterOffer);

        verify(client, times(2)).createApplication(eq("offer-1"), any());
        assertEquals("app-1", out.state().ids().applicationId());
        assertEquals("CREATED (retried: SocketTimeoutException)", out.message());
    }

    @Test
    void createApplicationOutcomeUnknownWhenRetryFails() throws Exception {
        when(client.createApplication(eq("offer-1"), any()))
                .thenThrow(new SocketTimeoutException("Read timed out"))
                .thenThrow(new IOException("wrapped", new SocketTimeoutException("again")));

        StepFailedException e = fails(new CreateApplication(), afterOffer);

        verify(client, times(2)).createApplication(eq("offer-1"), any());
        assertEquals("CreateApplication failed: outcome unknown after a retry (SocketTimeoutException, then "
                + "IOException (cause SocketTimeoutException)); an application may exist for"
                + " offerId=offer-1", e.getMessage());
    }

    @Test
    void createApplicationDoesNotRetryOtherFailures() throws Exception {
        LPGForbiddenException refused = new LPGForbiddenException("403 Forbidden");
        when(client.createApplication(eq("offer-1"), any())).thenThrow(refused);

        assertSame(refused, assertThrows(LPGForbiddenException.class,
                () -> new CreateApplication().run(ctx, afterOffer)));
        verify(client, times(1)).createApplication(eq("offer-1"), any());
    }

    @Test
    void sdkErrorsFailTheStepThatCalled() throws Exception {
        RunState withCa = afterApplication.withCreditApprovalId("ca-1");
        when(client.receiveApplication(anyString(), any(), anyInt(), anyString(), any(), any()))
                .thenThrow(new LPGInvalidRequestException("400 Bad Request", http(400)));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CREATED));
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any())).thenThrow(new LPGNonTransientServiceException("500", http(500)));

        StepFailedException receive = assertThrows(StepFailedException.class,
                () -> StepDispatcher.execute("ReceiveApplication", new ReceiveApplication(), ctx, withCa));
        StepFailedException loan = assertThrows(StepFailedException.class,
                () -> StepDispatcher.execute("CreateLoan", new CreateLoan(), ctx, withCa));

        assertEquals("ReceiveApplication failed: LPGInvalidRequestException status=400", receive.getMessage());
        assertEquals("CreateLoan failed: outcome unknown after a retry (LPGNonTransientServiceException status=500,"
                + " then LPGNonTransientServiceException status=500)", loan.getMessage());
        assertEquals("app-1", receive.result().id());
        assertNull(loan.result().id());
        // The refused transition is read once; the create that got a 500 is sent once more with the same key.
        verify(client, times(1)).getApplication("app-1");
        verify(client, times(2)).createLoan(any());
    }

    @Test
    void receiveApplication() throws Exception {
        when(client.receiveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"))).thenReturn(application(ApplicationStatus.RECEIVED));
        assertEquals("RECEIVED", new ReceiveApplication().run(ctx, afterApplication).message());

        when(client.receiveApplication(anyString(), any(), anyInt(), anyString(), any(), any()))
                .thenReturn(application(ApplicationStatus.CREATED));
        assertEquals("application status expected RECEIVED, got CREATED",
                mismatch(new ReceiveApplication(), afterApplication).message());
    }

    @Test
    void approveApplicationSendsTheRunsFlags() throws Exception {
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"), false, false)).thenReturn(application(ApplicationStatus.APPROVED));
        Step.Outcome approved = new ApproveApplication().run(ctx, afterApplication);
        assertEquals("APPROVED", approved.message());
        assertEquals(Boolean.FALSE, approved.state().accountLockRequired());

        RunnerContext changeOnly = TestContexts.context(client, Map.of("accountChangeRequired", true));
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"), false, true)).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("APPROVED", new ApproveApplication().run(changeOnly, afterApplication).message());

        RunnerContext lockOnly = TestContexts.context(client, Map.of("accountLockRequired", true));
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"), true, false)).thenReturn(application(ApplicationStatus.REJECTED));
        Step.Outcome out = new ApproveApplication().run(lockOnly, afterApplication);
        assertEquals(StepResult.FAILED, out.status());
        assertEquals("application status expected APPROVED, got REJECTED", out.message());
        assertNull(out.state().accountLockRequired());
    }

    @Test
    void approveApplicationTakesTheLockFlagFromLpgsAnswer() throws Exception {
        Application approved = application(ApplicationStatus.APPROVED);
        approved.setDetails(ApplicationDetails.builder().accountLockRequired(true).build());
        when(client.approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(), anyBoolean(),
                anyBoolean())).thenReturn(approved);
        assertEquals(Boolean.TRUE, new ApproveApplication().run(ctx, afterApplication).state()
                .accountLockRequired());

        approved.setDetails(ApplicationDetails.builder().build());
        Step.Outcome noLock = new ApproveApplication().run(ctx, afterApplication);
        assertEquals(Boolean.FALSE, noLock.state().accountLockRequired());
        assertEquals(StepResult.SUCCEEDED, noLock.status(), "no lock asked, none required");
        RunnerContext lock = TestContexts.context(client, Map.of("accountLockRequired", true));
        Step.Outcome locked = new ApproveApplication().run(lock, afterApplication);
        assertEquals(Boolean.TRUE, locked.state().accountLockRequired(), "details without the flag: the run's");
        assertEquals(StepResult.SUCCEEDED, locked.status(), "a lock asked, and LPG doesn't say otherwise");
    }

    @Test
    void approveApplicationFailsWhenLpgDropsTheLockTheRunAskedFor() throws Exception {
        Application approved = application(ApplicationStatus.APPROVED);
        approved.setDetails(ApplicationDetails.builder().accountLockRequired(false).build());
        when(client.approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(), anyBoolean(),
                anyBoolean())).thenReturn(approved);

        Step.Outcome out = new ApproveApplication().run(TestContexts.context(client,
                Map.of("accountLockRequired", true)), afterApplication);

        assertEquals(StepResult.FAILED, out.status());
        assertEquals("the run asked for the account-lock path, and LPG's answer requires no lock", out.message());
        assertEquals(Boolean.FALSE, out.state().accountLockRequired());
    }

    @Test
    void approveApplicationFailsWhenLpgsLockSkipsAHookedStep() throws Exception {
        Application approved = application(ApplicationStatus.APPROVED);
        approved.setDetails(ApplicationDetails.builder().accountLockRequired(true).build());
        when(client.approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(), anyBoolean(),
                anyBoolean())).thenReturn(approved);

        Step.Outcome out = new ApproveApplication().run(TestContexts.context(client,
                Map.of("failAfterStep", "ConfirmApplication")), afterApplication);

        assertEquals(StepResult.FAILED, out.status());
        assertEquals("LPG's answer requires an account lock, so the hook on ConfirmApplication would never fire",
                out.message());
        assertEquals(Boolean.TRUE, out.state().accountLockRequired());
    }

    /**
     * A product priced by a repayment rate: the offer carries the rate as its range, receive and approve send it with
     * the APR as interest, the credit approval takes the approved rate, and the loan copies the credit approval's.
     */
    @Test
    void aRepaymentRateProductSendsItsRateOnEveryCall() throws Exception {
        RunnerContext mca = TestContexts.context(client, Map.of("pricing", "REPAYMENT_RATE",
                "repaymentRate", "0.07"));
        when(client.createOffer(any(), anyString(), anyString())).thenReturn(offer(OfferStatus.OPEN));
        RunState offered = new CreateOffer().run(mca, afterOffer).state();
        ArgumentCaptor<Offer> sent = ArgumentCaptor.forClass(Offer.class);
        verify(client).createOffer(sent.capture(), anyString(), anyString());
        assertEquals(List.of(new BigDecimal("0.07"), new BigDecimal("0.07"), new BigDecimal("0.12")), List.of(sent
                .getValue().getDetails().getMinRepaymentRate(), sent.getValue().getDetails().getMaxRepaymentRate(),
                sent.getValue().getDetails().getMaxApr()), "the rate, and the APR as today");
        RunState app = offered.withApplicationId("app-1");

        when(client.receiveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("0.07"),
                new BigDecimal("10000"), new BigDecimal("0.12"))).thenReturn(application(ApplicationStatus.RECEIVED));
        assertEquals("RECEIVED", new ReceiveApplication().run(mca, app).message());
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("0.07"),
                new BigDecimal("10000"), new BigDecimal("0.12"), false, false)).thenReturn(application(
                ApplicationStatus.APPROVED));
        assertEquals("APPROVED", new ApproveApplication().run(mca, app).message());

        ApplicationDetails approved = ApplicationDetails.builder().approvedTerm(12).approvedTermUnit("MONTH")
                .approvedAmount(new BigDecimal("10000")).approvedInterest(new BigDecimal("0.09"))
                .approvedRepaymentRate(new BigDecimal("0.07")).currency("USD").build();
        CreateCreditApproval.create(mca, "app-1", approved);
        verify(client).createCreditApproval("app-1", 12, "MONTH", new BigDecimal("0.07"), new BigDecimal("0.09"),
                new BigDecimal("10000"), "USD", BigDecimal.ZERO);

        LoanDetails loan = CreateLoan.request(mca, "r", "ca-1", CreditApprovalDetails.builder().term(12)
                .termUnit("MONTH").amount(new BigDecimal("10000")).interest(new BigDecimal("0.09")).repaymentRate(
                        new BigDecimal("0.07")).currency("USD").processingFee(BigDecimal.ZERO).build()).getDetails();
        assertEquals(List.of(new BigDecimal("0.07"), new BigDecimal("0.09"), new BigDecimal("0.09")), List.of(loan
                .getRepaymentRate(), loan.getInterest(), loan.getApr()), "the rate, and the interest as APR too");

        CreateCreditApproval.create(mca, "app-2", ApplicationDetails.builder().approvedApr(new BigDecimal("0.08"))
                .approvedInterest(new BigDecimal("0.09")).approvedRepaymentRate(new BigDecimal("0.07")).build());
        verify(client).createCreditApproval("app-2", 12, "MONTH", new BigDecimal("0.07"), new BigDecimal("0.09"),
                new BigDecimal("10000"), "USD", BigDecimal.ZERO);
        CreateCreditApproval.create(mca, "app-3", ApplicationDetails.builder().approvedApr(new BigDecimal("0.08"))
                .approvedRepaymentRate(BigDecimal.ZERO).build());
        verify(client).createCreditApproval("app-3", 12, "MONTH", new BigDecimal("0.08"), new BigDecimal("10000"),
                "USD", BigDecimal.ZERO);
        CreateCreditApproval.create(ctx, "app-4", ApplicationDetails.builder().approvedRepaymentRate(BigDecimal.ZERO)
                .approvedInterest(new BigDecimal("0.09")).build());
        verify(client).createCreditApproval("app-4", 12, "MONTH", new BigDecimal("0.09"), new BigDecimal("10000"),
                "USD", BigDecimal.ZERO);
        LoanDetails bare = CreateLoan.request(mca, "r", "ca-1", CreditApprovalDetails.builder().repaymentRate(
                new BigDecimal("0.07")).build()).getDetails();
        assertEquals(new BigDecimal("0.12"), bare.getInterest(), "no interest nor APR: the run's");
        LoanDetails both = CreateLoan.request(mca, "r", "ca-1", CreditApprovalDetails.builder().apr(new BigDecimal(
                "0.08")).interest(new BigDecimal("0.09")).repaymentRate(new BigDecimal("0.07")).build()).getDetails();
        assertEquals(List.of(new BigDecimal("0.08"), new BigDecimal("0.09")), List.of(both.getApr(),
                both.getInterest()), "each as given");
        LoanDetails noInterest = CreateLoan.request(mca, "r", "ca-1", CreditApprovalDetails.builder().apr(
                new BigDecimal("0.08")).repaymentRate(new BigDecimal("0.07")).build()).getDetails();
        assertEquals(new BigDecimal("0.08"), noInterest.getInterest(), "a rated loan's interest: its APR when none");
        LoanDetails placeholder = CreateLoan.request(mca, "r", "ca-1", CreditApprovalDetails.builder().apr(
                new BigDecimal("0.08")).interest(new BigDecimal("0.08")).repaymentRate(BigDecimal.ZERO).build())
                .getDetails();
        assertNull(placeholder.getRepaymentRate(), "a zero rate is none: an APR loan");
        assertNull(placeholder.getInterest());
    }

    /** An offer that requires automated repayments: the approval says so, by either overload. */
    @Test
    void anOfferWithAutomatedRepaymentsIsApprovedWithThem() throws Exception {
        ChosenTerms automated = new ChosenTerms(new ChosenTerms.Values(new BigDecimal("10000"), new BigDecimal("0.12"),
                12, "MONTH", BigDecimal.ZERO), Map.of(), true);
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"), false, false, true)).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("APPROVED", new ApproveApplication().run(ctx, afterApplication.withTerms(automated)).message());

        ChosenTerms rated = new ChosenTerms(new ChosenTerms.Values(new BigDecimal("10000"), new BigDecimal("0.12"), 12,
                "MONTH", BigDecimal.ZERO, new BigDecimal("0.07")), Map.of(), true);
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("0.07"),
                new BigDecimal("10000"), new BigDecimal("0.12"), false, false, true)).thenReturn(application(
                ApplicationStatus.APPROVED));
        assertEquals("APPROVED", new ApproveApplication().run(ctx, afterApplication.withTerms(rated)).message());
        verify(client, never()).approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(),
                anyBoolean(), anyBoolean());

        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockRequired(false).automatedRepaymentsEnabled(true)
                .build());
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 12, "MONTH", new BigDecimal("10000"),
                new BigDecimal("0.12"), false, false, true)).thenReturn(confirmed);
        Step.Outcome lpgConfirmed = new ApproveApplication().run(ctx, afterApplication.withTerms(automated));
        assertEquals("CONFIRMED (by LPG on approval)", lpgConfirmed.message(), "LPG confirms a 3PAR approval");
        assertEquals("CONFIRMED (by LPG on approval: no call)", new ConfirmApplication().run(ctx, lpgConfirmed
                .state()).message());
    }

    /** LPG may confirm an application as it approves it, and lock it too: the run's confirm and lock then skip it. */
    @Test
    void anApplicationLpgConfirmsOnApprovalSkipsTheRunsConfirmAndLock() throws Exception {
        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockRequired(false).build());
        when(client.approveApplication(eq("app-1"), any(), anyInt(), anyString(), any(), any(), eq(false), eq(false)))
                .thenReturn(confirmed);

        Step.Outcome approved = new ApproveApplication().run(ctx, afterApplication);

        assertEquals(StepResult.SUCCEEDED, approved.status());
        assertEquals("CONFIRMED (by LPG on approval)", approved.message());
        assertEquals(Boolean.TRUE, approved.state().confirmedOnApproval());
        Step.Outcome confirm = new ConfirmApplication().run(ctx, approved.state());
        assertEquals(StepResult.SUCCEEDED, confirm.status());
        assertEquals("CONFIRMED (by LPG on approval: no call)", confirm.message());
        verify(client, never()).confirmApplication(anyString(), any());
        assertNull(approved.state().ids().accountLockId(), "no lock named, none kept");
        RunState read = Support.mapper().readValue(Support.mapper().writeValueAsString(approved.state()),
                RunState.class);
        assertEquals(Boolean.TRUE, read.confirmedOnApproval(), "the flag reaches the next stage");
        assertNull(new RunState.Flags(null, null, null, false).confirmedOnApproval(), "false is absent");
        for (RunState next : List.of(read.withFailed(), read.withCleanupFailed(true), read.withAccountLockRequired(
                true), read.withOfferId("o"), read.withFromId(null, RunState.Ids.NONE, null))) {
            assertEquals(Boolean.TRUE, next.confirmedOnApproval(), next.toString());
        }

        confirmed.setDetails(ApplicationDetails.builder().accountLockRequired(false).accountLockId("stray").build());
        Step.Outcome stray = new ApproveApplication().run(ctx, afterApplication);
        assertEquals("CONFIRMED (by LPG on approval, naming a lock it does not require: cleanup unlocks it)",
                stray.message());
        assertEquals("stray", stray.state().ids().accountLockId(), "kept, so cleanup unlocks it");
    }

    @Test
    void anApplicationLpgConfirmsAndLocksOnApprovalKeepsItsLockForTheLockConfirmation() throws Exception {
        Application locked = application(ApplicationStatus.CONFIRMED);
        locked.setDetails(ApplicationDetails.builder().accountLockRequired(true).accountLockId("lock-token").build());
        when(client.approveApplication(eq("app-1"), any(), anyInt(), anyString(), any(), any(), eq(false), eq(false)))
                .thenReturn(locked);

        Step.Outcome approved = new ApproveApplication().run(ctx, afterApplication);

        assertEquals("CONFIRMED (by LPG on approval, with its account lock)", approved.message());
        RunnerContext lockRun = TestContexts.context(client, Map.of("accountLockRequired", true));
        when(client.approveApplication(eq("app-1"), any(), anyInt(), anyString(), any(), any(), eq(true), eq(false)))
                .thenThrow(new LPGNonTransientServiceException("500"));
        when(client.getApplication("app-1")).thenReturn(locked);
        Step.Outcome reconciled = new ApproveApplication().run(lockRun, afterApplication);
        assertEquals(StepResult.SUCCEEDED, reconciled.status(), "a lost answer, then a read that reads it CONFIRMED");
        assertEquals("lock-token", reconciled.state().ids().accountLockId());
        assertEquals(Boolean.TRUE, approved.state().accountLockRequired());
        assertEquals("lock-token", approved.state().ids().accountLockId());
        Step.Outcome lock = new LockAccountAndConfirm().run(ctx, approved.state());
        assertEquals(StepResult.SUCCEEDED, lock.status());
        assertEquals("CONFIRMED and locked (by LPG on approval: no call)", lock.message());
        verify(client, never()).lockAccountAndConfirmApplication(anyString());
        when(client.confirmAccountLock("lock-token")).thenReturn(AccountLock.builder().accountLockStatus(
                AccountLockStatus.PARTNER_CONFIRMED).build());
        assertEquals("PARTNER_CONFIRMED", new ConfirmAccountLock().run(ctx, lock.state()).message(), "the partner"
                + " still confirms LPG's lock");
        when(client.lockAccountAndConfirmApplication("app-1")).thenReturn(locked);
        assertEquals("CONFIRMED", new LockAccountAndConfirm().run(ctx, afterApplication.withAccountLockId("lock-token"))
                .message(), "a lock id alone, with no confirmation on approval, is locked as before");

        locked.setDetails(ApplicationDetails.builder().accountLockRequired(true).build());
        Step.Outcome nameless = new ApproveApplication().run(ctx, afterApplication);
        assertEquals(StepResult.FAILED, nameless.status());
        assertEquals("LPG confirmed the application on approval and requires an account lock, but names none",
                nameless.message());
    }

    @Test
    void lockAccountAndConfirmCapturesTheLockToken() throws Exception {
        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockId("lock-token").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenReturn(confirmed);

        Step.Outcome out = new LockAccountAndConfirm().run(ctx, afterApplication);

        assertEquals("CONFIRMED", out.message());
        assertEquals("lock-token", out.state().ids().accountLockId());
    }

    @Test
    void lockAccountAndConfirmNeedsTheLockToken() throws Exception {
        when(client.lockAccountAndConfirmApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        Step.Outcome noLock = mismatch(new LockAccountAndConfirm(), afterApplication);
        assertEquals("missing details.accountLockId (application CONFIRMED); an account lock may be held for this "
                + "application", noLock.message());
        assertEquals("app-1", noLock.state().ids().applicationId());

        Application blank = application(ApplicationStatus.CONFIRMED);
        blank.setDetails(ApplicationDetails.builder().accountLockId(" ").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenReturn(blank);
        assertTrue(mismatch(new LockAccountAndConfirm(), afterApplication).message()
                .startsWith("missing details.accountLockId"));

        Application approved = application(ApplicationStatus.APPROVED);
        approved.setDetails(ApplicationDetails.builder().accountLockId("lock-token").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenReturn(approved);
        Step.Outcome notConfirmed = mismatch(new LockAccountAndConfirm(), afterApplication);
        assertEquals("application status expected CONFIRMED, got APPROVED", notConfirmed.message());
        assertEquals("lock-token", notConfirmed.state().ids().accountLockId());
    }

    @Test
    void lockAccountAndConfirmReconcilesALostAnswerByGet() throws Exception {
        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockId("lock-token").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenThrow(new LPGNonTransientServiceException("500"));
        when(client.getApplication("app-1")).thenReturn(confirmed, application(ApplicationStatus.CONFIRMED));

        Step.Outcome out = new LockAccountAndConfirm().run(ctx, afterApplication);

        assertEquals("lock-token", out.state().ids().accountLockId());
        assertEquals("CONFIRMED (answer lost: LPGNonTransientServiceException; GET shows it done)", out.message());
        verify(client, times(1)).lockAccountAndConfirmApplication("app-1");

        // CONFIRMED without a lock id is not done: it is sent once more and a last GET decides.
        StepFailedException e = assertThrows(StepFailedException.class,
                () -> new LockAccountAndConfirm().run(ctx, afterApplication));
        assertEquals("LockAccountAndConfirm failed: not done after a retry (LPGNonTransientServiceException, then"
                + " LPGNonTransientServiceException)", e.getMessage());
        verify(client, times(3)).lockAccountAndConfirmApplication("app-1");
    }

    @Test
    void lockAccountAndConfirmRefusedAsAlreadyDoneIsDone() throws Exception {
        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockId("lock-token").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenThrow(new LPGInvalidRequestException("400",
                http(400)));
        when(client.getApplication("app-1")).thenReturn(confirmed);

        Step.Outcome out = new LockAccountAndConfirm().run(ctx, afterApplication);

        assertEquals("CONFIRMED (refused: LPGInvalidRequestException status=400; GET shows it done)", out.message());
        assertEquals("lock-token", out.state().ids().accountLockId());
    }

    @Test
    void lockAccountAndConfirmSendsAgainWhenTheGetShowsItNotConfirmed() throws Exception {
        Application confirmed = application(ApplicationStatus.CONFIRMED);
        confirmed.setDetails(ApplicationDetails.builder().accountLockId("lock-token").build());
        when(client.lockAccountAndConfirmApplication("app-1")).thenThrow(new LPGNonTransientServiceException("500"))
                .thenReturn(confirmed);
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.APPROVED));

        Step.Outcome out = new LockAccountAndConfirm().run(ctx, afterApplication);

        assertEquals("lock-token", out.state().ids().accountLockId());
        assertTrue(out.message().startsWith("CONFIRMED (retried: "), out.message());
    }

    @Test
    void confirmAccountLockReconcilesALostAnswerByGet() throws Exception {
        RunState locked = afterApplication.withAccountLockId("lock-1");
        when(client.confirmAccountLock("lock-1")).thenThrow(new LPGNonTransientServiceException("500"));
        when(client.getAccountLock("lock-1"))
                .thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.PARTNER_CONFIRMED).build());

        Step.Outcome out = new ConfirmAccountLock().run(ctx, locked);

        assertTrue(out.message().startsWith("PARTNER_CONFIRMED (answer lost: "), out.message());
        verify(client, times(1)).confirmAccountLock("lock-1");

        // Still LOCKED: the confirm is sent once more and a last GET decides.
        when(client.getAccountLock("lock-1"))
                .thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.LOCKED).build());
        assertThrows(StepFailedException.class, () -> new ConfirmAccountLock().run(ctx, locked));
        verify(client, times(3)).confirmAccountLock("lock-1");
    }

    @Test
    void confirmAccountLock() throws Exception {
        RunState locked = afterApplication.withAccountLockId("lock-1");
        when(client.confirmAccountLock("lock-1"))
                .thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.PARTNER_CONFIRMED).build());
        assertEquals("PARTNER_CONFIRMED", new ConfirmAccountLock().run(ctx, locked).message());

        when(client.confirmAccountLock("lock-1"))
                .thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.LOCKED).build());
        assertEquals("account lock status expected PARTNER_CONFIRMED, got LOCKED",
                mismatch(new ConfirmAccountLock(), locked).message());
    }

    @Test
    void receiveAndApproveSendTheRunsTerms() throws Exception {
        RunnerContext terms = TestContexts.context(client, Map.of("amount", "500", "apr", "0.2", "term", "30",
                "termUnit", "DAY"));
        when(client.receiveApplication("app-1", Date.from(TestContexts.NOW), 30, "DAY", new BigDecimal("500"),
                new BigDecimal("0.2"))).thenReturn(application(ApplicationStatus.RECEIVED));
        when(client.approveApplication("app-1", Date.from(TestContexts.NOW), 30, "DAY", new BigDecimal("500"),
                new BigDecimal("0.2"), false, false)).thenReturn(application(ApplicationStatus.APPROVED));

        assertEquals("RECEIVED", new ReceiveApplication().run(terms, afterApplication).message());
        assertEquals("APPROVED", new ApproveApplication().run(terms, afterApplication).message());
    }

    @Test
    void confirmApplication() throws Exception {
        when(client.confirmApplication("app-1", Date.from(TestContexts.NOW)))
                .thenReturn(application(ApplicationStatus.CONFIRMED));
        assertEquals("CONFIRMED", new ConfirmApplication().run(ctx, afterApplication).message());

        when(client.confirmApplication(anyString(), any())).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("application status expected CONFIRMED, got APPROVED",
                mismatch(new ConfirmApplication(), afterApplication).message());
    }

    @Test
    void createCreditApprovalUsesApprovedApplicationValues() throws Exception {
        Application approved = application(ApplicationStatus.CONFIRMED);
        approved.setDetails(ApplicationDetails.builder().approvedTerm(6).approvedTermUnit("WEEK")
                .approvedApr(new BigDecimal("0.08")).approvedAmount(new BigDecimal("20000")).currency("CNY").build());
        when(client.getApplication("app-1")).thenReturn(approved);
        when(client.createCreditApproval("app-1", 6, "WEEK", new BigDecimal("0.08"), new BigDecimal("20000"), "CNY",
                new BigDecimal("25"))).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        RunnerContext fee = TestContexts.context(client, Map.of("processingFee", "25"));

        Step.Outcome out = new CreateCreditApproval().run(fee, afterApplication);

        assertEquals("ca-1", out.state().ids().creditApprovalId());
        assertEquals("ACTIVE", out.message());
        RunnerContext mca = TestContexts.context(client, Map.of("pricing", "REPAYMENT_RATE", "processingFee", "25"));
        assertEquals("ACTIVE (LPG's approval carries no repayment rate: the credit approval is priced by APR)",
                new CreateCreditApproval().run(mca, afterApplication).message(), "a rate the approval lacks is said");
    }

    @Test
    void createCreditApprovalFallsBackToTheRunsTermsAndTheProductsCurrency() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval("app-1", 12, "MONTH", new BigDecimal("0.12"), new BigDecimal("10000"), "USD",
                BigDecimal.ZERO)).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        assertEquals("ca-1", new CreateCreditApproval().run(ctx, afterApplication).state().ids().creditApprovalId());

        Application empty = application(ApplicationStatus.CONFIRMED);
        empty.setDetails(ApplicationDetails.builder().build());
        when(client.getApplication("app-1")).thenReturn(empty);
        when(client.createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(creditApproval(CreditApprovalStatus.CLOSED));
        Step.Outcome failed = mismatch(new CreateCreditApproval(), afterApplication);
        verify(client, times(2)).createCreditApproval("app-1", 12, "MONTH", new BigDecimal("0.12"),
                new BigDecimal("10000"), "USD", BigDecimal.ZERO);
        assertEquals("credit approval status expected ACTIVE, got CLOSED", failed.message());
        assertEquals("ca-1", failed.state().ids().creditApprovalId());
    }

    @Test
    void createCreditApprovalWithoutIdFails() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(CreditApproval.builder().creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());

        assertEquals("CreateCreditApproval failed: missing creditApprovalId",
                fails(new CreateCreditApproval(), afterApplication).getMessage());
    }

    @Test
    void createCreditApprovalRefusesAnotherApplicationsCreditApproval() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CONFIRMED));
        when(client.createCreditApproval(anyString(), anyInt(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(CreditApproval.builder().creditApprovalId("ca-9").applicationId("app-9")
                        .creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());

        StepFailedException e = fails(new CreateCreditApproval(), afterApplication);

        assertEquals("CreateCreditApproval failed: LPG returned credit approval ca-9 of another application;"
                + " applicationId=app-1", e.getMessage());
        assertNull(e.result().id());
    }

    @Test
    void createLoanSendsTheCreditApprovalsValues() throws Exception {
        RunState withCa = afterApplication.withCreditApprovalId("ca-1");
        when(client.getCreditApproval("ca-1")).thenReturn(CreditApproval.builder().details(
                CreditApprovalDetails.builder().amount(new BigDecimal("5000")).apr(new BigDecimal("0.2")).term(6)
                        .termUnit("WEEK").currency("CNY").processingFee(BigDecimal.TEN).build()).build());
        when(client.createLoan(any())).thenReturn(loan(LoanStatus.ACTIVE));

        Step.Outcome out = new CreateLoan().run(ctx, withCa);

        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client).createLoan(sent.capture());
        Loan loan = sent.getValue();
        assertEquals(List.of("ca-1", "YOUR_PARTNER_CODE", "YOUR_PRODUCT_CODE", "US"), List.of(
                loan.getCreditApprovalId(), loan.getPartnerCode(), loan.getProductCode(),
                loan.getMarketplaceCountry()));
        assertEquals(LoanStatus.ACTIVE, loan.getLoanStatus());
        assertEquals(key("CreateLoan"), loan.getIdempotencyKey());
        LoanDetails details = loan.getDetails();
        // Expects the credit approval's values, not the run's terms or the product's currency.
        assertEquals(List.of(new BigDecimal("5000"), new BigDecimal("0.2"), 6, "WEEK", "CNY", BigDecimal.TEN),
                List.of(details.getAmount(), details.getApr(), details.getTerm(), details.getTermUnit(),
                        details.getCurrency(), details.getProcessingFee()));
        assertEquals(List.of(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
                List.of(details.getTotalPrincipalRepaid(), details.getTotalInterestRepaid(),
                        details.getTotalFeesRepaid(), details.getPastDueAmount()));
        assertEquals(Date.from(TestContexts.NOW), details.getCreatedOn());
        assertNull(details.getInterest(), "an APR loan carries no interest or rate");
        assertNull(details.getRepaymentRate());
        assertEquals(Date.from(TestContexts.NOW.plus(42, ChronoUnit.DAYS)), details.getMatureOn(), "6 weeks on");
        when(client.getCreditApproval("ca-1")).thenReturn(CreditApproval.builder().details(CreditApprovalDetails
                .builder().term(6).termUnit("FORTNIGHT").build()).build());
        assertEquals(Date.from(TestContexts.NOW.atZone(java.time.ZoneOffset.UTC).plusMonths(6).toInstant()),
                CreateLoan.request(ctx, "r", "ca-1", client.getCreditApproval("ca-1").getDetails()).getDetails()
                        .getMatureOn(), "a unit this tool does not know: the run's own, MONTH");
        assertEquals("loan-1", out.state().ids().loanId());
        assertEquals("ACTIVE (matures 2026-11-10, as sent)", out.message());
        Loan answered = loan(LoanStatus.ACTIVE);
        answered.setDetails(LoanDetails.builder().matureOn(Date.from(Instant.parse("2027-01-31T00:00:00Z"))).build());
        when(client.createLoan(any())).thenReturn(answered);
        assertEquals("ACTIVE (matures 2027-01-31)", new CreateLoan().run(ctx, withCa).message(), "LPG's own date");
    }

    /**
     * LPG's credit approval may give its unit in lower case: CreateLoan and cleanup's search for a lost loan take it.
     */
    @Test
    void aLowerCaseUnitFromLpgMaturesTheLoanAndCleanupFindsALostOne() throws Exception {
        CreditApproval ca = creditApproval(CreditApprovalStatus.ACTIVE);
        ca.setDetails(CreditApprovalDetails.builder().term(3).termUnit("week").build());
        CreditApproval closed = creditApproval(CreditApprovalStatus.CLOSED);
        // CreateLoan reads it once; cleanup reads it before the close, after the refused close, then to verify.
        when(client.getCreditApproval("ca-1")).thenReturn(ca, ca, ca, closed);
        Loan found = loan(LoanStatus.ACTIVE);
        found.setCreditApprovalId("ca-1");
        when(client.createLoan(any())).thenReturn(found);
        Date threeWeeks = Date.from(TestContexts.NOW.plus(21, ChronoUnit.DAYS));

        Step.Outcome out = new CreateLoan().run(ctx, afterApplication.withCreditApprovalId("ca-1"));

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client).createLoan(sent.capture());
        assertEquals(threeWeeks, sent.getValue().getDetails().getMatureOn(), "3 weeks on, not the run's MONTH");
        assertEquals("week", sent.getValue().getDetails().getTermUnit(), "LPG's unit sent back as LPG gave it");

        when(client.closeCreditApproval(eq("ca-1"), any())).thenThrow(new LPGForbiddenException("403 Forbidden",
                http(403, "{\"message\":\"Resource LOAN is in invalid ACTIVE state, expected states: [CLOSED]\"}")))
                .thenReturn(closed);
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE), loan(LoanStatus.CLOSED));
        when(client.updateLoan(any())).thenReturn(loan(LoanStatus.CLOSED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CLOSED));
        RunState lost = StepDispatcher.execute("Cleanup", new Cleanup(pause -> { }), ctx,
                afterApplication.withCreditApprovalId("ca-1"));

        StepResult findLoan = lost.results().stream().filter(r -> "Cleanup.findLoan".equals(r.step())).findFirst()
                .orElseThrow();
        assertEquals(StepResult.SUCCEEDED, findLoan.status(), findLoan.message());
        verify(client, times(2)).createLoan(sent.capture());
        assertEquals(threeWeeks, sent.getValue().getDetails().getMatureOn(), "cleanup rebuilds the same request");
        assertEquals("loan-1", lost.ids().loanId());
    }

    /** A month on is the same day of the month, or a shorter month's last day. */
    @Test
    void aLoanMaturesItsTermAfterItIsMade() {
        assertEquals(Instant.parse("2028-09-29T10:15:30Z"), CreateLoan.maturity(TestContexts.NOW, 24, "MONTH")
                .orElseThrow().toInstant());
        assertEquals(Instant.parse("2026-10-09T10:15:30Z"), CreateLoan.maturity(TestContexts.NOW, 10, "DAY")
                .orElseThrow().toInstant());
        assertEquals(Instant.parse("2026-10-13T10:15:30Z"), CreateLoan.maturity(TestContexts.NOW, 2, "week")
                .orElseThrow().toInstant(), "LPG's unit in any case");
        assertEquals(Instant.parse("2027-02-28T10:15:30Z"), CreateLoan.maturity(Instant.parse("2026-08-31T10:15:30Z"),
                6, "MONTH").orElseThrow().toInstant());
        assertEquals(Optional.empty(), CreateLoan.maturity(TestContexts.NOW, 1, "YEAR"));
    }

    @Test
    void createLoanFallsBackToTheRunsTermsAndKeepsAMismatchedLoan() throws Exception {
        RunState withCa = afterApplication.withCreditApprovalId("ca-1");
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any())).thenReturn(loan(LoanStatus.OVERDUE));

        Step.Outcome failed = mismatch(new CreateLoan(), withCa);

        ArgumentCaptor<Loan> sent = ArgumentCaptor.forClass(Loan.class);
        verify(client).createLoan(sent.capture());
        LoanDetails fallback = sent.getValue().getDetails();
        assertEquals(List.of(new BigDecimal("10000"), new BigDecimal("0.12"), 12, "MONTH", "USD", BigDecimal.ZERO),
                List.of(fallback.getAmount(), fallback.getApr(), fallback.getTerm(), fallback.getTermUnit(),
                        fallback.getCurrency(), fallback.getProcessingFee()));
        assertEquals("loan status expected ACTIVE, got OVERDUE", failed.message());
        assertEquals("loan-1", failed.state().ids().loanId());
    }

    @Test
    void createLoanRefusesAnotherCreditApprovalsLoan() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any())).thenReturn(Loan.builder().loanId("loan-9").creditApprovalId("ca-9")
                .loanStatus(LoanStatus.ACTIVE).build());

        StepFailedException e = fails(new CreateLoan(), afterApplication.withCreditApprovalId("ca-1"));

        assertEquals("CreateLoan failed: LPG returned loan loan-9 of another credit approval; creditApprovalId=ca-1",
                e.getMessage());
        when(client.createLoan(any())).thenReturn(Loan.builder().loanId("loan-1").creditApprovalId("ca-1")
                .loanStatus(LoanStatus.ACTIVE).build());
        assertEquals("loan-1", new CreateLoan().run(ctx, afterApplication.withCreditApprovalId("ca-1")).state().ids()
                .loanId());
    }

    @Test
    void createLoanWithoutIdFails() throws Exception {
        when(client.getCreditApproval("ca-1")).thenReturn(creditApproval(CreditApprovalStatus.ACTIVE));
        when(client.createLoan(any())).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).build());

        assertEquals("CreateLoan failed: missing loanId",
                fails(new CreateLoan(), afterApplication.withCreditApprovalId("ca-1")).getMessage());
    }

    @Test
    void reportLoanDataUsesAFreshInterval() throws Exception {
        RunState withLoan = afterApplication.withCreditApprovalId("ca-1").withLoanId("loan-1");
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE)
                .details(LoanDetails.builder().createdOn(Date.from(TestContexts.NOW.minusSeconds(40))).build())
                .build());
        when(client.createLenderLoanData(any())).thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-1").build());

        Step.Outcome out = new ReportLoanData().run(ctx, withLoan);

        ArgumentCaptor<CreateLenderLoanDataRequest> sent = ArgumentCaptor.forClass(CreateLenderLoanDataRequest.class);
        verify(client).createLenderLoanData(sent.capture());
        CreateLenderLoanDataRequest request = sent.getValue();
        Instant midnight = TestContexts.NOW.truncatedTo(ChronoUnit.DAYS);
        assertEquals(Date.from(midnight), request.getLenderLoanAggregatedData().getAggregationIntervalStartDate());
        assertEquals(Date.from(midnight), request.getLenderLoanAggregatedData().getAggregationIntervalEndDate());
        assertEquals(Date.from(TestContexts.NOW.minusSeconds(60)), request.getSnapshotDate());
        assertEquals(LoanStatus.ACTIVE, request.getLenderLoanSnapshotData().getLoanStatus());
        assertEquals(List.of("loan-1", "USD", "US", "YOUR_PARTNER_CODE", "YOUR_PRODUCT_CODE",
                ReportLoanData.CREATED_BY), List.of(request.getLoanId(), request.getCurrencyCode(),
                request.getMarketplaceCountry(), request.getPartnerCode(), request.getProductCode(),
                request.getCreatedBy()));
        assertEquals(key("ReportLoanData"), request.getIdempotencyKey());
        assertEquals("REPORTED lenderLoanDataId=ld-1", out.message());
    }

    @Test
    void reportLoanDataReportsTheLoansCurrency() throws Exception {
        RunState withLoan = afterApplication.withCreditApprovalId("ca-1").withLoanId("loan-1");
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE)
                .details(LoanDetails.builder().currency("CNY").build()).build());
        when(client.createLenderLoanData(any())).thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-1").build());

        new ReportLoanData().run(ctx, withLoan);

        ArgumentCaptor<CreateLenderLoanDataRequest> sent = ArgumentCaptor.forClass(CreateLenderLoanDataRequest.class);
        verify(client).createLenderLoanData(sent.capture());
        assertEquals("CNY", sent.getValue().getCurrencyCode());
    }

    @Test
    void reportLoanDataStartsOnTheLoansDayButNeverAfterTheEnd() throws Exception {
        RunState withLoan = afterApplication.withLoanId("loan-1");
        when(client.createLenderLoanData(any())).thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-1").build());
        Instant earlier = TestContexts.NOW.minus(2, ChronoUnit.DAYS);
        Instant later = TestContexts.NOW.plus(1, ChronoUnit.DAYS);
        ArgumentCaptor<CreateLenderLoanDataRequest> sent = ArgumentCaptor.forClass(CreateLenderLoanDataRequest.class);

        for (Instant createdOn : List.of(earlier, later)) {
            when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanId("loan-1").loanStatus(LoanStatus.ACTIVE)
                    .details(LoanDetails.builder().createdOn(Date.from(createdOn)).build()).build());
            new ReportLoanData().run(ctx, withLoan);
        }

        verify(client, times(2)).createLenderLoanData(sent.capture());
        assertEquals(Date.from(earlier.truncatedTo(ChronoUnit.DAYS)),
                sent.getAllValues().get(0).getLenderLoanAggregatedData().getAggregationIntervalStartDate());
        assertEquals(Date.from(TestContexts.NOW.truncatedTo(ChronoUnit.DAYS)),
                sent.getAllValues().get(1).getLenderLoanAggregatedData().getAggregationIntervalStartDate());
    }

    @Test
    void reportLoanDataRequiresAnActiveLoan() throws Exception {
        when(client.getLoan("loan-1")).thenReturn(Loan.builder().loanStatus(LoanStatus.CLOSED).build());

        assertEquals("loan status expected ACTIVE, got CLOSED",
                mismatch(new ReportLoanData(), afterApplication.withLoanId("loan-1")).message());
        verify(client, never()).createLenderLoanData(any());
    }

    @Test
    void reportLoanDataCanBeSkipped() throws Exception {
        RunnerContext skip = TestContexts.context(client, Map.of("skipReporting", true));

        Step.Outcome out = new ReportLoanData().run(skip, afterApplication.withLoanId("loan-1"));

        assertEquals(StepResult.SKIPPED, out.status());
        assertEquals("skipReporting", out.message());
        verify(client, never()).getLoan(anyString());
    }

    private RunState reportable() throws IOException {
        when(client.getLoan("loan-1")).thenReturn(loan(LoanStatus.ACTIVE));
        return afterApplication.withCreditApprovalId("ca-1").withLoanId("loan-1");
    }

    @Test
    void reportLoanDataRetriesOnceAfterATimeoutWithTheSameRequest() throws Exception {
        when(client.createLenderLoanData(any())).thenThrow(new SocketTimeoutException("Read timed out"))
                .thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-2").build());

        Step.Outcome out = new ReportLoanData().run(ctx, reportable());

        assertEquals("REPORTED lenderLoanDataId=ld-2 (retried: SocketTimeoutException)", out.message());
        ArgumentCaptor<CreateLenderLoanDataRequest> sent = ArgumentCaptor.forClass(CreateLenderLoanDataRequest.class);
        verify(client, times(2)).createLenderLoanData(sent.capture());
        assertSame(sent.getAllValues().get(0), sent.getAllValues().get(1));
    }

    @Test
    void reportLoanDataRetryThatFindsAnOverlapCountsAsReported() throws Exception {
        when(client.createLenderLoanData(any())).thenThrow(new SocketTimeoutException("Read timed out"))
                .thenThrow(new LPGInvalidRequestException("400 Bad Request",
                        http(400, "{\"message\":\"Aggregation interval overlaps an existing one\"}")));

        Step.Outcome out = new ReportLoanData().run(ctx, reportable());

        assertEquals(StepResult.SUCCEEDED, out.status());
        assertEquals("REPORTED (SocketTimeoutException; the retry found it reported)", out.message());
    }

    @Test
    void reportLoanDataRetryFailuresStillFail() throws Exception {
        RunState state = reportable();
        when(client.createLenderLoanData(any())).thenThrow(new SocketTimeoutException("Read timed out"))
                .thenThrow(new LPGInvalidRequestException("400 Bad Request", http(400, "{\"message\":\"other\"}")));
        assertThrows(LPGInvalidRequestException.class, () -> new ReportLoanData().run(ctx, state));

        // An "overlap" message counts as already reported only in a 400.
        doThrow(new SocketTimeoutException("Read timed out"),
                new LPGNonTransientServiceException("500", http(500, "{\"message\":\"overlap\"}")))
                .when(client).createLenderLoanData(any());
        assertThrows(LPGNonTransientServiceException.class, () -> new ReportLoanData().run(ctx, state));

        doThrow(new SocketTimeoutException("first"), new SocketTimeoutException("second"))
                .when(client).createLenderLoanData(any());
        assertEquals("second", assertThrows(SocketTimeoutException.class,
                () -> new ReportLoanData().run(ctx, state)).getMessage());
    }

    @Test
    void reportLoanDataAlsoRetriesAWrappedTimeoutButNothingElse() throws Exception {
        RunState state = reportable();
        when(client.createLenderLoanData(any())).thenThrow(new IOException("wrapped", new SocketTimeoutException("x")))
                .thenReturn(LenderLoanData.builder().lenderLoanDataId("ld-3").build());
        assertEquals("REPORTED lenderLoanDataId=ld-3 (retried: IOException (cause SocketTimeoutException))",
                new ReportLoanData().run(ctx, state).message());

        doThrow(new IOException("not a timeout")).when(client).createLenderLoanData(any());
        assertThrows(IOException.class, () -> new ReportLoanData().run(ctx, state));
        verify(client, times(3)).createLenderLoanData(any());
    }

    @Test
    void aLostTransitionTheGetShowsUndoneIsSentOnceMore() throws Exception {
        SocketTimeoutException timeout = new SocketTimeoutException("Read timed out");
        String note = " (retried: SocketTimeoutException)";
        when(client.inquireOffer("offer-1")).thenThrow(timeout).thenReturn(offer(OfferStatus.INQUIRED));
        when(client.getOffer("offer-1")).thenReturn(offer(OfferStatus.OPEN));
        assertEquals("INQUIRED" + note, new InquireOffer().run(ctx, afterOffer).message());

        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.CREATED));
        when(client.receiveApplication(anyString(), any(), anyInt(), anyString(), any(), any())).thenThrow(timeout)
                .thenReturn(application(ApplicationStatus.RECEIVED));
        assertEquals("RECEIVED" + note, new ReceiveApplication().run(ctx, afterApplication).message());

        when(client.approveApplication(anyString(), any(), anyInt(), anyString(), any(), any(), anyBoolean(),
                anyBoolean())).thenThrow(timeout).thenReturn(application(ApplicationStatus.APPROVED));
        assertEquals("APPROVED" + note, new ApproveApplication().run(ctx, afterApplication).message());

        when(client.confirmApplication(eq("app-1"), any())).thenThrow(timeout)
                .thenReturn(application(ApplicationStatus.CONFIRMED));
        assertEquals("CONFIRMED" + note, new ConfirmApplication().run(ctx, afterApplication).message());

        verify(client, times(2)).inquireOffer("offer-1");
        verify(client, times(2)).confirmApplication(eq("app-1"), any());
    }
}
