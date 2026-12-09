/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.report.PdfText.pdfText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.CreateOffer;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StepResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;

/** The report of a run from an LPG id: its band, starting point, what ran, changes, open ids, next and clean up. */
class IdRunReportTest {
    private static final String APP = IdRunTest.APP;

    /** Each part appears in {@code text}, in order. */
    private static void inOrder(String text, String... parts) {
        int at = 0;
        for (String part : parts) {
            int found = text.indexOf(part, at);
            assertTrue(found >= 0, part + " out of order in: " + text);
            at = found + part.length();
        }
    }

    private static ReportMeta meta(Map<String, Object> input) {
        ReportMeta m = RunReportTest.meta("id-1", false, null, input);
        ReportMeta.Execution e = m.execution();
        return new ReportMeta(m.product(), new ReportMeta.Execution(e.runName(), false, e.period(), e.arn(), e.input(),
                "from-id"), m.build());
    }

    private static RunState received() {
        return IdRunTest.state("{\"runId\":\"r\",\"applicationId\":\"" + APP + "\"," + IdRunTest.from(APP,
                "application", "RECEIVED", "Application", "\"CreateApplication\",\"ReceiveApplication\"",
                "\"applicationId\":\"" + APP + "\"") + "}")
                .withResult(new StepResult("Preflight", StepResult.SUCCEEDED, 1, "credentials OK", "2026-10-12T10:00:10Z",
                        null))
                .withResult(new StepResult("StartFromId", StepResult.SUCCEEDED, 1, "application RECEIVED: the"
                        + " application stage", "2026-10-12T10:00:10Z", null));
    }

    private static StepResult step(String name, String status, String message) {
        return new StepResult(name, status, 1, message, "2026-10-12T10:00:20Z", null).withId(APP);
    }

    private static String render(RunState state, Map<String, Object> input, boolean afterError) throws IOException {
        return pdfText(PdfReport.render(RunReport.from(state, meta(input), afterError))).replace('\n', ' ');
    }

    @Test
    void aMerchantIndexThatIsNoNumberIsNoSeller() {
        assertEquals(Optional.of(2), RunReport.seller("2"));
        assertEquals(Optional.empty(), RunReport.seller(null));
        assertEquals(Optional.empty(), RunReport.seller("abc"), "a console start can give anything: the report is still built");
    }

    @Test
    void aPassedRunShowsItsStageWhatRanTheChangesWhatIsOpenAndWhatIsNext() throws IOException {
        RunState state = received().withResult(step("ApproveApplication", StepResult.SUCCEEDED, "APPROVED"))
                .withResult(step("ConfirmApplication", StepResult.SUCCEEDED, "CONFIRMED"));

        String text = render(state, new LinkedHashMap<>(Map.of("id", APP)), false);

        inOrder(text, "PASSED", "2 of 2 steps passed  ·  stage Application (2 done by you)",
                "The run of the application stage from your application (RECEIVED) passed. Nothing was cleaned up",
                "Your starting point", "Your application " + APP + ", which LPG read as RECEIVED.",
                "It goes on in the application stage, whose first 2 steps your resource had done.", "What ran",
                "Check credentials and access", "Read your id", "Application", "Create application DONE BY YOU",
                "Receive application DONE BY YOU", "Approve application PASSED", "Confirm application PASSED",
                "Not part of this run: Offer, Account lock, Credit approval, Loan, Repayments, Reporting.",
                "Changes to your resources", "your application will go RECEIVED -> CONFIRMED", "Open now",
                "Application", APP, "CONFIRMED", "yours", "Next", "./uat.sh run " + APP, "Clean up",
                "This run cleaned nothing up", "./uat.sh cleanup id-1", "Appendix A");
        assertFalse(text.contains("What to do next"), text);
        assertFalse(text.contains("Appendix B"), text);
        assertTrue(text.contains("seller not managed by this tool"), text);
    }

