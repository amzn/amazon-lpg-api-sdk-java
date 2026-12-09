/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.steps.ErrorHints.has;
import static com.amazon.lending.uat.steps.ErrorHints.hasIgnoreCase;

import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.ErrorTexts;
import com.amazon.lending.uat.steps.Preflight;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whose move a failure is: the tag on each "What to do next" card. {@link #of} is the one rule; it reads the step's
 * name, its failure description (exception, HTTP status and LPG's message) and whether the run had already created
 * something, so a report rebuilt later (./uat.sh report, or a re-render of a stored report.json)
 * gets the same answer.
 */
public enum FailureCategory {
    /** Credentials, keys, signing, role, API key, allowlisting, the secret and settings, or a refused run setting. */
    PARTNER_SETUP("Your setup", "Fix your setup (the secret's keys and fields, the IAM user or role, the API key or"
            + " allowlisting, or a run setting in uat.config), then rerun."),
    /** LPG refused the request for what it said, for the state of what it named, or could not find a given id. */
    PARTNER_DATA("Your data", "LPG refused the request for its data or for the state of a resource it names. Check that"
            + " the seller holds nothing open from earlier testing (or use another seller), then rerun."),
    /** The test endpoint answered 5xx or 429, did not answer in time, or could not find what the run just made. */
    AMAZON_SIDE("Amazon side", "Rerun the test: this failed on the Amazon test endpoint, not in your setup. If it"
            + " fails the same way again, send Amazon Lending the request id and time below."),
    /** Something a run created may still be open on the seller. */
    CLEANUP_NEEDED("Cleanup needed", "Run the command below and check that it ends CLEAN before you reuse this seller."
            + " If it still fails, don't reuse the seller until Amazon Lending has looked at it."),
    /** None of the rules matched. */
    UNCLASSIFIED("Needs a look", "Send Amazon Lending the run name, the step, the time and the request id below.");

    private static final Pattern STATUS = Pattern.compile("status=(\\d{3})");
    /** How a run from an id starts the failure of a resource no stage can go on from. */
    public static final String REFUSED = "Refused: ";

    private final String tag;
    private final String action;

    FailureCategory(String tag, String action) {
        this.tag = tag;
        this.action = action;
    }

    /** The card's tag, in sentence case: {@code Your setup}. */
    public String tag() {
        return tag;
    }

    /** What the reader does about a failure of this category, when no more is known. */
    public String action() {
        return action;
    }

    /**
     * Whose move {@code step}'s failure {@code message} is: a stopped run or a failed cleanup row is always cleanup.
     *
     * @param createdHere an earlier step of the scenario created something, so a 404 is about what the run just made
     */
    public static FailureCategory of(String step, String message, boolean createdHere) {
        String m = Objects.requireNonNullElse(message, "");
        String s = Objects.requireNonNullElse(step, "");
        if (ErrorHints.stopped(m) || StepResult.isCleanupStep(s)) {
            return CLEANUP_NEEDED;
        }
        return cause(s, m, createdHere);
    }

    /** Whose move the error in {@code message} is, wherever it happened. */
    static FailureCategory cause(String step, String message, boolean createdHere) {
        String m = Objects.requireNonNullElse(message, "");
        int status = status(m);
        // A refusal of the id given is about the id, whatever words it uses.
        if (m.startsWith(REFUSED)) {
            return PARTNER_DATA;
        }
        if (has(m, ErrorTexts.STS_REFUSED.toArray(String[]::new)) || has(m, Preflight.CREDENTIALS_FAILED,
                ErrorTexts.TOKEN_NOT_KNOWN, ErrorTexts.PRODUCT_NOT_FOUND, ErrorTexts.OTHER_MARKETPLACE)
                || has(m, ErrorTexts.FROM_STS) && status / 100 == 4 && !ErrorHints.stsBusy(m)
                || has(m, "AssumeRole") && !m.startsWith(Preflight.STS_CALL_FAILED)
                || "CreateOffer".equals(step) && has(m, ErrorTexts.BAD_TOKEN_FORMAT)
                || status < 500 && hasIgnoreCase(m, "signature", "jose", "decrypt", "invalidkey", "secret")
                || status == 401 || ErrorHints.tokenRefused(step, m)) {
            return PARTNER_SETUP;
        }
        // A run option or setting the runner refused, or a field the product refused that one changes: the run's setup.
        if (ErrorHints.runnerRefused(m)) {
            return PARTNER_SETUP;
        }
        if (ErrorHints.refusedSetting(step, m)) {
            return PARTNER_SETUP;
        }
        // A loan that still reads ACTIVE blocks closing its credit approval: the seller has something to close.
        if (has(m, ErrorTexts.ACTIVE_LOAN)) {
            return CLEANUP_NEEDED;
        }
        if (has(m, ErrorTexts.NO_PAYMENT_ACCOUNT)) {
            return PARTNER_DATA;
        }
        // A timeout, a record that cannot yet be read back, or a 404 for what the run itself just created.
        if (has(m, "SocketTimeoutException", "SocketException", Preflight.STS_CALL_FAILED, "States.Timeout")
                || has(m, ErrorTexts.NOT_FOUND_IN) && createdHere || status == 429 || status >= 500
                || has(m, ErrorTexts.FROM_STS) && ErrorHints.stsBusy(m)
                || status == 404 && createdHere) {
            return AMAZON_SIDE;
        }
        // A 403 that names a state is about the resource; any other is about the caller.
        String said = m.contains("message=") ? m.substring(m.indexOf("message=")) : "";
        if (status == 403 && !hasIgnoreCase(said, "state", "expired", "status")) {
            return PARTNER_SETUP;
        }
        // A Preflight probe sends no seller data: a 4xx there is about the endpoint, role or API key.
        return status / 100 == 4 ? StepPlan.PREFLIGHT.equals(step) ? PARTNER_SETUP : PARTNER_DATA : UNCLASSIFIED;
    }

    /** The first HTTP status in {@code message}, or 0. */
    static int status(String message) {
        Matcher m = STATUS.matcher(message);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

}
