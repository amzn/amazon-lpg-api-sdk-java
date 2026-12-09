/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProductTest {

    @Test
    void componentsAreStrippedAndOnlyTheIsoCodesUpperCased() {
        Product product = new Product(" Partner_p ", "us", "prod-c\t", " usd");

        assertEquals("Partner_p", product.partnerCode());
        assertEquals("US", product.marketplace());
        assertEquals("prod-c", product.productCode());
        assertEquals("USD", product.currency());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ATVPDKIKX0DER", "USA", "U1"})
    void aMarketplaceIsATwoLetterCountryCode(String marketplace) {
        assertEquals("Setting marketplace must be a two-letter country code, e.g. US", assertThrows(
                IllegalArgumentException.class, () -> new Product("P", marketplace, "C", "USD")).getMessage());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
        "' ', US, C, USD, partnerCode",
        "P, NULL, C, USD, marketplace",
        "P, US, '', USD, productCode",
        "P, US, C, NULL, currency"})
    void aProductNeedsEveryComponent(String partnerCode, String marketplace, String productCode, String currency,
            String missing) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Product(partnerCode, marketplace, productCode, currency));

        assertEquals("Missing setting: " + missing, e.getMessage());
    }
}