    @Test
    void aFailedStepNamesItsStageAndTheRestDidNotRun() throws IOException {
        RunState state = received().withResult(step("ApproveApplication", StepResult.FAILED,
                "LPGNonTransientServiceException status=500 message=down")).withFailed();

        String text = render(state, Map.of("id", APP, "merchantIndex", 2), true);

        inOrder(text, "FAILED", "0 of 2 steps passed  ·  stage Application (2 done by you)",
                "failed at \"Approve application\". Nothing was cleaned up", "What to do next", "Amazon side",
                "Confirm application NOT RUN", "Open now", "RECEIVED", "Next",
                "Nothing goes on from this run: see What to do next at the top.");
        assertFalse(text.contains("Cleanup needed"), "an id run cleans up on purpose never: " + text);
        RunState made = IdRunTest.state("{\"runId\":\"r\",\"offerId\":\"o\",\"applicationId\":\"" + APP + "\","
                + IdRunTest.from("o", "offer", "INQUIRED", "Application", "", "\"offerId\":\"o\"") + "}")
                .withResult(step("CreateApplication", StepResult.SUCCEEDED, "CREATED"))
                .withResult(step("ReceiveApplication", StepResult.FAILED, "LPGNonTransientServiceException status=500"))
                .withFailed();
        String created = render(made, Map.of("id", "o"), true);
        assertFalse(created.contains("Cleanup needed"), "what it made is in Open now, not a card: " + created);
        assertTrue(created.contains("made by this run"), created);
        assertTrue(text.contains("seller #2"), text);
    }

