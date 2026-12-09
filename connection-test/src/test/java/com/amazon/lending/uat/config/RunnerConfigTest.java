/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.amazon.lending.config.LPGEndpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

class RunnerConfigTest {
    private static final String ALLOWED = "; one of AP_TEST, EU_TEST, NA_TEST";
    private final PartnerSecret secret = PartnerSecret.fromJson(FakeSecrets.json());
    private final Product product = new Product("P", "US", "C", "USD");

    private static final StackSettings SETTINGS =
            new StackSettings("YOUR_PARTNER_CODE", "us", "YOUR_PRODUCT_CODE", "cny", "NA_TEST");

    private static RunnerConfig config(String endpoint) {
        return RunnerConfig.fromSecretJson(FakeSecrets.json(),
                new StackSettings("YOUR_PARTNER_CODE", "us", "YOUR_PRODUCT_CODE", "cny", endpoint));
    }

    private static RunnerConfig withTokens(Object tokens) {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.remove(PartnerSecret.MERCHANT_TOKENS);
        if (tokens != null) {
            fields.put(PartnerSecret.MERCHANT_TOKENS, tokens);
        }
        return RunnerConfig.fromSecretJson(FakeSecrets.json(fields), SETTINGS);
    }

    @Test
    void buildsFromSettingsAndSecret() {
        RunnerConfig config = config("NA_TEST");

        assertEquals(new Product("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "CNY"), config.product());
        assertEquals(LPGEndpoint.NA_TEST, config.endpoint());
        assertEquals(FakeSecrets.MERCHANT_TOKENS, config.merchantTokens());
        assertEquals(FakeSecrets.value("apiKey"), config.secret().apiKey());
    }

    @Test
    void theSecretsTokensAreStrippedAndUpToFive() {
        assertEquals(List.of("t0", "t1", "t2", "t3", "t4"),
                withTokens(List.of(" t0", "t1 ", "t2", "t3", "t4")).merchantTokens());
    }

    @ParameterizedTest
    @MethodSource("wrongTokenCounts")
    void rejectsWrongTokenCountWithoutPrintingAToken(List<String> tokens) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> withTokens(tokens));

        assertEquals("merchantTokens must hold 1-5 tokens, found " + tokens.size(), e.getMessage());
    }

    static Stream<List<String>> wrongTokenCounts() {
        return Stream.of(List.of(), List.of("t0", "t1", "t2", "t3", "t4", "t5"));
    }

