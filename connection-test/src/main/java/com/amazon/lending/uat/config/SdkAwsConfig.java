/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.config.AWSConfig;

record SdkAwsConfig(PartnerSecret secret) implements AWSConfig {

    @Override
    public String getApiKey() {
        return secret.apiKey();
    }

    @Override
    public String getAwsAccessKey() {
        return secret.aws().accessKey();
    }

    @Override
    public String getAwsSecretKey() {
        return secret.aws().secretKey();
    }

    @Override
    public String getRoleArn() {
        return secret.aws().roleArn();
    }

    @Override
    public String getSessionName() {
        return secret.aws().sessionName();
    }
}
