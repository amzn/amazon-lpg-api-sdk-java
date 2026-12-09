/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;

import java.util.Optional;

class AwsCallsTest {

    @Test
    void aBoundedClientHasTheCallTimeout() {
        try (StsClient sts = AwsCalls.bounded(StsClient.builder().region(Region.AWS_GLOBAL)
                .credentialsProvider(AnonymousCredentialsProvider.create())).build()) {
            assertEquals(Optional.of(AwsCalls.CALL_TIMEOUT),
                    sts.serviceClientConfiguration().overrideConfiguration().apiCallTimeout());
        }
    }

    @Test
    void aBoundedClientConnectsAndReadsWithinItsTimeouts() {
        UrlConnectionHttpClient.Builder http = mock(UrlConnectionHttpClient.Builder.class, RETURNS_SELF);
        StsClientBuilder sts = mock(StsClientBuilder.class, RETURNS_SELF);
        try (MockedStatic<UrlConnectionHttpClient> clients = mockStatic(UrlConnectionHttpClient.class)) {
            clients.when(UrlConnectionHttpClient::builder).thenReturn(http);

            AwsCalls.bounded(sts);
        }

        verify(http).connectionTimeout(AwsCalls.CONNECT_TIMEOUT);
        verify(http).socketTimeout(AwsCalls.READ_TIMEOUT);
        verify(sts).httpClientBuilder(http);
    }
}
