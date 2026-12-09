/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.config.LPGEndpoint;
import com.amazon.lending.uat.config.PartnerSecret;
import com.amazon.lending.uat.config.Product;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.config.StackSettings;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The partner's {@code uat.config} settings for {@code uat.sh}. The merchant tokens are in the secret file only.
 *
 * @param secret the stack's secret and the local file that fills it
 * @param options the stack's optional settings
 */
public record UatConfig(String stackName, String region, StackSettings settings, Secret secret, Options options) {

    /** The stack's secret name and the local secret file that {@code ./uat.sh secret} loads. */
    public record Secret(String name, Path file) {
    }

    /**
     * The optional settings: the stack's, and the run settings.
     *
     * @param endpointSet whether uat.config sets the endpoint, rather than the marketplace picking it
     * @param runSettings the run settings uat.config sets (see {@link RunParameters#SETTINGS}), which every run gets
     *     rather than the stack
     */
    public record Options(int lambdaMemoryMb, Optional<String> permissionsBoundaryArn, Optional<String> alarmTopicArn,
            boolean endpointSet, Map<String, String> runSettings) {
        /** Copies the run settings. */
        public Options {
            runSettings = Collections.unmodifiableMap(new LinkedHashMap<>(runSettings));
        }
    }

    /** The stack name when {@code uat.config} sets none. */
    public static final String DEFAULT_STACK_NAME = "lpg-uat-runner";
    /** The prefix the stack, secret and policy names share. */
    static final String NAME_PREFIX = "lpg-uat-runner";
    /** The longest stack name: its longest state machine name is then Step Functions' 80 characters. */
    public static final int MAX_STACK_NAME = 44;
    /** The secret name when {@code uat.config} sets none. */
    public static final String DEFAULT_SECRET_NAME = "lpg-uat-runner/credentials";
    /** The Lambda memory when {@code uat.config} sets none: what a new AWS account allows. */
    static final int DEFAULT_MEMORY_MB = 512;
    static final List<String> REQUIRED = List.of("partnerCode", "productCode", "currency", "marketplace", "region",
            "secretFile");
    static final List<String> MEMORY_MB = List.of("512", "1024", "2048", "3008");
    /** Every setting uat.config may hold: the required ones and the optional overrides. */
    static final List<String> KNOWN = Stream.concat(Stream.of("partnerCode", "productCode", "currency",
            "marketplace", "region", "secretFile", "stackName", "awsProfile", "lambdaMemoryMb",
            "permissionsBoundaryArn", "alarmTopicArn", "secretName", "endpoint"),
            RunParameters.SETTINGS.stream()).toList();
    /**
     * The test endpoint the runner picks for each marketplace, as LPG names the marketplaces (UK, not GB); any other
     * marketplace must set endpoint.
     */
    static final Map<String, LPGEndpoint> ENDPOINTS = endpoints();
    /** A setting as uat.sh reads it: a key, "=", and a value with no backslash escapes. */
    private static final Pattern KEY_VALUE = Pattern.compile("[A-Za-z]+\\s*=[^\\\\]*");
    private static final Pattern REGION = Pattern.compile("[a-z]{2}(-[a-z]+)+-\\d");
    /**
     * A stack name CloudFormation accepts whose longest state machine name, ConnectionTest-name-Stage-CreditApproval,
     * fits 80 characters, and without "-Stage-" or a "-Stage" ending (which would put -Stage- in its machines' names):
     * docs/run-policy.json keeps run-only users from starting a machine named *-Stage-*.
     */
    private static final Pattern STACK_NAME = Pattern.compile(NAME_PREFIX + "(?!.*-Stage(-|$))[-A-Za-z0-9]{0,"
            + (MAX_STACK_NAME - NAME_PREFIX.length()) + "}");
    /** The template's SecretName pattern. */
    static final Pattern SECRET_NAME = Pattern.compile(NAME_PREFIX + "[A-Za-z0-9/_+=.@-]*");

    private static Map<String, LPGEndpoint> endpoints() {
        Map<String, LPGEndpoint> map = new LinkedHashMap<>();
        List.of("US", "CA", "MX").forEach(m -> map.put(m, LPGEndpoint.NA_TEST));
        List.of("UK", "DE", "FR", "IT", "ES", "NL", "BE", "AE", "SA", "EG", "IN")
                .forEach(m -> map.put(m, LPGEndpoint.EU_TEST));
        List.of("JP", "AU").forEach(m -> map.put(m, LPGEndpoint.AP_TEST));
        return Map.copyOf(map);
    }

    /**
     * The test endpoint for {@code marketplace}.
     *
     * @throws IllegalArgumentException for a marketplace the table does not list, saying to set endpoint
     */
    static LPGEndpoint endpointFor(String marketplace) {
        LPGEndpoint endpoint = ENDPOINTS.get(marketplace);
        if (endpoint == null) {
            throw new IllegalArgumentException("marketplace " + marketplace + " has no known test endpoint"
                    + ("GB".equals(marketplace) ? " (LPG names the United Kingdom UK)" : "")
                    + ": set endpoint= in uat.config (ask Amazon Lending which one)");
        }
        return endpoint;
    }

