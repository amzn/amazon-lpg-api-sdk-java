/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.model.AccountLock;
import com.amazon.lending.model.AccountLockStatus;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Map;

class CleanupOnlyTest {
    private static final String OFFER = id("offer");
    private static final String APPLICATION = id("application");
    private static final String CREDIT_APPROVAL = id("creditapproval");
    private static final String LOAN = id("loan");
    private static final String LOCK = id("accountlock");
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);

    /** A fake id of {@code kind}'s form. */
    static String id(String kind) {
        return "amzn1.lending." + kind + ".us.0123456789abcdef";
    }

    private RunState run(RunState state) {
        return StepDispatcher.execute(StepPlan.CLEANUP_ONLY, new CleanupOnly(), ctx, state);
    }

    @Test
    void withoutAnIdItFailsAndCallsNothing() {
        RunState noIds = new RunState("run-1", null, null, true, null,
                List.of(new StepResult("Preflight", StepResult.SUCCEEDED, 1, "ok")));

        StepFailedException e = assertThrows(StepFailedException.class, () -> run(noIds));

        assertEquals(StepPlan.CLEANUP_ONLY, e.result().step());
        assertEquals(StepResult.FAILED, e.result().status());
        assertEquals(CleanupOnly.NO_IDS, e.result().message());
        assertEquals("2026-09-29T10:15:30.000Z", e.result().at());
        verifyNoInteractions(client);
    }

    @Test
    void blankIdsAreNoIds() {
        RunState blank = new RunState("run-1", new RunState.Ids(" ", "", " ", null, null, null), null, null, null,
                List.of());

        assertEquals(CleanupOnly.NO_IDS, assertThrows(StepFailedException.class, () -> run(blank)).result()
                .message());
        verifyNoInteractions(client);
    }

    @Test
    void anyOneIdRunsCleanupOnIt() throws Exception {
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerId(OFFER)
                .offerStatus(OfferStatus.INQUIRED).build());
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.getCreditApproval(CREDIT_APPROVAL)).thenReturn(CreditApproval.builder()
                .creditApprovalId(CREDIT_APPROVAL)
                .creditApprovalStatus(CreditApprovalStatus.CLOSED).build());
        when(client.getLoan(LOAN)).thenReturn(Loan.builder().loanId(LOAN).loanStatus(LoanStatus.CLOSED)
                .build());
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder().accountLockId(LOCK)
                .accountLockStatus(AccountLockStatus.UNLOCKED).build());
        Map<String, String> first = Map.of("offerId", "Cleanup.offer", "applicationId", "Cleanup.readApplication",
                "accountLockId", "Cleanup.unlockAccount", "creditApprovalId", "Cleanup.closeCreditApproval",
                "loanId", "Cleanup.closeLoan");
        Map<String, String> ids = Map.of("offerId", OFFER, "applicationId", APPLICATION, "accountLockId", LOCK,
                "creditApprovalId", CREDIT_APPROVAL, "loanId", LOAN);

        for (Map.Entry<String, String> id : ids.entrySet()) {
            RunState input = Support.mapper().convertValue(Map.of(id.getKey(), id.getValue()), RunState.class);

            RunState out = run(input);

            assertEquals(first.get(id.getKey()), out.results().get(0).step(), id.getKey());
            StepResult last = out.results().get(out.results().size() - 1);
            assertEquals(StepPlan.CLEANUP_ONLY, last.step());
            assertEquals(StepResult.SUCCEEDED, last.status(), id.getKey());
            assertEquals("clean", last.message());
            assertNull(out.cleanupFailed(), id.getKey());
        }
    }

    @Test
    void anIdNotOfItsKindsFormIsRefused() {
        for (Map.Entry<String, String> bad : Map.of("loanId", "loan-1", "creditApprovalId", LOAN, "offerId",
                OFFER + " x", "applicationId", APPLICATION.replace(".us.", ".")).entrySet()) {
            RunState input = Support.mapper().convertValue(Map.of(bad.getKey(), bad.getValue()), RunState.class);

            StepFailedException e = assertThrows(StepFailedException.class, () -> run(input), bad.getKey());

            assertEquals(bad.getKey() + " is not an LPG " + bad.getKey().replace("Id", "").toLowerCase(Locale.ROOT)
                    + " id (not shown)", e.result().message());
        }
        verifyNoInteractions(client);
    }

    @Test
    void aRunIdNotInTheRunsFormIsRefused() throws Exception {
        RunState typo = Support.mapper().convertValue(Map.of("runId", "uat-1", "loanId", LOAN), RunState.class);

        assertEquals("runId is not a run's id (not shown)", assertThrows(StepFailedException.class,
                () -> run(typo)).result().message());
        verifyNoInteractions(client);
        when(client.getOffer(OFFER)).thenReturn(Offer.builder().offerId(OFFER).offerStatus(OfferStatus.INQUIRED)
                .build());
        RunState valid = Support.mapper().convertValue(Map.of("runId",
                "uat-20261102-162930-all-0123abcd-0123-4abc-8def-0123456789ab-happy", "offerId", OFFER),
                RunState.class);
        assertEquals(StepResult.SUCCEEDED, run(valid).results().get(1).status());
    }

    @Test
    void aScheduleIdAloneIsNoIds() {
        RunState input = Support.mapper().convertValue(Map.of("repaymentScheduleId",
                id("repaymentschedule")), RunState.class);

        assertEquals(CleanupOnly.NO_IDS, assertThrows(StepFailedException.class, () -> run(input)).result()
                .message());
        verifyNoInteractions(client);
    }

    @Test
    void aFalseLockFlagInTheInputIsIgnored() throws Exception {
        Application named = Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CONFIRMED)
                .details(ApplicationDetails.builder().accountLockId(LOCK).build()).build();
        when(client.getApplication(APPLICATION)).thenReturn(named,
                Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.abandonApplication(eq(APPLICATION), any(), any()))
                .thenReturn(Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.getAccountLock(LOCK)).thenReturn(AccountLock.builder()
                .accountLockStatus(AccountLockStatus.UNLOCKED).build());
        RunState input = Support.mapper().convertValue(Map.of("applicationId", APPLICATION,
                "accountLockRequired", false), RunState.class);

        RunState out = run(input);

        assertEquals(LOCK, out.ids().accountLockId(), "found through the application");
        assertEquals("account lock already UNLOCKED", out.results().stream()
                .filter(r -> "Cleanup.unlockAccount".equals(r.step())).findFirst().orElseThrow().message());
    }

    @Test
    void aFalseLockFlagAddsNoLockOfItsOwn() throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CONFIRMED).build(),
                Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.abandonApplication(eq(APPLICATION), any(), any()))
                .thenReturn(Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        RunState input = Support.mapper().convertValue(Map.of("applicationId", APPLICATION,
                "accountLockRequired", false), RunState.class);

        RunState out = run(input);

        assertTrue(out.results().stream().noneMatch(r -> "Cleanup.unlockAccount".equals(r.step())));
    }

    @Test
    void aTrueLockFlagInTheInputIsKept() throws Exception {
        when(client.getApplication(APPLICATION)).thenReturn(Application.builder().applicationId(APPLICATION)
                .applicationStatus(ApplicationStatus.CONFIRMED).build(),
                Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        when(client.abandonApplication(eq(APPLICATION), any(), any()))
                .thenReturn(Application.builder().applicationStatus(ApplicationStatus.ABANDONED).build());
        RunState input = Support.mapper().convertValue(Map.of("applicationId", APPLICATION,
                "accountLockRequired", true), RunState.class);

        RunState out = run(input);

        assertEquals(StepResult.FAILED, out.results().stream().filter(r -> "Cleanup.unlockAccount".equals(r.step()))
                .findFirst().orElseThrow().status());
    }

    @Test
    void aFailedActionFailsItsRow() throws Exception {
        when(client.getCreditApproval(CREDIT_APPROVAL)).thenReturn(CreditApproval.builder()
                .creditApprovalId(CREDIT_APPROVAL)
                .creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());
        when(client.closeCreditApproval(eq(CREDIT_APPROVAL), any())).thenReturn(CreditApproval.builder()
                .creditApprovalId(CREDIT_APPROVAL).creditApprovalStatus(CreditApprovalStatus.ACTIVE).build());

        RunState out = run(new RunState(null, new RunState.Ids(null, null, null, CREDIT_APPROVAL, null, null), null,
                null, null, List.of()));

        StepResult last = out.results().get(out.results().size() - 1);
        assertEquals(StepResult.FAILED, last.status());
        assertEquals("2 cleanup action(s) failed", last.message());
        assertEquals(Boolean.TRUE, out.cleanupFailed());
        assertNull(out.failed());
    }
}
