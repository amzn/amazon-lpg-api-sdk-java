/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.LpgErrors.http;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGForbiddenException;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.model.Offer;
import com.amazon.lending.uat.config.AwsCredentials;
import com.amazon.lending.uat.config.FakeSecrets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsServiceClientConfiguration;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.StsException;

import java.io.IOException;
import java.security.SignatureException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

class PreflightTest {
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final StsClient sts = mock(StsClient.class);
    private final RunnerContext ctx = TestContexts.context(client, Map.of("skipPreflight", false));
    private final RunState state = RunState.empty();
    private AwsCredentials seen;
    private final Preflight preflight = new Preflight(aws -> {
        seen = aws;
        return sts;
    });

    private Step.Outcome run() {
        Step.Outcome out = preflight.run(ctx, state);
        FakeSecrets.assertNoSecretValues(out.message());
        return out;
    }

    @Test
    void aMerchantIndexPastTheSecretsTokensFailsBeforeAnyCall() {
        RunnerContext third = TestContexts.context(client, Map.of("skipPreflight", false, "merchantIndex", 2));

        Step.Outcome out = preflight.run(third, state);

        assertEquals(StepResult.FAILED, out.status());
        assertEquals("Invalid run option: merchantIndex (the secret has 2 token(s))", out.message());
        assertEquals(null, seen, "no STS client was made");
        org.mockito.Mockito.verifyNoInteractions(client);
    }

    @Test
    void anotherNotFoundFails() throws Exception {
        when(client.getOffer(anyString())).thenThrow(new LPGInvalidRequestException("404 Not Found",
                http(404, "{\"message\":\"No route\"}")));

        assertEquals("Preflight failed: LPG call (LPGInvalidRequestException status=404 message=No route)",
                run().message());
    }

    @Test
    void anUnknownTokenAnsweredWith400AlsoPasses() throws Exception {
        when(client.getOffer(anyString())).thenThrow(new LPGInvalidRequestException(
                "400 Bad Request", http(400, "{\"message\":\"Cannot find resource for token\"}")));

        assertEquals("credentials OK, LPG accepted the call", run().message());
    }

    @Test
    void passesWhenStsWorksAndLpgSaysTheOfferDoesNotExist() throws Exception {
        when(client.getOffer(anyString())).thenThrow(new LPGInvalidRequestException(
                "404 Not Found", http(404, "{\"message\":\"Cannot find resource for token x\"}")));

        Step.Outcome out = run();

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        assertEquals("credentials OK, LPG accepted the call", out.message());
        assertEquals(ctx.config().secret().aws(), seen);
        ArgumentCaptor<AssumeRoleRequest> assume = ArgumentCaptor.forClass(AssumeRoleRequest.class);
        verify(sts).getCallerIdentity();
        verify(sts).assumeRole(assume.capture());
        assertEquals(seen.roleArn(), assume.getValue().roleArn());
        assertEquals(seen.sessionName(), assume.getValue().roleSessionName());
        assertEquals(Preflight.MIN_SESSION_SECONDS, assume.getValue().durationSeconds());
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(client).getOffer(token.capture());
        assertTrue(token.getValue().matches("amzn1\\.lending\\.offer\\.us\\.[0-9a-f]{20}"), token.getValue());
        verify(sts).close();
    }

    @Test
    void anOfferComingBackStillMeansAccessWorks() throws Exception {
        when(client.getOffer(anyString())).thenReturn(Offer.builder().build());

        assertEquals("credentials OK, LPG reachable", run().message());
    }

    @Test
    void anStsRefusalNamesTheCallAndFailsAsCredentials() throws Exception {
        when(sts.getCallerIdentity()).thenThrow(StsException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("InvalidClientTokenId").build()).build());

        Step.Outcome out = run();

        assertEquals(StepResult.FAILED, out.status());
        assertEquals("Preflight failed: credentials (GetCallerIdentity: StsException status=403"
                + " code=InvalidClientTokenId)", out.message());
        verify(client, never()).getOffer(anyString());
    }

    @Test
    void anAssumeRoleRefusalWithoutDetailsStillFails() {
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenThrow(StsException.builder().statusCode(400).build());

        assertEquals("Preflight failed: credentials (AssumeRole: StsException status=400)", run().message());
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503})
    void anStsThatFailsIsNotACredentialsFailure(int status) {
        when(sts.getCallerIdentity()).thenThrow(StsException.builder().statusCode(status).build());

        assertEquals("Preflight failed: STS call (GetCallerIdentity: StsException status=" + status + ")",
                run().message());
    }

    @Test
    void anStsThatThrottlesIsNotACredentialsFailure() {
        when(sts.getCallerIdentity()).thenThrow(StsException.builder().statusCode(400)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("Throttling").build()).build());

        assertEquals("Preflight failed: STS call (GetCallerIdentity: StsException status=400 code=Throttling)",
                run().message());
    }

    @Test
    void anUnreachableStsIsNotACredentialsFailure() {
        doThrow(SdkClientException.create("no network")).when(sts).assumeRole(any(AssumeRoleRequest.class));

        assertEquals("Preflight failed: STS call (AssumeRole: SdkClientException)", run().message());
    }

    @Test
    void lpgForbiddenFailsAsRejected() throws Exception {
        when(client.getOffer(anyString())).thenThrow(new LPGForbiddenException("403 Forbidden",
                http(403, "{\"message\":\"Forbidden\"}")));

        Step.Outcome out = run();

        assertEquals(StepResult.FAILED, out.status());
        assertEquals("Preflight failed: LPG rejected the call (LPGForbiddenException status=403 message=Forbidden)",
                out.message());
    }

    @Test
    void otherLpgErrorsAndCryptoErrorsFail() throws Exception {
        when(client.getOffer(anyString())).thenThrow(new LPGInvalidRequestException("400 Bad Request",
                http(400, "{\"message\":\"Something else\"}")));
        assertEquals("Preflight failed: LPG call (LPGInvalidRequestException status=400 message=Something else)",
                run().message());

        doThrow(new IOException("bad body", new SignatureException("x"))).when(client).getOffer(anyString());
        Step.Outcome crypto = run();
        assertEquals("Preflight failed: LPG call (IOException (cause SignatureException))", crypto.message());
    }

    @Test
    void skipPreflightCallsNothing() {
        Step.Outcome out = new Preflight(aws -> {
            throw new AssertionError("STS must not be built");
        }).run(TestContexts.context(client), state);

        assertEquals(StepResult.SKIPPED, out.status());
        assertEquals("skipPreflight", out.message());
    }

    @Test
    void theRealStsClientUsesTheGlobalEndpointAndTheSecretsKeysWithoutCallingAws() {
        AwsCredentials aws = ctx.config().secret().aws();
        try (StsClient global = Preflight.stsClient(aws)) {
            StsServiceClientConfiguration config = global.serviceClientConfiguration();
            assertEquals("aws-global", config.region().id());
            assertEquals(Optional.of(Duration.ofSeconds(30)), config.overrideConfiguration().apiCallTimeout());
            AwsCredentialsIdentity identity = config.credentialsProvider().resolveIdentity().join();
            assertEquals(aws.accessKey(), identity.accessKeyId());
            assertEquals(aws.secretKey(), identity.secretAccessKey());
        }
    }
}
