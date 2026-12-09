/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static com.amazon.lending.uat.report.PdfText.pdfText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.config.SdkVersion;
import com.amazon.lending.uat.config.FakeSecrets;
import com.amazon.lending.uat.config.PartnerSecret;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.TestKeys;
import com.amazon.lending.uat.report.ReportMeta;
import com.amazon.lending.uat.report.RunReport;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.CloudFormationException;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.Output;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionAlreadyExistsException;
import software.amazon.awssdk.services.sfn.model.ExecutionDoesNotExistException;
import software.amazon.awssdk.services.sfn.model.ExecutionListItem;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryRequest;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryResponse;
import software.amazon.awssdk.services.sfn.model.HistoryEvent;
import software.amazon.awssdk.services.sfn.model.HistoryEventType;
import software.amazon.awssdk.services.sfn.model.LambdaFunctionFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.LambdaFunctionScheduleFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.LambdaFunctionScheduledEventDetails;
import software.amazon.awssdk.services.sfn.model.LambdaFunctionStartFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.LambdaFunctionTimedOutEventDetails;
import software.amazon.awssdk.services.sfn.model.ListExecutionsRequest;
import software.amazon.awssdk.services.sfn.model.ListExecutionsResponse;
import software.amazon.awssdk.services.sfn.model.SfnException;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;
import software.amazon.awssdk.services.sfn.model.StartExecutionResponse;
import software.amazon.awssdk.services.sfn.model.StateEnteredEventDetails;
import software.amazon.awssdk.services.sfn.model.StateExitedEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskScheduledEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskStartFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskSubmitFailedEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskSubmittedEventDetails;
import software.amazon.awssdk.services.sfn.model.TaskTimedOutEventDetails;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

class UatTest {
    static final String FAKE_TOKEN = FakeSecrets.MERCHANT_TOKENS.get(0);
    static final String SM = "arn:aws:states:us-west-2:123456789012:stateMachine:ConnectionTest-lpg-uat-runner-Happy";
    /** The output of a passing run: its happy scenario started and cleaned up. */
    static final String PASSED_OUTPUT = "{\"state\":{\"results\":[{\"step\":\"StartHappy\",\"status\":\"SUCCEEDED\"},"
            + "{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\",\"message\":\"clean\"}]}}";
    static final String EXEC = "arn:aws:states:us-west-2:123456789012:execution:ConnectionTest-lpg-uat-runner-Happy:";

