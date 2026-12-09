/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpResponseException;

final class LpgErrors {

    private LpgErrors() {
    }

    static HttpResponseException http(int status) {
        return http(status, new HttpHeaders());
    }

    static HttpResponseException http(int status, HttpHeaders headers) {
        return http(status, headers, null);
    }

    static HttpResponseException http(int status, String body) {
        return http(status, new HttpHeaders(), body);
    }

    static HttpResponseException http(int status, HttpHeaders headers, String body) {
        return new HttpResponseException.Builder(status, "", headers).setContent(body).build();
    }
}
