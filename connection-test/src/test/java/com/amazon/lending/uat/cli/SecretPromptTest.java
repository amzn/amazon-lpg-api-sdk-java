/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.PartnerSecret;
import com.amazon.lending.uat.config.TestKeys;
import com.amazon.lending.uat.config.UnreadableKeyException;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

class SecretPromptTest {
    private final List<String> prompts = new ArrayList<>();
    @TempDir
    Path dir;

    /** The test secret without merchantTokens. */
    private static String noTokens() {
        Map<String, Object> fields = TestKeys.fields();
        fields.remove(PartnerSecret.MERCHANT_TOKENS);
        return FakeSecrets.json(fields);
    }

    /** Answers each prompt with the next line; null once they run out. */
    private SecretPrompt.Terminal answering(List<String> lines) {
        Deque<String> left = new ArrayDeque<>(lines);
        return prompt -> {
            prompts.add(prompt);
            return left.poll();
        };
    }

    /** One answer per field of the fake secret, a PEM key line by line, then the session name. */
    static List<String> answers(String sessionName) {
        return answers(FakeSecrets.fields(), sessionName);
    }

    /** One answer per field of {@code fields}, a PEM key line by line, then the session name. */
    static List<String> answers(Map<String, Object> fields, String sessionName) {
        List<String> lines = new ArrayList<>();
        for (String field : PartnerSecret.REQUIRED_FIELDS) {
            String value = (String) fields.get(field);
            if (field.endsWith("PrivateKey") || field.endsWith("PublicKey")) {
                lines.addAll(List.of(value.split("\n")));
            } else {
                lines.add("  " + value + " ");
            }
        }
        lines.add(sessionName);
        return lines;
    }

    private UatConfig config() throws IOException {
        return UatConfig.load(Files.writeString(dir.resolve("uat.config"), UatConfigs.text()));
    }

    @Test
    void buildsTheSecretJsonWithMultiLinePemsAndNeverPromptsWithAValue() throws Exception {
        JsonNode json = Support.mapper().readTree(SecretPrompt.read(answering(answers(""))));

        assertEquals(typed(), json);
        assertFalse(json.has("sessionName"), "Enter keeps the default session name");
        FakeSecrets.assertNoSecretValues(String.join("\n", prompts));
    }

