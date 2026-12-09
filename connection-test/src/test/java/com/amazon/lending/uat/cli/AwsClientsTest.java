/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

import com.amazon.lending.uat.config.AwsCalls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.mockito.MockedStatic;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.CloudFormationClientBuilder;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.SfnClientBuilder;

import java.time.Duration;
import java.util.Optional;

class AwsClientsTest {

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void bothClientsCarryTheAwsCallsBoundsWithoutCallingAws() {
        // Stands in for the AWS_REGION that uat.sh sets.
        String before = System.setProperty("aws.region", "us-west-2");
        try (MockedStatic<AwsCalls> calls = mockStatic(AwsCalls.class, CALLS_REAL_METHODS)) {
            AwsClients clients = AwsClients.create();
            try (CloudFormationClient cloudFormation = clients.cloudFormation(); SfnClient sfn = clients.sfn()) {
                calls.verify(() -> AwsCalls.bounded(any(CloudFormationClientBuilder.class)));
                calls.verify(() -> AwsCalls.bounded(any(SfnClientBuilder.class)));
                Optional<Duration> callTimeout = Optional.of(Duration.ofSeconds(30));
                assertAll(() -> assertEquals(callTimeout,
                                cloudFormation.serviceClientConfiguration().overrideConfiguration().apiCallTimeout()),
                        () -> assertEquals(callTimeout,
                                sfn.serviceClientConfiguration().overrideConfiguration().apiCallTimeout()));
            }
        } finally {
            if (before == null) {
                System.clearProperty("aws.region");
            } else {
                System.setProperty("aws.region", before);
            }
        }
    }
}
