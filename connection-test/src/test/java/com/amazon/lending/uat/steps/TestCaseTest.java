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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class TestCaseTest {

    @Test
    void theTestsAreNamedAndEachRunsOnAStateMachineOfTheStack() {
        assertEquals(List.of("happy", "account-lock", "account-lock-full", "repayments", "reject", "abandon", "all"),
                TestCase.names());
        for (TestCase test : TestCase.values()) {
            assertEquals(Optional.of(test), TestCase.named(test.testName()));
            assertTrue(TestCase.MACHINES.contains(test.machine()), test.testName());
            assertFalse(test.description().isBlank(), test.testName());
        }
        assertEquals(Optional.empty(), TestCase.named("lock"));
        assertEquals(TestCase.CLEANUP_ONLY, TestCase.MACHINES.get(TestCase.MACHINES.size() - 1));
        assertEquals("cleanup", TestCase.tagOf(TestCase.CLEANUP_ONLY));
        assertThrows(NullPointerException.class, () -> TestCase.tagOf("Stage-Offer"));
        assertEquals(TestCase.MACHINES.size(), TestCase.MACHINES.stream().map(TestCase::tagOf).distinct().count(),
                "every test machine has its own word");
    }

    @Test
    void theOldScenarioOptionPicksTheTest() {
        assertEquals(TestCase.HAPPY, TestCase.forScenario(null));
        assertEquals(TestCase.HAPPY, TestCase.forScenario("happy"));
        assertEquals(TestCase.REJECT, TestCase.forScenario("reject"));
        assertEquals(TestCase.ABANDON, TestCase.forScenario("abandon"));
        assertEquals(TestCase.ALL, TestCase.forScenario("all"));
        assertEquals("all", TestCase.ALL.scenario());
        assertEquals("happy", TestCase.ACCOUNT_LOCK.scenario());
        assertEquals(Optional.of("reject"), TestCase.scenarioOf("reject"));
        assertEquals(Optional.empty(), TestCase.scenarioOf(TestCase.CLEANUP_ONLY_NAME));
    }

    @Test
    void anExecutionIsNamedByItsMachineAndOnTheHappyMachineByItsOptions() {
        assertEquals(Optional.of("cleanup-only"), TestCase.nameOf("CleanupOnly", null, Map.of()));
        // On the Happy machine the input's options decide; its run name picks only between tests they all fit.
        assertEquals(Optional.of("repayments"), TestCase.nameOf("Happy", "account-lock-full-20261111-104318",
                Map.of("includeRepayments", true)), "a name the input does not fit is not taken");
        assertEquals(Optional.of("account-lock-full"), TestCase.nameOf("Happy", "happy-20261111-104318-a1b2",
                Map.of("accountLockRequired", true)), "the old form: happy-<time> with the lock");
        Map<String, Object> both = Map.of("accountLockRequired", true, "includeRepayments", true);
        assertEquals(Optional.of("account-lock-full"), TestCase.nameOf("Happy", "account-lock-full-20261111-104318",
                both));
        assertEquals(Optional.of("repayments"), TestCase.nameOf("Happy", "repayments-20261111-104318", both));
        assertEquals(Optional.of("happy"), TestCase.nameOf("Happy", "happy-20261111-104318", both));
        assertEquals(Optional.of("happy"), TestCase.nameOf("Happy", "repayments-1", Map.of()));
        assertEquals(Optional.of("account-lock-full"), TestCase.nameOf("Happy", "console-run",
                Map.of("accountLockRequired", true)));
        assertEquals(Optional.of("happy"), TestCase.nameOf("Happy", null, Map.of()));
        assertEquals(Optional.of("account-lock"), TestCase.nameOf("AccountLock", "account-lock-20261111-104520",
                Map.of()));
        assertEquals(Optional.of("account-lock"), TestCase.nameOf("AccountLock", null, Map.of()));
        assertEquals(Optional.of("all"), TestCase.nameOf("All", null, Map.of("accountLockRequired", true)));
        assertEquals(Optional.empty(), TestCase.nameOf("Stage-Offer", null, Map.of()));
        assertEquals(Optional.of("happy"), TestCase.nameOf("Happy", null, Map.of()));
        assertEquals(Optional.of("account-lock-full"), TestCase.nameOf("Happy", null,
                Map.of("accountLockRequired", true)));
        assertEquals(Optional.of("repayments"), TestCase.nameOf("Happy", null, Map.of("includeRepayments", "true")));
        assertEquals(Optional.of("happy"), TestCase.nameOf("Happy", null, Map.of("accountLockRequired", true,
                "includeRepayments", true)));
    }

    @Test
    void aTestsInputIsItsOptionsThenTheGivenOnesAndRefusesAConflict() {
        Map<String, Object> given = new LinkedHashMap<>();
        given.put("merchantIndex", 2);
        given.put("scenario", "all");
        assertEquals(List.of("scenario", "merchantIndex"), List.copyOf(TestCase.ALL.input(given).keySet()));
        assertEquals(Map.of("merchantIndex", 2, "scenario", "all"), TestCase.ALL.input(given));
        assertEquals(Map.of("accountLockRequired", "true"), TestCase.ACCOUNT_LOCK.input(Map.of("accountLockRequired",
                "true")));
        assertEquals("Invalid run option: scenario (the reject test sets it to reject)", assertThrows(
                IllegalArgumentException.class, () -> TestCase.REJECT.input(Map.of("scenario", "all"))).getMessage());
        // A test on the Happy machine runs the happy scenario: another one given is refused, the same one kept.
        for (TestCase onHappy : List.of(TestCase.HAPPY, TestCase.ACCOUNT_LOCK, TestCase.ACCOUNT_LOCK_FULL,
                TestCase.REPAYMENTS)) {
            assertEquals("Invalid run option: scenario (the " + onHappy.testName() + " test sets it to happy)",
                    assertThrows(IllegalArgumentException.class, () -> onHappy.input(Map.of("scenario", "reject")))
                            .getMessage());
            assertEquals("happy", onHappy.input(Map.of("scenario", "happy")).get("scenario"));
        }
        assertEquals(Map.of("accountLockRequired", true, "includeRepayments", false),
                TestCase.ACCOUNT_LOCK_FULL.input(Map.of("includeRepayments", false)));
        assertEquals(Map.of("accountLockRequired", true, "includeRepayments", false),
                TestCase.ACCOUNT_LOCK.input(Map.of("includeRepayments", false)));
    }

    @Test
    void theAccountLockTestReachesItsStepsUpToTheLockConfirmed() {
        List<String> locked = StepPlan.linear(StepPlan.HAPPY, true, false);
        List<String> reached = TestCase.ACCOUNT_LOCK.reachable(locked);
        assertEquals("ConfirmAccountLock", reached.get(reached.size() - 1));
        assertFalse(reached.contains("CreateCreditApproval"));
        assertTrue(reached.contains("LockAccountAndConfirm"));
        assertEquals(locked, TestCase.HAPPY.reachable(locked));
        assertEquals(locked, TestCase.ACCOUNT_LOCK_FULL.reachable(locked), "the full lock test runs on past the lock");
        List<String> unlocked = StepPlan.linear(StepPlan.HAPPY, false, false);
        assertEquals(unlocked, TestCase.ACCOUNT_LOCK.reachable(unlocked));
    }

    @Test
    void aRunRanWithItsMachinesSettingsOverItsInput() {
        // The settings win; the happy default is added only over another scenario, so a plain run's input stays.
        assertEquals(Map.of("scenario", "happy", "accountLockRequired", true, "merchantIndex", 1),
                TestCase.ranWith("AccountLock", Map.of("scenario", "all", "accountLockRequired", false,
                        "merchantIndex", 1)));
        assertEquals(Map.of("accountLockRequired", true), TestCase.ranWith("AccountLock", Map.of()));
        assertEquals(Map.of(), TestCase.ranWith("Happy", Map.of()));
        assertEquals(Map.of("scenario", "happy"), TestCase.ranWith("Happy", Map.of("scenario", "all")));
        assertEquals(Map.of("scenario", "reject"), TestCase.ranWith("Reject", Map.of()));
        assertEquals(Map.of("loanId", "l"), TestCase.ranWith(TestCase.CLEANUP_ONLY, Map.of("loanId", "l")));
        assertEquals(Map.of("scenario", "all"), TestCase.ranWith("Stage-Offer", Map.of("scenario", "all")));
    }
}
