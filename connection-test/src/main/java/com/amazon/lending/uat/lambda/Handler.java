/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.Failures;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.RunnerContext;
import com.amazon.lending.uat.steps.Step;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.StepFailedException;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The single Lambda function, called once per step with the step name, the state so far and the execution input,
 * returning the updated state. Once the run has failed, or for a step the partner's resource has done (a run from an
 * id), any step but cleanup returns the state unchanged, without reading the secret or the run input.
 */
public final class Handler implements RequestHandler<Map<String, Object>, Map<String, Object>> {
    private static final String RUNNER_PACKAGE = Handler.class.getPackageName()
            .substring(0, Handler.class.getPackageName().lastIndexOf('.') + 1);
    private static final String STEP = "step";
    private static final String STATE = "state";
    private static final String INPUT = "input";
    /** A run from an id's input as given, which FromId hands to Start from id to check its keys. */
    private static final String OPTIONS = "options";
    /** The keys a run from an id reads; any other is a typo (a misspelt planOnly would run the stage). */
    static final Set<String> FROM_ID_OPTIONS = Stream.concat(Stream.of("id", "expectStage", "scenario", "repayments",
            "planOnly", "merchantIndex", "read", RunParameters.UAT_CONFIG), RunParameters.SETTINGS.stream())
            .collect(Collectors.toUnmodifiableSet());
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final Pattern ID_LIKE = Pattern.compile("(?i).*id");
    private static final Set<String> ID_KEYS = idKeys();
    private static final int LOGGED_FRAMES = 8;

    private final ObjectMapper mapper = Support.mapper();
    private final StepDispatcher steps;
    private final Supplier<RunnerContext> context;

    /** Creates the handler the Lambda runtime uses; every step that runs reads the secret again. */
    public Handler() {
        this(StepDispatcher.defaultSteps(), new LambdaEnvironment.Cached());
        HttpLogging.silence();
    }

