/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.config.SdkVersion;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.ApproveApplication;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.RunnerContext;
import com.amazon.lending.uat.steps.Step;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestContexts;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;

class RunReportTest {
    static final String ARN = "arn:aws:states:us-west-2:123456789012:execution:ConnectionTest-lpg-uat-runner:run-1";
    static final ReportMeta META = new ReportMeta(new ReportMeta.Product("YOUR_PARTNER_CODE", "US",
            "YOUR_PRODUCT_CODE", "USD", "NA_TEST", "lending.example.com"), execution("run-1", false,
            Instant.parse("2026-10-12T10:00:00Z"), Instant.parse("2026-10-12T10:00:40Z"), ARN,
            Map.of("merchantIndex", 1)), new ReportMeta.Build("1.0.0", "20261021", "uat-runner/0123456789abcdef.jar"));
    private static final String CLOSED = "Resources closed and verified (loan, credit approval, application, lock)";

    static StepResult ok(String step, String message) {
        return new StepResult(step, StepResult.SUCCEEDED, 1200, message, "2026-10-12T10:00:10Z", null);
    }

    static StepResult failed(String step, String message) {
        return new StepResult(step, StepResult.FAILED, 400, message, "2026-10-12T10:00:20Z", null);
    }

    static StepResult skipped(String step, String message) {
        return new StepResult(step, StepResult.SKIPPED, 0, message, null, null);
    }

    static RunState state(StepResult... rows) {
        return RunState.empty().withResults(List.of(rows));
    }

    static RunState green() {
        return state(ok("Preflight", "credentials OK"), ok("StartHappy", "scenario happy"),
                ok("CreateOffer", "OPEN").withId("offer-1"), ok("InquireOffer", "INQUIRED").withId("offer-1"),
                ok("CreateApplication", "CREATED").withId("app-1"), ok("ReceiveApplication", "RECEIVED"),
                ok("ApproveApplication", "APPROVED"), ok("ConfirmApplication", "CONFIRMED"),
                ok("CreateCreditApproval", "ACTIVE").withId("ca-1"), ok("CreateLoan", "ACTIVE").withId("loan-1"),
                ok("ReportLoanData", "REPORTED").withId("loan-1"),
                ok("Cleanup.closeLoan", "ACTIVE -> CLOSED").withId("loan-1"),
                ok("Cleanup.verifyLoan", "loan=CLOSED").withId("loan-1"),
                ok("Cleanup.verifyCreditApproval", "creditApproval=CLOSED").withId("ca-1"), ok("Cleanup", "clean"));
    }

    /** An execution whose test is not known. */
    static ReportMeta.Execution execution(String run, boolean cleanupOnly, Instant start, Instant end, String arn,
            Map<String, Object> input) {
        return new ReportMeta.Execution(run, cleanupOnly, new ReportMeta.Execution.Period(start, end), arn, input,
                null);
    }

    static ReportMeta meta(String run, boolean cleanupOnly, String scenario, Map<String, Object> input) {
        Map<String, Object> all = new java.util.LinkedHashMap<>(input == null ? Map.of() : input);
        if (scenario != null) {
            all.put("scenario", scenario);
        }
        return new ReportMeta(new ReportMeta.Product("P", "US", "X", "USD", "NA_TEST", ""),
                execution(run, cleanupOnly, null, null, null, all),
                new ReportMeta.Build("1.0.0", "20261021", ""));
    }

    static String coverage(RunReport report, String label) {
        return report.coverage().stream().filter(c -> label.equals(c.name())).findFirst().orElseThrow().covered();
    }

