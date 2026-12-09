/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.Output;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionListItem;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryRequest;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryResponse;
import software.amazon.awssdk.services.sfn.model.ListExecutionsRequest;
import software.amazon.awssdk.services.sfn.model.ListExecutionsResponse;
import software.amazon.awssdk.services.sfn.model.SfnException;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;
import software.amazon.awssdk.services.sfn.model.StartExecutionResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** {@code ./uat.sh run <LPG id>}: the plan, the question, the run, and what it prints and leaves open. */
class UatIdRunTest {
    private static final String APPLICATION = "amzn1.lending.application.us.a1";
    private static final String OFFER = "amzn1.lending.offer.us.o1";
    private static final String FROM_ID = UatTest.machine(TestCase.FROM_ID);
    /** A plan's output: an application RECEIVED, so the application stage, two steps done by the partner. */
    private static final String PLAN = "{\"state\":{\"runId\":\"p\",\"applicationId\":\"" + APPLICATION + "\","
            + "\"fromId\":{\"id\":\"" + APPLICATION + "\",\"type\":\"application\",\"status\":\"RECEIVED\","
            + "\"stage\":\"Application\",\"doneSteps\":[\"CreateApplication\",\"ReceiveApplication\"],\"given\":"
            + "{\"applicationId\":\"" + APPLICATION + "\"}},\"results\":[{\"step\":\"Preflight\",\"status\":"
            + "\"SUCCEEDED\"},{\"step\":\"StartFromId\",\"status\":\"SUCCEEDED\",\"message\":\"application RECEIVED\"}]}}";
    /** The run's output: the stage approved and confirmed the application. */
    private static final String RUN = PLAN.replace("{\"step\":\"StartFromId\",\"status\":\"SUCCEEDED\",\"message\":"
            + "\"application RECEIVED\"}", "{\"step\":\"StartFromId\",\"status\":\"SUCCEEDED\",\"message\":\"x\"},"
            + "{\"step\":\"ApproveApplication\",\"status\":\"SUCCEEDED\",\"message\":\"APPROVED\",\"id\":\""
            + APPLICATION + "\"},{\"step\":\"ConfirmApplication\",\"status\":\"SUCCEEDED\",\"message\":\"CONFIRMED\","
            + "\"id\":\"" + APPLICATION + "\"}");

    @TempDir
    private Path dir;
    private Path config;
    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final CloudFormationClient cfn = mock(CloudFormationClient.class);
    private final SfnClient sfn = mock(SfnClient.class);
    private final UatTest.MutableClock clock = new UatTest.MutableClock(Instant.parse("2026-10-19T10:00:00Z"));
    private final List<String> started = new ArrayList<>();
    private String planOutput = PLAN;
    private String runOutput = RUN;
    private ExecutionStatus planStatus = ExecutionStatus.SUCCEEDED;
    /** What a read of ids' statuses (the read ./uat.sh sellers makes) answers: none read unless a test says. */
    private String readOutput = "{\"state\":{\"results\":[]}}";
    private ExecutionStatus readStatus = ExecutionStatus.SUCCEEDED;

