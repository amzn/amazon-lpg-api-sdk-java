/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import java.util.Locale;

/** The partner's product a run exercises: partner code, marketplace, product code and currency. */
public record Product(String partnerCode, String marketplace, String productCode, String currency) {

    /**
     * Strips every component and upper-cases the marketplace and currency, rejecting a blank component or a marketplace
     * that is not a two-letter country code.
     */
    public Product {
        partnerCode = StackSettings.require("partnerCode", partnerCode);
        marketplace = StackSettings.require("marketplace", marketplace).toUpperCase(Locale.ROOT);
        if (!marketplace.matches("[A-Z]{2}")) {
            throw new IllegalArgumentException("Setting marketplace must be a two-letter country code, e.g. US");
        }
        productCode = StackSettings.require("productCode", productCode);
        currency = StackSettings.require("currency", currency).toUpperCase(Locale.ROOT);
    }
}
