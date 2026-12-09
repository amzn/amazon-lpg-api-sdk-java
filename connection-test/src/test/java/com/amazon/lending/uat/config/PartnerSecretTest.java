/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.steps.Support;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

class PartnerSecretTest {
    private static final String LINE_BREAKS = "; in JSON, write each PEM line break as \\n";
    private static final String INVALID_JSON =
            "Secret is not valid JSON, gives a field twice or has text after the object";
    private static final Pattern INVALID_JSON_AT =
            Pattern.compile(Pattern.quote(INVALID_JSON) + ", at line \\d+, column \\d+" + Pattern.quote(LINE_BREAKS));

    @Test
    void parsesAllFields() {
        PartnerSecret secret = PartnerSecret.fromJson(FakeSecrets.json());

        assertEquals(FakeSecrets.value("awsAccessKey"), secret.aws().accessKey());
        assertEquals(FakeSecrets.value("awsSecretKey"), secret.aws().secretKey());
        assertEquals(FakeSecrets.value("roleArn"), secret.aws().roleArn());
        assertEquals(FakeSecrets.value("apiKey"), secret.apiKey());
        assertEquals(FakeSecrets.value("signingPrivateKey"), secret.signing().pem());
        assertEquals(FakeSecrets.value("signingKeyId"), secret.signing().keyId());
        assertEquals(FakeSecrets.value("encryptionPrivateKey"), secret.encryption().pem());
        assertEquals(FakeSecrets.value("encryptionKeyId"), secret.encryption().keyId());
        assertEquals(FakeSecrets.value("amazonSigningPublicKey"), secret.amazonSigning().pem());
        assertEquals(FakeSecrets.value("amazonSigningKeyId"), secret.amazonSigning().keyId());
        assertEquals(FakeSecrets.value("amazonEncryptionPublicKey"), secret.amazonEncryption().pem());
        assertEquals(FakeSecrets.value("amazonEncryptionKeyId"), secret.amazonEncryption().keyId());
        assertEquals(PartnerSecret.DEFAULT_SESSION_NAME, secret.aws().sessionName());
    }

    @Test
    void keepsExplicitSessionName() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("sessionName", "my-session");

