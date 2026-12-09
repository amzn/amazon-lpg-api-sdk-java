/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.config.AwsCalls;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.sfn.SfnClient;

/** The AWS clients the CLI uses, with the call bounds of {@link AwsCalls}. */
record AwsClients(CloudFormationClient cloudFormation, SfnClient sfn) {
    static AwsClients create() {
        return new AwsClients(AwsCalls.bounded(CloudFormationClient.builder()).build(),
                AwsCalls.bounded(SfnClient.builder()).build());
    }
}
