/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/** One-line advice for known failures, matched on the step and the failure description. */
public final class ErrorHints {
    private record Row(BiPredicate<String, String> matches, BiFunction<String, String, String> hint) {
        Row(BiPredicate<String, String> matches, String hint) {
            this(matches, (step, message) -> hint);
        }
    }

    /** Replaced by the run's execution name where a hint is printed. */
    public static final String RUN = "<run>";
    /** In a hint, the run's merchantIndex; RunReport fills it in. */
    public static final String MERCHANT_INDEX = "<merchantIndex>";
    static final String CREDENTIALS = "Check awsAccessKey/awsSecretKey in your secret and that roleArn trusts this IAM"
            + " user.";
    static final String KEYS = "Check the four key/kid pairs (your private keys, Amazon's public keys) match your"
            + " onboarding values.";
    static final String ALLOWLIST = "Check that roleArn is allowlisted for this endpoint and that apiKey matches; ask"
            + " Amazon Lending.";
    static final String TOKEN_STAGE = "The merchant token does not match this partner code or endpoint: check that it"
            + " was issued for this endpoint and your partner code.";
    /** A merchant token LPG cannot read: the hint names the token by the run's merchantIndex, never its value. */
    public static final String TOKEN_FORMAT = "LPG could not read the merchant token at merchantIndex " + MERCHANT_INDEX
            + " as a token: check that entry of merchantTokens (counted from 0) against the token Amazon Lending gave you"
            + " (whole, no spaces), load the secret again with ./uat.sh secret, then rerun.";
    static final String PRODUCT_UNKNOWN = "LPG has no product with this product code and currency for your partner"
            + " code: check productCode and currency in uat.config against your onboarding (the currency is the"
            + " product's, not the marketplace's), deploy again, then rerun.";
    static final String MARKETPLACE_ENDPOINT = "Your marketplace and the endpoint do not match: LPG serves each"
            + " marketplace from one endpoint (DE from EU_TEST, US from NA_TEST). Delete endpoint= from uat.config so"
            + " the marketplace picks it (keep it only if Amazon Lending gave you one), deploy again, then rerun.";
    static final String OFFER_VALIDATION = "The offer request failed validation: check that product, currency and"
            + " limits match your product, and that the seller has no open application or credit approval from earlier"
            + " testing (./uat.sh seller <N>); if LPG refuses a second offer on the seller, use another seller until"
            + " the first reads ended. If it persists, send Amazon Lending the time.";
    static final String OFFER_EXPIRED = "The offer expired; re-run.";
    static final String REPORTING = "Loan data reporting was refused for this product: run with skipReporting=true"
            + " and ask Amazon Lending.";
    static final String NO_DEPOSIT_METHOD = "The test seller has no deposit method for this marketplace; ask Amazon"
            + " Lending, or use another seller.";
    static final String RECORD_INCONSISTENT = "A record the run created could not be read back as expected. Send"
            + " Amazon Lending the run name, ids and times, and don't reuse this seller until they confirm it.";
    static final String TIMEOUT = "No answer in time; usually transient, so re-run. If it repeats, send Amazon Lending"
            + " the step and time.";
    static final String TIMEOUT_CREATED = "No answer in time, so a credit approval or loan may exist: check that"
            + " cleanup ended clean (else run ./uat.sh cleanup " + RUN + ") before reusing this seller.";
    static final String SYNC_DELAY = "The record still reads as open: retry ./uat.sh cleanup " + RUN + " later (if it"
            + " persists, send Amazon Lending the run name and time).";
    public static final String ACTIVE_LOAN = "The seller may still have an active loan: use another seller, or, if one"
            + " of your earlier runs made it, run ./uat.sh cleanup on that run.";
    public static final String NOT_REUSABLE = "Don't reuse this seller: send Amazon Lending the ids in this row.";
    static final String STOPPED = "The execution stopped before its cleanup ran, so what it created may still be open:"
            + " run ./uat.sh cleanup " + RUN + " before reusing this seller.";
    static final String SERVER_ERROR = "The service returned a server error or was busy: retry later; if it persists,"
            + " send Amazon Lending the step and the requestId or time.";
    public static final String REPAYMENT_RATE = "LPG refused the repayment rate this run sent, or asks for one: for a"
            + " product priced by a rate, set pricing=REPAYMENT_RATE and a repaymentRate= your product allows in"
            + " uat.config, then rerun (on a run from your id: start from an offer with a repayment-rate range).";
    static final String THREE_PAR_OFFER = "LPG refused the automated repayments (3PAR) this approval sent or left out:"
            + " a test's own offers cannot require them, so run from your 3PAR offer's id (./uat.sh run <your offer"
            + " id>); if you did, send Amazon Lending the step and time.";
    static final String ONE_THREE_PAR_LOAN = "LPG refused the receipt without naming a field: check that the seller"
            + " holds nothing open from earlier testing (./uat.sh seller <N>), or use another seller. On your 3PAR"
            + " offer, LPG may refuse a second automated-repayments loan on the same seller until the first is"
            + " closed.";
    public static final String LOCK_NOT_ALLOWED = "LPG refused the accountLockRequired this run sent: run the test that"
            + " matches your product (happy without a lock, account-lock with one).";
    static final String ONE_LOAN = "Your product allows one active loan per credit approval: run from the loan's id,"
            + " or close the loan first (./uat.sh cleanup <loan id>).";
    static final String REPORTED_ALREADY = "LPG refused the period this loan data covers, which may overlap data"
            + " already reported for the loan (each report starts on the loan's first day): run a new loan.";
    static final String REPAYMENT_RULES = "LPG's rules for your product refused the schedule (often its repayment"
            + " frequency: this test schedules monthly): run the happy test without includeRepayments, and ask Amazon"
            + " Lending.";
    /** How the FromId Lambda refuses a key a run from an id does not read. */
    private static final String FROM_ID_READS = "(a run from an id reads: ";
    static final String THREE_PAR_SCHEDULE = "LPG refused an installment as above the credit approval's threshold"
            + " (amounts in your product's repayment currency): send Amazon Lending the step and time.";
    static final String CLEANUP_UNFINISHED = "Cleanup did not finish: run ./uat.sh cleanup " + RUN + " before reusing"
            + " this seller.";