        assertEquals("my-session", PartnerSecret.fromJson(FakeSecrets.json(fields)).aws().sessionName());
    }

    @ParameterizedTest
    @FieldSource("com.amazon.lending.uat.config.PartnerSecret#REQUIRED_FIELDS")
    void missingFieldIsNamedWithoutValues(String field) {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.remove(field);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret is missing required text field: " + field, e.getMessage());
        assertNull(e.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"  \"", "42", "{}", "null"})
    void aBlankOrNonTextFieldCountsAsMissing(String value) throws Exception {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("apiKey", Support.mapper().readValue(value, Object.class));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret is missing required text field: apiKey", e.getMessage());
    }

    @Test
    void invalidJsonDoesNotEchoInput() {
        String broken = FakeSecrets.json().substring(0, 60);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PartnerSecret.fromJson(broken));

        assertTrue(INVALID_JSON_AT.matcher(e.getMessage()).matches(), e.getMessage());
        assertNull(e.getCause());
    }

    @Test
    void aRawLineBreakInAPemIsInvalidJson() {
        String raw = FakeSecrets.json().replace("\\n", "\n");

        String message = assertThrows(IllegalArgumentException.class, () -> PartnerSecret.fromJson(raw)).getMessage();

        assertTrue(INVALID_JSON_AT.matcher(message).matches(), message);
    }

    @Test
    void invalidJsonSaysWhereItStopped() {
        String message = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson("{\n  \"apiKey\": oops\n}")).getMessage();

        assertEquals(INVALID_JSON + ", at line 2, column 13" + LINE_BREAKS, message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"apiKey\":\"a\",\"apiKey\":\"b\"}", "{\"apiKey\":\"a\"} trailing", "{} {}"})
    void aRepeatedFieldOrTrailingTextIsInvalid(String json) {
        String message = assertThrows(IllegalArgumentException.class, () -> PartnerSecret.fromJson(json)).getMessage();

        assertTrue(INVALID_JSON_AT.matcher(message).matches(), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"text\"", "12"})
    void rejectsNonObject(String json) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PartnerSecret.fromJson(json));

        assertEquals("Secret must be one JSON object with the fields in docs/secret-file.md", e.getMessage());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\uFEFF \n"})
    void rejectsEmpty(String json) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PartnerSecret.fromJson(json));

        assertEquals("Secret is empty; fill it with the JSON in docs/secret-file.md", e.getMessage());
    }

    @Test
    void nestedPartsAreRedactedToo() {
        PartnerSecret secret = PartnerSecret.fromJson(FakeSecrets.json());

        assertEquals("AwsCredentials[<redacted>]", secret.aws().toString());
        assertEquals("KeyMaterial[<redacted>]", secret.signing().toString());
        assertEquals("KeyMaterial[<redacted>]", secret.amazonEncryption().toString());
    }

    @Test
    void toStringIsRedacted() {
        String text = PartnerSecret.fromJson(FakeSecrets.json()).toString();

        assertEquals("PartnerSecret[<redacted>]", text);
    }

    static Stream<Arguments> keysTheSdkCannotRead() {
        return Stream.of(
                Arguments.of("encryptionPrivateKey", "-----BEGIN RSA PRIVATE KEY-----\nFAKE",
                        "encryptionPrivateKey is a PKCS#1 key (BEGIN RSA ...): convert it with openssl pkcs8 -topk8"
                        + " -nocrypt"),
                Arguments.of("amazonSigningPublicKey", "-----BEGIN RSA PUBLIC KEY-----\nFAKE", "amazonSigningPublicKey"
                        + " is a PKCS#1 key (BEGIN RSA ...): convert it with openssl rsa -RSAPublicKey_in -pubout"),
                Arguments.of("signingPrivateKey", "MIIE", "signingPrivateKey is not one PEM PKCS#8 private key (BEGIN"
                        + " PRIVATE KEY), from its BEGIN line to its END line" + LINE_BREAKS),
                Arguments.of("amazonEncryptionPublicKey", FakeSecrets.value("signingPrivateKey"),
                        "amazonEncryptionPublicKey is not one PEM public key (BEGIN PUBLIC KEY), from its BEGIN line to"
                        + " its END line"),
                Arguments.of("signingPrivateKey", "-----BEGIN RSA PUBLIC KEY-----\nFAKE\n-----END RSA PUBLIC KEY-----",
                        "signingPrivateKey is not one PEM PKCS#8 private key (BEGIN PRIVATE KEY), from its BEGIN line"
                        + " to its END line"),
                // A PKCS#12 export with Bag Attributes lines before the key.
                Arguments.of("signingPrivateKey", "Bag Attributes\n" + FakeSecrets.value("signingPrivateKey"),
                        "signingPrivateKey is not one PEM PKCS#8 private key (BEGIN PRIVATE KEY), from its BEGIN line"
                        + " to its END line"),
                Arguments.of("amazonSigningPublicKey", FakeSecrets.value("amazonSigningPublicKey") + "\nlocalKeyID",
                        "amazonSigningPublicKey is not one PEM public key (BEGIN PUBLIC KEY), from its BEGIN line to"
                        + " its END line"),
                Arguments.of("signingPrivateKey", FakeSecrets.value("signingPrivateKey") + "\n"
                        + FakeSecrets.value("encryptionPrivateKey"), "signingPrivateKey is not one PEM PKCS#8 private"
                        + " key (BEGIN PRIVATE KEY), from its BEGIN line to its END line"),
                // The line breaks escaped twice: the JSON string holds a backslash and an n.
                Arguments.of("signingPrivateKey", "-----BEGIN PRIVATE KEY-----\\nFAKE\\n-----END PRIVATE KEY-----",
                        "signingPrivateKey holds \\n as text instead of line breaks" + LINE_BREAKS));
    }

    @ParameterizedTest
    @MethodSource("keysTheSdkCannotRead")
    void aKeyInAFormTheSdkCannotReadIsNamedWithoutItsValue(String field, String pem, String problem) {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put(field, pem);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret field " + problem, e.getMessage());
    }

    @Test
    void theSigningAndEncryptionKeysMayBeTheSame() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("encryptionPrivateKey", FakeSecrets.value("signingPrivateKey"));

        assertEquals(FakeSecrets.value("signingPrivateKey"),
                PartnerSecret.fromJson(FakeSecrets.json(fields)).encryption().pem());
    }

    @Test
    void anUnknownFieldIsNamed() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("sesionName", "my-session");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret has an unknown field: sesionName; see docs/secret-file.md", e.getMessage());
    }

    @Test
    void anUnknownFieldThatDoesNotLookLikeANameIsNotEchoed() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put(FakeSecrets.value("signingPrivateKey"), "signingPrivateKey");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret has an unknown field (not shown); see docs/secret-file.md", e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PASTEDVALUEINCAPITALS", "abcdefghijklmnopqrstuvwxyzabcdefghijklmn",
        "aCamelCaseNameLongerThanAnyFieldName"})
    void anUnknownFieldNotShapedLikeAFieldNameIsNotEchoed(String name) {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put(name, "x");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret has an unknown field (not shown); see docs/secret-file.md", e.getMessage());
    }

    @Test
    void anUnknownFieldIsShownUpToTheLongestFieldNamesLength() {
        int longest = "amazonEncryptionPublicKey".length();
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("a".repeat(longest), "x");
        Map<String, Object> longer = FakeSecrets.fields();
        longer.put("a".repeat(longest + 1), "x");

        assertEquals("Secret has an unknown field: " + "a".repeat(longest) + "; see docs/secret-file.md", assertThrows(
                IllegalArgumentException.class, () -> PartnerSecret.fromJson(FakeSecrets.json(fields))).getMessage());
        assertEquals("Secret has an unknown field (not shown); see docs/secret-file.md", assertThrows(
                IllegalArgumentException.class, () -> PartnerSecret.fromJson(FakeSecrets.json(longer))).getMessage());
    }

    @Test
    void aLeadingByteOrderMarkIsIgnored() {
        assertEquals(FakeSecrets.value("apiKey"), PartnerSecret.fromJson("\uFEFF" + FakeSecrets.json()).apiKey());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "a,.@_-b", "s123456789012345678901234567890123456789012345678901234567890123"})
    void aSessionNameStsAcceptsIsKept(String name) {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("sessionName", name);

        assertEquals(name, PartnerSecret.fromJson(FakeSecrets.json(fields)).aws().sessionName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"  \"", "42", "\"has space\"", "\"x\"", "\"a+b\"", "\"a=b\"",
        "\"s1234567890123456789012345678901234567890123456789012345678901234\""})
    void aSessionNameStsWouldRefuseIsNamed(String value) throws Exception {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("sessionName", Support.mapper().readValue(value, Object.class));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PartnerSecret.fromJson(FakeSecrets.json(fields)));

        assertEquals("Secret field sessionName must be 2-64 letters, digits or ,.@_- (or leave it out)",
                e.getMessage());
    }

    @Test
    void valuesAreTrimmed() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("apiKey", " " + FakeSecrets.value("apiKey") + "\n");
        fields.put("signingKeyId", FakeSecrets.value("signingKeyId") + " ");
        fields.put("signingPrivateKey", "\n" + FakeSecrets.value("signingPrivateKey") + "\n");

        PartnerSecret secret = PartnerSecret.fromJson(FakeSecrets.json(fields));

        assertEquals(FakeSecrets.value("apiKey"), secret.apiKey());
        assertEquals(FakeSecrets.value("signingKeyId"), secret.signing().keyId());
        assertEquals(FakeSecrets.value("signingPrivateKey"), secret.signing().pem());
    }
}
