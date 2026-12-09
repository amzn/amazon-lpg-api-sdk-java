/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.config.StackSettings;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

/** Fixtures: a config from fake secrets and a fixed clock. */
public final class TestContexts {
    public static final Instant NOW = Instant.parse("2026-09-29T10:15:30Z");
    /** The secret's first merchant token (merchantIndex 0). */
    public static final String MERCHANT_TOKEN = FakeSecrets.MERCHANT_TOKENS.get(0);

    private TestContexts() {
    }

    private static RunnerConfig config() {
        return RunnerConfig.fromSecretJson(FakeSecrets.json(),
                new StackSettings("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "USD", "NA_TEST"));
    }

    public static RunnerContext context(LendingPartnerGatewayClient client) {
        return context(client, Map.of());
    }

    /** A context for {@code client} with Preflight skipped unless {@code overrides} enables it. */
    public static RunnerContext context(LendingPartnerGatewayClient client, Map<String, ?> overrides) {
        Map<String, Object> params = new HashMap<>(Map.of("skipPreflight", true));
        params.putAll(overrides);
        return new RunnerContext(client, config(), RunParameters.from(params),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    public static StepResult last(RunState state) {
        return state.results().get(state.results().size() - 1);
    }
}
