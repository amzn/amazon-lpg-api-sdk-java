/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.uat.steps.TestCase;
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
import software.amazon.awssdk.services.sfn.model.ExecutionDoesNotExistException;
import software.amazon.awssdk.services.sfn.model.ExecutionListItem;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryRequest;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryResponse;
import software.amazon.awssdk.services.sfn.model.ListExecutionsRequest;
import software.amazon.awssdk.services.sfn.model.ListExecutionsResponse;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;
import software.amazon.awssdk.services.sfn.model.SfnException;
import software.amazon.awssdk.services.sfn.model.StartExecutionResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** {@code ./uat.sh sellers}, {@code seller <N>}, {@code cleanup seller <N>} and {@code cleanup <LPG id>}. */
class UatSellersTest {
    private static final String P = "amzn1.lending.";
    private static final String LOAN = P + "loan.us.l";
    private static final String CA = P + "creditapproval.us.c";
    private static final String APP = P + "application.us.a";
    private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");
    private static final String RUN_ID = "happy-3-12345678-1234-1234-1234-123456789012-happy";

    @TempDir
    private Path dir;
    private Path config;
    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final CloudFormationClient cfn = mock(CloudFormationClient.class);
    private final SfnClient sfn = mock(SfnClient.class);
    private final UatTest.MutableClock clock = new UatTest.MutableClock(NOW);
    /** The executions each machine lists, and how each describes, by name. */
    private final Map<String, List<ExecutionListItem>> listed = new HashMap<>();
    private final Map<String, DescribeExecutionResponse> described = new HashMap<>();
    private final List<StartExecutionRequest> started = new ArrayList<>();
    private String readOutput = "{\"state\":{\"results\":[]}}";
    private boolean fromId = true;

