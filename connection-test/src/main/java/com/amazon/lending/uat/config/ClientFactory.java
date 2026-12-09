/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.client.LendingPartnerGatewayClient;

/** Creates an initialised SDK client for a config. */
@FunctionalInterface
public interface ClientFactory {
    LendingPartnerGatewayClient create(RunnerConfig config) throws Exception;
}
