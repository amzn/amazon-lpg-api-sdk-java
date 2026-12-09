/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.lambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.SdkClients;
import com.amazon.lending.uat.config.TestKeys;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.RunnerContext;
import com.amazon.lending.uat.steps.Step;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestContexts;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.google.api.client.http.HttpTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.parallel.ResourceLock;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.secretsmanager.model.SecretsManagerException;

import java.io.IOException;
import java.math.BigDecimal;
import java.io.UncheckedIOException;
import java.security.InvalidKeyException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.logging.Level;
import java.util.logging.Logger;

class HandlerTest {
    private final RunnerContext context = TestContexts.context(mock(LendingPartnerGatewayClient.class));
    private final AtomicInteger contextCalls = new AtomicInteger();
    private final Supplier<RunnerContext> contextSupplier = () -> {
        contextCalls.incrementAndGet();
        return context;
    };

    @Test
    @ResourceLock("java.util.logging")
    void theRuntimesHandlerSilencesHttpLogging() {
        Logger logger = Logger.getLogger(HttpTransport.class.getName());
        logger.setLevel(Level.ALL);

        new Handler();

        assertEquals(Level.OFF, logger.getLevel());
    }

    static final class Ping implements Step {
        private RunnerContext seenContext;
        private RunState seenState;

        @Override
        public Outcome run(RunnerContext ctx, RunState state) {
            seenContext = ctx;
            seenState = state;
            return Outcome.ok(state, "OK");
        }
    }

    static final class Mismatch implements Step {
        @Override
        public Outcome run(RunnerContext ctx, RunState state) {
            return Outcome.failed(state, "status expected OPEN, got CLOSED");
        }
    }

    static final class Throwing implements Step {
        @Override
        public Outcome run(RunnerContext ctx, RunState state) throws IOException {
            throw new IOException("response body with payload");
        }
    }

    static final class Interrupted implements Step {
        @Override
        public Outcome run(RunnerContext ctx, RunState state) throws InterruptedException {
            throw new InterruptedException();
        }
    }

    private static Map<String, Object> input(String step, Object state, Object runInput) {
        Map<String, Object> input = new HashMap<>();
        input.put("step", step);
        input.put("state", state);
        input.put("input", runInput);
        return input;
    }

    private Handler handler(Step step) {
        return new Handler(StepDispatcher.of(List.of(step)), contextSupplier);
    }

    private static final class Named implements Step {
        private final String name;
        private RunnerContext seenContext;
        private RunState seenState;

        Named(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public Outcome run(RunnerContext ctx, RunState state) {
            seenContext = ctx;
            seenState = state;
            return Outcome.ok(state, "clean");
        }
    }

    @Test
    void aCleanupOnlyInputIsReadAsTheStateWithTheDefaultOptions() {
        Named step = new Named("CleanupOnly");
        Map<String, Object> execution = Map.of("mode", "cleanup", "runId", "run-1", "loanId", "loan-1");

        Map<String, Object> out = new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(input("CleanupOnly", execution, execution), null);

        assertEquals("run-1", step.seenState.runId());
        assertEquals("loan-1", step.seenState.ids().loanId());
        assertEquals(RunParameters.defaults(), step.seenContext.parameters());
        assertNull(out.get("failed"));
        assertEquals(StepResult.SUCCEEDED, lastResult(out).get("status"));
    }

    @Test
    void aCleanupUsesTheRunsValidOptions() {
        Named step = new Named("Cleanup");

        new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(input("Cleanup", null, Map.of("amount", "5")), null);

        assertEquals(new BigDecimal("5"), step.seenContext.parameters().terms().amount());
    }

    @Test
    void aCleanupThatCannotRunMarksCleanupFailed() {
        Handler handler = new Handler(StepDispatcher.of(List.of(new Named("Cleanup"))), () -> {
            throw new IllegalStateException("Secret not readable");
        });

        Map<String, Object> out = handler.handleRequest(input("Cleanup", Map.of("loanId", "loan-1"), null), null);

        assertEquals(Boolean.TRUE, out.get("cleanupFailed"));
        assertNull(out.get("failed"));
        assertEquals("loan-1", out.get("loanId"));
        assertEquals("Cleanup", lastResult(out).get("step"));
        assertEquals("IllegalStateException: Secret not readable", lastResult(out).get("message"));
    }