    @ParameterizedTest
    @MethodSource("tokensThatAreNotAnArrayOfText")
    void rejectsTokensThatAreNotAnArrayOfText(Object tokens) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> withTokens(tokens));

        assertEquals("Secret field merchantTokens must be a JSON array of 1-5 merchant tokens, e.g. [\"token-a\"]",
                e.getMessage());
    }

    static Stream<Object> tokensThatAreNotAnArrayOfText() {
        return Arrays.<Object>asList(null, "token-a,token-b", List.of("token-a", 7), Arrays.asList("token-a", null),
                Map.of("token", "token-a")).stream();
    }

    @Test
    void rejectsARepeatedTokenWithoutPrintingIt() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> withTokens(List.of("token-a", " token-b", "token-a ")));

        assertEquals("merchantTokens lists the same token more than once", e.getMessage());
    }

    @ParameterizedTest
    @MethodSource("tokensWithABlankEntry")
    void theConstructorRejectsABlankOrMissingToken(List<String> tokens) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new RunnerConfig(product, LPGEndpoint.NA_TEST, tokens, secret));

        assertEquals("merchantTokens has a blank entry", e.getMessage());
    }

    static Stream<List<String>> tokensWithABlankEntry() {
        return Stream.of(List.of("t", " "), Arrays.asList("t", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NA_TEST", "EU_TEST", "AP_TEST"})
    void allowsTestEndpoints(String endpoint) {
        assertEquals(LPGEndpoint.valueOf(endpoint), config(endpoint).endpoint());
    }

    @ParameterizedTest
    @EnumSource(value = LPGEndpoint.class, mode = EnumSource.Mode.EXCLUDE, names = {"NA_TEST", "EU_TEST", "AP_TEST"})
    void rejectsEveryOtherEndpoint(LPGEndpoint endpoint) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(endpoint.name()));

        assertEquals("Endpoint not allowed for UAT: " + endpoint + ALLOWED, e.getMessage());
    }

    @Test
    void rejectsUnknownEndpointListingTheAllowedOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config("moon"));

        assertEquals("Unknown endpoint: MOON" + ALLOWED, e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"fake-merchant-token-0-do-not-print", "A1B2C3D4E5F6G7", "ABCDEFGHIJKLMN", "NA_TEST1"})
    void anUnknownEndpointThatDoesNotLookLikeANameIsNotShown(String endpoint) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(endpoint));

        assertEquals("Unknown endpoint (not shown)" + ALLOWED, e.getMessage());
    }

    @Test
    void theEndpointNameIgnoresCaseAndSurroundingWhitespace() {
        assertEquals(LPGEndpoint.NA_TEST, config("\u2003na_test ").endpoint());
    }

    @Test
    void theConstructorChecksEveryComponent() {
        IllegalArgumentException prod = assertThrows(IllegalArgumentException.class,
                () -> new RunnerConfig(product, LPGEndpoint.NA_PROD, List.of("t"), secret));
        IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
                () -> new RunnerConfig(product, null, List.of("t"), secret));
        IllegalArgumentException noTokens = assertThrows(IllegalArgumentException.class,
                () -> new RunnerConfig(product, LPGEndpoint.NA_TEST, null, secret));

        assertEquals("Endpoint not allowed for UAT: NA_PROD" + ALLOWED, prod.getMessage());
        assertEquals("Endpoint not allowed for UAT: null" + ALLOWED, none.getMessage());
        assertEquals("merchantTokens must hold 1-5 tokens, found 0", noTokens.getMessage());
        assertEquals("product", assertThrows(NullPointerException.class,
                () -> new RunnerConfig(null, LPGEndpoint.NA_TEST, List.of("t"), secret)).getMessage());
        assertEquals("secret", assertThrows(NullPointerException.class,
                () -> new RunnerConfig(product, LPGEndpoint.NA_TEST, List.of("t"), null)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"partnerCode", "marketplace", "productCode", "currency", "endpoint"})
    void namesTheMissingSetting(String missing) {
        Map<String, String> values = new HashMap<>(Map.of("partnerCode", "YOUR_PARTNER_CODE", "marketplace", "US",
                "productCode", "YOUR_PRODUCT_CODE", "currency", "USD", "endpoint", "NA_TEST"));
        values.put(missing, missing.equals("endpoint") ? null : " ");
        StackSettings settings = new StackSettings(values.get("partnerCode"), values.get("marketplace"),
                values.get("productCode"), values.get("currency"), values.get("endpoint"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RunnerConfig.fromSecretJson(FakeSecrets.json(), settings));

        assertEquals("Missing setting: " + missing, e.getMessage());
    }

    @Test
    void toStringHidesTokensAndSecret() {
        String text = config("NA_TEST").toString();

        assertEquals("RunnerConfig[product=Product[partnerCode=YOUR_PARTNER_CODE, marketplace=US,"
                + " productCode=YOUR_PRODUCT_CODE, currency=CNY], endpoint=NA_TEST, merchantTokens=2 token(s),"
                + " secret=PartnerSecret[<redacted>]]", text);
    }

    @Test
    void merchantTokenPicksByIndex() {
        RunnerConfig config = new RunnerConfig(product, LPGEndpoint.NA_TEST, List.of("token-a", "token-b"), secret);

        assertEquals("token-b", config.merchantToken(1));
        for (int index : new int[] {-1, 2}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> config.merchantToken(index));
            assertEquals("Invalid run option: merchantIndex (the secret has 2 token(s))", e.getMessage());
        }
    }
}