    @Test
    void aGreenRunPassesWithItsIdsCoverageAndOneHappyScenario() {
        RunReport report = RunReport.from(green(), META);

        assertEquals(RunReport.PASSED, report.verdict());
        assertTrue(report.failure().isEmpty());
        assertEquals("offer-1", report.steps().get(1).id());
        assertTrue(report.steps().stream().noneMatch(r -> r.name().equals("StartHappy")), "the happy start is hidden");
        assertEquals(4, report.cleanup().size());
        assertTrue(report.steps().stream().allMatch(r -> r.hint().isEmpty() && "happy".equals(r.scenario())));
        assertEquals(List.of(new RunReport.Scenario("happy", "PASSED", 10, 0, 10, 1200)), report.scenarios());
        assertEquals(RunReport.COVERED, coverage(report, "Loan data reported"));
        assertEquals(RunReport.NOT_RUN, coverage(report, "Account lock (lock, confirm)"));
        assertEquals(RunReport.COVERED, coverage(report, CLOSED));
        assertEquals(40, report.elapsed().toSeconds());
    }

    @Test
    void cleanupFailedWinsAndTheErrorPathIsNeverPassed() {
        RunState plain = state(ok("CreateOffer", "OPEN"), ok("Cleanup", "clean"));

        assertEquals(RunReport.CLEANUP_FAILED, RunReport.from(green().withCleanupFailed(true), META).verdict());
        assertEquals(RunReport.PASSED, RunReport.from(plain, META).verdict());
        assertEquals(RunReport.FAILED, RunReport.from(plain, META, true).verdict());
        assertEquals(RunReport.FAILED, RunReport.from(plain.withFailed(), META).verdict());
        assertEquals(RunReport.FAILED, RunReport.from(plain.withResult(failed("Cleanup.closeLoan", "x")), META)
                .verdict());
    }

