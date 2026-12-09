/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.amazon.lending.config.ApiVersion;
import com.amazon.lending.config.LPGEndpoint;
import com.amazon.lending.security.DecryptionKey;
import com.amazon.lending.security.EncryptionKey;
import com.amazon.lending.security.SecurityKey;
import com.amazon.lending.security.SecurityKeyProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

class SdkConfigTest {
    private final PartnerSecret secret = PartnerSecret.fromJson(FakeSecrets.json());

    @Test
    void awsConfigReadsSecret() {
        SdkAwsConfig aws = new SdkAwsConfig(secret);

        assertEquals(FakeSecrets.value("apiKey"), aws.getApiKey());
        assertEquals(FakeSecrets.value("awsAccessKey"), aws.getAwsAccessKey());
        assertEquals(FakeSecrets.value("awsSecretKey"), aws.getAwsSecretKey());
        assertEquals(FakeSecrets.value("roleArn"), aws.getRoleArn());
        assertEquals(PartnerSecret.DEFAULT_SESSION_NAME, aws.getSessionName());
    }

    @Test
    void adaptersPrintNoSecretValue() {
        assertEquals("SdkAwsConfig[secret=PartnerSecret[<redacted>]]", new SdkAwsConfig(secret).toString());
        assertEquals("SdkSecurityConfig[secret=PartnerSecret[<redacted>]]", new SdkSecurityConfig(secret).toString());
    }

    @Test
    void lpgConfigUsesV11() {
        SdkLpgConfig lpg = new SdkLpgConfig(LPGEndpoint.NA_TEST);

        assertEquals(LPGEndpoint.NA_TEST, lpg.getEndpoint());
        assertEquals(ApiVersion.V1_1, lpg.getApiVersion());
    }

    @Test
    void securityConfigNamesEachKeysKid() {
        SdkSecurityConfig security = new SdkSecurityConfig(secret);

        assertEquals(FakeSecrets.value("amazonSigningKeyId"), security.getDefaultAmazonSigningKeyId());
        assertEquals(FakeSecrets.value("amazonEncryptionKeyId"), security.getDefaultAmazonEncryptionKeyId());
        assertEquals(FakeSecrets.value("signingKeyId"), security.getDefaultSigningKeyId());
        assertEquals(FakeSecrets.value("encryptionKeyId"), security.getDefaultEncryptionKeyId());
    }

    @Test
    void eachProviderAnswersOnlyForItsOwnKid() {
        SdkSecurityConfig security = new SdkSecurityConfig(secret);
        record Wired(SecurityKeyProvider provider, String kidField, Class<? extends SecurityKey> type) {
        }
        List<Wired> wiring = List.of(
                new Wired(security.getSigningPrivateKeyProvider(), "signingKeyId", DecryptionKey.class),
                new Wired(security.getEncryptionPrivateKeyProvider(), "encryptionKeyId", DecryptionKey.class),
                new Wired(security.getAmazonSigningPublicKeyProvider(), "amazonSigningKeyId", EncryptionKey.class),
                new Wired(security.getAmazonEncryptionPublicKeyProvider(), "amazonEncryptionKeyId",
                        EncryptionKey.class));

        for (Wired wired : wiring) {
            for (Wired other : wiring) {
                if (other != wired) {
                    assertDoesNotThrow(() -> assertNull(wired.provider()
                            .getKeyById(FakeSecrets.value(other.kidField()), wired.type()), other.kidField()));
                }
            }
            // Asked for its own kid, it decodes the fake key, which is not base64.
            assertThrows(IllegalArgumentException.class,
                    () -> wired.provider().getKeyById(FakeSecrets.value(wired.kidField()), wired.type()));
        }
    }
}