    private static final List<Row> ROWS = List.of(
            new Row((step, m) -> forced(m), ""),
            new Row((step, m) -> stopped(m), STOPPED),
            new Row((step, m) -> m.startsWith(Preflight.STS_CALL_FAILED), SERVER_ERROR),
            // STS throttling (a 400 with code=Throttling) or a 429/5xx from STS is Amazon's side (FailureCategory).
            new Row((step, m) -> has(m, ErrorTexts.FROM_STS) && stsBusy(m), SERVER_ERROR),
            new Row((step, m) -> has(m, "AssumeRole", "GetCallerIdentity", ErrorTexts.STS_INVALID_KEY,
                    ErrorTexts.STS_BAD_SIGNATURE, "request signature", "Signature expired", ErrorTexts.FROM_STS,
                    Preflight.CREDENTIALS_FAILED), CREDENTIALS),
            new Row((step, m) -> StepResult.isCleanupStep(step) && (m.startsWith(Cleanup.NOT_STARTED)
                    || has(m, "SocketTimeoutException")), CLEANUP_UNFINISHED),
            new Row((step, m) -> status(m, 500) && has(m, ErrorTexts.TOKEN_NOT_KNOWN), TOKEN_STAGE),
            // Matched before the server-error row: LPG may answer these partner mistakes with a 500.
            new Row((step, m) -> "CreateOffer".equals(step) && has(m, ErrorTexts.BAD_TOKEN_FORMAT), TOKEN_FORMAT),
            new Row((step, m) -> has(m, ErrorTexts.PRODUCT_NOT_FOUND), PRODUCT_UNKNOWN),
            new Row((step, m) -> has(m, ErrorTexts.OTHER_MARKETPLACE), MARKETPLACE_ENDPOINT),
            new Row((step, m) -> m.startsWith(Cleanup.NOT_REUSABLE), NOT_REUSABLE),
            new Row((step, m) -> StepResult.isCleanupStep(step) && inconsistent(m), SYNC_DELAY),
            // Outside cleanup, a loan that reads ACTIVE is an earlier run's, still open on the seller.
            new Row((step, m) -> status(m, 403) && has(m, ErrorTexts.ACTIVE_LOAN), ACTIVE_LOAN),
            new Row((step, m) -> inconsistent(m), RECORD_INCONSISTENT),
            new Row((step, m) -> (status(m, 400) || status(m, 404)) && has(m, ErrorTexts.NO_PAYMENT_ACCOUNT),
                    NO_DEPOSIT_METHOD),
            new Row((step, m) -> status(m, 403) && has(m, ErrorTexts.OFFER_EXPIRED), OFFER_EXPIRED),
            new Row((step, m) -> status(m, 400) && has(m, ErrorTexts.REPORTING_FREQUENCY), REPORTING),
            // The runner's own refusal says what is wrong; no LPG row (the step names in it read as "verif") applies.
            new Row((step, m) -> runnerRefused(m), ""),
            new Row((step, m) -> "CreateOffer".equals(step) && status(m, 400) && has(m, ErrorTexts.FAILED_VALIDATION),
                    OFFER_VALIDATION),
            new Row((step, m) -> tokenRefused(step, m), TOKEN_STAGE),
            new Row((step, m) -> Set.of("CreateCreditApproval", StepPlan.CREATE_LOAN).contains(step)
                    && has(m, "SocketTimeoutException", "SocketException", "States.Timeout"), TIMEOUT_CREATED),
            // A refused value, after a lost answer that may have created something (above) and outside cleanup.
            new Row((step, m) -> "ReportLoanData".equals(step) && refused(step, m) && hasIgnoreCase(m,
                    ErrorTexts.OVERLAP), REPORTED_ALREADY),
            new Row((step, m) -> StepPlan.REPAYMENTS.contains(step) && refused(step, m)
                    && has(m, ErrorTexts.PRODUCT_RULES), REPAYMENT_RULES),
            new Row((step, m) -> "CreateRepaymentSchedule".equals(step) && refused(step, m)
                    && has(m, ErrorTexts.THREE_PAR_THRESHOLD), THREE_PAR_SCHEDULE),
            new Row((step, m) -> refused(step, m) && FieldHints.asksForARate(m), REPAYMENT_RATE),
            new Row((step, m) -> refused(step, m) && FieldHints.fields(m).contains("automatedRepaymentsEnabled"),
                    THREE_PAR_OFFER),
            new Row((step, m) -> refused(step, m) && FieldHints.fields(m).contains(StepPlan.ACCOUNT_LOCK_OPTION),
                    LOCK_NOT_ALLOWED),
            new Row((step, m) -> StepPlan.CREATE_LOAN.equals(step) && refused(step, m) && FieldHints.fields(m)
                    .contains("productCode"), ONE_LOAN),
            new Row((step, m) -> refused(step, m) && FieldHints.setting(m).isPresent(),
                    (step, m) -> FieldHints.hint(FieldHints.setting(m).orElseThrow())),
            new Row((step, m) -> StepPlan.CREATE_LOAN.equals(step) && status(m, 400)
                    && !m.contains("illegalArguments="), ACTIVE_LOAN),
            new Row((step, m) -> has(m, "SocketTimeoutException", "SocketException", "States.Timeout"), TIMEOUT),
            new Row((step, m) -> hasIgnoreCase(m, "jose", "decrypt", "verif", "signature", "invalidkey"), KEYS),
            // After the key and timeout rows: a field-less 400 that is neither, and not the product's rules.
            new Row((step, m) -> "ReceiveApplication".equals(step) && refused(step, m)
                    && !m.contains("illegalArguments=") && !has(m, ErrorTexts.PRODUCT_RULES), ONE_THREE_PAR_LOAN),
            new Row((step, m) -> status(m, 403)
                    && (has(m, "message=Forbidden", Preflight.LPG_REJECTED) || !m.contains("message=")),
                    ALLOWLIST),
            new Row((step, m) -> status(m, 429) || status(m, 500) || status(m, 502) || status(m, 503)
                    || status(m, 504), SERVER_ERROR));

