/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.report.PdfText.pdfText;
import static com.amazon.lending.uat.report.RunReportTest.META;
import static com.amazon.lending.uat.report.RunReportTest.failed;
import static com.amazon.lending.uat.report.RunReportTest.green;
import static com.amazon.lending.uat.report.RunReportTest.meta;
import static com.amazon.lending.uat.report.RunReportTest.ok;
import static com.amazon.lending.uat.report.RunReportTest.skipped;
import static com.amazon.lending.uat.report.RunReportTest.state;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class PdfReportTest {
    private static final String LOCK_500 = "LPGNonTransientServiceException status=500 requestId=req-1"
            + " message=Conflict on resource version";

    /** scenario=all with lock and repayments: every section, several pages. */
    static RunState all() {
        return state(ok("Preflight", "credentials OK"), ok("StartHappy", "scenario happy"),
                ok("CreateOffer", "OPEN").withId("offer-1"), ok("InquireOffer", "INQUIRED offer-1").withId("offer-1"),
                ok("CreateApplication", "CREATED").withId("app-1"), ok("ReceiveApplication", "RECEIVED"),
                ok("ApproveApplication", "APPROVED"), ok("LockAccountAndConfirm", "CONFIRMED").withId("lock-1"),
                ok("ConfirmAccountLock", "LOCKED"), ok("CreateCreditApproval", "ACTIVE").withId("ca-1"),
                ok("CreateLoan", "ACTIVE").withId("loan-1"), ok("CreateRepaymentSchedule", "CREATED").withId("rs-1"),
                ok("PayInstallment", "installment 1 PAID"),
                ok("VerifyRepaymentSchedule", "1 PAID 3433.3/3433.3 due 2026-12-02; 2 UNPAID 0/3433.34"),
                skipped("GetRepaymentDetail", "none (404)"), ok("ReportLoanData", "REPORTED"),
                ok("Cleanup.closeLoan", "ACTIVE -> CLOSED").withId("loan-1"),
                ok("Cleanup.closeCreditApproval", "ACTIVE -> CLOSED").withId("ca-1"),
                skipped("Cleanup.unlockAccount", "account lock released (not found)").withId("lock-1"),
                ok("Cleanup.verifyLoan", "loan=CLOSED").withId("loan-1"),
                ok("Cleanup.verifyCreditApproval", "creditApproval=CLOSED").withId("ca-1"),
                ok("Cleanup.verifyApplication", "application=CLOSED").withId("app-1"),
                ok("Cleanup.verifyAccountLock", "accountLock=released (not found)").withId("lock-1"),
                ok("Cleanup", "clean"), ok("StartReject", "scenario reject"),
                ok("CreateOffer", "OPEN").withId("offer-2"), ok("RejectApplication", "REJECTED"),
                ok("VerifyRejected", "offer expired"), ok("Cleanup.readApplication", "REJECTED"),
                skipped("Cleanup.abandonApplication", "application already REJECTED"),
                ok("Cleanup.verifyApplication", "application=REJECTED"), ok("Cleanup", "clean"),
                ok("StartAbandon", "scenario abandon"), ok("CreateOffer", "OPEN").withId("offer-3"),
                ok("AbandonApplication", "ABANDONED"), ok("VerifyAbandoned", "offer expired"),
                ok("Cleanup.verifyApplication", "application=ABANDONED"), ok("Cleanup", "clean"));
    }

    private static Map<String, Object> input(Object... keyValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    private static String render(RunState state, ReportMeta meta, boolean afterError) throws IOException {
        return pdfText(PdfReport.render(RunReport.from(state, meta, afterError))).replace('\n', ' ');
    }

    /** The text in reading order, so a block drawn out of place shows up out of order. */
    private static String sorted(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc).replace('\n', ' ');
        }
    }

    private static void inOrder(String text, String... parts) {
        int at = -1;
        for (String next : parts) {
            int found = text.indexOf(next, at + 1);
            assertTrue(found > at, next + " out of order in:\n" + text);
            at = found;
        }
    }

    @Test
    void aFullPassingRunHasEverySectionInOrderOverSeveralPages() throws IOException {
        RunReport report = RunReport.from(all(), new ReportMeta(META.product(), RunReportTest.execution("run-1",
                false, META.execution().start(), META.execution().end(), RunReportTest.ARN, input("merchantIndex",
                0, "scenario", "all", "accountLockRequired", true, "includeRepayments", true)), META.build()));
        byte[] pdf = PdfReport.render(report);
        String text = sorted(pdf);

        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertTrue(doc.getNumberOfPages() >= 3, "pages: " + doc.getNumberOfPages());
        }
        // The band says "LPG connection test" and the environment; stages carry the console's names (Preflight,
        // Clean up); the proves box and Appendix B follow; there is no colour legend.
        inOrder(text, "PASSED", "20 of 21 planned steps passed (1 skipped)  ·  3 of 3 scenarios", "Took 40.0 s",
                "LPG connection test", "Test environment (NA_TEST), not production",
                "Partner", "YOUR_PARTNER_CODE", "All 3 scenarios passed", "Scenarios", "Happy path",
                "14 of 15 (1 skipped)", "Clean", "Options: account lock ON", "repayments ON", "seller #0",
                "scenario all", "1   Happy path", "Preflight", "Check credentials and", "Offer",
                "Account lock", "Repayments", "Read Amazon-collected", "SKIPPED", "Clean up",
                "Repayment schedule (as read back from LPG)", "2026-12-02", "3433.30 USD", "not recorded",
                "Happy path: clean up", "Credit approval", "Account lock", "Unlock (skipped)",
                "released (not found)", "2   Reject", "Reject application", "Reject: clean up", "Read",
                "Abandon (skipped)", "3   Abandon", "Abandon: clean up", "none needed",
                "What this run proves", "This run proves, on the test endpoint (NA_TEST)",
                "Request signing with your keys",
                "Appendix A: run details", "Execution ARN", "123456789012, us-west-2", "accountLockRequired = true",
                "lending.example.com", "20261021", "report.json schemaVersion 3", "no credentials",
                "Appendix B: onboarding check list", "This run");
        assertFalse(text.contains("Template case"), text);
        assertFalse(text.contains("does not prove") || text.contains("do these yourself"), text);
        assertTrue(text.contains("(continued)"), "a table runs onto the next page: " + text);
        assertTrue(text.contains("Test environment only, not production"), text);
        assertTrue(text.contains("Page 1 of "), text);
        assertFalse(text.contains("StartHappy"), text);
        assertFalse(text.contains("What to do next"), "a pass has nothing to do: " + text);
        assertFalse(text.contains("NOT RUN"), "a pass has no step that did not run: " + text);
    }

    @Test
    void theTermsLineNamesEachValuesSourceOrSaysNoneWereChosen() throws IOException {
        RunState state = state(ok("StartHappy", "scenario happy"), ok("CreateOffer", "OPEN"));
        ChosenTerms terms = ChosenTerms.given(RunParameters.from(Map.of("amount", 5000, "uatConfig", Map.of("apr",
                "0.09"))));

        assertTrue(render(state.withTerms(terms), meta("run-t", false, null, input()), false).contains("Terms: amount"
                + " 5000 (run option) · apr 0.09 (uat.config) · term 12 (default) · termUnit MONTH (default) ·"
                + " processingFee 0 (default)"));
        assertTrue(render(state, meta("run-t", false, null, input("amount", 7000)), false).contains("Terms: amount 7000"
                + " (run option)"), "a test that ended before its offer recorded them: its own");
        RunState.Ids none = new RunState.Ids(null, null, null, null, null, null);
        RunState refused = new RunState("r", none, new RunState.Flags(null, null, null), state(ok("StartFromId", "x"))
                .results(), new RunState.FromId("i", "offer", "OPEN", null, List.of(), none));
        assertTrue(render(refused, meta("id-t", false, null, input()), false).contains("Terms: none (this run sent"
                + " none)"));
        assertTrue(render(refused.withTerms(terms), meta("id-t", false, null, input()), false).contains("Terms:"
                + " amount 5000 (run option)"), "a run from an id shows them too");
    }

    @Test
    void aConfirmLpgDidOnApprovalIsNotTickedAsProved() throws IOException {
        String text = render(RunReportTest.confirmedByLpg(green()), META, false);
        String locked = render(RunReportTest.confirmedByLpg(state(ok("CreateApplication", "x"),
                ok("ReceiveApplication", "x"), ok("ApproveApplication", "x"), ok("LockAccountAndConfirm", "x"),
                ok("ConfirmAccountLock", "x"))), META, false);
        String byLpg = ": LPG confirmed the application on approval, so the run's confirm (or lock-and-confirm) call"
                + " was not made";

        assertTrue(text.contains("Application: create, receive, approve, confirm" + byLpg), text);
        assertTrue(text.contains("DONE BY LPG"), "Appendix B: " + text);
        assertTrue(locked.contains("Account lock: lock, confirm" + byLpg), "the lock LPG made: " + locked);
        assertFalse(render(green(), META, false).contains("DONE BY LPG"), "a confirm the run made is covered");
    }

    @Test
    void aForcedFailureSaysSoAndShowsItsCleanup() throws IOException {
        RunState state = state(ok("StartHappy", "scenario happy"), ok("CreateOffer", "OPEN"),
                failed("CreateLoan", "failAfterStep requested (ACTIVE)").withId("loan-1"),
                ok("Cleanup.closeLoan", "ACTIVE -> CLOSED"), ok("Cleanup.verifyLoan", "loan=CLOSED"),
                ok("Cleanup", "clean")).withFailed();

        String text = render(state, meta("run-2", false, null, input("failAfterStep", "CreateLoan")), true);

        assertTrue(text.contains("The run failed at \"Create loan\" in the happy path scenario, as its inputs asked."
                + " This failure was requested by failAfterStep; cleanup ended clean."), text);
        assertTrue(text.contains("This failure was requested by failAfterStep; cleanup ended clean."), text);
        assertFalse(text.contains("What to do next"), "no card for a failure the inputs asked for: " + text);
        assertTrue(text.contains("1 of 3 planned steps passed  ·  0 of 1 scenarios"), "not run counts as not passed: "
                + text);
        assertTrue(text.contains("account lock off"), text);
        assertFalse(text.contains("See \"What to do next\" at the top."), "there are no cards: " + text);
        assertTrue(text.contains("loan-1"), text);
        assertTrue(text.contains("Failed in this run: Loan: create"), text);
        assertTrue(text.contains("Report loan data NOT RUN - not run (earlier step failed)"), text);
    }

    @Test
    void anLpgErrorIsSplitIntoItsPartsWithTheHint() throws IOException {
        RunState state = state(ok("StartHappy", "scenario happy"), ok("ApproveApplication", "APPROVED"),
                failed("LockAccountAndConfirm", LOCK_500), ok("Cleanup.abandonApplication", "APPROVED -> ABANDONED"),
                failed("Cleanup.verifyApplication", "application=APPROVED still open"), failed("Cleanup",
                        "application still open"))
                .withFailed().withCleanupFailed(true);

        String text = render(state, meta("run-1", false, null, input("accountLockRequired", false)), true);

        assertTrue(text.contains("account lock ON"), "the lock step ran: " + text);
        inOrder(text, "What to do next", "Cleanup needed", "Some test resources are still open on seller #0",
                "./uat.sh cleanup run-1", "Still open Application (APPROVED)", "Amazon side",
                "The test endpoint had a server error", "Do the cleanup above first.",
                "Error Conflict on resource version · HTTP 500 · request id req-1",
                "Step Lock account, confirm application", "Time 12 Oct 2026, 10:00:20 UTC");
        assertFalse(text.contains("Error application=APPROVED"), "a check's reading is in the list: " + text);
        assertFalse(text.contains("The service returned a server error"), "a retry-only hint is not repeated: "
                + text);
        assertTrue(text.contains("LPG error 500: Conflict on resource version (request id req-1)"), text);
        assertTrue(text.contains("cleanup also failed, so something may still be open"), text);
        assertTrue(text.contains("Left open or not verified: Application (APPROVED). Run ./uat.sh cleanup run-1"),
                text);
    }

    @Test
    void anLpgErrorWithoutAMessageOrRequestIdStillShows() throws IOException {
        RunState state = state(ok("StartHappy", "x"), failed("CreateOffer", "LPGForbiddenException status=403"))
                .withFailed();

        String text = render(state, META, true);

        assertTrue(text.contains("Error LPGForbiddenException · HTTP 403 Step Create offer"), text);
        assertFalse(text.contains("request id"), text);
        assertTrue(text.contains("Your setup LPG did not accept your credentials, keys or API key"), text);
        assertTrue(text.contains("LPG error 403: LPGForbiddenException"), text);
        assertTrue(text.contains("it created nothing, so nothing needs cleaning up"), text);
        assertTrue(text.contains("Did not run"), text);
        assertFalse(text.contains("Cleanup needed"), "nothing was created or stopped mid-call: " + text);
        assertTrue(text.contains("Close and check what the run created DID NOT RUN - nothing was created, so nothing"
                + " to close"), text);
        assertTrue(text.contains("Cleanup did not run: nothing was created, so nothing to close."), text);
        assertFalse(text.contains("./uat.sh cleanup"), "the report agrees with its cards: " + text);
    }

    @Test
    void aStoppedRunSaysCleanupDidNotRun() throws IOException {
        RunState state = state(ok("StartHappy", "x"), ok("CreateCreditApproval", "ACTIVE").withId("ca-1"),
                new StepResult("CreateCreditApproval", StepResult.FAILED, 0, "execution ABORTED", null, null));

        String text = render(state, META, true);

        assertTrue(text.contains("The run was stopped (ABORTED) during \"Create credit approval\" in the happy path"
                + " scenario, before cleanup ran"), text);
        assertTrue(text.contains("Why The run was stopped (ABORTED) during \"Create credit approval\", before its"
                + " cleanup ran. May be open Credit approval ca-1"), text);
        assertTrue(text.contains("Execution stopped (Create credit approval)"), text);
        assertTrue(text.contains("Create loan NOT RUN - not run (the run was stopped)"), text);
        assertFalse(text.contains("Wait for the loan"), "a wait never gets a not-run row: " + text);
        String waiting = render(state(ok("StartReject", "x"), ok("CreateOffer", "OPEN"), new StepResult(
                "CreateApplication", StepResult.FAILED, 0, "execution TIMED_OUT", null, null),
                new StepResult("WaitAfterLoan", StepResult.FAILED, 0, "execution ABORTED", null, null)),
                meta("r", false, "reject", null), true);
        assertTrue(waiting.contains("during \"Create application\" in the reject scenario"), waiting);
        assertTrue(text.contains("then stopped"), text);
        assertFalse(text.contains("Time 12"), "a stopped row without a time shows none: " + text);
    }

    @Test
    void otherHeadlinesCleanupFailedAndUnknownOutcomes() throws IOException {
        RunState noFailedStep = state(ok("StartHappy", "x"), new StepResult("CreateOffer", "SUCCEEDED", 1, null),
                failed("Cleanup.verifyApplication", "application still APPROVED"),
                failed("Cleanup.closeLoan", "LPGForbiddenException status=403 message=Resource LOAN is in invalid"
                        + " ACTIVE state"), new StepResult("Cleanup", StepResult.FAILED, 61_000, "loan still open"))
                .withCleanupFailed(true);

        String cleanupFailed = render(noFailedStep, META, false);
        String unknown = render(state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN")), META, true);
        String reject = render(state(ok("StartReject", "x"), ok("RejectApplication", "REJECTED"),
                ok("Cleanup", "clean")), meta("r", false, "reject", null), false);

        assertTrue(cleanupFailed.contains("The steps passed, but cleanup failed: something may still be open"),
                cleanupFailed);
        assertTrue(cleanupFailed.contains("FAILED: loan still open  ·  took 1 min 1 s"), cleanupFailed);
        assertTrue(cleanupFailed.contains("Loan Close (FAILED)"), cleanupFailed);
        assertTrue(cleanupFailed.contains("not checked"), cleanupFailed);
        assertTrue(cleanupFailed.contains("application still APPROVED"), cleanupFailed);
        assertTrue(cleanupFailed.contains("retry ./uat.sh cleanup run-1 later"), cleanupFailed);
        assertTrue(unknown.contains("The run did not pass (see below)."), unknown);
        assertTrue(unknown.contains("Why Cleanup did not run for the happy path scenario."), unknown);
        assertTrue(unknown.contains("Cleanup did not run, so what this scenario created may still be open"), unknown);
        assertTrue(reject.contains("The reject scenario passed, and cleanup closed and checked everything"), reject);
        assertTrue(reject.contains("Nothing to clean up: the scenario created nothing that stays open."), reject);
        assertTrue(reject.contains("scenario reject"), "the run's scenario, not the default: " + reject);
    }

    @Test
    void scenariosThatDidNotRunAndFailedStartsAreShown() throws IOException {
        RunState state = state(ok("Preflight", "ok"), ok("StartHappy", "x"), ok("CreateOffer", "OPEN"),
                ok("Cleanup", "clean"), failed("StartReject", "the previous scenario failed or did not clean up"),
                ok("MysteryStep", "?")).withFailed();

        String text = render(state, meta("r", false, "all", null), true);

        assertTrue(text.contains("NOT RUN"), text);
        assertTrue(text.contains("Not run: the run ended before this scenario started."), text);
        assertTrue(text.contains("Start scenario"), text);
        assertTrue(text.contains("Other"), text);
        assertTrue(text.contains("MysteryStep"), text);
    }

    @Test
    void aCleanupOnlyReportListsTheIdsItWasGiven() throws IOException {
        RunState clean = state(ok("Cleanup.closeCreditApproval", "ACTIVE -> CLOSED").withId("ca-1"),
                ok("Cleanup.verifyCreditApproval", "creditApproval=CLOSED").withId("ca-1"),
                ok("Cleanup.closeLoan", "loan already CLOSED"), ok("CleanupOnly", "clean"));
        RunState stuck = state(failed("Cleanup.closeLoan", "LPGForbiddenException status=403 message=Resource LOAN is"
                + " in invalid ACTIVE state").withId("loan-1"), failed("Cleanup.verifyLoan", "loan=ACTIVE"
                + " still open").withId("loan-1"), failed("CleanupOnly", "loan still open")).withCleanupFailed(true);
        ReportMeta meta = meta("cleanup-1", true, null, input("mode", "cleanup", "loanId", "loan-1"));

        String text = render(clean, meta, false);
        String failedText = render(stuck, meta, false);

        assertTrue(text.contains("LPG connection test: cleanup"), text);
        assertTrue(text.contains("Cleanup closed and checked everything it was given."), text);
        assertTrue(text.contains("ca-1"), text);
        assertFalse(text.contains("Scenarios"), text);
        assertFalse(text.contains("What this run proves"), text);
        assertFalse(text.contains("Appendix B"), text);
        assertTrue(failedText.contains("Cleanup failed: something may still be open (see below)."), failedText);
        assertEquals(2, failedText.split("Cleanup needed", -1).length, "one card for the close and its"
                + " check: " + failedText);
        assertTrue(failedText.contains("Still open Loan loan-1 (ACTIVE) Error Resource LOAN is in invalid ACTIVE state"
                + " · HTTP 403 Step Close loan Resource id loan-1"), failedText);
        assertTrue(failedText.contains("0 of 1 resources closed"), failedText);
        assertFalse(failedText.contains("closed and checked"), "nothing closed is nothing checked: " + failedText);
        RunState unfinished = state(ok("Cleanup.closeCreditApproval", "ACTIVE -> CLOSED").withId("ca-1"));
        assertTrue(render(unfinished, meta, false).contains("Cleanup did not finish"), "no count for a cleanup that"
                + " never reached its end: what it was given may still be open");
        assertTrue(text.contains("2 of 2 resources closed, 1 checked"), "the loan was found CLOSED, not checked: "
                + text);
        assertTrue(failedText.contains("./uat.sh cleanup cleanup-1"), failedText);
        assertFalse(failedText.contains("Scenario "), failedText);
    }

    @Test
    void longIdsWrapInsideTheirCellsAndNothingOverflowsThePage() throws IOException {
        String longId = "token.lending.loan.us." + "x".repeat(120);
        // A resource is named by its check's id, so the long id is the loan's throughout.
        RunState state = state(ok("StartHappy", "x"), ok("CreateLoan", "ACTIVE").withId(longId),
                failed("Cleanup.closeLoan", "LPGNonTransientServiceException status=500 message=" + "y".repeat(700))
                        .withId(longId), failed("Cleanup", "1 cleanup action(s) failed")).withCleanupFailed(true);
        float[] right = {0};
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<TextPosition> positions) throws IOException {
                for (TextPosition p : positions) {
                    right[0] = Math.max(right[0], p.getXDirAdj() + p.getWidthDirAdj());
                }
                super.writeString(text, positions);
            }
        };

        try (PDDocument doc = Loader.loadPDF(PdfReport.render(RunReport.from(state, META)))) {
            String text = stripper.getText(doc);
            // The id wraps after its last dot that fits, in the card and the cleanup table.
            assertTrue(text.contains("token.lending.loan.us.") && text.contains("x".repeat(40)), text);
            assertTrue(text.contains("yyy..."), "a long value is cut: " + text);
        }
        assertTrue(right[0] <= PdfCanvas.LEFT + PdfCanvas.WIDTH + 0.5f, "text ends at x=" + right[0]);
    }

    @Test
    void helpersFormatValuesForReaders() throws IOException {
        assertEquals("0.4 s", PdfReport.duration(400));
        assertEquals("1 min 16 s", PdfReport.duration(76_000));
        assertEquals("3433.30", PdfReport.money("3433.3"));
        assertEquals("?", PdfReport.money("?"));
        assertEquals("PASSED", PdfReport.statusWord(StepResult.SUCCEEDED));
        assertEquals("SKIPPED", PdfReport.statusWord(StepResult.SKIPPED));
        assertEquals("cleanup", PdfReport.scenarioLabel(""));
        assertEquals("custom", PdfReport.scenarioLabel("custom"));
        assertEquals("plain text", PdfReport.compact("plain text"));
        assertEquals(List.of(PdfReport.GREEN, PdfReport.GREEN, PdfReport.RED, PdfReport.RED),
                List.of(RunReport.PASSED, RunReport.CLEAN, RunReport.FAILED, RunReport.CLEANUP_FAILED).stream()
                        .map(PdfReport::verdictColour).toList());
        assertEquals(List.of(PdfReport.GREEN, PdfReport.GREY, PdfReport.RED), List.of(StepResult.SUCCEEDED,
                StepResult.SKIPPED, StepResult.FAILED).stream().map(PdfReport::statusColour).toList());
    }

    @Test
    void canvasWrapsByMeasuredWidthAndKeepsOnlyPrintableText() throws IOException {
        String longMessage = "LPGNonTransientServiceException status=500 message=" + "x".repeat(150) + " → done";
        List<String> lines = PdfCanvas.wrap(longMessage, PdfCanvas.REGULAR, 9, 200);

        assertTrue(lines.size() >= 3, lines.toString());
        for (String line : lines) {
            assertTrue(PdfCanvas.width(line, PdfCanvas.REGULAR, 9) <= 200, line);
        }
        assertEquals("a ? b", PdfCanvas.printable("a → b"));
        assertEquals("", PdfCanvas.printable(null));
        assertEquals("? ?~ ·", PdfCanvas.printable((char) 0x1F + " " + (char) 0x7F + "~\t·"));
        assertEquals(List.of(""), PdfCanvas.wrap("", PdfCanvas.REGULAR, 9, 20));
        assertEquals(List.of("token.lending.", "loan.us.abc"), PdfCanvas.wrap("token.lending.loan.us.abc",
                PdfCanvas.REGULAR, 9, 60));
        assertEquals(List.of("WWW", "WWW"), PdfCanvas.wrap("WWWWWW", PdfCanvas.REGULAR, 9, 26));
        assertEquals(List.of("WWW"), PdfCanvas.wrap("WWW ", PdfCanvas.REGULAR, 9, 26));
        assertEquals(List.of("W", "W"), PdfCanvas.wrap("WW", PdfCanvas.REGULAR, 9, 1));
    }

    @Test
    void aTableEndingInAGroupHeadingStillDraws() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PdfCanvas canvas = new PdfCanvas(doc);
            float before = canvas.y();
            canvas.table(List.of(new PdfCanvas.Column("A", 100)), List.of(PdfCanvas.Row.heading("last")));
            canvas.finish((c, page, pages) -> { });
            assertTrue(canvas.y() < before);
            assertTrue(pdfText(save(doc)).contains("last"));
        }
    }

    @Test
    void aGroupHeadingAtThePageEndMovesWithItsRow() throws IOException {
        List<StepResult> rows = new ArrayList<>(List.of(ok("StartHappy", "x")));
        for (int i = 0; i < 70; i++) {
            rows.add(ok(i % 7 == 0 ? "CreateOffer" : "InquireOffer", "row " + i));
        }
        byte[] pdf = PdfReport.render(RunReport.from(state(rows.toArray(StepResult[]::new)), META));

        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertTrue(doc.getNumberOfPages() >= 3, "pages: " + doc.getNumberOfPages());
        }
    }

    @Test
    void everyPlannedStepHasAPlainName() {
        for (String step : StepPlan.stepNames()) {
            assertTrue(PdfReport.labelled(step) || ScenarioStart.scenarioOf(step).isPresent(), step);
        }
    }

    @Test
    void anOfferLeftOpenAndACleanupWithNoFailedActionEachGetABox() throws IOException {
        RunState offerOpen = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("offer-1"),
                failed("Cleanup.offer", "seller not reusable: run cleanupOnly again, or send Amazon Lending"
                        + " offerId=offer-1").withId("offer-1"), ok("Cleanup.verify", "nothing to verify"),
                failed("Cleanup", "offer still open")).withCleanupFailed(true);
        RunState noIds = state(failed("CleanupOnly", "no ids to clean")).withCleanupFailed(true);

        String offer = render(offerOpen, META, false);
        String empty = render(noIds, meta("c-1", true, null, null), false);

        assertTrue(offer.contains("Still open Offer offer-1 (unknown, it could not be read) Error seller not"
                + " reusable"), offer);
        assertTrue(offer.contains("Offer offer-1 Check (FAILED)"), "ids show in every cleanup table: " + offer);
        assertFalse(offer.contains("Don't reuse this seller: send Amazon Lending"), "said once, by the card: " + offer);
        assertTrue(offer.contains("If it still fails, don't reuse the seller until Amazon Lending has looked at it."),
                offer);
        assertEquals(2, offer.split("Cleanup needed", -1).length, "one card: " + offer);
        assertTrue(empty.contains("Error no ids to clean Step Close and check the ids given"), empty);
        assertTrue(empty.contains("Nothing to close"), empty);
        assertTrue(empty.contains("Cleanup failed before it acted on anything: see \"What to do next\"."), empty);
    }

    @Test
    void aCheckThatFailedWithAnErrorShowsItInWords() throws IOException {
        RunState state = state(ok("StartHappy", "x"), ok("Cleanup.closeLoan", "ACTIVE -> CLOSED"),
                failed("Cleanup.verifyLoan", "LPGNonTransientServiceException status=500 requestId=req-9 message=down"),
                failed("Cleanup", "1 check failed")).withCleanupFailed(true);

        String text = render(state, META, false);

        assertTrue(text.contains("LPG error 500: down (request id req-9)"), text);
    }

    @Test
    void anAwsErrorKeepsItsCodeAndRequestId() throws IOException {
        RunState state = state(ok("StartHappy", "x"), failed("Preflight",
                "StsException status=403 code=AccessDenied requestId=req-2")).withFailed();

        String text = render(state, META, true);

        assertTrue(text.contains("Your setup AWS denied your IAM user access"), text);
        assertTrue(text.contains("Error AccessDenied · HTTP 403 · request id req-2"), text);
        assertTrue(text.contains("Error 403: AccessDenied (request id req-2)"), text);
    }

    @Test
    void aLongRunNameIsCutToFit() throws IOException {
        String longName = "uat-20261103-101010-" + "n".repeat(80);
        RunReport report = RunReport.from(green(), new ReportMeta(META.product(), RunReportTest.execution(longName,
                false, null, null, null, null), META.build()));

        String text = pdfText(PdfReport.render(report));

        assertTrue(text.contains("uat-20261103-101010-nnn"), text);
        assertTrue(text.contains("n..."), text);
        assertEquals("abc", PdfCanvas.fit("abc", PdfCanvas.REGULAR, 9, 100));
        assertEquals("...", PdfCanvas.fit("WWWW", PdfCanvas.REGULAR, 9, 1));
    }

    @Test
    void noMarkDrawsNothing() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PdfCanvas canvas = new PdfCanvas(doc);
            canvas.mark(PdfCanvas.Mark.NONE, PdfReport.RED, 10, 10, 9);
            canvas.finish((c, page, pages) -> { });
            assertEquals("", pdfText(save(doc)).trim());
        }
    }

    @Test
    void theRunsTestIsInTheHeaderAndTheAppendixButNotOnACleanup() throws IOException {
        ReportMeta.Execution e = META.execution();
        String text = render(green(), new ReportMeta(META.product(), new ReportMeta.Execution(
                e.runName(), false, e.period(), e.arn(), e.input(), "account-lock-full"), META.build()), false);
        assertTrue(text.contains("LPG connection test  ·  test account-lock-full"), text);
        assertTrue(text.contains("Test account-lock-full (happy with the account lock"), "the facts: " + text);
        assertTrue(text.contains("Test account-lock-full"), text);

        String cleanup = render(green(), new ReportMeta(META.product(), new ReportMeta.Execution(
                e.runName(), true, e.period(), e.arn(), e.input(), "cleanup-only"), META.build()), false);
        assertTrue(cleanup.contains("LPG connection test: cleanup"), cleanup);
        assertFalse(cleanup.contains("cleanup  ·  test"), cleanup);
        assertTrue(cleanup.contains("Test cleanup-only"), cleanup);

        // No test known: no suffix in the band, and the appendix says so.
        String unknown = render(green(), META, false);
        assertTrue(unknown.contains("LPG connection test"), unknown);
        assertFalse(unknown.contains("·  test"), unknown);
        assertTrue(unknown.contains("Test not recorded"), unknown);
    }

    @Test
    void anAccountLockReportDescribesThatTestNotTheFullHappyPath() throws IOException {
        ReportMeta.Execution e = META.execution();
        RunState locked = state(ok("Preflight", "credentials OK"), ok("StartHappy", "scenario happy"),
                ok("CreateOffer", "OPEN"), ok("LockAccountAndConfirm", "LOCKED"), ok("ConfirmAccountLock", "LOCKED"),
                ok("Cleanup", "clean"));
        ReportMeta lock = new ReportMeta(META.product(), new ReportMeta.Execution(e.runName(), false, e.period(),
                e.arn(), e.input(), "account-lock"), META.build());
        String text = render(locked, lock, false);
        assertTrue(text.contains("The account-lock test passed, and cleanup closed and checked everything the run"
                + " created."), text);
        assertTrue(text.contains("The account-lock test: offer, application approved with an account lock"), text);
        assertFalse(text.contains("credit approval and loan"), text);
        // Its scenario is labelled after the test: the table, the section and its cleanup; report.json keeps happy.
        assertFalse(text.contains("Happy path"), text);
        assertTrue(text.contains("1   Account lock") && text.contains("Account lock: clean up"), text);
        assertEquals("happy", RunReport.from(locked, lock, false).scenarios().get(0).name());
        String failedText = render(state(ok("Preflight", "credentials OK"), ok("StartHappy", "scenario happy"),
                failed("ConfirmAccountLock", "no lock"), ok("Cleanup", "clean")), lock, true);
        assertTrue(failedText.contains("in the account-lock test; cleanup"), failedText);
        // Any other test, or none, keeps the happy path's words.
        String full = render(green(), new ReportMeta(META.product(), new ReportMeta.Execution(e.runName(), false,
                e.period(), e.arn(), e.input(), "account-lock-full"), META.build()), false);
        assertTrue(full.contains("credit approval and loan") && full.contains("The happy path scenario passed"), full);
        assertTrue(render(green(), META, false).contains("credit approval and loan"));
    }

    private static final String SERVER_500 = "LPGNonTransientServiceException status=500 requestId=req-5"
            + " message=Internal server error";

    /** A run where LPG answers 500 on CreateLoan and on the check of the credit approval cleanup closed. */
    private static RunState loan500() {
        return state(ok("Preflight", "credentials OK"), ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                ok("CreateApplication", "CREATED").withId("a-1"), ok("CreateCreditApproval", "ACTIVE").withId("ca-1"),
                failed("CreateLoan", SERVER_500),
                ok("Cleanup.closeCreditApproval", "ACTIVE -> CLOSED (retried: " + SERVER_500 + ", then " + SERVER_500
                        + "; GET shows it done)").withId("ca-1"),
                failed("Cleanup.verifyCreditApproval", SERVER_500.replace("req-5", "req-6")).withId("ca-1"),
                ok("Cleanup.verifyApplication", "application=CLOSED").withId("a-1"),
                failed("Cleanup", "1 cleanup action(s) failed")).withFailed().withCleanupFailed(true);
    }

    @Test
    void cardsPutTheSellersCleanupFirstAndSayWhoseMoveEachIs() throws IOException {
        RunReport report = RunReport.from(loan500(), meta("run-8", false, null, input("merchantIndex", 2)), true);

        List<Problems.Problem> cards = PdfReport.cards(report);
        String text = sorted(PdfReport.render(report));

        assertEquals(List.of(FailureCategory.CLEANUP_NEEDED, FailureCategory.AMAZON_SIDE), cards.stream().map(Problems.Problem::tag).toList());
        assertEquals("./uat.sh cleanup run-8", cards.get(0).command());
        assertTrue(cards.get(0).howToFix().contains("before you reuse this seller (seller #2)"),
                cards.get(0).howToFix());
        assertTrue(cards.get(1).howToFix().endsWith(" Do the cleanup above first."), cards.get(1).howToFix());
        assertEquals("", cards.get(1).command());
        inOrder(text, "CLEANUP FAILED", "What to do next", "Cleanup needed",
                "Some test resources may still be open on seller #2", "How to fix", "./uat.sh cleanup run-8",
                "Still open Credit approval ca-1 (CLOSED by its close, not verified)",
                "Error Internal server error · HTTP 500 · request id req-6", "Step Verify credit approval",
                "Amazon side", "The test endpoint had a server error", "Do the cleanup above first.",
                "Error Internal server error · HTTP 500 · request id req-5", "Step Create loan", "Scenarios",
                "1   Happy path", "Preflight", "Credit approval", "Loan", "Create loan", "See \"What to do next\"",
                "Reporting", "Report loan data", "NOT RUN", "not run (earlier step failed)", "Clean up",
                "1 cleanup action(s) failed", "ACTIVE -> CLOSED (retried 2x",
                "Left open or not verified: Credit approval ca-1 (CLOSED by its close, not verified)");
        assertFalse(text.contains("Known cause"), "both hints only say to retry: " + text);
        assertEquals(1, text.split("o-1", -1).length - 1, "an id once in the steps, not on every row: " + text);
    }

    @Test
    void aFailureCardNamesItsScenarioWhenThereAreSeveral() {
        RunState state = state(ok("StartHappy", "x"), ok("Cleanup", "clean"), ok("StartReject", "x"),
                failed("RejectApplication", "LPGInvalidRequestException status=400 message=bad reason"),
                ok("Cleanup", "clean")).withFailed();

        List<Problems.Problem> cards = PdfReport.cards(RunReport.from(state, meta("r", false, "all", null), true));

        assertEquals(1, cards.size());
        assertEquals(FailureCategory.PARTNER_DATA, cards.get(0).tag());
        assertEquals("Reject application, Reject", cards.get(0).step());
    }

    @Test
    void aPreflightFailureShowsItsKnownCauseAndThatNothingIsProvenYet() throws IOException {
        RunState state = state(failed("Preflight", "Preflight failed: credentials (GetCallerIdentity: StsException"
                + " status=403 code=InvalidClientTokenId requestId=req-3)"), ok("StartHappy", "x"),
                ok("Cleanup.verify", "nothing to verify"), ok("Cleanup", "clean")).withFailed();

        String text = render(state, meta("r-9", false, null, input("accountLockRequired", true)), true);

        inOrder(text, "The run failed at \"Check credentials and access\" in the happy path scenario, before it"
                + " created anything: nothing needs cleaning up.", "Your setup", "Your AWS access key was rejected",
                "How to fix Check awsAccessKey", "Error Preflight failed: credentials - GetCallerIdentity:"
                + " InvalidClientTokenId · HTTP 403 · request id req-3", "Step Check credentials and access",
                "Preflight failed: credentials - GetCallerIdentity: Error 403: InvalidClientTokenId (request id req-3)",
                "Create offer, Inquire offer NOT RUN", "Lock account, confirm application, Confirm account lock NOT RUN",
                "Create loan NOT RUN", "Report loan data NOT RUN",
                "Nothing yet: no check passed before the run stopped");
    }

    @Test
    void notRunRowsFollowWhatTheTestPlans() throws IOException {
        ReportMeta.Execution e = META.execution();
        ReportMeta lock = new ReportMeta(META.product(), new ReportMeta.Execution(e.runName(), false, e.period(),
                e.arn(), e.input(), "account-lock"), META.build());
        RunState lockFailed = state(ok("Preflight", "ok"), ok("StartHappy", "x"), failed("CreateOffer",
                "LPGInvalidRequestException status=400 message=Request failed validation"), ok("Cleanup", "clean"))
                .withFailed();
        RunState noReporting = state(ok("StartHappy", "x"), failed("CreateLoan", SERVER_500), ok("Cleanup", "clean"))
                .withFailed();

        String locked = render(lockFailed, lock, true);
        String skipped = render(noReporting, meta("r", false, null, input("skipReporting", true,
                "skipPreflight", true)), true);

        assertTrue(locked.contains("Lock account, confirm application, Confirm account lock NOT RUN"), locked);
        assertTrue(locked.contains("account lock ON"), "the test sets the lock: " + locked);
        assertFalse(locked.contains("Create credit approval NOT RUN"), "the account-lock test ends at the lock: "
                + locked);
        assertFalse(skipped.contains("Report loan data"), skipped);
        assertFalse(skipped.contains("Check credentials and access"), skipped);
    }

    @Test
    void aScenarioOutsideThePlanGetsNoNotRunRows() throws IOException {
        RunReport.Row failedRow = new RunReport.Row("CustomStep", StepResult.FAILED, new RunReport.Detail(10, "",
                "LPGInvalidRequestException status=400 message=x", "", ""), "custom");
        RunReport report = new RunReport(META, RunReport.FAILED, java.util.Optional.of(failedRow),
                new RunReport.Rows(List.of(failedRow), List.of()), List.of(new RunReport.Scenario("custom",
                RunReport.FAILED, 0, 0, 1, 10)), new RunReport.Evidence(List.of(), List.of()));

        String text = pdfText(PdfReport.render(report)).replace('\n', ' ');

        assertTrue(text.contains("1   custom"), text);
        assertFalse(text.contains("not run (earlier step failed)"), text);
    }

    @Test
    void aRunThatFailedWithNoFailedStepStillSaysWhatToDo() {
        RunState state = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN"), ok("Cleanup", "clean")).withFailed();

        List<Problems.Problem> cards = PdfReport.cards(RunReport.from(state, META, true));

        assertEquals(1, cards.size());
        assertEquals(FailureCategory.UNCLASSIFIED, cards.get(0).tag());
        assertEquals("The run did not pass", cards.get(0).title());
        assertEquals(List.of(), PdfReport.cards(RunReport.from(green(), META)));
    }

    @Test
    void anExpectedFailureWhoseCleanupFailedSaysSo() throws IOException {
        RunState state = state(ok("StartHappy", "x"), failed("CreateCreditApproval",
                "loseAnswerAfterStep requested (ACTIVE; creditApprovalId dropped)"),
                failed("Cleanup.findCreditApproval", "seller not reusable: run cleanupOnly again, or send Amazon"
                        + " Lending applicationId=a-1").withId("a-1"), failed("Cleanup", "1 cleanup action(s) failed"))
                .withFailed().withCleanupFailed(true);

        String text = render(state, meta("r", false, null, input("loseAnswerAfterStep", "CreateCreditApproval")),
                true);

        assertTrue(text.contains("This failure was requested by loseAnswerAfterStep; cleanup did not end clean (see"
                + " below)."), text);
        assertTrue(text.contains("Cleanup needed"), text);
        assertFalse(text.contains("Needs a look"), "the requested failure gets no card: " + text);
    }

    @Test
    void aSkippedCleanupAndASecretErrorRead() throws IOException {
        RunState state = state(failed("Preflight", "IllegalArgumentException: Secret has an unknown field: x"),
                ok("StartHappy", "x"), skipped("Cleanup", "nothing to clean, as the run has no ids")).withFailed();

        String text = render(state, META, true);

        assertTrue(text.contains("Your setup Your secret has a problem"), text);
        assertTrue(text.contains("Error IllegalArgumentException: Secret has an unknown field: x"), text);
        assertTrue(text.contains("Close and check what the run created SKIPPED"), text);
    }

    @Test
    void aPreflightRowDropsItsProbesFieldNames() {
        RunReport.Row preflight = new RunReport.Row("Preflight", StepResult.FAILED, new RunReport.Detail(1, "",
                "LPGInvalidRequestException status=400 illegalArguments=[\"offerId\"] message=m", "", ""), "happy");
        RunReport.Row other = new RunReport.Row("CreateOffer", StepResult.FAILED, new RunReport.Detail(1, "",
                "x illegalArguments=[\"amount\"]", "", ""), "happy");

        assertEquals("LPGInvalidRequestException status=400 message=m", PdfReport.withoutProbe(preflight));
        assertEquals("x illegalArguments=[\"amount\"]", PdfReport.withoutProbe(other));
    }

    @Test
    void theEnvironmentIsATestOneWhateverItsHostSays() {
        assertEquals("Test environment (NA_TEST), not production", PdfReport.environment(
                new ReportMeta.Product("P", "US", "X", "USD", "NA_TEST", "lending-test.example.com")));
        assertEquals("Test environment (NA_TEST), not production", PdfReport.environment(
                new ReportMeta.Product("P", "US", "X", "USD", "NA_TEST", null)));
        assertEquals("test endpoint (NA_TEST)", PdfReport.endpointWords(
                new ReportMeta.Product("P", "US", "X", "USD", "NA_TEST", "lending-test.example.com")));
    }

    @Test
    void failureDescriptionsReadAsWords() {
        assertEquals("Preflight failed: LPG call: LPG error 500: Internal server error (request id r)",
                PdfReport.compact("Preflight failed: LPG call (LPGNonTransientServiceException status=500 requestId=r"
                        + " message=Internal server error)"));
        assertEquals("Preflight failed: credentials - GetCallerIdentity: Error 403: InvalidClientTokenId (request id r)",
                PdfReport.compact("Preflight failed: credentials (GetCallerIdentity: StsException status=403"
                        + " code=InvalidClientTokenId requestId=r)"));
        assertEquals("ACTIVE -> CLOSED (retried 2x after HTTP 500, SocketTimeoutException)", PdfReport.compact(
                "ACTIVE -> CLOSED (retried: " + SERVER_500 + ", then SocketTimeoutException)"));
        assertEquals("ACTIVE (retried 1x after HTTP 503; GET shows it) then more", PdfReport.retried(
                "ACTIVE (retried: LPGTransientServiceException status=503; GET shows it) then more"));
        assertEquals("plain", PdfReport.retried("plain"));
        assertEquals(PdfReport.GREY, PdfReport.statusColour(RunReport.NOT_RUN));
    }

    @Test
    void aTimeoutSaysThereWasNoAnswer() {
        RunState state = state(ok("StartHappy", "x"), failed("CreateCreditApproval",
                "IOException (cause SocketTimeoutException)"), ok("Cleanup", "clean")).withFailed();

        Problems.Problem card = PdfReport.cards(RunReport.from(state, META, true)).get(0);

        assertEquals(FailureCategory.AMAZON_SIDE, card.tag());
        assertEquals("The test endpoint timed out", card.title());
        assertEquals("No answer in time (IOException (cause SocketTimeoutException))", card.error().line());
        assertTrue(card.howToFix().startsWith("No answer in time, so a credit approval"),
                "the known cause is how to fix it: it is not retry-only");
    }

    private static byte[] save(PDDocument doc) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        doc.save(bytes);
        return bytes.toByteArray();
    }


    /** A row the plan does not name (a stage box, a stop between steps), or a failed start, still shows NOT RUN. */
    @Test
    void stepsAfterAFailureThePlanDoesNotNameAreNotRun() throws IOException {
        RunState box = state(ok("Preflight", "ok"), ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("Application", "States.TaskFailed"), ok("Cleanup", "clean")).withFailed();
        RunState start = state(ok("Preflight", "ok"), ok("StartHappy", "x"), failed("CreateOffer",
                "LPGInvalidRequestException status=400 message=x"), ok("Cleanup", "clean"), failed("StartReject",
                "the previous scenario failed")).withFailed();

        String boxText = render(box, META, true);
        String startText = render(start, meta("r", false, "all", null), true);

        assertTrue(boxText.contains("Inquire offer NOT RUN"), boxText);
        assertTrue(boxText.contains("2 of 11 planned steps passed"), "the box's row and the 9 not run: " + boxText);
        assertTrue(startText.contains("Start scenario FAILED 0.4 s the previous scenario failed See \"What to do next\""
                + " at the top. Offer Create offer, Inquire offer NOT RUN"), startText);
        assertTrue(startText.contains("1 of 22 planned steps passed"), "reject's planned steps count: " + startText);
    }

    @Test
    void aCleanupCardWithNoIdsSaysSo() {
        Problems.Problem.Action fix = new Problems.Problem.Action("fix", "cmd", "why");
        Problems.Problem none = new Problems.Problem(FailureCategory.CLEANUP_NEEDED, "t", fix, Problems.Problem.Open.NONE,
                Problems.Problem.Source.NONE);
        Problems.Problem open = new Problems.Problem(FailureCategory.CLEANUP_NEEDED, "t", fix, new Problems.Problem.Open(List.of(
                "Loan l-1 (ACTIVE)"), List.of()), Problems.Problem.Source.NONE);

        assertTrue(PdfReport.lines(none).stream().anyMatch(l -> "May be open".equals(l[0])
                && "nothing the run recorded an id for".equals(l[1])));
        assertTrue(PdfReport.lines(open).stream().noneMatch(l -> "May be open".equals(l[0])), "it lists what is open");
    }

    @Test
    void everyCheckHasAShortName() {
        RunReport.from(all(), META).coverage().forEach(c -> assertTrue(PdfReport.SHORT_CHECKS.containsKey(c.name()),
                c.name()));
    }

    /** A check that read it closed wins over a close that failed: it is not listed open. */
    @Test
    void aResourceItsCheckReadClosedIsNotOpen() throws IOException {
        RunState run = state(ok("StartHappy", "x"), ok("CreateCreditApproval", "ACTIVE").withId("ca-1"),
                failed("Cleanup.closeCreditApproval", "LPGNonTransientServiceException status=500 message=x")
                        .withId("ca-1"), ok("Cleanup.verifyCreditApproval", "creditApproval=CLOSED").withId("ca-1"),
                failed("Cleanup", "1 cleanup action(s) failed")).withCleanupFailed(true);

        String text = render(run, META, false);

        assertFalse(text.contains("Left open or not verified"), text);
        assertFalse(text.contains("Still open"), text);
    }

    /** The layout checks: no text under 9 pt and none past the right margin. */
    @Test
    void theFixtureRunsPassTheLayoutChecks() throws IOException {
        for (RunReport report : List.of(RunReport.from(all(), META), RunReport.from(loan500(), META, true))) {
            float[] stats = {Float.MAX_VALUE, 0};
            PDFTextStripper stripper = new PDFTextStripper() {
                @Override
                protected void writeString(String text, List<TextPosition> positions) throws IOException {
                    for (TextPosition p : positions) {
                        if (!p.getUnicode().isBlank()) {
                            stats[0] = Math.min(stats[0], p.getFontSizeInPt());
                            stats[1] = Math.max(stats[1], p.getXDirAdj() + p.getWidthDirAdj());
                        }
                    }
                    super.writeString(text, positions);
                }
            };
            try (PDDocument doc = Loader.loadPDF(PdfReport.render(report))) {
                stripper.getText(doc);
            }
            assertTrue(stats[0] >= 9, "smallest font " + stats[0]);
            assertTrue(stats[1] <= PdfCanvas.LEFT + PdfCanvas.WIDTH + 0.5f, "rightmost text " + stats[1]);
        }
    }

    /** A step's row agrees with its card: LPG's definite 500 is its answer, not an unknown outcome. */
    @Test
    void aDefiniteFiveHundredsRowShowsLpgsAnswer() {
        String product = "outcome unknown after a retry (LPGNonTransientServiceException status=500 requestId=r-1"
                + " message=Product Definition not found for partner code :P, then LPGNonTransientServiceException"
                + " status=500 requestId=r-2 message=Product Definition not found for partner code :P); an offer may"
                + " exist, holding the seller until it expires";

        assertEquals("LPG error 500: Product Definition not found for partner code :P (request id r-1)",
                PdfReport.compact(product));
        String recovered = "CONFIRMED (answer lost: LPGTransientServiceException status=503 requestId=r-1; GET shows it"
                + " done)";
        assertFalse(PdfReport.compact(recovered).contains("LPG error"), "a step that went through: "
                + PdfReport.compact(recovered));
        assertTrue(Problems.ErrorParts.parse("APPROVED (refused: LPGInvalidRequestException status=409; GET shows it"
                + " done)").isEmpty());
        String read = "outcome unknown: the send failed (LPGNonTransientServiceException status=500 requestId=r-1"
                + " message=Product Definition not found for partner code :P), then the GET (SocketTimeoutException:"
                + " Read timed out)";
        assertEquals("LPG error 500: Product Definition not found for partner code :P (request id r-1)",
                PdfReport.compact(read), "no bracket the cut left unopened");
        assertEquals("Product Definition not found for partner code :P", Problems.Error.of(read).message());
        String firstUnknown = "outcome unknown after a retry (LPGNonTransientServiceException status=500"
                + " requestId=r-1 message=Internal server error, then LPGNonTransientServiceException status=500"
                + " requestId=r-2 message=Product Definition not found for partner code :P)";
        assertTrue(PdfReport.compact(firstUnknown).startsWith("outcome unknown after a retry: LPG error 500: Internal"
                + " server error"), "the first answer decides, as the card's does: " + PdfReport.compact(firstUnknown));
        assertEquals("outcome unknown after a retry: Internal server error", Problems.Error.of(firstUnknown)
                .message());
    }

    /** A lock no id names is shown in the cleanup table as its application's, as the lists say. */
    @Test
    void aLockNoIdNamesIsTheApplicationsInTheCleanupTable() throws IOException {
        String app = "amzn1.lending.application.us.a1";
        RunState state = state(ok("StartHappy", "x"), ok("ApproveApplication", "APPROVED").withId(app),
                ok("Cleanup.abandonApplication", "APPROVED -> ABANDONED").withId(app), failed("Cleanup.unlockAccount", "seller not reusable: run cleanupOnly again, or send Amazon Lending"
                        + " applicationId=" + app + " (an account lock may be held, and no account lock id names it)")
                        .withId(app), failed("Cleanup", "1 cleanup action(s) failed")).withCleanupFailed(true);

        String text = render(state, meta("run-1", false, null, Map.of()), true).replaceAll("\\s+", " ");

        // The card's Still open, the table's row and the list under it each say it.
        assertEquals(3, text.split(java.util.regex.Pattern.quote("Account lock (no lock id known)"), -1).length - 1,
                text);
        assertEquals(3, text.split(java.util.regex.Pattern.quote("of application " + app), -1).length - 1, text);
        assertFalse(text.contains("Account lock " + app), text);
        assertTrue(text.contains("Application " + app + " Abandon"), "the application's own row keeps its name: "
                + text);
    }
}