    /**
     * Reads and validates {@code file}, resolving a relative {@code secretFile} against the file's directory.
     *
     * @throws IllegalArgumentException naming the first setting that is missing or invalid, never a token
     */
    public static UatConfig load(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file);
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!KEY_VALUE.matcher(line).matches()) {
                throw new IllegalArgumentException(file.getFileName() + " line " + (i + 1)
                        + " is not key=value (uat.sh reads only that form)");
            }
            String key = line.substring(0, line.indexOf('=')).strip();
            if (!keys.add(key)) {
                throw new IllegalArgumentException(file.getFileName() + " line " + (i + 1) + " gives " + key
                        + " again; keep one");
            }
        }
        Properties read = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            read.load(in);
        }
        List<String> unknown = read.stringPropertyNames().stream().filter(key -> !KNOWN.contains(key)).sorted()
                .toList();
        if (unknown.contains(PartnerSecret.MERCHANT_TOKENS)) {
            // An empty line is a leftover: only one that holds tokens needs moving.
            throw new IllegalArgumentException(read.getProperty(PartnerSecret.MERCHANT_TOKENS).isBlank()
                    ? "merchantTokens= is not read from " + file.getFileName() + ": delete the line"
                    : "merchantTokens go in the secret file, not " + file.getFileName() + ": move them there"
                    + " (docs/secret-file.md) and delete the line");
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(file.getFileName() + " has unknown setting(s): "
                    + String.join(", ", unknown) + " (see uat.config.example)");
        }
        Properties props = new Properties();
        read.stringPropertyNames().forEach(name -> props.setProperty(name, read.getProperty(name).trim()));
        List<String> missing = REQUIRED.stream().filter(key -> props.getProperty(key, "").isEmpty()).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(file.getFileName() + " is missing: " + String.join(", ", missing));
        }
        Product product = new Product(props.getProperty("partnerCode"), props.getProperty("marketplace"),
                props.getProperty("productCode"), props.getProperty("currency"));
        String set = props.getProperty("endpoint", "");
        LPGEndpoint endpoint = set.isEmpty() ? endpointFor(product.marketplace()) : RunnerConfig.parseEndpoint(set);
        if (!RunnerConfig.ALLOWED_ENDPOINTS.contains(endpoint)) {
            throw new IllegalArgumentException("endpoint " + endpoint + " is not a test endpoint");
        }
        if (!set.isEmpty() && !endpoint.name().equals(set)) {
            throw new IllegalArgumentException("endpoint must be written as the stack takes it: " + endpoint.name());
        }
        // The stack gets what the endpoint was picked by: the product as Product normalises it (marketplace upper-case).
        StackSettings settings = new StackSettings(product.partnerCode(), product.marketplace(), product.productCode(),
                product.currency(), endpoint.name());
        if (!REGION.matcher(props.getProperty("region")).matches()) {
            throw new IllegalArgumentException("region must be an AWS region name, e.g. us-west-2");
        }
        if (!props.getProperty("currency").matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an upper-case ISO code, e.g. USD");
        }
        String stackName = props.getProperty("stackName", "");
        stackName = stackName.isEmpty() ? DEFAULT_STACK_NAME : stackName;
        String secretName = props.getProperty("secretName", "");
        secretName = secretName.isEmpty() ? DEFAULT_SECRET_NAME : secretName;
        if (!STACK_NAME.matcher(stackName).matches() || !SECRET_NAME.matcher(secretName).matches()) {
            throw new IllegalArgumentException("stackName and secretName must start with " + NAME_PREFIX
                    + ", the prefix the policies in docs/ allow, and hold only the characters the stack accepts"
                    + " (stackName: letters, digits and -, at most " + MAX_STACK_NAME + " in all, and no -Stage- or"
                    + " -Stage ending)");
        }
        Path dir = file.toAbsolutePath().getParent();
        Path secretFile = dir.resolve(Path.of(props.getProperty("secretFile")));
        return new UatConfig(stackName, props.getProperty("region"), settings, new Secret(secretName, secretFile),
                new Options(memory(props.getProperty("lambdaMemoryMb", "")), optional(props, "permissionsBoundaryArn"),
                        optional(props, "alarmTopicArn"), !set.isEmpty(), runSettings(props)));
    }

    /** The run settings {@code props} sets, in {@link RunParameters#SETTINGS} order; a run checks them. */
    private static Map<String, String> runSettings(Properties props) {
        Map<String, String> set = new LinkedHashMap<>();
        RunParameters.SETTINGS.forEach(key -> optional(props, key).ifPresent(value -> set.put(key, value)));
        return set;
    }

    /**
     * Checks the run settings as a run would; a bad one blocks runs and check (so deploy, which checks first), not
     * cleanup or report.
     *
     * @throws IllegalArgumentException naming the uat.config key it refuses
     */
    public void checkRunSettings() {
        RunParameters.checkSettings(runSettings());
    }

    private static Optional<String> optional(Properties props, String key) {
        return Optional.of(props.getProperty(key, "")).filter(v -> !v.isEmpty());
    }

    /**
     * The merchant tokens known here, for checks before a run: the secret file's, else none (the stack's secret holds
     * them; the run itself then checks merchantIndex). A secret file that cannot be read as JSON gives none here;
     * {@code ./uat.sh check} names its problem.
     */
    public List<String> knownTokens() {
        return fileTokens().orElse(List.of());
    }

    /**
     * The secret file's merchant tokens, if the file exists and lists them as JSON text. Read leniently: they are only
     * counted and kept out of messages, so a misspelt field elsewhere (which check names) must not hide them.
     */
    Optional<List<String>> fileTokens() {
        try {
            String text = Files.readString(secret.file());
            JsonNode array = Support.mapper().readTree(text.startsWith("\uFEFF") ? text.substring(1) : text)
                    .get(PartnerSecret.MERCHANT_TOKENS);
            return array == null || !array.isArray() ? Optional.empty()
                    : Optional.of(array.valueStream().map(JsonNode::asText).toList());
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /** The stack's CloudFormation parameters, one {@code Key=value} line each, as uat.sh deploys them. */
    public List<String> deployParameters() {
        return List.of("PartnerCode=" + settings.partnerCode(), "Marketplace=" + settings.marketplace(),
                "ProductCode=" + settings.productCode(), "Currency=" + settings.currency(),
                "Endpoint=" + settings.endpoint(), "SecretName=" + secretName(), "LambdaMemoryMb=" + lambdaMemoryMb(),
                "PermissionsBoundaryArn=" + permissionsBoundaryArn().orElse(""),
                "AlarmTopicArn=" + alarmTopicArn().orElse(""));
    }

    private static int memory(String value) {
        if (value.isEmpty()) {
            return DEFAULT_MEMORY_MB;
        }
        if (!MEMORY_MB.contains(value)) {
            throw new IllegalArgumentException("lambdaMemoryMb must be 512, 1024, 2048 or 3008");
        }
        return Integer.parseInt(value);
    }

    /** The runner Lambda's memory in MB. */
    public int lambdaMemoryMb() {
        return options.lambdaMemoryMb();
    }

    public Optional<String> permissionsBoundaryArn() {
        return options.permissionsBoundaryArn();
    }

    public Optional<String> alarmTopicArn() {
        return options.alarmTopicArn();
    }

    /** The run settings uat.config sets, for every run's {@link RunParameters#UAT_CONFIG}; empty for none. */
    public Map<String, String> runSettings() {
        return options.runSettings();
    }

    public boolean endpointSet() {
        return options.endpointSet();
    }

    public String secretName() {
        return secret.name();
    }

    /** The local secret file. */
    public Path secretFile() {
        return secret.file();
    }

    /** One {@code key value} line per setting; merchant tokens are counted, never shown. */
    public List<String> describe() {
        return List.of(
                line("stackName", stackName), line("region", region),
                line("partnerCode", settings.partnerCode()), line("marketplace", settings.marketplace()),
                line("productCode", settings.productCode()), line("currency", settings.currency()),
                line("endpoint", settings.endpoint() + endpointWords()),
                line("merchantTokens", fileTokens().map(t -> "(" + t.size() + " in the secret file, hidden)")
                        .orElse(Files.exists(secretFile()) ? "(none in the secret file)" : "(no secret file)")),
                line("secretName", secretName()), line("secretFile", secretFile().toString()),
                line("lambdaMemoryMb", Integer.toString(lambdaMemoryMb())),
                line("run settings", runSettings().isEmpty() ? "(none: each run's defaults)" : runSettings().entrySet()
                        .stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "))));
    }

    /** Where the endpoint comes from, and whether uat.config's endpoint= is still needed. */
    private String endpointWords() {
        String marketplace = settings.marketplace().toUpperCase(java.util.Locale.ROOT);
        LPGEndpoint picked = ENDPOINTS.get(marketplace);
        if (!endpointSet()) {
            return " (from marketplace " + marketplace + ")";
        }
        if (picked == null) {
            return " (set in uat.config)";
        }
        return picked.name().equals(settings.endpoint()) ? " (set in uat.config; marketplace " + marketplace
                + " picks it too: delete the line)" : " (set in uat.config, over " + picked + ", which marketplace "
                + marketplace + " picks: check it)";
    }

    @Override
    public String toString() {
        return "UatConfig[stackName=" + stackName + ", region=" + region + ", settings=" + settings
                + ", secretName=" + secretName() + ", secretFile="
                + secretFile() + ", lambdaMemoryMb=" + lambdaMemoryMb() + "]";
    }

    private static String line(String key, String value) {
        return String.format("  %-16s %s", key, value);
    }
}
