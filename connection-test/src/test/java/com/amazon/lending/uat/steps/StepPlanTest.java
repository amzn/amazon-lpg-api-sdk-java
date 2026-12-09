/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

class StepPlanTest {
    private static final String[] UNTIL_APPROVAL = {"Preflight", "StartHappy", "CreateOffer", "InquireOffer",
        "CreateApplication", "ReceiveApplication", "ApproveApplication"};

    private static List<String> happy(String... rest) {
        return Stream.concat(Stream.of(UNTIL_APPROVAL), Stream.of(rest)).toList();
    }

    @Test
    void noLockBranch() {
        assertEquals(happy("ConfirmApplication", "CreateCreditApproval", "WaitAfterCreditApproval", "CreateLoan",
                "WaitAfterLoan", "ReportLoanData"), StepPlan.linear(StepPlan.HAPPY, false, false));
    }

    @Test
    void lockBranch() {
        assertEquals(happy("LockAccountAndConfirm", "ConfirmAccountLock", "CreateCreditApproval",
                "WaitAfterCreditApproval", "CreateLoan", "WaitAfterLoan", "ReportLoanData"),
                StepPlan.linear(StepPlan.HAPPY, true, false));
    }

    @Test
    void stepNamesCoverEveryScenarioAndBranchWithoutWaits() {
        assertEquals(List.of("Preflight", "StartHappy", "CreateOffer", "InquireOffer", "CreateApplication",
                "ReceiveApplication", "ApproveApplication", "ConfirmApplication", "CreateCreditApproval",
                "CreateLoan", "ReportLoanData", "StartReject", "RejectApplication", "VerifyRejected", "StartAbandon",
                "AbandonApplication", "VerifyAbandoned", "LockAccountAndConfirm", "ConfirmAccountLock",
                "CreateRepaymentSchedule", "PayInstallment", "VerifyRepaymentSchedule", "GetRepaymentDetail"),
                StepPlan.stepNames());
        assertThrows(UnsupportedOperationException.class, () -> StepPlan.stepNames().add("x"));
    }

    @Test
    void repaymentStepsFollowTheLoanWaitOnBothLockBranchesOnlyWhenIncluded() {
        for (boolean locked : List.of(false, true)) {
            List<String> with = StepPlan.linear(StepPlan.HAPPY, locked, true);
            List<String> without = StepPlan.linear(StepPlan.HAPPY, locked, false);
            int wait = with.indexOf("WaitAfterLoan");
            assertEquals(List.of("CreateRepaymentSchedule", "PayInstallment", "VerifyRepaymentSchedule",
                    "GetRepaymentDetail", "ReportLoanData"), with.subList(wait + 1, with.size()));
            assertFalse(without.contains("CreateRepaymentSchedule"));
            assertFalse(without.contains("PayInstallment"));
        }
    }

    @Test
    void eachScenarioHasItsOwnPlanAndAllRunsThemInOrder() {
        List<String> application = List.of("CreateOffer", "InquireOffer", "CreateApplication", "ReceiveApplication");
        List<String> reject = new ArrayList<>(List.of("Preflight", "StartReject"));
        reject.addAll(application);
        reject.addAll(List.of("RejectApplication", "VerifyRejected"));
        assertEquals(reject, StepPlan.linear(StepPlan.REJECT, false, false));
        List<String> abandon = new ArrayList<>(List.of("Preflight", "StartAbandon"));
        abandon.addAll(application);
        abandon.addAll(List.of("AbandonApplication", "VerifyAbandoned"));
        assertEquals(abandon, StepPlan.linear(StepPlan.ABANDON, true, true));

        List<String> all = StepPlan.linear(StepPlan.ALL, false, true);
        List<String> expected = new ArrayList<>(StepPlan.linear(StepPlan.HAPPY, false, true));
        expected.addAll(reject.subList(1, reject.size()));
        expected.addAll(abandon.subList(1, abandon.size()));
        assertEquals(expected, all);
        assertEquals(List.of("happy", "reject", "abandon"), StepPlan.scenarioOrder(StepPlan.ALL));
        assertEquals(List.of("reject"), StepPlan.scenarioOrder(StepPlan.REJECT));
        assertEquals("Not a scenario: all", assertThrows(IllegalArgumentException.class,
                () -> StepPlan.scenario(StepPlan.ALL, false, false)).getMessage());
    }

    @Test
    void theScenariosAreHappyRejectAbandonAndAll() {
        for (String scenario : List.of("happy", "reject", "abandon", "all")) {
            assertTrue(StepPlan.isScenario(scenario), scenario);
        }
        for (String other : List.of("Happy", " reject", "none", "")) {
            assertFalse(StepPlan.isScenario(other), other);
        }
    }

    @Test
    void theHappyPathWaitsAfterTheCreditApprovalAndTheLoan() {
        List<String> path = StepPlan.scenario(StepPlan.HAPPY, false, false);

        assertEquals("WaitAfterCreditApproval", path.get(path.indexOf("CreateCreditApproval") + 1));
        assertEquals("WaitAfterLoan", path.get(path.indexOf(StepPlan.CREATE_LOAN) + 1));
    }
}
