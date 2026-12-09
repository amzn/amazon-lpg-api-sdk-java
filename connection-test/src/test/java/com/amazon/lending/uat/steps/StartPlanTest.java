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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Where a run from an id starts: the decision table, every row and every refusal, with no LPG and no mocks. */
class StartPlanTest {
    private static final StartPlan.Run HAPPY = new StartPlan.Run(StepPlan.HAPPY, false);

    private static StartPlan.Found app(String status, Boolean lock, boolean lockNamed, String lockStatus) {
        return new StartPlan.Found("application", status, new StartPlan.Lock(lock, lockNamed, lockStatus), true, null);
    }

    private static StartPlan.Decision go(String stage, String done, Boolean lock) {
        return new StartPlan.Go(stage, done == null ? List.of() : Arrays.asList(done.split(" ")), lock);
    }

    /** Type | status | lock flag | lock named | lock status | scenario | repayments | stage | done | lock carried. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", value = {
        "offer          | OPEN      | -     | false | -                 | happy   | false | Offer          | CreateOffer | -",
        "offer          | INQUIRED  | -     | false | -                 | happy   | false | Application    | -           | -",
        "application    | CREATED   | true  | false | -                 | happy   | false | Application    | CreateApplication | -",
        "application    | RECEIVED  | false | false | -                 | happy   | false | Application    | CreateApplication ReceiveApplication | -",
        "application    | APPROVED  | false | false | -                 | happy   | false | Application    | CreateApplication ReceiveApplication ApproveApplication | false",
        "application    | APPROVED  | true  | false | -                 | happy   | false | AccountLock    | -           | true",
        "application    | CONFIRMED | true  | true  | LOCKED            | happy   | false | AccountLock    | LockAccountAndConfirm | true",
        "application    | CONFIRMED | true  | true  | PARTNER_CONFIRMED | happy   | false | CreditApproval | -           | true",
        "application    | CONFIRMED | false | false | -                 | happy   | false | CreditApproval | -           | false",
        "creditapproval | ACTIVE    | -     | false | -                 | happy   | false | Loan           | -           | -",
        "loan           | ACTIVE    | -     | false | -                 | happy   | false | Reporting      | -           | -",
        "loan           | ACTIVE    | -     | false | -                 | happy   | true  | Repayments     | -           | -",
        "offer          | INQUIRED  | -     | false | -                 | reject  | false | Application    | -           | -",
        "offer          | INQUIRED  | -     | false | -                 | abandon | false | Application    | -           | -",
        "application    | CREATED   | -     | false | -                 | reject  | false | Application    | CreateApplication | -",
        "application    | RECEIVED  | -     | false | -                 | abandon | false | Application    | CreateApplication ReceiveApplication | -"})
    void eachRowStartsItsStage(ArgumentsAccessor row) {
        String type = row.getString(0);
        String status = row.getString(1);
        StartPlan.Lock lock = lock(row);
        String scenario = row.getString(5);
        // LPG's read of an offer names no offer, as StartFromId reads it.
        StartPlan.Found found = new StartPlan.Found(type, status, lock, !"offer".equals(type), "MONTH");
        StartPlan.Run run = new StartPlan.Run(scenario, row.getBoolean(6));
        StartPlan.Decision go = go(row.getString(7), row.getString(8), row.get(9, Boolean.class));

        assertEquals(go, StartPlan.of(found, run));
        if (StepPlan.HAPPY.equals(scenario)) {
            StartPlan.Found noOffer = new StartPlan.Found(type, status, lock, false, null);
            assertEquals(go, StartPlan.of(noOffer, run), "a happy run needs no offer or term");
        }
    }

    /** The lock columns of a row: flag, named, status. */
    private static StartPlan.Lock lock(ArgumentsAccessor row) {
        return new StartPlan.Lock(row.get(2, Boolean.class), row.getBoolean(3), row.getString(4));
    }

