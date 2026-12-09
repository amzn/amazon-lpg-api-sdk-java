/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** The partner's credentials and keys parsed from the Secrets Manager secret, never printed by {@link #toString()}. */
public record PartnerSecret(
        String apiKey,
        AwsCredentials aws,
        KeyMaterial signing,
        KeyMaterial encryption,
        KeyMaterial amazonSigning,
        KeyMaterial amazonEncryption) {

    private static final String AWS_ACCESS_KEY = "awsAccessKey";
    private static final String AWS_SECRET_KEY = "awsSecretKey";
    private static final String ROLE_ARN = "roleArn";
    private static final String API_KEY = "apiKey";
    private static final String SIGNING_PRIVATE_KEY = "signingPrivateKey";
    private static final String SIGNING_KEY_ID = "signingKeyId";
    private static final String ENCRYPTION_PRIVATE_KEY = "encryptionPrivateKey";
    private static final String ENCRYPTION_KEY_ID = "encryptionKeyId";
    private static final String AMAZON_SIGNING_PUBLIC_KEY = "amazonSigningPublicKey";
    private static final String AMAZON_SIGNING_KEY_ID = "amazonSigningKeyId";
    private static final String AMAZON_ENCRYPTION_PUBLIC_KEY = "amazonEncryptionPublicKey";
    private static final String AMAZON_ENCRYPTION_KEY_ID = "amazonEncryptionKeyId";
    /** Required JSON keys. */
    public static final List<String> REQUIRED_FIELDS = List.of(
            AWS_ACCESS_KEY, AWS_SECRET_KEY, ROLE_ARN, API_KEY,
            SIGNING_PRIVATE_KEY, SIGNING_KEY_ID, ENCRYPTION_PRIVATE_KEY, ENCRYPTION_KEY_ID,
            AMAZON_SIGNING_PUBLIC_KEY, AMAZON_SIGNING_KEY_ID, AMAZON_ENCRYPTION_PUBLIC_KEY, AMAZON_ENCRYPTION_KEY_ID);
    private static final String SESSION_NAME = "sessionName";
    /** The JSON key of the merchant tokens: 1-5 test merchant tokens, in the secret file. */
    public static final String MERCHANT_TOKENS = "merchantTokens";
    /** Used when the secret has no {@code sessionName}. */
    public static final String DEFAULT_SESSION_NAME = "lpg-uat-runner";
    private static final Set<String> KNOWN_FIELDS = known();
    /** Role session names accepted here: the STS form without + and =, which the SDK sends unencoded. */
    private static final Pattern SESSION_NAME_FORM = Pattern.compile("[\\w,.@-]{2,64}");
    /** Keys shaped like one of the field names, which are safe to name in an error message. */
    private static final Pattern FIELD_NAME_FORM = Pattern.compile("[a-z][A-Za-z]{0,"
            + (KNOWN_FIELDS.stream().mapToInt(String::length).max().orElseThrow() - 1) + "}");
    private static final ObjectReader STRICT_JSON = Support.mapper().reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).with(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    private static final String LINE_BREAKS = "in JSON, write each PEM line break as \\n";

    /** Parses and validates the secret JSON, failing on the first problem without quoting any value. */
    public static PartnerSecret fromJson(String secretJson) {
        return from(parse(secretJson));
    }

    /** The secret in {@code root}, a {@link #parse}d object; throws as {@link #fromJson} does. */
    public static PartnerSecret from(JsonNode root) {
        AwsCredentials aws = new AwsCredentials(
                required(root, AWS_ACCESS_KEY),
                required(root, AWS_SECRET_KEY),
                required(root, ROLE_ARN),
                sessionName(root));
        String apiKey = required(root, API_KEY);
        return new PartnerSecret(apiKey, aws,
                key(root, SIGNING_PRIVATE_KEY, SIGNING_KEY_ID),
                key(root, ENCRYPTION_PRIVATE_KEY, ENCRYPTION_KEY_ID),
                key(root, AMAZON_SIGNING_PUBLIC_KEY, AMAZON_SIGNING_KEY_ID),
                key(root, AMAZON_ENCRYPTION_PUBLIC_KEY, AMAZON_ENCRYPTION_KEY_ID));
    }

    /**
     * The secret's JSON object, checked as {@link #fromJson} checks it but without the required fields.
     *
     * @throws IllegalArgumentException when the JSON is not one object, or holds an unknown or repeated field
     */
    public static JsonNode parse(String secretJson) {
        if (secretJson == null || withoutByteOrderMark(secretJson).isBlank()) {
            throw new IllegalArgumentException("Secret is empty; fill it with the JSON in docs/secret-file.md");
        }
        JsonNode root;
        try {
            root = STRICT_JSON.readTree(withoutByteOrderMark(secretJson));
        } catch (JsonProcessingException e) {
            // Only the error location is reported: the parser message, and so its cause, quotes the input.
            String where = Optional.ofNullable(e.getLocation())
                    .map(at -> ", at line " + at.getLineNr() + ", column " + at.getColumnNr()).orElse("");
            throw new IllegalArgumentException("Secret is not valid JSON, gives a field twice or has text after the"
                    + " object" + where + "; " + LINE_BREAKS);
        }
        if (!root.isObject()) {
            throw new IllegalArgumentException("Secret must be one JSON object with the fields in docs/secret-file.md");
        }
        for (Iterator<String> names = root.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!KNOWN_FIELDS.contains(name)) {
                throw new IllegalArgumentException("Secret has an unknown field"
                        + (FIELD_NAME_FORM.matcher(name).matches() ? ": " + name : " (not shown)")
                        + "; see docs/secret-file.md");
            }
        }
        return root;
    }

    private static String withoutByteOrderMark(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private static Set<String> known() {
        Set<String> fields = new HashSet<>(REQUIRED_FIELDS);
        fields.add(SESSION_NAME);
        fields.add(MERCHANT_TOKENS);
        return Set.copyOf(fields);
    }

    private static String sessionName(JsonNode root) {
        if (!root.has(SESSION_NAME)) {
            return DEFAULT_SESSION_NAME;
        }
        return optional(root, SESSION_NAME).filter(name -> SESSION_NAME_FORM.matcher(name).matches())
                .orElseThrow(() -> new IllegalArgumentException("Secret field " + SESSION_NAME
                        + " must be 2-64 letters, digits or ,.@_- (or leave it out)"));
    }

    private static KeyMaterial key(JsonNode root, String pemField, String keyIdField) {
        String pem = required(root, pemField);
        pemProblem(pemField, pem).ifPresent(problem -> {
            throw new IllegalArgumentException("Secret field " + problem);
        });
        return new KeyMaterial(pemField, pem, required(root, keyIdField));
    }

    private static Optional<String> pemProblem(String field, String pem) {
        boolean privateKey = field.endsWith("PrivateKey");
        String kind = privateKey ? "PRIVATE KEY" : "PUBLIC KEY";
        // A literal backslash-n means the line breaks were escaped twice.
        if (pem.contains("\\n")) {
            return Optional.of(field + " holds \\n as text instead of line breaks; " + LINE_BREAKS);
        }
        if (pem.startsWith("-----BEGIN " + kind + "-----") && pem.endsWith("-----END " + kind + "-----")
                && pem.indexOf("-----BEGIN ") == pem.lastIndexOf("-----BEGIN ")) {
            return Optional.empty();
        }
        // A PKCS#1 key of the expected kind only needs converting; one of the wrong kind falls through.
        if (pem.contains(privateKey ? "-----BEGIN RSA PRIVATE KEY-----" : "-----BEGIN RSA PUBLIC KEY-----")) {
            return Optional.of(field + " is a PKCS#1 key (BEGIN RSA ...): convert it with " + (privateKey
                    ? "openssl pkcs8 -topk8 -nocrypt" : "openssl rsa -RSAPublicKey_in -pubout"));
        }
        String expected = field + " is not one " + (privateKey ? "PEM PKCS#8 private key (BEGIN PRIVATE KEY)"
                : "PEM public key (BEGIN PUBLIC KEY)") + ", from its BEGIN line to its END line";
        return Optional.of(pem.contains("-----BEGIN ") ? expected : expected + "; " + LINE_BREAKS);
    }

    private static String required(JsonNode root, String field) {
        return optional(root, field)
                .orElseThrow(() -> new IllegalArgumentException("Secret is missing required text field: " + field));
    }

    private static Optional<String> optional(JsonNode root, String field) {
        return Optional.ofNullable(root.get(field)).filter(JsonNode::isTextual).map(JsonNode::asText)
                .map(String::strip).filter(text -> !text.isEmpty());
    }

    @Override
    public String toString() {
        return "PartnerSecret[<redacted>]";
    }
}
