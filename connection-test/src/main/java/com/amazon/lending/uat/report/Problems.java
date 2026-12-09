/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.report.FailureCategory.AMAZON_SIDE;
import static com.amazon.lending.uat.report.FailureCategory.CLEANUP_NEEDED;
import static com.amazon.lending.uat.report.FailureCategory.PARTNER_DATA;
import static com.amazon.lending.uat.report.FailureCategory.PARTNER_SETUP;
import static com.amazon.lending.uat.report.FailureCategory.REFUSED;
import static com.amazon.lending.uat.report.FailureCategory.UNCLASSIFIED;

import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.ErrorTexts;
import com.amazon.lending.uat.steps.FieldHints;
import com.amazon.lending.uat.steps.Preflight;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.TestCase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A run's problems, one per thing to do: the cleanup a seller needs first, then the failure. The PDF draws each as a
 * "What to do next" card; report.json lists them as {@code problems}.
 */
public final class Problems {
    /**
     * One thing to do.
     *
     * @param tag whose move it is
     * @param title what went wrong, in plain words
     * @param action what to do about it
     * @param open what may be left on the seller
     * @param source where it went wrong
     */
    public record Problem(FailureCategory tag, String title, Action action, Open open, Source source) {
        /**
         * What to do.
         *
         * @param howToFix what to do, in words
         * @param command the command to type, or empty
         * @param why why cleanup is needed (a stopped run, or a scenario whose cleanup did not run), or empty
         */
        public record Action(String howToFix, String command, String why) {
            /** Just the words: no command, no cleanup reason. */
            static Action of(String howToFix) {
                return new Action(howToFix, "", "");
            }
        }

        /**
         * What may be left on the seller.
         *
         * @param stillOpen what cleanup found still open or could not verify, as {@code Loan <id> (ACTIVE)}
         * @param mayBeOpen what a run whose cleanup did not run created, as {@code Loan <id>}
         */
        public record Open(List<String> stillOpen, List<String> mayBeOpen) {
            static final Open NONE = new Open(List.of(), List.of());
        }

        /**
         * Where it went wrong.
         *
         * @param step the step, in plain words
         * @param error LPG's or the runner's error: the message, its HTTP status (or empty) and request id (or empty)
         * @param resourceId the id the step worked on, or empty
         * @param at when the step ended (ISO-8601), or empty
         */
        public record Source(String step, Error error, String resourceId, String at) {
            static final Source NONE = new Source("", Error.NONE, "", "");
        }

        public String howToFix() {
            return action.howToFix();
        }

        public String command() {
            return action.command();
        }

        public String why() {
            return action.why();
        }

        public List<String> stillOpen() {
            return open.stillOpen();
        }

        public List<String> mayBeOpen() {
            return open.mayBeOpen();
        }

        public String step() {
            return source.step();
        }

        public Error error() {
            return source.error();
        }

        public String resourceId() {
            return source.resourceId();
        }

        public String at() {
            return source.at();
        }

