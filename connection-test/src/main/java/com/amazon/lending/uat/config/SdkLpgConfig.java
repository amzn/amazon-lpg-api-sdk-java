/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.config.ApiVersion;
import com.amazon.lending.config.LPGConfig;
import com.amazon.lending.config.LPGEndpoint;

record SdkLpgConfig(LPGEndpoint endpoint) implements LPGConfig {

    @Override
    public LPGEndpoint getEndpoint() {
        return endpoint;
    }

    @Override
    public ApiVersion getApiVersion() {
        return ApiVersion.V1_1;
    }
}
