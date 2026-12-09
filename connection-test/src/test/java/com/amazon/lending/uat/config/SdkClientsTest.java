/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.client.impl.DefaultLendingPartnerGatewayClient;
import com.amazon.lending.config.AWSConfig;
import com.amazon.lending.config.LPGConfig;
import com.amazon.lending.config.LPGEndpoint;
import com.amazon.lending.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;

import java.security.InvalidKeyException;
import java.util.Map;

class SdkClientsTest {
    private static final StackSettings SETTINGS =
            new StackSettings("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "CNY", "NA_TEST");
    private final RunnerConfig config = RunnerConfig.fromSecretJson(FakeSecrets.json(TestKeys.fields()), SETTINGS);

    @Test
    void initialisesTheClientWithTheSecretAndEndpoint() throws Exception {
        try (MockedConstruction<DefaultLendingPartnerGatewayClient> constructed =
                     mockConstruction(DefaultLendingPartnerGatewayClient.class)) {
            LendingPartnerGatewayClient client = SdkClients.create(config);

            assertSame(constructed.constructed().get(0), client);
            ArgumentCaptor<SecurityConfig> security = ArgumentCaptor.forClass(SecurityConfig.class);
            ArgumentCaptor<AWSConfig> aws = ArgumentCaptor.forClass(AWSConfig.class);
            ArgumentCaptor<LPGConfig> lpg = ArgumentCaptor.forClass(LPGConfig.class);
            verify(client).initialize(security.capture(), aws.capture(), lpg.capture());
            assertEquals(FakeSecrets.value("signingKeyId"), security.getValue().getDefaultSigningKeyId());
            assertEquals(FakeSecrets.value("apiKey"), aws.getValue().getApiKey());
            assertEquals(LPGEndpoint.NA_TEST, lpg.getValue().getEndpoint());
        }
    }

    @Test
    void aSecretInTheAcceptedFormInitialisesTheRealClient() {
        assertDoesNotThrow(() -> SdkClients.create(config));
    }

    @ParameterizedTest
    @ValueSource(strings = {"signingPrivateKey", "encryptionPrivateKey", "amazonEncryptionPublicKey",
        "amazonSigningPublicKey"})
    void aKeyTheSdkCannotReadIsNamed(String field) {
        Map<String, Object> fields = TestKeys.fields();
        fields.put(field, FakeSecrets.value(field));
        RunnerConfig unreadable = RunnerConfig.fromSecretJson(FakeSecrets.json(fields), SETTINGS);

        UnreadableKeyException e = assertThrows(UnreadableKeyException.class, () -> SdkClients.create(unreadable));

        assertEquals("Secret field " + field + " is not a key the SDK can read (IllegalArgumentException)",
                e.getMessage());
        assertNull(e.getCause());
    }

    @ParameterizedTest
    @CsvSource({"signingPrivateKey, amazonSigningPublicKey, PUBLIC KEY, PRIVATE KEY",
        "amazonSigningPublicKey, signingPrivateKey, PRIVATE KEY, PUBLIC KEY"})
    void aWellFormedPemThatIsNotAKeyOfItsKindIsNamed(String field, String source, String kind, String asKind) {
        Map<String, Object> fields = TestKeys.fields();
        fields.put(field, ((String) fields.get(source)).replace(kind, asKind));
        RunnerConfig unreadable = RunnerConfig.fromSecretJson(FakeSecrets.json(fields), SETTINGS);

        UnreadableKeyException e = assertThrows(UnreadableKeyException.class, () -> SdkClients.create(unreadable));

        assertEquals("Secret field " + field + " is not a key the SDK can read (InvalidKeySpecException)",
                e.getMessage());
    }

    @Test
    void anInitialiseFailureReachesTheCaller() {
        try (MockedConstruction<DefaultLendingPartnerGatewayClient> ignored =
                     mockConstruction(DefaultLendingPartnerGatewayClient.class, (client, context) ->
                             doThrow(new InvalidKeyException("bad key")).when(client)
                                     .initialize(any(), any(), any()))) {
            assertThrows(InvalidKeyException.class, () -> SdkClients.create(config));
        }
    }
}