    private ErrorHints() {
    }

    /** The hint for {@code step}'s failure {@code message}, or empty when the failure is not a known one. */
    public static String hint(String step, String message) {
        String s = Objects.requireNonNullElse(step, "");
        return message == null ? "" : ROWS.stream().filter(row -> row.matches().test(s, message))
                .map(row -> row.hint().apply(s, message)).findFirst().orElse("");
    }

    /**
     * Whether {@code step}'s error {@code m} gets the server-error hint: a 429, 500, 502, 503 or 504 (or STS busy)
     * that no more specific hint matched first.
     */
    public static boolean serverError(String step, String m) {
        return SERVER_ERROR.equals(hint(step, m));
    }

    /**
     * Whether {@code hint} only says to retry, which a report that already says whose move a failure is need not
     * repeat.
     */
    public static boolean retryOnly(String hint) {
        return SERVER_ERROR.equals(hint) || TIMEOUT.equals(hint);
    }

    /** Whether {@code message} is the row added for an execution that stopped (aborted or timed out). */
    public static boolean stopped(String message) {
        return message.matches("execution (ABORTED|TIMED_OUT)");
    }

    /** Whether {@code message} is a failure the run's inputs asked for. */
    public static boolean forced(String message) {
        return message.startsWith(StepDispatcher.FAIL_AFTER_STEP) || message.startsWith(StepDispatcher.LOSE_ANSWER);
    }

