/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.config.RunParameters;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** {@code key=value} run overrides as a typed execution input: true/false, numbers, else text. */
final class RunInput {
    /** A whole number that fits a long; a longer one stays text, which the option's own check then names. */
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,18}");
    private static final Pattern DECIMAL = Pattern.compile("-?\\d+\\.\\d+");

    private RunInput() {
    }

    /** The input for {@code args}; {@link RunParameters} checks it. */
    static Map<String, Object> parse(List<String> args) {
        Map<String, Object> input = new LinkedHashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            int eq = arg.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("Run option " + (i + 1) + " is not key=value, e.g. merchantIndex=1");
            }
            String key = arg.substring(0, eq);
            String value = arg.substring(eq + 1);
            if (value.isEmpty()) {
                throw new IllegalArgumentException("Run option " + (i + 1)
                        + (RunParameters.OPTIONS.contains(key) ? " (" + key + ")" : "") + " has no value");
            }
            if ("true".equals(value) || "false".equals(value)) {
                input.put(key, Boolean.parseBoolean(value));
            } else if (INTEGER.matcher(value).matches()) {
                input.put(key, Long.parseLong(value));
            } else if (DECIMAL.matcher(value).matches()) {
                input.put(key, new BigDecimal(value));
            } else {
                input.put(key, value);
            }
        }
        return input;
    }
}
