/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Obvious fake secret fields; a key built from them never parses. */
public final class FakeSecrets {

    /** The secret's merchant tokens: merchantIndex 0 and 1. */
    public static final List<String> MERCHANT_TOKENS = List.of("fake-merchant-token-0", "fake-merchant-token-1");

    private FakeSecrets() {
    }

    /** The fake secret's fields, with the merchant tokens. */
    public static Map<String, Object> fields() {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String field : PartnerSecret.REQUIRED_FIELDS) {
            fields.put(field, value(field));
        }
        fields.put(PartnerSecret.MERCHANT_TOKENS, MERCHANT_TOKENS);
        return fields;
    }

    /** The fake value of {@code field}. */
    public static String value(String field) {
        if (field.endsWith("PrivateKey")) {
            return pem("PRIVATE KEY", fake(field));
        }
        if (field.endsWith("PublicKey")) {
            return pem("PUBLIC KEY", fake(field));
        }
        return fake(field);
    }

    static String pem(String kind, String body) {
        return "-----BEGIN " + kind + "-----\n" + body + "\n-----END " + kind + "-----";
    }

    private static String fake(String field) {
        return "FAKE-" + field;
    }

    /** The fake secret as JSON. */
    public static String json() {
        return json(fields());
    }

    /** {@code fields} as the secret's JSON. */
    public static String json(Map<String, Object> fields) {
        try {
            return Support.mapper().writeValueAsString(fields);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fails if {@code text} contains any fake secret value or merchant token. */
    public static void assertNoSecretValues(String text) {
        for (String token : MERCHANT_TOKENS) {
            if (text.contains(token)) {
                throw new AssertionError("Text leaks a merchant token");
            }
        }
        for (String field : PartnerSecret.REQUIRED_FIELDS) {
            if (text.contains(fake(field))) {
                throw new AssertionError("Text leaks the value of " + field);
            }
        }
    }
}