    /** Whether CreateOffer's 400 says the merchant token is not valid; FailureCategory and the card title use it. */
    public static boolean tokenRefused(String step, String m) {
        return "CreateOffer".equals(step) && status(m, 400) && hasIgnoreCase(m, "merchant")
                && has(m, "invalid", "Invalid ", "not valid", "not found");
    }

    /** Whether an STS error is STS being busy: throttled, a 429 or a 5xx; FailureCategory uses the same test. */
    public static boolean stsBusy(String m) {
        return hasIgnoreCase(m, "throttl") || m.matches("(?s).* from STS status=(429|5\\d\\d)\\b.*");
    }

    /** A listed resource that cannot be read, or a loan that still reads ACTIVE. */
    private static boolean inconsistent(String m) {
        return has(m, ErrorTexts.NOT_FOUND_IN)
                || status(m, 403) && has(m, ErrorTexts.ACTIVE_LOAN);
    }

    /** How a step's failure starts when its first answer was lost, so it may have created something. */
    public static final String OUTCOME_UNKNOWN = "outcome unknown";
    /** How a step notes an earlier answer that a read showed done; that answer is not the step's own error. */
    private static final String DONE_NOTE = "GET shows it done";
    /** How CreateCreditApproval's failure starts when its first answer was lost. */
    public static final String ANSWER_LOST = "answer lost (";

    /**
     * Whether {@code m} is LPG's 400 for the request's own values, outside cleanup: not one after a lost answer or a
     * timeout, which may have created something.
     */
    public static boolean refused(String step, String m) {
        return status(m, 400) && !StepResult.isCleanupStep(Objects.requireNonNullElse(step, ""))
                && !m.startsWith(OUTCOME_UNKNOWN) && !m.startsWith(ANSWER_LOST)
                && !has(m, "SocketTimeoutException", "SocketException", "States.Timeout", DONE_NOTE);
    }

    /**
     * Whether {@code m}'s card is one that a run setting, the product's pricing or the lock flag fixes: decided by
     * the hint that matched, so the tag, the title and the hint agree.
     */
    public static boolean refusedSetting(String step, String m) {
        String hint = hint(step, m);
        return !hint.isEmpty() && (REPAYMENT_RATE.equals(hint) || LOCK_NOT_ALLOWED.equals(hint)
                || FieldHints.setting(m).map(FieldHints::hint).filter(hint::equals).isPresent());
    }

    /** Whether {@code message} is the runner's own refusal of a run option or a uat.config setting. */
    public static boolean runnerRefused(String message) {
        return has(message, "Invalid run option", "Unknown run option", "Invalid uat.config setting",
                "Unknown uat.config setting", FROM_ID_READS);
    }

    /** Whether {@code message} contains any of {@code parts}. */
    public static boolean has(String message, String... parts) {
        return Arrays.stream(parts).anyMatch(message::contains);
    }

    /** Whether {@code message}, lower-cased, contains any of {@code parts} (given in lower case). */
    public static boolean hasIgnoreCase(String message, String... parts) {
        return has(message.toLowerCase(Locale.ROOT), parts);
    }

    private static boolean status(String message, int status) {
        return message.contains("status=" + status);
    }
}
