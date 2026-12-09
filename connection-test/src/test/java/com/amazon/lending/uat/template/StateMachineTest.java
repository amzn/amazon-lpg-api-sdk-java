/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Runs each test's state machine and the stage machines it starts with a fake Lambda that follows the Lambda's
 * pass-through rule ({@link StepDispatcher#passesThrough}): every run each test plans, the old option forms on the
 * machine the CLI picks for them, and every step failing or throwing; and checks the stage each step runs in.
 */
class StateMachineTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final String RUNNER = "${RunnerArn}";
    private static final String CLEAN_UP = "Clean up";
    private static final String STAGE = "Stage-";
    private static final String STAGE_RESULT = "Stage result";
    private static final String STAGE_DONE = "Stage done";
    /** The wait a stage ends with after a clean step, by box. */
    private static final Map<String, String> SETTLES = Map.of("Credit approval", "WaitAfterCreditApproval",
            "Loan", "WaitAfterLoan");
    /** The only choices inside a stage besides Stage result: the application's routing, never a failure check. */
    private static final Set<String> ROUTING = Set.of("Approve, reject or abandon", "Lock or confirm");
    /** A stage's first state: it goes on only for a stage a test started. */
    private static final String GUARD = "Started by a test?";
    private static final String GUARD_FAIL = "Not started by a test";
    private static final String MARKER = "AWS_STEP_FUNCTIONS_STARTED_BY_EXECUTION_ID";
    /** A run test's first state: it refuses a run name too long for its stages' names. */
    private static final String NAME_CHECK = "Check run name";
    /** The longest run name the tests take: 80 less the longest suffix a test gives its stages' names. */
    private static final int NAME_LIMIT = 55;
    private static final String CHECK_CLEANUP = "Check Cleanup";
    /** Steps retried only on throttling, since they recover a lost answer themselves. */
    private static final List<String> THROTTLE_ONLY = List.of("CreateCreditApproval", "LockAccountAndConfirm",
            "CreateRepaymentSchedule");
    private static final String THROTTLED = "Lambda.TooManyRequestsException";
    private static final List<Map<String, Object>> RETRY = List.of(ordered("ErrorEquals",
            List.of("Lambda.ClientExecutionTimeoutException", "Lambda.ServiceException", "Lambda.AWSLambdaException",
                    "Lambda.SdkClientException", THROTTLED), "IntervalSeconds", 2, "MaxAttempts", 6, "BackoffRate", 2));
    /** A stage box retries only its start's errors: a retry has the same name and input, so it never starts two. */
    private static final List<Map<String, Object>> START_RETRY = List.of(ordered("ErrorEquals",
            List.of("StepFunctions.ExecutionLimitExceededException", "StepFunctions.AWSStepFunctionsException"),
            "IntervalSeconds", 2, "MaxAttempts", 3, "BackoffRate", 2));
    private static final List<Map<String, Object>> THROTTLE_RETRY = List.of(ordered("ErrorEquals", List.of(THROTTLED),
            "IntervalSeconds", 2, "MaxAttempts", 6, "BackoffRate", 2));
    /** The stage (a test machine's box: a Task, or the Task that starts a stage machine) each step runs in, in order. */
    private static final Map<String, List<String>> STAGES = stages();
    /** The boxes that are stage machines: their machine-name suffix (after -Stage-) and execution-name tag. */
    private static final Map<String, List<String>> CHILDREN = children();
    /** A step that failed (its state says so) or threw (a Catch wrote $.error; a test sees it in the stage's output). */
    private static final Map<String, Object> FAILED = Map.of("Or", List.of(isTrue("$.state.failed"),
            ordered("Variable", "$.error", "IsPresent", true)));
    /** What each run test's machine sets over its input, in machine order: TestCase's, which the CLI reports by. */
    private static final Map<String, Map<String, Object>> SETTINGS = settings();
    /** Each stage's time limit, well under its test's. */
    private static final int STAGE_TIMEOUT = 600;
    private static final int TEST_TIMEOUT = 1800;

    private static JsonNode template;
    /** Each test machine's definition, by its name suffix (Happy, AccountLock, ...). */
    private static final Map<String, JsonNode> TESTS = new LinkedHashMap<>();
    /** Each stage machine's definition, by the substitution the test machines name it with, e.g. ${AccountLockArn}. */
    private static final Map<String, JsonNode> MACHINES = new LinkedHashMap<>();
    /** The machine that runs one stage from an LPG id: not a test (FromIdMachineTest has its rules). */
    static final String FROM_ID = "FromId";

    @BeforeAll
    static void load() throws IOException {
        template = new ObjectMapper(new YAMLFactory()).readTree(TemplateTest.TEMPLATE.toFile());
        template.get("Resources").forEach(r -> {
            if (!"AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                return;
            }
            String name = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText();
            String suffix = name.substring((PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}-").length());
            JsonNode definition = r.get("Properties").get("Definition");
            if (suffix.startsWith(STAGE)) {
                MACHINES.put("${" + suffix.substring(STAGE.length()) + "Arn}", definition);
            } else if (!FROM_ID.equals(suffix)) {
                TESTS.put(suffix, definition);
            }
        });
    }

    private static Map<String, List<String>> stages() {
        Map<String, List<String>> stages = new LinkedHashMap<>();
        stages.put(StepPlan.PREFLIGHT, List.of(StepPlan.PREFLIGHT));
        List<String> offer = new ArrayList<>();
        StepPlan.ALL_SCENARIOS.forEach(s -> offer.add(ScenarioStart.stepName(s)));
        offer.addAll(List.of("CreateOffer", "InquireOffer"));
        stages.put("Offer", offer);
        stages.put("Application", List.of("CreateApplication", "ReceiveApplication", "ApproveApplication",
                "ConfirmApplication", "RejectApplication", "VerifyRejected", "AbandonApplication", "VerifyAbandoned"));
        stages.put("Account lock", List.of("LockAccountAndConfirm", "ConfirmAccountLock"));
        stages.put("Credit approval", List.of("CreateCreditApproval"));
        stages.put("Loan", List.of(StepPlan.CREATE_LOAN));
        stages.put("Repayments", StepPlan.REPAYMENTS);
        stages.put("Reporting", List.of("ReportLoanData"));
        stages.put(StepPlan.CLEANUP, List.of(StepPlan.CLEANUP));
        return stages;
    }

    private static Map<String, Map<String, Object>> settings() {
        Map<String, Map<String, Object>> settings = new LinkedHashMap<>();
        TestCase.MACHINES.stream().filter(m -> !TestCase.CLEANUP_ONLY.equals(m))
                .forEach(m -> settings.put(m, TestCase.settingsOf(m)));
        return settings;
    }

    private static Map<String, List<String>> children() {
        Map<String, List<String>> children = new LinkedHashMap<>();
        children.put("Offer", List.of("Offer", "offer"));
        children.put("Application", List.of("Application", "application"));
        children.put("Account lock", List.of("AccountLock", "lock"));
        children.put("Credit approval", List.of("CreditApproval", "credit"));
        children.put("Loan", List.of("Loan", "loan"));
        children.put("Repayments", List.of("Repayments", "repayments"));
        children.put("Reporting", List.of("Reporting", "reporting"));
        return children;
    }

    private static String stageOf(String step) {
        return STAGES.entrySet().stream().filter(e -> e.getValue().contains(step)).map(Map.Entry::getKey)
                .findFirst().orElseThrow(() -> new AssertionError("no stage for " + step));
    }

    /**
     * One run to check: the test machine, its execution input, and what the run plans; {@code lock} is also what LPG
     * answers ApproveApplication (the Lambda takes the lock flag from its answer).
     */
    record Case(String machine, Map<String, Object> input, String scenario, boolean lock, boolean repayments,
            boolean lockTest) {
        @Override
        public String toString() {
            return machine + " " + input;
        }
    }

    /**
     * Every test as the CLI starts it (its options, alone and with lock and repayments where it takes them), the old
     * option forms on the machine they map to (the CLI refuses a lock or repayments for a scenario without happy),
     * each run machine started from the console with input it overrides, and runs that LPG asks to lock though the
     * input did not.
     */
    private static List<Case> cases() {
        List<Case> cases = new ArrayList<>();
        for (TestCase test : TestCase.values()) {
            cases.add(of(test.machine(), test.input(Map.of())));
            // Every test that takes the lock and repayments options (the account-lock test refuses repayments).
            if (test != TestCase.ACCOUNT_LOCK && (test.scenario().equals(StepPlan.HAPPY) || test == TestCase.ALL)) {
                cases.add(of(test.machine(), test.input(Map.of("accountLockRequired", true,
                        "includeRepayments", "true"))));
            }
        }
        for (String scenario : List.of(StepPlan.HAPPY, StepPlan.REJECT, StepPlan.ABANDON, StepPlan.ALL)) {
            for (boolean lock : List.of(false, true)) {
                for (boolean repayments : List.of(false, true)) {
                    Map<String, Object> input = new LinkedHashMap<>();
                    input.put("scenario", scenario);
                    input.put("accountLockRequired", lock);
                    input.put("includeRepayments", repayments);
                    if (valid(input)) {
                        cases.add(of(TestCase.forScenario(scenario).machine(), input));
                    }
                }
            }
        }
        cases.add(of("Happy", Map.of("scenario", StepPlan.ALL)));
        cases.add(of("Happy", Map.of("includeRepayments", "true")));
        cases.add(of("AccountLock", Map.of("accountLockRequired", false, "scenario", StepPlan.REJECT)));
        cases.add(of("AccountLock", Map.of("includeRepayments", true)));
        cases.add(of("Reject", Map.of("scenario", StepPlan.HAPPY)));
        cases.add(of("Abandon", Map.of()));
        cases.add(of("All", Map.of("scenario", StepPlan.REJECT)));
        cases.add(new Case("Happy", Map.of("accountLockRequired", false), StepPlan.HAPPY, true, false, false));
        cases.add(new Case("All", Map.of(), StepPlan.ALL, true, false, false));
        return cases;
    }

    /** Whether the Lambda takes {@code input}, as Handler checks it ({@link RunParameters#from}). */
    private static boolean valid(Map<String, ?> input) {
        try {
            RunParameters.from(input);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The run the machine plans for {@code input}: its settings win over the input. */
    private static Case of(String machine, Map<String, Object> input) {
        Map<String, Object> merged = new LinkedHashMap<>(input);
        merged.putAll(SETTINGS.get(machine));
        String scenario = (String) merged.get("scenario");
        boolean lockTest = "AccountLock".equals(machine);
        return new Case(machine, input, scenario, flag(merged, "accountLockRequired"),
                !lockTest && flag(merged, "includeRepayments"), lockTest);
    }

    @Test
    void theMachinesAreTheTestsAndTheirStages() {
        assertEquals(TestCase.MACHINES, List.copyOf(TESTS.keySet()));
        assertEquals(CHILDREN.values().stream().map(c -> "${" + c.get(0) + "Arn}").toList(),
                List.copyOf(MACHINES.keySet()));
        assertEquals(TemplateTest.STAGES, CHILDREN.values().stream().map(c -> c.get(0)).toList());
        TestCase.names().forEach(name -> assertTrue(SETTINGS.containsKey(TestCase.named(name).get().machine())));
        // A machine one test has applies that test's options; the Happy machine, shared, only its scenario.
        for (TestCase test : TestCase.values()) {
            Map<String, Object> settings = SETTINGS.get(test.machine());
            assertEquals(test.scenario(), settings.get("scenario"), test.testName());
            if (List.of(TestCase.values()).stream().filter(t -> t.machine().equals(test.machine())).count() == 1) {
                test.options().forEach((k, v) -> assertEquals(v, settings.get(k), test.testName() + " " + k));
            }
        }
    }

    @Test
    void everyPlannedStepHasAStage() {
        Set<String> staged = new TreeSet<>();
        STAGES.values().forEach(staged::addAll);
        Set<String> planned = new TreeSet<>(StepPlan.stepNames());
        planned.add(StepPlan.CLEANUP);
        assertEquals(planned, staged);
    }

    @Test
    void everyRunCallsItsPlannedStepsInTheirStagesAndCleansUpEachScenario() {
        for (Case c : cases()) {
            MachineRun run = run(c, -1, false, -1);

            assertEquals(planned(c), run.steps(), c.toString());
            assertTrue(passed(run).isEmpty(), c + ": a clean run passes nothing through");
            run.calls().forEach(call -> assertEquals(stageOf(call.step()), call.stage(), call.step() + " in " + c));
            assertTrue(run.end().succeeded(), c.toString());
            assertEquals(waitsBefore(c, Integer.MAX_VALUE), run.entered().stream().filter(s -> s.startsWith("Wait"))
                    .toList(), c.toString());
            assertFalse(run.entered().contains("CleanupAfterError"), c.toString());
            assertEquals(childNames(c, "exec"), run.children().stream().map(MachineRun.Child::name).toList(),
                    c.toString());
            for (MachineRun.Child child : run.children()) {
                assertEquals(List.of("input", "state", "scenario", MARKER), fieldNames(child.input()), child.name());
                assertEquals(MachineRun.EXECUTION_ARN + "${TestPrefix}-" + c.machine() + ":exec",
                        child.input().get(MARKER).asText(), "the console links the stage to its test");
            }
            assertEquals(0, run.failedChildren(), c.toString());
            Map<String, Object> expected = new LinkedHashMap<>(c.input());
            expected.putAll(SETTINGS.get(c.machine()));
            run.calls().forEach(call -> assertEquals(json(expected), json(call.input()),
                    "the Lambda sees the test's settings"));
        }
    }

    /**
     * The stage executions a clean run named {@code run} starts: each stage once per scenario pass, named after the
     * run, the test and the stage (and in All, the scenario).
     */
    private static List<String> childNames(Case c, String run) {
        List<String> names = new ArrayList<>();
        for (String name : StepPlan.scenarioOrder(c.scenario())) {
            List<String> tags = new ArrayList<>(List.of("offer", "application"));
            if (StepPlan.HAPPY.equals(name)) {
                if (c.lock()) {
                    tags.add("lock");
                }
                if (!c.lockTest()) {
                    tags.addAll(List.of("credit", "loan"));
                    if (c.repayments()) {
                        tags.add("repayments");
                    }
                    tags.add("reporting");
                }
            }
            tags.forEach(tag -> names.add(childName(c.machine(), run, tag, name)));
        }
        return names;
    }

    private static String childName(String machine, String run, String tag, String scenario) {
        return "All".equals(machine) ? run + "-all-" + tag + "-" + scenario
                : run + "-" + TestCase.tagOf(machine) + "-" + tag;
    }

    @Test
    void aFailedStepsStageGoesOnWithoutLpgAndAThrowLeavesItThroughItsFailedStateToCleanupWithItsIds() {
        for (Case c : cases()) {
            List<String> planned = planned(c);
            for (int k = 0; k < planned.size(); k++) {
                if (StepPlan.CLEANUP.equals(planned.get(k))) {
                    continue;
                }
                for (boolean thrown : List.of(false, true)) {
                    String what = planned.get(k) + (thrown ? " threw" : " failed") + " in " + c;
                    MachineRun run = run(c, k, thrown, -1);
                    List<String> through = thrown ? List.of() : restOfStage(c, planned, k);

                    assertFailedRun(c, run, planned, new Failing(k, thrown, thrown, through, what));
                    // A Lambda error on a pass-through call ends the stage the same way, with the same state.
                    for (int n = 0; n < through.size(); n++) {
                        MachineRun threw = run(c, k, false, n);
                        assertFailedRun(c, threw, planned, new Failing(k, false, true, through.subList(0, n + 1),
                                what + ", then " + through.get(n) + " threw passing through"));
                        assertEquals(run.end().cause(), threw.end().cause(), what);
                    }
                }
            }
        }
    }

    /** The steps after call {@code k} that its stage runs too: they pass through once {@code k} has failed. */
    private static List<String> restOfStage(Case c, List<String> planned, int k) {
        String stage = stageOf(planned.get(k));
        List<String> rest = new ArrayList<>();
        for (int i = k + 1; i < planned.size() && CHILDREN.containsKey(stage) && stageOf(planned.get(i)).equals(stage);
                i++) {
            rest.add(planned.get(i));
        }
        // ApproveApplication passing through sets no lock flag (its scenario's start cleared it), so the stage takes
        // its no-lock route, through ConfirmApplication.
        if (c.lock() && rest.contains("ApproveApplication")) {
            rest.add("ConfirmApplication");
        }
        return rest;
    }

    /**
     * The failure a run is checked for: LPG call {@code k} failed, or threw when {@code thrown}; {@code caught} when a
     * Lambda error, not a failed state, ended the stage; {@code through} the calls that passed through.
     */
    private record Failing(int k, boolean thrown, boolean caught, List<String> through, String what) {
    }

    private static void assertFailedRun(Case c, MachineRun run, List<String> planned, Failing f) {
        int k = f.k();
        boolean thrown = f.thrown();
        boolean caught = f.caught();
        List<String> through = f.through();
        String what = f.what();
        List<String> expected = new ArrayList<>(planned.subList(0, k + 1));
        expected.add(StepPlan.CLEANUP);
        assertEquals(expected, lpgSteps(run), what + ": no LPG call after the failure but cleanup");
        assertEquals(through, passed(run).stream().map(MachineRun.Call::step).toList(), what);
        List<MachineRun.Call> lpg = run.calls().stream().filter(call -> !passesThrough(call)).toList();
        MachineRun.Call failing = lpg.get(k);
        MachineRun.Call cleanup = lpg.get(k + 1);
        passed(run).forEach(call -> assertEquals(failing.stage(), call.stage(), what + ": passes through in its stage"));
        // The cleanup gets the ids the failing step returned, or, when it threw, the ones it was given.
        assertEquals(thrown ? failing.state() : run.returned().get(run.calls().indexOf(failing)), cleanup.state(),
                what);
        String stage = stageOf(failing.step());
        List<String> entered = run.entered();
        int marker = entered.lastIndexOf(stage + " failed");
        assertEquals(List.of(stage + " failed", CLEAN_UP, "CleanupAfterError"), entered.subList(marker, marker + 3),
                what);
        if (CHILDREN.containsKey(stage)) {
            String after = "Check " + stage;
            List<String> exit = new ArrayList<>(caught ? List.of() : List.of(STAGE_RESULT));
            exit.addAll(List.of(stage + " failed", STAGE_DONE, after));
            assertEquals(exit, entered.subList(marker - exit.size(), marker), what + ": the stage's own exit");
        }
        assertEquals("CleanupAfterError", cleanup.stage(), what);
        assertEquals(0, run.failedChildren(), what + ": a stage ends in Succeed, so its ids reach cleanup");
        assertEquals(waitsBefore(c, k), entered.stream().filter(n -> n.startsWith("Wait")).toList(),
                what + ": no wait after a failure");
        assertEquals("UatRunFailed", run.end().error(), what);
        assertEquals(text(run.returned().get(run.returned().size() - 1)), run.end().cause(), "the Fail cause is the state");
    }

    @Test
    void aStageThatFailsToStartLeavesThroughItsBoxToCleanupWithTheStateItWasGiven() {
        for (Case c : cases()) {
            int stages = run(c, -1, false, -1).children().size();
            for (int n = 0; n < stages; n++) {
                int failing = n;
                List<MachineRun.Call> cleanups = new ArrayList<>();
                MachineRun run = new MachineRun((call, payload) -> {
                    if (StepPlan.CLEANUP.equals(call.step())) {
                        cleanups.add(call);
                    }
                    return lpgAnswer(c, call, payload, false);
                }, MACHINES).failingChildStart(failing).start(TESTS.get(c.machine()),
                        Support.mapper().valueToTree(c.input()), c.machine(), "exec");
                String what = c + ", stage start " + n + " failed";
                assertEquals(n, run.children().size(), what);
                List<String> entered = run.entered();
                int at = entered.lastIndexOf(CLEAN_UP);
                String box = entered.get(at - 2);
                assertTrue(CHILDREN.containsKey(box), what + ": " + box);
                assertEquals(box + " failed", entered.get(at - 1), what + ": through its box's failed state");
                assertEquals(0, run.failedChildren(), what);
                assertEquals(List.of(CLEAN_UP, "CleanupAfterError", CHECK_CLEANUP, "RunFailed"),
                        entered.subList(at, entered.size()), what);
                // Cleanup gets the state the box was given: the run's state after the stage before it.
                JsonNode given = run.returned().get(run.returned().size() - 2);
                assertEquals(json(given), json(cleanups.get(cleanups.size() - 1).state()), what);
                assertEquals("UatRunFailed", run.end().error(), what);
            }
        }
        // The single machine's old cleanup input on the Happy test: the Lambda refuses mode, so only cleanup runs.
        MachineRun mode = run(of("Happy", Map.of("mode", "cleanup", "loanId", "loan-1")), -1, false, -1);
        assertEquals(List.of(StepPlan.PREFLIGHT, StepPlan.CLEANUP), mode.steps());
        assertEquals("UatRunFailed", mode.end().error());
    }

    @Test
    void aStageThatFailsAfterItsStepsRanHandsItsTestTheStateFromBeforeIt() {
        // A stage that ends without succeeding (here a runtime error, which no Catch takes; or a stop) fails its box:
        // the test cleans up with the state it gave the stage, so what the stage made is left to ./uat.sh cleanup,
        // which reads it from the stage's history.
        Case c = of("Happy", Map.of());
        List<MachineRun.Call> cleanups = new ArrayList<>();
        MachineRun run = new MachineRun((call, payload) -> {
            if (StepPlan.CLEANUP.equals(call.step())) {
                cleanups.add(call);
            }
            if ("InquireOffer".equals(call.step())) {
                throw new MachineRun.Thrown("States.Runtime", "{}");
            }
            return lpgAnswer(c, call, payload, false);
        }, MACHINES).start(TESTS.get(c.machine()), Support.mapper().valueToTree(c.input()), c.machine(), "exec");

        assertEquals("UatRunFailed", run.end().error());
        assertEquals(1, run.failedChildren());
        List<String> entered = run.entered();
        // The stage stops at the error; its test's box leaves through its failed state.
        assertEquals(List.of("InquireOffer", "Offer failed", CLEAN_UP, "CleanupAfterError"),
                entered.subList(entered.indexOf("InquireOffer"), entered.indexOf("CleanupAfterError") + 1));
        assertEquals(1, cleanups.size());
        assertTrue(run.calls().stream().anyMatch(call -> "CreateOffer".equals(call.step())));
        assertFalse(cleanups.get(0).state().path("ids").has("CreateOffer"), "the offer is not in the state cleaned up");
    }

    @Test
    void aCleanupThatFailsOrThrowsEndsTheRunInCleanupFailedAndStopsTheScenarios() throws IOException {
        for (Case c : cases()) {
            List<String> planned = planned(c);
            for (int k = 0; k < planned.size(); k++) {
                if (!StepPlan.CLEANUP.equals(planned.get(k))) {
                    continue;
                }
                for (boolean thrown : List.of(false, true)) {
                    MachineRun run = run(c, k, thrown, -1);

                    assertEquals(planned.subList(0, k + 1), run.steps(), c + " cleanup " + k);
                    assertEquals("UatCleanupFailed", run.end().error());
                    JsonNode state = Support.mapper().readTree(run.end().cause());
                    assertTrue(state.get("cleanupFailed").asBoolean(), run.end().cause());
                }
            }
            // A failure in any stage whose cleanup (CleanupAfterError) then fails or throws ends in CleanupFailed too.
            for (int k = 0; k < planned.size(); k++) {
                if (StepPlan.CLEANUP.equals(planned.get(k))) {
                    continue;
                }
                for (boolean cleanupThrows : List.of(false, true)) {
                    MachineRun both = failingCleanupAfter(c, k, cleanupThrows);
                    String what = planned.get(k) + " failed, then its cleanup " + (cleanupThrows ? "threw" : "failed")
                            + " in " + c;
                    List<String> expected = new ArrayList<>(planned.subList(0, k + 1));
                    expected.add(StepPlan.CLEANUP);
                    assertEquals(expected, lpgSteps(both), what);
                    assertEquals("UatCleanupFailed", both.end().error(), what);
                    List<String> entered = both.entered();
                    assertEquals(cleanupThrows ? List.of("CleanupAfterError", "CleanupThrew", CHECK_CLEANUP, "CleanupFailed")
                            : List.of("CleanupAfterError", CHECK_CLEANUP, "CleanupFailed"),
                            entered.subList(entered.lastIndexOf("CleanupAfterError"), entered.size()), what);
                    assertTrue(Support.mapper().readTree(both.end().cause()).get("cleanupFailed").asBoolean(), what);
                }
            }
        }
    }

    /** A run of {@code c} whose LPG call {@code k} fails, and whose cleanup after it then fails or throws. */
    private static MachineRun failingCleanupAfter(Case c, int k, boolean cleanupThrows) {
        int[] calls = {0};
        return new MachineRun((call, payload) -> {
            if (passesThrough(call)) {
                return call.state();
            }
            int n = calls[0]++;
            if (n == k + 1) {
                if (cleanupThrows) {
                    throw new MachineRun.Thrown("Lambda.Unknown", "{}");
                }
                return stateAfter(call).put("cleanupFailed", true);
            }
            return lpgAnswer(c, call, payload, n == k);
        }, MACHINES).start(TESTS.get(c.machine()), Support.mapper().valueToTree(c.input()), c.machine(), "exec");
    }

    @Test
    void theCleanupOnlyTestRunsCleanupOnlyOnTheGivenIds() throws IOException {
        Map<String, Object> input = Map.of("runId", "r-happy", "loanId", "loan-1");
        Case c = new Case(TestCase.CLEANUP_ONLY, input, null, false, false, false);
        MachineRun run = run(c, -1, false, -1);

        assertEquals(List.of(StepPlan.CLEANUP_ONLY), run.steps());
        assertEquals(Support.mapper().valueToTree(input), run.calls().get(0).state());
        assertTrue(run.end().succeeded());
        assertTrue(run.children().isEmpty());
        for (boolean thrown : List.of(false, true)) {
            MachineRun failed = run(c, 0, thrown, -1);
            assertEquals("UatCleanupFailed", failed.end().error());
            assertTrue(Support.mapper().readTree(failed.end().cause()).get("cleanupFailed").asBoolean());
        }
    }

    @Test
    void everyBoxEndsInItsCheckChoiceWhoseOnlyRuleSendsAFailureThroughItsFailedState() {
        Map<String, List<String>> expected = Map.of(
                "Happy", List.of("Preflight", "Offer", "Application", "Account lock", "Credit approval", "Loan",
                        "Repayments", "Reporting"),
                "All", List.of("Preflight", "Offer", "Application", "Account lock", "Credit approval", "Loan",
                        "Repayments", "Reporting"),
                "AccountLock", List.of("Preflight", "Offer", "Application", "Account lock"),
                "Reject", List.of("Preflight", "Offer", "Application"),
                "Abandon", List.of("Preflight", "Offer", "Application"));
        expected.forEach((machine, boxes) -> {
            JsonNode states = TESTS.get(machine).get("States");
            List<String> found = new ArrayList<>();
            states.fieldNames().forEachRemaining(n -> {
                if (STAGES.containsKey(n) && !StepPlan.CLEANUP.equals(n)) {
                    found.add(n);
                }
                assertFalse(n.startsWith("After "), machine + "." + n + ": a box's choice is Check <box>");
            });
            assertEquals(boxes, found, machine + ": the boxes, in order");
            for (String box : boxes) {
                String check = "Check " + box;
                assertEquals(check, states.get(box).get("Next").asText(), box);
                assertEquals(1, states.get(check).get("Choices").size(), check + ": it only checks; routing has its own"
                        + " choice");
                assertEquals(json(rule(FAILED, box + " failed")), json(states.get(check).get("Choices").get(0)), check);
                assertEquals(json(ordered("Type", "Pass", "Next", CLEAN_UP)), json(states.get(box + " failed")));
                assertEquals(json(List.of(ordered("ErrorEquals", List.of("States.ALL"), "ResultPath", "$.error", "Next",
                        box + " failed"))), json(states.get(box).get("Catch")), box);
            }
            assertEquals(json(List.of(rule(isTrue("$.state.cleanupFailed"), "CleanupFailed"), rule(FAILED, "RunFailed"))),
                    json(states.get(CHECK_CLEANUP).get("Choices")));
            assertEquals("All".equals(machine) ? "Next scenario?" : "Done",
                    states.get(CHECK_CLEANUP).get("Default").asText(), machine + ": only All goes on to a next scenario");
            assertEquals(json(ordered("Type", "Choice", "Choices", List.of(rule(FAILED, "CleanupAfterError")),
                    "Default", StepPlan.CLEANUP)), json(states.get(CLEAN_UP)));
        });
    }

    @Test
    void routingHasItsOwnNamedChoicesThatNeverReadAFailure() {
        Map<String, Object> lock = rule(isTrue("$.state.accountLockRequired"), "Account lock");
        Map<String, Object> repayments = rule(Map.of("And", List.of(ordered("Variable", "$.input.includeRepayments",
                "IsPresent", true), Map.of("Or", List.of(
                        Map.of("And", List.of(ordered("Variable", "$.input.includeRepayments", "IsBoolean", true),
                                ordered("Variable", "$.input.includeRepayments", "BooleanEquals", true))),
                        Map.of("And", List.of(ordered("Variable", "$.input.includeRepayments", "IsString", true),
                                ordered("Variable", "$.input.includeRepayments", "StringEquals", "true"))))))),
                "Repayments");
        for (String machine : List.of("Happy", "All")) {
            JsonNode states = TESTS.get(machine).get("States");
            assertEquals(json(ordered("Type", "Choice", "Choices", List.of(lock), "Default", "Credit approval")),
                    json(states.get("Account lock needed?")), machine);
            assertEquals(json(ordered("Type", "Choice", "Choices", List.of(repayments), "Default", "Reporting")),
                    json(states.get("Include repayments?")), machine);
            assertEquals("Include repayments?", states.get("Check Loan").get("Default").asText(), machine);
        }
        JsonNode happy = TESTS.get("Happy").get("States");
        assertEquals("Account lock needed?", happy.get("Check Application").get("Default").asText());
        JsonNode all = TESTS.get("All").get("States");
        assertEquals("Reject or abandon?", all.get("Check Application").get("Default").asText());
        assertEquals(json(ordered("Type", "Choice", "Choices", List.of(
                rule(scenarioIs(StepPlan.REJECT), CLEAN_UP), rule(scenarioIs(StepPlan.ABANDON), CLEAN_UP)),
                "Default", "Account lock needed?")), json(all.get("Reject or abandon?")));
        assertEquals(json(ordered("Type", "Choice", "Choices", List.of(
                rule(scenarioIs(StepPlan.HAPPY), "Reject scenario"), rule(scenarioIs(StepPlan.REJECT), "Abandon scenario")),
                "Default", "Done")), json(all.get("Next scenario?")));
        TESTS.forEach((machine, definition) -> definition.get("States").fields().forEachRemaining(e -> {
            if (e.getKey().endsWith("?")) {
                assertFalse(e.getValue().toString().contains("$.state.failed")
                        || e.getValue().toString().contains("$.error"), machine + "." + e.getKey() + " only routes");
            }
        }));
    }

    private static Map<String, Object> scenarioIs(String scenario) {
        return Map.of("And", List.of(ordered("Variable", "$.scenario.name", "IsPresent", true),
                ordered("Variable", "$.scenario.name", "IsString", true),
                ordered("Variable", "$.scenario.name", "StringEquals", scenario)));
    }

    @Test
    void eachStageIsAStageMachineThatAlwaysSucceedsAndReturnsTheWholeRunState() {
        JsonNode resources = template.get("Resources");
        TESTS.forEach((machine, definition) -> definition.get("States").fields().forEachRemaining(e -> {
            if (!CHILDREN.containsKey(e.getKey())) {
                return;
            }
            String box = e.getKey();
            List<String> child = CHILDREN.get(box);
            assertEquals(json(ordered("Type", "Task", "Resource", MachineRun.START_CHILD,
                    "Parameters", ordered("StateMachineArn", "${" + child.get(0) + "Arn}",
                            "Name.$", "All".equals(machine)
                                    ? "States.Format('{}-all-" + child.get(1) + "-{}', $$.Execution.Name, $.scenario.name)"
                                    : "States.Format('{}-" + TestCase.tagOf(machine) + "-" + child.get(1)
                                            + "', $$.Execution.Name)",
                            "Input", ordered("input.$", "$.input", "state.$", "$.state", "scenario.$", "$.scenario",
                                    "AWS_STEP_FUNCTIONS_STARTED_BY_EXECUTION_ID.$", "$$.Execution.Id")),
                    "OutputPath", "$.Output",
                    "Retry", START_RETRY,
                    "Catch", List.of(ordered("ErrorEquals", List.of("States.ALL"), "ResultPath", "$.error",
                            "Next", box + " failed")),
                    "Next", e.getValue().get("Next").asText())), json(e.getValue()),
                    machine + "." + box + ": start errors only, so a stage never runs twice");
        }));
        CHILDREN.forEach((box, child) -> {
            String suffix = child.get(0);
            JsonNode machine = resources.get(suffix + "Stage");
            assertEquals(json(Map.of("Fn::Sub", PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}-" + STAGE
                    + suffix)), json(machine.get("Properties").get("StateMachineName")));
            JsonNode definition = MACHINES.get("${" + suffix + "Arn}");
            assertEquals(STAGE_TIMEOUT, definition.get("TimeoutSeconds").asInt(), suffix);
            JsonNode states = definition.get("States");
            String failed = box + " failed";
            String settle = SETTLES.getOrDefault(box, STAGE_DONE);
            assertEquals(json(ordered("Type", "Choice", "Choices", List.of(rule(FAILED, failed)), "Default", settle)),
                    json(states.get(STAGE_RESULT)), suffix + ": one decision, at the end");
            assertEquals(json(ordered("Type", "Pass", "Next", STAGE_DONE)), json(states.get(failed)), suffix);
            assertEquals(json(Map.of("Type", "Succeed")), json(states.get(STAGE_DONE)), suffix);
            if (SETTLES.containsKey(box)) {
                assertEquals(STAGE_DONE, states.get(settle).get("Next").asText(), suffix);
                assertEquals("Loan".equals(box) ? StepPlan.LOAN_WAIT_SECONDS : StepPlan.CREDIT_APPROVAL_WAIT_SECONDS,
                        states.get(settle).get("Seconds").asInt(), suffix);
            }
            String tag = child.get(1);
            String first = "Offer".equals(box) ? "StartScenario" : STAGES.get(box).get(0);
            assertEquals(GUARD, definition.get("StartAt").asText(), suffix + ": the guard comes first");
            assertEquals(json(ordered("Type", "Choice", "Choices", List.of(rule(Map.of("And", List.of(
                    ordered("Variable", "$." + MARKER, "IsPresent", true),
                    ordered("Variable", "$." + MARKER, "IsString", true),
                    Map.of("Or", Stream.concat(SETTINGS.keySet().stream(), Stream.of(FROM_ID))
                            .map(test -> ordered("Variable", "$." + MARKER, "StringMatches",
                                    "arn:*:states:*:*:execution:${TestPrefix}-" + test + ":*")).toList()),
                    Map.of("Or", List.of(ordered("Variable", "$$.Execution.Name", "StringMatches", "*-" + tag),
                            ordered("Variable", "$$.Execution.Name", "StringMatches", "*-all-" + tag + "-*"))))),
                    first)), "Default", GUARD_FAIL)), json(states.get(GUARD)), suffix);
            assertEquals(json(ordered("Type", "Fail", "Error", "UatStageStartedAlone", "Cause", "Start a test"
                    + " (${TestPrefix}-Happy, -AccountLock, -Reject, -Abandon or -All) or a run from an id (-FromId),"
                    + " not a stage: a stage runs as part of one, which starts it.")), json(states.get(GUARD_FAIL)),
                    suffix);
            assertEquals(json(ordered("RunnerArn", Map.of("Fn::GetAtt", List.of("UatRunner496F9A21", "Arn")),
                    "TestPrefix", Map.of("Fn::Sub", PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}"))),
                    json(machine.get("Properties").get("DefinitionSubstitutions")), suffix);
            states.fields().forEachRemaining(e -> {
                String name = e.getKey();
                JsonNode state = e.getValue();
                String type = state.get("Type").asText();
                assertTrue(Set.of("Task", "Choice", "Wait", "Pass", "Succeed").contains(type) || GUARD_FAIL.equals(name),
                        suffix + "." + name + " is " + type + ": a stage a test started never fails, so its ids reach"
                        + " cleanup");
                assertFalse(name.startsWith("Check"), suffix + "." + name + ": no check after each step");
                if ("Choice".equals(type) && !STAGE_RESULT.equals(name) && !GUARD.equals(name)) {
                    assertTrue("Application".equals(box) && ROUTING.contains(name), suffix + "." + name);
                    assertFalse(state.toString().contains("$.state.failed") || state.toString().contains("$.error"),
                            suffix + "." + name + " routes; it does not check for a failure");
                }
                if ("Task".equals(type)) {
                    String next = state.get("Next").asText();
                    assertTrue(STAGE_RESULT.equals(next) || ROUTING.contains(next)
                            || "Task".equals(states.get(next).get("Type").asText()),
                            suffix + "." + name + " goes on to " + next + ": steps chain to Stage result");
                }
                boolean leadsToDone = STAGE_DONE.equals(state.path("Next").asText())
                        || STAGE_DONE.equals(state.path("Default").asText());
                assertEquals(STAGE_RESULT.equals(name) && !SETTLES.containsKey(box) || failed.equals(name)
                        || settle.equals(name) && !STAGE_DONE.equals(settle), leadsToDone, suffix + "." + name);
            });
        });
    }

    @Test
    void everyTestStartsTheStagesItRunsAndNoOthers() {
        Map<String, List<String>> uses = Map.of("Happy", List.copyOf(CHILDREN.keySet()),
                "All", List.copyOf(CHILDREN.keySet()), "AccountLock", List.of("Offer", "Application", "Account lock"),
                "Reject", List.of("Offer", "Application"), "Abandon", List.of("Offer", "Application"),
                "CleanupOnly", List.of(), FROM_ID, List.copyOf(CHILDREN.keySet()));
        template.get("Resources").forEach(r -> {
            if (!"AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                return;
            }
            String name = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText();
            String suffix = name.substring(name.lastIndexOf('-') + 1);
            if (name.contains("-" + STAGE)) {
                return;
            }
            List<String> boxes = uses.get(suffix);
            Map<String, Object> substitutions = new LinkedHashMap<>();
            substitutions.put("RunnerArn", Map.of("Fn::GetAtt", List.of("UatRunner496F9A21", "Arn")));
            boxes.forEach(b -> substitutions.put(CHILDREN.get(b).get(0) + "Arn",
                    Map.of("Ref", CHILDREN.get(b).get(0) + "Stage")));
            assertEquals(json(substitutions), json(r.get("Properties").get("DefinitionSubstitutions")), suffix);
            Set<String> started = new TreeSet<>();
            r.get("Properties").get("Definition").get("States").forEach(s -> {
                if (MachineRun.START_CHILD.equals(s.path("Resource").asText())) {
                    started.add(s.get("Parameters").get("StateMachineArn").asText());
                }
            });
            assertEquals(new TreeSet<>(boxes.stream().map(b -> "${" + CHILDREN.get(b).get(0) + "Arn}").toList()),
                    started, suffix);
        });
    }

    @Test
    void everyTaskKeepsItsRetryAndCatchesIntoItsOwnStage() {
        int stageTasks = 0;
        int testTasks = 0;
        for (Map.Entry<String, JsonNode> e : allStates()) {
            JsonNode task = e.getValue();
            if (!"Task".equals(task.get("Type").asText()) || CHILDREN.containsKey(e.getKey())) {
                continue;
            }
            String name = e.getKey();
            JsonNode parameters = task.get("Parameters");
            String step = parameters.has("step") ? parameters.get("step").asText() : null;
            assertEquals(RUNNER, task.get("Resource").asText(), name);
            assertEquals("$.input", parameters.get("input.$").asText(), name);
            assertEquals("$.state", parameters.get("state.$").asText(), name);
            assertEquals("$.state", task.get("ResultPath").asText(), name);
            assertEquals(json(THROTTLE_ONLY.contains(name) ? THROTTLE_RETRY : RETRY), json(task.get("Retry")), name);
            boolean cleanup = name.startsWith(StepPlan.CLEANUP);
            if (cleanup) {
                assertEquals(name.equals(StepPlan.CLEANUP_ONLY) ? StepPlan.CLEANUP_ONLY : StepPlan.CLEANUP, step);
            } else if (step == null) {
                assertEquals("StartScenario", name);
                assertEquals("$.scenario.start", parameters.get("step.$").asText());
            } else {
                assertEquals(name, step, "a task is named by its step");
            }
            String stage = cleanup ? null : stageOf(step == null ? ScenarioStart.stepName(StepPlan.HAPPY) : step);
            String catchTo = cleanup ? name + "Threw" : stage + " failed";
            if (StepPlan.CLEANUP.equals(name) || "CleanupAfterError".equals(name)) {
                catchTo = "CleanupThrew";
            }
            assertEquals(json(List.of(ordered("ErrorEquals", List.of("States.ALL"), "ResultPath",
                    cleanup ? "$.cleanupError" : "$.error", "Next", catchTo))), json(task.get("Catch")), name);
            if (cleanup || StepPlan.PREFLIGHT.equals(name)) {
                testTasks++;
            } else {
                stageTasks++;
            }
        }
        // Each step once in its stage (StartScenario for the three starts, Preflight in the tests), and per run test
        // Preflight and two cleanups (normal, after an error); the cleanup test's one.
        int starts = StepPlan.ALL_SCENARIOS.size(); // StartHappy, StartReject and StartAbandon: one StartScenario task
        int preflight = 1; // in the tests, not a stage
        assertEquals(StepPlan.stepNames().size() - starts + 1 - preflight, stageTasks);
        assertEquals(3 * (TestCase.MACHINES.size() - 1) + 1, testTasks);
    }

    @Test
    void eachRunTestAppliesItsSettingsAndStartsItsScenarioAndTheWaitsAndTerminalsStay() {
        TESTS.forEach((machine, definition) -> {
            JsonNode states = definition.get("States");
            assertEquals(TEST_TIMEOUT, definition.get("TimeoutSeconds").asInt(), machine + ": the 30-minute run limit");
            assertEquals(json(Map.of("Type", "Succeed")), json(states.get("Done")));
            assertEquals(json(ordered("Type", "Fail", "Error", "UatCleanupFailed", "CausePath",
                    "States.JsonToString($.state)")), json(states.get("CleanupFailed")));
            if (TestCase.CLEANUP_ONLY.equals(machine)) {
                assertEquals("CleanupOnlyInit", definition.get("StartAt").asText());
                assertNull(states.get("RunFailed"));
                return;
            }
            assertEquals(NAME_CHECK, definition.get("StartAt").asText(), machine);
            assertEquals(json(ordered("Type", "Choice", "QueryLanguage", "JSONata", "Choices", List.of(ordered(
                    "Condition", "{% $length($states.context.Execution.Name) > " + NAME_LIMIT + " %}",
                    "Next", "Run name too long")), "Default", "Test settings")), json(states.get(NAME_CHECK)), machine);
            assertEquals(json(ordered("Type", "Fail", "Error", "UatRunNameTooLong", "Cause", "The execution name has"
                    + " more than " + NAME_LIMIT + " characters: its stages' runs, named <name>-<test>-<stage> (in All,"
                    + " <name>-all-<stage>-<scenario>), would pass Step Functions' 80. Start the test again with a"
                    + " shorter name, or none.")),
                    json(states.get("Run name too long")), machine);
            assertEquals(json(ordered("Type", "Pass", "Parameters", ordered("given.$", "$", "settings",
                    SETTINGS.get(machine)), "Next", "Init")), json(states.get("Test settings")), machine);
            assertEquals(json(ordered("Type", "Pass", "Parameters", ordered(
                    "input.$", "States.JsonMerge($.given, $.settings, false)",
                    "state", ordered("runId.$", "States.Format('{}-{}', $$.Execution.Name, States.UUID())")),
                    "Next", StepPlan.PREFLIGHT)), json(states.get("Init")), machine);
            assertEquals(json(ordered("Type", "Fail", "Error", "UatRunFailed", "CausePath",
                    "States.JsonToString($.state)")), json(states.get("RunFailed")));
            String first = (String) SETTINGS.get(machine).get("scenario");
            List<String> scenarios = StepPlan.ALL.equals(first) ? StepPlan.ALL_SCENARIOS : List.of(first);
            for (String scenario : StepPlan.ALL_SCENARIOS) {
                String name = scenario.substring(0, 1).toUpperCase(Locale.ROOT) + scenario.substring(1) + " scenario";
                if (!scenarios.contains(scenario)) {
                    assertNull(states.get(name), machine + " " + name);
                    continue;
                }
                assertEquals(json(ordered("Type", "Pass", "Result", ordered("name", scenario, "start",
                        ScenarioStart.stepName(scenario)), "ResultPath", "$.scenario", "Next", "Offer")),
                        json(states.get(name)), name);
            }
            for (String cleanup : List.of(StepPlan.CLEANUP, "CleanupAfterError")) {
                assertEquals(CHECK_CLEANUP, states.get(cleanup).get("Next").asText(), cleanup);
            }
        });
        MACHINES.values().forEach(m -> List.of(StepPlan.CLEANUP, "CleanupAfterError", StepPlan.PREFLIGHT)
                .forEach(task -> assertNull(m.get("States").get(task), "runs in the test, not a stage")));
    }

    @Test
    void everyChoiceReadsABooleanTheLambdaWritesOrTheInputOrTheScenario() {
        RunState flagged = new RunState(null, null, true, true, true, List.of());
        JsonNode written = Support.mapper().valueToTree(Map.of("state", flagged));
        Set<String> read = new TreeSet<>();
        TESTS.values().forEach(m -> m.get("States").findValues("Variable").forEach(v -> read.add(v.asText())));
        MACHINES.values().forEach(m -> m.get("States").findValues("Variable").forEach(v -> read.add(v.asText())));

        assertEquals(Set.of("$$.Execution.Name", "$." + MARKER, "$.error", "$.input.includeRepayments",
                "$.scenario.name", "$.state.accountLockRequired", "$.state.cleanupFailed", "$.state.failed"), read);
        for (String path : read) {
            if (path.startsWith("$.state.")) {
                JsonNode value = written.at(path.substring(1).replace('.', '/'));
                assertTrue(value.isBoolean() && value.booleanValue(), path + " in " + written);
            }
        }
        assertTrue(Support.mapper().valueToTree(RunState.empty()).path("failed").isMissingNode(),
                "absent until a step fails, so each Choice checks IsPresent first");
    }

    @Test
    void aStageRunsItsStepsInTurnAndOnceOneFailsPassesTheRestThroughAndSucceeds() {
        CHILDREN.forEach((box, child) -> {
            JsonNode stage = MACHINES.get("${" + child.get(0) + "Arn}");
            for (String scenario : StepPlan.ALL_SCENARIOS) {
                for (boolean lock : List.of(false, true)) {
                    List<String> steps = stageSteps(box, scenario, lock);
                    for (int k = -1; k < steps.size() && !steps.isEmpty(); k++) {
                        for (boolean thrown : k < 0 ? List.of(false) : List.of(false, true)) {
                            String what = box + " " + scenario + (lock ? " locked" : "") + (k < 0 ? ", clean"
                                    : ", " + steps.get(k) + (thrown ? " threw" : " failed"));
                            assertStageRun(runStage(stage, child, scenario, lock, k, thrown), box, k, thrown,
                                    // Approve passing through sets no lock flag, so the stage takes its no-lock route.
                                    k >= 0 && k < steps.indexOf("ApproveApplication") ? stageSteps(box, scenario, false)
                                            : steps, what);
                        }
                    }
                }
            }
        });
    }

    /** The steps a stage calls in a clean run of {@code scenario}, LPG asking for the lock when {@code lock}. */
    private static List<String> stageSteps(String box, String scenario, boolean lock) {
        return StepPlan.scenario(scenario, lock, true).stream().filter(s -> !s.startsWith("Wait")
                && stageOf(s).equals(box)).toList();
    }

    private static void assertStageRun(MachineRun run, String box, int k, boolean thrown, List<String> steps,
            String what) {
        assertEquals(thrown ? steps.subList(0, k + 1) : steps, run.steps(),
                what + ": after a failure the rest pass through; after a throw none runs");
        assertTrue(run.end().succeeded(), what + ": a stage always succeeds, so its test gets its state");
        assertEquals(k >= 0, run.entered().contains(box + " failed"), what);
        assertEquals(k < 0 && SETTLES.containsKey(box), run.entered().contains(SETTLES.get(box)),
                what + ": the stage's wait only after clean steps");
        JsonNode output = run.end().output();
        assertEquals(thrown, output.has("error"), what);
        JsonNode last = thrown ? run.calls().get(k).state() : run.returned().get(run.returned().size() - 1);
        assertEquals(last, output.get("state"), what + ": the stage hands on its last state");
    }

    /**
     * Runs a stage machine as an All test's {@code scenario} starts it, with a fake Lambda: a step that passes through
     * returns its state as it is, ApproveApplication answers {@code lock}, and LPG call {@code failAt} (0-based; -1 for
     * none) fails, or throws when {@code thrown}.
     */
    private static MachineRun runStage(JsonNode stage, List<String> child, String scenario, boolean lock, int failAt,
            boolean thrown) {
        ObjectNode input = JSON.objectNode();
        input.putObject("input");
        input.putObject("state").putArray("results");
        input.set("scenario", json(Map.of("name", scenario, "start", ScenarioStart.stepName(scenario))));
        input.put(MARKER, MachineRun.EXECUTION_ARN + "${TestPrefix}-All:uat-1");
        int[] index = {0};
        return new MachineRun((call, payload) -> {
            if (passesThrough(call)) {
                return call.state();
            }
            boolean failing = index[0]++ == failAt;
            if (failing && thrown) {
                throw new MachineRun.Thrown("Lambda.Unknown", "{}");
            }
            ObjectNode state = stateAfter(call);
            if ("ApproveApplication".equals(call.step())) {
                state.put("accountLockRequired", lock);
            }
            return failing ? state.put("failed", true) : state;
        }).start(stage, input, STAGE + child.get(0), "uat-1-all-" + child.get(1) + "-" + scenario);
    }

    @Test
    void aStageStartedOnItsOwnFailsAtOnceAndNamesTheTestsToStart() {
        for (Map.Entry<String, List<String>> e : CHILDREN.entrySet()) {
            String tag = e.getValue().get(1);
            JsonNode stage = MACHINES.get("${" + e.getValue().get(0) + "Arn}");
            ObjectNode given = JSON.objectNode();
            given.putObject("input");
            given.putObject("state");
            given.set("scenario", Support.mapper().valueToTree(Map.of("name", StepPlan.HAPPY, "start", "StartHappy")));
            String byTest = MachineRun.EXECUTION_ARN + "${TestPrefix}-Happy:uat-1";
            // {} or a test's input without its marker; a marker that is not an execution of the stack's tests:
            // another machine's, another stack's test (one whose name starts with this one's), or a stage's.
            List<JsonNode> refused = List.of(JSON.objectNode(), given, given.deepCopy().put(MARKER, true),
                    given.deepCopy().put(MARKER, "arn:aws:states:us-west-2:123456789012:execution:Other:uat-1"),
                    given.deepCopy().put(MARKER, MachineRun.EXECUTION_ARN + "${TestPrefix}-2-Happy:uat-1"),
                    given.deepCopy().put(MARKER, MachineRun.EXECUTION_ARN + "${TestPrefix}-Stage-Offer:uat-1"));
            List<String> names = List.of("uat-1-happy-" + tag, "6f1c6a1e-7c2b-4d0e-9a51-1b2c3d4e5f60",
                    "uat-1-happy-" + tag, "uat-1-happy-" + tag, "uat-1-happy-" + tag, "uat-1-happy-" + tag);
            for (int i = 0; i < refused.size(); i++) {
                MachineRun run = new MachineRun((call, payload) -> call.state())
                        .start(stage, refused.get(i), STAGE + e.getValue().get(0), names.get(i));
                assertEquals("UatStageStartedAlone", run.end().error(), tag + " " + refused.get(i));
                assertTrue(run.end().cause().startsWith("Start a test (${TestPrefix}-Happy,"), run.end().cause());
                assertTrue(run.calls().isEmpty(), tag + ": no step ran");
                assertEquals(List.of(GUARD, GUARD_FAIL), run.entered(), tag);
            }
            JsonNode copied = given.deepCopy().put(MARKER, byTest);
            MachineRun console = new MachineRun((call, payload) -> call.state())
                    .start(stage, copied, STAGE + e.getValue().get(0), "6f1c6a1e-7c2b-4d0e-9a51-1b2c3d4e5f60");
            assertEquals("UatStageStartedAlone", console.end().error(), tag + ": a copied input under a new name");
            for (String name : List.of("uat-1-happy-" + tag, "uat-1-account-lock-" + tag, "uat-1-all-" + tag + "-reject")) {
                MachineRun started = new MachineRun((call, payload) -> call.state())
                        .start(stage, copied, STAGE + e.getValue().get(0), name);
                assertTrue(started.end().succeeded(), name + ": " + started.end().error());
                assertEquals(STAGE_DONE, started.entered().get(started.entered().size() - 1), name);
                assertFalse(started.calls().isEmpty(), name + ": a test's stage runs its steps");
            }
        }
    }

    @Test
    void aRunNameTooLongForItsStagesNamesIsRefusedBeforeAnythingRuns() {
        String longest = "x".repeat(NAME_LIMIT);
        int longestStage = 0;
        for (String machine : SETTINGS.keySet()) {
            Case c = of(machine, mostStages(machine));
            MachineRun refused = run(c, -1, false, -1, longest + "y");
            assertEquals("UatRunNameTooLong", refused.end().error(), machine);
            assertEquals(List.of(NAME_CHECK, "Run name too long"), refused.entered(), machine);
            assertTrue(refused.calls().isEmpty() && refused.children().isEmpty(), machine + ": nothing ran");

            MachineRun fits = run(c, -1, false, -1, longest);
            assertTrue(fits.end().succeeded(), machine);
            for (MachineRun.Child child : fits.children()) {
                assertTrue(child.name().length() <= 80, child.name() + " is " + child.name().length());
                longestStage = Math.max(longestStage, child.name().length());
            }
        }
        assertEquals(80, longestStage, NAME_LIMIT + " is the longest name that fits: one stage's name is then 80");
    }

    @Test
    void twoTestsRunNamesNeverGiveTwoStageRunsOneName() {
        // Run names that end like another test's stage-name words, so that only the test's own word keeps them apart.
        List<String> runs = List.of("uat-1", "uat-1-all", "uat-1-happy", "uat-1-account", "uat-1-account-lock",
                "uat-1-reject", "uat-1-abandon", "uat-1-all-offer", "uat-1-offer");
        Map<String, String> seen = new LinkedHashMap<>();
        for (String machine : SETTINGS.keySet()) {
            Case c = of(machine, mostStages(machine));
            for (String name : runs) {
                MachineRun run = run(c, -1, false, -1, name);
                assertEquals(childNames(c, name), run.children().stream().map(MachineRun.Child::name).toList(),
                        machine + " " + name);
                for (MachineRun.Child child : run.children()) {
                    String childRun = child.machine() + " " + child.name();
                    String before = seen.put(childRun, machine + " " + name);
                    assertNull(before, childRun + " named by " + before + " and " + machine + " " + name);
                }
            }
        }
    }

    @Test
    void theInterpreterFollowsTheChoiceRulesItIsGiven() {
        JsonNode data = JSON.objectNode().put("text", "a").put("flag", true);
        assertTrue(MachineRun.holds(Support.mapper().valueToTree(Map.of("Not", ordered("Variable", "$.none",
                "IsPresent", true))), data));
        assertFalse(MachineRun.holds(Support.mapper().valueToTree(ordered("Variable", "$.text", "IsBoolean", true)),
                data));
        assertTrue(MachineRun.holds(Support.mapper().valueToTree(ordered("Variable", "$$.Execution.Name",
                "StringEquals", "exec")), data), "the name, not the ARN");
        MachineRun.Thrown missing = assertThrows(MachineRun.Thrown.class,
                () -> MachineRun.holds(Support.mapper().valueToTree(ordered("Variable", "$.none",
                        "StringEquals", "a")), data));
        assertEquals("States.Runtime", missing.error);
    }

    @Test
    void theInterpreterNeverCatchesARuntimeErrorAndRefusesAFieldItDoesNotModel() {
        JsonNode missing = Support.mapper().valueToTree(ordered("StartAt", "T", "States", ordered(
                "T", ordered("Type", "Task", "Resource", RUNNER, "Parameters", ordered("step", "X", "state.$",
                        "$.missing"), "Catch", List.of(ordered("ErrorEquals", List.of("States.ALL"), "Next", "Caught")),
                        "End", true),
                "Caught", ordered("Type", "Succeed"))));
        MachineRun run = new MachineRun((call, payload) -> call.state()).start(missing, JSON.objectNode());
        assertEquals("States.Runtime", run.end().error(), "as Step Functions: the execution fails");
        assertFalse(run.entered().contains("Caught"));
        JsonNode named = Support.mapper().valueToTree(ordered("StartAt", "T", "States", ordered(
                "T", ordered("Type", "Task", "Resource", RUNNER, "Parameters", ordered("step", "X"), "Catch",
                        List.of(ordered("ErrorEquals", List.of("Other"), "Next", "Caught")), "End", true),
                "Caught", ordered("Type", "Succeed"))));
        MachineRun uncaught = new MachineRun((call, payload) -> {
            throw new MachineRun.Thrown("Lambda.Unknown", "{}");
        }).start(named, JSON.objectNode());
        assertEquals("Lambda.Unknown", uncaught.end().error(), "a Catch takes only the errors it names");
        JsonNode selector = Support.mapper().valueToTree(ordered("StartAt", "P", "States", ordered("P", ordered(
                "Type", "Pass", "InputPath", "$.a", "End", true))));
        AssertionError refused = assertThrows(AssertionError.class,
                () -> new MachineRun((call, payload) -> call.state()).start(selector, JSON.objectNode()));
        assertEquals("unsupported field InputPath in Pass state P", refused.getMessage());
        JsonNode loop = Support.mapper().valueToTree(ordered("StartAt", "A", "States", ordered(
                "A", ordered("Type", "Pass", "Next", "B"), "B", ordered("Type", "Pass", "Next", "A"))));
        AssertionError cycle = assertThrows(AssertionError.class,
                () -> new MachineRun((call, payload) -> call.state()).start(loop, JSON.objectNode()));
        assertTrue(cycle.getMessage().startsWith("no end after"), cycle.getMessage());
        JsonNode parallel = Support.mapper().valueToTree(ordered("StartAt", "P", "States", ordered("P", ordered(
                "Type", "Parallel", "End", true))));
        AssertionError type = assertThrows(AssertionError.class,
                () -> new MachineRun((call, payload) -> call.state()).start(parallel, JSON.objectNode()));
        assertEquals("unsupported state type Parallel in state P", type.getMessage());
        AssertionError rule = assertThrows(AssertionError.class, () -> MachineRun.holds(Support.mapper()
                .valueToTree(ordered("Variable", "$.n", "NumericEquals", 1)), JSON.objectNode().put("n", 1)));
        assertTrue(rule.getMessage().startsWith("unsupported choice rule"), rule.getMessage());
    }

    @Test
    void theInterpreterMergesShallowlyAndOnlyShallowly() {
        JsonNode pass = Support.mapper().valueToTree(ordered("StartAt", "M", "States", ordered("M", ordered("Type",
                "Pass", "Parameters", ordered("out.$", "States.JsonMerge($.a, $.b, false)"), "End", true))));
        JsonNode given = Support.mapper().valueToTree(ordered("a", ordered("x", 1, "y", 1), "b", ordered("y", 2)));
        MachineRun run = new MachineRun((call, payload) -> call.state()).start(pass, given);
        assertEquals("{\"x\":1,\"y\":2}", run.end().output().get("out").toString());
        JsonNode deep = Support.mapper().valueToTree(ordered("StartAt", "M", "States", ordered("M", ordered("Type",
                "Pass", "Parameters", ordered("out.$", "States.JsonMerge($.a, $.b, true)"), "End", true))));
        assertThrows(AssertionError.class, () -> new MachineRun((call, payload) -> call.state()).start(deep, given));
    }

    @Test
    void theInterpreterRunsAChildAsStartExecutionSyncDoes() {
        JsonNode child = Support.mapper().valueToTree(ordered("StartAt", "End", "States", ordered("End", ordered(
                "Type", "Fail", "Error", "Boom", "CausePath", "States.JsonToString($.state)"))));
        JsonNode parent = Support.mapper().valueToTree(ordered("StartAt", "Run", "States", ordered(
                "Run", ordered("Type", "Task", "Resource", MachineRun.START_CHILD, "Parameters", ordered(
                        "StateMachineArn", "${C}", "Name", "same", "Input", ordered("state", ordered())),
                        "Catch", List.of(ordered("ErrorEquals", List.of("States.ALL"), "ResultPath", "$.error",
                                "Next", "Again"))),
                "Again", ordered("Type", "Task", "Resource", MachineRun.START_CHILD, "Parameters", ordered(
                        "StateMachineArn", "${C}", "Name", "same", "Input", ordered()), "End", true))));
        MachineRun run = new MachineRun((call, payload) -> call.state(), Map.of("${C}", child))
                .start(parent, JSON.objectNode());

        assertEquals(1, run.failedChildren(), "a failed child fails its task, which the Catch takes");
        assertEquals("StepFunctions.ExecutionAlreadyExistsException", run.end().error(), "a name is used once");
        assertThrows(AssertionError.class, () -> new MachineRun((call, payload) -> call.state())
                .start(parent, JSON.objectNode()));
    }

    /** The input that gives a machine's run the most stages: the lock and the repayments, if its scenario has them. */
    private static Map<String, Object> mostStages(String machine) {
        return StepPlan.scenarioOrder((String) SETTINGS.get(machine).get("scenario")).contains(StepPlan.HAPPY)
                ? Map.of("accountLockRequired", true, "includeRepayments", true) : Map.of();
    }

    @Test
    void aRunInputTheLambdaRefusesFailsAtPreflightAndCleansUp() {
        // A Reject or Abandon test started from the console with a happy run's options: its scenario never reaches them.
        for (String machine : List.of("Reject", "Abandon")) {
            for (String option : List.of("accountLockRequired", "includeRepayments")) {
                Case c = of(machine, Map.of(option, true));
                MachineRun run = run(c, -1, false, -1);
                String what = machine + " " + option;
                assertEquals(List.of(StepPlan.PREFLIGHT, StepPlan.CLEANUP), run.steps(), what);
                assertEquals(List.of("Preflight failed", CLEAN_UP, "CleanupAfterError", CHECK_CLEANUP, "RunFailed"),
                        run.entered().subList(run.entered().indexOf("Preflight failed"), run.entered().size()), what);
                assertTrue(run.children().isEmpty(), what);
                assertEquals("UatRunFailed", run.end().error(), what);
            }
        }
    }

    @Test
    void aHungStageTimesOutWithTimeLeftForItsTestToCleanUp() {
        int lambda = template.get("Resources").get("UatRunner496F9A21").get("Properties").get("Timeout").asInt();
        // A cleanup call at the Lambda's limit, and the waits of its retries: MaxAttempts counts the retries (6, so up
        // to 7 calls), waiting 2 s, doubling, before each.
        Map<String, Object> retry = RETRY.get(0);
        int waits = 0;
        for (int i = 0; i < (int) retry.get("MaxAttempts"); i++) {
            waits += (int) retry.get("IntervalSeconds") * (int) Math.pow((int) retry.get("BackoffRate"), i);
        }
        assertEquals(2 + 4 + 8 + 16 + 32 + 64, waits);
        int cleanup = lambda + waits;
        // A stage outlasts two of its steps at the Lambda's limit (a normal stage takes seconds); a hung one times out
        // after stages before it took as long, and its test still has the time to clean up.
        assertTrue(STAGE_TIMEOUT >= 2 * lambda, STAGE_TIMEOUT + " s");
        int test = template.get("Resources").get(TemplateTest.PARENT).get("Properties").get("Definition")
                .get("TimeoutSeconds").asInt();
        assertEquals(TEST_TIMEOUT, test);
        assertTrue(2 * STAGE_TIMEOUT + cleanup < test, 2 * STAGE_TIMEOUT + " + " + cleanup + " s");
    }

    /** The calls a clean run makes: Preflight, then each scenario's steps without the waits, then its Cleanup. */
    private static List<String> planned(Case c) {
        List<String> calls = new ArrayList<>(List.of(StepPlan.PREFLIGHT));
        for (String step : full(c)) {
            if (!step.startsWith("Wait")) {
                calls.add(step);
            }
        }
        return calls;
    }

    /** Each scenario's steps, waits included, then its Cleanup; the lock test ends after the lock. */
    private static List<String> full(Case c) {
        List<String> steps = new ArrayList<>();
        for (String name : StepPlan.scenarioOrder(c.scenario())) {
            List<String> scenario = StepPlan.scenario(name, c.lock(), c.repayments());
            steps.addAll(c.lockTest() ? TestCase.ACCOUNT_LOCK.reachable(scenario) : scenario);
            steps.add(StepPlan.CLEANUP);
        }
        return steps;
    }

    /** The waits a run passes before its call {@code k} (0-based, Preflight and cleanups counted). */
    private static List<String> waitsBefore(Case c, int k) {
        List<String> waits = new ArrayList<>();
        List<String> steps = new ArrayList<>(List.of(StepPlan.PREFLIGHT));
        steps.addAll(full(c));
        int calls = 0;
        for (String step : steps) {
            if (step.startsWith("Wait")) {
                waits.add(step);
            } else if (calls++ == k) {
                break;
            }
        }
        return waits;
    }

    /** A run option set as a boolean or as the text "true". */
    private static boolean flag(Map<String, Object> input, String key) {
        return Boolean.TRUE.equals(input.get(key)) || "true".equals(input.get(key));
    }

    /**
     * Runs the case's machine on its input with a fake Lambda: a step that {@link #passesThrough} returns its state
     * as it is; otherwise it answers as {@link #lpgAnswer}: Preflight checks the input, a start step gives the run id
     * its scenario suffix and clears the ids and the lock flag, ApproveApplication sets the flag, and every other step
     * adds an id and a row. LPG call {@code failAt} (0-based, pass-
     * through calls not counted; -1 for none) fails, or throws when {@code thrown}; pass-through call
     * {@code throwPassing} (0-based; -1 for none) throws. Each call keeps its run input ({@link MachineRun.Call#input}).
     */
    private static MachineRun run(Case c, int failAt, boolean thrown, int throwPassing) {
        return run(c, failAt, thrown, throwPassing, "exec");
    }

    /** As above, as the execution named {@code execution}. */
    private static MachineRun run(Case c, int failAt, boolean thrown, int throwPassing, String execution) {
        int[] index = {0};
        int[] passing = {0};
        return new MachineRun((call, payload) -> {
            if (passesThrough(call)) {
                if (passing[0]++ == throwPassing) {
                    throw new MachineRun.Thrown("Lambda.Unknown", "{}");
                }
                return call.state();
            }
            boolean failing = index[0]++ == failAt;
            if (failing && thrown) {
                throw new MachineRun.Thrown("Lambda.Unknown", "{}");
            }
            return lpgAnswer(c, call, payload, failing);
        }, MACHINES).start(TESTS.get(c.machine()), Support.mapper().valueToTree(c.input()), c.machine(), execution);
    }

    /**
     * The fake Lambda's answer to a call that reached LPG: {@link #stateAfter}, failed when {@code failing}. Like the
     * Lambda, Preflight fails a run input that {@link RunParameters#from} refuses, and ApproveApplication sets the lock
     * flag from LPG's answer ({@link Case#lock}).
     */
    private static ObjectNode lpgAnswer(Case c, MachineRun.Call call, JsonNode payload, boolean failing) {
        ObjectNode state = stateAfter(call);
        if ("ApproveApplication".equals(call.step())) {
            state.put("accountLockRequired", c.lock());
        }
        boolean refused = StepPlan.PREFLIGHT.equals(call.step())
                && !valid(Support.mapper().convertValue(payload.get("input"), MAP));
        if (failing || refused) {
            state.put(call.step().startsWith(StepPlan.CLEANUP) ? "cleanupFailed" : "failed", true);
        }
        return state;
    }

    /** The Lambda's rule, on the call's state: once the run has failed, any step but cleanup passes through. */
    private static boolean passesThrough(MachineRun.Call call) {
        boolean failed = call.state().path("failed").asBoolean(false);
        return StepDispatcher.passesThrough(call.step(), new RunState(null, null, null, failed, null, null));
    }

    /** The calls that reached LPG (or would have): every call but those that passed through. */
    private static List<String> lpgSteps(MachineRun run) {
        return run.calls().stream().filter(call -> !passesThrough(call)).map(MachineRun.Call::step).toList();
    }

    private static List<MachineRun.Call> passed(MachineRun run) {
        return run.calls().stream().filter(StateMachineTest::passesThrough).toList();
    }

    /** The state a step returns: a row for it, its id, and the scenario run id for a start step. */
    private static ObjectNode stateAfter(MachineRun.Call call) {
        ObjectNode state = call.state().deepCopy();
        state.withArray("results").addObject().put("step", call.step());
        if (ScenarioStart.scenarioOf(call.step()).isPresent()) {
            state.put("runId", "execution-uuid-" + ScenarioStart.scenarioOf(call.step()).get());
            state.remove("ids");
            state.remove("accountLockRequired"); // a scenario starts with a new state
        } else {
            state.withObject("/ids").put(call.step(), "id-" + state.get("results").size());
        }
        return state;
    }

    private static List<Map.Entry<String, JsonNode>> allStates() {
        List<Map.Entry<String, JsonNode>> all = new ArrayList<>();
        for (JsonNode machine : Stream.concat(TESTS.values().stream(), MACHINES.values().stream()).toList()) {
            machine.get("States").fields().forEachRemaining(all::add);
        }
        return all;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** {@code value} as a JSON tree: definitions compare by content, whatever their keys' order. */
    private static JsonNode json(Object value) {
        return Support.mapper().valueToTree(value);
    }

    /** {@code value} as JSON text, as a Fail state's CausePath (States.JsonToString) writes it. */
    private static String text(Object value) {
        try {
            return Support.mapper().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> rule(Map<String, Object> condition, String next) {
        Map<String, Object> rule = new LinkedHashMap<>(condition);
        rule.put("Next", next);
        return rule;
    }

    private static Map<String, Object> isTrue(String path) {
        return Map.of("And", List.of(ordered("Variable", path, "IsPresent", true),
                ordered("Variable", path, "BooleanEquals", true)));
    }

    private static Map<String, Object> ordered(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
