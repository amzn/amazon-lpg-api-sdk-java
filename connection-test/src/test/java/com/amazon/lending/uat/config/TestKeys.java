/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;

/** Secret fields with RSA keys generated for the test run, so the real SDK can initialise with them. */
public final class TestKeys {
    private static final KeyPair PARTNER = rsa();
    private static final KeyPair AMAZON = rsa();

    private TestKeys() {
    }

    /** {@link FakeSecrets#fields}, with the four keys replaced by the generated ones. */
    public static Map<String, Object> fields() {
        Map<String, Object> fields = FakeSecrets.fields();
        fields.put("signingPrivateKey", pem("PRIVATE KEY", PARTNER.getPrivate().getEncoded()));
        fields.put("encryptionPrivateKey", pem("PRIVATE KEY", PARTNER.getPrivate().getEncoded()));
        fields.put("amazonSigningPublicKey", pem("PUBLIC KEY", AMAZON.getPublic().getEncoded()));
        fields.put("amazonEncryptionPublicKey", pem("PUBLIC KEY", AMAZON.getPublic().getEncoded()));
        return fields;
    }

    private static KeyPair rsa() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String kind, byte[] der) {
        return FakeSecrets.pem(kind,
                Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der));
    }
}
