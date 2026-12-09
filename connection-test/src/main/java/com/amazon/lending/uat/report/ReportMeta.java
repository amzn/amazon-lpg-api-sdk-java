/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import com.amazon.lending.uat.steps.TestCase;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What a report says about the run besides its state: the stack settings, the execution and the build that ran it.
 *
 * @param product the stack settings the run used
 * @param execution the execution the report is for
 * @param build the runner and SDK versions, and the deployed jar
 */
public record ReportMeta(Product product, Execution execution, Build build) {

    /**
     * The stack settings the run used.
     *
     * @param partnerCode LPG partner code
     * @param marketplace marketplace country
     * @param productCode LPG product code
     * @param currency ISO currency
     * @param endpoint LPG endpoint name
     * @param endpointHost LPG host for that endpoint, or empty
     */
    public record Product(String partnerCode, String marketplace, String productCode, String currency,
            String endpoint, String endpointHost) {
    }

    /**
     * The execution a report is for.
     *
     * @param runName execution name
     * @param cleanupOnly true for a cleanupOnly execution
     * @param period when the execution ran (start and end in one component, so the record keeps six)
     * @param arn the execution ARN (it names the account and region)
     * @param input the execution input: run parameters, or a cleanup's ids (no secrets or tokens)
     * @param test the test that ran (see {@link TestCase}), or null when not known
     */
    public record Execution(String runName, boolean cleanupOnly, Period period, String arn, Map<String, Object> input,
            String test) {
        public Execution {
            period = period == null ? new Period(null, null) : period;
            input = input == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(input));
        }

        /**
         * When an execution ran.
         *
         * @param start execution start
         * @param end when the execution stopped (or the report was built, if it had not)
         */
        public record Period(Instant start, Instant end) {
        }

        /** The execution's start. */
        public Instant start() {
            return period.start();
        }

        /** When the execution stopped, or the report was built. */
        public Instant end() {
            return period.end();
        }

        /**
         * The scenario option the run planned (happy, reject, abandon or all): its test's, else the input's; empty
         * for the default.
         */
        public Optional<String> scenario() {
            return Optional.ofNullable(test).flatMap(TestCase::scenarioOf)
                    .or(() -> Optional.ofNullable(input.get("scenario")).map(Object::toString));
        }

        /** The AWS account in {@link #arn}, or empty. */
        public String account() {
            return arnPart(4);
        }

        /** The AWS region in {@link #arn}, or empty. */
        public String region() {
            return arnPart(3);
        }

        private String arnPart(int index) {
            String[] parts = arn == null ? new String[0] : arn.split(":");
            return parts.length > index ? parts[index] : "";
        }
    }

    /**
     * The build that ran the execution.
     *
     * @param runnerVersion this runner's version
     * @param sdkVersion the LPG Java SDK's build stamp, see {@link #sdkVersion(Class)}
     * @param codeKey the deployed jar's S3 key (it holds the jar's SHA-256 prefix), or empty
     */
    public record Build(String runnerVersion, String sdkVersion, String codeKey) {
        /** The {@code SDK_VERSION} of the loaded {@code holder} class, read at run time, or {@code unknown}. */
        public static String sdkVersion(Class<?> holder) {
            try {
                return String.valueOf(holder.getField("SDK_VERSION").get(null));
            } catch (ReflectiveOperationException e) {
                return "unknown";
            }
        }
    }
}
