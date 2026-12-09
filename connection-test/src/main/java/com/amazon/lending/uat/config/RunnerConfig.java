/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.config.LPGEndpoint;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Everything a run needs, stack settings, merchant tokens and the partner secret, with a {@link #toString()} that
 * prints no secret values or tokens.
 */
public record RunnerConfig(Product product, LPGEndpoint endpoint, List<String> merchantTokens, PartnerSecret secret) {

    /** Endpoints the runner may call: the test ones only. */
    public static final Set<LPGEndpoint> ALLOWED_ENDPOINTS =
            Set.of(LPGEndpoint.NA_TEST, LPGEndpoint.EU_TEST, LPGEndpoint.AP_TEST);

    /** The most merchant tokens a secret may hold. */
    public static final int MAX_MERCHANT_TOKENS = 5;

    /** Rejects a production endpoint, a missing product or secret, and a bad token list, never printing a token. */
    public RunnerConfig {
        Objects.requireNonNull(product, "product");
        Objects.requireNonNull(secret, "secret");
        if (endpoint == null || !ALLOWED_ENDPOINTS.contains(endpoint)) {
            throw new IllegalArgumentException("Endpoint not allowed for UAT: " + endpoint + "; one of "
                    + allowedNames());
        }
        List<String> tokens = merchantTokens == null ? List.of() : merchantTokens;
        if (tokens.isEmpty() || tokens.size() > MAX_MERCHANT_TOKENS) {
            throw new IllegalArgumentException("merchantTokens must hold 1-" + MAX_MERCHANT_TOKENS
                    + " tokens, found " + tokens.size());
        }
        if (tokens.stream().anyMatch(token -> token == null || token.isBlank())) {
            throw new IllegalArgumentException("merchantTokens has a blank entry");
        }
        List<String> stripped = tokens.stream().map(String::strip).toList();
        if (new HashSet<>(stripped).size() < stripped.size()) {
            throw new IllegalArgumentException("merchantTokens lists the same token more than once");
        }
        merchantTokens = stripped;
    }

    /** Builds a config from the stack settings and the secret JSON, including its merchant tokens. */
    public static RunnerConfig fromSecretJson(String secretJson, StackSettings settings) {
        Product product = new Product(settings.partnerCode(), settings.marketplace(), settings.productCode(),
                settings.currency());
        LPGEndpoint endpoint = parseEndpoint(settings.endpoint());
        JsonNode root = PartnerSecret.parse(secretJson);
        PartnerSecret secret = PartnerSecret.from(root);
        return new RunnerConfig(product, endpoint, merchantTokens(root), secret);
    }

    /** The endpoint an LPGEndpoint name in any case stands for, echoing an unknown name only when it looks like one. */
    public static LPGEndpoint parseEndpoint(String endpoint) {
        String name = StackSettings.require("endpoint", endpoint).toUpperCase(Locale.ROOT);
        return Arrays.stream(LPGEndpoint.values())
                .filter(e -> e.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown endpoint"
                        + (StackSettings.looksLikeEndpointName(name) ? ": " + name : " (not shown)") + "; one of "
                        + allowedNames()));
    }

    private static List<String> merchantTokens(JsonNode secret) {
        JsonNode tokens = secret.get(PartnerSecret.MERCHANT_TOKENS);
        if (tokens == null || !tokens.isArray() || !tokens.valueStream().allMatch(JsonNode::isTextual)) {
            throw new IllegalArgumentException("Secret field " + PartnerSecret.MERCHANT_TOKENS + " must be a JSON"
                    + " array of 1-" + MAX_MERCHANT_TOKENS + " merchant tokens, e.g. [\"token-a\"]");
        }
        return tokens.valueStream().map(JsonNode::asText).toList();
    }

    /** The merchant token at {@code index}, the {@code merchantIndex} run option. */
    public String merchantToken(int index) {
        if (index < 0 || index >= merchantTokens.size()) {
            throw new IllegalArgumentException("Invalid run option: merchantIndex (the secret has "
                    + merchantTokens.size() + " token(s))");
        }
        return merchantTokens.get(index);
    }

    private static String allowedNames() {
        return ALLOWED_ENDPOINTS.stream().map(Enum::name).sorted().collect(Collectors.joining(", "));
    }

    @Override
    public String toString() {
        return "RunnerConfig[product=" + product + ", endpoint=" + endpoint
                + ", merchantTokens=" + merchantTokens.size() + " token(s), secret=" + secret + "]";
    }
}