    @Test
    void aCleanupOnlyRunIsCleanUnlessItsOwnCleanupFailedOrDidNotFinish() {
        ReportMeta meta = meta("c-1", true, null, null);
        RunState pasted = state(ok("StartHappy", "scenario happy"), failed("CreateLoan", "x"),
                failed("Cleanup.closeLoan", "500"), failed("Cleanup", "1 failed"),
                ok("Cleanup.closeCreditApproval", "ACTIVE -> CLOSED"), ok("CleanupOnly", "clean"));

        RunReport report = RunReport.from(pasted, meta);

        assertEquals(RunReport.CLEAN, report.verdict());
        assertEquals(List.of(), report.scenarios());
        assertTrue(report.cleanup().stream().allMatch(r -> r.scenario().isEmpty()));
        assertEquals(List.of("Cleanup.closeCreditApproval", "CleanupOnly"),
                report.cleanup().stream().map(RunReport.Row::name).toList(), "only this cleanup's rows");
        assertTrue(report.failure().isEmpty());
        RunReport unfinished = RunReport.from(state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN"),
                ok("Cleanup.closeLoan", "x"), ok("Cleanup", "clean")), meta, true);
        assertEquals(3, unfinished.cleanup().size() + unfinished.steps().size(), "no CleanupOnly row: all are kept");
        assertTrue(unfinished.steps().stream().allMatch(r -> r.scenario().isEmpty()));
        assertEquals(RunReport.CLEANUP_FAILED, RunReport.from(pasted.withCleanupFailed(true), meta).verdict());
        assertEquals(RunReport.CLEANUP_FAILED, RunReport.from(pasted, meta, true).verdict());
    }

    @Test
    void theFailureIsTheFirstFailedStepWithItsHintNamingThisRun() {
        String lpg = "LPGInvalidRequestException status=400 message=Resource Payment Account details is not found";
        RunState state = state(ok("ApproveApplication", "APPROVED"), failed("LockAccountAndConfirm", lpg),
                failed("Cleanup.closeCreditApproval", "LPGForbiddenException status=403 message=Resource LOAN is in"
                        + " invalid ACTIVE state"), ok("Cleanup", "clean")).withFailed();

        RunReport report = RunReport.from(state, META);

        RunReport.Row failure = report.failure().orElseThrow();
        assertEquals("LockAccountAndConfirm", failure.name());
        assertEquals(lpg, failure.message());
        assertEquals("2026-10-12T10:00:20Z", failure.at());
        assertTrue(failure.hint().startsWith("The test seller has no deposit method"), failure.hint());
        String cleanupHint = report.cleanup().get(0).hint();
        assertTrue(cleanupHint.contains("./uat.sh cleanup run-1 later"), cleanupHint);
        assertFalse(cleanupHint.contains(ErrorHints.RUN), cleanupHint);
        assertEquals(RunReport.FAILED, coverage(report, CLOSED));
        String unnamed = RunReport.from(state, meta(null, false, null, null)).cleanup().get(0).hint();
        assertTrue(unnamed.contains(ErrorHints.RUN), unnamed);
    }

    @Test
    void aFailedHappyStartIsShownAndIsTheFailure() {
        RunReport report = RunReport.from(state(failed("StartHappy", "the previous scenario failed")), META, true);

        assertEquals("StartHappy", report.failure().orElseThrow().name());
    }

    @Test
    void rowsWithoutMessageIdOrTimeAreEmptyStrings() {
        RunReport.Row row = RunReport.from(state(new StepResult("CreateOffer", StepResult.SKIPPED, 0, null)), META)
                .steps().get(0);

        assertEquals(new RunReport.Row("CreateOffer", "SKIPPED", new RunReport.Detail(0, "", "", "", ""), "happy"), row);
    }

    @Test
    void eachScenarioHasItsOwnVerdictCountsAndDuration() {
        RunState all = state(ok("Preflight", "ok"), ok("StartHappy", "scenario happy"), ok("CreateOffer", "OPEN"),
                skipped("ReportLoanData", "skipReporting"), ok("Cleanup", "clean"), ok("StartReject", "scenario reject"),
                ok("RejectApplication", "REJECTED"), failed("VerifyRejected", "offer: still readable"),
                ok("Cleanup", "clean"), ok("StartAbandon", "scenario abandon"),
                ok("AbandonApplication", "ABANDONED"), new StepResult("Cleanup", StepResult.SUCCEEDED, 5, "clean"));

        RunReport report = RunReport.from(all, meta("r", false, "all", null));

        assertEquals(List.of(new RunReport.Scenario("happy", "PASSED", 2, 1, 3, 1200),
                new RunReport.Scenario("reject", "FAILED", 1, 0, 2, 11200),
                new RunReport.Scenario("abandon", "PASSED", 1, 0, 1, 1200)), report.scenarios());
        assertEquals(RunReport.FAILED, report.verdict());
        assertEquals(RunReport.FAILED, coverage(report, "Application rejected by the lender (reject scenario)"));
        assertEquals(RunReport.PARTLY_RUN, coverage(report, "Application withdrawn by the seller (abandon scenario)"));
        assertEquals(List.of("happy", "happy", "happy", "reject", "reject", "abandon"),
                report.steps().stream().map(RunReport.Row::scenario).toList());
        assertEquals("CLEANUP FAILED", RunReport.from(all.withCleanupFailed(true), META).scenarios().get(2)
                .verdict());
        assertEquals("FAILED", RunReport.from(all.withFailed(), META).scenarios().get(2).verdict());
        assertEquals("FAILED", RunReport.from(all, META, true).scenarios().get(2).verdict());
        assertEquals("PASSED", RunReport.from(all, META, true).scenarios().get(0).verdict());
    }

    @Test
    void plannedScenariosThatNeverStartedAreNotRun() {
        RunState stopped = state(ok("Preflight", "ok"), ok("StartHappy", "scenario happy"),
                failed("CreateOffer", "LPGForbiddenException status=403"), ok("Cleanup", "clean")).withFailed();
        RunState preflightFailed = state(failed("Preflight", "Preflight failed: credentials")).withFailed();

        assertEquals(List.of(new RunReport.Scenario("happy", "FAILED", 1, 0, 2, 11200),
                new RunReport.Scenario("reject", "NOT RUN"), new RunReport.Scenario("abandon", "NOT RUN")),
                RunReport.from(stopped, meta("r", false, "all", null), true).scenarios());
        RunReport rejectOnly = RunReport.from(preflightFailed, meta("r", false, "reject", null));
        assertEquals(List.of(new RunReport.Scenario("reject", "FAILED", 0, 0, 1, 400)), rejectOnly.scenarios());
        assertEquals("reject", rejectOnly.failure().orElseThrow().scenario());
        assertEquals(List.of(new RunReport.Scenario("happy", "NOT RUN")),
                RunReport.scenarios(preflightFailed, true, null));
        assertEquals(List.of(), RunReport.scenarios(preflightFailed, true, "bogus"));
        RunReport bogus = RunReport.from(state(ok("Preflight", "ok"), ok("Cleanup", "clean")),
                meta("r", false, "bogus", null));
        assertEquals("happy", bogus.steps().get(0).scenario());
        assertEquals(RunReport.FAILED, bogus.verdict(), "no scenario ran");
    }

    @Test
    void aStoppedExecutionsRowIsNoStepsFailureAndAStepCountsItsStrongestOutcome() {
        RunState stopped = state(ok("StartHappy", "x"), ok("CreateCreditApproval", "ACTIVE"),
                failed("CreateCreditApproval", "execution ABORTED"), ok("ReportLoanData", "REPORTED"),
                skipped("ReportLoanData", "skipReporting"), failed("CreateLoan", "x"), ok("CreateLoan", "y"));

        RunReport report = RunReport.from(stopped, META, true);

        assertTrue(RunReport.stopped(report.failure().orElseThrow()));
        assertFalse(RunReport.stopped(report.steps().get(0)));
        assertEquals(RunReport.COVERED, coverage(report, "Credit approval created"));
        assertEquals(RunReport.COVERED, coverage(report, "Loan data reported"));
        assertEquals(RunReport.FAILED, coverage(report, "Loan created"));
        assertEquals(new RunReport.Scenario("happy", "FAILED", 3, 1, 5, 11200), report.scenarios().get(0));
    }

    @Test
    void theVerifiedScheduleBecomesInstallments() {
        RunState state = green().withResult(ok("VerifyRepaymentSchedule",
                "1 PAID 3433.33/3433.33 due 2026-12-02; 2 UNPAID 0/3433.34; garbled"));

        assertEquals(List.of(new RunReport.Installment(1, "PAID", "3433.33", "3433.33", "2026-12-02"),
                new RunReport.Installment(2, "UNPAID", "0", "3433.34", "")), RunReport.from(state, META).repayments());
        assertEquals(List.of(), RunReport.from(green(), META).repayments());
        assertEquals(List.of(), RunReport.from(green().withResult(failed("VerifyRepaymentSchedule", "1 PAID 1/1")),
                META).repayments());
        assertEquals(List.of(), RunReport.from(green().withResult(new StepResult("VerifyRepaymentSchedule",
                StepResult.SUCCEEDED, 1, null)), META).repayments());
    }

    /** Every step a coverage row names is one the plan runs: a renamed step would otherwise read NOT RUN. */
    @Test
    void everyCheckNamesStepsThePlanRuns() {
        List<StepResult> rows = new ArrayList<>();
        StepPlan.stepNames().forEach(step -> rows.add(ok(step, "ok")));
        rows.add(ok("Cleanup.verifyLoan", "loan=CLOSED"));
        rows.add(ok("Cleanup.verifyCreditApproval", "creditApproval=CLOSED"));

        List<RunReport.Check> coverage = RunReport.from(state(rows.toArray(StepResult[]::new)), META).coverage();

        assertTrue(coverage.stream().allMatch(c -> RunReport.COVERED.equals(c.covered())), coverage.toString());
        assertEquals(RunReport.NOT_RUN, coverage(RunReport.from(state(), META), CLOSED));
    }

    @Test
    void theJsonGivesTheChosenTermsTheirSourcesAndTheirLine() {
        ChosenTerms terms = ChosenTerms.given(RunParameters.from(Map.of("apr", "0.09")));

        Map<String, Object> json = RunReport.from(green().withTerms(terms), META).json();

        Map<String, Object> expected = new LinkedHashMap<>(Map.of("amount", new BigDecimal("10000"), "apr",
                new BigDecimal("0.09"), "term", 12, "termUnit", "MONTH", "processingFee", BigDecimal.ZERO));
        expected.put("from", terms.from());
        expected.put("line", "amount 10000 (default) · apr 0.09 (run option) · term 12 (default) · termUnit MONTH"
                + " (default) · processingFee 0 (default)");
        assertEquals(expected, json.get("terms"));
        assertEquals("amount 10000 (default) · apr 0.12 (default) · term 12 (default) · termUnit MONTH (default) ·"
                + " processingFee 0 (default)", ((Map<?, ?>) RunReport.from(green(), META).json().get("terms"))
                .get("line"), "a test that ended before its offer recorded them: its own, from its input");
        ReportMeta refused = new ReportMeta(META.product(), new ReportMeta.Execution("bad", false, null, ARN, Map.of(
                "amount", -1), null), META.build());
        assertNull(RunReport.from(green(), refused).json().get("terms"), "an input the run refused: none");
        ReportMeta cleanup = new ReportMeta(META.product(), new ReportMeta.Execution("c", true, null, ARN, Map.of(),
                null), META.build());
        assertNull(RunReport.from(green().withTerms(terms), cleanup).json().get("terms"), "a cleanup sends none");
    }

    @Test
    void theJsonNamesTheRunTheBuildAndTheScopeWithTheSchemaFirst() {
        Map<String, Object> json = RunReport.from(green(), META).json();

        assertEquals("schemaVersion", json.keySet().iterator().next());
        assertEquals(3, json.get("schemaVersion"), "schemaVersion is 3");
        assertEquals(RunReport.SCOPE, json.get("scope"));
        assertEquals(ARN, json.get("executionArn"));
        assertEquals("123456789012", json.get("account"));
        assertEquals("us-west-2", json.get("region"));
        assertEquals(Map.of("merchantIndex", 1), json.get("input"));
        assertEquals("2026-10-12T10:00:00Z", json.get("start"));
        assertEquals(40L, json.get("elapsedSeconds"));
        assertEquals("20261021", json.get("sdkVersion"));
        assertEquals("uat-runner/0123456789abcdef.jar", json.get("codeKey"));
        assertEquals("lending.example.com", json.get("endpointHost"));
        assertEquals(null, json.get("failure"));
        assertFalse(json.containsKey("stillManual"));
        assertEquals(List.of(), json.get("problems"), "a green run has no problems");
        Map<?, ?> row = (Map<?, ?>) Support.mapper().convertValue(json.get("steps"), List.class).get(0);
        assertEquals(List.of("name", "status", "durationMs", "id", "message", "at", "hint", "scenario"),
                List.copyOf(row.keySet()), "a row's JSON is flat");
        Map<String, Object> bare = RunReport.from(green(), meta("r", false, null, null)).json();
        assertEquals(null, bare.get("start"));
        assertEquals(0L, bare.get("elapsedSeconds"));
    }

    @Test
    void anExecutionWithoutAnArnHasNoAccountOrRegion() {
        ReportMeta.Execution none = meta("run-1", false, null, null).execution();
        ReportMeta.Execution partial = execution("run-1", false, null, null, "arn:aws:states",
                Map.of());

        assertEquals("", none.account());
        assertEquals("", none.region());
        assertEquals("", partial.region());
        assertEquals(Map.of(), none.input());
        assertEquals(0, RunReport.from(green(), new ReportMeta(META.product(), execution("r", false,
                Instant.EPOCH, null, null, null), META.build())).elapsed().toSeconds());
    }

    /** {@code SDK_VERSION} is a compile-time constant, so only reflection reads the loaded jar's. */
    @Test
    void theSdkVersionIsTheLoadedJarsStamp() throws Exception {
        java.io.File jar = new java.io.File(SdkVersion.class.getProtectionDomain().getCodeSource().getLocation()
                .toURI());
        String stamp;
        try (JarFile file = new JarFile(jar)) {
            stamp = file.getManifest().getMainAttributes().getValue("X-Amz-Lpg-Sdk-Version");
        }

        assertEquals(stamp, ReportMeta.Build.sdkVersion(SdkVersion.class));
        assertEquals("unknown", ReportMeta.Build.sdkVersion(Object.class));
    }

    /** A token echoed in an error reaches the report only through a step's row, which the dispatcher masks. */
    @Test
    void aTokenEchoedInAnErrorNeverReachesTheReport() throws Exception {
        Step echoing = new Step() {
            @Override
            public String name() {
                return "CreateOffer";
            }

            @Override
            public Outcome run(RunnerContext ctx, RunState state) {
                return Outcome.failed(state, "offer for " + ctx.config().merchantToken(0) + " not OPEN");
            }
        };
        StepDispatcher dispatcher = StepDispatcher.of(List.of(echoing));
        RunState state = dispatcher.run(dispatcher.get("CreateOffer"),
                TestContexts.context(mock(LendingPartnerGatewayClient.class)), RunState.empty());

        RunReport report = RunReport.from(state, META);
        String text = PdfText.pdfText(PdfReport.render(report)) + Support.mapper().writeValueAsString(report.json());

        assertTrue(text.contains("not OPEN"), text);
        assertFalse(text.contains(TestContexts.MERCHANT_TOKEN), text);
    }

    @Test
    void aScenarioWithoutItsCleanupRowDoesNotPass() {
        RunState noCleanup = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN"));
        RunState otherCleanup = state(ok("StartHappy", "x"), ok("Cleanup", "clean"), ok("StartReject", "x"),
                ok("RejectApplication", "REJECTED"));

        assertEquals(RunReport.FAILED, RunReport.from(noCleanup, META).verdict());
        assertEquals(RunReport.FAILED, RunReport.from(otherCleanup, meta("r", false, "reject", null)).verdict());
        assertEquals(RunReport.PASSED, RunReport.from(otherCleanup.withResult(ok("Cleanup", "clean")),
                meta("r", false, "all", null)).scenarios().get(1).verdict());
    }

    @Test
    void theCloseCheckNeedsTheLoanAndCreditApprovalReadClosed() {
        String close = "Resources closed and verified (loan, credit approval, application, lock)";

        assertEquals(RunReport.PARTLY_RUN, coverage(RunReport.from(state(ok("Cleanup.verifyLoan", "loan=CLOSED"),
                ok("Cleanup", "clean")), META), close));
        assertEquals(RunReport.NOT_RUN, coverage(RunReport.from(state(ok("Cleanup.closeLoan", "x"),
                skipped("Cleanup.verifyLoan", "x"), ok("Cleanup", "clean")), META), close));
        assertEquals(RunReport.FAILED, coverage(RunReport.from(green().withResult(failed("Cleanup", "x")), META),
                close));
    }

    @Test
    void aScenariosDurationCountsOnlyItsOwnTimedRows() {
        RunState all = state(ok("StartHappy", "x"),
                new StepResult("CreateOffer", "SUCCEEDED", 1000, "OPEN", "2026-10-12T10:00:01Z", null),
                new StepResult("InquireOffer", "SUCCEEDED", 500, "x", null, null),
                new StepResult("Cleanup", "SUCCEEDED", 1000, "clean", "2026-10-12T10:00:05Z", null),
                ok("StartReject", "x"),
                new StepResult("CreateOffer", "SUCCEEDED", 1000, "OPEN", "2026-10-12T11:00:00Z", null),
                new StepResult("Cleanup", "SUCCEEDED", 0, "clean", "2026-10-12T11:00:00Z", null));

        List<RunReport.Scenario> scenarios = RunReport.from(all, meta("r", false, "all", null)).scenarios();

        assertEquals(5000, scenarios.get(0).durationMs());
        assertEquals(1000, scenarios.get(1).durationMs());
    }

    @Test
    void theApplicationCheckFollowsTheLockBranch() {
        String app = "Application lifecycle (create, receive, approve, confirm)";
        RunState locked = state(ok("CreateApplication", "x"), ok("ReceiveApplication", "x"),
                ok("ApproveApplication", "x"), ok("LockAccountAndConfirm", "x"));

        assertEquals(RunReport.COVERED, coverage(RunReport.from(locked, META), app));
        assertEquals(RunReport.PARTLY_RUN, coverage(RunReport.from(state(ok("CreateApplication", "x"),
                ok("ReceiveApplication", "x"), ok("ApproveApplication", "x")), META), app));
        assertEquals(RunReport.FAILED, coverage(RunReport.from(state(ok("CreateApplication", "x"),
                failed("ReceiveApplication", "x")), META), app));
    }

    @Test
    void aConfirmLpgDidOnApprovalIsDoneByLpgNotCovered() {
        String app = "Application lifecycle (create, receive, approve, confirm)";
        String lock = "Account lock (lock, confirm)";
        RunState locked = state(ok("CreateApplication", "x"), ok("ReceiveApplication", "x"),
                ok("ApproveApplication", "x"), ok("LockAccountAndConfirm", "x"), ok("ConfirmAccountLock", "x"));
        RunReport byLpg = RunReport.from(confirmedByLpg(locked), META);
        RunReport noLock = RunReport.from(confirmedByLpg(green()), META);

        assertEquals(RunReport.DONE_BY_LPG, coverage(byLpg, app));
        assertEquals(RunReport.DONE_BY_LPG, coverage(byLpg, lock));
        assertEquals(RunReport.COVERED, coverage(RunReport.from(locked, META), lock), "a lock the run's call made");
        assertEquals(RunReport.DONE_BY_LPG, coverage(noLock, app));
        assertEquals(RunReport.NOT_RUN, coverage(noLock, lock), "a check not run stays not run");
        assertEquals(RunReport.COVERED, coverage(noLock, "Credit approval created"), "the other checks as before");
        assertEquals(RunReport.FAILED, coverage(RunReport.from(confirmedByLpg(state(ok("CreateApplication", "x"),
                failed("ReceiveApplication", "x"))), META), app), "a failure still shows");
        List<StepResult> all = new ArrayList<>(confirmedByLpg(green()).results());
        all.add(ok("StartReject", "scenario reject"));
        assertEquals(RunReport.DONE_BY_LPG, coverage(RunReport.from(state(all.toArray(StepResult[]::new)), META), app),
                "a later scenario's fresh state does not hide it");
        assertEquals(RunReport.COVERED, coverage(RunReport.from(state(green().results().stream().map(r ->
                "ReceiveApplication".equals(r.step()) ? byLpg(r) : r).toArray(StepResult[]::new)), META), app),
                "only a confirm or lock-and-confirm row's words count");
        List<?> json = Support.mapper().convertValue(noLock.json().get("coverage"), List.class);
        Map<?, ?> row = json.stream().map(c -> (Map<?, ?>) c).filter(c -> app.equals(c.get("name"))).findFirst()
                .orElseThrow();
        assertEquals(RunReport.DONE_BY_LPG, row.get("covered"), "report.json says so too");
        assertEquals(Set.of("name", "covered"), row.keySet(), "a check names no outside test case");
    }

    private static StepResult byLpg(StepResult r) {
        return new StepResult(r.step(), r.status(), r.durationMs(), "CONFIRMED (by LPG " + ApproveApplication.DONE_BY_LPG
                + ")", r.at(), r.id());
    }

    /** {@code s} with its confirm (or lock-and-confirm) row made by LPG on approval, as the step writes it. */
    static RunState confirmedByLpg(RunState s) {
        return state(s.results().stream().map(r -> List.of("ConfirmApplication", "LockAccountAndConfirm")
                .contains(r.step()) ? byLpg(r) : r)
                .toArray(StepResult[]::new));
    }

    @Test
    void elapsedNeedsBothTimes() {
        ReportMeta noStart = new ReportMeta(META.product(), execution("r", false, null,
                Instant.EPOCH, null, null), META.build());

        assertEquals(0, RunReport.from(green(), noStart).elapsed().toMillis());
    }

    /** {@link #META} for test {@code test} with {@code input}. */
    static ReportMeta forTest(String test, Map<String, Object> input) {
        ReportMeta.Execution e = META.execution();
        return new ReportMeta(META.product(), new ReportMeta.Execution(e.runName(), false, e.period(), e.arn(), input,
                test), META.build());
    }

    @Test
    void theAccountLockTestPassesWithTheLockCoveredAndTheCreditApprovalAndLoanNotRun() {
        RunState lockOnly = state(ok("Preflight", "credentials OK"), ok("StartHappy", "scenario happy"),
                ok("CreateOffer", "OPEN").withId("offer-1"), ok("InquireOffer", "INQUIRED").withId("offer-1"),
                ok("CreateApplication", "CREATED").withId("app-1"), ok("ReceiveApplication", "RECEIVED"),
                ok("ApproveApplication", "APPROVED"), ok("LockAccountAndConfirm", "CONFIRMED").withId("lock-1"),
                ok("ConfirmAccountLock", "LOCKED").withId("lock-1"),
                ok("Cleanup.abandonApplication", "CONFIRMED -> ABANDONED").withId("app-1"),
                ok("Cleanup.unlockAccount", "lock released").withId("lock-1"),
                ok("Cleanup.verifyApplication", "application=ABANDONED").withId("app-1"), ok("Cleanup", "clean"));

        RunReport report = RunReport.from(lockOnly, forTest("account-lock", Map.of("accountLockRequired", true)));

        assertEquals(RunReport.PASSED, report.verdict());
        assertEquals(RunReport.COVERED, coverage(report, "Account lock (lock, confirm)"));
        assertEquals(RunReport.COVERED, coverage(report, "Application lifecycle (create, receive, approve, confirm)"));
        assertEquals(RunReport.NOT_RUN, coverage(report, "Credit approval created"));
        assertEquals(RunReport.NOT_RUN, coverage(report, "Loan created"));
        assertEquals(RunReport.NOT_RUN, coverage(report, "Loan data reported"));
        assertEquals(RunReport.PARTLY_RUN, coverage(report, CLOSED), "no loan or credit approval to close");
        assertEquals("account-lock", report.json().get("test"));
        assertEquals(1, report.scenarios().size());
    }

    @Test
    void theTestIsInTheJsonAndItsScenarioIsTheOneTheReportPlans() {
        RunState reject = state(ok("Preflight", "credentials OK"), ok("StartReject", "scenario reject"),
                ok("CreateOffer", "OPEN"), ok("Cleanup", "clean"));

        RunReport byTest = RunReport.from(reject, forTest("reject", Map.of("scenario", "happy")));
        assertEquals(List.of("reject"), byTest.scenarios().stream().map(RunReport.Scenario::name).toList(),
                "the test's scenario, not the input's");
        assertEquals("reject", byTest.json().get("test"));
        List<String> keys = List.copyOf(byTest.json().keySet());
        assertEquals(keys.indexOf("run") + 1, keys.indexOf("test"));
        assertEquals(3, byTest.json().get("schemaVersion"), "schemaVersion is 3");

        RunReport byInput = RunReport.from(reject, forTest(null, Map.of("scenario", "all")));
        assertEquals(List.of("reject", "happy", "abandon"), byInput.scenarios().stream()
                .map(RunReport.Scenario::name).toList());
        assertNull(byInput.json().get("test"));
        assertTrue(byInput.json().containsKey("test"));
        assertEquals("all", RunReport.from(reject, forTest("cleanup-only", Map.of("scenario", "all"))).meta()
                .execution().scenario().orElseThrow(), "not a run test: the input's scenario");
    }
}
