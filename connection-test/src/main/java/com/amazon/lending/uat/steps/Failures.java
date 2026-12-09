/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.http.exception.LPGRequestException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.google.api.client.http.HttpResponseException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Describes a failure without payloads: classes, HTTP status, request ids, error codes and masked first lines of error
 * fields, capped at {@value #MAX_LENGTH} characters.
 */
public final class Failures {
    private static final List<String> LPG_ERROR_FIELDS = List.of("illegalArguments", "message");
    private static final int MAX_LENGTH = 300;
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9=_-]{1,64}");
    /** An error message whose second line is a request to the global STS endpoint. */
    private static final Pattern STS_REQUEST = Pattern.compile("\\A[^\\n]*\\n[A-Z]+ https://sts\\.amazonaws\\.com[/?]");
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final ObjectReader JSON = Support.mapper().reader();
    /** A run of control, format and other default-ignorable characters. */
    private static final Pattern INVISIBLE_RUN = Pattern.compile("[\\p{Cc}\\p{Cf}\\u034F\\u115F\\u1160\\u17B4\\u17B5"
            + "\\u180B-\\u180F\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]+");
    /** Placeholder for an invisible run holding a control character, later replaced by a space. */
    private static final String SPACE_MARK = "\u0000";
    /** Placeholder for an invisible run without a control character, later removed. */
    private static final String GLUE_MARK = "\u0001";
    private static final String MARK_CHARS = "\\x00\\x01";
    private static final String OPTIONAL_MARK = "[" + MARK_CHARS + "]?";
    /*
     * Open-ended runs use single character classes, not repeated groups, so a long line cannot overflow the regex
     * stack.
     */
    /**
     * A customer or merchant id, A then 11-15 upper-case letters or digits, so a capitals-only word of that length is
     * masked too.
     */
    private static final Pattern CUSTOMER_ID =
            Pattern.compile("(?<![A-Za-z0-9])A(?:" + OPTIONAL_MARK + "[A-Z0-9]){11,15}(?![A-Za-z0-9])");
    private static final String CUSTOMER_ID_MASK = "<customer id>";
    /** The prefix of an LPG resource token (id). */
    static final String TOKEN_PREFIX = "amzn1.lending.";
    /** A resource token, matched so that a sentence's final dot is not masked. */
    private static final Pattern RESOURCE_TOKEN = Pattern.compile(marked(TOKEN_PREFIX)
            + "[A-Za-z0-9._" + MARK_CHARS + "-]*[A-Za-z0-9_-]");
    private static final String RESOURCE_TOKEN_MASK = "<token>";

    private Failures() {
    }

    /** Describes {@code failure} as the class comment lists, never with its raw message or body. */
    public static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder(failure.getClass().getSimpleName());
        if (failure instanceof LPGRequestException lpg && lpg.getCause() instanceof HttpResponseException http) {
            text.append(fromSts(http) ? " from STS status=" : " status=").append(http.getStatusCode());
            header(http, "x-amzn-RequestId").map(id -> " requestId=" + id)
                    .or(() -> header(http, "x-amz-apigw-id").map(id -> " apigwId=" + id)).ifPresent(text::append);
            String error = lpgError(http.getContent());
            if (!error.isEmpty()) {
                text.append(' ').append(error);
            }
        } else if (failure instanceof AwsServiceException aws) {
            text.append(" status=").append(aws.statusCode());
            Optional.ofNullable(aws.awsErrorDetails()).map(AwsErrorDetails::errorCode)
                    .flatMap(code -> matching(ERROR_CODE, code)).ifPresent(code -> text.append(" code=").append(code));
            matching(REQUEST_ID, aws.requestId()).ifPresent(id -> text.append(" requestId=").append(id));
        } else {
            Throwable root = rootCause(failure);
            if (root != failure) {
                text.append(" (cause ").append(root.getClass().getSimpleName()).append(')');
            }
        }
        if (text.length() <= MAX_LENGTH) {
            return text.toString();
        }
        // Never half a surrogate pair.
        return text.substring(0, Character.isHighSurrogate(text.charAt(MAX_LENGTH - 1)) ? MAX_LENGTH - 1 : MAX_LENGTH);
    }

    /**
     * Whether {@code e} has HTTP status {@code status} and {@code text} in the first line of one of its error fields,
     * ignoring case, matched against the unmasked and uncapped line.
     */
    public static boolean lpgSays(LPGRequestException e, int status, String text) {
        String wanted = text.toLowerCase(Locale.ROOT);
        return e.getCause() instanceof HttpResponseException http && http.getStatusCode() == status && !fromSts(http)
                && errorFields(http.getContent()).values().stream().flatMap(Failures::lines)
                .anyMatch(line -> plain(line).toLowerCase(Locale.ROOT).contains(wanted));
    }

    /** Whether LPG answered with HTTP {@code status}, judged by the status rather than the exception class. */
    public static boolean lpgAnswered(LPGRequestException e, int status) {
        return e.getCause() instanceof HttpResponseException http && http.getStatusCode() == status && !fromSts(http);
    }

    /** Whether a write's answer may have been lost, so the caller reads before repeating it. */
    public static boolean answerLost(Throwable failure) {
        if (isTimeout(failure) || causedBy(failure, SocketException.class)) {
            return true;
        }
        if (!(failure instanceof LPGRequestException lpg)) {
            return false;
        }
        int status = lpg.getCause() instanceof HttpResponseException http ? http.getStatusCode() : lpg.getStatusCode();
        return status >= 500;
    }

    /** Whether {@code failure} is a client-side read or connect timeout, possibly wrapped. */
    public static boolean isTimeout(Throwable failure) {
        return causedBy(failure, SocketTimeoutException.class);
    }

    private static boolean causedBy(Throwable failure, Class<? extends Throwable> type) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && seen.add(t); t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static Throwable rootCause(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(failure);
        Throwable root = failure;
        while (root.getCause() != null && seen.add(root.getCause())) {
            root = root.getCause();
        }
        return root;
    }

    /**
     * Whether STS answered, not LPG: the SDK assumes its role through STS while signing, and reports STS's refusal as
     * an LPG error.
     */
    private static boolean fromSts(HttpResponseException http) {
        return http.getMessage() != null && STS_REQUEST.matcher(http.getMessage()).find();
    }

    /** The response header {@code name}, only when it looks like an id. */
    private static Optional<String> header(HttpResponseException http, String name) {
        return matching(REQUEST_ID, http.getHeaders().getFirstHeaderStringValue(name));
    }

    private static Optional<String> matching(Pattern form, String value) {
        return Optional.ofNullable(value).filter(v -> form.matcher(v).matches());
    }

    static String lpgError(String body) {
        return errorFields(body).entrySet().stream()
                .map(field -> field.getKey() + "=" + maskedText(field.getValue()))
                .collect(Collectors.joining(" "));
    }

    /** {@code line} with resource tokens and customer ids masked and its invisible characters removed. */
    private static String masked(String line) {
        String withMarks = invisibleAs(line, SPACE_MARK, GLUE_MARK);
        String withoutTokens = RESOURCE_TOKEN.matcher(withMarks).replaceAll(RESOURCE_TOKEN_MASK);
        String withoutIds = CUSTOMER_ID.matcher(withoutTokens).replaceAll(CUSTOMER_ID_MASK);
        return withoutIds.replace(SPACE_MARK, " ").replace(GLUE_MARK, "").strip();
    }

    /** {@code line} with its invisible characters removed as {@link #masked} does, but nothing masked. */
    private static String plain(String line) {
        return invisibleAs(line, " ", "").strip();
    }

    private static String invisibleAs(String line, String control, String other) {
        return INVISIBLE_RUN.matcher(line).replaceAll(run -> run.group().codePoints()
                .anyMatch(Character::isISOControl) ? control : other);
    }

    /** {@code literal} as a regex, with a marker allowed between any two of its characters. */
    private static String marked(String literal) {
        return literal.chars().mapToObj(c -> Pattern.quote(String.valueOf((char) c)))
                .collect(Collectors.joining(OPTIONAL_MARK));
    }

    private static String maskedText(JsonNode value) {
        if (value.isTextual()) {
            return masked(firstLine(value.asText()));
        }
        ArrayNode texts = JsonNodeFactory.instance.arrayNode();
        lines(value).map(Failures::masked).forEach(texts::add);
        return texts.toString();
    }

    /** Only the first line of a text, or of each text in an array, since later lines can quote the request. */
    private static Stream<String> lines(JsonNode value) {
        return value.isTextual() ? Stream.of(firstLine(value.asText()))
                : value.valueStream().map(element -> firstLine(element.asText()));
    }

    private static Map<String, JsonNode> errorFields(String content) {
        JsonNode body;
        try {
            body = JSON.readTree(Objects.toString(content, ""));
        } catch (JsonProcessingException e) {
            return Map.of();
        }
        // Keeps the first field matching each name, in any case, in LPG_ERROR_FIELDS order.
        Map<String, JsonNode> byName = new HashMap<>();
        body.properties().forEach(entry -> byName.putIfAbsent(entry.getKey().toLowerCase(Locale.ROOT),
                entry.getValue()));
        Map<String, JsonNode> fields = new LinkedHashMap<>();
        for (String field : LPG_ERROR_FIELDS) {
            Optional.ofNullable(byName.get(field.toLowerCase(Locale.ROOT))).filter(Failures::isText)
                    .ifPresent(value -> fields.put(field, value));
        }
        return fields;
    }

    private static boolean isText(JsonNode value) {
        return value.isTextual() || (value.isArray() && !value.isEmpty()
                && value.valueStream().allMatch(JsonNode::isTextual));
    }

    private static String firstLine(String text) {
        return text.split("\\R", 2)[0];
    }
}
