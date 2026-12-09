/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

/** How a product is priced: by an APR, or by a repayment rate (LPG then asks the product for one). */
public enum Pricing {
    APR,
    REPAYMENT_RATE
}