    @Test
    void aRefusalSaysNothingRanAndWhatToGiveInstead() throws IOException {
        RunState state = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "Refused: your application is CLOSED:"
                        + " it has a credit approval; give its credit approval id", "2026-10-12T10:00:10Z", null))
                .withFailed();

        String text = render(state, Map.of("id", APP), true);

        inOrder(text, "FAILED", "Nothing ran: no stage started", "Nothing ran: your id can't start a run"
                + " as it is (see below), and nothing was changed.", "Your data", "That id can't start a run",
                "How to fix Your application is CLOSED: it has a credit approval; give its credit approval id.",
                "Changes to your resources", "None: nothing ran.", "Open now",
                "Nothing: the run made nothing and changed nothing of yours.", "Clean up", "Nothing to clean up.");
    }

    @Test
    void aPreflightFailureSaysItNeverReadTheId() throws IOException {
        RunState state = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}")
                .withResult(new StepResult("Preflight", StepResult.FAILED, 1, "Preflight failed: credentials",
                        "2026-10-12T10:00:10Z", null)).withFailed();

        assertTrue(render(state, Map.of("id", APP), true).contains("The run failed at \"Check credentials and"
                + " access\", before it read your id: nothing was changed."));
        RunState none = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}");
        assertTrue(render(none, Map.of("id", APP), false).contains("Nothing ran."));
    }

    /** Only a refusal is the id's: an LPG error on the read is the run's, and the id is shown only in LPG's form. */
    @Test
    void aReadThatFailedIsNoRefusalAndAnIdNotInLpgsFormIsNotShown() throws IOException {
        RunState failed = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "LPGNonTransientServiceException"
                        + " status=500 message=Internal", "2026-10-12T10:00:10Z", null)).withFailed();
        RunState odd = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"AKIA-pasted\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "Refused: that is not an LPG id",
                        "2026-10-12T10:00:10Z", null)).withFailed();

        String text = render(failed, Map.of("id", APP), true);
        String oddText = render(odd, Map.of("id", "AKIA-pasted"), true);

        assertTrue(text.contains("The run failed at \"Read your id\", before it picked a stage: nothing was changed."),
                text);
        assertFalse(text.contains("your id can't start a run"), text);
        assertTrue(oddText.contains("Your id (not shown), which the run refused or did not get as far as reading."),
                oddText);
        assertFalse(oddText.contains("AKIA-pasted"), oddText);
    }

    @Test
    void aStoppedIdRunSaysSoAndAFailedBoxIsShown() throws IOException {
        RunState stopped = received().withResult(step("ApproveApplication", StepResult.SUCCEEDED, "APPROVED"))
                .withResult(new StepResult("Application", StepResult.FAILED, 1, "execution ABORTED",
                        "2026-10-12T10:00:30Z", null)).withFailed();

        RunReport report = RunReport.from(stopped, meta(Map.of("id", APP)), true);
        String text = pdfText(PdfReport.render(report)).replace('\n', ' ');

        assertTrue(text.contains("not run (the run was stopped)"), text);
        assertTrue(text.contains("Execution stopped"), "the stop's row: " + text);
        Problems.Problem card = Problems.of(report).get(0);
        assertEquals(FailureCategory.CLEANUP_NEEDED, card.tag());
        assertTrue(card.howToFix().startsWith("A run from an id cleans nothing up"), card.howToFix());
        assertEquals("./uat.sh cleanup id-1", card.command());
        assertEquals(List.of(), RunReport.from(stopped, meta(Map.of("id", APP)), true).json().get("coverage"),
                "no onboarding check list for a run from an id");
    }

    @Test
    void anOfferRunFromNothingSaysItMadeANewOfferAndThatCleanupCannotCloseIt() throws IOException {
        RunState offer = IdRunTest.state("{\"runId\":\"r\",\"offerId\":\"o\"," + IdRunTest.from(null, "nothing", "",
                "Offer", "", "") + "}").withResult(new StepResult("CreateOffer", StepResult.SUCCEEDED, 1, "OPEN",
                "2026-10-12T10:00:20Z", null).withId("o")).withResult(new StepResult("InquireOffer",
                StepResult.SUCCEEDED, 1, "INQUIRED", "2026-10-12T10:00:21Z", null).withId("o"));

        String text = render(offer, Map.of("merchantIndex", 0), false);

        inOrder(text, "No id: the run made a new offer, on seller #0.", "None: the run started from nothing of yours.",
                "Open now", "Offer", "o", "Next", "./uat.sh run o merchantIndex=0", "Clean up",
                "Nothing cleanup can close: the offer ends when it expires, and a new run can still make its own offer"
                        + " (if LPG refuses it for your product, use another seller until this one reads ended).");
    }

    @Test
    void aRunOfferThatFailsAtCreateOfferReportsTheTermsItSentAndThatAnOfferMayExist() throws IOException {
        // StartFromId keeps the run's terms for a run from nothing; CreateOffer then got no answer.
        RunState failed = IdRunTest.state("{\"runId\":\"r\"," + IdRunTest.from(null, "nothing", "", "Offer", "", "")
                + "}").withTerms(ChosenTerms.given(RunParameters.from(Map.of("amount", "12000"))))
                .withResult(new StepResult("CreateOffer", StepResult.FAILED, 1, "outcome unknown after a retry"
                        + " (LPGNonTransientServiceException status=503)"
                        + CreateOffer.MAY_EXIST, "2026-10-12T10:00:20Z", null)).withFailed();

        RunReport report = RunReport.from(failed, meta(Map.of("merchantIndex", 0)), true);

        assertTrue(report.json().get("terms").toString().contains("amount 12000 (run option)"),
                report.json().get("terms").toString());
        inOrder(render(failed, Map.of("merchantIndex", 0), true), "Terms", "amount 12000 (run option)", "Open now",
                "Offer", "(id not recorded)", "may exist");
    }

    @Test
    void aCreateWithNoAnswerInAnIdRunIsSaidMaybeOpen() {
        RunState lost = IdRunTest.state("{\"runId\":\"r\",\"creditApprovalId\":\"" + IdRunTest.CA + "\","
                + IdRunTest.from(IdRunTest.CA, "credit approval", "ACTIVE", "Loan", "", "\"creditApprovalId\":\""
                + IdRunTest.CA + "\"") + "}").withResult(new StepResult("CreateLoan", StepResult.FAILED, 1,
                "IOException (cause SocketTimeoutException)", "2026-10-12T10:00:20Z", null)).withFailed();

        Problems.Problem card = Problems.of(RunReport.from(lost, meta(Map.of("id", IdRunTest.CA)), true)).get(0);

        assertEquals(List.of("Loan (id not recorded)"), card.mayBeOpen());
    }

    /** A 404 on a schedule the run just uploaded is classed as Amazon's side (LPG may not show it yet). */
    @Test
    void aFourOhFourOnTheScheduleARepaymentsRunMadeIsAmazons() {
        String loan = IdRunTest.LOAN;
        RunState run = IdRunTest.state("{\"runId\":\"r\",\"loanId\":\"" + loan + "\"," + IdRunTest.from(loan, "loan",
                "ACTIVE", "Repayments", "", "\"loanId\":\"" + loan + "\"") + "}")
                .withResult(new StepResult("CreateRepaymentSchedule", StepResult.SUCCEEDED, 1, "CREATED",
                        "2026-10-12T10:00:20Z", null).withId("s-1"))
                .withResult(new StepResult("PayInstallment", StepResult.FAILED, 1, "LPGInvalidRequestException"
                        + " status=404 message=Resource is not found", "2026-10-12T10:00:21Z", null)).withFailed();

        Problems.Problem card = Problems.of(RunReport.from(run, meta(Map.of("id", loan)), true)).get(0);

        assertEquals(FailureCategory.AMAZON_SIDE, card.tag());
    }

    /** report.json shows an id, and a plan's stage, only in their known form: a value pasted there could be a key. */
    @Test
    void reportJsonShowsTheIdAndStageOnlyInTheirForm() {
        RunState odd = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"AKIA-pasted\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "Refused: that is not an LPG id",
                        "2026-10-12T10:00:10Z", null)).withFailed();

        Map<String, Object> json = RunReport.from(odd, meta(Map.of("id", "AKIA-pasted")), true).json();

        assertFalse(json.toString().contains("AKIA-pasted"), json.toString());
        assertEquals("Application", RunReport.shownInput(Map.of("expectStage", "Application")).get("expectStage"));
        assertEquals("(not shown)", RunReport.shownInput(Map.of("expectStage", "<x>")).get("expectStage"));
    }

    /** A 404 "not found in" on an id the partner gave is their data, and the title does not say the run made it. */
    @Test
    void aNotFoundOnAGivenIdIsNotCalledTheRunsOwn() {
        RunState run = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "LPGInvalidRequestException status=404"
                        + " message=Requested resource was not found in x", "2026-10-12T10:00:10Z", null)).withFailed();

        Problems.Problem card = Problems.of(RunReport.from(run, meta(Map.of("id", APP)), true)).get(0);

        assertEquals(FailureCategory.PARTNER_DATA, card.tag());
        assertFalse(card.title().contains("just created"), card.title());
    }

    @Test
    void aRunStoppedBeforeItMadeAnythingIsNoCleanupAndARepaymentsRunShowsItsSchedule() throws IOException {
        RunState stopped = IdRunTest.state("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + APP + "\"}}")
                .withResult(new StepResult("StartFromId", StepResult.FAILED, 1, "execution ABORTED",
                        "2026-10-12T10:00:10Z", null)).withFailed();

        Problems.Problem card = Problems.of(RunReport.from(stopped, meta(Map.of("id", APP)), true)).get(0);

        assertEquals(FailureCategory.UNCLASSIFIED, card.tag(), "nothing to clean up");
        String loan = IdRunTest.LOAN;
        RunState repaid = IdRunTest.state("{\"runId\":\"r\",\"loanId\":\"" + loan + "\"," + IdRunTest.from(loan, "loan",
                "ACTIVE", "Repayments", "", "\"loanId\":\"" + loan + "\"") + "}")
                .withResult(new StepResult("CreateRepaymentSchedule", StepResult.SUCCEEDED, 1, "CREATED",
                        "2026-10-12T10:00:20Z", null).withId("s-1"))
                .withResult(new StepResult("VerifyRepaymentSchedule", StepResult.SUCCEEDED, 1,
                        "1 PAID 3433.3/3433.3 due 2026-12-02; 2 UNPAID 0/3433.34", "2026-10-12T10:00:21Z", null));
        assertEquals(2, RunReport.from(repaid, meta(Map.of("id", loan, "repayments", true)), false).repayments()
                .size());
        assertTrue(render(repaid, Map.of("id", loan, "repayments", true), false).contains("Repayment schedule (as read"
                + " back from LPG)"), "the schedule as read back");
    }
}
