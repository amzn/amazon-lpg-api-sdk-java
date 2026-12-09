/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.config.LPGEndpoint;
import com.amazon.lending.uat.config.ClientFactory;
import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.Product;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.RunnerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.secretsmanager.model.SecretsManagerException;

import java.security.InvalidKeyException;
import java.security.spec.InvalidKeySpecException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

class LambdaEnvironmentTest {
    private static final String SECRET_ARN = "arn:aws:secretsmanager:us-west-2:123456789012:secret:fake";

    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final SecretReader secrets = id -> {
        assertEquals(SECRET_ARN, id);
        return FakeSecrets.json();
    };

    static Map<String, String> env() {
        Map<String, String> env = new HashMap<>();
        env.put(LambdaEnvironment.PARTNER_CODE, "YOUR_PARTNER_CODE");
        env.put(LambdaEnvironment.MARKETPLACE, "US");
        env.put(LambdaEnvironment.PRODUCT_CODE, "YOUR_PRODUCT_CODE");
        env.put(LambdaEnvironment.CURRENCY, "CNY");
        env.put(LambdaEnvironment.ENDPOINT, "NA_TEST");
        env.put(LambdaEnvironment.SECRET_ARN, SECRET_ARN);
        env.put(LambdaEnvironment.AWS_REGION, "us-west-2");
        return env;
    }

    private LambdaEnvironment.Cached cached(Map<String, String> env, ClientFactory clients) {
        return new LambdaEnvironment.Cached(env, region -> secrets, clients);
    }

    private LambdaEnvironment.Cached failingWith(AtomicReference<RuntimeException> fails) {
        return new LambdaEnvironment.Cached(env(), region -> id -> {
            if (fails.get() != null) {
                throw fails.get();
            }
            return FakeSecrets.json();
        }, config -> client);
    }

    @Test
    void buildsContextFromEnvironment() {
        RunnerContext ctx = cached(env(), config -> client).get();

        assertSame(client, ctx.client());
        assertEquals(LPGEndpoint.NA_TEST, ctx.config().endpoint());
        assertEquals(FakeSecrets.MERCHANT_TOKENS, ctx.config().merchantTokens());
        assertEquals(new Product("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "CNY"), ctx.config().product());
        assertEquals(RunParameters.defaults(), ctx.parameters());
    }

    @Test
    void theCachedContextRereadsTheSecretAndRebuildsOnlyWhenItChanged() {
        AtomicInteger readers = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger builds = new AtomicInteger();
        AtomicReference<String> secret = new AtomicReference<>(FakeSecrets.json());
        LambdaEnvironment.Cached cached = new LambdaEnvironment.Cached(env(), region -> {
            assertEquals("us-west-2", region);
            readers.incrementAndGet();
            return id -> {
                reads.incrementAndGet();
                return secret.get();
            };
        }, config -> {
            builds.incrementAndGet();
            return client;
        });

        RunnerContext first = cached.get();
        assertSame(first, cached.get());
        Map<String, Object> rotated = new HashMap<>(FakeSecrets.fields());
        rotated.put("sessionName", "rotated");
        secret.set(FakeSecrets.json(rotated));
        assertNotSame(first, cached.get());

        assertEquals(1, readers.get());
        assertEquals(3, reads.get());
        assertEquals(2, builds.get());
    }

    @Test
    void aSecretThatTurnsInvalidFailsRatherThanKeepingTheOldContext() {
        AtomicReference<String> secret = new AtomicReference<>(FakeSecrets.json());
        LambdaEnvironment.Cached cached = new LambdaEnvironment.Cached(env(), region -> id -> secret.get(),
                config -> client);
        cached.get();
        secret.set("{}");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, cached::get);

        assertEquals("Secret is missing required text field: awsAccessKey", e.getMessage());
        assertThrows(IllegalArgumentException.class, cached::get, "the next step fails too");
    }

    @Test
    void anUnansweredReadAfterAnInvalidSecretFailsRatherThanKeepingTheOldContext() {
        AtomicReference<String> secret = new AtomicReference<>(FakeSecrets.json());
        SdkClientException unanswered = SdkClientException.create("unreachable");
        LambdaEnvironment.Cached cached = new LambdaEnvironment.Cached(env(), region -> id -> {
            if (secret.get() == null) {
                throw unanswered;
            }
            return secret.get();
        }, config -> client);
        cached.get();
        secret.set("{}");
        assertThrows(IllegalArgumentException.class, cached::get);
        secret.set(null);

        assertSame(unanswered, assertThrows(SdkClientException.class, cached::get));
        secret.set(FakeSecrets.json());
        assertSame(client, cached.get().client(), "the old secret again builds a new context");
    }

    @ParameterizedTest
    @MethodSource("unanswered")
    void aReadWithoutAnAnswerKeepsTheContext(RuntimeException failure) {
        AtomicReference<RuntimeException> fails = new AtomicReference<>(failure);
        LambdaEnvironment.Cached cached = failingWith(fails);
        assertSame(failure, assertThrows(RuntimeException.class, cached::get));
        fails.set(null);
        RunnerContext first = cached.get();
        fails.set(failure);

        assertSame(first, cached.get());
    }

    static Stream<RuntimeException> unanswered() {
        return Stream.of(SdkClientException.create("FAKE-VALUE unreachable"),
                SecretsManagerException.builder().statusCode(503).build(),
                SecretsManagerException.builder().statusCode(400)
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode("ThrottlingException").build()).build());
    }

    @Test
    void aRefusedReadFailsEvenWithAContext() {
        AtomicReference<RuntimeException> fails = new AtomicReference<>();
        LambdaEnvironment.Cached cached = failingWith(fails);
        cached.get();
        AwsServiceException denied = SecretsManagerException.builder().statusCode(400)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDeniedException").build()).build();
        fails.set(denied);

        assertSame(denied, assertThrows(AwsServiceException.class, cached::get));
    }

    @Test
    void namesAMissingOrBlankVariable() {
        Map<String, String> env = env();
        env.remove(LambdaEnvironment.ENDPOINT);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> cached(env, config -> client).get());

        assertEquals("Missing environment variable: ENDPOINT", e.getMessage());
        env.put(LambdaEnvironment.ENDPOINT, " ");
        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> cached(env, config -> client).get());
        assertEquals("Missing environment variable: ENDPOINT", blank.getMessage());
    }

    @Test
    void sdkInitFailureNamesClassOnly() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> cached(env(), config -> {
                    throw new InvalidKeyException("key material here");
                }).get());

        assertEquals("SDK initialisation failed: InvalidKeyException", e.getMessage());
        assertNull(e.getCause());
        assertEquals("SDK initialisation failed: IllegalStateException (cause InvalidKeySpecException)",
                assertThrows(IllegalStateException.class, () -> cached(env(), config -> {
                    throw new IllegalStateException("key material", new InvalidKeySpecException("key material"));
                }).get()).getMessage());
    }
}
