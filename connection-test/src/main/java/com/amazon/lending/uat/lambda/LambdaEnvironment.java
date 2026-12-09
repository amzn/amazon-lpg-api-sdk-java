/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import com.amazon.lending.uat.config.AwsCalls;
import com.amazon.lending.uat.config.ClientFactory;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.config.SdkClients;
import com.amazon.lending.uat.config.StackSettings;
import com.amazon.lending.uat.config.UnreadableKeyException;
import com.amazon.lending.uat.steps.Failures;
import com.amazon.lending.uat.steps.RunnerContext;
import software.amazon.awssdk.core.exception.SdkException;

import java.time.Clock;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** Builds the {@link RunnerContext} from the Lambda's environment variables and partner secret. */
public final class LambdaEnvironment {
    /** The Lambda environment variables the stack sets. */
    public static final String PARTNER_CODE = "PARTNER_CODE";
    public static final String MARKETPLACE = "MARKETPLACE";
    public static final String PRODUCT_CODE = "PRODUCT_CODE";
    public static final String CURRENCY = "CURRENCY";
    public static final String ENDPOINT = "ENDPOINT";
    public static final String SECRET_ARN = "SECRET_ARN";
    /** Lambda runtime variable holding the function's region, where the stack's secret is. */
    public static final String AWS_REGION = "AWS_REGION";

    private LambdaEnvironment() {
    }

    private static RunnerContext fromSecret(Map<String, String> env, String secretJson, ClientFactory clients) {
        RunnerConfig config = RunnerConfig.fromSecretJson(secretJson, new StackSettings(
                require(env, PARTNER_CODE), require(env, MARKETPLACE), require(env, PRODUCT_CODE),
                require(env, CURRENCY), require(env, ENDPOINT)));
        try {
            return new RunnerContext(clients.create(config), config, RunParameters.defaults(),
                    Clock.systemUTC());
        } catch (UnreadableKeyException e) {
            // Rethrown as is: its message names the key, never its text.
            throw e;
        } catch (Exception e) {
            // Only the exception's description is reported: key-parsing messages can quote key material.
            throw new IllegalStateException("SDK initialisation failed: " + Failures.describe(e));
        }
    }

    /**
     * Rereads the secret on every call and rebuilds the context only when its value changes, keeping the current one if
     * the read gets no answer.
     */
    static final class Cached implements Supplier<RunnerContext> {
        private final Map<String, String> env;
        private final Function<String, SecretReader> newReader;
        private final ClientFactory clients;
        private SecretReader secrets;
        private String secretJson;
        private RunnerContext context;

        Cached(Map<String, String> env, Function<String, SecretReader> newReader, ClientFactory clients) {
            this.env = env;
            this.newReader = newReader;
            this.clients = clients;
        }

        Cached() {
            this(System.getenv(), SecretReader::secretsManager, SdkClients::create);
        }

        @Override
        public synchronized RunnerContext get() {
            if (secrets == null) {
                secrets = newReader.apply(require(env, AWS_REGION));
            }
            String json;
            try {
                json = secrets.read(require(env, SECRET_ARN));
            } catch (SdkException e) {
                if (context == null || AwsCalls.refused(e)) {
                    throw e;
                }
                return context;
            }
            if (!json.equals(secretJson)) {
                // Cleared first, so a secret that fails to build leaves no context to fall back on.
                context = null;
                secretJson = null;
                context = fromSecret(env, json, clients);
                secretJson = json;
            }
            return context;
        }
    }

    private static String require(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing environment variable: " + name);
        }
        return value;
    }
}
