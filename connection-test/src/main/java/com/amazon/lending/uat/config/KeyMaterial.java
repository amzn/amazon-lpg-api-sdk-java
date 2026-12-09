/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

/** One RSA key from the partner secret with its field and kid, whose {@link #toString()} prints no value. */
public record KeyMaterial(String field, String pem, String keyId) {

    @Override
    public String toString() {
        return "KeyMaterial[<redacted>]";
    }
}