    @Test
    void aCleanupThatCannotRunWithNoIdsIsSkipped() {
        Handler handler = new Handler(StepDispatcher.of(List.of(new Named("Cleanup"))), () -> {
            throw new IllegalStateException("Secret not readable");
        });

        Map<String, Object> out = handler.handleRequest(input("Cleanup", Map.of("failed", true), null), null);

        assertNull(out.get("cleanupFailed"));
        assertEquals(Boolean.TRUE, out.get("failed"));
        assertEquals(StepResult.SKIPPED, lastResult(out).get("status"));
        assertEquals("nothing to clean, as the run has no ids; cleanup could not start: IllegalStateException: Secret"
                + " not readable", lastResult(out).get("message"));
    }

    @Test
    void aCleanupOnlyInputWithAMistypedIdIsRefused() {
        Named step = new Named("CleanupOnly");
        Map<String, Object> typo = Map.of("mode", "cleanup", "runId", "run-1", "loanID", "loan-1");
        Map<String, Object> pasted = Map.of("mode", "cleanup", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAid", "x");

        Map<String, Object> out = new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(input("CleanupOnly", typo, typo), null);
        Map<String, Object> hidden = new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(input("CleanupOnly", pasted, pasted), null);

        assertEquals(Boolean.TRUE, out.get("cleanupFailed"));
        assertEquals("IllegalArgumentException: Unknown id field: loanID (ids: accountLockId, applicationId,"
                + " creditApprovalId, loanId, offerId, repaymentScheduleId, runId)", lastResult(out).get("message"));
        assertTrue(lastResult(hidden).get("message").toString().startsWith("IllegalArgumentException: Unknown id field"
                + " (not shown)"));
        assertNull(step.seenState);
    }

    @Test
    void aCleanupAfterARejectedRunInputRunsOnTheDefaults() {
        Named step = new Named("Cleanup");

        new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(input("Cleanup", Map.of("loanId", "loan-1"), Map.of("amount", "-5", "typo", 1)), null);

        assertEquals(RunParameters.defaults(), step.seenContext.parameters());
        assertEquals("loan-1", step.seenState.ids().loanId());
    }

    @Test
    void everyCallAsksForItsContext() {
        Handler handler = handler(new Ping());

        handler.handleRequest(input("Ping", null, Map.of()), null);
        handler.handleRequest(input("Ping", null, Map.of()), null);

        assertEquals(2, contextCalls.get());
    }

    @Test
    void dispatchesWithTheRunParametersAndRecordsTheResult() {
        Ping step = new Ping();
        StepResult earlier = new StepResult("Earlier", StepResult.SUCCEEDED, 1, "kept");

        Map<String, Object> out = handler(step).handleRequest(input("Ping",
                Support.mapper().convertValue(RunState.empty().withResult(earlier), Map.class),
                Map.of("skipPreflight", true)), null);

        assertSame(context.client(), step.seenContext.client());
        assertTrue(step.seenContext.parameters().scope().skipPreflight());
        assertEquals(List.of(earlier), step.seenState.results());
        RunState state = Support.mapper().convertValue(out, RunState.class);
        assertNull(state.failed());
        assertEquals(earlier, state.results().get(0));
        StepResult result = state.results().get(1);
        assertEquals("Ping", result.step());
        assertEquals(StepResult.SUCCEEDED, result.status());
        assertEquals("OK", result.message());
        assertEquals(Support.iso(TestContexts.NOW), result.at());
    }

    @Test
    void missingStateAndInputUseDefaults() {
        Ping step = new Ping();

        handler(step).handleRequest(input("Ping", null, null), null);

        assertEquals(RunState.empty(), step.seenState);
        assertFalse(step.seenContext.parameters().scope().skipPreflight());
    }

    @Test
    void anUnknownRunOptionFailsTheStepBeforeItRuns() {
        Ping step = new Ping();

        Map<String, Object> out = handler(step).handleRequest(input("Ping", null, Map.of("skipPreflite", true)), null);

        assertEquals(Boolean.TRUE, out.get("failed"));
        assertTrue(lastResult(out).get("message").toString()
                .startsWith("IllegalArgumentException: Unknown run option: skipPreflite (run options: pricing,"
                        + " amount, "));
        assertNull(step.seenState);
        assertEquals(0, contextCalls.get(), "the secret is not read for a run input that fails anyway");
    }

    @Test
    void aFailedOutcomeReturnsAFailedStateInsteadOfThrowing() {
        Map<String, Object> out = handler(new Mismatch()).handleRequest(input("Mismatch", null, null), null);

        assertEquals(Boolean.TRUE, out.get("failed"));
        Map<?, ?> result = lastResult(out);
        assertEquals("FAILED", result.get("status"));
        assertEquals("status expected OPEN, got CLOSED", result.get("message"));
    }

    @Test
    void aThrowingStepReturnsAFailedStateWithItsRowAndTime() {
        Map<String, Object> out = handler(new Throwing()).handleRequest(input("Throwing", null, null), null);

        assertEquals(Boolean.TRUE, out.get("failed"));
        Map<?, ?> result = lastResult(out);
        assertEquals("Throwing", result.get("step"));
        assertEquals("FAILED", result.get("status"));
        assertEquals("IOException", result.get("message"));
        assertEquals(Support.iso(TestContexts.NOW), result.get("at"));
        assertFalse(out.toString().contains("payload"));
    }

    @Test
    void aRunnerSetupFailureIsAFailedStateWithItsMessage() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(),
                new LambdaEnvironment.Cached(Map.of(), region -> id -> "{}", config -> {
                    throw new AssertionError("not reached: AWS_REGION is checked first");
                }));

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals(Boolean.TRUE, out.get("failed"));
        Map<?, ?> result = lastResult(out);
        assertEquals("IllegalArgumentException: Missing environment variable: AWS_REGION", result.get("message"));
        assertTrue(result.get("at").toString().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"));
    }

