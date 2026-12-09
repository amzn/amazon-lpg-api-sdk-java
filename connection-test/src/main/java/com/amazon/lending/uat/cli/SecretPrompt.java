/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.config.PartnerSecret;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.config.SdkClients;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the secret JSON for {@code ./uat.sh secret}, from the terminal or an existing secret. */
final class SecretPrompt {
    /** Shows a prompt and reads one line; null at end of input. */
    interface Terminal {
        String readLine(String prompt);
    }

    private SecretPrompt() {
    }

    /** A terminal that reads lines from {@code in} and writes prompts to {@code prompts}. */
    static Terminal lines(BufferedReader in, PrintStream prompts) {
        return prompt -> {
            prompts.print(prompt);
            prompts.flush();
            try {
                return in.readLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    /** The secret JSON typed in field by field, a PEM key line by line through its END line. */
    static String read(Terminal terminal) {
        Map<String, String> secret = new LinkedHashMap<>();
        for (String field : PartnerSecret.REQUIRED_FIELDS) {
            secret.put(field, field.endsWith("PrivateKey") || field.endsWith("PublicKey")
                    ? pem(terminal, field) : required(terminal, "\n" + field + ": ", field));
        }
        String session = line(terminal, "\nsessionName (Enter for " + PartnerSecret.DEFAULT_SESSION_NAME + "): ");
        if (!session.isEmpty()) {
            secret.put("sessionName", session);
        }
        return Support.mapper().valueToTree(secret).toString();
    }

    /**
     * {@code secretJson} with its merchant tokens, checked as the Lambda will read it, keys included: the secret's own,
     * else {@code asked} for them.
     *
     * @throws IllegalArgumentException when none are given or typed in; never names one
     */
    static String withMerchantTokens(String secretJson, UatConfig config, Terminal asked) {
        // parse refuses an unknown field without naming one that looks like a value, so placeholder names only fields.
        ObjectNode root = (ObjectNode) PartnerSecret.parse(secretJson);
        refuseExampleText(root);
        // Keys first: a secret with bad keys and no tokens is named by its keys.
        SdkClients.readKeys(PartnerSecret.from(root));
        if (!root.has(PartnerSecret.MERCHANT_TOKENS)) {
            String typed = asked == null ? "" : line(asked, "\nmerchantTokens (1-" + RunnerConfig.MAX_MERCHANT_TOKENS
                    + " test merchant tokens from Amazon Lending, comma-separated): ");
            if (typed.isEmpty()) {
                throw new IllegalArgumentException("The secret has no merchantTokens: add \"merchantTokens\": [\"...\"]"
                        + " (1-" + RunnerConfig.MAX_MERCHANT_TOKENS + " test merchant tokens from Amazon Lending) to"
                        + " it; nothing was loaded");
            }
            ArrayNode array = root.putArray(PartnerSecret.MERCHANT_TOKENS);
            typedTokens(typed).forEach(array::add);
            refuseExampleText(root);
        }
        String json = root.toString();
        RunnerConfig.fromSecretJson(json, config.settings());
        return json;
    }

    private static void refuseExampleText(ObjectNode root) {
        Uat.placeholder(root).ifPresent(field -> {
            throw new IllegalArgumentException("Secret field " + field + " still holds the example's <...> text: fill"
                    + " it in (see docs/secret-file.md); nothing was loaded");
        });
    }

    private static String pem(Terminal terminal, String field) {
        StringBuilder pem = new StringBuilder();
        String next = required(terminal, "\n" + field + " (paste the PEM, through its -----END line): ", field);
        while (!next.isEmpty()) {
            pem.append(next).append('\n');
            if (next.contains("-----END")) {
                break;
            }
            next = terminal.readLine("");
            if (next == null) {
                throw new IllegalArgumentException("The input ended inside " + field + "; nothing was loaded");
            }
            next = next.trim();
        }
        return pem.toString();
    }

    /** A non-blank answer: a blank one is asked for again, and the end of the input stops before anything loads. */
    private static String required(Terminal terminal, String prompt, String field) {
        String value = terminal.readLine(prompt);
        while (value != null && value.isBlank()) {
            value = terminal.readLine("\n" + field + " is required: ");
        }
        if (value == null) {
            throw new IllegalArgumentException("The input ended at " + field + "; nothing was loaded");
        }
        return value.trim();
    }

    private static String line(Terminal terminal, String prompt) {
        String value = terminal.readLine(prompt);
        return value == null ? "" : value.trim();
    }

    /**
     * The comma-separated tokens typed in to {@code ./uat.sh secret --prompt}: 1 to
     * {@link RunnerConfig#MAX_MERCHANT_TOKENS}, each once.
     */
    static List<String> typedTokens(String value) {
        List<String> tokens = Arrays.stream(value.split(",")).map(String::trim).filter(t -> !t.isEmpty()).toList();
        if (tokens.isEmpty() || tokens.size() > RunnerConfig.MAX_MERCHANT_TOKENS) {
            throw new IllegalArgumentException("merchantTokens must hold 1-" + RunnerConfig.MAX_MERCHANT_TOKENS
                    + " tokens, found " + tokens.size());
        }
        if (new HashSet<>(tokens).size() < tokens.size()) {
            throw new IllegalArgumentException("merchantTokens lists the same token more than once");
        }
        return tokens;
    }
}