    /** The fake secret as typed in: every field, each PEM ending in a line break, no tokens. */
    private static JsonNode typed() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.remove(PartnerSecret.MERCHANT_TOKENS);
        fields.replaceAll((field, value) -> field.endsWith("PrivateKey") || field.endsWith("PublicKey")
                ? value + "\n" : value);
        return Support.mapper().valueToTree(fields);
    }

    @Test
    void aBlankAnswerIsAskedForAgain() throws Exception {
        List<String> lines = new ArrayList<>(answers(""));
        lines.add(lines.indexOf("-----END PRIVATE KEY-----") + 1, "  ");

        assertEquals(typed(), Support.mapper().readTree(SecretPrompt.read(answering(lines))));
        assertTrue(prompts.contains("\nsigningKeyId is required: "), prompts.toString());
    }

    @Test
    void aPemPastedOnOneLineEndsThereAndIsNamed() throws IOException {
        List<String> lines = new ArrayList<>(answers(""));
        int begin = lines.indexOf("-----BEGIN PRIVATE KEY-----");
        lines.subList(begin, begin + 3).clear();
        lines.add(begin, "-----BEGIN PRIVATE KEY-----\\nFAKE\\n-----END PRIVATE KEY-----");
        String typed = SecretPrompt.read(answering(lines));
        UatConfig config = config();

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.withMerchantTokens(typed, config, null));

        assertTrue(e.getMessage().startsWith("Secret field signingPrivateKey holds \\n as text"), e.getMessage());
    }

    @Test
    void keepsATypedSessionName() throws Exception {
        assertEquals("my-session", Support.mapper().readTree(SecretPrompt.read(answering(answers("my-session"))))
                .get("sessionName").asText());
    }

    @Test
    void aPemEndsAtABlankLineToo() throws Exception {
        List<String> lines = new ArrayList<>(answers(""));
        int end = lines.indexOf("-----END PRIVATE KEY-----");
        lines.set(end, "");

        String pem = Support.mapper().readTree(SecretPrompt.read(answering(lines))).get("signingPrivateKey").asText();

        assertEquals("-----BEGIN PRIVATE KEY-----\nFAKE-signingPrivateKey\n", pem);
    }

    @Test
    void mergingChecksTheWholeSecret() throws Exception {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.remove("roleArn");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.withMerchantTokens(FakeSecrets.json(fields), config(), null));
        assertEquals("Secret is missing required text field: roleArn", e.getMessage());
    }

    @Test
    void aKeyTheSdkCannotReadIsRefusedByItsField() throws IOException {
        Map<String, Object> fields = TestKeys.fields();
        fields.put("signingPrivateKey", FakeSecrets.value("signingPrivateKey"));
        UatConfig config = config();

        UnreadableKeyException e = assertThrows(UnreadableKeyException.class,
                () -> SecretPrompt.withMerchantTokens(FakeSecrets.json(fields), config, null));

        assertTrue(e.getMessage().startsWith("Secret field signingPrivateKey is not a key the SDK can read"));
    }

    @Test
    void theEndOfTheInputStopsAtTheFieldItReachedWithoutAnyValue() throws Exception {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.read(answering(answers("").subList(0, 3))));

        assertEquals("The input ended at apiKey; nothing was loaded", e.getMessage());
        assertEquals(4, prompts.size());
        List<String> lines = answers("");
        List<String> midPem = lines.subList(0, lines.indexOf("-----BEGIN PRIVATE KEY-----") + 2);
        assertEquals("The input ended inside signingPrivateKey; nothing was loaded", assertThrows(
                IllegalArgumentException.class, () -> SecretPrompt.read(answering(midPem))).getMessage());
        assertThrows(IllegalArgumentException.class, () -> SecretPrompt.read(answering(List.of(""))),
                "the end of the input after a blank answer");
        List<String> noSessionName = answers("").subList(0, answers("").size() - 1);
        assertFalse(Support.mapper().readTree(SecretPrompt.read(answering(noSessionName))).has("sessionName"),
                "the end of the input at sessionName keeps the default");
    }

    @Test
    void linesReadsLinesAndPromptsOnTheGivenStream() {
        ByteArrayOutputStream prompted = new ByteArrayOutputStream();
        SecretPrompt.Terminal terminal = SecretPrompt.lines(new BufferedReader(new StringReader("first\n")),
                new PrintStream(prompted, true, StandardCharsets.UTF_8));

        assertEquals("first", terminal.readLine("apiKey: "));
        assertNull(terminal.readLine("next: "));
        assertEquals("apiKey: next: ", prompted.toString(StandardCharsets.UTF_8));
    }

    @Test
    void aReadFailureIsUnchecked() throws IOException {
        try (BufferedReader broken = new BufferedReader(new Reader() {
            @Override
            public int read(char[] buffer, int offset, int length) throws IOException {
                throw new IOException("terminal closed");
            }

            @Override
            public void close() {
            }
        })) {
            SecretPrompt.Terminal terminal = SecretPrompt.lines(broken,
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

            UncheckedIOException e = assertThrows(UncheckedIOException.class, () -> terminal.readLine("apiKey: "));
            assertEquals("terminal closed", e.getCause().getMessage());
        }
    }

    @Test
    void theSecretsOwnTokensAreKept() throws Exception {
        Map<String, Object> fields = TestKeys.fields();
        fields.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-token-file"));
        String own = FakeSecrets.json(fields);
        UatConfig noTokensInConfig = config();

        JsonNode kept = Support.mapper().readTree(SecretPrompt.withMerchantTokens(own, noTokensInConfig, null));

        assertEquals("[\"fake-token-file\"]", kept.get(PartnerSecret.MERCHANT_TOKENS).toString());
        assertEquals(FakeSecrets.value("roleArn"), kept.get("roleArn").asText());
        Map<String, Object> six = TestKeys.fields();
        six.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-1", "fake-2", "fake-3", "fake-4", "fake-5", "fake-6"));
        assertEquals("merchantTokens must hold 1-5 tokens, found 6", assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.withMerchantTokens(FakeSecrets.json(six), noTokensInConfig, null)).getMessage(),
                "the tokens are checked as the Lambda reads them");
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.withMerchantTokens(noTokens(), noTokensInConfig, null));
        assertTrue(missing.getMessage().startsWith("The secret has no merchantTokens: add"), missing.getMessage());
    }

    @Test
    void aSecretWithoutTokensIsAskedForThem() throws Exception {
        UatConfig noTokensInConfig = config();
        String typed = noTokens();

        JsonNode merged = Support.mapper().readTree(SecretPrompt.withMerchantTokens(typed, noTokensInConfig,
                answering(List.of("fake-a, fake-b"))));

        assertEquals("[\"fake-a\",\"fake-b\"]", merged.get(PartnerSecret.MERCHANT_TOKENS).toString());
        assertTrue(prompts.get(0).startsWith("\nmerchantTokens (1-5 test merchant tokens"), prompts.toString());
        assertThrows(IllegalArgumentException.class, () -> SecretPrompt.withMerchantTokens(typed, noTokensInConfig,
                answering(List.of())), "no answer: nothing is loaded");
        Map<String, Object> fields = TestKeys.fields();
        fields.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-c"));
        prompts.clear();
        assertEquals("[\"fake-c\"]", Support.mapper().readTree(SecretPrompt.withMerchantTokens(FakeSecrets.json(
                fields), noTokensInConfig, answering(List.of("never-asked")))).get(PartnerSecret.MERCHANT_TOKENS).toString(),
                "the secret's own tokens, without asking");
        assertEquals(List.of(), prompts);
    }

    /** Example text is refused however the secret arrives; a value pasted over a field name is never named. */
    @Test
    void theExamplesTextIsRefusedAndAValueInAFieldNameIsNotShown() throws Exception {
        UatConfig noTokensInConfig = config();
        Map<String, Object> example = TestKeys.fields();
        example.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-token-1", "<test merchant token 2>"));
        Map<String, Object> pasted = TestKeys.fields();
        pasted.put("pasted_value_ABC123", "<your API key>");

        String refused = assertThrows(IllegalArgumentException.class, () -> SecretPrompt.withMerchantTokens(
                FakeSecrets.json(example), noTokensInConfig, null)).getMessage();
        String hidden = assertThrows(IllegalArgumentException.class, () -> SecretPrompt.withMerchantTokens(
                FakeSecrets.json(pasted), noTokensInConfig, null)).getMessage();

        assertTrue(refused.startsWith("Secret field merchantTokens still holds the example's <...> text"), refused);
        assertTrue(hidden.contains("(not shown)") && !hidden.contains("pasted_value"), hidden);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> SecretPrompt.withMerchantTokens(noTokens(),
                noTokensInConfig, answering(List.of("<test merchant token 1>")))).getMessage().startsWith("Secret field"
                + " merchantTokens"), "typed-in tokens too");
    }
}
