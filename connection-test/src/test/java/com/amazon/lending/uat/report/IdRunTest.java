/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

class IdRunTest {
    static final String APP = "amzn1.lending.application.us.a";
    static final String CA = "amzn1.lending.creditapproval.us.c";
    static final String LOAN = "amzn1.lending.loan.us.l";
    static final String LOCK = "amzn1.lending.accountlock.us.k";

    /** A state from JSON, as the FromId machine's output holds it. */
    static RunState state(String json) {
        try {
            return Support.mapper().readValue(json, RunState.class);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String from(String id, String type, String status, String stage, String done, String given) {
        return "\"fromId\":{\"id\":" + (id == null ? "null" : "\"" + id + "\"") + ",\"type\":\"" + type
                + "\",\"status\":\"" + status + "\",\"stage\":\"" + stage + "\",\"doneSteps\":[" + done + "],\"given\":{"
                + given + "}}";
    }

    private static StepResult ok(String step, String id) {
        return new StepResult(step, StepResult.SUCCEEDED, 1, "x").withId(id);
    }

    @Test
    void aRunNotFromAnIdHasNone() {
        assertEquals(Optional.empty(), IdRun.of(RunState.empty(), "r", "happy", true, null));
    }

    /** Stage | scenario | lock | its steps. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Offer | happy | false | CreateOffer InquireOffer",
        "Application | happy | false | CreateApplication ReceiveApplication ApproveApplication ConfirmApplication",
        "Application | happy | true | CreateApplication ReceiveApplication ApproveApplication",
        "Application | reject | false | CreateApplication ReceiveApplication RejectApplication VerifyRejected",
        "Application | abandon | false | CreateApplication ReceiveApplication AbandonApplication VerifyAbandoned",
        "AccountLock | happy | true | LockAccountAndConfirm ConfirmAccountLock",
        "CreditApproval | happy | false | CreateCreditApproval",
        "Loan | happy | false | CreateLoan",
        "Repayments | happy | false | CreateRepaymentSchedule PayInstallment VerifyRepaymentSchedule"
                + " GetRepaymentDetail",
        "Reporting | happy | false | ReportLoanData"})
    void eachStageRunsItsSteps(String stage, String scenario, boolean lock, String steps) {
        assertEquals(List.of(steps.split(" ")), IdRun.stageSteps(stage, scenario, lock));
    }

    /** Type | status | stage | scenario | the change. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "offer | OPEN | Offer | happy | your offer will go OPEN -> INQUIRED",
        "offer | INQUIRED | Application | happy | an application is created on your offer, which goes INQUIRED ->"
                + " APPLIED; the new application goes CREATED -> CONFIRMED",
        "offer | INQUIRED | Application | reject | an application is created on your offer, which goes INQUIRED ->"
                + " APPLIED; then the application is REJECTED, and the offer ends",
        "offer | INQUIRED | Application | abandon | an application is created on your offer, which goes INQUIRED ->"
                + " APPLIED; then the application is ABANDONED, and the offer ends",
        "application | RECEIVED | Application | happy | your application will go RECEIVED -> CONFIRMED",
        "application | CREATED | Application | reject | your application will go CREATED -> REJECTED, and its offer"
                + " ends",
        "application | RECEIVED | Application | abandon | your application will go RECEIVED -> ABANDONED, and its"
                + " offer ends",
        "application | APPROVED | AccountLock | happy | your application will go APPROVED -> CONFIRMED with an"
                + " account lock, which goes LOCKED -> PARTNER_CONFIRMED",
        "application | CONFIRMED | AccountLock | happy | your application's account lock will go LOCKED ->"
                + " PARTNER_CONFIRMED",
        "application | CONFIRMED | CreditApproval | happy | a credit approval is created for your application, and"
                + " LPG closes the application (CONFIRMED -> CLOSED) when it is",
        "credit approval | ACTIVE | Loan | happy | a loan is created on your credit approval (it stays ACTIVE; it"
                + " cannot close while the loan is open; on a 3PAR loan, LPG may refuse a second automated-repayments"
                + " loan on the same seller until this one is closed)",
        "loan | ACTIVE | Repayments | happy | a repayment schedule is uploaded for your loan, and installment 1"
                + " marked paid (on a 3PAR loan none is: Amazon collects, so the schedule stays unpaid, and"
                + " ./uat.sh cleanup <loan id> can still close the loan)",
        "loan | ACTIVE | Reporting | happy | loan data is reported for your loan (its status does not change)"})
    void theChangesToYourResourcesAreSaidBeforeTheyHappen(String type, String status, String stage, String scenario,
            String change) {
        RunState.FromId from = new RunState.FromId("amzn1.lending.x.us.1", type, status, stage, List.of(), null);

        assertEquals(List.of(change), IdRun.planned(from, scenario, false));
        assertEquals(List.of(), IdRun.planned(new RunState.FromId(null, "nothing", "", "Offer", null, null), scenario, false));
        assertEquals(List.of(), IdRun.planned(new RunState.FromId("x", type, status, null, List.of(),
                new RunState.Ids(null, null, null, null, null, null)), scenario, false));
    }

    @Test
    void theApplicationAnOfferRunMakesWithALockStopsAtApproved() {
        RunState.FromId offer = new RunState.FromId("amzn1.lending.x.us.1", "offer", "INQUIRED", "Application",
                List.of(), null);

        assertEquals(List.of("an application is created on your offer, which goes INQUIRED -> APPLIED; the new"
                + " application goes CREATED -> APPROVED (its account lock is next: ./uat.sh run <application id>"
                + " then)"), IdRun.planned(offer, "happy", true));
    }

    @Test
    void anOfferRunsReportSaysWhatLpgsConfirmOnApprovalMadeTheNewApplication() {
        String given = from("o", "offer", "INQUIRED", "Application", "", "\"offerId\":\"o\"");
        RunState noLock = state("{\"offerId\":\"o\",\"applicationId\":\"" + APP + "\",\"accountLockRequired\":false,"
                + "\"confirmedOnApproval\":true," + given + "}").withResult(ok("ApproveApplication", APP));
        RunState locked = state("{\"offerId\":\"o\",\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK
                + "\",\"accountLockRequired\":true,\"confirmedOnApproval\":true," + given + "}").withResult(ok(
                "ApproveApplication", APP));

        assertEquals(List.of("an application is created on your offer, which goes INQUIRED -> APPLIED; the new"
                + " application goes CREATED -> CONFIRMED, as LPG confirmed it on approval"), IdRun.of(noLock, "id-1",
                "happy", true, null).orElseThrow().changes());
        assertEquals(List.of("an application is created on your offer, which goes INQUIRED -> APPLIED; the new"
                + " application goes CREATED -> CONFIRMED with its account lock LOCKED, as LPG confirmed it on approval"
                + " (its account lock is next: ./uat.sh run <application id> then)"), IdRun.of(locked, "id-1", "happy",
                true, null).orElseThrow().changes());
    }

    @Test
    void anApprovalLpgConfirmedLeavesTheApplicationConfirmedAndItsLockLocked() {
        String given = from(APP, "application", "RECEIVED", "Application", "\"CreateApplication\","
                + "\"ReceiveApplication\"", "\"applicationId\":\"" + APP + "\"");
        RunState locked = state("{\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\","
                + "\"accountLockRequired\":true,\"confirmedOnApproval\":true," + given + "}")
                .withResult(ok("ApproveApplication", APP));
        RunState noLock = state("{\"applicationId\":\"" + APP + "\",\"accountLockRequired\":false,"
                + "\"confirmedOnApproval\":true," + given + "}").withResult(ok("ApproveApplication", APP));
        RunState approved = state("{\"applicationId\":\"" + APP + "\",\"accountLockRequired\":true," + given + "}")
                .withResult(ok("ApproveApplication", APP));
        RunState failed = state("{\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\","
                + "\"confirmedOnApproval\":true," + given + "}").withResult(new StepResult("ApproveApplication",
                StepResult.FAILED, 1, "x"));

        assertEquals(List.of(new IdRun.Open("account lock", LOCK, "LOCKED", false), new IdRun.Open("application", APP,
                "CONFIRMED", true)), IdRun.of(locked, "id-1", "happy", true, null).orElseThrow().open());
        assertEquals(List.of(new IdRun.Open("application", APP, "CONFIRMED", true)), IdRun.of(noLock, "id-1", "happy",
                true, null).orElseThrow().open());
        assertEquals(List.of("your application will go RECEIVED -> CONFIRMED, as LPG confirmed it on approval"),
                IdRun.of(noLock, "id-1", "happy", true, null).orElseThrow().changes());
        RunState unrequired = state("{\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\","
                + "\"accountLockRequired\":false,\"confirmedOnApproval\":true," + given + "}").withResult(ok(
                "ApproveApplication", APP));
        IdRun named = IdRun.of(unrequired, "id-1", "happy", true, null).orElseThrow();
        assertEquals(List.of("your application will go RECEIVED -> CONFIRMED with its account lock LOCKED, as LPG"
                + " confirmed it on approval"), named.changes(), "a lock LPG named and does not require: as Open now");
        assertEquals("LOCKED", named.open().get(0).status());
        assertEquals(List.of("your application will go RECEIVED -> CONFIRMED with its account lock LOCKED, as LPG"
                + " confirmed it on approval (its account lock is next: ./uat.sh run <application id> then)"),
                IdRun.of(locked, "id-1", "happy", true, null).orElseThrow().changes(), "the report says what LPG did");
        assertEquals(List.of("your application will go RECEIVED -> APPROVED (its account lock is next: ./uat.sh run"
                + " <application id> then)"), IdRun.of(approved, "id-1", "happy", true, null).orElseThrow().changes());
        RunState noneNamed = state("{\"applicationId\":\"" + APP + "\",\"accountLockRequired\":true,"
                + "\"confirmedOnApproval\":true," + given + "}").withResult(new StepResult("ApproveApplication",
                StepResult.FAILED, 1, "x"));
        assertEquals(List.of("your application will go RECEIVED -> CONFIRMED, as LPG confirmed it on approval (its"
                + " account lock is next: ./uat.sh run <application id> then)"), IdRun.of(noneNamed, "id-1", "happy",
                false, null).orElseThrow().changes(), "no lock named: none said");
        assertEquals(List.of(new IdRun.Open("application", APP, "APPROVED", true)), IdRun.of(approved, "id-1",
                "happy", true, null).orElseThrow().open(), "an approval LPG did not confirm");
        assertEquals(List.of(new IdRun.Open("account lock", LOCK, "LOCKED", false), new IdRun.Open("application", APP,
                "CONFIRMED", true)), IdRun.of(failed, "id-1", "happy", false, null).orElseThrow().open(),
                "LPG confirmed it, though the run stopped on its answer");
        RunState refused = state("{\"applicationId\":\"" + APP + "\"," + given + "}").withResult(new StepResult(
                "ApproveApplication", StepResult.FAILED, 1, "x"));
        assertEquals(List.of(new IdRun.Open("application", APP, "RECEIVED", true)), IdRun.of(refused, "id-1", "happy",
                false, null).orElseThrow().open(), "a failed approval LPG did not confirm changes nothing");
        RunState confirmedLater = locked.withResult(ok("ConfirmAccountLock", LOCK));
        assertEquals("PARTNER_CONFIRMED", IdRun.of(confirmedLater, "id-1", "happy", true, null).orElseThrow().open()
                .get(0).status(), "a later step's effect still counts");
    }

    @Test
    void aRejectOrAbandonFromAnOfferLeavesNothingOpen() {
        String offer = "amzn1.lending.offer.us.o";
        for (String[] s : new String[][] {{"reject", "RejectApplication", "VerifyRejected"},
                {"abandon", "AbandonApplication", "VerifyAbandoned"}}) {
            RunState ended = state("{\"offerId\":\"" + offer + "\",\"applicationId\":\"" + APP + "\"," + from(offer,
                    "offer", "INQUIRED", "Application", "", "\"offerId\":\"" + offer + "\"") + "}")
                    .withResult(ok("CreateApplication", APP)).withResult(ok("ReceiveApplication", APP))
                    .withResult(ok(s[1], APP)).withResult(ok(s[2], APP));

            IdRun run = IdRun.of(ended, "id-1", s[0], true, 4).orElseThrow();

            assertEquals(List.of(), run.open(), s[0] + ": the application ended, and its offer with it");
            assertEquals("", run.cleanupCommand());
            assertEquals(List.of(), run.next());
            assertEquals(List.of("CreateApplication", "ReceiveApplication", s[1], s[2]), run.planned());
        }
    }

    @Test
    void aConfirmedApplicationsCreditApprovalClosesItAndLeavesTheCreditApprovalOpen() {
        RunState withCa = state("{\"runId\":\"r\",\"applicationId\":\"" + APP + "\",\"creditApprovalId\":\"" + CA
                + "\"," + from(APP, "application", "CONFIRMED", "CreditApproval", "", "\"applicationId\":\"" + APP + "\"")
                + "}").withResult(ok("CreateCreditApproval", CA));

        IdRun run = IdRun.of(withCa, "id-1", "happy", true, null).orElseThrow();

        assertEquals(List.of(new IdRun.Open("credit approval", CA, "ACTIVE", false)), run.open(), "the application"
                + " is CLOSED by LPG, so not open");
        assertEquals(List.of("./uat.sh run " + CA), run.next());
        assertEquals("./uat.sh cleanup id-1", run.cleanupCommand());
        assertEquals(List.of("CreateCreditApproval"), run.planned());
        assertEquals("credit approval " + CA + " ACTIVE (made by this run)", run.open().get(0).line());
    }

    @Test
    void aLockedApplicationsLockIsYoursAndConfirmedByTheRun() {
        String json = "{\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\",\"accountLockRequired\":"
                + "true," + from(APP, "application", "CONFIRMED", "AccountLock", "\"LockAccountAndConfirm\"",
                "\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\"") + "}";

        IdRun before = IdRun.of(state(json), "id-1", "happy", false, 2).orElseThrow();
        IdRun after = IdRun.of(state(json).withResult(ok("ConfirmAccountLock", LOCK)), "id-1", "happy", true, 2)
                .orElseThrow();

        assertEquals(List.of(new IdRun.Open("account lock", LOCK, "LOCKED", true), new IdRun.Open("application", APP,
                "CONFIRMED", true)), before.open());
        assertEquals(List.of(), before.next(), "a failed run has no next step");
        assertEquals("PARTNER_CONFIRMED", after.open().get(0).status());
        assertEquals(List.of("./uat.sh run " + APP + " merchantIndex=2"), after.next());
        assertEquals(List.of("ConfirmAccountLock"), after.planned());
    }

    @Test
    void aConfirmedApplicationWithAConfirmedLockStartsAtTheCreditApproval() {
        String json = "{\"applicationId\":\"" + APP + "\",\"accountLockId\":\"" + LOCK + "\"," + from(APP,
                "application", "CONFIRMED", "CreditApproval", "", "\"applicationId\":\"" + APP + "\",\"accountLockId\""
                + ":\"" + LOCK + "\"") + "}";

        assertEquals("PARTNER_CONFIRMED", IdRun.of(state(json), "r", "happy", true, null).orElseThrow().open()
                .get(0).status());
    }

    @Test
    void aLoanGoesOnToReportingOrRepaymentsAndAnEndedApplicationIsNotOpen() {
        String loan = "{\"loanId\":\"" + LOAN + "\"," + from(LOAN, "loan", "ACTIVE", "Reporting", "", "\"loanId\":\""
                + LOAN + "\"") + "}";
        IdRun reporting = IdRun.of(state(loan), "r", "happy", true, null).orElseThrow();
        assertEquals(List.of("./uat.sh run " + LOAN, "./uat.sh run repayments " + LOAN), reporting.next());
        String rated = "{\"terms\":{\"values\":{\"repaymentRate\":0.04},\"from\":{}}," + loan.substring(1);
        assertEquals(List.of("./uat.sh run " + LOAN), IdRun.of(state(rated), "r", "happy", true, null).orElseThrow()
                .next(), "a rate-priced loan has no repayments test to offer");
        String apr = "{\"terms\":{\"values\":{\"apr\":0.12},\"from\":{},\"automatedRepayments\":true},"
                + loan.substring(1);
        assertEquals(List.of("./uat.sh run " + LOAN, "./uat.sh run repayments " + LOAN), IdRun.of(state(apr), "r",
                "happy", true, null).orElseThrow().next(), "an APR loan, 3PAR too, is offered it");
        assertEquals(List.of(new IdRun.Open("loan", LOAN, "ACTIVE", true)), reporting.open());
        IdRun repaid = IdRun.of(state(loan.replace("\"Reporting\"", "\"Repayments\"")), "r", "happy", true, null)
                .orElseThrow();
        assertEquals(List.of("./uat.sh run " + LOAN), repaid.next(), "after the repayments, the reporting only");
        assertEquals(List.of("your application will go RECEIVED -> APPROVED (its account lock is next: ./uat.sh run"
                + " <application id> then)"), IdRun.planned(new RunState.FromId("a", "application", "RECEIVED",
                "Application", null, null), "happy", true));

        String rejected = "{\"applicationId\":\"" + APP + "\",\"offerId\":\"o\"," + from(APP, "application", "RECEIVED",
                "Application", "\"CreateApplication\",\"ReceiveApplication\"", "\"applicationId\":\"" + APP + "\"")
                + "}";
        IdRun reject = IdRun.of(state(rejected).withResult(ok("RejectApplication", APP)), "r", "reject", true, null)
                .orElseThrow();
        assertEquals(List.of(), reject.open(), "rejected, and its offer is the application's");
        assertEquals(List.of(), reject.next(), "nothing goes on from a rejected application");
        assertEquals("", reject.cleanupCommand(), "nothing open, nothing to clean up");

        String offer = "{\"offerId\":\"o\"," + from(null, "nothing", "", "Offer", "", "") + "}";
        IdRun made = IdRun.of(state(offer).withResult(ok("CreateOffer", "o")).withResult(ok("InquireOffer", "o")), "r",
                "happy", true, 0).orElseThrow();
        assertEquals(List.of(new IdRun.Open("offer", "o", "INQUIRED", false)), made.open());
        assertEquals(List.of("./uat.sh run o merchantIndex=0"), made.next());
        assertEquals(List.of(), IdRun.of(state("{" + from(null, "nothing", "", "Offer", "", "") + "}"), "r", "happy",
                true, null).orElseThrow().next(), "an offer stage that made no offer");
        RunState failedRow = state(offer).withResult(new StepResult("InquireOffer", StepResult.FAILED, 1, "x")
                .withId("o"));
        assertEquals("open", IdRun.of(failedRow, "r", "happy", false, null).orElseThrow().open().get(0).status(),
                "a failed row changes nothing");
    }

    @Test
    void aRunThatNeverReachedAStageHasNoStepsAndTheJsonSaysWhereItStarted() {
        RunState refused = state("{\"fromId\":{\"id\":\"" + APP + "\"}}");

        IdRun run = IdRun.of(refused, "r", "happy", false, null).orElseThrow();

        assertEquals("", run.stage());
        assertEquals(List.of(), run.planned());
        Map<String, Object> json = run.json();
        assertEquals(List.of("id", "type", "status", "stage", "doneSteps", "plannedSteps", "changes"), List.copyOf(json.keySet()));
        assertEquals(APP, json.get("id"));
        assertTrue(run.openJson().isEmpty());
        assertEquals("the credit approval stage", IdRun.stageWords("CreditApproval"));
    }

    @Test
    void aCreditApprovalsLoanGoesOnToReportingOrRepaymentsAndAnOfferAloneHasNothingToCleanUp() {
        String json = "{\"creditApprovalId\":\"" + CA + "\",\"loanId\":\"" + LOAN + "\"," + from(CA, "credit approval",
                "ACTIVE", "Loan", "", "\"creditApprovalId\":\"" + CA + "\"") + "}";
        IdRun loan = IdRun.of(state(json), "r", "happy", true, 2).orElseThrow();
        assertEquals(List.of("./uat.sh run " + LOAN + " merchantIndex=2", "./uat.sh run repayments " + LOAN
                + " merchantIndex=2"), loan.next());
        assertEquals("./uat.sh cleanup r", loan.cleanupCommand());
        IdRun offer = IdRun.of(state("{\"offerId\":\"o\"," + from(null, "nothing", "", "Offer", "", "") + "}"), "r",
                "happy", true, 0).orElseThrow();
        assertEquals("", offer.cleanupCommand(), "cleanup cannot close an offer: it is left to expire");
        assertEquals(1, offer.open().size());
    }

    /** An application stage with no application id may have made one without answering: cleanup finds it. */
    @Test
    void anApplicationStageWithNoApplicationIdIsCleanedUpByItsOffer() {
        String json = "{\"offerId\":\"o\"," + from("o", "offer", "INQUIRED", "Application", "", "\"offerId\":\"o\"") + "}";
        IdRun lost = IdRun.of(state(json), "r", "happy", false, null).orElseThrow();

        assertEquals("./uat.sh cleanup r", lost.cleanupCommand());
        assertTrue(IdRun.lostApplication(state(json)));
        assertFalse(IdRun.lostApplication(state("{\"offerId\":\"o\"," + from(null, "nothing", "", "Offer", "", "")
                + "}")), "an offer stage makes no application");
    }
}