    @TempDir
    private Path dir;
    private Path config;
    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final CloudFormationClient cfn = mock(CloudFormationClient.class);
    private final SfnClient sfn = mock(SfnClient.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-10-19T10:00:00Z"));
    private final List<Duration> sleeps = new ArrayList<>();
    private Uat uat;

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        /** Moves the clock on by {@code d}, as a wait would. */
        void plus(Duration d) {
            now = now.plus(d);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        config = UatConfigs.write(dir, FAKE_TOKEN, "second-" + FAKE_TOKEN);
        uat = uat(new Uat.Io(InputStream.nullInputStream(), stream(outBytes), stream(errBytes)));
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().outputs(outputs()).build()).build());
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder().build());
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenAnswer(i -> started(i.getArgument(0)));
    }

    /** The execution a start request starts: on the machine it names. */
    private static StartExecutionResponse started(StartExecutionRequest request) {
        return StartExecutionResponse.builder().executionArn(request.stateMachineArn()
                .replace(":stateMachine:", ":execution:") + ":" + request.name()).build();
    }

    /** The stack's test machine {@code suffix}. */
    static String machine(String suffix) {
        return SM.replace("-Happy", "-" + suffix);
    }

    /** The stack's outputs: each test's state machine, StateMachineArn (the Happy test's), and the secret. */
    static List<Output> outputs() {
        List<Output> outputs = new ArrayList<>(List.of(Output.builder().outputKey("SecretArn").outputValue("x").build(),
                Output.builder().outputKey("StateMachineArn").outputValue(SM).build()));
        TestCase.MACHINES.forEach(m -> outputs.add(Output.builder().outputKey(m + "StateMachineArn")
                .outputValue(machine(m)).build()));
        return outputs;
    }

    /** A step line as the watcher prints it. */
    private static String row(String mark, String name, String seconds, String detail) {
        return String.format("  %s %-26s %5ss  %s", mark, name, seconds, detail);
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    static HistoryEvent exited(long id, String name, String output) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.TASK_STATE_EXITED)
                .timestamp(Instant.parse("2026-10-19T10:00:01Z"))
                .stateExitedEventDetails(StateExitedEventDetails.builder().name(name).output(output).build()).build();
    }

    static HistoryEvent waitEntered(long id, String name) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.WAIT_STATE_ENTERED)
                .timestamp(Instant.parse("2026-10-19T10:00:02Z"))
                .stateEnteredEventDetails(StateEnteredEventDetails.builder().name(name).build()).build();
    }

    static HistoryEvent lambdaFailed(long id, String cause) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.LAMBDA_FUNCTION_FAILED)
                .timestamp(Instant.parse("2026-10-12T09:38:47.312Z"))
                .lambdaFunctionFailedEventDetails(LambdaFunctionFailedEventDetails.builder().error("Err")
                        .cause(cause).build()).build();
    }

    private static DescribeExecutionResponse.Builder execution(ExecutionStatus status, String name) {
        return DescribeExecutionResponse.builder().status(status).name(name);
    }

    private void history(HistoryEvent... events) {
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class)))
                .thenReturn(GetExecutionHistoryResponse.builder().events(events).build());
    }

    /**
     * Describes return {@code responses} in turn (the last one again once they run out), as for one execution per
     * name: a name is the first machine's it is asked on, and not on any other.
     */
    private void described(DescribeExecutionResponse... responses) {
        List<DescribeExecutionResponse> left = new ArrayList<>(List.of(responses));
        Map<String, String> home = new HashMap<>();
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(call -> {
            String arn = ((DescribeExecutionRequest) call.getArgument(0)).executionArn();
            String name = arn.substring(arn.lastIndexOf(':') + 1);
            String machine = arn.substring(0, arn.lastIndexOf(':'));
            if (!machine.equals(home.computeIfAbsent(name, n -> machine))) {
                throw ExecutionDoesNotExistException.builder().message("no")
                        .build();
            }
            return left.size() > 1 ? left.remove(0) : left.get(0);
        });
    }

    private Path reports() {
        return dir.resolve("reports");
    }

    private JsonNode reportJson(String execution) throws IOException {
        return Support.mapper().readTree(reports().resolve(execution + ".json").toFile());
    }

    @Test
    void sfnRunPrintsStepsVerdictAndReportAndPassesOverrides() throws Exception {
        String green = """
                {"offerId":"offer-1","results":[
                {"step":"StartHappy","status":"SUCCEEDED","durationMs":0,"message":"scenario happy"},
                {"step":"CreateOffer","status":"SUCCEEDED","durationMs":1200,"message":"OPEN","id":"offer-1"},
                {"step":"ReportLoanData","status":"SKIPPED","durationMs":0,"message":"skipReporting"},
                {"step":"Cleanup.closeLoan","status":"SUCCEEDED","durationMs":1,"message":"ACTIVE -> CLOSED"},
                {"step":"Cleanup.verifyAccountLock","status":"SKIPPED","durationMs":0},
                {"step":"Cleanup","status":"SUCCEEDED","durationMs":900}],"cleanupFailed":false}
                """.replace("\n", "");
        String afterOffer = """
                {"offerId":"offer-1","results":[{"step":"CreateOffer","status":"SUCCEEDED","durationMs":1200,
                "message":"OPEN"}]}""";
        String afterReporting = """
                {"results":[{"step":"ReportLoanData","status":"SKIPPED","durationMs":0,"message":"skipReporting"}]}""";
        history(exited(1, "CreateOffer", "{\"state\":" + afterOffer + "}"), waitEntered(2, "WaitAfterCreditApproval"),
                exited(5, "ReportLoanData", "{\"state\":" + afterReporting + "}"),
                exited(6, "InquireOffer", "{\"state\":{}}"),
                exited(3, "Cleanup", "{\"state\":" + green + "}"));
        described(execution(ExecutionStatus.RUNNING, "uat-x").build(),
                execution(ExecutionStatus.SUCCEEDED, "uat-x").output("{\"input\":{},\"state\":" + green + "}").build());

        int code = uat.run(new String[] {"sfn-run", config.toString(), "amount=500", "apr=0.08",
            "skipReporting=true", "termUnit=MONTH"});

        assertEquals(0, code, err());
        String out = out();
        assertTrue(out.contains(row("✔", "CreateOffer", "1.2", "offerId=offer-1")), out);
        assertTrue(out.contains("… waiting (credit approval settles)"), out);
        assertTrue(out.contains(row("–", "ReportLoanData", "0.0", "skipReporting")), out);
        assertTrue(out.contains(row("✔", "Cleanup", "0.9", "cleanup done")), out);
        assertTrue(out.contains("Verdict: PASSED  (SUCCEEDED, uat-x)"), out);
        assertTrue(out.contains("✔ Started happy-20261019-100000 (Ctrl-C stops the waiting, not the run: ./uat.sh report"
                + " happy-20261019-100000 then writes its report)\n"), out);
        assertTrue(out.contains("\nCleanup: clean\n  ✔ closeLoan"), out);
        assertFalse(out.contains("Scenarios:"), out);
        assertTrue(out.contains("– verifyAccountLock"), out);
        assertTrue(out.endsWith("Report: " + reports().resolve("uat-x.pdf") + "\n"), "the last line: " + out);
        assertFalse(out.contains("https://reports"), out);
        assertTrue(out.contains("console.aws.amazon.com/states/home?region=us-west-2"), out);
        assertFalse(out.contains(FAKE_TOKEN));
        assertTrue(pdfText(Files.readAllBytes(reports().resolve("uat-x.pdf"))).startsWith("PASSED"));
        JsonNode json = reportJson("uat-x");
        assertEquals("PASSED", json.get("verdict").asText());
        assertEquals("NA_TEST", json.get("endpoint").asText());
        assertEquals("CreateOffer", json.get("steps").get(0).get("name").asText());
        assertEquals("offer-1", json.get("steps").get(0).get("id").asText());
        assertFalse(json.toString().contains(FAKE_TOKEN));
        assertEquals(List.of(ExecutionWatcher.POLL), sleeps);

        ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(start.capture());
        assertEquals(SM, start.getValue().stateMachineArn());
        assertEquals("happy-20261019-100000", start.getValue().name());
        JsonNode input = Support.mapper().readTree(start.getValue().input());
        assertEquals(500, input.get("amount").asInt());
        assertTrue(input.get("amount").isIntegralNumber());
        assertEquals("0.08", input.get("apr").decimalValue().toPlainString());
        assertTrue(input.get("skipReporting").isBoolean());
        assertEquals("MONTH", input.get("termUnit").asText());
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    void stepTimesHaveADecimalPointWhateverTheLocale() throws Exception {
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.GERMANY);
        try {
            sfnRunPrintsStepsVerdictAndReportAndPassesOverrides();
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void failedExecutionNeverPrintsPassedAndNamesTheTaskALambdaErrorHit() throws Exception {
        // A Lambda error leaves no FAILED row in the state; the step's own failures never escape the Lambda.
        history(entered(1, "LockAccountAndConfirm"), lambdaFailed(2, "{\"errorType\":\"java.lang.OutOfMemoryError\","
                + "\"errorMessage\":\"fake-detail-do-not-print\"}"));
        // The state's rows hold no step failure: a success and a cleanup failure.
        described(execution(ExecutionStatus.FAILED, "exec-1").cause("{\"results\":[{\"step\":\"CreateOffer\","
                + "\"status\":\"SUCCEEDED\"},{\"step\":\"Cleanup.verifyLoan\",\"status\":\"FAILED\"}]}").build());

        int code = uat.run(new String[] {"sfn-run", config.toString()});

        assertEquals(1, code);
        String out = out();
        assertTrue(out.contains("Verdict: FAILED  (FAILED, exec-1)"), out);
        assertFalse(out.contains("PASSED"), out);
        assertFalse(out.contains("fake-detail"), out);
        assertTrue(out.contains("✘ OutOfMemoryError (message not shown; see the runner's log group)  at"
                + " 2026-10-12T09:38:47.312Z"), out);
        assertTrue(out.contains("Failed at: LockAccountAndConfirm  2026-10-12T09:38:47.312Z\n"
                + "  OutOfMemoryError (message not shown; see the runner's log group)"), out);
        // The Lambda's error becomes the report's failing row: the state had none.
        JsonNode failure = reportJson("exec-1").get("failure");
        assertEquals("LockAccountAndConfirm", failure.get("name").asText());
        assertEquals("2026-10-12T09:38:47.312Z", failure.get("at").asText());
        assertEquals("FAILED", reportJson("exec-1").get("verdict").asText());
    }

    @Test
    void aCaughtLambdaErrorPrintsNoStaleRow() throws Exception {
        String state = "{\"results\":[{\"step\":\"CreateOffer\",\"status\":\"SUCCEEDED\"}],\"offerId\":\"o-1\"}";
        String error = "\"error\":{\"Error\":\"Err\"}";
        history(exited(1, "CreateOffer", "{\"state\":" + state + "}"), entered(2, "InquireOffer"),
                lambdaFailed(3, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"),
                exited(4, "InquireOffer", "{\"state\":" + state + "," + error + "}"),
                entered(5, "CleanupAfterError"), lambdaFailed(6, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"),
                exited(7, "CleanupAfterError", "{\"state\":" + state + "," + error + ",\"cleanupError\":{}}"));
        described(execution(ExecutionStatus.FAILED, "uat-caught").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals(1, out().split("✔ CreateOffer", -1).length - 1, out());
        assertTrue(out().contains("✘ CleanupAfterError"), out());
        assertFalse(out().contains("cleanup done"), out());
    }

    @Test
    void failingRowComesFromTheStateWithItsTimeAndHint() throws Exception {
        String red = """
                {"failed":true,"results":[{"step":"CreateOffer","status":"FAILED","durationMs":400,
                "message":"LPGForbiddenException status=403 message=Resource OFFER has expired",
                "at":"2026-10-19T10:00:05.123Z"}]}""";
        history(exited(1, "CreateOffer", "{\"state\":" + red + "}"));
        described(execution(ExecutionStatus.FAILED, "uat-red").cause(red).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        assertTrue(out.contains(row("✘", "CreateOffer", "0.4",
                "LPGForbiddenException status=403 message=Resource OFFER has expired  at 2026-10-19T10:00:05.123Z")),
                out);
        assertTrue(out.contains("Verdict: FAILED  (FAILED, uat-red)"), out);
        assertTrue(out.contains("Failed at: CreateOffer  2026-10-19T10:00:05.123Z\n  LPGForbiddenException status=403"
                + " message=Resource OFFER has expired\n  Hint: The offer expired; re-run."), out);
    }

    @Test
    void aStepThatPassesThroughAfterAFailurePrintsNothing() throws Exception {
        String green = "{\"results\":[{\"step\":\"Preflight\",\"status\":\"SUCCEEDED\",\"durationMs\":100}]}";
        String red = """
                {"failed":true,"results":[{"step":"Preflight","status":"SUCCEEDED","durationMs":100},
                {"step":"CreateOffer","status":"FAILED","durationMs":400,
                "message":"status expected OPEN, got CLOSED","at":"2026-10-19T10:00:05.123Z"}]}""";
        history(entered(1, "Preflight", "{\"state\":{\"results\":[]}}"),
                exited(2, "Preflight", "{\"state\":" + green + "}"),
                entered(3, "CreateOffer", "{\"state\":" + green + "}"),
                exited(4, "CreateOffer", "{\"state\":" + red + "}"),
                entered(5, "InquireOffer", "{\"state\":" + red + "}"),
                exited(6, "InquireOffer", "{\"state\":" + red + "}"));
        described(execution(ExecutionStatus.FAILED, "uat-pass").cause(red).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        // Each task that added a row prints it once; the one that passed through, nothing.
        assertEquals(1, out.split("\n  ✔ Preflight", -1).length - 1, out);
        assertEquals(2, out.split("status expected OPEN", -1).length - 1, "its row and its failure box: " + out);
    }

    @Test
    void aStoppedRunIsReportedFromTheLastTaskItFinished() throws Exception {
        history(exited(1, "CreateOffer", "{\"state\":{\"offerId\":\"offer-1\",\"results\":[{\"step\":"
                + "\"CreateOffer\",\"status\":\"SUCCEEDED\",\"durationMs\":5,\"message\":\"OPEN\","
                + "\"id\":\"offer-1\"}]}}"));
        described(execution(ExecutionStatus.ABORTED, "uat-stop").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals("offer-1", reportJson("uat-stop").get("steps").get(0).get("id").asText());
        assertTrue(out().contains("! The execution was ABORTED: what it created may still be open. Clean up with"
                + " ./uat.sh cleanup uat-stop"), out());
    }

    @Test
    void theSharedCleanupStatePrintsEachScenariosCleanupName() throws Exception {
        String rows = "\"results\":[{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\",\"durationMs\":500}]";
        history(exited(1, "Cleanup", "{\"state\":{\"runId\":\"r-happy\"," + rows + "}}"),
                exited(2, "Cleanup", "{\"state\":{\"runId\":\"r-reject\"," + rows + "}}"),
                exited(3, "Cleanup", "{\"state\":{\"runId\":\"r-abandon\"," + rows + "}}"),
                exited(4, "CleanupAfterError", "{\"state\":{\"runId\":\"r-abandon\"," + rows + "}}"));
        described(execution(ExecutionStatus.FAILED, "uat-names").build());

        uat.run(new String[] {"sfn-run", config.toString()});

        String out = out();
        assertTrue(out.contains(row("✔", "Cleanup", "0.5", "cleanup done") + "\n"
                + row("✔", "CleanupReject", "0.5", "cleanup done") + "\n"
                + row("✔", "CleanupAbandon", "0.5", "cleanup done") + "\n"
                + row("✔", "CleanupAfterError", "0.5", "cleanup done") + "\n"), out);
    }

    @Test
    void aTaskThatRunsSeveralStepsIsNamedByTheStepItRan() throws Exception {
        history(entered(1, "StartScenario"), scheduled(2, "{\"step\":\"StartReject\",\"state\":{}}"),
                lambdaFailed(3, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"));
        described(execution(ExecutionStatus.FAILED, "uat-start").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: StartReject  2026-10-12T09:38:47.312Z"), out());
        outBytes.reset();
        history(entered(1, "StartScenario"), scheduled(2, "{\"step\":\"StartAbandon\"}"));
        described(execution(ExecutionStatus.ABORTED, "uat-start-stop").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was ABORTED in StartAbandon"), out());
        outBytes.reset();
        history(entered(1, "Preflight"), scheduled(2, "not json"));
        described(execution(ExecutionStatus.ABORTED, "uat-odd-input").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was ABORTED in Preflight"), out());
        outBytes.reset();
        // A retry that worked clears the failure, which is named by the step it ran.
        history(entered(1, "StartScenario"), scheduled(2, "{\"step\":\"StartReject\"}"),
                lambdaFailed(3, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"),
                scheduled(4, "{\"step\":\"StartReject\"}"), HistoryEvent.builder().id(5L)
                        .type(HistoryEventType.LAMBDA_FUNCTION_SUCCEEDED)
                        .timestamp(Instant.parse("2026-10-19T10:00:02Z")).build(),
                exited(6, "StartScenario", "{\"state\":{\"results\":[]}}"));
        described(execution(ExecutionStatus.ABORTED, "uat-start-retried").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertFalse(out().contains("Failed at: StartReject"), out());
    }

    @Test
    void aCleanupStateIsNamedByItselfNotByTheCleanupStepItRuns() throws Exception {
        history(entered(1, "CleanupAfterError"), scheduled(2, "{\"step\":\"Cleanup\",\"state\":{}}"),
                lambdaFailed(3, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"));
        described(execution(ExecutionStatus.FAILED, "uat-cleanup-threw").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals("CleanupAfterError", reportJson("uat-cleanup-threw").get("cleanup").get(0).get("name").asText());
        outBytes.reset();
        history(entered(1, "CleanupAfterError"), scheduled(2, "{\"step\":\"Cleanup\"}"));
        described(execution(ExecutionStatus.ABORTED, "uat-cleanup-stop").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was ABORTED in CleanupAfterError"), out());
    }

    static HistoryEvent scheduled(long id, String input) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.LAMBDA_FUNCTION_SCHEDULED)
                .timestamp(Instant.parse("2026-10-19T10:00:01Z"))
                .lambdaFunctionScheduledEventDetails(LambdaFunctionScheduledEventDetails.builder().input(input)
                        .build()).build();
    }

    @Test
    void aStoppedRunNamesTheStepInFlight() throws Exception {
        history(exited(1, "CreateCreditApproval", "{\"state\":{\"creditApprovalId\":\"ca-1\",\"results\":[]}}"),
                waitEntered(2, "WaitAfterCreditApproval"));
        described(execution(ExecutionStatus.ABORTED, "uat-wait").build());
        uat.run(new String[] {"sfn-run", config.toString()});
        assertTrue(out().contains("! The execution was ABORTED in WaitAfterCreditApproval"), out());

        history(exited(1, "CreateOffer", "{\"state\":{\"offerId\":\"offer-1\",\"results\":[]}}"),
                HistoryEvent.builder().id(2L).type(HistoryEventType.TASK_STATE_ENTERED)
                        .timestamp(Instant.parse("2026-10-19T10:00:03Z"))
                        .stateEnteredEventDetails(StateEnteredEventDetails.builder().name("InquireOffer").build())
                        .build());
        described(execution(ExecutionStatus.TIMED_OUT, "uat-slow").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was TIMED_OUT in InquireOffer: what it created may still be open."
                + " Clean up with ./uat.sh cleanup uat-slow"), out());
        assertEquals("InquireOffer", reportJson("uat-slow").get("failure").get("name").asText());
        assertEquals("execution TIMED_OUT", reportJson("uat-slow").get("failure").get("message").asText());
        outBytes.reset();
        history(exited(1, "CreateOffer", "{\"state\":{\"offerId\":\"offer-1\",\"results\":[]}}"));
        described(execution(ExecutionStatus.ABORTED, "uat-between").build());
        uat.run(new String[] {"sfn-run", config.toString()});
        assertTrue(out().contains("! The execution was ABORTED: what it created"), "stopped between steps: " + out());
    }

    @Test
    void aFailedHappyStartIsPrintedAndNamed() throws Exception {
        String red = """
                {"failed":true,"results":[{"step":"StartHappy","status":"FAILED","durationMs":1,
                "message":"failAfterStep requested"}]}""";
        history(exited(1, "StartHappy", "{\"state\":" + red + "}"));
        described(execution(ExecutionStatus.FAILED, "uat-start").cause(red).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains(row("✘", "StartHappy", "0.0", "failAfterStep requested")), out());
        assertTrue(out().contains("Failed at: StartHappy"), out());
    }

    @Test
    void failingRowFallsBackToTheStateWhenThereIsNoReport() throws Exception {
        String red = """
                {"results":[{"step":"CreateOffer","status":"FAILED","durationMs":1,"message":"boom"},
                {"step":"Cleanup.verifyLoan","status":"FAILED","durationMs":1,"message":"still open"}],
                "cleanupFailed":true}""";
        history(exited(1, "Mystery", "{\"state\":{\"results\":[{\"step\":\"Mystery\",\"status\":\"ODD\"}]}}"),
                exited(2, "CleanupAfterError", "{\"state\":" + red + "}"));
        described(execution(ExecutionStatus.FAILED, "uat-wedged").cause("not json").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        assertTrue(out.contains("? Mystery"), out);
        assertTrue(out.contains(row("✘", "CleanupAfterError", "0.0", "cleanup failed")), out);
        assertTrue(out.contains("✘ verifyLoan"), out);
        assertTrue(out.contains("Failed at: CreateOffer  \n  boom"), out);
        assertEquals("CLEANUP FAILED", reportJson("uat-wedged").get("verdict").asText());
        assertTrue(out.contains("Next: ./uat.sh cleanup uat-wedged (if it still fails, don't reuse this seller until"
                + " Amazon Lending has looked at it)"), out);
    }

    @Test
    void aStoppedRunWithoutAFailedStepIsReportedFailedAsStopped() throws Exception {
        history();
        described(execution(ExecutionStatus.ABORTED, "uat-stopped").output(null).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: Run  \n  execution ABORTED"), out());
        assertEquals("FAILED", reportJson("uat-stopped").get("verdict").asText());
    }

    @Test
    void aReportThatCannotBeWrittenIsSaidSoAndDoesNotChangeTheExitCode() throws Exception {
        Files.writeString(reports(), "not a directory");
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! Report not written (FileAlreadyExistsException): "
                + reports().resolve("uat-x.pdf")), out());
        assertEquals("", Uat.host("NOT_AN_ENDPOINT"));
        assertEquals("lending-na-gamma.amazonservices.com", Uat.host("NA_TEST"));
    }

    @Test
    void theRealSleeperSleeps() throws Exception {
        long start = System.nanoTime();
        ExecutionWatcher.Sleeper.REAL.sleep(Duration.ofMillis(20));
        assertTrue(System.nanoTime() - start >= 20_000_000L);
    }

    @Test
    void scenarioAllPrintsEachScenariosVerdictAndTheReportHasThem() throws Exception {
        String state = """
                {"results":[{"step":"StartHappy","status":"SUCCEEDED","durationMs":0},
                {"step":"CreateOffer","status":"SUCCEEDED","durationMs":1},
                {"step":"StartReject","status":"SUCCEEDED","durationMs":0},
                {"step":"RejectApplication","status":"FAILED","durationMs":1,"message":"x"}],"failed":true}""";
        history();
        described(execution(ExecutionStatus.FAILED, "uat-all").cause(state).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString(), "scenario=all"}));

        assertTrue(out().contains("Scenarios: happy PASSED · reject FAILED · abandon NOT RUN"), out());
        assertEquals("NOT RUN", reportJson("uat-all").get("scenarios").get(2).get("verdict").asText());
    }

    static HistoryEvent entered(long id, String name) {
        return entered(id, name, null);
    }

    static HistoryEvent entered(long id, String name, String input) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.TASK_STATE_ENTERED)
                .timestamp(Instant.parse("2026-10-19T10:00:01Z"))
                .stateEnteredEventDetails(StateEnteredEventDetails.builder().name(name).input(input).build()).build();
    }

    @Test
    void aLambdaTimeoutIsTheFailingRowOfTheTaskItHitWithItsTime() throws Exception {
        history(entered(1, "CreateOffer"), HistoryEvent.builder().id(2L)
                .type(HistoryEventType.LAMBDA_FUNCTION_TIMED_OUT).timestamp(Instant.parse("2026-10-19T10:02:00Z"))
                .lambdaFunctionTimedOutEventDetails(LambdaFunctionTimedOutEventDetails.builder()
                        .error("States.Timeout").build()).build());
        described(execution(ExecutionStatus.FAILED, "uat-slow-lambda").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: CreateOffer  2026-10-19T10:02:00.000Z\n  States.Timeout"), out());
    }

    @Test
    void startFailuresAndTaskTimeoutsAreFailuresToo() throws Exception {
        history(entered(1, "CreateLoan"), HistoryEvent.builder().id(2L)
                .type(HistoryEventType.LAMBDA_FUNCTION_START_FAILED).timestamp(Instant.parse("2026-10-19T10:02:00Z"))
                .lambdaFunctionStartFailedEventDetails(LambdaFunctionStartFailedEventDetails.builder()
                        .error("Lambda.ServiceException").build()).build(),
                HistoryEvent.builder().id(3L).type(HistoryEventType.TASK_TIMED_OUT)
                        .timestamp(Instant.parse("2026-10-19T10:03:00Z"))
                        .taskTimedOutEventDetails(TaskTimedOutEventDetails.builder().error("States.Timeout").build())
                        .build());
        described(execution(ExecutionStatus.FAILED, "uat-start").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("✘ Lambda.ServiceException  at 2026-10-19T10:02:00.000Z"), out());
        assertTrue(out().contains("Failed at: CreateLoan  2026-10-19T10:03:00.000Z\n  States.Timeout"), out());
    }

    @Test
    void checkRefusesAnExamplePlaceholderAndNamesAnUnsetSecretFile() throws Exception {
        Map<String, Object> fields = new LinkedHashMap<>(TestKeys.fields());
        fields.put("roleArn", "<the role ARN you gave Amazon Lending>");
        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(fields));
        fails(2, "Secret field roleArn still holds the example's <...> text", "check", config.toString());
        fields.put("roleArn", TestKeys.fields().get("roleArn"));
        fields.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-a", "<test merchant token 2>"));
        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(fields));
        fails(2, "Secret field merchantTokens still holds the example's <...> text", "check", config.toString());
        Files.writeString(config, Files.readString(config).replace("secretFile=secret.json", "secretFile="));
        fails(2, "uat.config is missing: secretFile", "check", config.toString());
    }

    @Test
    void deployParametersPrintsTheStacksParametersOnePerLine() throws Exception {
        assertEquals(0, uat.run(new String[] {"deploy-parameters", config.toString()}));

        assertTrue(out().startsWith("PartnerCode=YOUR_PARTNER_CODE\nMarketplace=US\n"), out());
        assertTrue(out().contains("\nEndpoint=NA_TEST\nSecretName=lpg-uat-runner/test\nLambdaMemoryMb=512\n"), out());
        assertFalse(out().contains(FAKE_TOKEN), out());
        assertEquals(2, uat.run(new String[] {"deploy-parameters", config.toString(), "extra"}));
    }

    @Test
    void theReportPathIsShownFromTheCurrentFolder() {
        Path here = Path.of("").toAbsolutePath();
        assertEquals(Path.of("reports", "r.pdf").toString(), Uat.shown(here.resolve("reports/r.pdf")));
        assertEquals(Path.of("reports", "r.pdf").toString(), Uat.shown(Path.of("reports/r.pdf")));
        Path outside = here.getRoot().resolve("elsewhere-" + System.nanoTime()).resolve("r.pdf");
        assertEquals(outside.toString(), Uat.shown(outside));
        System.setProperty("uat.callerDir", here.getParent().toString());
        try {
            assertEquals(Path.of(here.getFileName().toString(), "reports", "r.pdf").toString(),
                    Uat.shown(Path.of("reports/r.pdf")), "from the folder uat.sh was started in");
        } finally {
            System.clearProperty("uat.callerDir");
        }
    }

    @Test
    void aPdfThatCannotBeWrittenStillLeavesTheReportJson() throws Exception {
        Files.createDirectories(reports().resolve("uat-x.pdf"));
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! uat-x.pdf not written (java.nio.file."), out());
        assertTrue(out().contains("Report data: "), out());
        assertEquals("PASSED", reportJson("uat-x").get("verdict").asText());
    }

    @Test
    void aStepsOwnFailedRowWinsOverTheLambdaError() throws Exception {
        String state = """
                {"failed":true,"results":[{"step":"CreateLoan","status":"FAILED","durationMs":2,
                "message":"loan status expected ACTIVE, got OVERDUE","at":"2026-10-19T10:00:09.000Z"}]}""";
        history(lambdaFailed(1, "{\"errorMessage\":\"Cleanup failed: something else\"}"));
        described(execution(ExecutionStatus.FAILED, "uat-own-row").cause(state).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: CreateLoan  2026-10-19T10:00:09.000Z"), out());
        JsonNode json = reportJson("uat-own-row");
        assertEquals(3, json.get("schemaVersion").asInt());
        assertEquals("Needs a look", json.get("problems").get(0).get("tag").asText());
        assertEquals("\"Create loan\" failed", json.get("problems").get(0).get("title").asText());
        assertEquals(EXEC + "happy-20261019-100000", json.get("executionArn").asText());
        assertEquals("123456789012", json.get("account").asText());
        assertEquals("us-west-2", json.get("region").asText());
        assertEquals("{}", json.get("input").toString());
        assertEquals(Uat.VERSION, json.get("runnerVersion").asText());
        assertEquals(ReportMeta.Build.sdkVersion(SdkVersion.class), json.get("sdkVersion").asText());
        assertEquals(RunReport.SCOPE, json.get("scope").asText());
        assertEquals("lending-na-gamma.amazonservices.com", json.get("endpointHost").asText());
        assertEquals(0, json.get("elapsedSeconds").asInt());
        assertEquals("loan status expected ACTIVE, got OVERDUE", json.get("failure").get("message").asText());
        assertEquals("", json.get("failure").get("hint").asText());
        assertEquals(1, json.get("steps").size());
    }

    @Test
    void anAbortedCleanupIsNeverReportedClean() throws Exception {
        history();
        described(execution(ExecutionStatus.FAILED, "uat-red").cause("{\"applicationId\":\"app-1\"}").build(),
                execution(ExecutionStatus.ABORTED, "cleanup-x").build());

        assertEquals(1, uat.run(new String[] {"sfn-cleanup", config.toString(), "uat-red"}));

        assertTrue(out().contains("Verdict: CLEANUP FAILED  (ABORTED, cleanup-x)"), out());
        assertEquals("CLEANUP FAILED", reportJson("cleanup-x").get("verdict").asText());
    }

    @Test
    void theReportUsesTheDeployedStacksSettingsAndSaysWhenUatConfigDiffers() throws Exception {
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().outputs(outputs())
                        .parameters(Parameter.builder().parameterKey("ProductCode").parameterValue("OTHER_PRODUCT")
                                .build(), Parameter.builder().parameterKey("Endpoint").parameterValue("NA_TEST")
                                .build(), Parameter.builder().parameterKey("CodeKey").parameterValue("k").build())
                        .build()).build());
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! uat.config differs from the deployed stack (ProductCode)"), out());
        assertTrue(out().contains("▸ Running the LPG UAT on NA_TEST (YOUR_PARTNER_CODE, OTHER_PRODUCT)"), out());
        assertEquals("OTHER_PRODUCT", reportJson("uat-x").get("productCode").asText());
        assertEquals("k", reportJson("uat-x").get("codeKey").asText(), "the deployed jar, which uat.config lacks");
        assertFalse(out().contains("CodeKey"), out());
    }

    @Test
    void aRunIsRefusedWhileAnotherRunsOnTheSameSeller() throws Exception {
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenAnswer(call -> {
            ListExecutionsRequest request = call.getArgument(0);
            if (request.stateMachineArn().equals(machine("All"))) {
                return request.nextToken() == null
                        ? ListExecutionsResponse.builder().executions(running("uat-a")).nextToken("page-2").build()
                        : ListExecutionsResponse.builder().executions(running("uat-b"), running("uat-c")).build();
            }
            return ListExecutionsResponse.builder().build();
        });
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(call -> {
            String name = ((DescribeExecutionRequest) call.getArgument(0)).executionArn().replace(EXEC, "");
            String input = switch (name) {
                case "uat-a" -> "{\"merchantIndex\":2}";
                case "uat-b" -> "{\"merchantIndex\":1}";
                default -> "{}";
            };
            return execution(ExecutionStatus.RUNNING, name).input(input).build();
        });

        fails(2, "uat-c is still running on the same seller (merchantIndex=0), and two runs on one seller break"
                + " each other: wait for it (./uat.sh report uat-c), or use another merchantIndex", "sfn-run",
                config.toString());
        fails(2, "uat-b is still running on the same seller (merchantIndex=1)", "sfn-run", config.toString(), "merchantIndex=1");

        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
        ArgumentCaptor<ListExecutionsRequest> list = ArgumentCaptor.forClass(ListExecutionsRequest.class);
        verify(sfn, times(12)).listExecutions(list.capture()); // per run: each test machine, All's two pages
        assertEquals(List.of(SM, machine("AccountLock"), machine("Reject"), machine("Abandon"), machine("All"),
                machine("All")), list.getAllValues().subList(0, 6).stream().map(ListExecutionsRequest::stateMachineArn)
                .toList(), "every test's machine but the cleanup one");
        assertEquals(ExecutionStatus.RUNNING, list.getValue().statusFilter());
        assertEquals("page-2", list.getAllValues().get(5).nextToken());
    }

    @Test
    void aRunOnAnotherSellerStarts() throws Exception {
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(
                ListExecutionsResponse.builder().executions(running("uat-b")).build(),
                ListExecutionsResponse.builder().build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(
                execution(ExecutionStatus.RUNNING, "uat-b").input("{\"merchantIndex\":1}").build(),
                execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());
        history();

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));
        verify(sfn).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void theReportedRunnerVersionIsThePomsVersion() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        String project = pom.substring(pom.indexOf("<artifactId>lpg-uat-runner</artifactId>"));

        assertTrue(project.startsWith("<artifactId>lpg-uat-runner</artifactId>\n    <version>" + Uat.VERSION
                + "</version>"), project.substring(0, 80));
    }

    @Test
    void aRunStartedInTheSameSecondAsAnotherGetsASuffix() throws Exception {
        when(sfn.startExecution(any(StartExecutionRequest.class)))
                .thenThrow(ExecutionAlreadyExistsException.builder().message("Execution Already Exists").build())
                .thenAnswer(i -> started(i.getArgument(0)));
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn, times(2)).startExecution(start.capture());
        assertEquals("happy-20261019-100000", start.getAllValues().get(0).name());
        assertTrue(start.getAllValues().get(1).name().matches("happy-20261019-100000-[0-9a-f]{4}"),
                start.getAllValues().get(1).name());
        assertTrue(out().contains("✔ Started " + start.getAllValues().get(1).name()), out());
    }

    @Test
    void aRunIsNamedAfterItsTestSoTwoTestsNeverShareANameAndItsReportNamesIt() throws Exception {
        history();
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(call -> {
            String arn = ((DescribeExecutionRequest) call.getArgument(0)).executionArn();
            String machine = Uat.Deployed.machineOf(arn);
            return execution(ExecutionStatus.SUCCEEDED, arn.substring(arn.lastIndexOf(':') + 1)).executionArn(arn)
                    .output("All".equals(machine) ? ALL_PASSED_OUTPUT : List.of("Reject", "Abandon").contains(machine)
                            ? PASSED_OUTPUT.replace("StartHappy", "Start" + machine) : PASSED_OUTPUT).build();
        });
        Map<String, String> machines = new LinkedHashMap<>();
        for (TestCase test : TestCase.values()) {
            assertEquals(0, uat.run(new String[] {"sfn-run", config.toString(), test.testName()}),
                    test.testName() + ": " + err());
            ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
            verify(sfn, atLeastOnce()).startExecution(start.capture());
            StartExecutionRequest last = start.getValue();
            String tag = last.name().substring(0, last.name().length() - "-20261019-100000".length());
            assertEquals(test.testName(), tag);
            assertEquals(machine(test.machine()), last.stateMachineArn());
            assertEquals(test.testName(), reportJson(last.name()).get("test").asText(), "the report names it");
            machines.put(last.name(), last.stateMachineArn());
        }
        assertEquals(TestCase.values().length, machines.size(), "one name per test");
    }

    private static ExecutionListItem running(String name) {
        return ExecutionListItem.builder().name(name).executionArn(EXEC + name).build();
    }

    @Test
    void reportFilesAreOwnerOnly() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-x").output(PASSED_OUTPUT).build());

        uat.run(new String[] {"sfn-run", config.toString()});

        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(reports())));
        assertEquals("rw-------", PosixFilePermissions.toString(
                Files.getPosixFilePermissions(reports().resolve("uat-x.pdf"))));
        assertEquals("rw-------", PosixFilePermissions.toString(
                Files.getPosixFilePermissions(reports().resolve("uat-x.json"))));
    }

    @Test
    void aReportThatCannotBeBuiltKeepsTheExitCode() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-odd").output("{\"state\":{\"results\":\"x\"}}")
                .build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Verdict: PASSED  (SUCCEEDED, uat-odd)"), out());
        assertTrue(out().contains("! Report not built ("), out());
        outBytes.reset();
        described(execution(ExecutionStatus.ABORTED, "uat-odd-stop").cause("{\"results\":\"x\"}").build());
        history(exited(1, "CreateOffer", "{\"state\":{\"results\":\"x\"}}"));
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("! Report not built ("), out());
        assertTrue(out().contains("Clean up with ./uat.sh cleanup uat-odd-stop"), out());
        outBytes.reset();
        described(execution(ExecutionStatus.ABORTED, "uat-odd-in").cause("{\"results\":\"x\"}").build());
        history(entered(1, "CreateOffer"));
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("! The execution was ABORTED in CreateOffer: what it created may still be"), out());
    }

    @Test
    void reportNeedsNoSecretFile() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "cleanup-y").input("{\"mode\":\"cleanup\"}").build(),
                execution(ExecutionStatus.SUCCEEDED, "cleanup-y").output(PASSED_OUTPUT).build());
        Files.delete(dir.resolve("secret.json"));

        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "cleanup-y"}), err());
        assertEquals("PASSED", reportJson("cleanup-y").get("verdict").asText());
    }

    @Test
    void reportWaitsForAnExecutionAndWritesItsReport() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "cleanup-y").input("{\"mode\":\"cleanup\"}").build(),
                execution(ExecutionStatus.SUCCEEDED, "cleanup-y").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "cleanup-y"}));

        // On a test's machine an input's mode is not a cleanup: only the CleanupOnly machine's runs are.
        assertEquals("PASSED", reportJson("cleanup-y").get("verdict").asText());
        assertEquals("happy", reportJson("cleanup-y").get("test").asText());
        assertEquals(2, uat.run(new String[] {"sfn-report", config.toString()}));
    }

    @Test
    void reportShowsOnlyTheInputTheRunnerReads() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-c").input("{\"merchantIndex\":1,\"note\":\"x\"}").build(),
                execution(ExecutionStatus.SUCCEEDED, "uat-c").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "uat-c"}));

        assertEquals("{\"merchantIndex\":1}", reportJson("uat-c").get("input").toString());
    }

    @Test
    void reportSaysWhenTheStackChangedAfterTheExecutionStarted() throws Exception {
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().outputs(outputs())
                        .lastUpdatedTime(Instant.parse("2026-10-19T10:00:00Z")).build()).build());
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-old").startDate(Instant.parse("2026-10-19T09:00:00Z"))
                .input("{}").build(), execution(ExecutionStatus.SUCCEEDED, "uat-old").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "uat-old"}));

        assertTrue(out().contains("! The stack was updated after uat-old started"), out());
        outBytes.reset();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-new").startDate(Instant.parse("2026-10-19T11:00:00Z"))
                .input("{}").build(), execution(ExecutionStatus.SUCCEEDED, "uat-new").output(PASSED_OUTPUT).build());
        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "uat-new"}));
        assertFalse(out().contains("! The stack was updated"), out());
    }

    @Test
    void anotherStateMachinesExecutionIsRefused() throws Exception {
        fails(2, "arn:aws:states:us-west-2:123456789012:execution:ConnectionTest-lpg-uat-runner-other:uat-1 is not an"
                + " execution of this stack's tests' state machines (ConnectionTest-lpg-uat-runner-Happy, -AccountLock,"
                + " -Reject, -Abandon, -All, -CleanupOnly)", "sfn-report", config.toString(),
                "arn:aws:states:us-west-2:123456789012:execution:ConnectionTest-lpg-uat-runner-other:uat-1");
        // Nor a stage's own execution, nor a test of another stack whose name starts with this one's.
        for (String other : List.of(OFFER_CHILD, EXEC.replace("-Happy:", "-All-Happy:") + "uat-1")) {
            for (String command : List.of("sfn-report", "sfn-cleanup")) {
                fails(2, other + " is not an execution of this stack's tests' state machines", command,
                        config.toString(), other);
            }
        }
        verify(sfn, never()).describeExecution(any(DescribeExecutionRequest.class));
    }

    @Test
    void reportOfAFailedExecutionExitsOneAndEndsAtItsStop() throws Exception {
        Instant stop = Instant.parse("2026-10-19T09:59:00Z");
        history();
        described(execution(ExecutionStatus.FAILED, "uat-r").input("{}").build(),
                execution(ExecutionStatus.FAILED, "uat-r").cause("{\"results\":[]}").stopDate(stop).build());

        assertEquals(1, uat.run(new String[] {"sfn-report", config.toString(), "uat-r"}));
        assertEquals(stop.toString(), reportJson("uat-r").get("end").asText());
    }

    @Test
    void stillRunningAfterTheWaitExitsThree() throws Exception {
        history();
        described(execution(ExecutionStatus.RUNNING, "uat-slow").build());

        assertEquals(3, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Still running after 40 min"), out());
        assertTrue(out().contains("./uat.sh report uat-slow writes its report once it has finished."), out());
        assertEquals(Uat.WAIT.dividedBy(ExecutionWatcher.POLL), sleeps.size());
    }

    @Test
    void anAwsErrorWhileWaitingSaysTheExecutionKeepsRunningAndHowToFollowIt() throws Exception {
        history();
        when(sfn.describeExecution(any(DescribeExecutionRequest.class)))
                .thenReturn(execution(ExecutionStatus.RUNNING, "uat-x").build())
                .thenThrow(SdkClientException.create("The security token included in the request is expired"));

        assertEquals(3, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! Stopped waiting: AWS call failed: SdkClientException: The security token"), out());
        assertTrue(out().matches("(?s).*\n  (happy-[0-9-]+) was not stopped\\. Refresh your AWS credentials if they"
                + " expired, then \\./uat\\.sh report \\1 follows it and writes its report\\.\n.*"), out());
    }

    @Test
    void cleanupTakesIdsFromTheFailCauseAndWaits() throws Exception {
        String cause = """
                {"runId":"uat-red-0f0e","offerId":"offer-1","applicationId":"app-1","creditApprovalId":"ca-1",
                "repaymentScheduleId":"rs-1","failed":true}""";
        history();
        described(execution(ExecutionStatus.FAILED, "uat-red").cause(cause).build(),
                execution(ExecutionStatus.SUCCEEDED, "cleanup-x")
                        .output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-cleanup", config.toString(), "uat-red"}));

        ArgumentCaptor<DescribeExecutionRequest> describe = ArgumentCaptor.forClass(DescribeExecutionRequest.class);
        // The name looked up on each test's machine, then the cleanup it started.
        verify(sfn, times(TestCase.MACHINES.size() + 1)).describeExecution(describe.capture());
        assertEquals(EXEC + "uat-red", describe.getAllValues().get(0).executionArn());
        ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(start.capture());
        assertEquals("cleanup-20261019-100000", start.getValue().name());
        assertEquals(Map.of("runId", "uat-red-0f0e", "offerId", "offer-1", "applicationId",
                "app-1", "creditApprovalId", "ca-1", "repaymentScheduleId", "rs-1"),
                Support.mapper().readValue(start.getValue().input(), Map.class));
        assertTrue(out().contains("▸ Cleaning up after uat-red: runId, offerId, applicationId, creditApprovalId,"
                + " repaymentScheduleId"), out());
        assertTrue(out().contains("Verdict: CLEAN  (SUCCEEDED, cleanup-x)"), out());
    }

    @Test
    void cleanupOfAStoppedExecutionTakesIdsFromTheLastFinishedTask() throws Exception {
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenReturn(
                GetExecutionHistoryResponse.builder().events(
                        exited(1, "CreateApplication", "{\"state\":{\"offerId\":\"o\",\"applicationId\":\"a\"}}"),
                        waitEntered(4, "WaitAfterLoan"))
                        .nextToken("page-2").build(),
                GetExecutionHistoryResponse.builder().events(
                        exited(2, "CreateCreditApproval", "{\"state\":{\"applicationId\":\"a\",\"creditApprovalId\":"
                                + "\"ca\"}}"), exited(3, "Odd", "{}")).build());
        described(execution(ExecutionStatus.ABORTED, "uat-stopped").build());

        Map<String, Object> ids = uat.cleanupIds(EXEC + "uat-stopped");

        assertEquals(Map.of("applicationId", "a", "creditApprovalId", "ca"), ids);
        ArgumentCaptor<GetExecutionHistoryRequest> pages = ArgumentCaptor.forClass(GetExecutionHistoryRequest.class);
        verify(sfn, times(2)).getExecutionHistory(pages.capture());
        assertEquals("page-2", pages.getAllValues().get(1).nextToken());
    }

    @Test
    void cleanupKeepsALockTheRunAskedForAndDropsBlankIds() throws Exception {
        history();
        described(execution(ExecutionStatus.FAILED, "uat-lock").cause("{\"runId\":\"r\",\"loanId\":\" \","
                + "\"applicationId\":\"a\",\"accountLockRequired\":true}").build());
        assertEquals(Map.of("runId", "r", "applicationId", "a", "accountLockRequired", true),
                uat.cleanupIds(EXEC + "uat-lock"));

        described(execution(ExecutionStatus.FAILED, "uat-nolock").cause("{\"applicationId\":\"a\","
                + "\"accountLockRequired\":false}").build());
        assertEquals(Map.of("applicationId", "a"), uat.cleanupIds(EXEC + "uat-nolock"));

        described(execution(ExecutionStatus.FAILED, "uat-blank").cause("{\"loanId\":\" \"}").build());
        assertEquals(Map.of(), uat.cleanupIds(EXEC + "uat-blank"));
    }

    @Test
    void aValueTheStateMachineWouldMisreadStopsTheRunBeforeItStarts() throws Exception {
        fails(2, "Invalid run option: scenario (happy, reject, abandon or all)", "sfn-run", config.toString(),
                "scenario=Reject");
        fails(2, "Invalid run option: includeRepayments", "sfn-run", config.toString(), "includeRepayments=True");
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void cleanupRefusesAnExecutionThatIsStillRunning() throws Exception {
        described(execution(ExecutionStatus.RUNNING, "uat-live").build());

        fails(2, "uat-live is still running: wait for it (./uat.sh report uat-live) or stop it, then clean up",
                "sfn-cleanup", config.toString(), EXEC + "uat-live");
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void cleanupWithNoIdsSaysSoAndStartsNothing() throws Exception {
        history(exited(1, "Preflight", "{\"state\":{\"runId\":\"r\",\"repaymentScheduleId\":\"rs\"}}"));
        described(execution(ExecutionStatus.FAILED, "uat-early")
                .cause("{\"runId\":\"r\"}").output("{\"state\":{}}").build());

        assertEquals(0, uat.run(new String[] {"sfn-cleanup", config.toString(), EXEC + "uat-early"}));

        assertTrue(out().contains("Nothing to clean: uat-early left no offer, application, account lock, credit"
                + " approval or loan."), out());
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void anOfferAloneIsCleanedUpItMayHaveAnApplicationTheRunNeverSaw() throws Exception {
        history();
        described(execution(ExecutionStatus.FAILED, "uat-app").cause("{\"offerId\":\"o\"}").build());

        assertEquals(Map.of("offerId", "o"), uat.cleanupIds(EXEC + "uat-app"));
    }

    @Test
    void checkWithSkipSecretNeedsNoSecretFileButStillChecksOneThatExists() throws Exception {
        Files.delete(dir.resolve("secret.json"));
        assertEquals(0, uat.run(new String[] {"check", config.toString(), Uat.SKIP_SECRET}), err());
        assertTrue(out().startsWith("Config:\n"), out());
        assertTrue(out().strip().endsWith(Uat.SECRET_NOT_CHECKED), out());
        // The rest is still checked: a bad run setting is refused.
        Files.writeString(config, Files.readString(config) + "pricing=FOO\n");
        fails(2, "Invalid uat.config setting: pricing (APR or REPAYMENT_RATE)", "check", config.toString(),
                Uat.SKIP_SECRET);
        // A secret file that exists is checked as before.
        UatConfigs.write(dir, FAKE_TOKEN);
        Files.writeString(dir.resolve("secret.json"), "{\"awsAccessKey\":\"fake-value\",\"apiKey\":\" \"}");
        errBytes.reset();
        outBytes.reset();
        assertEquals(2, uat.run(new String[] {"check", config.toString(), Uat.SKIP_SECRET}));
        assertEquals("Secret is missing required text field: awsSecretKey (with SKIP_SECRET=1, fix or delete"
                + " secret.json: a secret file that exists is still checked, since run reads its tokens)", err().trim());
        assertFalse(out().contains(Uat.SECRET_NOT_CHECKED), out());
        // Any other argument is a usage error.
        errBytes.reset();
        assertEquals(2, uat.run(new String[] {"check", config.toString(), "--skip"}));
        assertTrue(err().startsWith(Uat.USAGE), err());
    }

    @Test
    void checkMasksTokensAndNamesMissingSecretKeys() throws Exception {
        assertEquals(0, uat.run(new String[] {"check", config.toString()}));
        assertTrue(out().startsWith("Config:\n"), out());
        assertTrue(out().contains("merchantTokens   (2 in the secret file, hidden)"), out());
        assertTrue(out().contains("✔ Secret file secret.json is valid (values not shown)"), out());
        assertFalse(out().contains(FAKE_TOKEN));
        Files.delete(dir.resolve("secret.json"));
        fails(2, "No secret file at " + dir.resolve("secret.json") + ": secretFile is required; create it from"
                + " secret.json.example (see docs/secret-file.md); or, to keep the keys only in Secrets Manager, run"
                + " SKIP_SECRET=1 ./uat.sh deploy (and check)", "check", config.toString());
        errBytes.reset();

        Files.writeString(dir.resolve("secret.json"), "{\"awsAccessKey\":\"fake-value\",\"apiKey\":\" \"}");
        assertEquals(2, uat.run(new String[] {"check", config.toString()}));
        assertEquals("Secret is missing required text field: awsSecretKey", err().trim());
        assertFalse(out().contains("fake-value") || err().contains("fake-value"));

        Map<String, Object> fields = new LinkedHashMap<>(FakeSecrets.fields());
        fields.put("signingPrivateKey", "-----BEGIN RSA PRIVATE KEY-----\nFAKE-signingPrivateKey\n");
        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(fields));
        errBytes.reset();
        assertEquals(2, uat.run(new String[] {"check", config.toString()}));
        assertTrue(err().contains("signingPrivateKey is a PKCS#1 key (BEGIN RSA ...): convert it with openssl pkcs8"
                + " -topk8 -nocrypt"), err());
        FakeSecrets.assertNoSecretValues(out() + err());

        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json());
        fails(2, "Secret field signingPrivateKey is not a key the SDK can read", "check", config.toString());
        Files.writeString(dir.resolve("secret.json"), secretWithoutTokens());
        fails(2, "The secret has no merchantTokens: add", "check", config.toString());
        FakeSecrets.assertNoSecretValues(out() + err());
    }

    @Test
    void usageConfigAndAwsErrorsAreReported() throws Exception {
        fails(2, Uat.USAGE, "check");
        fails(2, Uat.USAGE, "bogus", config.toString());
        fails(2, "Usage: ./uat.sh cleanup <executionName|executionArn|LPG id|seller N> [--yes]", "sfn-cleanup",
                config.toString());
        fails(2, "Run option 1 is not key=value", "sfn-run", config.toString(), "happy", "notkeyvalue");
        String tests = " (tests: happy, account-lock, account-lock-full, repayments, reject, abandon, all; run options"
                + " are key=value; see ./uat.sh help run)";
        fails(2, "Unknown test: lock" + tests, "sfn-run", config.toString(), "lock");
        fails(2, "Unknown test: account-lock-ful" + tests, "sfn-run", config.toString(), "account-lock-ful");
        fails(2, "Unknown test: " + "x".repeat(40) + tests, "sfn-run", config.toString(), "x".repeat(40));
        // Only a word that looks like a test name is shown back: lower case and '-', at most 40, not a token.
        for (String hidden : List.of("AccountLock", "FAKE-apiKey", "merchantIndex1", "a_b", "x".repeat(41),
                FAKE_TOKEN)) {
            fails(2, "Unknown test: (not shown)" + tests, "sfn-run", config.toString(), hidden);
        }
        UatConfigs.write(dir, "secret-token-word");
        fails(2, "Unknown test: (not shown)" + tests, "sfn-run", config.toString(), "secret-token-word");
        assertFalse(err().contains("secret-token-word"), err());
        Files.delete(dir.resolve("secret.json"));
        fails(2, "Give one test, before the run options: ./uat.sh run [test] [key=value ...]", "sfn-run",
                config.toString(), "merchantIndex=0", "account-lock");
        fails(2, "Give one test, before the run options", "sfn-run", config.toString(), "happy", "reject");
        fails(2, "Invalid run option: merchantIndex", "sfn-run", config.toString(),
                "merchantIndex=99999999999999999999");
        fails(2, "Unknown run option: skipReport (run options:", "sfn-run", config.toString(), "skipReport=true");
        fails(2, "No such file: ", "check", dir.resolve("missing.config").toString());
        fails(2, "Cannot read file: IOException", "check", dir.toString());
        fails(2, "Cannot read " + config.resolve("uat.config") + ": FileSystemException", "check",
                config.resolve("uat.config").toString());

        Files.writeString(dir.resolve("secret.json"), "[1]");
        fails(2, "Secret must be one JSON object with the fields in docs/secret-file.md", "check", config.toString());
        Files.writeString(dir.resolve("secret.json"), "{not json");
        fails(2, "Secret is not valid JSON", "check", config.toString());

        when(cfn.describeStacks(any(DescribeStacksRequest.class)))
                .thenThrow(CloudFormationException.builder().message("Stack with id x does not exist").build())
                .thenReturn(DescribeStacksResponse.builder().stacks(Stack.builder().build()).build());
        fails(2, "Stack lpg-uat-runner not found in us-west-2: run ./uat.sh deploy first", "sfn-run",
                config.toString());
        fails(2, "has no StateMachineArn output; run ./uat.sh deploy first", "sfn-run", config.toString());
    }

    /** Runs {@code args} with a fresh error buffer: exit {@code code}, and stderr contains {@code message}. */
    private void fails(int code, String message, String... args) throws Exception {
        errBytes.reset();
        assertEquals(code, uat.run(args), err());
        assertTrue(err().contains(message), err());
    }

    @Test
    void taskFailuresAndUnnamedLambdaErrorsAreShown() throws Exception {
        HistoryEvent taskFailed = HistoryEvent.builder().id(1L).type(HistoryEventType.TASK_FAILED)
                .timestamp(Instant.parse("2026-10-19T10:00:03Z"))
                .taskFailedEventDetails(TaskFailedEventDetails.builder().error("States.Timeout").build()).build();
        history(taskFailed, lambdaFailed(2, "{\"errorMessage\":\"Something odd happened\"}"));
        described(execution(ExecutionStatus.TIMED_OUT, "uat-t").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("✘ States.Timeout  at 2026-10-19T10:00:03.000Z"), out());
        assertTrue(out().contains("Failed at: Run  2026-10-12T09:38:47.312Z\n  Err"), out());
        history(HistoryEvent.builder().id(1L).type(HistoryEventType.LAMBDA_FUNCTION_SCHEDULE_FAILED)
                .timestamp(Instant.parse("2026-10-19T10:00:04Z")).lambdaFunctionScheduleFailedEventDetails(
                        LambdaFunctionScheduleFailedEventDetails.builder().error("Lambda.ResourceNotFound").build())
                .build());
        described(execution(ExecutionStatus.FAILED, "uat-s").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("✘ Lambda.ResourceNotFound  at 2026-10-19T10:00:04.000Z"), out());
    }

    @Test
    void anEventIsPrintedOnceThoughEveryPollReadsTheWholeHistory() throws Exception {
        history(exited(1, "CreateOffer", "{\"state\":{\"results\":[{\"step\":\"CreateOffer\",\"status\":"
                + "\"SUCCEEDED\"}],\"offerId\":\"o-1\"}}"));
        described(execution(ExecutionStatus.RUNNING, "uat-twice").build(),
                execution(ExecutionStatus.SUCCEEDED, "uat-twice").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals(1, out().split("✔ CreateOffer", -1).length - 1, out());
    }

    @Test
    void aStartThatFailsSaysHowToFindTheRunIfItStartedAnyway() throws Exception {
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenThrow(SdkClientException.create("timed out"));

        assertEquals(2, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().matches("(?s).*! Starting (happy-[0-9-]+) failed; if it started anyway, \\./uat\\.sh report"
                + " \\1 finds it.*"), out());
    }

    @Test
    void anUnexpectedErrorExitsTwoAndNamesOnlyItsClass() throws Exception {
        Uat broken = new Uat(new Uat.Io(InputStream.nullInputStream(), stream(outBytes), stream(errBytes)), () -> {
            throw new IllegalStateException("fake-detail-do-not-print");
        }, clock, d -> { }, dir.resolve("reports"));

        assertEquals(2, broken.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(err().contains("Internal error: IllegalStateException (a bug in the tool"), err());
        assertFalse(err().contains("fake-detail"), err());
    }

    @Test
    void aLambdaErrorThatIsNotTheRunnersShowsItsClassOnly() throws Exception {
        history(lambdaFailed(1, "{\"errorType\":\"java.lang.ExceptionInInitializerError\","
                + "\"errorMessage\":\"fake-payload-do-not-print\"}"));
        described(execution(ExecutionStatus.FAILED, "uat-e").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("ExceptionInInitializerError (message not shown; see the runner's log group)"),
                out());
        assertFalse(out().contains("fake-payload"), out());
        assertEquals("Err", ExecutionWatcher.lambdaMessage(ExecutionWatcher.parse(
                "{\"errorMessage\":\"any text\"}"), "Err"));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {"SUCCEEDED, PASSED, PASSED", "SUCCEEDED, CLEAN, CLEAN",
        "SUCCEEDED, NULL, PASSED", "SUCCEEDED, FAILED, FAILED", "FAILED, PASSED, FAILED", "ABORTED, CLEAN, FAILED",
        "FAILED, CLEANUP FAILED, CLEANUP FAILED", "FAILED, NULL, FAILED"})
    void verdictNeverDisagreesWithTheExecution(String execution, String report, String verdict) {
        assertEquals(verdict, Uat.verdict(execution, report));
    }

    @Test
    void aHistoryWithoutAStageIsNotFollowedFurtherNorSaidToLoseOne() throws Exception {
        // The single state machine's shape: Lambda tasks only, and a failure caught into CleanupAfterError.
        String rows = "{\"results\":[{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\",\"durationMs\":500}]}";
        history(entered(1, "CreateOffer"), lambdaFailed(2, "{\"errorType\":\"java.lang.OutOfMemoryError\"}"),
                entered(3, "CleanupAfterError"), exited(4, "CleanupAfterError", "{\"state\":" + rows + "}"));
        described(execution(ExecutionStatus.FAILED, "uat-single").cause(rows).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        assertTrue(out.contains("Failed at: CreateOffer"), out);
        assertFalse(out.contains("! A stage's own execution"), out);
        assertFalse(out.contains("is still running after its test ended"), out);
        assertTrue(sleeps.isEmpty(), "no stage to wait for: " + sleeps);
    }

    @Test
    void aStopAfterABoxStartedItsStageNamesNoStep() throws Exception {
        // The box's own name is not a step: until the stage's first step starts, a stop is in no step.
        history(entered(1, "Offer"), taskScheduled(2, "states"));
        described(execution(ExecutionStatus.ABORTED, "uat-box-stop").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was ABORTED: what it created may still be open"), out());
    }

    static final String CHILD = "arn:aws:states:us-west-2:123456789012:execution:"
            + "ConnectionTest-lpg-uat-runner-CreditApprovalAndLoan:run-loan-happy";

    static HistoryEvent taskScheduled(long id, String resourceType) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.TASK_SCHEDULED)
                .timestamp(Instant.parse("2026-10-19T10:00:01Z"))
                .taskScheduledEventDetails(TaskScheduledEventDetails.builder().resourceType(resourceType)
                        .resource("startExecution.sync:2").region("us-west-2").parameters("{}").build()).build();
    }

    static HistoryEvent taskSubmitted(long id, String resourceType, String output) {
        return HistoryEvent.builder().id(id).type(HistoryEventType.TASK_SUBMITTED)
                .timestamp(Instant.parse("2026-10-19T10:00:01Z"))
                .taskSubmittedEventDetails(TaskSubmittedEventDetails.builder().resourceType(resourceType)
                        .resource("startExecution.sync:2").output(output).build()).build();
    }

    static HistoryEvent ended(long id, HistoryEventType type) {
        return HistoryEvent.builder().id(id).type(type).timestamp(Instant.parse("2026-10-19T10:00:09Z")).build();
    }

    /** A parent that runs the credit-approval stage as a child; the child's history grows by one list per read. */
    private void parentAndChild(List<HistoryEvent> parent, List<List<HistoryEvent>> child) {
        int[] reads = {0};
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenAnswer(i -> {
            if (!CHILD.equals(((GetExecutionHistoryRequest) i.getArgument(0)).executionArn())) {
                return GetExecutionHistoryResponse.builder().events(parent).build();
            }
            return GetExecutionHistoryResponse.builder().events(child.get(Math.min(reads[0]++, child.size() - 1)))
                    .build();
        });
    }

    /** A test that runs the credit-approval stage; its box's task fails when it leaves through its Catch. */
    private static List<HistoryEvent> parentOfLoanStage(String stageOutput) {
        return parentOfLoanStage(stageOutput, stageOutput.contains("\"error\"") ? HistoryEventType.TASK_FAILED
                : HistoryEventType.TASK_SUCCEEDED);
    }

    /** As above, its box's task ending in {@code taskEnd}. */
    private static List<HistoryEvent> parentOfLoanStage(String stageOutput, HistoryEventType taskEnd) {
        return List.of(entered(1, "Preflight"), exited(2, "Preflight", "{\"state\":{\"results\":[{\"step\":"
                + "\"Preflight\",\"status\":\"SUCCEEDED\",\"durationMs\":100}]}}"),
                entered(3, "Credit approval and loan"), taskScheduled(4, "states"),
                taskSubmitted(5, "states", "{\"ExecutionArn\":\"" + CHILD + "\"}"),
                taskEnded(6, taskEnd, taskEnd == HistoryEventType.TASK_SUCCEEDED ? null : "States.TaskFailed"),
                exited(7, "Credit approval and loan", stageOutput));
    }

    private static final String CA_STATE = "{\"state\":{\"creditApprovalId\":\"ca-1\",\"results\":[{\"step\":"
            + "\"CreateCreditApproval\",\"status\":\"SUCCEEDED\",\"durationMs\":2000}]}}";
    private static final String LOAN_STATE = "{\"state\":{\"creditApprovalId\":\"ca-1\",\"loanId\":\"loan-1\","
            + "\"results\":[{\"step\":\"CreateLoan\",\"status\":\"SUCCEEDED\",\"durationMs\":3000}]}}";

    @Test
    void aStagesChildExecutionIsFollowedAndEachStepPrintsOnce() throws Exception {
        parentAndChild(parentOfLoanStage(LOAN_STATE), List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                waitEntered(2, "WaitAfterCreditApproval"), exited(3, "CreateLoan", LOAN_STATE),
                ended(4, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.SUCCEEDED, "uat-nest").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        assertTrue(out.contains(row("✔", "Preflight", "0.1", "").stripTrailing() + "\n"
                + row("✔", "CreateCreditApproval", "2.0", "creditApprovalId=ca-1") + "\n"
                + "  … waiting (credit approval settles)\n"
                + row("✔", "CreateLoan", "3.0", "loanId=loan-1") + "\n"), out);
        assertEquals(1, out.split("CreateLoan", -1).length - 1, "the stage's box prints no line of its own: " + out);
        assertTrue(sleeps.isEmpty(), "the child had ended: " + sleeps);
        assertFalse(out.contains("! A stage's own execution"), "a stage that succeeded lost nothing: " + out);
        assertFalse(out.contains("is still running after its test ended"), out);
    }

    @Test
    void aStepThatPassesThroughInAStagePrintsNothingAcrossPolls() throws Exception {
        String green = "{\"results\":[{\"step\":\"Preflight\",\"status\":\"SUCCEEDED\",\"durationMs\":100}]}";
        String red = "{\"failed\":true,\"results\":[{\"step\":\"Preflight\",\"status\":\"SUCCEEDED\","
                + "\"durationMs\":100},{\"step\":\"CreateCreditApproval\",\"status\":\"FAILED\",\"durationMs\":2000,"
                + "\"message\":\"credit approval declined\",\"at\":\"2026-10-19T10:00:05.123Z\"}]}";
        List<HistoryEvent> parent = List.of(entered(1, "Preflight", "{\"state\":{\"results\":[]}}"),
                exited(2, "Preflight", "{\"state\":" + green + "}"),
                entered(3, "Credit approval and loan", "{\"state\":" + green + "}"), taskScheduled(4, "states"),
                taskSubmitted(5, "states", "{\"ExecutionArn\":\"" + CHILD + "\"}"),
                exited(6, "Credit approval and loan", "{\"state\":" + red + "}"));
        List<HistoryEvent> child = List.of(entered(1, "CreateCreditApproval", "{\"state\":" + green + "}"),
                exited(2, "CreateCreditApproval", "{\"state\":" + red + "}"),
                entered(3, "CreateLoan", "{\"state\":" + red + "}"), exited(4, "CreateLoan", "{\"state\":" + red + "}"),
                ended(5, HistoryEventType.EXECUTION_SUCCEEDED));
        // The child's history grows between the test's polls: its pass-through step comes in the second.
        parentAndChild(parent, List.of(child.subList(0, 2), child));
        described(execution(ExecutionStatus.RUNNING, "uat-through").build(),
                execution(ExecutionStatus.FAILED, "uat-through").cause(red).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        String out = out();
        assertFalse(out.contains("CreateLoan"), "it added no row: " + out);
        assertEquals(1, out.split("\n  ✘ CreateCreditApproval", -1).length - 1, out);
        assertEquals(1, out.split("\n  ✔ Preflight", -1).length - 1, out);
    }

    @Test
    void aStageIsLostOnlyWhenItsBoxLeavesThroughItsCatchAfterStartingIt() throws Exception {
        // The test failed after a stage that succeeded: nothing was lost.
        List<HistoryEvent> parent = new ArrayList<>(parentOfLoanStage(LOAN_STATE));
        parent.add(ended(8, HistoryEventType.EXECUTION_FAILED));
        parentAndChild(parent, List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                exited(2, "CreateLoan", LOAN_STATE), ended(3, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.FAILED, "uat-later").cause("{\"results\":[]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertFalse(out().contains("! A stage's own execution"), out());

        // The box decides, not the stage's own end: here a box that left without an error, though its stage's history
        // ends otherwise.
        outBytes.reset();
        parentAndChild(parentOfLoanStage(LOAN_STATE), List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                ended(2, HistoryEventType.EXECUTION_TIMED_OUT))));
        described(execution(ExecutionStatus.FAILED, "uat-box-ok").cause("{\"results\":[]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertFalse(out().contains("! A stage's own execution"), out());

        // A step's Lambda error that the stage's own Catch took: the stage succeeded with its ids and an "error",
        // and its box's task succeeded, so nothing was lost.
        outBytes.reset();
        String caught = "{\"state\":{\"creditApprovalId\":\"ca-1\",\"failed\":true,\"results\":[]},\"error\":"
                + "{\"Error\":\"Sandbox.Timedout\"}}";
        parentAndChild(parentOfLoanStage(caught, HistoryEventType.TASK_SUCCEEDED), List.of(List.of(
                exited(1, "CreateCreditApproval", CA_STATE), ended(2, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.FAILED, "uat-caught-in-stage").cause("{\"results\":[]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertFalse(out().contains("! A stage's own execution"), out());

        // Waiting on the stage failed once, and the box's retry (same name, same input) followed it to its end: the
        // task succeeded, so the box passed on the stage's own state.
        outBytes.reset();
        parentAndChild(List.of(entered(1, "Credit approval and loan"), taskScheduled(2, "states"),
                taskSubmitted(3, "states", "{\"ExecutionArn\":\"" + CHILD + "\"}"),
                taskEnded(4, HistoryEventType.TASK_FAILED, "StepFunctions.AWSStepFunctionsException"),
                taskScheduled(5, "states"), taskSubmitted(6, "states", "{\"ExecutionArn\":\"" + CHILD + "\"}"),
                taskEnded(7, HistoryEventType.TASK_SUCCEEDED, null), exited(8, "Credit approval and loan", LOAN_STATE),
                ended(9, HistoryEventType.EXECUTION_FAILED)), List.of(List.of(exited(1, "CreateLoan", LOAN_STATE),
                ended(2, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.FAILED, "uat-retry-ok").cause("{\"results\":[]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertFalse(out().contains("! A stage's own execution"), out());

        // The stage succeeded but its box failed after it (a retried start found its name taken): the ids it made are
        // not in the state the box passed on.
        outBytes.reset();
        parentAndChild(parentOfLoanStage("{\"state\":{\"results\":[]},\"error\":{\"Error\":"
                + "\"StepFunctions.ExecutionAlreadyExistsException\"}}"), List.of(List.of(
                        exited(1, "CreateCreditApproval", CA_STATE), ended(2, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.FAILED, "uat-taken").cause("{\"results\":[]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("! A stage's own execution was stopped or failed, or its box failed after"
                + " starting it, so this run's cleanup may have missed what that stage created. Clean up with"
                + " ./uat.sh cleanup uat-taken"), out());

        // In All, a box whose earlier pass started its stage, and whose next pass failed to start one: nothing ran.
        outBytes.reset();
        String happy = "{\"runId\":\"r-happy\",\"results\":[]}";
        List<HistoryEvent> all = new ArrayList<>(box(1, "Offer", OFFER_CHILD, happy, false));
        all.addAll(List.of(entered(6, "Offer"), taskScheduled(7, "states"), taskEnded(8, HistoryEventType.TASK_FAILED,
                "StepFunctions.ExecutionLimitExceededException"), exited(9, "Offer", "{\"state\":" + happy
                + ",\"error\":{\"Error\":\"StepFunctions.ExecutionLimitExceededException\"}}")));
        histories(all, Map.of(OFFER_CHILD, List.of(exited(1, "CreateOffer", "{\"state\":" + happy + "}"),
                ended(2, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.FAILED, "uat-unstarted").cause(happy).build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertFalse(out().contains("! A stage's own execution"), out());
        assertTrue(out().contains("Failed at: Offer"), out());
    }

    @Test
    void aBoxWhoseTaskTimedOutAfterStartingItsStageLosesIt() throws Exception {
        List<HistoryEvent> parent = new ArrayList<>(parentOfLoanStage("{}").subList(0, 5));
        parent.add(HistoryEvent.builder().id(6L).type(HistoryEventType.TASK_TIMED_OUT)
                .timestamp(Instant.parse("2026-10-19T10:00:05Z"))
                .taskTimedOutEventDetails(TaskTimedOutEventDetails.builder().error("States.Timeout").build()).build());
        parent.add(exited(7, "Credit approval and loan", "{\"state\":{\"results\":[]},\"error\":{\"Error\":"
                + "\"States.Timeout\"}}"));
        parentAndChild(parent, List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                ended(2, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-box-timeout").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! A stage's own execution was stopped or failed"), out());
        assertTrue(out().contains("Failed at: Credit approval and loan"), out());
    }

    @Test
    void aLostStageIsSaidThoughTheReportCannotBeBuilt() throws Exception {
        parentAndChild(parentOfLoanStage("{\"error\":{}}"), List.of(List.of(
                exited(1, "CreateCreditApproval", CA_STATE), ended(2, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-odd-lost").cause("{\"results\":\"x\"}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! Report not built ("), out());
        assertTrue(out().contains("! A stage's own execution was stopped or failed, or its box failed after"
                + " starting it, so this run's cleanup may have missed what that stage created. Clean up with"
                + " ./uat.sh cleanup uat-odd-lost"), out());
    }

    @Test
    void aTestStartedElsewhereIsReportedWithTheSettingsItsMachineRanWith() throws Exception {
        history();
        String passed = "{\"state\":{\"results\":[{\"step\":\"StartReject\",\"status\":\"SUCCEEDED\"},"
                + "{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\",\"message\":\"clean\"}]}}";
        String reject = machine("Reject").replace(":stateMachine:", ":execution:") + ":console-1";
        described(execution(ExecutionStatus.SUCCEEDED, "console-1").input("{\"merchantIndex\":1}").build(),
                execution(ExecutionStatus.SUCCEEDED, "console-1").output(passed).build());

        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), reject}));

        assertTrue(out().contains("Verdict: PASSED  (SUCCEEDED, console-1)"), out());
        assertTrue(out().contains("Scenarios: reject PASSED\n"), out());
        assertFalse(out().contains("happy"), "the Reject test runs reject alone: " + out());
        assertEquals(Support.mapper().readTree("{\"merchantIndex\":1,\"scenario\":\"reject\"}"),
                reportJson("console-1").get("input"));
    }

    @Test
    void aStageThatHasEndedIsReadOnceThoughItsTestPollsOn() throws Exception {
        parentAndChild(parentOfLoanStage(LOAN_STATE), List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                exited(2, "CreateLoan", LOAN_STATE), ended(3, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.RUNNING, "uat-poll").build(),
                execution(ExecutionStatus.RUNNING, "uat-poll").build(),
                execution(ExecutionStatus.SUCCEEDED, "uat-poll").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));

        ArgumentCaptor<GetExecutionHistoryRequest> reads = ArgumentCaptor.forClass(GetExecutionHistoryRequest.class);
        verify(sfn, atLeastOnce()).getExecutionHistory(reads.capture());
        assertEquals(1, reads.getAllValues().stream().filter(r -> CHILD.equals(r.executionArn())).count(),
                "its history can't change once it has ended");
        assertTrue(reads.getAllValues().stream().filter(r -> !CHILD.equals(r.executionArn())).count() >= 3,
                "the test's own, each poll");
    }

    @Test
    void aStageStoppedOnItsOwnIsNamedAndCleanupFindsTheIdsItMade() throws Exception {
        String before = "{\"runId\":\"r-happy\",\"offerId\":\"o-1\",\"applicationId\":\"a-1\","
                + "\"accountLockRequired\":false}";
        String inStage = "{\"state\":{\"runId\":\"r-happy\",\"offerId\":\"o-1\",\"applicationId\":\"a-1\","
                + "\"accountLockRequired\":true,\"creditApprovalId\":\"ca-1\",\"results\":[{\"step\":\"CreateCreditApproval\","
                + "\"status\":\"SUCCEEDED\",\"durationMs\":2000}]}}";
        String earlier = "{\"state\":{\"runId\":\"r\",\"loanId\":\"l-9\",\"results\":[]}}";
        // The test's box leaves through its Catch with the state from before the stage, then cleans up with it.
        List<HistoryEvent> parent = new ArrayList<>(parentOfLoanStage("{\"state\":" + before + ",\"error\":"
                + "{\"Error\":\"States.TaskFailed\",\"Cause\":\"{}\"}}"));
        parentAndChild(parent, List.of(List.of(exited(1, "CreateCreditApproval", inStage),
                exited(2, "Other", earlier), ended(3, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-lost").cause(before).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! A stage's own execution was stopped or failed, or its box failed after"
                + " starting it, so this run's cleanup may have missed what that stage created. Clean up with"
                + " ./uat.sh cleanup uat-lost"), out());
        // The ids the stage made join the ones the run kept, with the lock it found required (so cleanup looks for
        // a lock whose id the stage never handed back); an earlier scenario's are not taken.
        assertEquals(Map.of("runId", "r-happy", "offerId", "o-1", "applicationId", "a-1", "creditApprovalId", "ca-1",
                "accountLockRequired", true), uat.cleanupIds(EXEC + "uat-lost"));
    }

    @Test
    void aBoxLeftThroughItsCatchKeepsItsStagesOwnStateForTheReport() throws Exception {
        String before = "{\"runId\":\"r-happy\",\"offerId\":\"o-1\",\"results\":[]}";
        parentAndChild(parentOfLoanStage("{\"state\":" + before + ",\"error\":{\"Error\":\"States.TaskFailed\"}}"),
                List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                        ended(2, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.ABORTED, "uat-caught").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        JsonNode json = reportJson("uat-caught");
        assertEquals("CreateCreditApproval", json.get("steps").get(0).get("name").asText(),
                "the stage's newer state, not the one from before it: " + json);
        assertTrue(out().contains("! The execution was ABORTED"), out());
        assertFalse(out().contains("! A stage's own execution"), "a stopped run's own hint says to clean up: " + out());
    }

    @Test
    void aStopThatLandsInAChildsWaitIsNamedAndCleanupFindsTheChildsIds() throws Exception {
        parentAndChild(parentOfLoanStage("{}").subList(0, 5), List.of(
                List.of(exited(1, "CreateCreditApproval", CA_STATE), waitEntered(2, "WaitAfterCreditApproval")),
                List.of(exited(1, "CreateCreditApproval", CA_STATE), waitEntered(2, "WaitAfterCreditApproval"),
                        ended(3, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.ABORTED, "uat-stop").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! The execution was ABORTED in WaitAfterCreditApproval"), out());
        assertEquals(List.of(ExecutionWatcher.POLL), sleeps, "it waited for the stop to reach the child");
        assertEquals(Map.of("creditApprovalId", "ca-1"), uat.cleanupIds(EXEC + "uat-stop"));
    }

    static final String OFFER_CHILD = "arn:aws:states:us-west-2:123456789012:execution:"
            + "ConnectionTest-lpg-uat-runner-Stage-Offer:run-happy-offer";
    static final String REJECT_OFFER_CHILD = "arn:aws:states:us-west-2:123456789012:execution:"
            + "ConnectionTest-lpg-uat-runner-Stage-Offer:run-all-offer-reject";

    /** The test's history, and each child execution's by its ARN. */
    private void histories(List<HistoryEvent> parent, Map<String, List<HistoryEvent>> children) {
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenAnswer(i -> GetExecutionHistoryResponse
                .builder().events(children.getOrDefault(((GetExecutionHistoryRequest) i.getArgument(0)).executionArn(),
                        parent)).build());
    }

    /**
     * A test's box, events {@code id} to {@code id + 4}: it starts {@code child}, then passes on {@code state}; when
     * {@code lost}, its task fails and it leaves through its Catch.
     */
    private static List<HistoryEvent> box(long id, String name, String child, String state, boolean lost) {
        return List.of(entered(id, name), taskScheduled(id + 1, "states"),
                taskSubmitted(id + 2, "states", "{\"ExecutionArn\":\"" + child + "\"}"),
                taskEnded(id + 3, lost ? HistoryEventType.TASK_FAILED : HistoryEventType.TASK_SUCCEEDED,
                        lost ? "States.TaskFailed" : null),
                exited(id + 4, name, "{\"state\":" + state + (lost ? ",\"error\":{\"Error\":\"States.TaskFailed\"}"
                        : "") + "}"));
    }

    @Test
    void aBoxWhoseStageStartFailsAtStartOrSubmitIsNamedWithItsError() throws Exception {
        Instant at = Instant.parse("2026-10-19T10:00:05Z");
        for (HistoryEvent failed : List.of(HistoryEvent.builder().id(3L).type(HistoryEventType.TASK_START_FAILED)
                .timestamp(at).taskStartFailedEventDetails(TaskStartFailedEventDetails.builder()
                        .error("States.Runtime").build()).build(),
                HistoryEvent.builder().id(3L).type(HistoryEventType.TASK_SUBMIT_FAILED).timestamp(at)
                        .taskSubmitFailedEventDetails(TaskSubmitFailedEventDetails.builder()
                                .error("StepFunctions.AWSStepFunctionsException").build()).build())) {
            outBytes.reset();
            String error = failed.type() == HistoryEventType.TASK_START_FAILED ? "States.Runtime"
                    : "StepFunctions.AWSStepFunctionsException";
            history(entered(1, "Offer"), taskScheduled(2, "states"), failed, exited(4, "Offer",
                    "{\"state\":{\"results\":[]},\"error\":{\"Error\":\"" + error + "\"}}"));
            described(execution(ExecutionStatus.FAILED, "uat-box-start").cause("{\"results\":[]}").build());

            assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

            assertTrue(out().contains("  ✘ " + error), out());
            assertTrue(out().contains("Failed at: Offer  2026-10-19T10:00:05.000Z\n  " + error), out());
        }
    }

    private static HistoryEvent taskEnded(long id, HistoryEventType type, String error) {
        return HistoryEvent.builder().id(id).type(type).timestamp(Instant.parse("2026-10-19T10:00:05Z"))
                .taskFailedEventDetails(error == null ? null : TaskFailedEventDetails.builder().error(error).build())
                .build();
    }

    @Test
    void cleanupAfterALostStageTakesTheIdsOfTheScenarioThatStageStarted() throws Exception {
        // Happy: the Offer stage, stopped on its own after CreateOffer, had started the scenario (r -> r-happy).
        String before = "{\"runId\":\"r\",\"results\":[]}";
        List<HistoryEvent> parent = new ArrayList<>(box(1, "Offer", OFFER_CHILD, before, true));
        parent.add(exited(6, "CleanupAfterError", "{\"state\":" + before + "}"));
        histories(parent, Map.of(OFFER_CHILD, List.of(
                exited(1, "StartScenario", "{\"state\":{\"runId\":\"r-happy\",\"results\":[]}}"),
                exited(2, "CreateOffer", "{\"state\":{\"runId\":\"r-happy\",\"offerId\":\"o-1\",\"results\":[]}}"),
                ended(3, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-offer").cause(before).build());

        assertEquals(Map.of("runId", "r-happy", "offerId", "o-1"), uat.cleanupIds(EXEC + "uat-offer"));

        // All: reject's Offer stage was lost; happy had cleaned up, and its ids are still in the state the test kept.
        String happy = "{\"runId\":\"r-happy\",\"offerId\":\"o-h\",\"applicationId\":\"a-h\",\"results\":[]}";
        List<HistoryEvent> all = new ArrayList<>(box(1, "Offer", OFFER_CHILD, happy, false));
        all.addAll(box(6, "Offer", REJECT_OFFER_CHILD, happy, true));
        histories(all, Map.of(OFFER_CHILD, List.of(exited(1, "CreateOffer", "{\"state\":" + happy + "}"),
                        ended(2, HistoryEventType.EXECUTION_SUCCEEDED)),
                REJECT_OFFER_CHILD, List.of(
                        exited(1, "StartScenario", "{\"state\":{\"runId\":\"r-reject\",\"results\":[]}}"),
                        exited(2, "CreateOffer", "{\"state\":{\"runId\":\"r-reject\",\"offerId\":\"o-r\",\"results\":[]}}"),
                        ended(3, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-all").cause(happy).build());

        assertEquals(Map.of("runId", "r-reject", "offerId", "o-r"), uat.cleanupIds(EXEC + "uat-all"));
    }

    @ParameterizedTest
    @CsvSource({"r, r-happy, true", "r-happy, r-abandon, true", "r-reject, r-happy, false", "'', r-happy, false",
        "r-happy, s-reject, false"})
    void aLaterScenarioIsOneOfTheSameRunFurtherOn(String earlier, String later, boolean expected) {
        assertEquals(expected, Uat.laterScenario(earlier, later));
    }

    @Test
    void aLostStageAndAFailedCleanupBothSayWhatToDo() throws Exception {
        String failed = "{\"runId\":\"r-happy\",\"offerId\":\"o-1\",\"failed\":true,\"cleanupFailed\":true,"
                + "\"results\":[{\"step\":\"Cleanup\",\"status\":\"FAILED\",\"message\":\"cleanup failed\"}]}";
        parentAndChild(parentOfLoanStage("{\"state\":" + failed + ",\"error\":{}}"), List.of(List.of(
                exited(1, "CreateCreditApproval", CA_STATE), ended(2, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-both").cause(failed).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("! A stage's own execution was stopped or failed"), out());
        assertTrue(out().contains("Next: ./uat.sh cleanup uat-both (if it still fails"), out());
    }

    @Test
    void aBoxsFailureIsTheBoxsAndAStageStartRetryThatWorkedClearsIt() throws Exception {
        // The child ran CreateCreditApproval, then the box failed: its failure is not the child's last step's.
        List<HistoryEvent> lost = new ArrayList<>(parentOfLoanStage("{\"error\":{}}").subList(0, 5));
        lost.add(taskEnded(6, HistoryEventType.TASK_FAILED, "States.TaskFailed"));
        lost.add(exited(7, "Credit approval and loan", "{\"error\":{}}"));
        parentAndChild(lost, List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE),
                ended(2, HistoryEventType.EXECUTION_ABORTED))));
        described(execution(ExecutionStatus.FAILED, "uat-box").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: Credit approval and loan"), out());
        assertFalse(out().contains("Failed at: CreateCreditApproval"), out());
        outBytes.reset();
        // The stage start was refused once, then the retry started it: nothing failed.
        List<HistoryEvent> retried = new ArrayList<>(List.of(entered(1, "Credit approval and loan"),
                taskScheduled(2, "states"), taskEnded(3, HistoryEventType.TASK_FAILED,
                        "StepFunctions.ExecutionLimitExceededException"), taskScheduled(4, "states"),
                taskSubmitted(5, "states", "{\"ExecutionArn\":\"" + CHILD + "\"}"),
                taskEnded(6, HistoryEventType.TASK_SUCCEEDED, null), exited(7, "Credit approval and loan", LOAN_STATE)));
        parentAndChild(retried, List.of(List.of(exited(1, "CreateLoan", LOAN_STATE),
                ended(2, HistoryEventType.EXECUTION_SUCCEEDED))));
        described(execution(ExecutionStatus.ABORTED, "uat-retried").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertFalse(out().contains("Failed at: Credit approval and loan"), out());
    }

    @Test
    void aChildThatDoesNotEndIsWaitedForOnlyBriefly() throws Exception {
        List<HistoryEvent> parent = new ArrayList<>(parentOfLoanStage("{\"error\":{}}"));
        parent.add(1, taskScheduled(11, "lambda"));
        parent.add(2, taskSubmitted(12, "lambda", "{}"));
        parent.add(3, taskSubmitted(13, "states", "{}"));
        parentAndChild(parent, List.of(List.of(exited(1, "CreateCreditApproval", CA_STATE))));
        described(execution(ExecutionStatus.FAILED, "uat-lost-child").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals(ExecutionWatcher.CHILD_GRACE, sleeps.stream().reduce(Duration.ZERO, Duration::plus));
        assertTrue(out().contains("! Stage execution run-loan-happy is still running after its test ended: wait for it"
                + " to end before ./uat.sh cleanup or another run on this seller\n"), out());
        assertEquals("CreateCreditApproval", reportJson("uat-lost-child").get("steps").get(0).get("name").asText(),
                "a stage exit without a state keeps the child's");
    }

    private Uat uat(Uat.Io io) {
        return new Uat(io, () -> new AwsClients(cfn, sfn), clock, d -> {
            sleeps.add(d);
            clock.now = clock.now.plus(d);
        }, dir.resolve("reports"));
    }

    private static PrintStream stream(ByteArrayOutputStream bytes) {
        return new PrintStream(bytes, true, StandardCharsets.UTF_8);
    }

    @Test
    void eventsThatLandWhileTheRunFinishesAreStillPrinted() throws Exception {
        AtomicBoolean described = new AtomicBoolean();
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            described.set(true);
            return execution(ExecutionStatus.FAILED, "uat-race").build();
        });
        // The last event appears only after the status is read.
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenAnswer(i ->
                GetExecutionHistoryResponse.builder().events(described.get()
                        ? List.of(lambdaFailed(1, "{\"errorType\":\"java.lang.IllegalStateException\"}"))
                        : List.of()).build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("✘ IllegalStateException (message not shown"), out());
    }

    /** The test secret without merchantTokens. */
    static String secretWithoutTokens() {
        Map<String, Object> fields = new LinkedHashMap<>(TestKeys.fields());
        fields.remove(PartnerSecret.MERCHANT_TOKENS);
        return FakeSecrets.json(fields);
    }

    private Uat withStdin(String text) {
        return uat(new Uat.Io(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), stream(outBytes),
                stream(errBytes)));
    }

    @Test
    void secretMergeReadsStdinAndPrintsTheSecretWithItsTokens() throws Exception {
        Map<String, Object> fields = new LinkedHashMap<>(TestKeys.fields());
        fields.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-stdin"));
        assertEquals(0, withStdin(FakeSecrets.json(fields)).run(new String[] {"secret-merge", config.toString()}));

        JsonNode json = Support.mapper().readTree(out());
        assertEquals("[\"fake-stdin\"]", json.get(PartnerSecret.MERCHANT_TOKENS).toString());
        assertEquals("", err().strip());
        assertEquals(2, withStdin(secretWithoutTokens()).run(new String[] {"secret-merge", config.toString()}),
                "no tokens: nothing is loaded");
        assertEquals(2, uat.run(new String[] {"secret-merge", config.toString(), "extra"}));
    }

    @Test
    void anInvalidSecretOnStdinIsRefusedAndNothingIsPrinted() throws Exception {
        assertEquals(2, withStdin("{\"apiKey\":\"FAKE-apiKey\"").run(new String[] {"secret-merge",
            config.toString()}));
        assertEquals("", out());
        FakeSecrets.assertNoSecretValues(err());
    }

    @Test
    void secretPromptReadsTheAnswersFromStdinAndPromptsOnStderr() throws Exception {
        Uat prompted = withStdin(String.join("\n", SecretPromptTest.answers(TestKeys.fields(), ""))
                + "\nfake-typed\n");

        assertEquals(0, prompted.run(new String[] {"secret-prompt", config.toString()}));

        assertEquals(FakeSecrets.value("roleArn"), Support.mapper().readTree(out()).get("roleArn").asText());
        assertTrue(err().contains("apiKey: "), err());
        FakeSecrets.assertNoSecretValues(err());
        assertEquals(2, uat.run(new String[] {"secret-prompt", config.toString(), "extra"}));
    }

    @Test
    void anAwsErrorOtherThanAMissingStackIsShownAsIs() throws Exception {
        when(cfn.describeStacks(any(DescribeStacksRequest.class)))
                .thenThrow(CloudFormationException.builder().message("Rate exceeded").build());

        fails(2, "AWS call failed: CloudFormationException: Rate exceeded", "sfn-run", config.toString());
        assertFalse(err().contains("\n  "), "no advice for an error that is neither: " + err());
    }

    @Test
    void theCleanupBlockSaysHowCleanupEnded() throws Exception {
        String closed = "{\"step\":\"StartHappy\",\"status\":\"SUCCEEDED\"},{\"step\":\"Cleanup.closeLoan\","
                + "\"status\":\"SUCCEEDED\",\"message\":\"ACTIVE -> CLOSED\"}";
        history();
        described(execution(ExecutionStatus.FAILED, "uat-cf").cause("{\"cleanupFailed\":true,\"results\":[" + closed
                + ",{\"step\":\"Cleanup\",\"status\":\"FAILED\",\"message\":\"cleanup failed\"}]}").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("\nCleanup: FAILED\n  ✔ closeLoan"), out());
        // Stopped while it cleaned up: it did not finish.
        outBytes.reset();
        history(exited(1, "Cleanup", "{\"state\":{\"results\":[" + closed + "]}}"));
        described(execution(ExecutionStatus.ABORTED, "uat-cs").build());
        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("\nCleanup: did not finish\n  ✔ closeLoan"), out());
    }

    @Test
    void credentialsAwsRefusedAndAPermissionItDeniedEachSayWhatToDo() throws Exception {
        String signIn = "Sign in to AWS again (or set awsProfile in uat.config), then re-run.";
        String policy = "Your AWS identity lacks a permission this needs: see docs/run-policy.json.";
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenThrow(CloudFormationException.builder()
                .message("The security token included in the request is invalid").statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("InvalidClientTokenId").build()).build());
        // The class and AWS's message stay; the advice follows.
        fails(2, "AWS call failed: CloudFormationException: The security token included in the request is invalid"
                + " (Service: null, Status Code: 403, Request ID: null)\n  " + signIn, "sfn-run", config.toString());
        for (String code : Uat.CREDENTIAL_ERRORS) {
            assertEquals(Optional.of(signIn), Uat.advice(SfnException.builder()
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build()), code);
        }
        for (String code : Uat.PERMISSION_ERRORS) {
            assertEquals(Optional.of(policy), Uat.advice(SfnException.builder()
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build()), code);
        }
        assertEquals(Optional.of(signIn), Uat.advice(SdkClientException.create("Unable to load credentials from any of"
                + " the providers in the chain")));
        assertEquals(Optional.empty(), Uat.advice(SdkClientException.create("timed out")));
        assertEquals(Optional.empty(), Uat.advice(SdkClientException.builder().build()));
        assertEquals(Optional.empty(), Uat.advice(SfnException.builder().awsErrorDetails(AwsErrorDetails.builder()
                .build()).build()));
        assertEquals(Optional.empty(), Uat.advice(SfnException.builder().awsErrorDetails(AwsErrorDetails.builder()
                .errorCode("ThrottlingException").build()).build()));
    }

    @Test
    void ctrlCDuringTheWaitSaysTheRunGoesOnAndTheHookLastsOnlyTheWait() throws Exception {
        uat.stoppedWaiting("happy-1");
        assertEquals("\n! Stopped waiting: the run goes on. ./uat.sh report happy-1 follows it and writes its"
                + " report.\n", out());
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-hook").output(PASSED_OUTPUT).build());
        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(uat.waitingHook != null && !Runtime.getRuntime().removeShutdownHook(uat.waitingHook),
                "registered for the wait, and removed when it ended");
    }

    @Test
    void aWaitThatEndsAsTheJvmShutsDownLeavesTheHookToRun() throws Exception {
        List<Thread> added = new ArrayList<>();
        uat.hooks = new Uat.Hooks() {
            @Override
            public void add(Thread hook) {
                added.add(hook);
            }

            @Override
            public void remove(Thread hook) {
                throw new IllegalStateException("Shutdown in progress");
            }
        };
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-shutdown").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-run", config.toString()}), err());

        assertEquals(List.of(uat.waitingHook), added);
        assertFalse(err().contains("Internal error"), err());
        assertTrue(out().contains("Verdict: PASSED"), out());
    }

    @Test
    void aMerchantIndexPastTheTokensIsRefusedBeforeAnyAwsCall() throws Exception {
        fails(2, "merchantIndex=2, but secret.json has 2 merchant tokens: use 0 to 1", "sfn-run",
                config.toString(), "merchantIndex=2");
        UatConfigs.write(dir, FAKE_TOKEN);
        fails(2, "merchantIndex=1, but secret.json has 1 merchant token: use 0", "sfn-run", config.toString(),
                "merchantIndex=1");
        // The secret file's tokens are counted, and the file is named.
        UatConfigs.write(dir, "fake-a", "fake-b", "fake-c");
        fails(2, "merchantIndex=3, but secret.json has 3 merchant tokens: use 0 to 2", "sfn-run", config.toString(),
                "merchantIndex=3");
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
        // No tokens known here (the secret file is gone): the run checks merchantIndex against the stack's secret
        // (StepsTest.createOfferNeedsTheRunIdAndATokenAtTheMerchantIndex: the Lambda refuses one past its tokens).
        Files.delete(dir.resolve("secret.json"));
        uat.run(new String[] {"sfn-run", config.toString(), "merchantIndex=9"});
        assertFalse(err().contains("merchantIndex=9, but"), err());
        ArgumentCaptor<StartExecutionRequest> sent = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(sent.capture());
        assertTrue(sent.getValue().input().contains("\"merchantIndex\":9"), "sent as given: " + sent.getValue().input());
        // With no tokens known here, a word given as the test may be one: it is not shown back.
        errBytes.reset();
        assertEquals(2, uat.run(new String[] {"sfn-run", config.toString(), "plain-token-do-not-print"}));
        assertTrue(err().contains("Unknown test: (not shown)"), err());
        assertFalse(err().contains("plain-token-do-not-print"), err());
    }

    @Test
    void aSucceededExecutionHasNothingToCleanAndAStoppedCleanupKeepsItsInput() throws Exception {
        described(execution(ExecutionStatus.SUCCEEDED, "uat-ok").output("{\"state\":{\"loanId\":\"l\"}}").build());
        assertEquals(Map.of(), uat.cleanupIds(EXEC + "uat-ok"));

        history();
        String cleanupOnly = machine(TestCase.CLEANUP_ONLY).replace(":stateMachine:", ":execution:") + ":";
        described(execution(ExecutionStatus.ABORTED, "cleanup-x").cause("stopped by an operator")
                .input("{\"runId\":\"r\",\"loanId\":\"l\"}").build());
        assertEquals(Map.of("runId", "r", "loanId", "l"), uat.cleanupIds(cleanupOnly + "cleanup-x"));
        // A cleanup is told by its machine, not its input: one started from the console with ids alone, and a
        // test's run given the old mode option (which its Preflight refuses), whose ids it never made.
        described(execution(ExecutionStatus.ABORTED, "cleanup-console").input("{\"loanId\":\"l\"}").build());
        assertEquals(Map.of("loanId", "l"), uat.cleanupIds(cleanupOnly + "cleanup-console"));
        described(execution(ExecutionStatus.FAILED, "uat-mode").input("{\"mode\":\"cleanup\",\"loanId\":\"l\"}")
                .build());
        assertEquals(Map.of(), uat.cleanupIds(EXEC + "uat-mode"));

        described(execution(ExecutionStatus.ABORTED, "uat-y").input("{}").build());
        assertEquals(Map.of(), uat.cleanupIds(EXEC + "uat-y"));
    }

    @Test
    void aLambdaErrorThatARetryGotPastIsNotTheRunsFailure() throws Exception {
        HistoryEvent succeeded = HistoryEvent.builder().id(3L).type(HistoryEventType.LAMBDA_FUNCTION_SUCCEEDED)
                .timestamp(Instant.parse("2026-10-19T10:00:05Z")).build();
        history(entered(1, "CreateLoan"), lambdaFailed(2, "{\"errorType\":\"Lambda.ServiceException\"}"), succeeded);
        described(execution(ExecutionStatus.ABORTED, "uat-retried").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertTrue(out().contains("Failed at: CreateLoan  \n  execution ABORTED"), out());
    }

    @Test
    void aStepsLambdaErrorStaysTheFailureThroughItsCleanupsRetry() throws Exception {
        HistoryEvent succeeded = HistoryEvent.builder().id(5L).type(HistoryEventType.LAMBDA_FUNCTION_SUCCEEDED)
                .timestamp(Instant.parse("2026-10-19T10:00:05Z")).build();
        history(entered(1, "CreateLoan"), lambdaFailed(2, "{\"errorType\":\"java.lang.IllegalStateException\"}"),
                entered(3, "CleanupAfterError"), lambdaFailed(4, "{\"errorType\":\"Lambda.ServiceException\"}"),
                succeeded);
        described(execution(ExecutionStatus.FAILED, "uat-loan").cause("{\"results\":[]}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));

        assertEquals("CreateLoan", reportJson("uat-loan").get("failure").get("name").asText());
    }

    @Test
    void theExitCodeFollowsThePrintedVerdict() throws Exception {
        history();
        described(execution(ExecutionStatus.SUCCEEDED, "uat-odd").output("{\"state\":{\"results\":["
                + "{\"step\":\"StartHappy\",\"status\":\"SUCCEEDED\"},{\"step\":\"CreateOffer\",\"status\":\"FAILED\"},"
                + "{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\"}]}}").build());

        assertEquals(1, uat.run(new String[] {"sfn-run", config.toString()}));
        assertTrue(out().contains("Verdict: FAILED  (SUCCEEDED, uat-odd)"), out());
    }

    @Test
    void checkWarnsWhenOtherUsersCanReadTheSecretFile() throws Exception {
        Path secret = Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(TestKeys.fields()));
        assumeTrue(secret.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Files.setPosixFilePermissions(config, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"));

        assertEquals(0, uat.run(new String[] {"check", config.toString()}));
        assertTrue(out().contains("! Other users can read secret.json: chmod 600 it"), out());
        outBytes.reset();
        Files.setPosixFilePermissions(secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertEquals(0, uat.run(new String[] {"check", config.toString()}));
        assertTrue(!out().contains("Other users"), out());
        Files.setPosixFilePermissions(secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw----r--"));
        assertTrue(Uat.readableByOthers(secret));
        Files.writeString(secret, "{}");
        assertEquals(2, uat.run(new String[] {"check", config.toString()}));
        assertTrue(out().contains("! Other users can read secret.json"), "an invalid file is warned about too");
    }

    @Test
    void aTerminalThatCannotBeReadIsNamed() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("closed");
            }
        };

        assertEquals(2, uat(new Uat.Io(broken, stream(outBytes), stream(errBytes)))
                .run(new String[] {"secret-prompt", config.toString()}));
        assertTrue(err().endsWith("Cannot read the terminal: IOException\n"), err());
    }

    @Test
    void aFileSystemWithoutPosixPermissionsIsNotWarnedAbout() throws IOException {
        Path zip = dir.resolve("s.zip");
        try (java.nio.file.FileSystem fs = java.nio.file.FileSystems.newFileSystem(zip, Map.of("create", "true"))) {
            Path secret = Files.writeString(fs.getPath("secret.json"), "{}");

            assertTrue(!Uat.readableByOthers(secret));
        }
    }

    /** The output of a passing scenario=all run: each scenario started and cleaned up. */
    static final String ALL_PASSED_OUTPUT = "{\"state\":{\"results\":["
            + "{\"step\":\"StartHappy\",\"status\":\"SUCCEEDED\"},{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\"},"
            + "{\"step\":\"StartReject\",\"status\":\"SUCCEEDED\"},{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\"},"
            + "{\"step\":\"StartAbandon\",\"status\":\"SUCCEEDED\"},{\"step\":\"Cleanup\",\"status\":\"SUCCEEDED\"}"
            + "]}}";

    /** Starts {@code args} on a stub that passes, and returns the start request. */
    private StartExecutionRequest startedBy(String... args) throws Exception {
        history();
        // Described under the name the CLI gave it, which the report reads its test from.
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(call -> {
            String arn = ((DescribeExecutionRequest) call.getArgument(0)).executionArn();
            return execution(ExecutionStatus.SUCCEEDED, arn.substring(arn.lastIndexOf(':') + 1)).executionArn(arn)
                    .output(ALL_PASSED_OUTPUT).build();
        });
        clearInvocations(sfn);
        List<String> all = new ArrayList<>(List.of("sfn-run", config.toString()));
        all.addAll(List.of(args));
        assertEquals(0, uat.run(all.toArray(String[]::new)), err());
        ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(start.capture());
        lastStarted = start.getValue().name();
        return start.getValue();
    }

    /** The name of the run {@link #startedBy} last started. */
    private String lastStarted;

    /** The test the last started run's report names. */
    private String lastTest() throws IOException {
        return reportJson(lastStarted).get("test").asText();
    }

    @Test
    void aNamedTestStartsItsMachineWithItsOptionsBeforeTheGivenOnes() throws Exception {
        StartExecutionRequest lock = startedBy("account-lock", "merchantIndex=0");
        assertEquals(machine("AccountLock"), lock.stateMachineArn());
        assertEquals("{\"accountLockRequired\":true,\"merchantIndex\":0}", lock.input());
        assertEquals("account-lock", lastTest());

        StartExecutionRequest full = startedBy("account-lock-full");
        assertEquals(SM, full.stateMachineArn());
        assertEquals("{\"accountLockRequired\":true}", full.input());
        assertEquals("account-lock-full", lastTest());

        StartExecutionRequest all = startedBy("all", "accountLockRequired=true", "includeRepayments=true",
                "merchantIndex=0");
        assertEquals(machine("All"), all.stateMachineArn());
        assertEquals("{\"scenario\":\"all\",\"accountLockRequired\":true,\"includeRepayments\":true,"
                + "\"merchantIndex\":0}", all.input());
        assertTrue(out().contains("input={\"scenario\":\"all\",\"accountLockRequired\":true,\"includeRepayments\":true,"
                + "\"merchantIndex\":0}"), out());

        assertEquals(machine("Reject"), startedBy("reject", "scenario=reject").stateMachineArn());
        assertEquals("{\"includeRepayments\":true}", startedBy("repayments").input());
        assertEquals("repayments", lastTest());
        assertEquals(SM, startedBy("happy", "accountLockRequired=true", "includeRepayments=true").stateMachineArn());
        assertEquals("happy", lastTest());
        assertEquals(machine("AccountLock"), startedBy("account-lock", "failAfterStep=ConfirmAccountLock")
                .stateMachineArn());
        assertEquals(SM, startedBy("account-lock-full", "failAfterStep=CreateLoan").stateMachineArn(),
                "the full lock test runs on past the lock");
        // An option for steps its whole plan lacks is not a test's refusal (reject never reports a loan).
        assertEquals(machine("Reject"), startedBy("reject", "skipReporting=true").stateMachineArn());
        assertEquals(machine("Reject"), startedBy("scenario=reject", "skipReporting=true").stateMachineArn());
        assertEquals("account-lock-full-20261019-100000", startedBy("account-lock-full", "includeRepayments=true")
                .name());
        assertEquals("account-lock-full", lastTest(), "with both options, the test given");
        assertEquals("happy-20261019-100000", startedBy("accountLockRequired=true").name());
        assertEquals("account-lock-full", lastTest(), "the old form with the lock");
    }

    @Test
    void theOldOptionFormRunsTheTestItsScenarioNames() throws Exception {
        assertEquals(SM, startedBy().stateMachineArn());
        assertEquals("happy", lastTest());
        StartExecutionRequest reject = startedBy("scenario=reject");
        assertEquals(machine("Reject"), reject.stateMachineArn());
        assertEquals("{\"scenario\":\"reject\"}", reject.input());
        assertEquals("reject", lastTest());
        assertEquals(machine("Abandon"), startedBy("scenario=abandon").stateMachineArn());
        StartExecutionRequest all = startedBy("scenario=all", "accountLockRequired=true", "includeRepayments=true");
        assertEquals(machine("All"), all.stateMachineArn());
        assertEquals("{\"scenario\":\"all\",\"accountLockRequired\":true,\"includeRepayments\":true}", all.input());
        assertEquals(SM, startedBy("scenario=happy", "accountLockRequired=true").stateMachineArn());
        assertEquals("account-lock-full", lastTest());
    }

    @Test
    void aTestRefusesAnOptionItSetsOtherwiseOrAStepItNeverReaches() throws Exception {
        fails(2, "Invalid run option: scenario (the reject test sets it to reject)", "sfn-run", config.toString(),
                "reject", "scenario=happy");
        fails(2, "Invalid run option: accountLockRequired (the account-lock test sets it to true)", "sfn-run",
                config.toString(), "account-lock", "accountLockRequired=false");
        // One rule, from the test's plan: a hook on a step it skips, or an option all of whose steps it skips.
        fails(2, "Invalid run option: includeRepayments (CreateRepaymentSchedule is skipped by the account-lock test)",
                "sfn-run", config.toString(), "account-lock", "includeRepayments=true");
        fails(2, "Invalid run option: skipReporting (ReportLoanData is skipped by the account-lock test)", "sfn-run",
                config.toString(), "account-lock", "skipReporting=true");
        fails(2, "Invalid run option: failAfterStep (CreateLoan is skipped by the account-lock test)", "sfn-run",
                config.toString(), "account-lock", "failAfterStep=CreateLoan");
        fails(2, "Invalid run option: loseAnswerAfterStep (CreateCreditApproval is skipped by the account-lock"
                + " test)", "sfn-run", config.toString(), "account-lock", "loseAnswerAfterStep=CreateCreditApproval");
        fails(2, "Invalid run option: accountLockRequired (scenario reject never reaches it)", "sfn-run",
                config.toString(), "reject", "accountLockRequired=true");
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
        verify(cfn, never()).describeStacks(any(DescribeStacksRequest.class));
    }

    @Test
    void helpRunListsTheTestsAndTheRunOptions() throws Exception {
        assertEquals(0, uat.run(new String[] {"help-run"}));

        String out = out();
        assertTrue(out.startsWith("Usage: ./uat.sh run [test] [key=value ...]\n"), out);
        for (TestCase test : TestCase.values()) {
            assertTrue(out.contains(String.format("  %-18s %-12s %s", test.testName(), test.machine(),
                    test.description())), test.testName());
        }
        assertTrue(out.contains("Run options (key=value): "
                + String.join(", ", RunParameters.OPTIONS)), out);
        verify(cfn, never()).describeStacks(any(DescribeStacksRequest.class));
        for (String help : List.of("help", "-h", "--help")) {
            outBytes.reset();
            // No uat.config needed.
            assertEquals(0, uat.run(new String[] {"sfn-run", dir.resolve("none.config").toString(), help}), help);
            assertTrue(out().startsWith("Usage: ./uat.sh run [test] [key=value ...]\n"), help);
        }
        verify(cfn, never()).describeStacks(any(DescribeStacksRequest.class));
    }

    @Test
    void aNameIsLookedUpOnEveryTestsMachineAndOneThatNamesTwoRunsIsRefused() throws Exception {
        List<String> asked = new ArrayList<>();
        List<String> on = new ArrayList<>(List.of("-All:", "-CleanupOnly:"));
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(call -> {
            String arn = ((DescribeExecutionRequest) call.getArgument(0)).executionArn();
            asked.add(arn);
            if (on.stream().noneMatch(arn::contains)) {
                throw ExecutionDoesNotExistException.builder()
                        .message("no").build();
            }
            return execution(ExecutionStatus.SUCCEEDED, arn.substring(arn.lastIndexOf(':') + 1)).input("{}")
                    .output(arn.contains("-CleanupOnly:") ? PASSED_OUTPUT : ALL_PASSED_OUTPUT).build();
        });
        history();

        on.remove("-CleanupOnly:");
        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "uat-z"}));
        List<String> machines = List.of(SM, machine("AccountLock"), machine("Reject"), machine("Abandon"),
                machine("All"), machine("CleanupOnly"));
        assertEquals(machines, asked.subList(0, 6).stream().map(a -> a.replace(":execution:", ":stateMachine:")
                .replace(":uat-z", "")).toList(), "every test's machine");
        assertEquals("all", reportJson("uat-z").get("test").asText());

        asked.clear();
        on.set(0, "-CleanupOnly:");
        assertEquals(0, uat.run(new String[] {"sfn-report", config.toString(), "cleanup-y"}));
        assertEquals("CLEAN", reportJson("cleanup-y").get("verdict").asText(), "the CleanupOnly machine's run");
        assertEquals("cleanup-only", reportJson("cleanup-y").get("test").asText());

        // Two tests started in the console under one name: the name alone can't say which.
        on.add("-Reject:");
        String cleanup = machine("CleanupOnly").replace(":stateMachine:", ":execution:") + ":twice";
        fails(2, "twice names an execution of more than one test: give its ARN, "
                + machine("Reject").replace(":stateMachine:", ":execution:") + ":twice or " + cleanup,
                "sfn-report", config.toString(), "twice");

        on.clear();
        fails(2, "No execution uat-none on the tests of stack lpg-uat-runner (Happy, AccountLock,"
                + " Reject, Abandon, All, CleanupOnly)", "sfn-report", config.toString(), "uat-none");
    }

    @Test
    void cleanupRunsOnTheCleanupOnlyMachine() throws Exception {
        history();
        described(execution(ExecutionStatus.FAILED, "uat-red").cause("{\"offerId\":\"o\"}").build(),
                execution(ExecutionStatus.SUCCEEDED, "cleanup-x").output(PASSED_OUTPUT).build());

        assertEquals(0, uat.run(new String[] {"sfn-cleanup", config.toString(), machine("Reject")
                .replace(":stateMachine:", ":execution:") + ":uat-red"}));

        ArgumentCaptor<StartExecutionRequest> start = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(start.capture());
        assertEquals(machine("CleanupOnly"), start.getValue().stateMachineArn());
        assertEquals("cleanup-only", reportJson("cleanup-x").get("test").asText());
    }

    @Test
    void aStackFromBeforeTheTestMachinesIsToldToCleanUpWithItsOwnUatShThenRedeploy() throws Exception {
        // The single machine of old; one named like the Happy test's; a stack with every test machine but the Happy
        // test's (the single machine still runs the happy test there); and one that lacks another test's output.
        Map<List<Output>, String> stacks = new LinkedHashMap<>();
        stacks.put(List.of(Output.builder().outputKey("StateMachineArn").outputValue(SM.replace("-Happy", "")).build()),
                "Happy");
        stacks.put(List.of(Output.builder().outputKey("StateMachineArn").outputValue(SM).build()), "Happy");
        stacks.put(outputs().stream().filter(o -> !"HappyStateMachineArn".equals(o.outputKey())).map(o -> o
                .outputKey().equals("StateMachineArn") ? o.toBuilder().outputValue(SM.replace("-Happy", "")).build() : o)
                .toList(), "Happy");
        stacks.put(outputs().stream().filter(o -> !"AllStateMachineArn".equals(o.outputKey())).toList(), "All");
        for (Map.Entry<List<Output>, String> stack : stacks.entrySet()) {
            String predates = "Stack lpg-uat-runner has no " + stack.getValue() + " test state machine (it predates it): before"
                    + " ./uat.sh deploy, let any running run end and clean up any failed, stopped or timed-out run with"
                    + " the uat.sh it was deployed with, as deploying replaces ConnectionTest-lpg-uat-runner and its"
                    + " executions";
            when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                    .stacks(Stack.builder().outputs(stack.getKey()).build()).build());
            for (String command : List.of("sfn-run", "sfn-report", "sfn-cleanup")) {
                List<String> args = new ArrayList<>(List.of(command, config.toString()));
                if (!"sfn-run".equals(command)) {
                    args.add("uat-1");
                }
                fails(2, predates, args.toArray(String[]::new));
            }
        }
        verify(sfn, never()).describeExecution(any(DescribeExecutionRequest.class));
    }

    @Test
    void eachTestsMachineIsTheStacksOutputForIt() throws Exception {
        List<Output> moved = new ArrayList<>(outputs());
        String reject = "arn:aws:states:us-west-2:123456789012:stateMachine:Elsewhere-Reject";
        moved.replaceAll(o -> "RejectStateMachineArn".equals(o.outputKey()) ? o.toBuilder().outputValue(reject).build()
                : o);
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().outputs(moved).build()).build());

        assertEquals(reject, startedBy("scenario=reject").stateMachineArn(), "not a name made from another's");
    }

    @Test
    void theMachineOfAnExecutionArnIsItsLastNamePart() {
        assertEquals("AccountLock", Uat.Deployed.machineOf(machine("AccountLock")
                .replace(":stateMachine:", ":execution:") + ":uat-1"));
        assertEquals("", Uat.Deployed.machineOf(null));
        assertEquals("", Uat.Deployed.machineOf("x"));
    }

    @Test
    void secretPromptAsksForTheTokensLastAndPrintsOnlyTheSecret() throws Exception {
        Uat prompted = withStdin(String.join("\n", SecretPromptTest.answers(TestKeys.fields(), "")) + "\nfake-a,fake-b\n");

        assertEquals(0, prompted.run(new String[] {"secret-prompt", config.toString()}));

        assertEquals("[\"fake-a\",\"fake-b\"]", Support.mapper().readTree(out()).get(PartnerSecret.MERCHANT_TOKENS)
                .toString());
        assertTrue(err().contains("merchantTokens (1-5 test merchant tokens"), "asked on stderr: " + err());
        assertFalse(out().contains("merchantTokens (1-5"), "stdout holds only the secret");
    }

    /** The secret file's tokens are checked as the Lambda reads them. */
    @Test
    void checkChecksTheSecretFilesTokens() throws Exception {
        Map<String, Object> six = new LinkedHashMap<>(TestKeys.fields());
        six.put(PartnerSecret.MERCHANT_TOKENS, List.of("fake-1", "fake-2", "fake-3", "fake-4", "fake-5", "fake-6"));
        Files.writeString(dir.resolve("secret.json"), FakeSecrets.json(six));

        fails(2, "merchantTokens must hold 1-5 tokens, found 6", "check", config.toString());
    }

    @Test
    void secretFilePrintsTheFileCheckReads() throws Exception {
        assertEquals(0, uat.run(new String[] {"secret-file", config.toString()}));
        assertEquals(dir.resolve("secret.json").toString(), out().trim());
        assertEquals(2, uat.run(new String[] {"secret-file", config.toString(), "extra"}));
    }
}