    @BeforeEach
    void setUp() throws IOException {
        config = UatConfigs.write(dir, "fake-a", "fake-b", "fake-c");
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenAnswer(i -> {
            List<Output> outputs = new ArrayList<>(UatTest.outputs());
            if (fromId) {
                outputs.add(Output.builder().outputKey("FromIdStateMachineArn").outputValue(machine("FromId")).build());
            }
            return DescribeStacksResponse.builder().stacks(Stack.builder().outputs(outputs).build()).build();
        });
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenAnswer(i -> {
            ListExecutionsRequest r = i.getArgument(0);
            List<ExecutionListItem> all = listed.getOrDefault(r.stateMachineArn(), List.of());
            if (r.statusFilterAsString() != null) {
                all = all.stream().filter(e -> "RUNNING".equals(described.get(e.executionArn()).statusAsString()))
                        .toList();
            }
            return ListExecutionsResponse.builder().executions(all).build();
        });
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            String arn = ((DescribeExecutionRequest) i.getArgument(0)).executionArn();
            String name = arn.substring(arn.lastIndexOf(':') + 1);
            if (name.startsWith("read-")) {
                return DescribeExecutionResponse.builder().name(name).status("SUCCEEDED").output(readOutput).build();
            }
            if (name.startsWith("cleanup-")) {
                return DescribeExecutionResponse.builder().name(name).status("SUCCEEDED").input("{}").startDate(NOW)
                        .stopDate(NOW).output("{\"state\":{\"results\":[{\"step\":\"CleanupOnly\",\"status\":"
                                + "\"SUCCEEDED\",\"message\":\"clean\"}]}}").build();
            }
            DescribeExecutionResponse d = described.get(arn);
            if (d == null) {
                throw ExecutionDoesNotExistException.builder().message("no").build();
            }
            return d;
        });
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class)))
                .thenReturn(GetExecutionHistoryResponse.builder().build());
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenAnswer(i -> {
            StartExecutionRequest r = i.getArgument(0);
            started.add(r);
            return StartExecutionResponse.builder().executionArn(r.stateMachineArn().replace(":stateMachine:",
                    ":execution:") + ":" + r.name()).build();
        });
    }

    private static String machine(String suffix) {
        return UatTest.machine(suffix);
    }

    /** An execution of {@code suffix}'s machine, {@code minutes} before now. */
    /** A test execution: its machine's suffix, name, status and error. */
    private record Ex(String suffix, String name, String status, String error) {
    }

    private static Ex ex(String suffix, String name, String status, String error) {
        return new Ex(suffix, name, status, error);
    }

    private void execution(Ex ex, int minutesAgo, String input, String output) {
        String suffix = ex.suffix();
        String name = ex.name();
        String status = ex.status();
        String error = ex.error();
        String arn = machine(suffix).replace(":stateMachine:", ":execution:") + ":" + name;
        Instant start = NOW.minusSeconds(60L * minutesAgo);
        listed.computeIfAbsent(machine(suffix), k -> new ArrayList<>()).add(ExecutionListItem.builder().name(name)
                .executionArn(arn).startDate(start).build());
        described.put(arn, DescribeExecutionResponse.builder().name(name).executionArn(arn).status(status)
                .error(error).startDate(start).input(input).output(output).cause(output).build());
    }

    /** Gives the execution {@code name} of {@code suffix}'s machine a stop time, {@code minutesAgo} before now. */
    private void stopped(String suffix, String name, int minutesAgo) {
        String arn = machine(suffix).replace(":stateMachine:", ":execution:") + ":" + name;
        described.put(arn, described.get(arn).toBuilder().stopDate(NOW.minusSeconds(60L * minutesAgo)).build());
    }

    private int run(String stdin, String... args) throws InterruptedException {
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        return new Uat(new Uat.Io(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)), out, out),
                () -> new AwsClients(cfn, sfn), clock, clock::plus, dir.resolve("reports")).run(args);
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    /** Seller 0 clean, 1 running, 2 left a loan and credit approval open (the loan since closed), an id run's open. */
    private void history() {
        execution(ex("Happy", "happy-1", "SUCCEEDED", null), 30, "{\"merchantIndex\":0}", "{}");
        execution(ex("Happy", "happy-2", "RUNNING", null), 1, "{\"merchantIndex\":1}", null);
        execution(ex("Happy", "happy-3", "ABORTED", null), 20, "{\"merchantIndex\":2}", "{\"state\":{\"runId\":\"" + RUN_ID + "\","
                + "\"loanId\":\"" + LOAN + "\",\"creditApprovalId\":\"" + CA + "\",\"offerId\":\"" + P + "offer.us.o\"}}");
        execution(ex("Happy", "happy-old", "ABORTED", null), 60 * 24 * 100, "{\"merchantIndex\":0}", "{\"state\":{"
                + "\"loanId\":\"" + P + "loan.us.old\"}}");
        execution(ex(TestCase.FROM_ID, "id-1", "SUCCEEDED", null), 10, "{\"id\":\"" + APP + "\"}", "{\"state\":{"
                + "\"applicationId\":\"" + APP + "\"}}");
        execution(ex(TestCase.FROM_ID, "plan-1", "SUCCEEDED", null), 11, "{\"id\":\"" + APP + "\",\"planOnly\":true}",
                "{}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + LOAN + "\",\"message\":\"CLOSED\"},"
                + "{\"step\":\"ReadId\",\"id\":\"" + CA + "\",\"message\":\"ACTIVE\"},{\"step\":\"ReadId\",\"id\":\""
                + APP + "\",\"message\":\"CONFIRMED\"},{\"step\":\"Other\"}]}}";
    }

    @Test
    void sellersSaysWhichIsCleanBusyOrNeedsCleanupAndReadsTheOpenIdsOnce() throws Exception {
        history();

        assertEquals(0, run("", "sfn-sellers", config.toString(), "--unassigned"));

        String out = out();
        assertTrue(out.contains("  #0  clean         last: happy-1 PASSED"), out);
        assertTrue(out.contains("  #1  busy          happy-2 is running"), out);
        assertTrue(out.contains("  #2  NEEDS CLEANUP 1 open: ./uat.sh cleanup seller 2\n        credit approval " + CA
                + " ACTIVE (from happy-3)"), out);
        assertFalse(out.contains("happy-old"), "older than 90 days");
        assertTrue(out.contains("Runs from an id given no seller:\n  id-1 PASSED"), out);
        assertTrue(out.contains("    open: application " + APP + " CONFIRMED (yours, given to id-1)"), out);
        assertTrue(out.strip().endsWith(Sellers.SCOPE), out);
        assertEquals(1, started.size(), "one read");
        assertFalse(out.contains("  plan read-"), "a read is quiet: no console link");
        assertTrue(started.get(0).name().startsWith("read-"), started.get(0).name());
        assertTrue(started.get(0).input().contains("\"planOnly\":true"), started.get(0).input());
        assertFalse(started.get(0).input().contains("offer.us.o"), "offers expire on their own: not read");
    }

    @Test
    void sellersAndCleanupNeedNoSecretFile() throws Exception {
        history();
        Files.delete(dir.resolve("secret.json"));

        assertEquals(0, run("", "sfn-sellers", config.toString()));
        assertTrue(out().contains("  #2  NEEDS CLEANUP 1 open: ./uat.sh cleanup seller 2"), out());
        outBytes.reset();
        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("credit approval " + CA), out());
        int before = started.size();
        assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"), out());
        assertTrue(started.subList(before, started.size()).stream().anyMatch(r -> r.stateMachineArn().endsWith(
                "-CleanupOnly")), "cleanup seller started one");
        // happy-2 ends, so cleanup <id> is not refused for a run going on.
        String happy2 = machine("Happy").replace(":stateMachine:", ":execution:") + ":happy-2";
        described.put(happy2, described.get(happy2).toBuilder().status("SUCCEEDED").build());
        before = started.size();
        assertEquals(0, run("", "sfn-cleanup", config.toString(), LOAN, "--yes"), out());
        assertTrue(started.subList(before, started.size()).stream().anyMatch(r -> r.stateMachineArn().endsWith(
                "-CleanupOnly")), "cleanup <id> started one");
    }

    @Test
    void aSellerShowsItsRunsAndAStackWithoutFromIdReadsNothing() throws Exception {
        history();
        fromId = false;

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));

        assertTrue(out().contains("Seller #2: NEEDS CLEANUP\nRuns in the last 90 days, newest first:\n  happy-3"
                + " STOPPED"), out());
        assertTrue(out().contains("loan " + LOAN + " not read (from happy-3)"), out());
        assertTrue(started.isEmpty());
        assertEquals(2, run("", "sfn-seller", config.toString(), "x"));
        assertEquals(2, run("", "sfn-sellers", config.toString(), "--all"));
    }

    @Test
    void cleanupSellerListsAsksAndCleansUpEachRunThatLeftSomethingOpen() throws Exception {
        history();

        assertEquals(0, run("n\n", "sfn-cleanup", config.toString(), "seller", "2"));
        assertTrue(out().contains("This closes what is open on seller #2:\n  credit approval " + CA), out());
        assertFalse(out().contains("Not closed"), "nothing waits: no heading for it");
        assertTrue(out().contains("Nothing was changed."), out());
        assertEquals(1, started.size(), "the read only");

        run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes");
        StartExecutionRequest cleanup = started.get(started.size() - 1);
        assertTrue(cleanup.stateMachineArn().endsWith("-CleanupOnly"), cleanup.stateMachineArn());
        assertTrue(cleanup.input().contains(CA) && cleanup.input().contains("\"runId\":\"" + RUN_ID + "\""),
                cleanup.input());
        assertFalse(cleanup.input().contains(LOAN), "the loan read CLOSED: only what was listed is closed");

        ListExecutionsRequest cleanups = ListExecutionsRequest.builder().stateMachineArn(machine(
                TestCase.CLEANUP_ONLY)).statusFilter(software.amazon.awssdk.services.sfn.model.ExecutionStatus.RUNNING)
                .build();
        org.mockito.Mockito.clearInvocations(sfn);
        assertEquals(0, run("y\n", "sfn-cleanup", config.toString(), "seller", "2"));
        verify(sfn, org.mockito.Mockito.times(2)).listExecutions(cleanups);

        outBytes.reset();
        assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "0"));
        assertTrue(out().contains("✔ Nothing open on seller #0 that this tool knows of."), out());
        assertEquals(2, run("", "sfn-cleanup", config.toString(), "seller", "1"));
        assertTrue(out().contains("happy-2 is still running on the same seller (merchantIndex=1)"), out());
    }

    @Test
    void cleanupOfAnLpgIdChecksForOtherRunsAgainAfterTheQuestion() throws Exception {
        ListExecutionsRequest cleanups = ListExecutionsRequest.builder().stateMachineArn(machine(
                TestCase.CLEANUP_ONLY)).statusFilter(software.amazon.awssdk.services.sfn.model.ExecutionStatus.RUNNING).build();
        assertEquals(0, run("y\n", "sfn-cleanup", config.toString(), LOAN));
        verify(sfn, org.mockito.Mockito.times(2)).listExecutions(cleanups);
        org.mockito.Mockito.clearInvocations(sfn);
        assertEquals(0, run("", "sfn-cleanup", config.toString(), LOAN, "--yes"));
        verify(sfn, org.mockito.Mockito.times(1)).listExecutions(cleanups);
    }

    @Test
    void cleanupOfAnLpgIdClosesItWithCleanupOnlyAfterAsking() throws Exception {
        assertEquals(0, run("n\n", "sfn-cleanup", config.toString(), P + "offer.us.o"));
        assertTrue(out().contains("This closes your offer " + P + "offer.us.o if it has an application (abandoned); an"
                + " offer with none is left to expire."), out());
        assertEquals(2, run("", "sfn-cleanup", config.toString(), P + "offer.us.o"), "no answer");
        assertEquals(2, run("", "sfn-cleanup", config.toString(), P + "merchant.us.m"));
        assertEquals(0, run("n\n", "sfn-cleanup", config.toString(), LOAN));
        assertTrue(out().contains("This closes your loan " + LOAN + ", then its credit approval."), out());
        verify(sfn, never()).startExecution(any(StartExecutionRequest.class));

        assertEquals(0, run("y\n", "sfn-cleanup", config.toString(), APP));
        assertTrue(out().contains("(abandoned; a CLOSED one's credit approval is found and closed; its account lock, if"
                + " any, is unlocked)."), out());
        ArgumentCaptor<StartExecutionRequest> request = ArgumentCaptor.forClass(StartExecutionRequest.class);
        verify(sfn).startExecution(request.capture());
        assertEquals("{\"applicationId\":\"" + APP + "\"}", request.getValue().input());
        assertTrue(request.getValue().stateMachineArn().endsWith("-CleanupOnly"));
        assertEquals(2, run("", "sfn-cleanup", config.toString(), "a", "b"));
    }

    @Test
    void aCreditApprovalThatWouldNotCloseSaysToCloseItsLoanFirst() throws Exception {
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenReturn(DescribeExecutionResponse.builder()
                .name("cleanup-x").status("FAILED").error("UatCleanupFailed").input("{}").startDate(NOW).stopDate(NOW)
                .cause("{\"cleanupFailed\":true,\"results\":[{\"step\":\"Cleanup.closeCreditApproval\",\"status\":"
                        + "\"FAILED\",\"message\":\"seller not reusable\"},{\"step\":\"CleanupOnly\",\"status\":"
                        + "\"FAILED\",\"message\":\"1 cleanup action(s) failed\"}]}").build());

        assertEquals(1, run("", "sfn-cleanup", config.toString(), CA, "--yes"));

        assertTrue(out().contains("If the credit approval has a loan, close the loan first: ./uat.sh cleanup <loan"
                + " id>"), out());
    }

    @Test
    void pagesAreReadUntilOlderThan90DaysAndOnlyFromIdsPlansAreSkippedUnread() throws Exception {
        execution(ex("Happy", "happy-1", "SUCCEEDED", null), 30, "{\"merchantIndex\":0}", "{}");
        execution(ex("Happy", "plan-x", "SUCCEEDED", null), 31, "{}", "{}");
        execution(ex("Happy", "happy-old", "ABORTED", null), 60 * 24 * 100, "{}", "{}");
        execution(ex("Happy", "happy-older", "ABORTED", null), 60 * 24 * 101, "{}", "{}");
        List<ExecutionListItem> items = listed.get(machine("Happy"));
        when(sfn.listExecutions(any(ListExecutionsRequest.class))).thenAnswer(i -> {
            ListExecutionsRequest r = i.getArgument(0);
            if (!machine("Happy").equals(r.stateMachineArn())) {
                return ListExecutionsResponse.builder().build();
            }
            int page = r.nextToken() == null ? 0 : Integer.parseInt(r.nextToken());
            return ListExecutionsResponse.builder().executions(items.get(page)).nextToken(page + 1 < items.size()
                    ? String.valueOf(page + 1) : null).build();
        });

        assertEquals(0, run("", "sfn-sellers", config.toString()));

        assertTrue(out().contains("#0  clean         last: happy-1 PASSED"), out());
        verify(sfn).describeExecution(DescribeExecutionRequest.builder().executionArn(items.get(1)
                .executionArn()).build()); // on a test's machine the name is the caller's: plan-x is read
        verify(sfn, never()).listExecutions(ListExecutionsRequest.builder().stateMachineArn(machine("Happy"))
                .nextToken("3").build());
    }

    @Test
    void aFailedRunOutsideItsFailStatesAnOfferRunAndAnIdRunGoingOnAreCounted() throws Exception {
        execution(ex("Happy", "happy-4", "FAILED", "States.Runtime"), 5, "{\"merchantIndex\":2}", "{\"state\":{"
                + "\"loanId\":\"" + LOAN + "\"}}");
        execution(ex(TestCase.FROM_ID, "id-offer", "SUCCEEDED", null), 4, "{}", "{\"state\":{\"applicationId\":\""
                + APP + "\"}}");
        execution(ex(TestCase.FROM_ID, "id-going", "RUNNING", null), 1, "{\"id\":\"" + APP + "\"}", null);
        readOutput = "{\"state\":{\"failed\":true,\"results\":[{\"step\":\"StartFromId\",\"status\":\"FAILED\","
                + "\"message\":\"Refused: a read takes at most 50 ids\"}]}}";

        assertEquals(0, run("", "sfn-sellers", config.toString()));

        String out = out();
        assertTrue(out.contains("! The statuses were not read: Refused: a read takes at most 50 ids"), out);
        assertTrue(out.contains("#0  busy          id-going is running (a run from an id on a seller this tool does"
                + " not know)"), out);
        assertTrue(out.contains("#2  busy"), out);
        outBytes.reset();
        described.remove(machine(TestCase.FROM_ID).replace(":stateMachine:", ":execution:") + ":id-going");
        listed.get(machine(TestCase.FROM_ID)).removeIf(e -> "id-going".equals(e.name()));
        run("", "sfn-seller", config.toString(), "0");
        assertTrue(out().contains("application " + APP + " not read (from id-offer)"), "a run from nothing is on"
                + " seller 0: " + out());
        outBytes.reset();
        run("", "sfn-seller", config.toString(), "2");
        assertTrue(out().contains("loan " + LOAN + " not read (from happy-4)"), "States.Runtime: its cleanup never"
                + " ran: " + out());
    }

    @Test
    void cleanupSellerMarksYoursAndGoesOnPastARunItCannotFind() throws Exception {
        execution(ex(TestCase.FROM_ID, "id-2", "SUCCEEDED", null), 5, "{\"id\":\"" + CA + "\",\"merchantIndex\":2}",
                "{\"state\":{\"creditApprovalId\":\"" + CA + "\",\"loanId\":\"" + LOAN + "\",\"fromId\":{\"given\""
                        + ":{\"creditApprovalId\":\"" + CA + "\"}}}}");
        execution(ex("Happy", "happy-5", "ABORTED", null), 6, "{\"merchantIndex\":2}", "{\"state\":{\"applicationId\":\""
                + APP + "\"}}");
        execution(ex("Reject", "happy-5", "SUCCEEDED", null), 7, "{\"merchantIndex\":0}", "{}"); // the name, twice

        assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));

        String out = out();
        assertTrue(out.contains("credit approval " + CA + " not read (yours, given to id-2)"), out);
        assertTrue(out.contains("loan " + LOAN + " not read (from id-2)"), out);
        assertTrue(out.contains("▸ Cleaning up after happy-5: applicationId"), "found by its ARN, though another"
                + " machine has a run of that name: " + out);
        assertTrue(out.indexOf("▸ Cleaning up after id-2") < out.indexOf("▸ Cleaning up after happy-5"),
                "newest first: " + out);
        assertTrue(started.stream().anyMatch(r -> r.input().contains(CA) && r.input().contains(LOAN)), started
                .toString());
        assertTrue(started.stream().anyMatch(r -> r.stateMachineArn().endsWith("-CleanupOnly") && r.input().contains(CA)
                && r.input().contains(LOAN)), "id-2 is cleaned up: " + started);
        assertTrue(started.stream().filter(r -> r.stateMachineArn().endsWith("-CleanupOnly") && r.input().contains(CA))
                .noneMatch(r -> r.input().contains(APP)),
                "id-2's cleanup gets only its own ids: " + started);
        assertEquals(2, run("", "sfn-cleanup", config.toString(), "seller"));
    }

    @Test
    void cleanupOfAnIdChecksItsFormAndMarketplaceFirst() throws Exception {
        String malformed = P + "loan.us.";
        assertEquals(2, run("", "sfn-cleanup", config.toString(), malformed));
        assertTrue(out().contains("That is not an application, account lock, credit approval, loan or offer id (not"
                + " shown)"), out());
        assertEquals(2, run("", "sfn-cleanup", config.toString(), P + "loan.de.x"));
        assertTrue(out().contains("That id is from marketplace DE; this stack tests US"), out());
        assertEquals(0, run("y\n", "sfn-cleanup", config.toString(), P + "accountlock.us.k"));
        assertTrue(out().contains("This closes your account lock " + P + "accountlock.us.k."), out());
        assertTrue(started.get(0).input().contains("\"accountLockId\""), started.get(0).input());
    }

    @Test
    void aCleanupOfASellerReportsItsWorstOutcome() {
        assertEquals(1, Uat.worse(3, 1), "something may be left open beats a timeout");
        assertEquals(1, Uat.worse(1, 2));
        assertEquals(3, Uat.worse(3, 2), "an AWS error after a timed-out cleanup keeps the timeout");
        assertEquals(2, Uat.worse(0, 2));
        assertEquals(0, Uat.worse(0, 0));
        RuntimeException aws = SfnException.builder().message("Rate exceeded").build();
        assertEquals(3, Uat.afterError(3, aws), "an AWS error after a timed-out cleanup keeps the timeout");
        assertEquals(2, Uat.afterError(0, aws));
        assertEquals(1, Uat.afterError(3, new IllegalArgumentException("refused")));
    }

    @Test
    void readsGoInBatchesOf50() throws Exception {
        for (int i = 0; i < 51; i++) {
            execution(ex("Happy", "happy-b" + i, "ABORTED", null), 10 + i, "{\"merchantIndex\":2}", "{\"state\":{"
                    + "\"loanId\":\"" + LOAN + i + "\"}}");
        }

        assertEquals(0, run("", "sfn-sellers", config.toString()));

        assertEquals(2, started.stream().filter(r -> r.name().startsWith("read-")).count(), "51 ids: two reads");
    }

    @Test
    void anExecutionThatCannotBeReadOrAConsolePlanIsLeftOutAndAReadThatHangsIsSaid() throws Exception {
        execution(ex("Happy", "happy-6", "ABORTED", null), 3, "{\"merchantIndex\":2}", "{\"state\":{\"loanId\":\""
                + LOAN + "\"}}");
        execution(ex(TestCase.FROM_ID, "console-plan", "SUCCEEDED", null), 2, "{\"id\":\"" + APP + "\",\"planOnly\":"
                + "true}", "{\"state\":{\"applicationId\":\"" + APP + "\"}}");
        listed.computeIfAbsent(machine("Reject"), k -> new ArrayList<>()).add(ExecutionListItem.builder()
                .name("gone").executionArn("arn:gone").startDate(NOW).build());
        when(sfn.describeExecution(any(DescribeExecutionRequest.class))).thenAnswer(i -> {
            String arn = ((DescribeExecutionRequest) i.getArgument(0)).executionArn();
            if (arn.contains(":read-")) {
                return DescribeExecutionResponse.builder().name("read").status("RUNNING").build();
            }
            DescribeExecutionResponse d = described.get(arn);
            if (d == null) {
                throw ExecutionDoesNotExistException.builder().message("no").build();
            }
            return d;
        });

        assertEquals(1, run("", "sfn-sellers", config.toString(), "--unassigned"), "one could not be read");

        String out = out();
        assertTrue(out.contains("! gone could not be read (ExecutionDoesNotExistException): what it left is not shown"),
                out);
        assertTrue(out.contains("! 1 execution(s) could not be read: a seller shown clean may not be"), out);
        assertFalse(out.contains("console-plan"), "a plan only read: " + out);
        assertTrue(out.contains("did not end within 180 s, so these statuses were not read"), out);
        assertTrue(out.contains("loan " + LOAN + " not read (from happy-6)"), out);
    }

    /** A run that failed clean may still have lost a stage: what cleanup finds beyond its Fail cause is open. */
    @Test
    void aStageALaterCleanFailureLostIsOpenAndOneItsCauseNamesIsNot() throws Exception {
        execution(ex("Happy", "happy-7", "FAILED", "UatRunFailed"), 3, "{\"merchantIndex\":2}", null);
        String arn = machine("Happy").replace(":stateMachine:", ":execution:") + ":happy-7";
        described.put(arn, described.get(arn).toBuilder().cause("{\"runId\":\"" + RUN_ID + "\"}").output(null).build());
        when(sfn.getExecutionHistory(any(GetExecutionHistoryRequest.class))).thenReturn(GetExecutionHistoryResponse
                .builder().events(UatTest.exited(1, "Create loan", "{\"state\":{\"runId\":\"" + RUN_ID + "\",\"loanId\":\""
                        + LOAN + "\"}}")).build());
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + LOAN + "\",\"message\":\"ACTIVE\"}]}}";

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("loan " + LOAN + " ACTIVE (from happy-7)"), out());

        described.put(arn, described.get(arn).toBuilder().cause("{\"runId\":\"" + RUN_ID + "\",\"loanId\":\"" + LOAN
                + "\"}").build());
        outBytes.reset();
        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("Seller #2: clean"), "its cause has the loan: its cleanup closed it: " + out());
    }

    @Test
    void aClosedApplicationWithNoCreditApprovalAndAnOfferAloneAreOpen() throws Exception {
        execution(ex("Happy", "happy-8", "ABORTED", null), 3, "{\"merchantIndex\":2}", "{\"state\":{\"applicationId\":\""
                + APP + "\"}}");
        execution(ex(TestCase.FROM_ID, "id-9", "SUCCEEDED", null), 2, "{\"merchantIndex\":2}", "{\"state\":{\"offerId\":\""
                + P + "offer.us.o9\"}}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + APP + "\",\"message\":\"CLOSED\"},"
                + "{\"step\":\"ReadId\",\"id\":\"" + P + "offer.us.o9\",\"message\":\"INQUIRED\"}]}}";

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));

        assertTrue(out().contains("application " + APP + " CLOSED, its credit approval not known: cleanup finds and"
                + " closes it (from happy-8)"), out());
        assertTrue(out().contains("Seller #2: NEEDS CLEANUP"), "the application: " + out());
        assertTrue(out().contains("  offer " + P + "offer.us.o9 INQUIRED; a new run can still make its own offer (from id-9)"),
                "an offer alone is listed: " + out());
    }

    @Test
    void aFailedIdRunsGivenIdsComeFromItsCause() throws Exception {
        execution(ex(TestCase.FROM_ID, "id-f", "FAILED", "UatRunFailed"), 2, "{\"id\":\"" + APP + "\",\"merchantIndex\":2}",
                null);
        String arn = machine(TestCase.FROM_ID).replace(":stateMachine:", ":execution:") + ":id-f";
        described.put(arn, described.get(arn).toBuilder().cause("{\"runId\":\"r\",\"applicationId\":\"" + APP
                + "\",\"accountLockId\":\"" + P + "accountlock.us.k\",\"fromId\":{\"given\":{\"applicationId\":\"" + APP
                + "\",\"accountLockId\":\"" + P + "accountlock.us.k\"}}}").build());

        run("", "sfn-seller", config.toString(), "2");

        assertTrue(out().contains("account lock " + P + "accountlock.us.k not read (yours, given to id-f)"), out());
    }

    @Test
    void cleanupWaitsForARunningCleanupAndARunAndSendsWhatCleanupOfTheRunSends() throws Exception {
        execution(ex("Happy", "happy-r", "ABORTED", null), 3, "{\"merchantIndex\":2}", "{\"state\":{\"runId\":\"" + RUN_ID
                + "\",\"loanId\":\"" + LOAN + "\",\"repaymentScheduleId\":\"" + P + "repaymentschedule.us.s1\"}}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + LOAN + "\",\"message\":\"ACTIVE\"}]}}";
        execution(ex(TestCase.CLEANUP_ONLY, "cleanup-going", "RUNNING", null), 1, "{}", null);

        assertEquals(2, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));
        assertTrue(out().contains("cleanup-going is still cleaning up: wait for it"), out());
        outBytes.reset();
        assertEquals(2, run("", "sfn-cleanup", config.toString(), LOAN, "--yes"));
        assertTrue(out().contains("cleanup-going is still cleaning up: wait for it"), "an id's cleanup too: " + out());

        outBytes.reset();
        run("", "sfn-seller", config.toString(), "2");
        assertTrue(out().contains("loan " + LOAN + " ACTIVE (from happy-r)"), out());
        assertFalse(out().contains("repayment schedule"), "a schedule is no id a seller listing names: " + out());
        listed.remove(machine(TestCase.CLEANUP_ONLY));
        run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes");
        StartExecutionRequest cleanup = started.get(started.size() - 1);
        assertTrue(cleanup.input().contains("\"repaymentScheduleId\":\"" + P + "repaymentschedule.us.s1\"")
                && cleanup.input().contains(LOAN),
                "as cleanup <execution> sends it: " + cleanup.input());

        execution(ex("Happy", "happy-g", "RUNNING", null), 1, "{\"merchantIndex\":0}", null);
        assertEquals(2, run("", "sfn-cleanup", config.toString(), LOAN, "--yes"));
        assertTrue(out().contains("happy-g is still running"), "an id names no seller: " + out());
    }

    @Test
    void aStackThatPredatesReadsSaysToDeployAndAConsolePlanOfAnyValueIsSkipped() throws Exception {
        history();
        execution(ex(TestCase.FROM_ID, "console-yes", "SUCCEEDED", null), 2, "{\"id\":\"" + APP + "\",\"planOnly\":\"yes\"}",
                "{\"state\":{\"applicationId\":\"" + APP + "\"}}");
        readOutput = "{\"state\":{\"failed\":true,\"results\":[{\"step\":\"StartFromId\",\"status\":\"FAILED\","
                + "\"message\":\"IllegalArgumentException: Unknown option: read (a run from an id reads: x)\"}]}}";

        run("", "sfn-sellers", config.toString(), "--unassigned");

        assertTrue(out().contains("! The statuses were not read: the stack predates ./uat.sh sellers: run ./uat.sh"
                + " deploy"), out());
        assertFalse(out().contains("console-yes"), "planOnly \"yes\" is a plan, as the machine reads it: " + out());
        fromId = false;
        outBytes.reset();
        run("", "sfn-seller", config.toString(), "2");
        assertTrue(out().contains("! The statuses were not read: this stack has no FromId state machine"), out());
    }

    @Test
    void aSellersDetailSaysWhatCouldNotBeReadAndAnAnswerIsFollowedByASecondSellerCheck() throws Exception {
        history();
        listed.computeIfAbsent(machine("Reject"), k -> new ArrayList<>()).add(ExecutionListItem.builder()
                .name("gone").executionArn("arn:gone").startDate(NOW).build());

        assertEquals(1, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("! 1 execution(s) could not be read: what they left is not shown"), out());
        listed.get(machine("Reject")).clear();
        execution(ex(TestCase.CLEANUP_ONLY, "odd", "SUCCEEDED", null), 2, "[1]", "{}");
        outBytes.reset();
        assertEquals(1, run("", "sfn-seller", config.toString(), "2"), "an input of an odd shape is one unread run");
        assertTrue(out().contains("! odd could not be read (IllegalArgumentException): what it left is not shown"),
                out());

        listed.get(machine("Reject")).clear();
        when(sfn.startExecution(any(StartExecutionRequest.class))).thenAnswer(i -> {
            StartExecutionRequest r = i.getArgument(0);
            started.add(r);
            if (r.stateMachineArn().endsWith("-CleanupOnly")) {
                throw SfnException.builder().message("Rate exceeded").build();
            }
            return StartExecutionResponse.builder().executionArn(r.stateMachineArn().replace(":stateMachine:",
                    ":execution:") + ":" + r.name()).build();
        });
        outBytes.reset();
        assertEquals(2, run("y\n", "sfn-cleanup", config.toString(), "seller", "2"));
        assertTrue(out().contains("! Not cleaned up after happy-3: AWS call failed: SfnException: Rate exceeded"),
                out());
    }

    @Test
    void aCleanCleanupAfterARunStoppedClosesItsIdsButOneBeforeItStoppedDoesNot() throws Exception {
        execution(ex(TestCase.FROM_ID, "id-s", "SUCCEEDED", null), 10, "{\"merchantIndex\":2}", "{\"state\":{"
                + "\"loanId\":\"" + LOAN + "\"}}");
        stopped(TestCase.FROM_ID, "id-s", 9);
        // (Not named cleanup-…: setUp describes those as cleanups started now.)
        execution(ex(TestCase.CLEANUP_ONLY, "clean-s", "SUCCEEDED", null), 5, "{\"loanId\":\"" + LOAN + "\"}",
                "{}");

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("Seller #2: clean"), out());
        assertTrue(started.isEmpty(), "nothing left to read");

        // A cleanup that started before the run stopped did not see what the run made after it.
        stopped(TestCase.FROM_ID, "id-s", 4);
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + LOAN + "\",\"message\":\"ACTIVE\"}]}}";
        outBytes.reset();
        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("Seller #2: NEEDS CLEANUP"), out());
    }

    @Test
    void cleanupSellerClosesAnOfferReadAppliedOrNotReadAndListsNothingAsNotClosed() throws Exception {
        String offer = P + "offer.us.o5";
        execution(ex(TestCase.FROM_ID, "id-a", "SUCCEEDED", null), 5, "{\"merchantIndex\":2}", "{\"state\":{"
                + "\"offerId\":\"" + offer + "\"}}");
        for (String read : List.of("\"APPLIED, expires 2026-11-29\"", "")) {
            readOutput = read.isEmpty() ? "{\"state\":{\"results\":[]}}" : "{\"state\":{\"results\":[{\"step\":"
                    + "\"ReadId\",\"id\":\"" + offer + "\",\"message\":" + read + "}]}}";
            outBytes.reset();
            started.clear();
            assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));
            assertTrue(out().contains("This closes what is open on seller #2:\n  offer " + offer + " "
                    + (read.isEmpty() ? "not read" : "APPLIED, expires 2026-11-29")), out());
            assertFalse(out().contains("Not closed"), out());
            List<StartExecutionRequest> cleanups = started.stream().filter(r -> r.stateMachineArn().endsWith(
                    "-CleanupOnly")).toList();
            assertEquals(1, cleanups.size(), out());
            assertTrue(cleanups.get(0).input().contains(offer), cleanups.get(0).input());
        }
    }

    @Test
    void anOfferATestThatFailedCleanLeftIsListedAndATestOrHookThatLostItsOfferIsToo() throws Exception {
        // A test that failed clean after its offer: its own cleanup left the offer to expire, and the cause holds it.
        String offer = P + "offer.us.o7";
        execution(ex("Happy", "happy-c", "FAILED", "UatRunFailed"), 9, "{\"merchantIndex\":2}", "{\"offerId\":\""
                + offer + "\",\"results\":[{\"step\":\"CreateApplication\",\"status\":\"FAILED\"}]}");
        // A test whose CreateOffer got no answer, with uat.config settings in its input, and the hook that drops the id.
        execution(ex("Happy", "happy-lost", "FAILED", "UatRunFailed"), 60 * 24 * 2, "{\"merchantIndex\":2,"
                + "\"uatConfig\":{\"amount\":\"5000\"}}", "{\"results\":[{\"step\":\"CreateOffer\",\"status\":"
                + "\"FAILED\",\"message\":\"outcome unknown" + com.amazon.lending.uat.steps.CreateOffer.MAY_EXIST
                + "\"}]}");
        execution(ex("Happy", "happy-hook", "FAILED", "UatRunFailed"), 60, "{\"merchantIndex\":2,"
                + "\"loseAnswerAfterStep\":\"CreateOffer\"}", "{\"results\":[{\"step\":\"CreateOffer\",\"status\":"
                + "\"FAILED\",\"message\":\"loseAnswerAfterStep requested (OPEN; offerId dropped)\"}]}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + offer + "\",\"message\":"
                + "\"INQUIRED, expires 2026-11-29\"}]}}";

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("Seller #2: clean"), out());
        assertTrue(out().contains("  offer " + offer + " INQUIRED, expires 2026-11-29; a new run can still make its own"
                + " offer (from happy-c)"), out());
        assertTrue(out().contains("  happy-lost FAILED: an offer may exist (id not recorded)"), out());
        assertTrue(out().contains("  happy-hook FAILED: an offer may exist (id not recorded)"), out());
    }

    @Test
    void unassignedListsItsWaitingOffersApartFromWhatIsOpen() throws Exception {
        // Only a run from nothing makes an offer, and it always has a seller: an unassigned run loses none.
        String offer = P + "offer.us.o6";
        execution(ex(TestCase.FROM_ID, "id-n", "SUCCEEDED", null), 5, "{\"id\":\"" + offer + "\"}",
                "{\"state\":{\"offerId\":\"" + offer + "\"}}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + offer + "\",\"message\":"
                + "\"INQUIRED, expires 2026-11-29\"}]}}";

        assertEquals(0, run("", "sfn-sellers", config.toString(), "--unassigned"));
        assertTrue(out().contains("    waiting: offer " + offer + " INQUIRED, expires 2026-11-29; a new run can"
                + " still make its own offer (yours, given to id-n)"), out());
        assertFalse(out().contains("    open: offer"), out());
    }

    @Test
    void anOpenOfferIsListedButCleanupSellerDoesNotClaimToCloseIt() throws Exception {
        String offer = P + "offer.us.o4";
        execution(ex(TestCase.FROM_ID, "id-o", "SUCCEEDED", null), 5, "{\"merchantIndex\":2}", "{\"state\":{"
                + "\"offerId\":\"" + offer + "\"}}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + offer + "\",\"message\":"
                + "\"INQUIRED, expires 2026-11-29\"}]}}";
        String line = "offer " + offer + " INQUIRED, expires 2026-11-29; a new run can still make its own offer (from id-o)";

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));
        assertTrue(out().contains("Seller #2: clean"), out());
        assertTrue(out().contains("Open now:\n  " + line + "\n"), out());
        assertFalse(out().contains("Clean up:"), out());

        outBytes.reset();
        assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));
        assertTrue(out().contains("✔ Nothing open on seller #2 that this tool knows of and cleanup can close.\nNot"
                + " closed (no cleanup can close it; a new run can still make its own offer):\n  " + line), out());
        assertTrue(started.stream().noneMatch(r -> r.stateMachineArn().endsWith("-CleanupOnly")), "nothing to close");
        execution(ex(TestCase.CLEANUP_ONLY, "odd", "SUCCEEDED", null), 2, "[1]", "{}");
        outBytes.reset();
        assertEquals(1, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));
        assertTrue(out().contains("! Nothing open on seller #2 that could be read: 1 execution(s) could not be read\n"
                + "Not closed (no cleanup can close it; a new run can still make its own offer):\n  " + line), out());
        listed.get(machine(TestCase.CLEANUP_ONLY)).clear();

        execution(ex("Happy", "happy-9", "ABORTED", null), 3, "{\"merchantIndex\":2}", "{\"state\":{\"loanId\":\""
                + LOAN + "\"}}");
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + offer + "\",\"message\":"
                + "\"INQUIRED, expires 2026-11-29\"},{\"step\":\"ReadId\",\"id\":\"" + LOAN + "\",\"message\":"
                + "\"ACTIVE\"}]}}";
        outBytes.reset();
        started.clear();
        assertEquals(0, run("", "sfn-cleanup", config.toString(), "seller", "2", "--yes"));
        assertTrue(out().contains("This closes what is open on seller #2:\n  loan " + LOAN + " ACTIVE (from happy-9)\n"
                + "Not closed (no cleanup can close it; a new run can still make its own offer):\n  " + line), out());
        List<StartExecutionRequest> cleanups = started.stream().filter(r -> r.stateMachineArn().endsWith(
                "-CleanupOnly")).toList();
        assertEquals(1, cleanups.size(), "the loan's run only");
        assertFalse(cleanups.get(0).input().contains(offer), cleanups.get(0).input());
    }

    @Test
    void aRunWhoseCreateOfferGotNoAnswerIsListedUntilItsOfferWouldHaveExpired() throws Exception {
        // A failed execution's cause is its state.
        String lost = "{\"results\":[{\"step\":\"CreateOffer\",\"status\":\"FAILED\",\"message\":\"outcome"
                + " unknown after a retry (LPGNonTransientServiceException status=503)"
                + com.amazon.lending.uat.steps.CreateOffer.MAY_EXIST + "\"}]}";
        execution(ex(TestCase.FROM_ID, "id-lost", "FAILED", "UatRunFailed"), 60 * 24 * 6, "{\"merchantIndex\":2}",
                lost);
        // A run from an id's input holds its id, scenario and expectStage too: its offer's days are still its own (7).
        execution(ex(TestCase.FROM_ID, "id-old", "FAILED", "UatRunFailed"), 60 * 24 * 8, "{\"merchantIndex\":2,"
                + "\"expectStage\":\"Offer\",\"scenario\":\"happy\"}", lost);
        execution(ex(TestCase.FROM_ID, "id-long", "FAILED", "UatRunFailed"), 60 * 24 * 8, "{\"merchantIndex\":2,"
                + "\"offerExpiryDays\":10}", lost);
        execution(ex(TestCase.FROM_ID, "id-odd", "FAILED", "UatRunFailed"), 60 * 24 * 29, "{\"merchantIndex\":2,"
                + "\"offerExpiryDays\":\"x\"}", lost);
        execution(ex(TestCase.FROM_ID, "id-other", "FAILED", "UatRunFailed"), 2, "{\"merchantIndex\":2}",
                "{\"results\":[{\"step\":\"CreateOffer\",\"status\":\"FAILED\",\"message\":\"refused\"},{\"step\":"
                + "\"CreateOffer\",\"status\":\"SUCCEEDED\",\"message\":\"x" + com.amazon.lending.uat.steps
                .CreateOffer.MAY_EXIST + "\"},{\"step\":\"CreateLoan\",\"status\":\"FAILED\",\"message\":\"x"
                + com.amazon.lending.uat.steps.CreateOffer.MAY_EXIST + "\"}]}");
        execution(ex(TestCase.FROM_ID, "id-ok", "SUCCEEDED", null), 1, "{\"merchantIndex\":2}", lost);
        execution(ex(TestCase.FROM_ID, "id-known", "FAILED", "UatRunFailed"), 3, "{\"merchantIndex\":2}",
                lost.replace("{\"results\"", "{\"offerId\":\"" + P + "offer.us.known\",\"results\""));
        readOutput = "{\"state\":{\"results\":[{\"step\":\"ReadId\",\"id\":\"" + P + "offer.us.known\",\"message\":"
                + "\"INQUIRED\"}]}}";

        assertEquals(0, run("", "sfn-seller", config.toString(), "2"));

        String out = out();
        assertTrue(out.contains("Seller #2: clean"), out);
        String note = ": an offer may exist (id not recorded); a new run can still make its own offer";
        assertTrue(out.contains("Open now:\n") && out.contains("\n  id-lost FAILED" + note), out);
        assertTrue(out.contains("  id-long FAILED" + note), "its offer lasts 10 days: " + out);
        assertTrue(out.contains("  id-odd FAILED" + note), "an unreadable input: the longest an offer lasts: " + out);
        assertFalse(out.contains("id-old FAILED" + note), "its offer has expired: " + out);
        assertFalse(out.contains("id-other FAILED" + note), "no CreateOffer without an answer: " + out);
        assertFalse(out.contains("id-ok PASSED" + note), "a run that did not fail: " + out);
        assertFalse(out.contains("id-known FAILED" + note), "its offer's id is known, so the offer is listed: " + out);
        assertTrue(out.contains("offer " + P + "offer.us.known INQUIRED; a new run can still make its own offer (from id-known)"),
                out);
    }
}
