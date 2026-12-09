/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.api.client.http.ByteArrayContent;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

@ResourceLock("java.util.logging")
class HttpLoggingTest {
    private static final String BODY = "fake-response-body-do-not-log";
    private static final String API_KEY = "fake-api-key-do-not-log";
    private final Logger logger = Logger.getLogger(HttpTransport.class.getName());
    private final List<String> logged = new ArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord r) {
            logged.add(r.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @AfterEach
    void silenceAgainForTheOtherTests() {
        logger.removeHandler(capture);
        HttpLogging.silence();
    }

    private void post() throws IOException {
        MockHttpTransport transport = new MockHttpTransport.Builder()
                .setLowLevelHttpResponse(new MockLowLevelHttpResponse().setContent(BODY))
                .build();
        HttpRequest request = transport.createRequestFactory().buildPostRequest(new GenericUrl("https://example.com/x"),
                new ByteArrayContent("application/json", "{}".getBytes(StandardCharsets.UTF_8)));
        request.getHeaders().set("x-api-key", API_KEY);
        request.execute().parseAsString();
    }

    @Test
    void theHttpClientLogsNoBodyEvenWhenTheConfigurationAsksForAll() throws IOException {
        capture.setLevel(Level.ALL);
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        post();
        String all = String.join("\n", logged);
        assertTrue(all.contains(BODY) && all.contains(API_KEY), "with logging on the client logs both: " + all);

        logged.clear();
        HttpLogging.silence();
        post();
        assertEquals(List.of(), logged);
        assertFalse(logger.isLoggable(Level.SEVERE));
    }

    @Test
    void theJdkHttpClientLoggerIsSilencedToo() {
        Logger jdk = Logger.getLogger("sun.net.www.protocol.http.HttpURLConnection");
        jdk.setLevel(Level.ALL);

        HttpLogging.silence();

        assertEquals(Level.OFF, jdk.getLevel());
    }
}
