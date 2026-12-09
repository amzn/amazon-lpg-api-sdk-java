/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.ApproveApplication;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One run's report, built only from the run state and {@link ReportMeta}: ids, statuses and failure descriptions.
 *
 * @param meta settings and execution
 * @param verdict PASSED, FAILED, CLEANUP FAILED, or for cleanupOnly CLEAN / CLEANUP FAILED. A run that ended on the
 *     error path is never PASSED
 * @param failure the first failed step (not cleanup), if any
 * @param rows the step and cleanup rows
 * @param scenarios each scenario the run started (happy, reject, abandon), in order, with its own verdict
 * @param evidence the repayment schedule read back, the onboarding checks and what a run cannot cover
 */
public record RunReport(ReportMeta meta, String verdict, Optional<Row> failure, Rows rows, List<Scenario> scenarios,
        Evidence evidence) {

    /**
     * The report's rows.
     *
     * @param steps the step rows of every scenario, in run order
     * @param cleanup cleanup action rows, in run order
     */
    public record Rows(List<Row> steps, List<Row> cleanup) {
    }

    /**
     * What the run shows beyond its rows.
     *
     * @param repayments one per repayment installment, when the repayment steps verified the schedule; else empty
     * @param coverage onboarding checks and whether this run covered them
     * @param idRun a run from an LPG id: where it started and what it left open; empty for any other run
     * @param terms the terms the run sent, each with its source (a test that ended before its offer: its own); empty
     *     for a cleanup, or a run from an id that sent none
     */
    public record Evidence(List<Installment> repayments, List<Check> coverage, Optional<IdRun> idRun,
            Optional<ChosenTerms> terms) {
        /** Evidence of a run that is not from an id, and chose no terms. */
        public Evidence(List<Installment> repayments, List<Check> coverage) {
            this(repayments, coverage, Optional.empty(), Optional.empty());
        }
    }

    /** The run from an LPG id this report is of, if it is one. */
    public Optional<IdRun> idRun() {
        return evidence.idRun();
    }

    /** The step rows of every scenario, in run order. */
    public List<Row> steps() {
        return rows.steps();
    }

    /** The cleanup action rows, in run order. */
    public List<Row> cleanup() {
        return rows.cleanup();
    }

    /** The installments the repayment steps read back, or empty. */
    public List<Installment> repayments() {
        return evidence.repayments();
    }

    /** The onboarding checks and whether this run covered them. */
    public List<Check> coverage() {
        return evidence.coverage();
    }

    /** Verdict and coverage labels. */
    public static final String PASSED = "PASSED";
    public static final String FAILED = "FAILED";
    public static final String CLEANUP_FAILED = "CLEANUP FAILED";
    public static final String CLEAN = "CLEAN";
    public static final String NOT_RUN = "NOT RUN";
    public static final String COVERED = "COVERED";
    public static final String PARTLY_RUN = "PARTLY RUN";
    /** A check whose confirm made no call: LPG confirmed the application as it approved it. */
    public static final String DONE_BY_LPG = "DONE BY LPG";
    /** {@code report.json}'s format version; bump it on any incompatible change (3: the checks lost their case numbers). */
    static final int SCHEMA_VERSION = 3;

    /** What a green report is and is not, printed on every report. */
    public static final String SCOPE = "Test-environment pre-UAT evidence produced by Amazon's code with your"
            + " credentials; does not complete UAT or the production pass.";

    /**
     * One report row; in {@code report.json} its detail's fields sit beside its own.
     *
     * @param name step or cleanup action
     * @param status SUCCEEDED, SKIPPED or FAILED
     * @param detail what the row did and when
     * @param scenario the scenario the row ran in (happy, reject, abandon), or empty for a cleanupOnly run
     */
    public record Row(String name, String status, @JsonUnwrapped Detail detail, String scenario) {
        /** The row's duration. */
        @JsonIgnore
        public long durationMs() {
            return detail.durationMs();
        }

        /** The id the step created or acted on, or empty. */
        @JsonIgnore
        public String id() {
            return detail.id();
        }

        /** The status reached or the failure description. */
        @JsonIgnore
        public String message() {
            return detail.message();
        }

        /** When the step finished (ISO-8601 UTC, ms), or empty. */
        @JsonIgnore
        public String at() {
            return detail.at();
        }

        /** What to do about a known failure, or empty. */
        @JsonIgnore
        public String hint() {
            return detail.hint();
        }
    }

    /**
     * What a row did and when.
     *
     * @param durationMs duration
     * @param id id the step created or acted on, or empty
     * @param message status reached or failure description
     * @param at when the step finished (ISO-8601 UTC, ms), or empty
     * @param hint what to do about a known failure, or empty
     */
    public record Detail(long durationMs, String id, String message, String at, String hint) {
    }

    /**
     * One scenario's outcome.
     *
     * @param name happy, reject or abandon
     * @param verdict PASSED, FAILED, CLEANUP FAILED or NOT RUN
     * @param stepsPassed its steps (not cleanup, not its start row) that SUCCEEDED
     * @param stepsSkipped its steps that were SKIPPED
     * @param stepsTotal its steps
     * @param durationMs wall-clock time from its first step's start to its last row's finish (cleanup included), or
     *     0 when not run
     */
    public record Scenario(String name, String verdict, int stepsPassed, int stepsSkipped, int stepsTotal,
            long durationMs) {
        /** A scenario with no step counts or duration yet. */
        public Scenario(String name, String verdict) {
            this(name, verdict, 0, 0, 0, 0);
        }
    }

    /**
     * One repayment installment as the run read it back.
     *
     * @param number 1-based installment number
     * @param status PAID, UNPAID, ...
     * @param paid total paid
     * @param due total due
     * @param dueDate due date (yyyy-MM-dd), or empty when the run did not record it
     */
    public record Installment(int number, String status, String paid, String due, String dueDate) {
    }

    /**
     * One onboarding check.
     *
     * @param name what is checked
     * @param covered COVERED, DONE BY LPG (its confirm made no call, as LPG confirmed on approval), PARTLY RUN, NOT RUN
     *     or FAILED
     */
    public record Check(String name, String covered) {
    }

    /** The report for {@code state}, from a run that did not end on the error path. */
    public static RunReport from(RunState state, ReportMeta meta) {
        return from(state, meta, false);
    }

    /**
     * The report for {@code state}.
     *
     * @param afterError the run ended on the error path (CleanupAfterError); the verdict is then at best FAILED
     */
    public static RunReport from(RunState state, ReportMeta meta, boolean afterError) {
        boolean cleanupOnly = meta.execution().cleanupOnly();
        List<StepResult> results = cleanupOnly ? ownCleanup(state.results()) : state.results();
        List<Row> steps = new ArrayList<>();
        List<Row> cleanup = new ArrayList<>();
        Map<String, String> status = new LinkedHashMap<>();
        String run = Objects.requireNonNullElse(meta.execution().runName(), ErrorHints.RUN);
        String planned = meta.execution().scenario().orElse(StepPlan.HAPPY);
        String current = cleanupOnly ? "" : StepPlan.isScenario(planned) ? StepPlan.scenarioOrder(planned).get(0)
                : StepPlan.HAPPY;
        for (StepResult r : results) {
            Optional<String> started = ScenarioStart.scenarioOf(r.step());
            if (started.isPresent() && !cleanupOnly) {
                current = started.get();
            }
            if (ScenarioStart.hidden(r.step(), r.status())) {
                continue;
            }
            String hint = r.isFailed() ? ErrorHints.hint(r.step(), r.message()).replace(ErrorHints.RUN, run)
                    .replace(ErrorHints.MERCHANT_INDEX, merchantIndex(meta)) : "";
            Row row = new Row(r.step(), r.status(), new Detail(r.durationMs(), Objects.requireNonNullElse(r.id(), ""),
                    Objects.requireNonNullElse(r.message(), ""), Objects.requireNonNullElse(r.at(), ""), hint),
                    current);
            (r.isCleanup() ? cleanup : steps).add(row);
            if (!stopped(row)) {
                // A step run in several scenarios counts its strongest outcome; a stopped execution's row is no
                // step's failure.
                status.merge(r.step(), r.status(), RunReport::stronger);
            }
        }
        Optional<Row> failure = steps.stream().filter(r -> FAILED.equals(r.status())).findFirst();
        // A run from an id runs one stage of one scenario and cleans nothing up: it passes when nothing failed.
        boolean fromId = state.fromId() != null && !cleanupOnly;
        String idVerdict = afterError || state.hasFailed() || state.results().stream().anyMatch(StepResult::isFailed)
                ? FAILED : PASSED;
        List<Scenario> scenarios = cleanupOnly ? List.of()
                : (fromId ? List.of(new Scenario(planned, idVerdict)) : scenarios(state, afterError, planned)).stream()
                        .map(sc -> counted(sc, steps, cleanup)).toList();
        String verdict = fromId ? idVerdict : verdict(state, meta, afterError, scenarios, cleanup);
        Optional<IdRun> idRun = fromId ? IdRun.of(state, run, planned, PASSED.equals(verdict),
                seller(meta.execution().input().get("merchantIndex")).orElse(null)) : Optional.empty();
        return new RunReport(meta, verdict, failure, new Rows(List.copyOf(steps), List.copyOf(cleanup)), scenarios,
                new Evidence(installments(results), coverage(status, results.stream().anyMatch(RunReport::noCall)),
                        idRun, terms(state, meta, fromId)));
    }

    /**
     * A cleanupOnly run's own rows: its last {@code CleanupOnly} row and the action rows right before it, not rows
     * carried over in a pasted input state.
     */
    private static List<StepResult> ownCleanup(List<StepResult> results) {
        int end = results.size() - 1;
        while (end >= 0 && !StepPlan.CLEANUP_ONLY.equals(results.get(end).step())) {
            end--;
        }
        if (end < 0) {
            return results;
        }
        int start = end;
        while (start > 0 && results.get(start - 1).step().startsWith(StepResult.CLEANUP_ACTION)) {
            start--;
        }
        return results.subList(start, end + 1);
    }

    /** Whether {@code row} is the one added for an execution that stopped (aborted or timed out). */
    public static boolean stopped(Row row) {
        return ErrorHints.stopped(row.message());
    }

    /** {@code sc} with its step counts and duration, from the rows tagged with its name. */
    private static Scenario counted(Scenario sc, List<Row> steps, List<Row> cleanup) {
        List<Row> own = steps.stream().filter(r -> sc.name().equals(r.scenario())
                && ScenarioStart.scenarioOf(r.name()).isEmpty() && !stopped(r)).toList();
        int passed = (int) own.stream().filter(r -> StepResult.SUCCEEDED.equals(r.status())).count();
        int skipped = (int) own.stream().filter(r -> StepResult.SKIPPED.equals(r.status())).count();
        Instant first = null;
        Instant last = null;
        for (Row r : concat(steps, cleanup)) {
            if (!sc.name().equals(r.scenario()) || r.at().isEmpty()) {
                continue;
            }
            Instant end = Instant.parse(r.at());
            Instant start = end.minusMillis(r.durationMs());
            first = first == null || start.isBefore(first) ? start : first;
            last = last == null || end.isAfter(last) ? end : last;
        }
        long duration = first == null ? 0 : Duration.between(first, last).toMillis();
        // A planned scenario with rows (its Preflight) that never started did not pass.
        String verdict = NOT_RUN.equals(sc.verdict()) && !own.isEmpty() ? FAILED : sc.verdict();
        return new Scenario(sc.name(), verdict, passed, skipped, own.size(), duration);
    }

    private static List<Row> concat(List<Row> a, List<Row> b) {
        List<Row> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    private static final List<String> STRENGTH = List.of(StepResult.FAILED, StepResult.SUCCEEDED, StepResult.SKIPPED);

    private static String stronger(String a, String b) {
        return STRENGTH.indexOf(b) < STRENGTH.indexOf(a) ? b : a;
    }

    /** Wall-clock time of the run, start to stop. */
    public Duration elapsed() {
        ReportMeta.Execution e = meta.execution();
        return e.start() == null || e.end() == null ? Duration.ZERO : Duration.between(e.start(), e.end());
    }

    /** At best PASSED (CLEAN for cleanupOnly), and only when every planned scenario ran and cleaned up. */
    static String verdict(RunState state, ReportMeta meta, boolean afterError, List<Scenario> scenarios,
            List<Row> cleanup) {
        if (state.hasCleanupFailed()) {
            return CLEANUP_FAILED;
        }
        if (meta.execution().cleanupOnly()) {
            // Rows carried over from the failed run are not this cleanup's; an unfinished cleanup is not clean.
            return afterError ? CLEANUP_FAILED : CLEAN;
        }
        boolean anyFailed = state.results().stream().anyMatch(StepResult::isFailed);
        boolean complete = !scenarios.isEmpty() && scenarios.stream().allMatch(sc -> cleanup.stream()
                .anyMatch(r -> sc.name().equals(r.scenario()) && StepPlan.CLEANUP.equals(r.name())));
        return afterError || state.hasFailed() || anyFailed || !complete ? FAILED : PASSED;
    }

    /**
     * The scenarios in run order with their verdicts; the last one started also takes the run's outcome, and planned
     * ones that never started are {@link #NOT_RUN}.
     */
    static List<Scenario> scenarios(RunState state, boolean afterError, String scenario) {
        Map<String, Boolean> ownFailure = new LinkedHashMap<>();
        String current = null;
        for (StepResult r : state.results()) {
            Optional<String> started = ScenarioStart.scenarioOf(r.step());
            if (started.isPresent()) {
                current = started.get();
                ownFailure.put(current, false);
            } else if (current != null && r.isFailed()) {
                ownFailure.put(current, true);
            }
        }
        String last = current;
        List<Scenario> out = new ArrayList<>();
        ownFailure.forEach((name, failed) -> out.add(new Scenario(name,
                scenarioVerdict(failed, name.equals(last), state, afterError))));
        String planned = Objects.requireNonNullElse(scenario, StepPlan.HAPPY);
        if (StepPlan.isScenario(planned)) {
            StepPlan.scenarioOrder(planned).stream().filter(name -> !ownFailure.containsKey(name))
                    .forEach(name -> out.add(new Scenario(name, NOT_RUN)));
        }
        return List.copyOf(out);
    }

    private static String scenarioVerdict(boolean ownFailure, boolean last, RunState state, boolean afterError) {
        if (last && state.hasCleanupFailed()) {
            return CLEANUP_FAILED;
        }
        if (ownFailure || last && (afterError || state.hasFailed())) {
            return FAILED;
        }
        return PASSED;
    }

    /** The installments in VerifyRepaymentSchedule's message, such as {@code 1 PAID 10/10 due 2026-12-02; ...}. */
    private static List<Installment> installments(List<StepResult> results) {
        return results.stream()
                .filter(r -> "VerifyRepaymentSchedule".equals(r.step()) && StepResult.SUCCEEDED.equals(r.status())
                        && r.message() != null)
                .findFirst()
                .map(r -> Arrays.stream(r.message().split("; ")).map(RunReport::installment)
                        .flatMap(Optional::stream).toList())
                .orElse(List.of());
    }

    /** LPG's id form, {@code <prefix><type>.<cc>.<id>}, with the SDK's id characters. */
    public static final Pattern LPG_ID = Pattern.compile(Pattern.quote("amzn1.lending.") + "[a-z]{1,32}\\.[a-z]{2}"
            + "\\.[A-Za-z0-9._-]{1,128}");
    private static final Pattern INSTALLMENT = Pattern.compile(
            "(\\d+) (\\S+) (\\S+)/(\\S+)(?: due (\\d{4}-\\d{2}-\\d{2}))?");

    static Optional<Installment> installment(String part) {
        Matcher m = INSTALLMENT.matcher(part.trim());
        return m.matches() ? Optional.of(new Installment(Integer.parseInt(m.group(1)), m.group(2), m.group(3),
                m.group(4), Objects.requireNonNullElse(m.group(5), ""))) : Optional.empty();
    }

    private static List<Check> coverage(Map<String, String> status, boolean confirmedByLpg) {
        return List.of(
                check("Credentials, role, API key and allowlisting (preflight; keys are checked by the first create)",
                        status, "Preflight"),
                check("Offer created and inquired", status, "CreateOffer", "InquireOffer"),
                byLpg(confirmedByLpg, check("Application lifecycle (create, receive, approve, confirm)", status,
                        "CreateApplication", "ReceiveApplication", "ApproveApplication",
                        status.containsKey("LockAccountAndConfirm") ? "LockAccountAndConfirm" : "ConfirmApplication")),
                byLpg(confirmedByLpg, check("Account lock (lock, confirm)", status, "LockAccountAndConfirm",
                        "ConfirmAccountLock")),
                check("Credit approval created", status, "CreateCreditApproval"),
                check("Loan created", status, StepPlan.CREATE_LOAN),
                check("Repayment schedule upload and update", status, "CreateRepaymentSchedule", "PayInstallment",
                        "VerifyRepaymentSchedule"),
                check("Loan data reported", status, "ReportLoanData"),
                check("Application rejected by the lender (reject scenario)", status, "RejectApplication",
                        "VerifyRejected"),
                check("Application withdrawn by the seller (abandon scenario)", status, "AbandonApplication",
                        "VerifyAbandoned"),
                closeCheck(status));
    }

    private static Check check(String name, Map<String, String> status, String... steps) {
        boolean ran = false;
        for (String step : steps) {
            String s = status.get(step);
            if (StepResult.FAILED.equals(s)) {
                return new Check(name, FAILED);
            }
            if (s == null || StepResult.SKIPPED.equals(s)) {
                return new Check(name, ran ? PARTLY_RUN : NOT_RUN);
            }
            ran = true;
        }
        return new Check(name, COVERED);
    }

    /**
     * A confirm (or lock-and-confirm) row that made no call, as LPG confirmed on approval; read from the rows, as a test's
     * next scenario starts with fresh flags.
     */
    private static boolean noCall(StepResult r) {
        return List.of("ConfirmApplication", "LockAccountAndConfirm").contains(r.step())
                && Objects.requireNonNullElse(r.message(), "").contains(ApproveApplication.DONE_BY_LPG);
    }

    /** {@code check} as DONE BY LPG, not COVERED, when its confirm made no call. */
    private static Check byLpg(boolean confirmedByLpg, Check check) {
        return confirmedByLpg && COVERED.equals(check.covered()) ? new Check(check.name(), DONE_BY_LPG) : check;
    }

    /** COVERED once the loan and credit approval read closed; FAILED when any cleanup row failed. */
    private static Check closeCheck(Map<String, String> status) {
        String name = "Resources closed and verified (loan, credit approval, application, lock)";
        List<String> cleanup = status.entrySet().stream().filter(e -> StepResult.isCleanupStep(e.getKey()))
                .map(Map.Entry::getValue).toList();
        List<String> verified = status.entrySet().stream()
                .filter(e -> e.getKey().startsWith(StepResult.CLEANUP_ACTION + "verify")
                        && StepResult.SUCCEEDED.equals(e.getValue())).map(Map.Entry::getKey).toList();
        String covered = cleanup.contains(StepResult.FAILED) ? FAILED
                : verified.containsAll(List.of("Cleanup.verifyLoan", "Cleanup.verifyCreditApproval")) ? COVERED
                : verified.isEmpty() ? NOT_RUN : PARTLY_RUN;
        return new Check(name, covered);
    }

    /** {@code report.json}: the report as plain JSON values, maps and lists, {@code schemaVersion} first. */
    public Map<String, Object> json() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", SCHEMA_VERSION);
        out.put("verdict", verdict);
        out.put("partnerCode", meta.product().partnerCode());
        out.put("marketplace", meta.product().marketplace());
        out.put("productCode", meta.product().productCode());
        out.put("currency", meta.product().currency());
        out.put("endpoint", meta.product().endpoint());
        out.put("endpointHost", meta.product().endpointHost());
        ReportMeta.Execution execution = meta.execution();
        out.put("run", execution.runName());
        out.put("test", execution.test());
        out.put("executionArn", execution.arn());
        out.put("account", execution.account());
        out.put("region", execution.region());
        out.put("input", shownInput(execution.input()));
        out.put("cleanupOnly", execution.cleanupOnly());
        out.put("start", Objects.toString(execution.start(), null));
        out.put("end", Objects.toString(execution.end(), null));
        out.put("elapsedSeconds", elapsed().toSeconds());
        out.put("runnerVersion", meta.build().runnerVersion());
        out.put("sdkVersion", meta.build().sdkVersion());
        out.put("codeKey", meta.build().codeKey());
        out.put("scope", SCOPE);
        out.put("terms", evidence.terms().map(RunReport::termsJson).orElse(null));
        out.put("failure", failure.orElse(null));
        out.put("problems", Problems.of(this).stream().map(Problems.Problem::json).toList());
        out.put("scenarios", scenarios);
        out.put("repayments", repayments());
        out.put("steps", steps());
        out.put("cleanup", cleanup());
        // A run from an id runs one stage, with done steps passing through: the onboarding check list is no measure.
        out.put("coverage", idRun().isPresent() ? List.of() : coverage());
        idRun().ifPresent(id -> {
            out.put("idRun", id.json());
            out.put("open", id.openJson());
            out.put("next", id.next());
            out.put("cleanupCommand", id.cleanupCommand());
        });
        return out;
    }

    /**
     * The terms the run chose; for a test that ended before its offer recorded them, its own (its offer sends those);
     * none for a cleanup, or a run from an id that chose none.
     */
    private static Optional<ChosenTerms> terms(RunState state, ReportMeta meta, boolean fromId) {
        if (meta.execution().cleanupOnly()) {
            return Optional.empty();
        }
        if (state.terms() != null || fromId) {
            return Optional.ofNullable(state.terms());
        }
        try {
            return Optional.of(ChosenTerms.given(RunParameters.from(meta.execution().input())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The chosen terms as report.json gives them: the values, each one's source, and the line the PDF shows. */
    private static Map<String, Object> termsJson(ChosenTerms terms) {
        Map<String, Object> json = new LinkedHashMap<>(Support.mapper().convertValue(terms.values(), Map.class));
        json.put("from", terms.from());
        json.put("line", terms.line());
        return json;
    }

    /** The run's merchantIndex as a hint names it: 0 when the run did not set one. */
    static String merchantIndex(ReportMeta meta) {
        return String.valueOf(meta.execution().input().getOrDefault("merchantIndex", 0));
    }

    /**
     * A run's input as the report shows it: a run from an id's {@code id} only in LPG's id form, as a value pasted
     * there could be a key or a token.
     */
    static Map<String, Object> shownInput(Map<String, Object> input) {
        Map<String, Object> shown = new LinkedHashMap<>(input);
        Object id = input.get("id");
        if (id != null && !lpgId(String.valueOf(id))) {
            shown.put("id", "(not shown)");
        }
        Object expect = input.get("expectStage");
        if (expect != null && !"".equals(expect) && !Domain.STAGES.contains(String.valueOf(expect))) {
            shown.put("expectStage", "(not shown)");
        }
        return shown;
    }

    /**
     * The merchantIndex an execution was started with, read as the runner reads it (spaces around it stripped); empty
     * when it gave none, or one that is no number.
     */
    public static Optional<Integer> seller(Object given) {
        try {
            return Optional.ofNullable(given).map(g -> Integer.valueOf(g.toString().strip()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Whether {@code id} has LPG's id form. */
    static boolean lpgId(String id) {
        return LPG_ID.matcher(id).matches();
    }
}
