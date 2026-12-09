/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The step order: {@link #PREFLIGHT}, then one or more scenarios, each starting with a {@link ScenarioStart} step and
 * followed by {@link #CLEANUP}.
 */
public final class StepPlan {
    /** Step names the plan and its callers share. */
    public static final String PREFLIGHT = "Preflight";
    public static final String CLEANUP = "Cleanup";
    public static final String CLEANUP_ONLY = "CleanupOnly";
    /** The create-loan step, whose idempotency key cleanup rebuilds to find a loan whose create answer was lost. */
    public static final String CREATE_LOAN = "CreateLoan";

    /** The {@code scenario} run option's values. */
    public static final String HAPPY = "happy";
    public static final String REJECT = "reject";
    public static final String ABANDON = "abandon";
    public static final String ALL = "all";
    /** {@code scenario=all} runs these in order on the same seller, each cleaned up before the next. */
    public static final List<String> ALL_SCENARIOS = List.of(HAPPY, REJECT, ABANDON);

    /** The state machine's waits after the credit approval and the loan. */
    public static final int CREDIT_APPROVAL_WAIT_SECONDS = 15;
    public static final int LOAN_WAIT_SECONDS = 10;

    private static final List<String> APPLICATION = List.of("CreateOffer", "InquireOffer", "CreateApplication",
            "ReceiveApplication");
    /** The step that confirms the account lock: the account-lock test's last before cleanup. */
    public static final String CONFIRM_ACCOUNT_LOCK = "ConfirmAccountLock";
    /** The run options a test's machine and the CLI's named tests set; RunParameters reads them. */
    public static final String SCENARIO_OPTION = "scenario";
    public static final String ACCOUNT_LOCK_OPTION = "accountLockRequired";
    public static final String REPAYMENTS_OPTION = "includeRepayments";
    private static final List<String> LOCKED = List.of("LockAccountAndConfirm", CONFIRM_ACCOUNT_LOCK);
    private static final List<String> NOT_LOCKED = List.of("ConfirmApplication");
    private static final List<String> LOAN = List.of("CreateCreditApproval", "WaitAfterCreditApproval", CREATE_LOAN,
            "WaitAfterLoan");
    /**
     * Repayment reporting steps: upload a schedule, report installment 1 paid, read it back, then read the
     * informational detail.
     */
    public static final List<String> REPAYMENTS = List.of("CreateRepaymentSchedule", "PayInstallment",
            "VerifyRepaymentSchedule", "GetRepaymentDetail");
    private static final List<String> STEP_NAMES = allStepNames();

    private StepPlan() {
    }

    /** Whether {@code scenario} (lower case) is a value of the {@code scenario} run option. */
    public static boolean isScenario(String scenario) {
        return ALL.equals(scenario) || ALL_SCENARIOS.contains(scenario);
    }

    /** The scenarios {@code scenario} runs, in order: one, or all three for {@link #ALL}. */
    public static List<String> scenarioOrder(String scenario) {
        return ALL.equals(scenario) ? ALL_SCENARIOS : List.of(scenario);
    }

    /** One scenario's steps, waits included and cleanup excluded. */
    public static List<String> scenario(String name, boolean accountLocked, boolean repayments) {
        List<String> names = new ArrayList<>(List.of(ScenarioStart.stepName(name)));
        names.addAll(APPLICATION);
        switch (name) {
            case REJECT -> names.addAll(List.of("RejectApplication", "VerifyRejected"));
            case ABANDON -> names.addAll(List.of("AbandonApplication", "VerifyAbandoned"));
            case HAPPY -> {
                names.add("ApproveApplication");
                names.addAll(accountLocked ? LOCKED : NOT_LOCKED);
                names.addAll(LOAN);
                if (repayments) {
                    names.addAll(REPAYMENTS);
                }
                names.add("ReportLoanData");
            }
            default -> throw new IllegalArgumentException("Not a scenario: " + name);
        }
        return List.copyOf(names);
    }

    /** Preflight, then each of {@code scenario}'s scenarios (cleanups excluded). */
    public static List<String> linear(String scenario, boolean accountLocked, boolean repayments) {
        List<String> names = new ArrayList<>(List.of(PREFLIGHT));
        scenarioOrder(scenario).forEach(name -> names.addAll(scenario(name, accountLocked, repayments)));
        return List.copyOf(names);
    }

    /**
     * Every step a run can execute before cleanup, without waits, in plan order with the lock steps and then the
     * repayment steps last.
     */
    public static List<String> stepNames() {
        return STEP_NAMES;
    }

    private static List<String> allStepNames() {
        Set<String> names = new LinkedHashSet<>(linear(ALL, false, false));
        names.addAll(linear(ALL, true, false));
        names.addAll(linear(ALL, true, true));
        names.removeIf(name -> name.startsWith("Wait"));
        return List.copyOf(names);
    }
}
