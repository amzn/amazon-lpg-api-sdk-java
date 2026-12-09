/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.config.StackSettings;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

class RunnerContextTest {

    @Test
    void withParametersReplacesOnlyTheParameters() {
        LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
        RunnerConfig config = RunnerConfig.fromSecretJson(FakeSecrets.json(),
                new StackSettings("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "USD", "NA_TEST"));
        Clock clock = Clock.fixed(Instant.parse("2026-09-29T10:15:30Z"), ZoneOffset.UTC);
        RunnerContext ctx = new RunnerContext(client, config, RunParameters.defaults(), clock);
        RunParameters skip = RunParameters.from(Map.of("skipPreflight", true));

        assertEquals(new RunnerContext(client, config, skip, clock), ctx.withParameters(skip));
        assertEquals(Instant.MAX, ctx.deadline(), "none outside a Lambda");
    }

    @Test
    void withRemainingMillisSetsTheDeadlineByTheClock() {
        LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
        RunnerConfig config = RunnerConfig.fromSecretJson(FakeSecrets.json(),
                new StackSettings("YOUR_PARTNER_CODE", "US", "YOUR_PRODUCT_CODE", "USD", "NA_TEST"));
        Clock clock = Clock.fixed(Instant.parse("2026-09-29T10:15:30Z"), ZoneOffset.UTC);
        RunnerContext ctx = new RunnerContext(client, config, RunParameters.defaults(), clock)
                .withRemainingMillis(1500);

        assertEquals(Instant.parse("2026-09-29T10:15:31.500Z"), ctx.deadline());
        assertEquals(ctx.deadline(), ctx.withParameters(RunParameters.defaults()).deadline());
    }
}
