/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

/** An unreadable key in the secret, named by field and failure class only: key-library messages can quote it. */
public final class UnreadableKeyException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    UnreadableKeyException(String field, String failure) {
        super("Secret field " + field + " is not a key the SDK can read (" + failure + ")");
    }
}
