/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import com.amazon.lending.uat.config.AwsCalls;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException;

/** Reads a secret's string value. */
@FunctionalInterface
public interface SecretReader {

    /** Returns the secret string stored under {@code secretId} (name or ARN). */
    String read(String secretId);

    /** Returns a Secrets Manager reader for {@code region} that uses the execution role's credentials. */
    static SecretReader secretsManager(String region) {
        return secretsManager(AwsCalls.bounded(SecretsManagerClient.builder().region(Region.of(region))).build());
    }

    /**
     * Returns a reader over {@code client} that throws IllegalStateException, naming the secret, when it is missing or
     * has no string value.
     */
    static SecretReader secretsManager(SecretsManagerClient client) {
        return secretId -> {
            String value;
            try {
                value = client.getSecretValue(GetSecretValueRequest.builder().secretId(secretId).build())
                        .secretString();
            } catch (ResourceNotFoundException e) {
                throw new IllegalStateException("Secret " + secretId + " has no value yet, or does not exist: run"
                        + " ./uat.sh secret --prompt (or --from-arn <arn>)", e);
            }
            if (value == null) {
                throw new IllegalStateException("Secret " + secretId + " has no string value");
            }
            return value;
        };
    }
}
