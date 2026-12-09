/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.PartnerSecret;
import com.amazon.lending.uat.config.TestKeys;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** A complete uat.config with fake values, and the secret file it names. */
final class UatConfigs {
    private UatConfigs() {
    }

    static String text() {
        return "region=us-west-2\npartnerCode=YOUR_PARTNER_CODE\nmarketplace=US\nproductCode=YOUR_PRODUCT_CODE\n"
                + "currency=USD\nendpoint=NA_TEST\nsecretName=lpg-uat-runner/test\nsecretFile=secret.json\n";
    }

    /** {@link #text} with {@code lines} added, each replacing the setting of the same key. */
    static String with(String lines) {
        String text = text();
        for (String line : lines.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                text = text.replaceAll("(?m)^" + line.substring(0, eq).strip() + "=.*\n", "");
            }
        }
        return text + lines;
    }

    /** Writes {@link #text} as {@code dir}'s uat.config, and a valid secret.json beside it holding {@code tokens}. */
    static Path write(Path dir, String... tokens) throws IOException {
        Map<String, Object> fields = new LinkedHashMap<>(TestKeys.fields());
        fields.put(PartnerSecret.MERCHANT_TOKENS, Arrays.asList(tokens));
        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(fields));
        return Files.writeString(dir.resolve("uat.config"), text());
    }
}