        /** The problem as plain JSON values, every key always present. */
        public Map<String, Object> json() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tag", tag.tag());
            out.put("title", title);
            out.put("howToFix", howToFix());
            out.put("command", command());
            out.put("why", why());
            out.put("stillOpen", stillOpen());
            out.put("mayBeOpen", mayBeOpen());
            out.put("step", step());
            out.put("message", error().message());
            out.put("status", error().status());
            out.put("requestId", error().requestId());
            out.put("resourceId", resourceId());
            out.put("time", at());
            return out;
        }
    }

    /** An error's message, HTTP status and request id. */
    public record Error(String message, String status, String requestId) {
        static final Error NONE = new Error("", "", "");

        /** {@code <message> · HTTP <status> · request id <id>}, leaving out the parts it lacks. */
        public String line() {
            return message + (status.isEmpty() ? "" : " · HTTP " + status) + (requestId.isEmpty() ? ""
                    : " · request id " + requestId);
        }

        /** The error in a failure description; a timeout says so in words. */
        static Error of(String description) {
            return of("", description);
        }

        /**
         * The error in {@code step}'s failure {@code description}: a retried call's first answer only, and a Preflight
         * error without the probe's field names (LPG names the probe's offerId, which the partner never sent).
         */
        static Error of(String step, String description) {
            Optional<ErrorParts> parts = ErrorParts.parse(description);
            if (parts.isEmpty()) {
                // A retry's first try only: "outcome unknown after a retry (<first>, then <second>)".
                String first = firstAnswer(description);
                first += ")".repeat((int) Math.max(0, count(first, '(') - count(first, ')')));
                return new Error(first.contains("SocketTimeoutException") ? "No answer in time (" + first + ")"
                        : first, "", "");
            }
            ErrorParts e = parts.get();
            String text = firstAnswer(e.text());
            if (StepPlan.PREFLIGHT.equals(step)) {
                text = text.replaceFirst("^illegalArguments=\\[[^]]*]\\s*", "");
            }
            text = text.startsWith("message=") ? text.substring("message=".length()) : text;
            String said = !text.isEmpty() ? text : e.code().isEmpty() ? e.type() : e.code();
            // The runner treats an unknown-product or bad-token answer as definite, whatever the retry thought.
            String lead = definite(text) ? "" : e.lead();
            return new Error((lead.isEmpty() ? "" : lead + ": ") + said, e.status(), e.requestId());
        }
    }

    /** The resource each create step makes, newest first: what a run that did not clean up may have left open. */
    static final Map<String, String> CREATES = new LinkedHashMap<>();

    static {
        CREATES.put(StepPlan.CREATE_LOAN, noun(Domain.LOAN_ID));
        CREATES.put("CreateCreditApproval", noun(Domain.CREDIT_APPROVAL_ID));
        CREATES.put("LockAccountAndConfirm", noun(Domain.ACCOUNT_LOCK_ID));
        CREATES.put("CreateApplication", noun(Domain.APPLICATION_ID));
        CREATES.put("CreateOffer", noun(Domain.OFFER_ID));
    }

    /** The resource an id field names, as a card's noun: {@code Credit approval}. */
    private static String noun(String field) {
        String kind = Domain.KINDS.get(field);
        return Character.toUpperCase(kind.charAt(0)) + kind.substring(1);
    }

    static final String CLEANUP_FIRST = " Do the cleanup above first.";

    private final RunReport report;

    private Problems(RunReport report) {
        this.report = report;
    }

    /** {@code report}'s problems: none for a run that passed, or whose only failure its inputs asked for. */
    public static List<Problem> of(RunReport report) {
        return new Problems(report).all();
    }

    /**
     * The line a run whose failure its inputs asked for gets under its headline, instead of a card: {@code This failure
     * was requested by failAfterStep; cleanup ended clean.}
     */
    public static Optional<String> requested(RunReport report) {
        return report.failure().filter(r -> ErrorHints.forced(r.message())).map(r -> "This failure was requested by "
                + (r.message().startsWith("loseAnswerAfterStep") ? "loseAnswerAfterStep" : "failAfterStep")
                + new Problems(report).cleanupWords());
    }

    /** How the requested line ends: what the cleanup did, said only when known. */
    private String cleanupWords() {
        if (cleanupProblem().isPresent()) {
            return "; cleanup did not end clean (see below).";
        }
        boolean clean = report.scenarios().stream().filter(sc -> !RunReport.NOT_RUN.equals(sc.verdict()))
                .allMatch(sc -> cleanupResult(report, sc.name()).filter(r -> StepResult.SUCCEEDED.equals(r.status()))
                        .isPresent());
        return clean ? "; cleanup ended clean." : ".";
    }

    private List<Problem> all() {
        List<Problem> out = new ArrayList<>();
        if (RunReport.PASSED.equals(report.verdict()) || RunReport.CLEAN.equals(report.verdict())) {
            return out;
        }
        // A run from an id cleans nothing up on purpose: what it left open is its report's Open now, not a card.
        if (report.idRun().isEmpty()) {
            cleanupProblem().ifPresent(out::add);
        }
        Optional<RunReport.Row> failure = report.failure().filter(r -> !RunReport.stopped(r));
        failure.filter(r -> !ErrorHints.forced(r.message())).ifPresent(r -> out.add(failureProblem(r, !out.isEmpty())));
        Optional<RunReport.Row> stop = stop(report);
        if (out.isEmpty() && stop.isPresent() && report.idRun().isPresent()) {
            // A run from an id cleans nothing up, stopped or not: what it left is its Open now.
            String command = report.idRun().get().cleanupCommand();
            String what = "A run from an id cleans nothing up: see Open now for what it left, yours included"
                    + (command.isEmpty() ? "." : ", and close it with the command below.");
            out.add(new Problem(command.isEmpty() ? UNCLASSIFIED : CLEANUP_NEEDED, "The run was stopped ("
                    + stop.get().message().substring("execution ".length()) + ")", new Problem.Action(what, command,
                    ""), new Problem.Open(List.of(), unrecorded()), new Problem.Source(PdfReport.label(stop.get()),
                    Error.NONE, "", stop.get().at())));
        }
        if (out.isEmpty() && stop.isPresent()) {
            // Stopped after its cleanup: nothing it made is open.
            out.add(new Problem(UNCLASSIFIED, "The run was stopped (" + stop.get().message().substring(
                    "execution ".length()) + ")", Problem.Action.of("Its cleanup had already run, so nothing it created"
                    + " is open: rerun the test."), Problem.Open.NONE, new Problem.Source(PdfReport.label(stop.get()),
                    Error.NONE, "", stop.get().at())));
        }
        if (out.isEmpty() && failure.filter(r -> ErrorHints.forced(r.message())).isEmpty()) {
            out.add(new Problem(UNCLASSIFIED, "The run did not pass", Problem.Action.of(UNCLASSIFIED.action()),
                    Problem.Open.NONE, Problem.Source.NONE));
        }
        return out;
    }

    private Problem failureProblem(RunReport.Row row, boolean cleanupFirst) {
        FailureCategory tag = FailureCategory.of(row.name(), row.message(), createdBefore(row));
        // The hint as today's rules give it: the same as the row's own for a fresh report, and today's for a stored
        // report.json rendered again.
        String known = ErrorHints.hint(row.name(), row.message()).replace(ErrorHints.RUN, runName())
                .replace(ErrorHints.MERCHANT_INDEX, RunReport.merchantIndex(report.meta()));
        String refused = row.message().startsWith(REFUSED) ? row.message().substring(REFUSED.length())
                : "";
        String hint = !refused.isEmpty() ? Character.toUpperCase(refused.charAt(0)) + refused.substring(1)
                + (refused.contains("./uat.sh") ? "" : ".")
                : known.isEmpty() || ErrorHints.retryOnly(known) ? tag.action() : known;
        if (refused.isEmpty() && known.isEmpty() && tag == CLEANUP_NEEDED) {
            // The card has no command: say what to run.
            hint = ErrorHints.ACTIVE_LOAN.replace(ErrorHints.RUN, runName());
        } else if (ErrorHints.retryOnly(known) && lostAnswer(row.message()) && mayHaveCreated(row)) {
            String noun = CREATES.get(row.name()).toLowerCase(Locale.ROOT);
            hint = "LPG may have created the " + noun + " without answering" + ("offer".equals(noun)
                    ? ": it ends when it expires, and " + Domain.OFFER_NO_BLOCK + ", so rerun (" + Domain.OFFER_REFUSED
                    + ")."
                    : row.message().startsWith(ErrorHints.ANSWER_LOST)
                    ? ", and cleanup finds it through its application: check that the cleanup ended CLEAN, then"
                    + " rerun."
                    : ", and the run has no id for it: rerun, and if the seller is refused, use another seller.");
        }
        String step = PdfReport.label(row) + (report.scenarios().size() > 1 ? ", " + scenarioTitle(row.scenario())
                : "");
        // A run from an id has no cleanup card: a create that may have made something without an id is said here.
        return new Problem(tag, title(row, tag), Problem.Action.of(hint + (cleanupFirst ? CLEANUP_FIRST : "")),
                new Problem.Open(List.of(), report.idRun().isPresent() ? unrecorded() : List.of()),
                new Problem.Source(step, Error.of(row.name(), row.message()), row.id(), row.at()));
    }

    /**
     * Whether a step before {@code row} in its scenario created something (a repayment schedule too): then a 404 is
     * about the run's own.
     */
    private boolean createdBefore(RunReport.Row row) {
        return report.steps().subList(0, Math.max(0, report.steps().indexOf(row))).stream()
                .anyMatch(r -> row.scenario().equals(r.scenario()) && (CREATES.containsKey(r.name())
                        || "CreateRepaymentSchedule".equals(r.name())) && StepResult.SUCCEEDED.equals(r.status()));
    }

    /** What the run's create steps may have made without recording an id, as {@code Loan (id not recorded)}. */
    private List<String> unrecorded() {
        return report.scenarios().stream().flatMap(sc -> created(sc.name()).stream())
                .filter(s -> s.endsWith("(id not recorded)")).toList();
    }

    private static final Pattern STATE = Pattern.compile("Resource (\\w+) is in invalid (\\w+) state");

    /** What went wrong, in plain words, from the error; else {@code "<step>" failed}. */
    static String title(RunReport.Row row, FailureCategory tag) {
        String m = row.message();
        int status = FailureCategory.status(m);
        Matcher state = STATE.matcher(m);
        if (m.startsWith(REFUSED)) {
            return "That id can't start a run";
        }
        if (ErrorHints.has(m, ErrorTexts.STS_INVALID_KEY, ErrorTexts.STS_UNRECOGNIZED)) {
            return "Your AWS access key was rejected";
        }
        if (ErrorHints.has(m, ErrorTexts.STS_BAD_SIGNATURE)) {
            return "Your AWS secret key was rejected";
        }
        if (ErrorHints.has(m, ErrorTexts.STS_EXPIRED)) {
            return "Your AWS credentials have expired";
        }
        if (m.startsWith(Preflight.STS_CALL_FAILED)) {
            return "AWS STS did not answer";
        }
        if (ErrorHints.has(m, ErrorTexts.FROM_STS) && ErrorHints.stsBusy(m)) {
            return "AWS STS was busy";
        }
        if (ErrorHints.has(m, "AssumeRole")) {
            return "Your IAM user could not assume the role in your secret";
        }
        if (ErrorHints.has(m, ErrorTexts.STS_ACCESS_DENIED) && tag == PARTNER_SETUP) {
            return "AWS denied your IAM user access";
        }
        if (tag == PARTNER_SETUP && ErrorHints.refusedSetting(row.name(), m)) {
            String hint = ErrorHints.hint(row.name(), m);
            return ErrorHints.REPAYMENT_RATE.equals(hint) ? "Your product is priced by a repayment rate"
                    : "LPG refused the " + (ErrorHints.LOCK_NOT_ALLOWED.equals(hint) ? StepPlan.ACCOUNT_LOCK_OPTION
                    : FieldHints.setting(m).orElseThrow()) + " this run sent";
        }
        if (m.startsWith("IllegalArgumentException") && tag == PARTNER_SETUP) {
            return ErrorHints.runnerRefused(m) ? "A run option or uat.config setting was refused"
                    : "Your secret has a problem";
        }
        if ("CreateOffer".equals(row.name()) && ErrorHints.has(m, ErrorTexts.BAD_TOKEN_FORMAT)) {
            return "LPG could not read the merchant token";
        }
        if (ErrorHints.has(m, ErrorTexts.PRODUCT_NOT_FOUND)) {
            return "LPG does not know your product in this currency";
        }
        if (ErrorHints.has(m, ErrorTexts.OTHER_MARKETPLACE)) {
            return "Your marketplace and the endpoint do not match";
        }
        if (ErrorHints.has(m, ErrorTexts.TOKEN_NOT_KNOWN) || ErrorHints.tokenRefused(row.name(), m)) {
            return "The merchant token was not accepted";
        }
        if (ErrorHints.has(m, ErrorTexts.NO_PAYMENT_ACCOUNT)) {
            return "The test seller has no deposit account";
        }
        if (ErrorHints.has(m, "SocketTimeoutException")) {
            return "The test endpoint timed out";
        }
        if (ErrorHints.has(m, "States.Timeout")) {
            return "The step ran out of time";
        }
        if (status == 429) {
            return "The test endpoint was busy (throttled)";
        }
        if (status >= 500) {
            return "The test endpoint had a server error";
        }
        if (ErrorHints.has(m, ErrorTexts.ACTIVE_LOAN)) {
            return "The seller still has an active loan";
        }
        if (state.find()) {
            return "OFFER".equals(state.group(1)) && "CreateApplication".equals(row.name())
                    ? "The offer wasn't ready for an application"
                    : "The " + state.group(1).toLowerCase(Locale.ROOT).replace('_', ' ') + " was in the wrong state ("
                            + state.group(2) + ")";
        }
        if (ErrorHints.has(m, ErrorTexts.OFFER_EXPIRED)) {
            return "The offer expired";
        }
        if (tag == AMAZON_SIDE && (ErrorHints.has(m, ErrorTexts.NOT_FOUND_IN) || status == 404)) {
            return "LPG could not find what this run just created";
        }
        if (status == 404) {
            return "LPG could not find the resource";
        }
        if (status == 401 || status == 403 && tag == PARTNER_SETUP || ErrorHints.hasIgnoreCase(m, "jose", "decrypt",
                "signature", "invalidkey")) {
            return "LPG did not accept your credentials, keys or API key";
        }
        if (ErrorHints.has(m, ErrorTexts.FAILED_VALIDATION)) {
            return "LPG refused the request's data";
        }
        return "\"" + PdfReport.label(row) + "\" failed";
    }

    /** A check's reading, such as {@code loan=ACTIVE still open}. */
    private static final Pattern VERIFIED = PdfReport.READING;

    private static final Set<String> CLEANUP_ROWS = Set.of(StepPlan.CLEANUP, StepPlan.CLEANUP_ONLY);

    /** The cleanup the seller needs, when a cleanup failed or a scenario that ran had none. */
    Optional<Problem> cleanupProblem() {
        List<String> notCleaned = report.scenarios().stream().filter(sc -> !RunReport.NOT_RUN.equals(sc.verdict())
                && cleanupResult(report, sc.name()).isEmpty()).map(RunReport.Scenario::name).toList();
        List<RunReport.Row> failed = report.cleanup().stream().filter(r -> StepResult.FAILED.equals(r.status())
                && !RunReport.stopped(r)).toList();
        if (failed.isEmpty() && notCleaned.isEmpty() && !RunReport.CLEANUP_FAILED.equals(report.verdict())) {
            return Optional.empty();
        }
        Optional<RunReport.Row> stop = stop(report);
        String why = stop.map(r -> "The run was stopped (" + r.message().substring("execution ".length())
                + ") during \"" + PdfReport.label(r) + "\", before its cleanup " + (StepResult.isCleanupStep(r.name())
                ? "finished." : "ran.")).orElse(notCleaned.isEmpty() ? ""
                : "Cleanup did not run for the " + String.join(", ", notCleaned.stream().map(this::scenarioWords)
                        .toList()) + ".");
        List<String> mayBeOpen = notCleaned.stream().flatMap(sc -> created(sc).stream()).toList();
        boolean createdAny = report.steps().stream().anyMatch(r -> notCleaned.contains(r.scenario())
                && mayHaveCreated(r));
        if (stop.isEmpty() && failed.isEmpty() && !createdAny && !RunReport.CLEANUP_FAILED.equals(report.verdict())) {
            // Cleanup did not run, but the run created nothing and was not stopped mid-call.
            return Optional.empty();
        }
        // Each scenario's resources on their own: two scenarios' applications are two resources.
        List<String> stillOpen = new ArrayList<>();
        if (!failed.isEmpty()) {
            report.cleanup().stream().map(RunReport.Row::scenario).distinct().forEach(sc -> PdfReport.resources(
                    report.cleanup().stream().filter(r -> sc.equals(r.scenario())).toList()).values().stream()
                    .filter(PdfReport.Resource::open).forEach(res -> stillOpen.add(PdfReport.resourceText(res))));
        }
        // The error to show: an action's LPG error, else an action's own words; a check's "loan=ACTIVE" is in the list.
        List<RunReport.Row> actions = failed.stream().filter(r -> PdfReport.Action.of(r.name()).isPresent()).toList();
        Optional<RunReport.Row> cause = actions.stream().filter(r -> ErrorParts.parse(r.message()).isPresent())
                .findFirst().or(() -> actions.stream().filter(r -> !VERIFIED.matcher(r.message()).matches())
                        .findFirst()).or(() -> actions.isEmpty() ? failed.stream().findFirst() : Optional.empty());
        String hint = failed.stream().map(r -> ErrorHints.hint(r.name(), r.message()).replace(ErrorHints.RUN, runName()))
                // The card's own action says what not reusing the seller means: that hint would say it again.
                .filter(h -> !h.isEmpty() && !ErrorHints.retryOnly(h) && !ErrorHints.NOT_REUSABLE.equals(h)).findFirst()
                .map(h -> " " + h).orElse("");
        if (stillOpen.isEmpty() && notCleaned.isEmpty() && !failed.isEmpty() && report.cleanup().stream()
                .noneMatch(r -> PdfReport.Action.of(r.name()).isPresent())) {
            // Cleanup refused its input, or stopped, before it acted on anything.
            RunReport.Row first = failed.get(0);
            return Optional.of(new Problem(CLEANUP_NEEDED, "Cleanup stopped before it closed anything", Problem.Action
                    .of("Check the ids it was given (the error says what is wrong), or start it with ./uat.sh cleanup"
                            + " <the failed run's name>, which passes that run's ids; then check that it ends CLEAN."),
                    Problem.Open.NONE, new Problem.Source(PdfReport.label(first), Error.of(first.message()), first.id(),
                            first.at())));
        }
        // "Still open" only when a check read a resource open; a close that was not checked may be open.
        boolean readOpen = report.cleanup().stream().anyMatch(r -> PdfReport.Action.of(r.name()).filter(a ->
                "verify".equals(a.verb())).isPresent() && StepResult.FAILED.equals(r.status())
                && VERIFIED.matcher(r.message()).matches());
        String title = (notCleaned.isEmpty() && readOpen ? "Some test resources are still open"
                : "Some test resources may still be open") + " on " + seller();
        String action = (serverErrors(actions) ? SERVER_ERRORS : "") + (seller().startsWith("seller #")
                ? CLEANUP_NEEDED.action().replace("this seller", "this seller (" + seller() + ")")
                : CLEANUP_NEEDED.action());
        return Optional.of(new Problem(CLEANUP_NEEDED, title, new Problem.Action(action + hint, "./uat.sh cleanup "
                + runName(), why), new Problem.Open(List.copyOf(stillOpen), mayBeOpen), new Problem.Source(cause.map(
                        PdfReport::label).orElse(""), cause.map(r -> Error.of(r.message())).orElse(Error.NONE),
                cause.map(RunReport.Row::id).orElse(""), cause.map(RunReport.Row::at).orElse(""))));
    }

    /** What a cleanup card says first when every failed cleanup call got a server error or throttling. */
    static final String SERVER_ERRORS = "LPG or AWS answered with server errors or was busy: wait a few minutes"
            + " first. ";

    /**
     * Whether every failed cleanup call got a server error or throttling (and there is one). A check that read a
     * resource still open follows from the failed call, so it is not counted.
     */
    private static boolean serverErrors(List<RunReport.Row> actions) {
        List<RunReport.Row> calls = actions.stream().filter(r -> !VERIFIED.matcher(r.message()).matches()).toList();
        return !calls.isEmpty() && calls.stream().allMatch(r -> ErrorHints.serverError(r.name(), r.message()));
    }

    /** The scenario's cleanup row, if its cleanup ran; a stop during it is not its result. */
    static Optional<RunReport.Row> cleanupResult(RunReport report, String scenario) {
        return report.cleanup().stream().filter(r -> scenario.equals(r.scenario())
                && CLEANUP_ROWS.contains(r.name()) && !RunReport.stopped(r)).reduce((a, b) -> b);
    }

    /** The row that says the run was stopped, in its steps or during its cleanup. */
    static Optional<RunReport.Row> stop(RunReport report) {
        return java.util.stream.Stream.concat(report.steps().stream(), report.cleanup().stream())
                .filter(RunReport::stopped).findFirst();
    }

    /** Whether {@code scenario}'s cleanup did not run and it may have left something open on the seller. */
    static boolean leftOpen(RunReport report, String scenario) {
        return cleanupResult(report, scenario).isEmpty() && (stop(report).isPresent() || report.steps().stream()
                .anyMatch(r -> scenario.equals(r.scenario()) && mayHaveCreated(r)));
    }

    /** What a scenario's create steps made, newest first, as {@code Loan <id>}. */
    private List<String> created(String scenario) {
        List<String> out = new ArrayList<>();
        CREATES.forEach((step, noun) -> report.steps().stream().filter(r -> scenario.equals(r.scenario())
                && step.equals(r.name()) && mayHaveCreated(r)).reduce((a, b) -> b).ifPresent(r -> out.add(noun
                + (r.id().isEmpty() ? " (id not recorded)" : " " + r.id()))));
        return out;
    }

    /** Whether {@code message} is a create's failure after an answer that was lost. */
    private static boolean lostAnswer(String message) {
        return message.startsWith(ErrorHints.OUTCOME_UNKNOWN) || message.startsWith(ErrorHints.ANSWER_LOST);
    }

    /**
     * Whether a create row may have left its resource: it succeeded, or it failed after the call (failAfterStep,
     * loseAnswerAfterStep) or without an answer (a timeout, or an outcome unknown after a retry).
     */
    static boolean mayHaveCreated(RunReport.Row r) {
        return CREATES.containsKey(r.name()) && (StepResult.SUCCEEDED.equals(r.status())
                || StepResult.FAILED.equals(r.status()) && (ErrorHints.forced(r.message())
                        || (r.message().contains(ErrorHints.OUTCOME_UNKNOWN) || lostAnswer(r.message()))
                        && !definite(r.message())
                        || r.message().contains("SocketTimeoutException") || r.message().contains("SocketException")));
    }

    /** A retried call's first answer: {@code text} up to ", then ", without a bracket the cut left unopened. */
    static String firstAnswer(String text) {
        int then = text.indexOf(", then ");
        String first = then < 0 ? text : text.substring(0, then);
        while (first.endsWith(")") && count(first, ')') > count(first, '(')) {
            first = first.substring(0, first.length() - 1);
        }
        return first;
    }

    private static long count(String text, char c) {
        return text.chars().filter(ch -> ch == c).count();
    }

    /** An unknown-product or bad-token answer, which the runner treats as a refusal that created nothing. */
    static boolean definite(String message) {
        return ErrorHints.has(message, ErrorTexts.PRODUCT_NOT_FOUND, ErrorTexts.BAD_TOKEN_FORMAT);
    }

    /** The run's seller; a cleanup is given ids, not a seller, so it names none. */
    private String seller() {
        Object index = report.meta().execution().input().get("merchantIndex");
        return index == null && report.meta().execution().cleanupOnly() ? "the seller"
                : "seller #" + Objects.requireNonNullElse(index, "0");
    }

    private String runName() {
        return Objects.requireNonNullElse(report.meta().execution().runName(), ErrorHints.RUN);
    }

    private boolean lockTest() {
        return TestCase.ACCOUNT_LOCK.testName().equals(report.meta().execution().test());
    }

    private String scenarioTitle(String name) {
        return lockTest() && StepPlan.HAPPY.equals(name) ? "Account lock" : PdfReport.scenarioLabel(name);
    }

    private String scenarioWords(String scenario) {
        return lockTest() && StepPlan.HAPPY.equals(scenario) ? TestCase.ACCOUNT_LOCK.testName() + " test"
                : PdfReport.scenarioLabel(scenario).toLowerCase(Locale.ROOT) + " scenario";
    }

    /**
     * An error split from a failure description such as {@code LPGInvalidRequestException status=400 ...}, also
     * inside a longer one ({@code Preflight failed: LPG call (...)}).
     */
    record ErrorParts(String lead, String type, String status, String code, String requestId, String text) {
        private static final List<String> NOT_THE_ERROR = List.of("retried:", "answer lost:", "refused:", ", then ");
        private static final Pattern FORMAT = Pattern.compile("(\\w+)(?: from STS)? status=(\\d+)(?: code=([^\\s),;]+))?"
                + "(?: (?:requestId|apigwId)=([^\\s),;]+))?(?: (.*))?", Pattern.DOTALL);

        /** The error in {@code message}; empty when it has none, or only one a retry got past. */
        static Optional<ErrorParts> parse(String message) {
            Matcher m = FORMAT.matcher(message);
            if (!m.find()) {
                return Optional.empty();
            }
            String before = message.substring(0, m.start());
            // Not the error when a retry got past it, when it is a retry's second answer, or when it is the note of a
            // step that went through ("(answer lost: …; GET shows it done)", "(refused: …").
            if (NOT_THE_ERROR.stream().anyMatch(before::contains)) {
                return Optional.empty();
            }
            int open = before.lastIndexOf('(');
            String text = Objects.requireNonNullElse(m.group(5), "");
            text = text.startsWith("message=") ? text.substring("message=".length()) : text;
            String lead = before;
            if (open >= 0) {
                // A description inside brackets, such as "Preflight failed: LPG call (...)": its lead-in, not them.
                String inside = before.substring(open + 1).strip();
                lead = before.substring(0, open).strip() + (inside.isEmpty() ? "" : " - " + inside);
                text = text.endsWith(")") ? text.substring(0, text.length() - 1) : text;
            }
            lead = lead.strip();
            lead = lead.endsWith(":") ? lead.substring(0, lead.length() - 1) : lead;
            return Optional.of(new ErrorParts(lead, m.group(1), m.group(2), Objects.requireNonNullElse(m.group(3), ""),
                    Objects.requireNonNullElse(m.group(4), ""), text));
        }

        /** "LPG error" for an error the LPG SDK raised, else "Error". */
        String label() {
            return type.startsWith("LPG") ? "LPG error" : "Error";
        }
    }
}