    Handler(StepDispatcher steps, Supplier<RunnerContext> context) {
        this.steps = steps;
        this.context = context;
    }

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> input, Context lambdaContext) {
        if (input == null || !(input.get(STEP) instanceof String name)) {
            throw new IllegalArgumentException("Input field \"" + STEP + "\" must be a step name");
        }
        Step step = steps.get(name);
        RunState state = readState(input.get(STATE));
        if (StepDispatcher.passesThrough(name, state)) {
            log(lambdaContext, "step=%s passedThrough=true (%s)".formatted(name, state.hasFailed()
                    ? "the run has failed" : "your resource has done it"));
            return mapper.convertValue(state, MAP);
        }
        Map<String, Object> runInput = readRunInput(Objects.requireNonNullElse(input.get(INPUT), Map.of()));

        boolean cleanup = StepResult.isCleanupStep(name);
        RunState next;
        long start = System.nanoTime();
        try {
            if (StepPlan.CLEANUP_ONLY.equals(name)) {
                checkIdKeys(runInput.keySet());
            }
            if ("StartFromId".equals(name)) {
                checkFromIdOptions(input.get(OPTIONS));
            }
            RunParameters parameters = cleanup ? lenient(runInput) : RunParameters.from(runInput);
            RunnerContext ctx = context.get().withParameters(parameters);
            next = steps.run(step, lambdaContext == null ? ctx
                    : ctx.withRemainingMillis(lambdaContext.getRemainingTimeInMillis()), state);
        } catch (RuntimeException e) {
            next = failedState(name, state, failure(name, e, StepDispatcher.elapsedMs(start)));
            log(lambdaContext, "step=%s failedAt=%s".formatted(name, frames(e)));
        } finally {
            // Clears any interrupt a failed step left so it cannot affect the next call on this reused thread.
            Thread.interrupted();
        }

        StepResult last = next.results().get(next.results().size() - 1);
        log(lambdaContext, "step=%s status=%s durationMs=%d message=%s".formatted(last.step(), last.status(),
                last.durationMs(), last.message()));
        return mapper.convertValue(next, MAP);
    }

    private static RunState failedState(String name, RunState state, StepResult failed) {
        boolean cleanup = StepResult.isCleanupStep(name);
        if (cleanup && state.ids().none() && !StepPlan.CLEANUP_ONLY.equals(name)) {
            return state.withResult(new StepResult(name, StepResult.SKIPPED, failed.durationMs(),
                    "nothing to clean, as the run has no ids; cleanup could not start: " + failed.message())
                    .finishedAt(Instant.now()));
        }
        return (cleanup ? state.withCleanupFailed(true) : state.withFailed()).withResult(failed);
    }

    private RunState readState(Object state) {
        try {
            return state == null ? RunState.empty() : mapper.convertValue(state, RunState.class);
        } catch (IllegalArgumentException e) {
            // No cause: Jackson's message quotes the value it could not read.
            throw new IllegalArgumentException("Input field \"" + STATE + "\" is not a run state");
        }
    }

    private static RunParameters lenient(Map<String, Object> runInput) {
        try {
            return RunParameters.from(runInput);
        } catch (IllegalArgumentException e) {
            return RunParameters.defaults();
        }
    }

    /** Refuses an id-like key not in {@link #ID_KEYS}, naming it only when it is short plain text. */
    private static void checkIdKeys(Set<String> keys) {
        int longest = ID_KEYS.stream().mapToInt(String::length).max().orElseThrow();
        keys.stream().filter(key -> ID_LIKE.matcher(key).matches() && !ID_KEYS.contains(key)).sorted().findFirst()
                .ifPresent(key -> {
                    throw new IllegalArgumentException("Unknown id field"
                            + (key.matches("[A-Za-z_]{1," + longest + "}") ? ": " + key : " (not shown)")
                            + " (ids: " + String.join(", ", ID_KEYS) + ")");
                });
    }

    /** Refuses a key a run from an id does not read, naming it only when it is short plain text. */
    private static void checkFromIdOptions(Object options) {
        if (options instanceof Map<?, ?> given) {
            given.keySet().stream().map(String::valueOf).filter(key -> !FROM_ID_OPTIONS.contains(key)).sorted()
                    .findFirst().ifPresent(key -> {
                        throw new IllegalArgumentException("Unknown option"
                                + (key.matches("[A-Za-z_]{1,20}") ? ": " + key : " (not shown)") + " (a run from an"
                                + " id reads: " + String.join(", ", new TreeSet<>(FROM_ID_OPTIONS)) + "); nothing ran");
                    });
            // A read only reads: as a plan (else the machine would go on to a stage it has none of), and with no id.
            boolean read = given.get("read") instanceof List<?> ids && !ids.isEmpty();
            Object plan = given.get("planOnly");
            boolean run = plan == null || Boolean.FALSE.equals(plan) || "false".equals(plan);
            if (read && (run || !String.valueOf(Objects.requireNonNullElse(given.get("id"), "")).isEmpty())) {
                throw new IllegalArgumentException("A read takes planOnly: true and no id; nothing ran");
            }
        }
    }

    private static Set<String> idKeys() {
        Set<String> keys = new TreeSet<>(RunState.ID_BY_STEP.values());
        keys.add("runId");
        return Collections.unmodifiableSet(keys);
    }

    private Map<String, Object> readRunInput(Object runInput) {
        if (!(runInput instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Input field \"" + INPUT + "\" must be a JSON object");
        }
        return mapper.convertValue(runInput, MAP);
    }

    private static StepResult failure(String name, RuntimeException e, long durationMs) {
        if (e instanceof StepFailedException failed) {
            return failed.result();
        }
        // The runner's own setup errors keep their message, so each must name only a variable, field, ARN or fix,
        // never a secret, key or token; any other exception goes through describe.
        String reason = (e instanceof IllegalArgumentException || e instanceof IllegalStateException) && fromRunner(e)
                ? e.getClass().getSimpleName() + ": " + e.getMessage()
                : Failures.describe(e);
        return new StepResult(name, StepResult.FAILED, durationMs, reason).finishedAt(Instant.now());
    }

    private static String frames(Throwable e) {
        return Arrays.stream(e.getStackTrace()).limit(LOGGED_FRAMES).map(StackTraceElement::toString)
                .collect(Collectors.joining(" < "));
    }

    /** Whether the frame that threw {@code e} is the runner's; a library's exception rethrown unchanged is not. */
    private static boolean fromRunner(RuntimeException e) {
        StackTraceElement[] trace = e.getStackTrace();
        return trace.length > 0 && trace[0].getClassName().startsWith(RUNNER_PACKAGE);
    }

    private static void log(Context lambdaContext, String line) {
        if (lambdaContext != null && lambdaContext.getLogger() != null) {
            lambdaContext.getLogger().log(line);
        }
    }
}
