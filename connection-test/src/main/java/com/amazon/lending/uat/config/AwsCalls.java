/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.awscore.client.builder.AwsSyncClientBuilder;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;

import java.time.Duration;

/** The bounds on each AWS call the runner makes itself, so a call that cannot connect or hangs fails in seconds. */
public final class AwsCalls {
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
    static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);

    private AwsCalls() {
    }

    /**
     * Whether an AWS service answered and refused the call, rather than throttling, failing itself or not answering.
     */
    public static boolean refused(RuntimeException e) {
        return e instanceof AwsServiceException aws && !aws.isThrottlingException() && aws.statusCode() < 500;
    }

    /** Returns {@code builder} with the call bounds set. */
    public static <B extends AwsSyncClientBuilder<B, ?> & AwsClientBuilder<B, ?>> B bounded(B builder) {
        return builder.httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(CONNECT_TIMEOUT)
                        .socketTimeout(READ_TIMEOUT))
                .overrideConfiguration(config -> config.apiCallTimeout(CALL_TIMEOUT));
    }
}
