/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.RunnerConfig;

import java.time.Clock;
import java.time.Instant;

/** What a step needs besides the state: client, config, run parameters, clock and invocation deadline. */
public record RunnerContext(LendingPartnerGatewayClient client, RunnerConfig config, RunParameters parameters,
        Clock clock, Instant deadline) {

    /** A context with no deadline. */
    public RunnerContext(LendingPartnerGatewayClient client, RunnerConfig config, RunParameters parameters,
            Clock clock) {
        this(client, config, parameters, clock, Instant.MAX);
    }

    /** This context with the run's own parameters, from its execution input. */
    public RunnerContext withParameters(RunParameters parameters) {
        return new RunnerContext(client, config, parameters, clock, deadline);
    }

    /** This context with the invocation's deadline, {@code remainingMillis} from now. */
    public RunnerContext withRemainingMillis(long remainingMillis) {
        return new RunnerContext(client, config, parameters, clock, clock.instant().plusMillis(remainingMillis));
    }
}
