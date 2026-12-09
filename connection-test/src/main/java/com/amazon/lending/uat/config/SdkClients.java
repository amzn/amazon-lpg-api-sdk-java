/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.client.impl.DefaultLendingPartnerGatewayClient;
import com.amazon.lending.security.DecryptionKey;
import com.amazon.lending.security.EncryptionKey;
import com.amazon.lending.security.SecurityKey;
import com.amazon.lending.security.SecurityKeyProvider;

/** Creates an initialised SDK client. */
public final class SdkClients {

    private SdkClients() {
    }

    /**
     * Creates an initialised client for {@code config}, reading each key first so an unreadable one is reported by its
     * secret field.
     */
    public static LendingPartnerGatewayClient create(RunnerConfig config) throws Exception {
        PartnerSecret secret = config.secret();
        readKeys(secret);
        LendingPartnerGatewayClient client = new DefaultLendingPartnerGatewayClient();
        client.initialize(new SdkSecurityConfig(secret), new SdkAwsConfig(secret),
                new SdkLpgConfig(config.endpoint()));
        return client;
    }

    /**
     * Reads each of {@code secret}'s keys as the SDK will, offline.
     *
     * @throws UnreadableKeyException naming the secret field of a key the SDK cannot read
     */
    public static void readKeys(PartnerSecret secret) {
        SdkSecurityConfig security = new SdkSecurityConfig(secret);
        read(security.getSigningPrivateKeyProvider(), secret.signing(), DecryptionKey.class);
        read(security.getEncryptionPrivateKeyProvider(), secret.encryption(), DecryptionKey.class);
        read(security.getAmazonEncryptionPublicKeyProvider(), secret.amazonEncryption(), EncryptionKey.class);
        read(security.getAmazonSigningPublicKeyProvider(), secret.amazonSigning(), EncryptionKey.class);
    }

    private static void read(SecurityKeyProvider provider, KeyMaterial key, Class<? extends SecurityKey> type) {
        try {
            provider.getKeyById(key.keyId(), type);
        } catch (Exception e) {
            // Only the exception's class is kept because its message could contain key text.
            throw new UnreadableKeyException(key.field(), e.getClass().getSimpleName());
        }
    }
}
