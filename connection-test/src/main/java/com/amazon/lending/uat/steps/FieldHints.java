/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The fields LPG names when it refuses a request's arguments, and the run setting that changes each. */
public final class FieldHints {
    private static final Pattern ILLEGAL = Pattern.compile("illegalArguments=\\[([^\\]]*)\\]");
    /** Each field LPG may name, by the run setting (the uat.config key) that sets it. */
    private static final Map<String, List<String>> FIELDS = Map.of(
            "amount", List.of("amount", "minAmount", "maxAmount", "requestAmount", "approvedAmount"),
            "apr", List.of("apr", "minApr", "maxApr", "requestApr", "approvedApr", "interest", "minInterest",
                    "maxInterest", "requestInterest", "approvedInterest"),
            "term", List.of("term", "requestTerm", "approvedTerm"),
            "termUnit", List.of("termUnit", "requestTermUnit", "approvedTermUnit"),
            "processingFee", List.of("processingFee"));
    private static final List<String> RATES = List.of("repaymentRate", "minRepaymentRate", "maxRepaymentRate",
            "requestRepaymentRate", "approvedRepaymentRate");

    private FieldHints() {
    }

    /** The fields {@code message}'s illegalArguments names, quotes removed; empty when it names none. */
    public static List<String> fields(String message) {
        Matcher m = ILLEGAL.matcher(message);
        return m.find() ? Arrays.stream(m.group(1).split(",")).map(f -> f.replace("\"", "").strip())
                .filter(f -> !f.isEmpty()).toList() : List.of();
    }

    /** The run setting that changes the first field {@code message} names, if one does. */
    public static Optional<String> setting(String message) {
        return fields(message).stream().flatMap(field -> FIELDS.entrySet().stream()
                .filter(e -> e.getValue().contains(field)).map(Map.Entry::getKey)).findFirst();
    }

    /** Whether {@code message} names a repayment rate: the product is priced by one. */
    public static boolean asksForARate(String message) {
        return fields(message).stream().anyMatch(RATES::contains);
    }

    /** What to change when LPG refused the value {@code setting} gave. */
    static String hint(String setting) {
        return "LPG refused the " + setting + " this run sent for your product: set " + setting + "= in uat.config"
                + " (or give it on the run) to a value your product allows, then rerun. The report's Terms line shows"
                + " what was sent and from where: if it came from your own resource, start from an earlier id.";
    }
}