    /** Type | status | lock flag | lock named | lock status | offer named | scenario | the refusal. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", value = {
        "offer          | APPLIED   | - | false | - | true | happy | your offer is APPLIED: it has an application;"
                + " give the application's id",
        "offer          | EXPIRED   | - | false | - | true | happy | your offer has expired (or its application"
                + " ended): start from a new offer (./uat.sh run offer, with the same merchantIndex)",
        "offer          | -         | - | false | - | true | happy | LPG gives no status for your offer; a run needs"
                + " to know where it stands",
        "offer          | CLOSED    | - | false | - | true | happy | your offer is CLOSED; a run needs it OPEN or"
                + " INQUIRED",
        "creditapproval | -         | - | false | - | true | happy | LPG gives no status for your credit approval; a"
                + " run needs to know where it stands",
        "application    | CLOSED    | true | false | - | true | happy | your application is CLOSED: it has a credit"
                + " approval; give its credit approval id",
        "application    | REJECTED  | true | false | - | true | happy | your application is REJECTED; a run needs it"
                + " CREATED, RECEIVED, APPROVED or CONFIRMED",
        "application    | ABANDONED | - | false | - | true | happy | your application is ABANDONED; a run needs it"
                + " CREATED, RECEIVED, APPROVED or CONFIRMED",
        "application    | APPROVED_WITH_PENDING_SELLER_ACTION | true | false | - | true | happy | your application is"
                + " APPROVED_WITH_PENDING_SELLER_ACTION; a run needs it CREATED, RECEIVED, APPROVED or CONFIRMED",
        "application    | APPROVED  | - | false | - | true | happy | your application is APPROVED, and LPG gave no"
                + " account-lock flag for it; a run needs to know whether it has a lock",
        "application    | CONFIRMED | - | false | - | true | happy | your application is CONFIRMED, and LPG gave no"
                + " account-lock flag for it; a run needs to know whether it has a lock",
        "application    | CONFIRMED | true | false | - | true | happy | your application requires an account lock and"
                + " names none",
        "application    | CONFIRMED | true | true | UNLOCKED | true | happy | your application's account lock is"
                + " UNLOCKED; a run needs it LOCKED or PARTNER_CONFIRMED",
        "application    | CONFIRMED | true | true | RELEASED | true | happy | your application's account lock is"
                + " released (LPG finds none); a run needs it LOCKED or PARTNER_CONFIRMED",
        "application    | APPROVED  | - | false | - | true | reject | your application is APPROVED; a reject run needs"
                + " it CREATED or RECEIVED",
        "application    | CONFIRMED | - | false | - | true | abandon | your application is CONFIRMED; an abandon run"
                + " needs it CREATED or RECEIVED",
        "application    | CREATED   | - | false | - | false | reject | your application names no offer; a reject run"
                + " checks that its offer reads ended, so it needs one",
        "application    | RECEIVED  | - | false | - | false | abandon | your application names no offer; an abandon"
                + " run checks that its offer reads ended, so it needs one",
        "application    | APPROVED  | - | false | - | false | reject | your application is APPROVED; a reject run needs"
                + " it CREATED or RECEIVED",
        "application    | CLOSED    | true | false | - | true | abandon | your application is CLOSED; an abandon run"
                + " needs it CREATED or RECEIVED",
        "application    | CONFIRMED | true | true | - | true | happy | LPG gives no status for your application's"
                + " account lock; a run needs it LOCKED or PARTNER_CONFIRMED",
        "offer          | OPEN      | - | false | - | true | reject | your offer is OPEN; a reject run needs it"
                + " INQUIRED: ./uat.sh run <offer id> inquires it first",
        "offer          | OPEN      | - | false | - | true | abandon | your offer is OPEN; an abandon run needs it"
                + " INQUIRED: ./uat.sh run <offer id> inquires it first",
        "offer          | CLOSED    | - | false | - | false | abandon | your offer is CLOSED; an abandon run needs it"
                + " INQUIRED",
        "offer          | APPLIED   | - | false | - | true | reject | your offer is APPLIED: it has an application;"
                + " give the application's id",
        "offer          | EXPIRED   | - | false | - | true | abandon | your offer has expired (or its application"
                + " ended): start from a new offer (./uat.sh run offer, with the same merchantIndex)",
        "creditapproval | CLOSED    | - | false | - | true | happy | your credit approval is CLOSED; a run needs it"
                + " ACTIVE, or start from a new offer (./uat.sh run offer, with the same merchantIndex)",
        "loan           | CLOSED    | - | false | - | true | happy | your loan is CLOSED; a run needs it ACTIVE, or"
                + " start from a new offer (./uat.sh run offer, with the same merchantIndex)",
        "loan           | OVERDUE   | - | false | - | true | happy | your loan is OVERDUE; a run needs it ACTIVE"})
    void eachRefusalSaysWhatToGiveInstead(ArgumentsAccessor row) {
        StartPlan.Found found = new StartPlan.Found(row.getString(0), row.getString(1), lock(row), row.getBoolean(5),
                null);
        String scenario = row.getString(6);
        String message = row.getString(7);

        assertEquals(new StartPlan.Refuse(message), StartPlan.of(found, new StartPlan.Run(scenario, false)));
    }

    @Test
    void repaymentsNeedAMonthlyLoanAndOnlyRepaymentsReadTheTerm() {
        StartPlan.Found weekly = new StartPlan.Found("loan", "ACTIVE", StartPlan.Lock.NONE, false, "WEEK");

        assertEquals(new StartPlan.Refuse("repayments needs a loan whose term is in months (installments are"
                + " monthly); yours is in WEEK"), StartPlan.of(weekly, new StartPlan.Run(StepPlan.HAPPY, true)));
        assertEquals(go(Domain.REPORTING, null, null), StartPlan.of(weekly, HAPPY), "reporting needs no term");
        StartPlan.Run repayments = new StartPlan.Run(StepPlan.HAPPY, true);
        assertEquals(go(Domain.REPAYMENTS, null, null), StartPlan.of(new StartPlan.Found("loan", "ACTIVE",
                StartPlan.Lock.NONE, false, "month"), repayments), "LPG's unit in any case, as CreateLoan reads it");
        assertEquals(new StartPlan.Refuse("repayments needs a loan whose term is in months (installments are"
                + " monthly); yours is in week"), StartPlan.of(new StartPlan.Found("loan", "ACTIVE",
                StartPlan.Lock.NONE, false, "week"), repayments), "said as LPG gave it");
        assertEquals(go(Domain.REPAYMENTS, null, null), StartPlan.of(StartPlan.Found.of("loan", "ACTIVE"),
                new StartPlan.Run(StepPlan.HAPPY, true)), "a loan with no term given is taken");
    }

    /** Type | scenario | repayments | the refusal before any read, or none. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", value = {
        "-                 | happy   | false | -",
        "-                 | reject  | false | a reject run needs your offer's id, INQUIRED, or your application's id,"
                + " CREATED or RECEIVED",
        "-                 | happy   | true  | repayments needs your loan's id, ACTIVE",
        "-                 | all     | false | scenario all is a test of its own: ./uat.sh run all",
        "loan              | all     | false | scenario all is a test of its own: ./uat.sh run all",
        "accountlock       | happy   | false | that is an account lock id: give its application's id",
        "repaymentschedule | happy   | false | that is a repayment schedule id: give its loan's id",
        "merchant          | happy   | false | a run starts from an offer, application, credit approval or loan id, not"
                + " a merchant id",
        "offer             | abandon | false | -",
        "offer             | reject  | false | -",
        "creditapproval    | reject  | false | a reject run needs your offer's id, INQUIRED, or your application's id,"
                + " CREATED or RECEIVED, not a credit approval id",
        "loan              | abandon | false | an abandon run needs your offer's id, INQUIRED, or your application's"
                + " id, CREATED or RECEIVED, not a loan id",
        "application       | happy   | true  | repayments needs your loan's id, ACTIVE, not an application id",
        "application       | reject  | false | -",
        "loan              | happy   | true  | -",
        "offer             | happy   | false | -"})
    void aRunTheIdCannotStartIsRefusedBeforeAnyRead(String type, String scenario, boolean repayments,
            String message) {
        Optional<StartPlan.Refuse> before = StartPlan.before(type, new StartPlan.Run(scenario, repayments));

        assertEquals(Optional.ofNullable(message).map(StartPlan.Refuse::new), before);
    }

    @Test
    void aTypeNoRunStartsFromIsTheCallersMistakeNotALoan() {
        for (String status : new String[] {"ACTIVE", null}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> StartPlan.of(StartPlan.Found.of("accountlock", status), HAPPY));
            assertEquals("no run starts from an accountlock id", e.getMessage(), "status " + status);
        }
    }

    @Test
    void onlyAConfirmedApplicationThatNamesItsRequiredLockNeedsTheLockRead() {
        assertTrue(StartPlan.needsLock(app("CONFIRMED", true, true, null)));
        assertFalse(StartPlan.needsLock(app("CONFIRMED", true, false, null)), "no lock id to read");
        assertFalse(StartPlan.needsLock(app("CONFIRMED", false, true, null)), "no lock required");
        assertFalse(StartPlan.needsLock(app("CONFIRMED", null, true, null)), "no flag");
        assertFalse(StartPlan.needsLock(app("APPROVED", true, true, null)), "not confirmed yet");
        assertEquals(go(Domain.OFFER, null, null), StartPlan.none());
        assertEquals("an offer", StartPlan.article("offer"));
        assertEquals("a ", StartPlan.article(""), "an empty word gets no article it cannot have");
        assertEquals(List.of("Offer", "Application", "AccountLock", "CreditApproval", "Loan", "Repayments",
                "Reporting"), Domain.STAGES);
    }
}
