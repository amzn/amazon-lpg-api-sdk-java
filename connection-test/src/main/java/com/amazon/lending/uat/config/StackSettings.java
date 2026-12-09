/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.config.LPGEndpoint;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * The non-secret run settings from the stack parameters, as raw text that {@link RunnerConfig#fromSecretJson}
 * validates.
 */
public record StackSettings(
        String partnerCode,
        String marketplace,
        String productCode,
        String currency,
        String endpoint) {

    /** Endpoint-name shape; a value of any other shape is never shown in a message. */
    private static final Pattern ENDPOINT_NAME = Pattern.compile("[A-Za-z_]{1,"
            + Arrays.stream(LPGEndpoint.values()).mapToInt(e -> e.name().length()).max().orElseThrow() + "}");

    static String require(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing setting: " + name);
        }
        return value.strip();
    }

    static boolean looksLikeEndpointName(String endpoint) {
        return ENDPOINT_NAME.matcher(endpoint).matches();
    }

    @Override
    public String toString() {
        return "StackSettings[partnerCode=" + partnerCode + ", marketplace=" + marketplace + ", productCode="
                + productCode + ", currency=" + currency + ", endpoint="
                + (endpoint == null || looksLikeEndpointName(endpoint) ? endpoint : "(not shown)") + "]";
    }
}
