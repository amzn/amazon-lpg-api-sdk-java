/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/** Pins the HTTP transport loggers to OFF so request and response headers and bodies never reach the logs. */
final class HttpLogging {
    /** java.util.logging keeps loggers weakly; these references keep the level from being lost. */
    private static final List<Logger> LOGGERS = Stream.of("com.google.api.client.http.HttpTransport",
            "sun.net.www.protocol.http.HttpURLConnection").map(Logger::getLogger).toList();

    private HttpLogging() {
    }

    static void silence() {
        LOGGERS.forEach(logger -> logger.setLevel(Level.OFF));
    }
}
