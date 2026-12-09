/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.report.FailureCategory;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * The words the runner reads in LPG's answers, against example answers (sample-errors.json): a constant that drifts
 * from them fails here.
 */
class ErrorTextsTest {
    /** LPG texts with no example answer: FailureCategoryTest's rows cover them. */
    private static final Set<String> NOT_IN_FIXTURES = Set.of("TOKEN_NOT_KNOWN", "ACTIVE_LOAN", "NOT_FOUND_IN",
            "OFFER_EXPIRED", "LOCK_NOT_FOUND", "HAS_EXPIRED", "REPORTING_FREQUENCY", "OVERLAP", "PRODUCT_RULES",
            "THREE_PAR_THRESHOLD");
    private static final List<JsonNode> ROWS = new ArrayList<>();

    @BeforeAll
    static void load() throws IOException {
        try (InputStream in = ErrorTextsTest.class.getResourceAsStream("/sample-errors.json")) {
            Support.mapper().readTree(in).get("rows").forEach(ROWS::add);
        }
    }

    @Test
    void eachRecordedFailureGetsItsCategoryAndHint() throws ReflectiveOperationException {
        assertEquals(8, ROWS.size());
        for (JsonNode row : ROWS) {
            String step = row.get("step").asText();
            String message = row.get("message").asText();
            String what = row.get("change").asText();

            assertEquals(FailureCategory.valueOf(row.get("category").asText()), FailureCategory.of(step, message,
                    row.get("createdHere").asBoolean()), what);
            assertEquals(ErrorHints.class.getDeclaredField(row.get("hint").asText()).get(null),
                    ErrorHints.hint(step, message), what);
        }
    }

    @Test
    void everyLpgTextIsInARecordedAnswerOrNamedAsNotRecordedYet() throws IllegalAccessException {
        List<String> messages = ROWS.stream().map(r -> r.get("message").asText()).toList();
        for (Field f : lpgTexts()) {
            String text = (String) f.get(null);
            boolean recorded = messages.stream().anyMatch(m -> m.contains(text));
            assertEquals(!NOT_IN_FIXTURES.contains(f.getName()), recorded, f.getName() + ": \"" + text + "\"");
        }
        assertEquals(15, lpgTexts().size(), "a new LPG text needs an example answer, or a place in NOT_IN_FIXTURES");
    }

    @Test
    void stsTextsAreTheSdksWordsNotLpgs() {
        assertTrue(ErrorTexts.FROM_STS.startsWith(" ") && ErrorTexts.FROM_STS.endsWith(" "), "a whole word");
        assertEquals(List.of("InvalidClientTokenId", "SignatureDoesNotMatch", "ExpiredToken", "UnrecognizedClient",
                "AccessDenied"), ErrorTexts.STS_REFUSED);
        assertEquals(5, Arrays.stream(ErrorTexts.class.getFields()).filter(f -> f.getName().startsWith("STS_")
                && f.getType() == String.class).count(), "each code is in STS_REFUSED");
        ErrorTexts.STS_REFUSED.forEach(code -> assertEquals(FailureCategory.PARTNER_SETUP, FailureCategory.of(
                "CreateLoan", "StsException status=400 code=" + code, true), code));
        assertFalse(ROWS.stream().anyMatch(r -> r.get("message").asText().contains(ErrorTexts.FROM_STS)),
                "no STS answer is in the examples: FailureCategoryTest covers them");
    }

    /** ErrorTexts' String constants for LPG's own words (STS's, and how the SDK names them, are not LPG's). */
    private static List<Field> lpgTexts() {
        return Arrays.stream(ErrorTexts.class.getFields()).filter(f -> Modifier.isStatic(f.getModifiers())
                && f.getType() == String.class && !"FROM_STS".equals(f.getName()) && !f.getName().startsWith("STS_"))
                .toList();
    }
}
