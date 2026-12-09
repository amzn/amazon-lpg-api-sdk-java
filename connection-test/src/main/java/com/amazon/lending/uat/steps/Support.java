/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

/** Helpers the runner shares: JSON, timestamps, idempotency keys and step outcomes. */
public final class Support {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter ISO_MS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Support() {
    }

    /** Returns a fresh copy of the runner's Jackson mapper. */
    public static ObjectMapper mapper() {
        return MAPPER.copy();
    }

    /** Formats an instant as ISO-8601 in UTC with milliseconds. */
    public static String iso(Instant instant) {
        return ISO_MS.format(instant);
    }

    /** A UUID v3 of partnerCode/runId/step, so a retried step reuses its key. */
    static String idempotencyKey(RunnerContext ctx, String runId, String step) {
        if (runId == null || runId.isBlank()) {
            throw new StepFailedException(step, "missing runId");
        }
        String partnerCode = ctx.config().product().partnerCode();
        return UUID.nameUUIDFromBytes((partnerCode + "/" + runId + "/" + step).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    record Transition<T>(T value, String note) {
    }

    /**
     * Sends a state transition and, after a failure, reads back whether the target state was reached before sending
     * once more.
     */
    static <T> Transition<T> transition(String step, Callable<T> send, Callable<T> read, Predicate<T> reached)
            throws Exception {
        try {
            return new Transition<>(send.call(), "");
        } catch (Exception first) {
            T now = readAfter(step, read, Failures.describe(first));
            if (reached.test(now)) {
                String how = Failures.answerLost(first) ? "answer lost: " : "refused: ";
                return new Transition<>(now, " (" + how + Failures.describe(first) + "; GET shows it done)");
            }
            if (!Failures.answerLost(first)) {
                throw first;
            }
            try {
                return new Transition<>(send.call(), " (retried: " + Failures.describe(first) + ")");
            } catch (Exception second) {
                String both = Failures.describe(first) + ", then " + Failures.describe(second);
                T after = readAfter(step, read, both);
                if (reached.test(after)) {
                    return new Transition<>(after, " (retried: " + both + "; GET shows it done)");
                }
                if (!Failures.answerLost(second)) {
                    throw second;
                }
                throw new StepFailedException(step, "not done after a retry (" + both + ")");
            }
        }
    }

    private static <T> T readAfter(String step, Callable<T> read, String sendFailure) throws Exception {
        try {
            return read.call();
        } catch (Exception e) {
            throw new StepFailedException(step, ErrorHints.OUTCOME_UNKNOWN + ": the send failed (" + sendFailure + "), then the GET ("
                    + Failures.describe(e) + ")");
        }
    }

    /** Sends a keyed create, and once more with the same request when its answer was lost. */
    static <T> Transition<T> resendLost(String step, Callable<T> send) throws Exception {
        try {
            return new Transition<>(send.call(), "");
        } catch (Exception first) {
            if (!Failures.answerLost(first)) {
                throw first;
            }
            try {
                return new Transition<>(send.call(), " (retried: " + Failures.describe(first) + ")");
            } catch (Exception second) {
                throw new StepFailedException(step, ErrorHints.OUTCOME_UNKNOWN + " after a retry (" + Failures.describe(first)
                        + ", then " + Failures.describe(second) + ")");
            }
        }
    }

    static Step.Outcome noted(Step.Outcome outcome, String note) {
        return note.isEmpty() ? outcome : new Step.Outcome(outcome.state(), outcome.status(), outcome.message() + note);
    }

    static Date now(RunnerContext ctx) {
        return Date.from(ctx.clock().instant());
    }

    static Date daysFromNow(RunnerContext ctx, int days) {
        return Date.from(ctx.clock().instant().plus(days, ChronoUnit.DAYS));
    }

    /** SUCCEEDED or FAILED on a status mismatch; {@code next} is kept either way so cleanup still sees its ids. */
    static Step.Outcome check(RunState next, String resource, Enum<?> expected, Enum<?> actual) {
        return actual == expected ? Step.Outcome.ok(next, actual.name())
                : Step.Outcome.failed(next, resource + " status expected " + expected + ", got " + actual);
    }

    static <T> T require(String step, String what, T value) {
        if (value == null || value instanceof String text && text.isBlank()) {
            throw new StepFailedException(step, "missing " + what);
        }
        return value;
    }

    /** An offer's expiry date, as {@code 2026-12-11} (UTC), if LPG gave one. */
    public static Optional<String> expiry(Offer offer) {
        return Optional.ofNullable(offer.getDetails()).map(OfferDetails::getExpireOn)
                .map(on -> DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC).format(on.toInstant()));
    }

    /**
     * Why the run's merchantIndex names none of the stack's tokens ("Invalid run option: merchantIndex (the secret has
     * N token(s))"), if it does not: Preflight and a run from an id check it before any call.
     */
    static Optional<String> sellerRefused(RunnerContext ctx) {
        try {
            ctx.config().merchantToken(ctx.parameters().merchantIndex());
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.of(e.getMessage());
        }
    }
}
