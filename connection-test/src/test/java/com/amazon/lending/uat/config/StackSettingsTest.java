/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StackSettingsTest {

    @Test
    void toStringPrintsEachSetting() {
        String text = new StackSettings("YOUR_PARTNER_CODE", "US", "P", "CNY", "NA_TEST").toString();

        assertEquals("StackSettings[partnerCode=YOUR_PARTNER_CODE, marketplace=US, productCode=P, currency=CNY, "
                + "endpoint=NA_TEST]", text);
    }

    @Test
    void toStringHidesAnEndpointThatDoesNotLookLikeAName() {
        String text = new StackSettings("P", "US", "C", "USD", "fake-merchant-token-0-do-not-print").toString();
        String id = new StackSettings("P", "US", "C", "USD", "ABCDEFGHIJKLMN").toString();

        assertEquals("StackSettings[partnerCode=P, marketplace=US, productCode=C, currency=USD, endpoint=(not shown)]",
                text);
        assertEquals(text, id);
        assertEquals("StackSettings[partnerCode=P, marketplace=US, productCode=C, currency=USD, endpoint=null]",
                new StackSettings("P", "US", "C", "USD", null).toString());
    }
}
