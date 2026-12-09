/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.config.SecurityConfig;
import com.amazon.lending.security.SecurityKeyProvider;
import com.amazon.lending.security.impl.StringSecurityKeyProvider;

/** Security config from the partner secret's PEM keys, with no standby or verification keys. */
record SdkSecurityConfig(PartnerSecret secret) implements SecurityConfig {

    @Override
    public SecurityKeyProvider getAmazonSigningPublicKeyProvider() {
        return provider(secret.amazonSigning());
    }

    @Override
    public String getDefaultAmazonSigningKeyId() {
        return secret.amazonSigning().keyId();
    }

    @Override
    public SecurityKeyProvider getAmazonEncryptionPublicKeyProvider() {
        return provider(secret.amazonEncryption());
    }

    @Override
    public String getDefaultAmazonEncryptionKeyId() {
        return secret.amazonEncryption().keyId();
    }

    @Override
    public SecurityKeyProvider getSigningPrivateKeyProvider() {
        return provider(secret.signing());
    }

    @Override
    public String getDefaultSigningKeyId() {
        return secret.signing().keyId();
    }

    @Override
    public SecurityKeyProvider getEncryptionPrivateKeyProvider() {
        return provider(secret.encryption());
    }

    @Override
    public String getDefaultEncryptionKeyId() {
        return secret.encryption().keyId();
    }

    private static SecurityKeyProvider provider(KeyMaterial key) {
        return new StringSecurityKeyProvider(key.pem(), key.keyId());
    }
}
