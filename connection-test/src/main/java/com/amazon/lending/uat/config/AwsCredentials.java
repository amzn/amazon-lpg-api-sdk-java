/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

/** IAM-user credentials used to assume the partner role; {@link #toString()} prints no value. */
public record AwsCredentials(String accessKey, String secretKey, String roleArn, String sessionName) {

    @Override
    public String toString() {
        return "AwsCredentials[<redacted>]";
    }
}