    @BeforeEach
    void setUp() throws IOException {
        config = UatConfigs.write(dir, "fake-a", "fake-b", "fake-c");
        stack(true);
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder().build());
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenAnswer(i -> {
            StartExecutionRequest r = i.getArgument(0);
            started.add(r.name());
            return StartExecutionResponse.builder().executionArn(r.stateMachineArn().replace(":stateMachine:",
                    ":execution:") + ":" + r.name()).build();
        });
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class)))
                .thenReturn(GetExecutionHistoryResponse.builder().build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            String arn = ((DescribeExecutionRequest) i.getArgument(0)).executionArn();
            String name = arn.substring(arn.lastIndexOf(':') + 1);
            boolean plan = name.startsWith("plan-");
            return DescribeExecutionResponse.builder().executionArn(arn).name(name).status(plan ? planStatus
                    : ExecutionStatus.SUCCEEDED).startDate(clock.instant()).stopDate(clock.instant())
                    .input("{}").output(plan ? planOutput : name.startsWith("read-") ? readOutput : runOutput).build();
        });
    }

    /** {@code run} as every execution reads, but for a read of ids' statuses, which answers {@link #readOutput}. */
    private void described(DescribeExecutionResponse run) {
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            String arn = ((DescribeExecutionRequest) i.getArgument(0)).executionArn();
            return arn.contains(":read-") ? DescribeExecutionResponse.builder().executionArn(arn).name("read-1")
                    .status(readStatus).input("{}").output(readOutput).build() : run;
        });
    }

    /** A read's answer: each id with the status LPG gave. */
    private static String read(String... idsAndStatuses) {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < idsAndStatuses.length; i += 2) {
            rows.add("{\"step\":\"ReadId\",\"status\":\"SUCCEEDED\",\"id\":\"" + idsAndStatuses[i]
                    + "\",\"message\":\"" + idsAndStatuses[i + 1] + "\"}");
        }
        return "{\"state\":{\"results\":[" + String.join(",", rows) + "]}}";
    }

    /** The input of each execution started but the reads: the cleanups, in order. */
    private List<Map<String, Object>> cleanups() {
        ArgumentCaptor<StartExecutionRequest> requests = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn, times(started.size())).startExecution(requests.capture());
        List<Map<String, Object>> inputs = new ArrayList<>();
        requests.getAllValues().stream().filter(r -> !r.name().startsWith("read-")).forEach(r -> inputs.add(
                Support.mapper().convertValue(ExecutionWatcher.parse(r.input()), Map.class)));
        return inputs;
    }

    private void stack(boolean fromId) {
        List<Output> outputs = new ArrayList<>(UatTest.outputs());
        if (fromId) {
            outputs.add(Output.builder().outputKey("FromIdStateMachineArn").outputValue(FROM_ID).build());
        }
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().outputs(outputs).build()).build());
    }

    private Uat uat(String stdin) {
        InputStream in = new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        return new Uat(new Uat.Io(in, out, out), () -> new AwsClients(cfn, sfn), clock,
                d -> clock.plus(d), dir.resolve("reports"));
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private int run(String stdin, String... args) throws InterruptedException {
        List<String> all = new ArrayList<>(List.of("sfn-run", config.toString()));
        all.addAll(List.of(args));
        return uat(stdin).run(all.toArray(String[]::new));
    }

    private Map<String, Object> inputOf(int start) {
        ArgumentCaptor<StartExecutionRequest> requests = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn, times(started.size())).startExecution(requests.capture());
        return Support.mapper().convertValue(ExecutionWatcher.parse(requests.getAllValues().get(start).input()),
                Map.class);
    }

    @Test
    void aRunFromAnIdPlansFirstAsksThenRunsTheStageAndCleansNothingUp() throws Exception {
        assertEquals(0, run("y\n", APPLICATION, "merchantIndex=2"));

        assertEquals(2, started.size(), out());
        assertTrue(started.get(0).startsWith("plan-20261019-100000-"), started.toString());
        assertEquals("id-20261019-100000", started.get(1));
        assertEquals(Map.of("id", APPLICATION, "merchantIndex", 2, "planOnly", true), inputOf(0));
        assertEquals(Map.of("id", APPLICATION, "merchantIndex", 2, "expectStage", "Application"), inputOf(1),
                "the run must find the stage the plan showed");
        String out = out();
        assertTrue(out.contains("Detected: application RECEIVED -> the application stage (done by you:"
                + " CreateApplication, ReceiveApplication)"), out);
        assertTrue(out.contains("  - your application will go RECEIVED -> CONFIRMED"), out);
        assertFalse(out.contains("Terms:"), "a plan that chose none says none");
        assertTrue(out.contains("Go ahead? [y/N]"), out);
        assertTrue(out.contains("Open now (nothing was cleaned up):\n  application " + APPLICATION
                + " CONFIRMED (yours)"), out);
        assertTrue(out.contains("Next: ./uat.sh run " + APPLICATION + " merchantIndex=2"), out);
        assertTrue(out.contains("Clean up: ./uat.sh cleanup id-20261019-100000"), out);
        assertTrue(out.strip().endsWith("Report: " + dir.resolve("reports").resolve("id-20261019-100000.pdf")), out);
        JsonNode json = Support.mapper().readTree(dir.resolve("reports").resolve("id-20261019-100000.json").toFile());
        assertEquals("from-id", json.get("test").asText());
        assertEquals("PASSED", json.get("verdict").asText());
        assertEquals("Application", json.get("idRun").get("stage").asText());
        assertEquals(APPLICATION, json.get("open").get(0).get("id").asText());
        assertTrue(json.get("open").get(0).get("yours").asBoolean());
        assertEquals("./uat.sh cleanup id-20261019-100000", json.get("cleanupCommand").asText());
        assertEquals(List.of("./uat.sh run " + APPLICATION + " merchantIndex=2"), Support.mapper().convertValue(
                json.get("next"), List.class));
    }

    @Test
    void aNoOrNoAnswerChangesNothingAndYesSkipsTheQuestion() throws Exception {
        assertEquals(0, run("n\n", APPLICATION), "a no is no failure, as destroy's");
        assertEquals(1, started.size(), "the plan only");
        assertTrue(out().contains("Not run: nothing was changed (in CI, pass --yes)."), out());
        assertEquals(2, run("", APPLICATION), "no answer: a setup error, as in CI without --yes");
        assertEquals(2, started.size(), "no answer is no");
        assertTrue(out().contains("! No answer (no terminal?): pass --yes to go ahead without asking."), out());
        assertEquals(0, Uat.Answer.NO.exitCode(), "a no is no failure");
        assertEquals(2, Uat.Answer.NO_ANSWER.exitCode(), "no answer is a setup error");
        java.util.Set<String> suffixes = new java.util.HashSet<>();
        for (int i = 0; i < 20; i++) {
            String suffix = Uat.randomSuffix();
            assertTrue(suffix.matches("[0-9a-f]{4}"), suffix);
            suffixes.add(suffix);
        }
        assertTrue(suffixes.size() > 1, "two runs in the same second get different names: " + suffixes);

        outBytes.reset();
        assertEquals(0, run("", "reject", APPLICATION, "--yes"));
        assertFalse(out().contains("Go ahead?"), out());
        assertTrue(out().contains("Detected: application RECEIVED -> the application stage (reject; done by you:"
                + " CreateApplication, ReceiveApplication)\n"), out());
        assertEquals(Map.of("id", APPLICATION, "scenario", "reject", "expectStage", "Application"), inputOf(3));
    }

    @Test
    void aPlanFromAnInquiredOfferCannotKnowTheLockYetAndSaysBoth() throws Exception {
        planOutput = "{\"state\":{\"runId\":\"p\",\"offerId\":\"" + OFFER + "\",\"fromId\":{\"id\":\"" + OFFER
                + "\",\"type\":\"offer\",\"status\":\"INQUIRED\",\"stage\":\"Application\",\"doneSteps\":[],"
                + "\"given\":{\"offerId\":\"" + OFFER + "\"}},\"results\":[{\"step\":\"StartFromId\",\"status\":"
                + "\"SUCCEEDED\"}]}}";

        assertEquals(2, run("", OFFER), "no terminal: the plan, then no answer");

        assertTrue(out().contains("  - an application is created on your offer, which goes INQUIRED -> APPLIED; the new"
                + " application goes CREATED -> CONFIRMED (or APPROVED, if LPG asks for an account lock: its account"
                + " lock is next then: ./uat.sh run <application id>)\n"), out());
    }

    @Test
    void anAbandonRunFromAnInquiredOfferSaysWhatItEnds() throws Exception {
        planOutput = "{\"state\":{\"runId\":\"p\",\"offerId\":\"" + OFFER + "\",\"fromId\":{\"id\":\"" + OFFER
                + "\",\"type\":\"offer\",\"status\":\"INQUIRED\",\"stage\":\"Application\",\"doneSteps\":[],"
                + "\"given\":{\"offerId\":\"" + OFFER + "\"}},\"results\":[{\"step\":\"StartFromId\",\"status\":"
                + "\"SUCCEEDED\"}]}}";
        // What the run leaves: its application ABANDONED (ended), and the offer, the application's, not listed.
        runOutput = "{\"state\":{\"runId\":\"r\",\"offerId\":\"" + OFFER + "\",\"applicationId\":\"" + APPLICATION
                + "\",\"fromId\":{\"id\":\"" + OFFER + "\",\"type\":\"offer\",\"status\":\"INQUIRED\",\"stage\":"
                + "\"Application\",\"given\":{\"offerId\":\"" + OFFER + "\"}},\"results\":[{\"step\":\"CreateApplication\","
                + "\"status\":\"SUCCEEDED\"},{\"step\":\"ReceiveApplication\",\"status\":\"SUCCEEDED\"},{\"step\":"
                + "\"AbandonApplication\",\"status\":\"SUCCEEDED\",\"message\":\"ABANDONED\"}]}}";

        assertEquals(0, run("", "abandon", OFFER, "--yes"));

        assertTrue(out().contains("Detected: offer INQUIRED -> the application stage (abandon)\n"), out());
        assertTrue(out().contains("  - an application is created on your offer, which goes INQUIRED -> APPLIED; then"
                + " the application is ABANDONED, and the offer ends\n"), out());
        assertEquals(Map.of("id", OFFER, "scenario", "abandon", "expectStage", "Application"),
                inputOf(1));
        assertTrue(out().contains("\nOpen now: nothing: every id the run knows is ended\n"), "the CLI ends with Open"
                + " now, even when nothing is: " + out());
    }

    @Test
    void aRefusedPlanSaysWhyAndRunsNothingElse() throws Exception {
        planOutput = "{\"state\":{\"failed\":true,\"fromId\":{\"id\":\"" + APPLICATION + "\"},\"results\":["
                + "{\"step\":\"StartFromId\",\"status\":\"FAILED\",\"message\":\"Refused: your application is CLOSED:"
                + " it has a credit approval; give its credit approval id\"}]}}";
        assertEquals(2, run("y\n", APPLICATION));
        assertTrue(out().contains("✘ Refused: your application is CLOSED: it has a credit approval; give its credit"
                + " approval id"), out());
        assertEquals(1, started.size());

        planOutput = "{\"state\":{\"failed\":true,\"results\":[{\"step\":\"Preflight\",\"status\":\"FAILED\","
                + "\"message\":\"Preflight failed: credentials\"}]}}";
        assertEquals(1, run("y\n", APPLICATION));
        assertTrue(out().contains("✘ Preflight failed: credentials"), out());
        assertFalse(out().contains("Preflight failed: Preflight failed"), out());
        planOutput = "{\"state\":{}}";
        assertEquals(1, run("y\n", APPLICATION));
        assertTrue(out().matches("(?s).*✘ The plan ended in an error: see its execution plan-[0-9-]+-[0-9a-f]+ in the"
                + " Step Functions console.*"), out());
        assertTrue(out().contains("  plan plan-"), "the plan's name and console link: " + out());
        planOutput = "{}";
        assertEquals(1, run("y\n", APPLICATION), "a plan with no state at all");
    }

    @Test
    void aPlanThatDoesNotEndInTimeIsAnError() throws Exception {
        planStatus = ExecutionStatus.RUNNING;

        assertEquals(3, run("y\n", APPLICATION));

        assertTrue(out().contains("did not end within 180 s, so nothing else ran"), out());
        assertEquals(1, started.size());
    }

    @Test
    void anOfferRunNeedsNoPlanAndTakesTheFirstSeller() throws Exception {
        runOutput = "{\"state\":{\"offerId\":\"amzn1.lending.offer.us.o\",\"fromId\":{\"stage\":\"Offer\",\"type\":"
                + "\"nothing\",\"status\":\"\"},\"results\":[{\"step\":\"CreateOffer\",\"status\":\"SUCCEEDED\","
                + "\"message\":\"OPEN\"},{\"step\":\"InquireOffer\",\"status\":\"SUCCEEDED\",\"message\":\"INQUIRED\"}]}}";

        assertEquals(0, run("", "offer"));

        assertEquals(List.of("id-20261019-100000"), started);
        assertEquals(Map.of("merchantIndex", 0), inputOf(0));
        assertTrue(out().contains("Open now (nothing was cleaned up):\n  offer amzn1.lending.offer.us.o INQUIRED (made"
                + " by this run)"), out());
        assertTrue(out().contains("Next: ./uat.sh run amzn1.lending.offer.us.o merchantIndex=0"), out());
    }

    @Test
    void theSellerChecksAndAStackWithoutFromIdAreRefusedBeforeAnyStart() throws Exception {
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder()
                .executions(ExecutionListItem.builder().name("happy-1").executionArn(UatTest.EXEC + "happy-1")
                        .build()).build());
        assertEquals(2, run("y\n", APPLICATION));
        assertTrue(out().contains("happy-1 is still running, and this run's seller is not known to this tool"), out());
        assertEquals(2, run("y\n", APPLICATION, "merchantIndex=0"), "the running one reads merchantIndex 0");
        assertTrue(out().contains("still running on the same seller (merchantIndex=0)"), out());
        assertEquals(2, run("y\n", APPLICATION, "merchantIndex=7"));
        assertTrue(out().contains("merchantIndex=7, but secret.json has 3 merchant tokens"), out());
        stack(false);
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder().build());
        assertEquals(2, run("y\n", APPLICATION));
        assertTrue(out().contains("has no FromId state machine (it predates runs from an id): run ./uat.sh deploy"
                + " first"), out());
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void anIdRunWithoutASellerBlocksEverySellerAndAPlanBlocksNone() throws Exception {
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder()
                .executions(ExecutionListItem.builder().name("id-1").executionArn(FROM_ID.replace(":stateMachine:",
                        ":execution:") + ":id-1").build()).build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse
                .builder().name("id-1").status(ExecutionStatus.RUNNING).input("{\"id\":\"" + APPLICATION + "\"}")
                .build());
        assertEquals(2, uat("").run(new String[] {"sfn-run", config.toString(), "happy", "merchantIndex=1"}));
        assertTrue(out().contains("id-1 is still running, a run from an id on a seller this tool does not know (no"
                + " merchantIndex), so it blocks every seller: wait for it"), out());
        assertFalse(out().contains("use another merchantIndex"), "another one would not help");

        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse
                .builder().name("plan-1").status(ExecutionStatus.RUNNING).input("{\"id\":\"x\",\"planOnly\":true}")
                .build());
        outBytes.reset();
        uat("").run(new String[] {"sfn-run", config.toString(), "happy", "merchantIndex=1"});
        assertFalse(out().contains("still running"), out());
    }

    /** One rule for the seller an execution is on, the report's: a merchantIndex that is no number names none. */
    @Test
    void anExecutionsSellerIsReadAsTheReportReadsIt() throws Exception {
        assertEquals(Optional.of(0), Uat.sellerOf(Support.mapper().readTree("{}")), "a run from nothing");
        assertEquals(Optional.of(0), Uat.sellerOf(Support.mapper().readTree("{\"merchantIndex\":null}")));
        assertEquals(Optional.of(0), Uat.sellerOf(Support.mapper().readTree("{\"merchantIndex\":\" \"}")),
                "blank: not given, as the runner reads it");
        assertEquals(Optional.of(2), Uat.sellerOf(Support.mapper().readTree("{\"merchantIndex\":2}")));
        assertEquals(Optional.of(3), Uat.sellerOf(Support.mapper().readTree("{\"merchantIndex\":\" 3\"}")),
                "spaces stripped, as the runner strips them");
        assertEquals(Optional.of(1), Uat.sellerOf(Support.mapper().readTree("{\"id\":\"x\","
                + "\"merchantIndex\":1}")));
        assertEquals(Optional.empty(), Uat.sellerOf(Support.mapper().readTree("{\"id\":\"x\"}")));
        assertEquals(Optional.empty(), Uat.sellerOf(Support.mapper().readTree("{\"id\":\"x\","
                + "\"merchantIndex\":null}")));
        assertEquals(Optional.empty(), Uat.sellerOf(Support.mapper().readTree("{\"merchantIndex\":"
                + "\"abc\"}")), "the report's rule: no number, no seller");

        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenReturn(ListExecutionsResponse.builder()
                .executions(ExecutionListItem.builder().name("happy-a").executionArn(UatTest.EXEC + "happy-a").build())
                .build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse
                .builder().name("happy-a").status(ExecutionStatus.RUNNING).input("{\"merchantIndex\":\"abc\"}")
                .build());
        assertEquals(2, uat("").run(new String[] {"sfn-run", config.toString(), "happy", "merchantIndex=1"}));
        assertTrue(out().contains("happy-a is still running with a merchantIndex that is no number, on a seller this"
                + " tool does not know, so it blocks every seller: wait for it (./uat.sh report happy-a)"), out());
    }

    /** A run started with a merchantIndex that is no number is on no seller in the listing, as in its report. */
    @Test
    void aMerchantIndexThatIsNoNumberPutsTheRunOnNoSeller() throws Exception {
        String happy = UatTest.machine("Happy");
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenAnswer(i -> ListExecutionsResponse.builder()
                .executions(happy.equals(((ListExecutionsRequest) i.getArgument(0)).stateMachineArn())
                        ? List.of(ExecutionListItem.builder().name("happy-x").executionArn(UatTest.EXEC + "happy-x")
                                .startDate(clock.instant()).build()) : List.of()).build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse
                .builder().name("happy-x").status(ExecutionStatus.FAILED).input("{\"merchantIndex\":\"abc\"}")
                .startDate(clock.instant()).stopDate(clock.instant()).build());

        assertEquals(0, uat("").run(new String[] {"sfn-seller", config.toString(), "0"}));

        assertTrue(out().contains("Seller #0: clean\nRuns in the last"), out());
        assertFalse(out().contains("happy-x"), out());
    }

    /** What is open is read live, as ./uat.sh sellers reads it: an id that cannot be read is listed, yours marked. */
    @Test
    void cleanupOfAnIdRunListsWhatReadsOpenNowYoursMarkedAndAsks() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-1";
        String ca = "amzn1.lending.creditapproval.us.c";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-1").status(ExecutionStatus.SUCCEEDED)
                .input("{}").output("{\"state\":{\"runId\":\"r\",\"offerId\":\"" + OFFER + "\",\"applicationId\":\""
                        + APPLICATION + "\",\"creditApprovalId\":\"" + ca + "\",\"fromId\":{\"given\":{"
                        + "\"applicationId\":\"" + APPLICATION + "\"}}}}").build());
        readOutput = read(ca, "ACTIVE");

        assertEquals(0, uat("n\n").run(new String[] {"sfn-cleanup", config.toString(), arn}));
        assertTrue(out().contains("This closes what id-1 left open, yours included:\n  credit approval " + ca
                + " ACTIVE (made by the run)\n  application " + APPLICATION + " not read (yours)"), out());
        assertTrue(out().contains("Not run: nothing was changed."), out());
        assertEquals(List.of(), cleanups());
        assertEquals(Map.of("read", List.of(ca, APPLICATION), "planOnly", true), inputOf(0), "one read of both, not"
                + " of the offer the application was made on");
        java.nio.file.Files.writeString(config, "apr=12\n", java.nio.file.StandardOpenOption.APPEND);
        uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"});
        assertEquals(List.of(Map.of("offerId", OFFER, "applicationId", APPLICATION, "creditApprovalId", ca)),
                cleanups(), "every id, but a run id CleanupOnly would refuse");
        assertEquals(2, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--no"}));
    }

    /**
     * The steps' expected effects decide nothing: an application the run abandoned that LPG still reads RECEIVED is
     * listed, and every id goes to CleanupOnly, which reads each and skips what has ended.
     */
    @Test
    void cleanupOfAnIdRunSendsEveryIdAndListsWhatLpgStillReadsOpen() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-5";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-5").status(ExecutionStatus.SUCCEEDED)
                .input("{}").output("{\"state\":{\"runId\":\"r\",\"applicationId\":\"" + APPLICATION
                        + "\",\"offerId\":\"" + OFFER + "\",\"fromId\":{\"id\":\"" + APPLICATION
                        + "\",\"status\":\"RECEIVED\",\"stage\":\"Application\",\"given\":{\"applicationId\":\""
                        + APPLICATION + "\"}},\"results\":[{\"step\":\"AbandonApplication\",\"status\":\"SUCCEEDED\","
                        + "\"id\":\"" + APPLICATION + "\"}]}}").build());
        readOutput = read(APPLICATION, "RECEIVED");

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));

        assertTrue(out().contains("yours included:\n  application " + APPLICATION + " RECEIVED (yours)\n▸"), out());
        assertEquals(List.of(Map.of("applicationId", APPLICATION, "offerId", OFFER)), cleanups(),
                "the offer goes too: CleanupOnly ignores it beside its application");
    }

    /** LPG's answer decides, not the steps': a confirmed application that now reads ABANDONED leaves nothing. */
    @Test
    void cleanupOfAnIdRunWhoseIdsReadEndedHasNothingToClean() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-10";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-10").status(ExecutionStatus.SUCCEEDED).input("{}").output(RUN).build());
        readOutput = read(APPLICATION, "ABANDONED");

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));

        assertTrue(out().contains("✔ Nothing to clean: what id-10 made or was given has ended."), out());
        assertEquals(List.of(), cleanups());
    }

    /** A read that fails says so, lists each id as not read, and the cleanup still goes ahead with every id. */
    @Test
    void aReadThatFailsListsEachIdNotReadAndCleansUpAll() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-11";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-11").status(ExecutionStatus.SUCCEEDED).input("{}").output(RUN).build());
        readStatus = ExecutionStatus.FAILED;

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));

        assertTrue(out().contains("! The statuses were not read: the read ended in an error"), out());
        assertTrue(out().contains("  application " + APPLICATION + " not read (yours)"), out());
        assertEquals(List.of(Map.of("applicationId", APPLICATION)), cleanups());
    }

    /** A read that cannot even start is no reason not to clean up: each id is listed as not read. */
    @Test
    void aReadThatCannotStartListsEachIdNotRead() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-12";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-12").status(ExecutionStatus.SUCCEEDED).input("{}").output(RUN).build());
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenAnswer(i -> {
            StartExecutionRequest r = i.getArgument(0);
            if (r.name().startsWith("read-")) {
                throw SfnException.builder().message("throttled").build();
            }
            started.add(r.name());
            return StartExecutionResponse.builder().executionArn(r.stateMachineArn().replace(":stateMachine:",
                    ":execution:") + ":" + r.name()).build();
        });

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));

        assertTrue(out().contains("! The statuses were not read (AWS call failed: SfnException)\nThis closes"), out());
        assertTrue(out().contains("  application " + APPLICATION + " not read (yours)"), out());
        assertEquals(1, started.size(), "the cleanup");
    }

    /** A plan read the id and changed nothing: even one that ended with the partner's ids is no run to clean up. */
    @Test
    void aPlanThatSucceededIsNoRunToCleanUp() throws Exception {
        String plan = FROM_ID.replace(":stateMachine:", ":execution:") + ":plan-2";
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse
                .builder().executionArn(plan).name("plan-2").status(ExecutionStatus.SUCCEEDED)
                .input("{\"id\":\"" + APPLICATION + "\",\"planOnly\":true}").output("{\"state\":{\"runId\":\"r\","
                        + "\"applicationId\":\"" + APPLICATION + "\"}}").build());

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), plan, "--yes"}));

        assertTrue(out().contains("Nothing to clean: plan-2"), out());
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));
    }

    @Test
    void anIdRunThatStartedAScenarioKeepsItsRunIdForCleanup() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-2";
        String runId = "id-2-12345678-1234-1234-1234-123456789012-happy";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-2").status(ExecutionStatus.SUCCEEDED).input("{}")
                .output("{\"state\":{\"runId\":\"" + runId + "\",\"offerId\":\"amzn1.lending.offer.us.o\","
                        + "\"loanId\":\"amzn1.lending.loan.us.l\"}}").build());

        uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"});

        assertEquals(runId, cleanups().get(0).get("runId"));
    }

    @Test
    void theRequestTakesOnlyItsOwnOptions() {
        assertTrue(IdRunRequest.asked(List.of(APPLICATION)));
        assertTrue(IdRunRequest.asked(List.of("offer")));
        assertTrue(IdRunRequest.asked(List.of("repayments", "amzn1.lending.loan.us.l")));
        assertFalse(IdRunRequest.asked(List.of("repayments")), "the repayments test");
        assertFalse(IdRunRequest.asked(List.of("reject", "merchantIndex=1")), "the reject test");
        assertFalse(IdRunRequest.asked(List.of()));
        IdRunRequest repayments = IdRunRequest.parse(List.of("repayments", "amzn1.lending.loan.us.l", "--yes"));
        assertEquals(Map.of("id", "amzn1.lending.loan.us.l", "repayments", true), repayments.input(false));
        assertTrue(repayments.yes());
        assertEquals(Map.of("id", APPLICATION, "scenario", "abandon"), IdRunRequest.parse(List.of("abandon",
                APPLICATION)).input(false));
        String refused = assertThrows(IllegalArgumentException.class, () -> IdRunRequest.parse(List.of(APPLICATION,
                "skipPreflight=true"))).getMessage();
        assertTrue(refused.startsWith("A run from an id takes only merchantIndex=N and --yes, and the run settings"
                + " (pricing, amount, apr, repaymentRate, term, termUnit, processingFee) as key=value"), refused);
        assertFalse(refused.contains("skipPreflight"), "the option is not echoed");
        assertEquals("failAfterStep is for tests, not a run from an id", assertThrows(IllegalArgumentException.class,
                () -> IdRunRequest.parse(List.of(APPLICATION, "failAfterStep=CreateLoan"))).getMessage());
        assertEquals("loseAnswerAfterStep is for tests, not a run from an id", assertThrows(
                IllegalArgumentException.class, () -> IdRunRequest.parse(List.of("offer",
                        "loseAnswerAfterStep=CreateOffer"))).getMessage());
        assertEquals("Give merchantIndex once", assertThrows(IllegalArgumentException.class, () -> IdRunRequest
                .parse(List.of(APPLICATION, "merchantIndex=1", "merchantIndex=2"))).getMessage());
        assertEquals("Give apr once", assertThrows(IllegalArgumentException.class, () -> IdRunRequest.parse(List.of(
                APPLICATION, "apr=0.1", "apr=0.2"))).getMessage());
        assertEquals("Run option 2 (amount) has no value", assertThrows(IllegalArgumentException.class,
                () -> IdRunRequest.parse(List.of(APPLICATION, "apr=0.1", "amount="))).getMessage());
    }

    @Test
    void theRunSettingsAreCheckedBeforeAnyCallAndUatConfigsGoWithThem() throws Exception {
        assertEquals(Map.of("amount", 5000L, "termUnit", "WEEK"), IdRunRequest.parse(List.of("offer", "amount=5000",
                "termUnit=WEEK")).settings());
        assertEquals("Invalid run option: apr (a fraction, e.g. 0.12 for 12%)", assertThrows(
                IllegalArgumentException.class, () -> IdRunRequest.parse(List.of(APPLICATION, "apr=12"))).getMessage());
        String loan = "amzn1.lending.loan.us.l";
        assertEquals("Invalid run option: includeRepayments (needs termUnit MONTH: installments are monthly)",
                assertThrows(IllegalArgumentException.class, () -> IdRunRequest.parse(List.of("repayments", loan,
                        "termUnit=WEEK"))).getMessage(), "checked with the run's repayments");
        assertEquals(Map.of("uatConfig", Map.of("apr", "0.09")), IdRunRequest.parse(List.of("repayments", loan))
                .withSettings(Map.of("termUnit", "WEEK", "apr", "0.09", "pricing", "APR")).settings(),
                "uat.config's termUnit and pricing are not sent: the loan's own decide");
        assertEquals(Map.of("uatConfig", Map.of("termUnit", "WEEK")), IdRunRequest.parse(List.of(APPLICATION))
                .withSettings(Map.of("termUnit", "WEEK")).settings(), "but it is for any other run");
        assertEquals("Invalid uat.config setting: termUnit (DAY, WEEK or MONTH)", assertThrows(
                IllegalArgumentException.class, () -> IdRunRequest.parse(List.of("repayments", loan)).withSettings(
                        Map.of("termUnit", "YEAR"))).getMessage(), "a bad uat.config blocks a repayments run too");
        assertEquals("Invalid uat.config setting: amount (must be > 0)", assertThrows(IllegalArgumentException.class,
                () -> IdRunRequest.parse(List.of(APPLICATION)).withSettings(Map.of("amount", "-1"))).getMessage(),
                "and any other run from an id");
        Files.writeString(config, "apr=0.09\nterm=6\n", java.nio.file.StandardOpenOption.APPEND);

        planOutput = PLAN.replace("\"results\"", "\"terms\":{\"values\":{\"amount\":40000,\"apr\":0.07,\"term\":3,"
                + "\"termUnit\":\"MONTH\",\"processingFee\":0},\"from\":{\"amount\":\"your application\",\"apr\":"
                + "\"uat.config\",\"term\":\"run option\",\"termUnit\":\"your application\",\"processingFee\":"
                + "\"default\"}},\"results\"");

        assertEquals(0, run("y\n", APPLICATION, "term=3"));

        assertTrue(out().contains("Detected: application RECEIVED -> the application stage (done by you:"
                + " CreateApplication, ReceiveApplication)\nTerms: amount 40000 (your application) · apr 0.07"
                + " (uat.config) · term 3 (run option) · termUnit MONTH (your application) · processingFee 0"
                + " (default)\n"), out());

        Map<String, Object> settings = Map.of("term", 3, "uatConfig", Map.of("apr", "0.09", "term", "6"));
        Map<String, Object> plan = new java.util.LinkedHashMap<>(Map.of("id", APPLICATION, "planOnly", true));
        plan.putAll(settings);
        assertEquals(plan, inputOf(0));
        Map<String, Object> go = new java.util.LinkedHashMap<>(Map.of("id", APPLICATION, "expectStage",
                "Application"));
        go.putAll(settings);
        assertEquals(go, inputOf(1), "the run takes the same settings as its plan");
        assertEquals(2, uat("").run(new String[] {"sfn-run", config.toString(), APPLICATION, "pricing=X"}));
        assertEquals(2, started.size(), "a bad setting starts nothing");
    }

    /** A named test gets uat.config's run settings too, under uatConfig, and a run option is checked with them. */
    @Test
    void aNamedRunTakesUatConfigsSettingsAndRefusesItsOwnUatConfig() throws Exception {
        Files.writeString(config, "termUnit=WEEK\n", java.nio.file.StandardOpenOption.APPEND);

        assertEquals(2, run("", "repayments"), "uat.config's WEEK and the repayments test, before any start");
        assertTrue(out().contains("uat.config sets termUnit WEEK"), out());
        assertEquals(2, run("", "happy", "uatConfig=x"));
        assertTrue(out().contains("Invalid run option: uatConfig (it comes from uat.config"), out());
        assertEquals(List.of(), started);

        Files.writeString(config, "apr=12\n", java.nio.file.StandardOpenOption.APPEND);
        assertEquals(2, uat("").run(new String[] {"check", config.toString()}));
        assertTrue(out().contains("Invalid uat.config setting: apr"), out());
        assertEquals(List.of(), started);
        Files.writeString(config, Files.readString(config).replace("apr=12\n", ""));

        run("", "happy", "amount=5000");

        assertEquals(Map.of("amount", 5000, "uatConfig", Map.of("termUnit", "WEEK")), inputOf(0));
    }

    @Test
    void helpRunNamesTheIdRuns() throws Exception {
        assertEquals(0, uat("").run(new String[] {"help-run"}));
        assertTrue(out().contains("From an LPG id, one stage, no cleanup: ./uat.sh run [reject|abandon|repayments]"
                + " <LPG id>"), out());
    }

    @Test
    void aQuestionThatCannotBeReadIsNamed() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("closed");
            }
        };
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        Uat uat = new Uat(new Uat.Io(broken, out, out), () -> new AwsClients(cfn, sfn), clock, d -> clock.plus(d),
                dir.resolve("reports"));

        assertEquals(2, uat.run(new String[] {"sfn-run", config.toString(), APPLICATION}));
        assertTrue(out().contains("Cannot read the terminal: IOException"), out());
        assertEquals(1, started.size(), "the plan only");
    }

    @Test
    void aPlanThatFailedSaysSoAndAPlanIsNoRunToReportOrCleanUp() throws Exception {
        planStatus = ExecutionStatus.FAILED;
        planOutput = null;
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            String arn = ((DescribeExecutionRequest) i.getArgument(0)).executionArn();
            String name = arn.substring(arn.lastIndexOf(':') + 1);
            return DescribeExecutionResponse.builder().executionArn(arn).name(name).status(ExecutionStatus.FAILED)
                    .input("{\"id\":\"" + APPLICATION + "\",\"planOnly\":true}").cause("{\"results\":[{\"step\":"
                            + "\"Preflight\",\"status\":\"SUCCEEDED\",\"message\":\"credentials OK\"}]}").build();
        });
        assertEquals(1, run("y\n", APPLICATION));
        assertTrue(out().contains("✘ The plan ended in an error"), out());
        assertFalse(out().contains("credentials OK"), "a passed row is not why");

        String plan = FROM_ID.replace(":stateMachine:", ":execution:") + ":plan-1";
        assertEquals(0, uat("").run(new String[] {"sfn-report", config.toString(), plan}));
        assertTrue(out().contains("✔ plan-1 is a plan: it read the id and changed nothing, so it has no report."),
                out());
        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), plan}));
        assertTrue(out().contains("Nothing to clean: plan-1"), out());
    }

    @Test
    void aStoppedIdRunMarksYourIdFromItsInputAndAnEndedOneHasNothingToClean() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-3";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-3").status(ExecutionStatus.ABORTED)
                .input("{\"id\":\"" + APPLICATION + "\"}").build());
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenReturn(GetExecutionHistoryResponse
                .builder().events(UatTest.exited(1, "Start from id", "{\"state\":{\"runId\":\"r\",\"applicationId\":\""
                        + APPLICATION + "\"}}")).build());

        assertEquals(0, uat("n\n").run(new String[] {"sfn-cleanup", config.toString(), arn}));
        assertTrue(out().contains("  application " + APPLICATION + " not read (yours)"), out());

        String ended = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-4";
        readOutput = read(APPLICATION, "REJECTED");
        described(DescribeExecutionResponse.builder()
                .executionArn(ended).name("id-4").status(ExecutionStatus.SUCCEEDED)
                .input("{}").output("{\"state\":{\"runId\":\"r\",\"applicationId\":\"" + APPLICATION
                        + "\",\"fromId\":{\"id\":\"" + APPLICATION + "\",\"status\":\"RECEIVED\",\"stage\":"
                        + "\"Application\",\"given\":{\"applicationId\":\"" + APPLICATION + "\"}},\"results\":[{"
                        + "\"step\":\"RejectApplication\",\"status\":\"SUCCEEDED\",\"id\":\"" + APPLICATION
                        + "\"}]}}").build());
        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), ended}));
        assertTrue(out().contains("✔ Nothing to clean: what id-4 made or was given has ended."), out());
        assertEquals(2, uat("").run(new String[] {"sfn-cleanup", config.toString(), "--yes"}), "a bare --yes");
    }

    @Test
    void aMalformedIdOrATokenIsRefusedUnshownAndMerchantIndexIsGivenOnce() {
        String pasted = "amzn1.lending.offer.us.";
        String refused = assertThrows(IllegalArgumentException.class, () -> IdRunRequest.parse(List.of(pasted)))
                .getMessage();
        assertEquals("That is not an LPG id (not shown): a run starts from an offer, application, credit approval or"
                + " loan id", refused);
        String token = "amzn1.lending.loan.us.secretlike";
        String shown = assertThrows(IllegalArgumentException.class, () -> IdRunRequest.parse(List.of(token),
                List.of(token))).getMessage();
        assertFalse(shown.contains("secretlike"), shown);
        String lock = "amzn1.lending.accountlock.us.k1";
        assertEquals(lock, IdRunRequest.parse(List.of(lock)).id(), "the plan says what to give instead of a lock id");
        assertEquals(Map.of("merchantIndex", 2), IdRunRequest.parse(List.of("offer", "merchantIndex=2")).input(false),
                "an offer run takes the seller given");
        assertEquals("Give merchantIndex once", assertThrows(IllegalArgumentException.class,
                () -> IdRunRequest.parse(List.of(APPLICATION, "merchantIndex=1", "merchantIndex=2"))).getMessage());
    }

    /** A repayments run's schedule is no id Open now lists: it goes to CleanupOnly with the loan, as every other id. */
    @Test
    void cleanupOfARepaymentsRunKeepsTheSchedule() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-6";
        String loan = "amzn1.lending.loan.us.l";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-6").status(ExecutionStatus.SUCCEEDED).input("{}")
                .output("{\"state\":{\"runId\":\"r\",\"loanId\":\"" + loan + "\",\"repaymentScheduleId\":\"s-1\","
                        + "\"fromId\":{\"id\":\"" + loan + "\",\"type\":\"loan\",\"status\":\"ACTIVE\",\"stage\":"
                        + "\"Repayments\",\"given\":{\"loanId\":\"" + loan + "\"}}}}").build());

        uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"});

        assertEquals(List.of(Map.of("loanId", loan, "repaymentScheduleId", "s-1")), cleanups());
    }

    @Test
    void cleanupOfAnOfferOnlyRunSaysItIsLeftToExpire() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-7";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-7").status(ExecutionStatus.SUCCEEDED).input("{}")
                .output("{\"state\":{\"runId\":\"r\",\"offerId\":\"amzn1.lending.offer.us.o\",\"fromId\":{"
                        + "\"type\":\"nothing\",\"stage\":\"Offer\"}}}").build());
        readOutput = read("amzn1.lending.offer.us.o", "INQUIRED, expires 2026-12-11");

        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn}));

        assertTrue(out().contains("but for an offer, which no cleanup can close: it ends when it expires, and a new run"
                + " can still make its own offer (if LPG refuses it for your product"), out());
        assertEquals(List.of(), cleanups(), "nothing but the read");

        // An offer read APPLIED has an application cleanup abandons, and one not read may: both are closed.
        for (String status : List.of("APPLIED, expires 2026-12-11", "")) {
            readOutput = status.isEmpty() ? "{\"state\":{\"results\":[]}}" : read("amzn1.lending.offer.us.o", status);
            outBytes.reset();
            assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}), out());
            assertTrue(out().contains("This closes what id-7 left open, yours included:\n  offer amzn1.lending.offer.us.o"),
                    out());
            assertFalse(out().contains("Nothing to clean"), out());
            assertEquals("amzn1.lending.offer.us.o", cleanups().get(cleanups().size() - 1).get("offerId"),
                    cleanups().toString());
        }
    }

    /** The question can take a while: a run that started meanwhile on the seller is caught before the run. */
    @Test
    void aRunThatStartedDuringTheQuestionIsCaught() throws Exception {
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenAnswer(i -> started.isEmpty()
                ? ListExecutionsResponse.builder().build() : ListExecutionsResponse.builder().executions(
                        ExecutionListItem.builder().name("happy-9").executionArn(UatTest.EXEC + "happy-9").build())
                        .build());

        assertEquals(2, run("y\n", APPLICATION, "merchantIndex=0"));

        assertTrue(out().contains("happy-9 is still running on the same seller"), out());
        assertEquals(1, started.size(), "the plan only");
    }

    /** A failed run's cause is the state before its failing stage: what that stage made is found in its history. */
    @Test
    void cleanupOfAFailedIdRunListsWhatItsFailingStageMade() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-8";
        String ca = "amzn1.lending.creditapproval.us.c";
        String loan = "amzn1.lending.loan.us.l8";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-8").status(ExecutionStatus.FAILED).input("{}")
                .cause("{\"runId\":\"r\",\"fromId\":{\"id\":\"" + ca + "\",\"type\":"
                        + "\"credit approval\",\"status\":\"ACTIVE\",\"stage\":\"Loan\",\"given\":{\"creditApprovalId\":\""
                        + ca + "\"}}}").build());
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenReturn(GetExecutionHistoryResponse
                .builder().events(UatTest.exited(1, "Create loan", "{\"state\":{\"runId\":\"r\",\"creditApprovalId\":\""
                        + ca + "\",\"loanId\":\"" + loan + "\"}}")).build());

        assertEquals(2, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn}), "no answer: exit 2");

        assertTrue(out().contains("  loan " + loan + " "), out());
        assertEquals(List.of(), cleanups(), "nothing but the read");
    }

    @Test
    void anIdRunsExpectedStageIsReportedInput() {
        assertTrue(Uat.REPORTED_INPUT.contains("expectStage"), "./uat.sh report writes the input run wrote");
    }

    @Test
    void uatConfigsRunSettingsAreReportedInput() {
        assertEquals(Map.of("id", APPLICATION, "uatConfig", Map.of("apr", "0.09")), Uat.reported(Map.of("id",
                APPLICATION, "other", 1, "uatConfig", Map.of("apr", "0.09", "x", "1"))),
                "./uat.sh report shows the settings the run used, and only those");
        assertEquals(Map.of("uatConfig", "x"), Uat.reported(Map.of("uatConfig", "x")), "not a map: kept as given");
    }

    @Test
    void anIdRunWhoseReportCannotBeBuiltStillSaysItCleansNothingUp() throws Exception {
        runOutput = "{\"state\":{\"results\":\"x\"}}";

        run("", "offer");

        assertTrue(out().contains("! Report not built ("), out());
        assertTrue(out().matches("(?s).*! A run from an id cleans nothing up: ./uat.sh cleanup id-[0-9-]+ lists what it"
                + " left open.*"), out());
    }

    /**
     * An application stage that recorded no application may have made one: if its offer reads APPLIED, the offer goes
     * to CleanupOnly; one that reads INQUIRED has none.
     */
    @Test
    void cleanupOfAnApplicationStageWithNoApplicationIdSendsItsOffer() throws Exception {
        String arn = FROM_ID.replace(":stateMachine:", ":execution:") + ":id-9";
        String offer = "amzn1.lending.offer.us.o9";
        described(DescribeExecutionResponse.builder()
                .executionArn(arn).name("id-9").status(ExecutionStatus.SUCCEEDED).input("{}")
                .output("{\"state\":{\"runId\":\"r\",\"offerId\":\"" + offer + "\",\"fromId\":{\"id\":\"" + offer
                        + "\",\"type\":\"offer\",\"status\":\"INQUIRED\",\"stage\":\"Application\",\"given\":{\"offerId\":\""
                        + offer + "\"}}}}").build());

        readOutput = read(offer, "APPLIED");

        uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"});

        assertTrue(out().contains("yours included:\n  offer " + offer + " APPLIED (yours)\n  an application the run"
                + " may have made without its id: cleanup looks for it on offer " + offer + "\n"), out());
        assertEquals(offer, cleanups().get(0).get("offerId"));

        outBytes.reset();
        started.clear();
        readOutput = read(offer, "INQUIRED");
        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));
        assertTrue(out().contains("but for an offer, which no cleanup can close"), "an INQUIRED offer has no"
                + " application: " + out());
        assertEquals(1, started.size(), "the read only");

        outBytes.reset();
        started.clear();
        readOutput = read(offer, "INQUIRED, expires 2026-12-11");
        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));
        assertTrue(out().contains("but for an offer, which no cleanup can close"), "the expiry date is not part of"
                + " the status: " + out());
        assertEquals(1, started.size(), "the read only");

        outBytes.reset();
        readOutput = read(offer, "EXPIRED");
        assertEquals(0, uat("").run(new String[] {"sfn-cleanup", config.toString(), arn, "--yes"}));
        assertTrue(out().contains("✔ Nothing to clean: what id-9 made or was given has ended."), "an expired offer's"
                + " application has ended: " + out());
    }

    @Test
    void aRunRefusedAfterItsPlanSaysItMadeNothing() throws Exception {
        runOutput = "{\"state\":{\"runId\":\"r\",\"failed\":true,\"fromId\":{\"id\":\"" + APPLICATION + "\"},"
                + "\"results\":[{\"step\":\"StartFromId\",\"status\":\"FAILED\",\"message\":\"Refused: your"
                + " application changed since the plan\"}]}}";

        assertEquals(1, run("", APPLICATION, "--yes"), "a refused run fails");

        assertTrue(out().contains("Open now: nothing: the run made nothing and changed nothing of yours"), out());
    }

    @Test
    void anOfferRunSaysCleanupCannotCloseItsOffer() throws Exception {
        runOutput = "{\"state\":{\"runId\":\"r\",\"offerId\":\"amzn1.lending.offer.us.o\",\"fromId\":{\"type\":"
                + "\"nothing\",\"stage\":\"Offer\"},\"results\":[{\"step\":\"CreateOffer\",\"status\":\"SUCCEEDED\","
                + "\"id\":\"amzn1.lending.offer.us.o\"}]}}";

        assertEquals(0, run("", "offer"));

        assertTrue(out().contains("Clean up: nothing cleanup can close: the offer ends when it expires, and a new run"
                + " can still make its own offer (if LPG refuses it for your product"), out());
    }

    @Test
    void anOfferRunThatLostItsOffersAnswerSaysAnOfferMayExist() throws Exception {
        runOutput = "{\"state\":{\"runId\":\"r\",\"fromId\":{\"type\":\"nothing\",\"stage\":\"Offer\"},\"results\":["
                + "{\"step\":\"CreateOffer\",\"status\":\"FAILED\",\"message\":\"outcome unknown"
                + com.amazon.lending.uat.steps.CreateOffer.MAY_EXIST + "\"}]}}";

        run("", "offer");

        assertTrue(out().contains("Open now (nothing was cleaned up):\n  offer (id not recorded) may exist (made by this"
                + " run)"), out());
        assertFalse(out().contains("every id the run knows is ended"), out());
        assertTrue(out().contains("Clean up: nothing cleanup can close: the offer ends when it expires"), out());
    }

    @Test
    void aRunFromAnIdNeedsNoSecretFileAndTheLambdaChecksItsMerchantIndex() throws Exception {
        Files.delete(dir.resolve("secret.json"));

        run("y\n", APPLICATION, "merchantIndex=7");

        assertFalse(out().contains("merchantIndex=7, but"), out());
        assertEquals(7, inputOf(0).get("merchantIndex"), "sent as given: the Lambda checks it against the stack's tokens");
    }

    @Test
    void withNoSecretFileAnIdOfATypeNoRunStartsFromIsRefusedUnshown() throws Exception {
        Files.delete(dir.resolve("secret.json"));
        String token = "amzn1.lending.merchant.us.possiblyatoken";

        assertEquals(2, run("", token));

        assertTrue(out().contains("That is not an LPG id (not shown)"), out());
        assertFalse(out().contains("possiblyatoken"), out());
        assertTrue(started.isEmpty(), "nothing started, nothing sent");
    }

    /** A merchant token from the secret file, typed where the id goes, is refused unshown. */
    @Test
    void aSecretFileTokenGivenAsTheIdIsRefusedUnshown() throws Exception {
        String token = "amzn1.lending.loan.us.secretfiletoken";
        java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>(com.amazon.lending.uat.config.TestKeys
                .fields());
        fields.put(com.amazon.lending.uat.config.PartnerSecret.MERCHANT_TOKENS, List.of(token));
        Files.writeString(dir.resolve("secret.json"), com.amazon.lending.uat.config.FakeSecrets.json(fields));

        assertEquals(2, run("", token));

        assertTrue(out().contains("That is not an LPG id (not shown)"), out());
        assertFalse(out().contains("secretfiletoken"), out());
    }
}