    @Test
    void aClientThatCannotBeInitialisedIsAFailedStateWithItsMessage() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), new LambdaEnvironment.Cached(
                LambdaEnvironmentTest.env(),
                region -> id -> FakeSecrets.json(), config -> {
                    throw new InvalidKeyException("key material");
                }));

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("IllegalStateException: SDK initialisation failed: InvalidKeyException",
                lastResult(out).get("message"));
    }

    @Test
    void anUnreadableKeyIsNamedInTheFailedRow() {
        Map<String, Object> fields = TestKeys.fields();
        fields.put("amazonSigningPublicKey", FakeSecrets.value("amazonSigningPublicKey"));
        Handler handler = new Handler(StepDispatcher.defaultSteps(), new LambdaEnvironment.Cached(
                LambdaEnvironmentTest.env(), region -> id -> FakeSecrets.json(fields), SdkClients::create));

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("UnreadableKeyException: Secret field amazonSigningPublicKey is not a key the SDK can read"
                + " (IllegalArgumentException)", lastResult(out).get("message"));
    }

    @Test
    void aSetupFailureKeepsTheEarlierRowsAndRecordsHowLongItTook() {
        StepResult earlier = new StepResult("Earlier", StepResult.SUCCEEDED, 1, "kept");
        Handler handler = new Handler(StepDispatcher.defaultSteps(), () -> {
            long start = System.nanoTime();
            while (System.nanoTime() - start < Duration.ofMillis(50).toNanos()) {
                Thread.onSpinWait();
            }
            throw new IllegalStateException("Secret x has no string value");
        });

        RunState out = Support.mapper().convertValue(handler.handleRequest(input("Preflight",
                Support.mapper().convertValue(RunState.empty().withResult(earlier), Map.class), null), null),
                RunState.class);

        assertTrue(out.failed());
        assertEquals(earlier, out.results().get(0));
        StepResult row = out.results().get(1);
        assertEquals("Preflight", row.step());
        assertEquals(StepResult.FAILED, row.status());
        assertTrue(row.durationMs() >= 50, row.toString());
    }

    @ParameterizedTest
    @MethodSource("malformedSecrets")
    void aMalformedSecretFailsWithoutItsValues(String secret) {
        List<String> lines = new ArrayList<>();
        Handler handler = new Handler(StepDispatcher.defaultSteps(), new LambdaEnvironment.Cached(
                LambdaEnvironmentTest.env(), region -> id -> secret, SdkClients::create));

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), capturing(lines));

        assertEquals(Boolean.TRUE, out.get("failed"));
        FakeSecrets.assertNoSecretValues(out.toString());
        FakeSecrets.assertNoSecretValues(String.join("\n", lines));
    }

    static Stream<String> malformedSecrets() {
        String json = FakeSecrets.json();
        Map<String, Object> numbers = FakeSecrets.fields();
        numbers.put("awsSecretKey", Map.of("value", FakeSecrets.value("awsSecretKey")));
        Map<String, Object> plus = FakeSecrets.fields();
        plus.put("sessionName", "uat+" + FakeSecrets.value("apiKey"));
        Map<String, Object> unknown = FakeSecrets.fields();
        unknown.put(FakeSecrets.value("awsSecretKey"), "x");
        return Stream.of(json.substring(0, json.length() - 1), json + FakeSecrets.value("apiKey"),
                FakeSecrets.json(numbers), FakeSecrets.json(plus), FakeSecrets.json(unknown),
                "not json " + FakeSecrets.value("awsSecretKey"));
    }

    @Test
    void anInterruptedStepDoesNotInterruptTheNextCall() {
        Map<String, Object> out = handler(new Interrupted()).handleRequest(input("Interrupted", null, null), null);

        assertEquals("FAILED", lastResult(out).get("status"));
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void aFailureLogsItsFramesNotItsMessage() {
        List<String> lines = new ArrayList<>();

        handler(new Throwing()).handleRequest(input("Throwing", null, null), capturing(lines));

        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("step=Throwing failedAt=com.amazon.lending.uat.lambda.HandlerTest$Throwing"
                + ".run(HandlerTest.java:"), lines.get(0));
        assertFalse(String.join("\n", lines).contains("payload"));
    }

    @Test
    void anyOtherContextFailureIsDescribedNotQuoted() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), () -> {
            throw new UncheckedIOException(new IOException("body with payload"));
        });

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("UncheckedIOException (cause IOException)", lastResult(out).get("message"));
    }

    /** A run whose earlier step failed, with an offer to clean up. */
    private static RunState failedRun() {
        return new RunState("run-1", new RunState.Ids("offer-1", null, null, null, null, null), null, null, null,
                List.of(new StepResult("Earlier", StepResult.FAILED, 1, "no"))).withFailed();
    }

    @Test
    void aStepAfterAFailureReturnsTheStateWithoutItsContextOrARow() {
        Ping step = new Ping();
        RunState failed = failedRun();
        List<String> lines = new ArrayList<>();

        Map<String, Object> out = handler(step).handleRequest(input("Ping",
                Support.mapper().convertValue(failed, Map.class), Map.of("amount", "not a number")), capturing(lines));

        assertEquals(failed, Support.mapper().convertValue(out, RunState.class));
        assertNull(step.seenState, "the step does not run");
        assertEquals(0, contextCalls.get(), "nor is the secret read");
        assertEquals(List.of("step=Ping passedThrough=true (the run has failed)"), lines);
        lines.clear();
        RunState done = new RunState("run-1", null, null, List.of(), new RunState.FromId("o", "offer",
                "OPEN", "Offer", List.of("Ping"), null));
        handler(step).handleRequest(input("Ping", Support.mapper().convertValue(done, Map.class), Map.of()),
                capturing(lines));
        assertEquals(List.of("step=Ping passedThrough=true (your resource has done it)"), lines);
        assertNull(step.seenState, "a step the partner's resource has done does not run");
        Map<String, Object> notAnObject = new HashMap<>(input("Ping", Support.mapper().convertValue(failed, Map.class),
                Map.of()));
        notAnObject.put("input", "not an object");
        assertEquals(failed, Support.mapper().convertValue(handler(step).handleRequest(notAnObject, null),
                RunState.class), "the run input is not read either");
    }

    @Test
    void aCleanupAfterAFailureStillRuns() {
        RunState failed = failedRun();

        Map<String, Object> out = handler(new Named("Cleanup")).handleRequest(input("Cleanup",
                Support.mapper().convertValue(failed, Map.class), Map.of()), null);

        RunState state = Support.mapper().convertValue(out, RunState.class);
        assertEquals(1, contextCalls.get());
        assertEquals(List.of("Earlier", "Cleanup"), state.results().stream().map(StepResult::step).toList());
        assertTrue(state.hasFailed(), "cleanup keeps the run failed");
    }

    @Test
    void logsOneLineWithTheStepStatusAndMessage() {
        List<String> lines = new ArrayList<>();

        handler(new Mismatch()).handleRequest(input("Mismatch", null, null), capturing(lines));

        assertEquals(1, lines.size());
        assertTrue(lines.get(0).matches("step=Mismatch status=FAILED durationMs=\\d+ message=status expected OPEN, got"
                + " CLOSED"), lines.get(0));
    }

    @Test
    void aLambdaContextWithoutALoggerStillRunsTheStep() {
        Context lambda = mock(Context.class);

        Map<String, Object> out = handler(new Ping()).handleRequest(input("Ping", null, null), lambda);

        assertEquals("SUCCEEDED", lastResult(out).get("status"));
    }

    @Test
    void theStepGetsTheInvocationsDeadline() {
        Context lambda = mock(Context.class);
        when(lambda.getRemainingTimeInMillis()).thenReturn(120_000);
        Named step = new Named("Cleanup");

        new Handler(StepDispatcher.of(List.of(step)), contextSupplier).handleRequest(input("Cleanup", null, null),
                lambda);

        assertEquals(context.clock().instant().plusMillis(120_000), step.seenContext.deadline());
    }

    @Test
    void aRunInputThatIsNotAnObjectIsRejected() {
        Ping step = new Ping();

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> handler(step).handleRequest(input("Ping", null, List.of("skipPreflight")), null));

        assertEquals("Input field \"input\" must be a JSON object", e.getMessage());
        assertNull(step.seenState);
    }

    @Test
    void anAwsFailureIsDescribedWithItsStatusAndCode() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), () -> {
            throw SecretsManagerException.builder().statusCode(400).message("arn and details")
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDeniedException").build()).build();
        });

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("SecretsManagerException status=400 code=AccessDeniedException", lastResult(out).get("message"));
    }

    @Test
    void aLibrarysIllegalArgumentIsDescribedNotQuoted() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), () -> {
            UUID.fromString("FAKE-VALUE");
            return context;
        });

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("IllegalArgumentException", lastResult(out).get("message"));
    }

    @Test
    void anIllegalArgumentWithoutAStackTraceIsDescribedNotQuoted() {
        IllegalArgumentException traceless = new IllegalArgumentException("FAKE-VALUE");
        traceless.setStackTrace(new StackTraceElement[0]);
        Handler handler = new Handler(StepDispatcher.defaultSteps(), () -> {
            throw traceless;
        });

        Map<String, Object> out = handler.handleRequest(input("Preflight", null, null), null);

        assertEquals("IllegalArgumentException", lastResult(out).get("message"));
    }

    @Test
    void aStateThatIsNotARunStateIsRejectedWithoutItsValues() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> handler(new Ping())
                .handleRequest(input("Ping", Map.of("results", List.of(Map.of("durationMs", "FAKE-VALUE"))), null),
                        null));

        assertEquals("Input field \"state\" is not a run state", e.getMessage());
        assertNull(e.getCause());
    }

    @Test
    void anUnknownStepIsNamedAndTouchesNothing() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), contextSupplier);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> handler.handleRequest(input("Nope", null, null), null));

        assertEquals("Unknown step: Nope", e.getMessage());
        assertEquals(0, contextCalls.get());
    }

    @Test
    void inputWithoutAStepIsRejected() {
        Handler handler = new Handler(StepDispatcher.defaultSteps(), contextSupplier);

        assertEquals("Input field \"step\" must be a step name", assertThrows(IllegalArgumentException.class,
                () -> handler.handleRequest(Map.of("step", 3), null)).getMessage());
        assertEquals("Input field \"step\" must be a step name", assertThrows(IllegalArgumentException.class,
                () -> handler.handleRequest(null, null)).getMessage());
    }

    private static Map<?, ?> lastResult(Map<String, Object> out) {
        List<?> results = (List<?>) out.get("results");
        return (Map<?, ?>) results.get(results.size() - 1);
    }

    private static Context capturing(List<String> lines) {
        Context lambda = mock(Context.class);
        LambdaLogger logger = mock(LambdaLogger.class);
        when(lambda.getLogger()).thenReturn(logger);
        doAnswer(a -> lines.add(a.getArgument(0))).when(logger).log(anyString());
        return lambda;
    }

    /** A misspelt planOnly must never run the stage: a key a run from an id does not read is refused. */
    @Test
    void aRunFromAnIdWithAKeyItDoesNotReadIsRefused() {
        Named step = new Named("StartFromId");
        Map<String, Object> state = Map.of("runId", "r");
        Map<String, Object> typo = input("StartFromId", state, Map.of());
        typo.put("options", Map.of("id", "x", "planonly", true));
        Map<String, Object> pasted = input("StartFromId", state, Map.of());
        pasted.put("options", Map.of("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", 1));
        Map<String, Object> known = input("StartFromId", state, Map.of());
        known.put("options", Map.of("id", "x", "expectStage", "", "scenario", "happy", "repayments", false, "planOnly",
                false, "merchantIndex", 0, "read", List.of(), "amount", "", "uatConfig", Map.of("apr", "0.1")));

        Map<String, Object> out = new Handler(StepDispatcher.of(List.of(step)), contextSupplier).handleRequest(typo,
                null);
        Map<String, Object> hidden = new Handler(StepDispatcher.of(List.of(step)), contextSupplier)
                .handleRequest(pasted, null);

        assertEquals(Boolean.TRUE, out.get("failed"));
        assertEquals("IllegalArgumentException: Unknown option: planonly (a run from an id reads: amount, apr,"
                + " expectStage, id, merchantIndex, planOnly, pricing, processingFee, read, repaymentRate,"
                + " repayments, scenario, term, termUnit, uatConfig); nothing ran", lastResult(out).get("message"));
        assertTrue(lastResult(hidden).get("message").toString().startsWith("IllegalArgumentException: Unknown option"
                + " (not shown)"));
        assertNull(step.seenState, "the step never ran");
        new Handler(StepDispatcher.of(List.of(step)), contextSupplier).handleRequest(known, null);
        assertNotNull(step.seenState, "the keys FromId gives are read");
    }

    @Test
    void aReadTakesPlanOnlyAndNoId() {
        Named step = new Named("StartFromId");
        for (Map<String, Object> options : List.of(Map.of("read", List.of("x"), "planOnly", false, "id", ""),
                Map.of("read", List.of("x"), "planOnly", true, "id", "amzn1.lending.loan.us.l"),
                Map.<String, Object>of("read", List.of("x")))) {
            Map<String, Object> in = input("StartFromId", Map.of("runId", "r"), Map.of());
            in.put("options", options);
            Map<String, Object> out = new Handler(StepDispatcher.of(List.of(step)), contextSupplier).handleRequest(in,
                    null);
            assertEquals("IllegalArgumentException: A read takes planOnly: true and no id; nothing ran",
                    lastResult(out).get("message"), options.toString());
        }
        assertNull(step.seenState);
    }
}
