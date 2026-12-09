/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalDetails;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.amazon.lending.model.OfferStatus;
import com.amazon.lending.uat.steps.Step.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

class StartFromIdTest {
    static final String OFFER = "amzn1.lending.offer.us.o1";
    static final String APPLICATION = "amzn1.lending.application.us.a1";
    static final String LOCK = "amzn1.lending.accountlock.us.l1";
    static final String CREDIT = "amzn1.lending.creditapproval.us.c1";
    static final String LOAN = "amzn1.lending.loan.us.n1";
    private static final String PRODUCT = "YOUR_PRODUCT_CODE";

    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);

    private Outcome start(String id, Map<String, ?> options) throws Exception {
        Map<String, Object> params = new HashMap<>(options);
        RunnerContext ctx = TestContexts.context(client, params);
        RunState state = RunState.empty().withFromId(new RunState.FromId(id, null, null, new RunState.FromId.Plan(null, null, null), null, List.of()), RunState.Ids
                .NONE, null);
        return new StartFromId().run(ctx, state);
    }

    private Outcome start(String id) throws Exception {
        return start(id, Map.of());
    }

    private void application(ApplicationStatus status, boolean lock, String lockId) throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(OFFER).applicationStatus(status).productCode(PRODUCT).details(ApplicationDetails.builder()
                        .accountLockRequired(lock).accountLockId(lockId).build()).build());
    }

    private static void assertStarted(Outcome outcome, String stage, List<String> done, RunState.Ids ids,
            Boolean lock, String message) {
        assertEquals(StepResult.SUCCEEDED, outcome.status(), outcome.message());
        RunState.FromId from = outcome.state().fromId();
        assertEquals(stage, from.stage());
        assertEquals(done, from.doneSteps());
        assertEquals(done, outcome.state().doneSteps());
        assertEquals(ids, outcome.state().ids(), "the ids the stage's first step needs");
        assertEquals(ids, from.given(), "and they are the partner's");
        assertEquals(lock, outcome.state().accountLockRequired());
        assertEquals(message, outcome.message());
    }

    @Test
    void anOffersRunTakesItsLowestTermsOrAValueInsideItsLimitsAndRefusesOneOutside() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).productCode(PRODUCT)
                .details(OfferDetails.builder().minAmount(new BigDecimal("20000")).maxAmount(new BigDecimal("50000"))
                        .minApr(new BigDecimal("0.08")).maxApr(new BigDecimal("0.1")).term(6).termUnit("MONTH")
                        .build()).build());

        assertEquals("amount 20000 (your offer) · apr 0.08 (your offer) · term 6 (your offer) · termUnit MONTH (your"
                + " offer) · processingFee 0 (default)", start(OFFER).state().terms().line());
        assertEquals("amount 30000 (run option)", start(OFFER, Map.of("amount", 30000)).state().terms().line()
                .split(" · ")[0]);
        Outcome refused = start(OFFER, Map.of("amount", 60000));
        assertEquals(StepResult.FAILED, refused.status());
        assertEquals("Refused: amount 60000 (run option) is outside your offer's 20000-50000: give one inside it, or"
                + " none", refused.message());
        assertNull(refused.state().terms());
        assertNull(refused.state().fromId().stage(), "no stage: nothing runs");
    }

    @Test
    void anApplicationsCreditApprovalsAndLoansTermsAreTheirOwn() throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(OFFER).applicationStatus(ApplicationStatus.RECEIVED).productCode(PRODUCT).details(
                        ApplicationDetails.builder().accountLockRequired(false).offerMinAmount(BigDecimal.ONE)
                                .offerMaxAmount(new BigDecimal("90000")).offerTerm(3).offerTermUnit("MONTH")
                                .requestAmount(new BigDecimal("40000")).requestApr(new BigDecimal("0.07"))
                                .requestTerm(3).requestTermUnit("MONTH").build()).build());
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).details(CreditApprovalDetails
                        .builder().amount(new BigDecimal("8000")).apr(new BigDecimal("0.11")).term(4).termUnit("WEEK")
                        .processingFee(new BigDecimal("12.50")).build()).build());

        assertEquals("amount 40000 (your application) · apr 0.07 (your application) · term 3 (your application) ·"
                + " termUnit MONTH (your application) · processingFee 0 (default)", start(APPLICATION).state()
                .terms().line());
        assertTrue(start(APPLICATION, Map.of("amount", 95000)).message().startsWith("Refused: amount 95000"));
        Outcome reject = start(APPLICATION, Map.of("amount", 95000, "scenario", "reject"));
        assertEquals(StepResult.SUCCEEDED, reject.status(), "rejecting a received application sends no terms");
        assertNull(reject.state().terms());
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .details(LoanDetails.builder().amount(new BigDecimal("7000")).apr(new BigDecimal("0.15")).term(2)
                        .termUnit("MONTH").processingFee(BigDecimal.ONE).build()).build());
        assertEquals("amount 7000 (your loan) · apr 0.15 (your loan) · term 2 (your loan) · termUnit MONTH (your"
                + " loan) · processingFee 1 (your loan)", start(LOAN).state().terms().line());
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(OFFER).applicationStatus(ApplicationStatus.CREATED).productCode(PRODUCT).details(
                        ApplicationDetails.builder().offerMinAmount(new BigDecimal("3000")).offerMaxAmount(
                                new BigDecimal("9000")).offerMinApr(new BigDecimal("0.05")).offerMaxApr(
                                new BigDecimal("0.07")).offerTerm(4).offerTermUnit("WEEK").build()).build());
        assertEquals("amount 3000 (your offer) · apr 0.05 (your offer) · term 4 (your offer) · termUnit WEEK (your"
                + " offer) · processingFee 0 (default)", start(APPLICATION).state().terms().line(), "a created"
                + " application's offer copy");
        assertTrue(start(APPLICATION, Map.of("apr", "0.08")).message().startsWith("Refused: apr 0.08 (run option) is"
                + " outside your offer's 0.05-0.07"));
        assertEquals("amount 3000 (your offer)", start(APPLICATION, Map.of("scenario", "reject")).state().terms()
                .line().split(" · ")[0], "a reject run of a created application receives it: it sends the terms");
        assertEquals("amount 8000 (your credit approval) · apr 0.11 (your credit approval) · term 4 (your credit"
                + " approval) · termUnit WEEK (your credit approval) · processingFee 12.5 (your credit approval)",
                start(CREDIT, Map.of("uatConfig", Map.of("apr", "0.2"))).state().terms().line(),
                "uat.config gives way");
        assertEquals("Refused: your credit approval fixes term (4): run it without term=", start(CREDIT, Map.of(
                "term", 9)).message());
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).details(CreditApprovalDetails
                        .builder().termUnit("MONTH").build()).build());
        assertEquals("term 12 (default)", start(CREDIT).state().terms().line().split(" · ")[2], "LPG's 0 is no term");
        application(ApplicationStatus.APPROVED, false, null);
        assertEquals("amount 10000 (default)", start(APPLICATION).state().terms().line().split(" · ")[0],
                "an approval with no amount leaves the run's");
    }

    /** 3PAR runs from your own resource: the offer's flag is carried to the approval; a 3PAR loan runs repayments. */
    @Test
    void anOfferOrApplicationWithAutomatedRepaymentsRunsAndA3parLoanRunsRepayments() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).productCode(PRODUCT)
                .details(OfferDetails.builder().automatedRepaymentsRequired(true).minRepaymentRate(new BigDecimal(
                        "0.03")).maxRepaymentRate(new BigDecimal("0.08")).build()).build());
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CONFIRMED).productCode(PRODUCT).details(ApplicationDetails
                        .builder().accountLockRequired(false).automatedRepaymentsEnabled(true).build()).build());
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .details(LoanDetails.builder().termUnit("MONTH").automatedRepaymentsEnabled(true).build()).build());

        Outcome offer = start(OFFER);
        assertEquals(StepResult.SUCCEEDED, offer.status(), offer.message());
        assertEquals(Boolean.TRUE, offer.state().terms().automatedRepayments());
        assertEquals(new BigDecimal("0.03"), offer.state().terms().values().repaymentRate(), "the offer's rate range"
                + " prices the run: its lowest");
        assertEquals("Refused: your offer is priced by a repayment rate: run it without pricing=", start(OFFER,
                Map.of("pricing", "APR")).message());
        assertEquals(Boolean.TRUE, start(APPLICATION).state().terms().automatedRepayments());
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(OFFER).applicationStatus(ApplicationStatus.RECEIVED).productCode(PRODUCT).details(
                        ApplicationDetails.builder().accountLockRequired(false).requestInterest(new BigDecimal("0.06"))
                                .build()).build());
        Outcome received = start(APPLICATION);
        assertEquals(Boolean.TRUE, received.state().terms().automatedRepayments(), "a received application's offer"
                + " is read for it");
        assertEquals(new BigDecimal("0.06"), received.state().terms().values().apr(), "interest is the APR here");
        when(client.getOffer(OFFER)).thenThrow(new LPGForbiddenException("ended", LpgErrors.http(403,
                "{\"message\":\"Resource OFFER has expired\"}")));
        assertNull(start(APPLICATION).state().terms().automatedRepayments(), "an ended offer: none");
        doThrow(new LPGForbiddenException("403", LpgErrors.http(403, "{\"message\":\"Forbidden\"}")))
                .when(client).getOffer(OFFER);
        assertThrows(LPGForbiddenException.class, () -> start(APPLICATION), "any other 403 fails the step");
        doThrow(new LPGInvalidRequestException("400", LpgErrors.http(400,
                "{\"message\":\"Resource OFFER is not found\"}"))).when(client).getOffer(OFFER);
        assertNull(start(APPLICATION).state().terms().automatedRepayments(), "LPG's 400 not found: none");
        doThrow(new LPGInvalidRequestException("404", LpgErrors.http(404, "{}")))
                .when(client).getOffer(OFFER);
        assertNull(start(APPLICATION).state().terms().automatedRepayments(), "an offer not found: none");
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500, "{}")))
                .when(client).getOffer(OFFER);
        assertThrows(LPGNonTransientServiceException.class, () -> start(APPLICATION), "anything else fails the step");
        assertEquals(StepResult.SUCCEEDED, start(APPLICATION, Map.of("scenario", "reject")).status(), "a reject run"
                + " never reads the offer, which only an approval uses");
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).details(CreditApprovalDetails
                        .builder().interest(new BigDecimal("0.06")).repaymentRate(new BigDecimal("0.04")).build())
                .build());
        ChosenTerms.Values ca = start(CREDIT).state().terms().values();
        assertEquals(List.of(new BigDecimal("0.06"), new BigDecimal("0.04")), List.of(ca.apr(), ca.repaymentRate()),
                "a credit approval's interest is its APR here, and its rate is kept");
        assertNull(start(CREDIT).state().terms().automatedRepayments(), "a credit approval naming no application");
        verify(client, never()).getApplication(null);
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder().applicationId(" ")
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).build());
        start(CREDIT);
        verify(client, never()).getApplication(" ");
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder().applicationId("app-3par")
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).build());
        when(client.getApplication("app-3par")).thenReturn(Application.builder().details(ApplicationDetails.builder()
                .automatedRepaymentsEnabled(true).build()).build());
        assertTrue(start(CREDIT).state().terms().line().endsWith(" · automated repayments"), "its application's"
                + " flag, which the credit approval does not carry");
        doThrow(new LPGInvalidRequestException("404", LpgErrors.http(404, "{}")))
                .when(client).getApplication("app-3par");
        assertNull(start(CREDIT).state().terms().automatedRepayments(), "an application not found: none");
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500, "{}")))
                .when(client).getApplication("app-3par");
        assertNull(start(CREDIT).state().terms().automatedRepayments(), "any failed read: none, for a Terms label");
        assertEquals(StepResult.SUCCEEDED, start(LOAN).status(), "a 3PAR loan's reporting runs");
        Outcome repayments = start(LOAN, Map.of("includeRepayments", true));
        assertEquals(StepResult.SUCCEEDED, repayments.status(), repayments.message());
        assertTrue(repayments.message().contains("the repayments stage"), repayments.message());
        assertEquals(Boolean.TRUE, repayments.state().terms().automatedRepayments(), "its steps know it is 3PAR");
    }

    /** Each resource's APR read from its interest, and its rate, when it carries no APR (a rate-priced product). */
    @Test
    void eachResourcesInterestIsItsAprAndItsRateIsKept() throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CREATED).productCode(PRODUCT).details(ApplicationDetails.builder()
                        .accountLockRequired(false).offerMinInterest(new BigDecimal("0.05")).offerMaxInterest(
                                new BigDecimal("0.07")).offerMinRepaymentRate(new BigDecimal("0.02"))
                        .offerMaxRepaymentRate(new BigDecimal("0.04")).build()).build());
        ChosenTerms.Values created = start(APPLICATION).state().terms().values();
        assertEquals(List.of(new BigDecimal("0.05"), new BigDecimal("0.02")), List.of(created.apr(),
                created.repaymentRate()), "a created application: its offer's lowest");
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CONFIRMED).productCode(PRODUCT).details(ApplicationDetails
                        .builder().accountLockRequired(false).approvedInterest(new BigDecimal("0.06"))
                        .approvedRepaymentRate(new BigDecimal("0.03")).build()).build());
        ChosenTerms.Values approved = start(APPLICATION).state().terms().values();
        assertEquals(List.of(new BigDecimal("0.06"), new BigDecimal("0.03")), List.of(approved.apr(),
                approved.repaymentRate()), "an approved application: its approval");
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .details(LoanDetails.builder().termUnit("MONTH").interest(new BigDecimal("0.08")).repaymentRate(
                        new BigDecimal("0.01")).build()).build());
        ChosenTerms.Values loan = start(LOAN).state().terms().values();
        assertEquals(List.of(new BigDecimal("0.08"), new BigDecimal("0.01")), List.of(loan.apr(),
                loan.repaymentRate()), "a loan: its own");
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(" ").applicationStatus(ApplicationStatus.CREATED).productCode(PRODUCT).details(
                        ApplicationDetails.builder().accountLockRequired(false).build()).build());
        start(APPLICATION);
        verify(client, never()).getOffer(" ");
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).productCode(PRODUCT)
                .details(OfferDetails.builder().minInterest(new BigDecimal("0.05")).maxInterest(new BigDecimal("0.07"))
                        .automatedRepaymentsRequired(false).build()).build());
        Outcome offer = start(OFFER);
        assertEquals(new BigDecimal("0.05"), offer.state().terms().values().apr(), "an offer's interest when no APR");
        assertNull(offer.state().terms().automatedRepayments(), "an explicit false is not 3PAR");
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).productCode(PRODUCT)
                .details(OfferDetails.builder().minApr(new BigDecimal("0.04")).minInterest(new BigDecimal("0.05"))
                        .automatedRepaymentsRequired(true).build()).build());
        assertEquals(new BigDecimal("0.04"), start(OFFER).state().terms().values().apr(), "the APR before interest");
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .offerId(OFFER).applicationStatus(ApplicationStatus.CREATED).productCode(PRODUCT).details(
                        ApplicationDetails.builder().accountLockRequired(false).build()).build());
        assertEquals(Boolean.TRUE, start(APPLICATION).state().terms().automatedRepayments(), "a created application's"
                + " offer is read for it too");
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.RECEIVED).productCode(PRODUCT).details(ApplicationDetails
                        .builder().accountLockRequired(false).offerMinRepaymentRate(new BigDecimal("0.01"))
                        .offerMaxRepaymentRate(new BigDecimal("0.09")).requestRepaymentRate(new BigDecimal("0.06"))
                        .build()).build());
        assertEquals(new BigDecimal("0.06"), start(APPLICATION).state().terms().values().repaymentRate(), "a received"
                + " application's requested rate");
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .details(LoanDetails.builder().termUnit("MONTH").automatedRepaymentsEnabled(false).build()).build());
        assertNull(start(LOAN).state().terms().automatedRepayments(), "a loan's explicit false");
    }

    @Test
    void aMerchantIndexPastTheSecretsTokensIsRefusedBeforeAnyRead() throws Exception {
        assertRefused(start(APPLICATION, Map.of("merchantIndex", 2)), "Invalid run option: merchantIndex (the secret"
                + " has 2 token(s))");
        assertRefused(start(null, Map.of("merchantIndex", 9)), "Invalid run option: merchantIndex (the secret has 2"
                + " token(s))");
        verifyNoInteractions(client);
    }

    @Test
    void noIdStartsTheOfferStage() throws Exception {
        Outcome outcome = start(null);

        assertStarted(outcome, "Offer", List.of(), RunState.Ids.NONE, null, "no id: the offer stage");
        assertNull(outcome.state().fromId().id());
        assertEquals("nothing", outcome.state().fromId().type());
        assertEquals("amount 10000 (default) · apr 0.12 (default) · term 12 (default) · termUnit MONTH (default) ·"
                + " processingFee 0 (default)", outcome.state().terms().line(),
                "the offer's terms are kept before it is made: a CreateOffer that fails reports them");
        assertTrue(start(null, Map.of("amount", "12000")).state().terms().line().contains("amount 12000 (run option)"),
                "the run's own options");
        verifyNoInteractions(client);
    }

    @Test
    void anOfferOpenRunsItsInquiryAndAnInquiredOneTheApplication() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.OPEN).productCode(PRODUCT)
                .build());
        RunState.Ids offer = RunState.Ids.NONE.with("offerId", OFFER);

        assertStarted(start(OFFER), "Offer", List.of("CreateOffer"), offer, null,
                "offer OPEN: the offer stage; done by you: CreateOffer");
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).productCode(PRODUCT)
                .build());
        Outcome inquired = start(OFFER);
        assertStarted(inquired, "Application", List.of(), offer, null, "offer INQUIRED: the application stage");
        assertEquals(OFFER, inquired.state().fromId().id());
        assertEquals("offer", inquired.state().fromId().type());
        assertEquals("INQUIRED", inquired.state().fromId().status());
    }

    @Test
    void rejectAndAbandonStartFromAnInquiredOfferAndRefuseAnOpenOne() throws Exception {
        RunState.Ids offer = RunState.Ids.NONE.with("offerId", OFFER);
        for (String scenario : List.of(StepPlan.REJECT, StepPlan.ABANDON)) {
            when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED)
                    .productCode(PRODUCT).details(OfferDetails.builder().minAmount(new BigDecimal("1000"))
                            .minApr(new BigDecimal("0.05")).build()).build());
            Outcome inquired = start(OFFER, Map.of("scenario", scenario));
            assertStarted(inquired, "Application", List.of(), offer, null, "offer INQUIRED: the application stage");
            assertEquals(new BigDecimal("1000"), inquired.state().terms().values().amount(), "its application is"
                    + " created with the offer's terms");
            when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.OPEN).productCode(PRODUCT)
                    .build());
            assertRefused(start(OFFER, Map.of("scenario", scenario)), "your offer is OPEN; " + StartPlan.article(
                    scenario) + " run needs it INQUIRED: ./uat.sh run <offer id> inquires it first");
        }
    }

    /** Status | lock required | stage | done steps | the lock flag carried (none before approval: this run sets it). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "CREATED | false | Application | CreateApplication | ",
        "RECEIVED | true | Application | CreateApplication ReceiveApplication | ",
        "APPROVED | false | Application | CreateApplication ReceiveApplication ApproveApplication | false",
        "APPROVED | true | AccountLock | | true",
        "CONFIRMED | false | CreditApproval | | false"})
    void anApplicationStartsTheStageItsStatusNeeds(ApplicationStatus status, boolean lock, String stage, String done,
            Boolean carried) throws Exception {
        application(status, lock, null);

        Outcome outcome = start(APPLICATION);

        List<String> steps = done == null ? List.of() : Arrays.asList(done.split(" "));
        assertStarted(outcome, stage, steps, RunState.Ids.NONE.with("applicationId", APPLICATION).with("offerId",
                OFFER), carried,
                "application " + status + ": the " + StartFromId.words(stage) + " stage" + (steps.isEmpty() ? ""
                        : "; done by you: " + String.join(", ", steps)));
    }

    @Test
    void aConfirmedApplicationsLockIsReadToTellWhetherItIsConfirmed() throws Exception {
        application(ApplicationStatus.CONFIRMED, true, LOCK);
        RunState.Ids ids = RunState.Ids.NONE.with("applicationId", APPLICATION).with("offerId", OFFER)
                .with("accountLockId", LOCK);
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.LOCKED)
                .build());

        assertStarted(start(APPLICATION), "AccountLock", List.of("LockAccountAndConfirm"), ids, true,
                "application CONFIRMED: the account lock stage; done by you: LockAccountAndConfirm");
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder()
                .accountLockStatus(AccountLockStatus.PARTNER_CONFIRMED).build());
        assertStarted(start(APPLICATION), "CreditApproval", List.of(), ids, true,
                "application CONFIRMED: the credit approval stage");
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder()
                .accountLockStatus(AccountLockStatus.UNLOCKED).build());
        assertRefused(start(APPLICATION), "your application's account lock is UNLOCKED; a run needs it LOCKED or"
                + " PARTNER_CONFIRMED");
        when(client.getAccountLock(LOCK)).thenThrow(new LPGInvalidRequestException("404", LpgErrors.http(404,
                "{\"message\":\"Resource ACCOUNT_LOCK is not found\"}")));
        assertRefused(start(APPLICATION), "your application's account lock is released (LPG finds none); a run needs"
                + " it LOCKED or PARTNER_CONFIRMED");
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500,
                "{\"message\":\"Internal\"}"))).when(client).getAccountLock(LOCK);
        assertThrows(LPGNonTransientServiceException.class, () -> start(APPLICATION), "any other error is the step's");
        doThrow(new LPGInvalidRequestException("404", LpgErrors.http(404,
                "{\"message\":\"Resource PAYMENT is not found\"}"))).when(client).getAccountLock(LOCK);
        assertThrows(LPGInvalidRequestException.class, () -> start(APPLICATION), "the application was found: a 404"
                + " on its lock's read is not a refusal that LPG finds no application");
        application(ApplicationStatus.CONFIRMED, true, null);
        assertRefused(start(APPLICATION), "your application requires an account lock and names none");
    }

    @Test
    void anApprovedOrConfirmedApplicationWithoutDetailsIsRefusedAndACreatedOneTakesNoFlag() throws Exception {
        for (ApplicationStatus status : List.of(ApplicationStatus.APPROVED, ApplicationStatus.CONFIRMED)) {
            when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationStatus(status)
                    .productCode(PRODUCT).build());
            assertRefused(start(APPLICATION), "your application is " + status + ", and LPG gave no account-lock flag"
                    + " for it; a run needs to know whether it has a lock");
        }
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationStatus(
                ApplicationStatus.CREATED).productCode(PRODUCT).build());
        Outcome created = start(APPLICATION);
        assertNull(created.state().accountLockRequired(), "the approval says");
        assertNull(created.state().ids().offerId(), "an application LPG names no offer for");
    }

    @Test
    void aRunFindsThePlansStageAgainOrRefuses() throws Exception {
        application(ApplicationStatus.RECEIVED, false, null);
        RunnerContext ctx = TestContexts.context(client, Map.of());
        RunState planned = RunState.empty().withFromId(new RunState.FromId(APPLICATION, null, null,
                new RunState.FromId.Plan(null, null, "Application"), null, List.of()), RunState.Ids.NONE, null);
        Outcome same = new StartFromId().run(ctx, planned);
        assertEquals(StepResult.SUCCEEDED, same.status(), same.message());
        assertEquals("Application", same.state().fromId().expect());
        application(ApplicationStatus.CONFIRMED, false, null);
        Outcome moved = new StartFromId().run(ctx, planned);
        assertRefused(moved, "your application changed since the plan: it now reads CONFIRMED, which goes on in the"
                + " credit approval stage, not the application one; nothing ran: run it again to see the new plan");
        RunState unknown = RunState.empty().withFromId(new RunState.FromId(APPLICATION, null, null,
                new RunState.FromId.Plan(null, null, "<script>"), null, List.of()), RunState.Ids.NONE, null);
        Outcome odd = new StartFromId().run(ctx, unknown);
        assertRefused(odd, "expectStage is not a stage (stages: Offer, Application, AccountLock, CreditApproval, Loan,"
                + " Repayments, Reporting)");
        assertFalse(odd.message().contains("<script>"), "never echoed");
        RunState pastedWithOdd = RunState.empty().withFromId(new RunState.FromId("AKIA-not-an-id", null, null,
                new RunState.FromId.Plan(null, null, "<script>"), null, List.of()), RunState.Ids.NONE, null);
        Outcome both = new StartFromId().run(ctx, pastedWithOdd);
        assertRefused(both, "that is not an LPG id (amzn1.lending.<type>.<marketplace>.<id>): give an offer,"
                + " application, credit approval or loan id");
        assertNull(both.state().fromId().id(), "a malformed id is not kept, whatever else is wrong");
        RunState noId = RunState.empty().withFromId(new RunState.FromId(null, null, null,
                new RunState.FromId.Plan(null, null, "Loan"), null, List.of()), RunState.Ids.NONE, null);
        Outcome refusedNoId = new StartFromId().run(ctx, noId);
        assertRefused(refusedNoId, "a run with no id goes on in the offer stage, not the loan one; nothing ran");
        assertNull(refusedNoId.state().terms(), "a run refused before it started sent no terms");
    }

    @Test
    void rejectAndAbandonStartFromACreatedOrReceivedApplication() throws Exception {
        for (String scenario : List.of(StepPlan.REJECT, StepPlan.ABANDON)) {
            application(ApplicationStatus.RECEIVED, false, null);
            Outcome received = start(APPLICATION, Map.of("scenario", scenario));
            assertEquals(List.of("CreateApplication", "ReceiveApplication"), received.state().doneSteps());
            application(ApplicationStatus.CREATED, false, null);
            assertEquals("Application", start(APPLICATION, Map.of("scenario", scenario)).state().fromId().stage());
            application(ApplicationStatus.APPROVED, false, null);
            String run = StartPlan.article(scenario) + " run";
            assertRefused(start(APPLICATION, Map.of("scenario", scenario)), "your application is APPROVED; " + run
                    + " needs it CREATED or RECEIVED");
            assertRefused(start(CREDIT, Map.of("scenario", scenario)), run + " needs your offer's id, INQUIRED, or"
                    + " your application's id, CREATED or RECEIVED, not a credit approval id");
            assertRefused(start(null, Map.of("scenario", scenario)), run + " needs your offer's id, INQUIRED, or your"
                    + " application's id, CREATED or RECEIVED");
        }
    }

    @Test
    void aCreditApprovalActiveRunsTheLoanAndALoanActiveTheReportingOrTheRepayments() throws Exception {
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).productCode(PRODUCT).build());
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .build());

        assertStarted(start(CREDIT), "Loan", List.of(), RunState.Ids.NONE.with("creditApprovalId", CREDIT), null,
                "credit approval ACTIVE: the loan stage");
        assertStarted(start(LOAN), "Reporting", List.of(), RunState.Ids.NONE.with("loanId", LOAN), null,
                "loan ACTIVE: the reporting stage");
        assertStarted(start(LOAN, Map.of("includeRepayments", true)), "Repayments", List.of(),
                RunState.Ids.NONE.with("loanId", LOAN), null, "loan ACTIVE: the repayments stage");
    }

    private static void assertRefused(Outcome outcome, String message) {
        assertEquals(StepResult.FAILED, outcome.status());
        assertEquals("Refused: " + message, outcome.message());
        assertFalse(outcome.state().hasFailed(), "the dispatcher marks it failed");
        assertNull(outcome.state().fromId().stage(), "no stage picked");
        assertTrue(outcome.state().ids().none(), "no id taken");
    }

    @Test
    void aRejectOrAbandonNeedsTheApplicationsOffer() throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationStatus(
                ApplicationStatus.RECEIVED).productCode(PRODUCT).build());
        for (String scenario : List.of(StepPlan.REJECT, StepPlan.ABANDON)) {
            assertRefused(start(APPLICATION, Map.of("scenario", scenario)), "your application names no offer; "
                    + StartPlan.article(scenario) + " run checks that its offer reads ended, so it needs one");
        }
    }

    @Test
    void anOfferLpgGivesNoStatusIsRefused() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().productCode(PRODUCT).build());

        assertRefused(start(OFFER), "LPG gives no status for your offer; a run needs to know where it stands");
    }

    @Test
    void anEndedOrMovedOnResourceIsRefusedWithWhatToGiveInstead() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.APPLIED).productCode(PRODUCT)
                .build());
        assertRefused(start(OFFER), "your offer is APPLIED: it has an application; give the application's id");
        when(client.getOffer(OFFER)).thenThrow(new LPGForbiddenException("403", LpgErrors.http(403,
                "{\"message\":\"Resource OFFER has expired\"}")));
        assertRefused(start(OFFER), "your offer has expired (or its application ended): " + StartPlan.NEW_OFFER);
        for (ApplicationStatus status : List.of(ApplicationStatus.REJECTED, ApplicationStatus.ABANDONED,
                ApplicationStatus.APPROVED_WITH_PENDING_SELLER_ACTION)) {
            application(status, false, null);
            assertRefused(start(APPLICATION), "your application is " + status + "; a run needs it CREATED, RECEIVED,"
                    + " APPROVED or CONFIRMED");
        }
        application(ApplicationStatus.CLOSED, false, null);
        assertRefused(start(APPLICATION), "your application is CLOSED: it has a credit approval; give its credit"
                + " approval id");
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.CLOSED).productCode(PRODUCT).build());
        assertRefused(start(CREDIT), "your credit approval is CLOSED; a run needs it ACTIVE, or " + StartPlan.NEW_OFFER);
        for (LoanStatus status : List.of(LoanStatus.OVERDUE, LoanStatus.COLLECTIONS, LoanStatus.CLOSED)) {
            when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(status).productCode(PRODUCT).build());
            String instead = status == LoanStatus.CLOSED ? ", or " + StartPlan.NEW_OFFER : "";
            assertRefused(start(LOAN), "your loan is " + status + "; a run needs it ACTIVE" + instead);
        }
    }

    @Test
    void anIdNoRunStartsFromIsRefusedBeforeAnyLpgCall() throws Exception {
        assertRefused(start(LOCK), "that is an account lock id: give its application's id");
        assertRefused(start("amzn1.lending.repaymentschedule.us.r1"), "that is a repayment schedule id: give its"
                + " loan's id");
        assertRefused(start("amzn1.lending.merchant.us.m1"), "a run starts from an offer, application, credit"
                + " approval or loan id, not a merchant id");
        assertRefused(start("amzn1.lending." + "x".repeat(33) + ".us.m1"), "that is not an LPG id"
                + " (amzn1.lending.<type>.<marketplace>.<id>): give an offer, application, credit approval or loan"
                + " id");
        assertRefused(start("amzn1.lending.offer.de.o1"), "your offer is from marketplace DE; this stack tests"
                + " US");
        String pasted = "AKIA-not-an-id";
        Outcome malformed = start(pasted);
        assertRefused(malformed, "that is not an LPG id (amzn1.lending.<type>.<marketplace>.<id>): give an offer,"
                + " application, credit approval or loan id");
        assertFalse(malformed.message().contains(pasted), "never echoed");
        assertNull(malformed.state().fromId().id(), "nor kept: the Fail cause and a plan's output are the state");
        assertRefused(start(OFFER, Map.of("includeRepayments", true)), "repayments needs your loan's id, ACTIVE, not"
                + " an offer id");
        assertRefused(start(null, Map.of("includeRepayments", true)), "repayments needs your loan's id, ACTIVE");
        assertRefused(start(OFFER, Map.of("scenario", StepPlan.ALL)), "scenario all is a test of its own: ./uat.sh"
                + " run all");
        verifyNoInteractions(client);
    }

    @Test
    void aResourceOfAnotherProductIsRefusedAndAnUnknownProductIsTaken() throws Exception {
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode("OTHER")
                .build());
        assertRefused(start(LOAN), "your loan is for product OTHER; this stack tests " + PRODUCT);
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).build());
        assertEquals("Reporting", start(LOAN).state().fromId().stage());
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerStatus(OfferStatus.OPEN).productCode("OTHER")
                .build());
        assertRefused(start(OFFER), "your offer is for product OTHER; this stack tests " + PRODUCT);
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationStatus(
                ApplicationStatus.CREATED).productCode("OTHER").build());
        assertRefused(start(APPLICATION), "your application is for product OTHER; this stack tests " + PRODUCT);
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder().creditApprovalStatus(
                CreditApprovalStatus.ACTIVE).productCode("OTHER").build());
        assertRefused(start(CREDIT), "your credit approval is for product OTHER; this stack tests " + PRODUCT);
    }

    @Test
    void aConfirmedApplicationWithNoLockIsReadOnceAndABlankOfferIsNone() throws Exception {
        application(ApplicationStatus.CONFIRMED, false, null);
        assertEquals("CreditApproval", start(APPLICATION).state().fromId().stage());
        verify(client).getApplication(APPLICATION);
        verifyNoMoreInteractions(client);
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().offerId(" ").applicationStatus(
                ApplicationStatus.CREATED).productCode(PRODUCT).build());
        assertRefused(start(APPLICATION, Map.of("scenario", StepPlan.REJECT)), "your application names no offer; a"
                + " reject run checks that its offer reads ended, so it needs one");
    }

    @Test
    void aReadThatFailsIsTheStepsFailure() throws Exception {
        when(client.getApplication(APPLICATION)).thenThrow(new LPGInvalidRequestException("404", LpgErrors.http(404,
                new com.google.api.client.http.HttpHeaders().set("x-amzn-RequestId", "r-9"))));
        assertRefused(start(APPLICATION), "LPG finds no application with that id here: check the id, and that it is"
                + " from this stack's partner and endpoint (LPG request id r-9)");
        when(client.getCreditApproval(CREDIT)).thenThrow(new LPGInvalidRequestException("404", LpgErrors.http(404)));
        assertRefused(start(CREDIT), "LPG finds no credit approval with that id here: check the id, and that it is"
                + " from this stack's partner and endpoint");
        when(client.getLoan(LOAN)).thenThrow(new LPGInvalidRequestException("400", LpgErrors.http(400,
                "{\"message\":\"Resource LOAN is not found\"}")));
        assertRefused(start(LOAN), "LPG finds no loan with that id here: check the id, and that it is from this"
                + " stack's partner and endpoint");
        when(client.getOffer(OFFER)).thenThrow(new LPGInvalidRequestException("400", LpgErrors.http(400,
                "{\"message\":\"Request failed validation\"}")));
        assertThrows(LPGInvalidRequestException.class, () -> start(OFFER), "another 400 is the step's");
        LPGNonTransientServiceException down = new LPGNonTransientServiceException("500", LpgErrors.http(500));
        doThrow(down).when(client).getLoan(LOAN);
        assertSame(down, assertThrows(LPGNonTransientServiceException.class, () -> start(LOAN)), "any other error is"
                + " the step's");
        LPGForbiddenException other = new LPGForbiddenException("403", LpgErrors.http(403, "{\"message\":\"no\"}"));
        doThrow(other).when(client).getOffer(OFFER);
        assertSame(other, assertThrows(LPGForbiddenException.class, () -> start(OFFER)), "only an expired offer is"
                + " a refusal");
    }

    @Test
    void theDispatcherPassesTheDoneStepsThroughAndNeverACleanup() {
        RunState from = RunState.empty().withFromId(new RunState.FromId(OFFER, "offer", "OPEN", "Offer",
                List.of("CreateOffer"), RunState.Ids.NONE), RunState.Ids.NONE, null);

        assertTrue(StepDispatcher.passesThrough("CreateOffer", from));
        assertFalse(StepDispatcher.passesThrough("InquireOffer", from));
        assertFalse(StepDispatcher.passesThrough(StepPlan.CLEANUP, from));
        RunState cleanupDone = RunState.empty().withFromId(new RunState.FromId(OFFER, "offer", "OPEN", "Offer",
                List.of(StepPlan.CLEANUP), RunState.Ids.NONE), RunState.Ids.NONE, null);
        assertFalse(StepDispatcher.passesThrough(StepPlan.CLEANUP, cleanupDone), "a cleanup step always runs");
        assertFalse(StepDispatcher.passesThrough("CreateOffer", RunState.empty()));
        RunState.FromId blank = new RunState.FromId(" ", null, null, new RunState.FromId.Plan(null, null, null), null, List.of());
        assertNull(blank.id(), "a blank id is none");
        assertEquals(List.of(), blank.doneSteps());
        assertEquals(RunState.Ids.NONE, blank.given());
    }

    @Test
    void repaymentsNeedAMonthlyLoan() throws Exception {
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).productCode(PRODUCT)
                .details(LoanDetails.builder().termUnit("WEEK").build()).build());

        assertRefused(start(LOAN, Map.of("includeRepayments", true)), "repayments needs a loan whose term is in months"
                + " (installments are monthly); yours is in WEEK");
        assertEquals(StepResult.SUCCEEDED, start(LOAN).status(), "the reporting stage needs no term");
    }

    /** A plan only reads: the id once, an application's lock when it must, and an unapproved one's offer. */
    @Test
    void aPlanOnlyReads() throws Exception {
        application(ApplicationStatus.RECEIVED, true, null);

        Outcome received = start(APPLICATION);

        assertNull(received.state().accountLockRequired(), "not final before this run's approval");
        verify(client).getApplication(APPLICATION);
        verify(client).getOffer(OFFER);
        verifyNoMoreInteractions(client);
    }

    private Outcome readOnly(List<String> ids) throws Exception {
        RunState state = RunState.empty().withFromId(new RunState.FromId(null, null, null, new RunState.FromId.Plan(null, null,
                null), null, ids),
                RunState.Ids.NONE, null);
        return new StartFromId().run(TestContexts.context(client), state);
    }

    @Test
    void aReadReadsEachIdOnceAndChangesNothing() throws Exception {
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanStatus(LoanStatus.ACTIVE).build());
        when(client.getCreditApproval(CREDIT)).thenReturn(CreditApproval.builder()
                .creditApprovalStatus(CreditApprovalStatus.CLOSED).build());
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder()
                .applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder().accountLockStatus(AccountLockStatus.UNLOCKED)
                .build());
        when(client.getOffer(OFFER)).thenThrow(new LPGForbiddenException("403", LpgErrors.http(403,
                "{\"message\":\"Resource OFFER has expired\"}")));
        when(client.getOffer(OFFER + "2")).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED).build());
        assertEquals("INQUIRED", readOnly(List.of(OFFER + "2")).state().results().get(0).message());
        java.util.Date on = java.util.Date.from(java.time.Instant.parse("2026-12-11T23:30:00Z"));
        when(client.getOffer(OFFER + "3")).thenReturn(Offer.builder().offerStatus(OfferStatus.INQUIRED)
                .details(com.amazon.lending.model.OfferDetails.builder().expireOn(on).build()).build());
        when(client.getOffer(OFFER + "4")).thenReturn(Offer.builder().offerStatus(OfferStatus.APPLIED)
                .details(com.amazon.lending.model.OfferDetails.builder().expireOn(on).build()).build());
        when(client.getOffer(OFFER + "5")).thenReturn(Offer.builder().offerStatus(OfferStatus.OPEN)
                .details(com.amazon.lending.model.OfferDetails.builder().build()).build());
        assertEquals(List.of("INQUIRED, expires 2026-12-11", "APPLIED, expires 2026-12-11", "OPEN"),
                readOnly(List.of(OFFER + "3", OFFER + "4", OFFER + "5")).state().results().stream().map(StepResult::message).toList(),
                "an offer's expiry date (UTC), when LPG gives one");
        String other = "amzn1.lending.loan.us.gone";
        when(client.getLoan(other)).thenThrow(new LPGInvalidRequestException("404", LpgErrors.http(404)));

        Outcome outcome = readOnly(List.of(LOAN, CREDIT, APPLICATION, LOCK, OFFER, other, "amzn1.lending.loan.de.x",
                "amzn1.lending.merchant.us.m", "pasted-secret"));

        assertEquals(StepResult.SUCCEEDED, outcome.status());
        assertEquals("read 9 id(s)", outcome.message());
        List<StepResult> rows = outcome.state().results();
        assertEquals(List.of("ACTIVE", "CLOSED", "ABANDONED", "UNLOCKED", "EXPIRED"), rows.subList(0, 5).stream()
                .map(StepResult::message).toList());
        assertTrue(rows.get(5).message().startsWith("not read: LPGInvalidRequestException status=404"),
                rows.get(5).message());
        assertEquals("another marketplace's", rows.get(6).message());
        assertEquals("not an id this tool reads", rows.get(7).message());
        assertEquals(null, rows.get(8).id(), "a malformed id is not echoed");
        assertEquals(LOAN, rows.get(0).id());
        assertTrue(rows.stream().allMatch(r -> StartFromId.READ_ROW.equals(r.step())));
        assertTrue(outcome.state().ids().none(), "a read takes no id");
    }

    @Test
    void aReadOfTooManyIdsIsRefused() throws Exception {
        List<String> many = java.util.stream.IntStream.range(0, StartFromId.MAX_READ + 1)
                .mapToObj(i -> LOAN + i).toList();

        Outcome tooMany = readOnly(many);
        assertEquals("Refused: a read takes at most 50 ids", tooMany.message());
        assertEquals(List.of(), tooMany.state().fromId().read(), "the ids asked for are not kept, refused or not");
        assertEquals(StepResult.SUCCEEDED, readOnly(many.subList(0, 50)).status());
    }

    /** A lock LPG finds none of is released; only an offer's read says "has expired"; the ids asked for are not kept. */
    @Test
    void aReadCountsAReleasedLockAndOnlyAnOffersExpiryAndKeepsNoId() throws Exception {
        when(client.getAccountLock(LOCK)).thenThrow(new LPGInvalidRequestException("404", LpgErrors.http(404,
                "{\"message\":\"Resource ACCOUNT_LOCK is not found\"}")));
        when(client.getLoan(LOAN)).thenThrow(new LPGForbiddenException("403", LpgErrors.http(403,
                "{\"message\":\"Resource LOAN has expired\"}")));

        Outcome out = readOnly(List.of(LOCK, LOAN));

        assertEquals("UNLOCKED", out.state().results().get(0).message());
        assertTrue(out.state().results().get(1).message().startsWith("not read: "), "a loan does not expire");
        List<String> kept = out.state().fromId().read();
        assertTrue(kept == null || kept.isEmpty(), "the ids asked for are not kept: " + kept);
        RunnerContext late = TestContexts.context(client).withRemainingMillis(10_000);
        Outcome cut = new StartFromId().run(late, RunState.empty().withFromId(new RunState.FromId(null, null, null, new RunState.FromId.Plan(null, null,
                null), null, List.of(LOAN)), RunState.Ids.NONE, null));
        assertEquals("not read: the Lambda's time ran out", cut.state().results().get(0).message());
    }

    @Test
    void aReadOfALockThatFailsOtherwiseIsNotRead() throws Exception {
        when(client.getAccountLock(LOCK)).thenThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)));

        assertTrue(readOnly(List.of(LOCK)).state().results().get(0).message().startsWith("not read: "));
    }
}
