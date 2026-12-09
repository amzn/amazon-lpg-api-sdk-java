/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClientBuilder;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueResponse;
import software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException;

import java.util.function.Consumer;

class SecretReaderTest {
    private final SecretsManagerClient client = mock(SecretsManagerClient.class);

    @Test
    void returnsTheStringOfTheSecretItWasAskedFor() {
        when(client.getSecretValue(GetSecretValueRequest.builder().secretId("my-secret").build()))
                .thenReturn(GetSecretValueResponse.builder().secretString("{}").build());

        assertEquals("{}", SecretReader.secretsManager(client).read("my-secret"));
    }

    @Test
    void aSecretWithoutAStringValueFailsWithItsId() {
        when(client.getSecretValue(any(GetSecretValueRequest.class)))
                .thenReturn(GetSecretValueResponse.builder().build());

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> SecretReader.secretsManager(client).read("my-secret"));

        assertEquals("Secret my-secret has no string value", e.getMessage());
    }

    @Test
    void aSecretNobodyLoadedSaysHowToLoadIt() {
        when(client.getSecretValue(any(GetSecretValueRequest.class))).thenThrow(ResourceNotFoundException.builder()
                .message("Secrets Manager can't find the specified secret value for staging label: AWSCURRENT")
                .build());

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> SecretReader.secretsManager(client).read("arn:secret:lpg-uat-runner/demo"));

        assertEquals("Secret arn:secret:lpg-uat-runner/demo has no value yet, or does not exist: run ./uat.sh secret"
                + " --prompt (or --from-arn <arn>)", e.getMessage());
    }

    @Test
    void theRegionalReaderUsesTheGivenRegion() {
        SecretsManagerClientBuilder builder = mock(SecretsManagerClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(client);
        when(client.getSecretValue(any(GetSecretValueRequest.class)))
                .thenReturn(GetSecretValueResponse.builder().secretString("{}").build());
        SecretReader reader;
        try (MockedStatic<SecretsManagerClient> clients = mockStatic(SecretsManagerClient.class)) {
            clients.when(SecretsManagerClient::builder).thenReturn(builder);

            reader = SecretReader.secretsManager("us-west-2");
        }

        verify(builder).region(Region.US_WEST_2);
        verify(builder).httpClientBuilder(any(UrlConnectionHttpClient.Builder.class));
        verify(builder).overrideConfiguration(ArgumentMatchers.<Consumer<ClientOverrideConfiguration.Builder>>any());
        assertEquals("{}", reader.read("my-secret"));
        assertThrows(IllegalArgumentException.class, () -> SecretReader.secretsManager(""));
    }
}
