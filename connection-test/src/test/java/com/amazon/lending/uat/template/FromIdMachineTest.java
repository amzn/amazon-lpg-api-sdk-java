/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The FromId machine, run by the interpreter with a fake Lambda whose StartFromId answers as the real step does for
 * each row of the id table: it runs the one stage the id leads to, the steps the partner's resource has done passing
 * through, and no cleanup; a plan stops after Start from id; a refusal, a failed or thrown step and a stage that
 * cannot start end the run failed.
 */
class FromIdMachineTest {
    private static JsonNode fromId;
    private static final Map<String, JsonNode> STAGES = new LinkedHashMap<>();
    private static final String PREFIX = PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}-";
    /** The tag each stage's execution name ends in when the FromId machine starts it. */
    static final Map<String, String> TAGS = Map.of("Offer", "offer", "Application", "application",
            "AccountLock", "lock", "CreditApproval", "credit", "Loan", "loan", "Repayments", "repayments",
            "Reporting", "reporting");

    @BeforeAll
    static void load() throws IOException {
        JsonNode template = new ObjectMapper(new YAMLFactory()).readTree(TemplateTest.TEMPLATE.toFile());
        template.get("Resources").forEach(r -> {
            if (!"AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                return;
            }
            String suffix = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText()
                    .substring(PREFIX.length());
            if (suffix.startsWith("Stage-")) {
                STAGES.put("${" + suffix.substring("Stage-".length()) + "Arn}", r.get("Properties").get("Definition"));
            } else if (StateMachineTest.FROM_ID.equals(suffix)) {
                fromId = r.get("Properties").get("Definition");
            }
        });
    }

    /** What the fake Lambda does: which step throws or fails, and what StartFromId answers. */
    private record Lambda(String stage, List<String> done, Boolean lock, String failing, String throwing,
            boolean refuse) {
    }

    /** A run: the steps that ran (not passed through), and the interpreter's record. */
    private record Run(List<String> ran, MachineRun machine) {
    }

    /** What each run's Start from id was given as options: the input as given, with the defaults. */
    private static final List<JsonNode> OPTIONS = new ArrayList<>();

    private static Run run(Lambda lambda, Map<String, Object> input, String name) {
        List<String> ran = new ArrayList<>();
        MachineRun machine = new MachineRun((call, payload) -> {
            if ("StartFromId".equals(call.step())) {
                OPTIONS.add(payload.get("options"));
            }
            RunState state = Support.mapper().convertValue(call.state(), RunState.class);
            if (StepDispatcher.passesThrough(call.step(), state)) {
                return call.state();
            }
            ran.add(call.step());
            if (ScenarioStart.scenarioOf(call.step()).isPresent()) {
                // The real step: it must keep the partner's ids and what Start from id found.
                return Support.mapper().valueToTree(new ScenarioStart(ScenarioStart.scenarioOf(call.step()).get())
                        .run(null, state).state());
            }
            if (call.step().equals(lambda.throwing())) {
                throw new MachineRun.Thrown("Lambda.Unknown", "{}");
            }
            ObjectNode next = call.state().deepCopy();
            if ("StartFromId".equals(call.step())) {
                if (state.fromId().id() != null) {
                    next.put("offerId", "o-given");
                }
                if (lambda.refuse()) {
                    next.put("failed", true);
                    return next;
                }
                ObjectNode from = (ObjectNode) next.get("fromId");
                from.put("stage", lambda.stage());
                from.set("doneSteps", Support.mapper().valueToTree(lambda.done()));
                if (lambda.lock() != null) {
                    next.put("accountLockRequired", lambda.lock());
                }
            }
            if (call.step().equals(lambda.failing())) {
                next.put("failed", true);
            }
            return next;
        }, STAGES);
        return new Run(ran, machine.start(fromId, Support.mapper().valueToTree(input), StateMachineTest.FROM_ID,
                name));
    }

    private static Run run(Lambda lambda, Map<String, Object> input) {
        return run(lambda, input, "exec");
    }

    private static Lambda answers(String stage, String done, Boolean lock) {
        return new Lambda(stage, done == null ? List.of() : Arrays.asList(done.split(" ")), lock, null, null, false);
    }

    /** Given | scenario | repayments | stage | done steps | lock flag | the steps that then run. */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "none | happy | false | Offer | | | StartHappy CreateOffer InquireOffer",
        "offer OPEN | happy | false | Offer | CreateOffer | | StartHappy InquireOffer",
        "offer INQUIRED | happy | false | Application | | | CreateApplication ReceiveApplication ApproveApplication"
                + " ConfirmApplication",
        "application CREATED | happy | false | Application | CreateApplication | | ReceiveApplication"
                + " ApproveApplication ConfirmApplication",
        "application RECEIVED | happy | false | Application | CreateApplication ReceiveApplication | |"
                + " ApproveApplication ConfirmApplication",
        "application APPROVED, no lock | happy | false | Application | CreateApplication ReceiveApplication"
                + " ApproveApplication | false | ConfirmApplication",
        "application APPROVED, lock required | happy | false | AccountLock | | true | LockAccountAndConfirm"
                + " ConfirmAccountLock",
        "application CONFIRMED, lock LOCKED | happy | false | AccountLock | LockAccountAndConfirm | true |"
                + " ConfirmAccountLock",
        "application CONFIRMED | happy | false | CreditApproval | | false | CreateCreditApproval",
        "credit approval ACTIVE | happy | false | Loan | | | CreateLoan",
        "loan ACTIVE | happy | false | Reporting | | | ReportLoanData",
        "loan ACTIVE, repayments | happy | true | Repayments | | | CreateRepaymentSchedule PayInstallment"
                + " VerifyRepaymentSchedule GetRepaymentDetail",
        "application RECEIVED, reject | reject | false | Application | CreateApplication ReceiveApplication | |"
                + " RejectApplication VerifyRejected",
        "application CREATED, abandon | abandon | false | Application | CreateApplication | | ReceiveApplication"
                + " AbandonApplication VerifyAbandoned"})
    void eachRowRunsItsOneStageWithTheDoneStepsPassedThroughAndNoCleanup(ArgumentsAccessor row) {
        String given = row.getString(0);
        String scenario = row.getString(1);
        boolean repayments = row.getBoolean(2);
        String stage = row.getString(3);
        String done = row.getString(4);
        Boolean lock = row.get(5, Boolean.class);
        String then = row.getString(6);
        boolean none = "none".equals(given);
        Map<String, Object> input = new LinkedHashMap<>(Map.of("merchantIndex", 2));
        if (!none) {
            input.put("id", "amzn1.lending.x.us.1");
        }
        if (!"happy".equals(scenario)) {
            input.put("scenario", scenario);
        }
        if (repayments) {
            input.put("repayments", true);
        }

        Run run = run(answers(stage, done, lock), input);

        List<String> expected = new ArrayList<>(List.of("Preflight", "StartFromId"));
        expected.addAll(Arrays.asList(then.split(" ")));
        assertEquals(expected, run.ran(), given + " " + run.machine().entered() + " " + run.machine().end());
        assertTrue(run.machine().end().succeeded(), given + ": " + run.machine().end());
        assertEquals(List.of("exec-fromid-" + TAGS.get(stage)), run.machine().children().stream()
                .map(MachineRun.Child::name).toList(), given + ": one stage, named <run>-fromid-<word>");
        assertTrue(run.ran().stream().noneMatch(s -> s.startsWith("Cleanup")), given + ": no cleanup");
        assertEquals(0, run.machine().failedChildren());
        Map<String, Object> stageInput = stageInput(2, scenario, repayments, Map.of());
        run.machine().calls().forEach(call -> assertEquals(Support.mapper().valueToTree(stageInput), call.input(),
                "every step sees the run options, not the id"));
        assertEquals(scenario, run.machine().children().get(0).input().get("scenario").get("name").asText());
        JsonNode state = run.machine().end().output().get("state");
        assertEquals(none ? "" : "amzn1.lending.x.us.1", state.path("fromId").path("id").asText(""),
                "the output is the state");
        assertEquals(none ? "" : "o-given", state.path("offerId").asText(), given + ": the partner's ids survive the"
                + " scenario start");
        run.machine().calls().stream().filter(c -> "CreateOffer".equals(c.step()) || "InquireOffer".equals(c.step()))
                .forEach(c -> assertEquals(none ? "" : "o-given", c.state().path("offerId").asText(), none
                        ? "no id: CreateOffer makes a new one" : "the given offer, not a new one"));
    }

    @Test
    void anIdlessRunTakesTheDefaultsAndAPlanStopsAfterStartFromId() {
        Run none = run(answers("Offer", null, null), Map.of());
        assertEquals("", none.machine().calls().get(0).state().path("fromId").path("id").asText("x"),
                "no id: the step reads none");
        assertEquals("exec-uuid-happy", none.machine().calls().get(0).state().path("runId").asText(), "a run id that"
                + " ends in its scenario, as a test's: cleanup can find a lost loan by it");
        assertEquals(Support.mapper().valueToTree(stageInput(0, "happy", false, Map.of())), none.machine().calls()
                .get(0).input(), "no run settings: each is empty, which a run reads as not given");

        Run read = run(answers("", null, null), Map.of("read", List.of("amzn1.lending.loan.us.1"), "planOnly", true));
        assertEquals(List.of("amzn1.lending.loan.us.1"), Support.mapper().convertValue(read.machine().calls().get(1)
                .state().get("fromId").get("read"), List.class), "the ids to read reach Start from id");
        assertTrue(read.machine().children().isEmpty());
        for (Object planOnly : List.of(true, "true", "True", 1, "yes")) {
            Run plan = run(answers("Loan", null, null), Map.of("id", "amzn1.lending.creditapproval.us.1", "planOnly",
                    planOnly));
            assertEquals(List.of("Preflight", "StartFromId"), plan.ran(), "planOnly=" + planOnly);
            assertTrue(plan.machine().children().isEmpty());
            assertTrue(plan.machine().end().succeeded());
            assertEquals("Loan", plan.machine().end().output().get("state").get("fromId").get("stage").asText());
        }
    }

    @Test
    void theRunSettingsAndUatConfigsReachEveryStep() {
        Map<String, Object> settings = Map.of("amount", 5000, "termUnit", "WEEK", "uatConfig", Map.of("apr", "0.1"));
        Map<String, Object> input = new LinkedHashMap<>(settings);
        input.put("id", "amzn1.lending.creditapproval.us.1");

        Run run = run(answers("Loan", null, null), input);

        assertEquals(1, run.machine().children().size());
        run.machine().calls().forEach(call -> assertEquals(Support.mapper().valueToTree(stageInput(0, "happy", false,
                settings)), call.input(), call.step()));
        RunParameters.Terms seen = RunParameters.from(Support.mapper().convertValue(run.machine().calls().get(0)
                .input(), Map.class)).terms();
        assertEquals(0, new BigDecimal("5000").compareTo(seen.amount()), "the run option");
        assertEquals(new BigDecimal("0.1"), seen.apr(), "uat.config's, not hidden by the blank apr beside it");
        assertEquals("WEEK", seen.termUnit());
    }

    /** The input every step of a run from an id sees: the run options, each run setting empty unless given. */
    private static Map<String, Object> stageInput(int merchantIndex, String scenario, boolean repayments,
            Map<String, Object> given) {
        Map<String, Object> input = new LinkedHashMap<>(Map.of("merchantIndex", merchantIndex, "scenario", scenario,
                "includeRepayments", repayments, "uatConfig", Map.of()));
        RunParameters.SETTINGS.forEach(key -> input.put(key, ""));
        input.putAll(given);
        return input;
    }

    @Test
    void onlyAPlanOnlyOfFalseRunsTheStage() {
        for (Object planOnly : List.of(false, "false")) {
            assertEquals(1, run(answers("Loan", null, null), Map.of("id", "amzn1.lending.creditapproval.us.1",
                    "planOnly", planOnly)).machine().children().size(), "planOnly=" + planOnly);
        }
        Run planError = run(new Lambda(null, List.of(), null, null, "StartFromId", false), Map.of("planOnly", true));
        assertEquals("UatRunFailed", planError.machine().end().error(), "a plan that hit an error fails");
        Run refusedNoPlan = run(new Lambda(null, List.of(), null, null, null, true), Map.of("planOnly", false));
        assertEquals("UatRunFailed", refusedNoPlan.machine().end().error());
        assertEquals("", run(answers("Offer", null, null), Map.of()).machine().calls().get(1).state().path("fromId")
                .path("expect").asText(""), "no expected stage by default");
        assertEquals("Loan", run(answers("Loan", null, null), Map.of("id", "x", "expectStage", "Loan", "planOnly",
                true)).machine().calls().get(1).state().path("fromId").path("expect").asText(), "passed on");
    }

    @Test
    void aRefusalEndsTheRunFailedButAPlansRefusalSucceedsWithItsState() {
        Lambda refuse = new Lambda(null, List.of(), null, null, null, true);

        Run run = run(refuse, Map.of("id", "amzn1.lending.loan.us.1"));
        Run plan = run(refuse, Map.of("id", "amzn1.lending.loan.us.1", "planOnly", true));

        assertEquals("UatRunFailed", run.machine().end().error());
        assertTrue(run.machine().children().isEmpty(), "nothing runs");
        assertTrue(plan.machine().end().succeeded(), "a plan's answer, even a refusal, is no failed run");
        assertTrue(plan.machine().end().output().get("state").get("failed").asBoolean());
        Run preflight = run(new Lambda(null, List.of(), null, "Preflight", null, false), Map.of());
        assertEquals(List.of("Preflight"), preflight.ran(), "Start from id passes through after a failed Preflight");
        assertEquals("UatRunFailed", preflight.machine().end().error());
        Run threw = run(new Lambda(null, List.of(), null, null, "StartFromId", false), Map.of());
        assertEquals("UatRunFailed", threw.machine().end().error());
        assertTrue(threw.machine().children().isEmpty());
    }

    @Test
    void aFailedOrThrownStepOrAStageThatCannotStartEndsTheRunFailedWithTheStatesIds() throws Exception {
        Lambda failing = new Lambda("Application", List.of("CreateApplication"), null, "ReceiveApplication", null,
                false);
        Run failed = run(failing, Map.of("id", "amzn1.lending.application.us.1"));
        assertEquals(List.of("Preflight", "StartFromId", "ReceiveApplication"), failed.ran(), "the rest pass through");
        assertEquals("UatRunFailed", failed.machine().end().error());
        assertEquals(Support.mapper().writeValueAsString(failed.machine().returned().get(failed.machine().returned()
                .size() - 1)), failed.machine().end().cause(), "the cause is the state ReceiveApplication returned");

        Lambda throwing = new Lambda("Loan", List.of(), null, null, "CreateLoan", false);
        Run threw = run(throwing, Map.of("id", "amzn1.lending.creditapproval.us.1"));
        assertEquals("UatRunFailed", threw.machine().end().error(), "the stage's Catch, then Check stage");
        assertEquals(0, threw.machine().failedChildren(), "the stage itself still succeeds");

        List<String> ran = new ArrayList<>();
        MachineRun noStart = new MachineRun((call, payload) -> {
            ran.add(call.step());
            ObjectNode next = call.state().deepCopy();
            if ("StartFromId".equals(call.step())) {
                ((ObjectNode) next.get("fromId")).put("stage", "Reporting");
            }
            return next;
        }, STAGES).failingChildStart(0).start(fromId, Support.mapper().valueToTree(Map.of("id",
                "amzn1.lending.loan.us.1")), StateMachineTest.FROM_ID, "exec");
        assertEquals("UatRunFailed", noStart.end().error());
        assertFalse(ran.contains("ReportLoanData"));
    }

    @Test
    void aStageNotInTheTableEndsTheRunFailedAndALongNameIsRefusedFirst() {
        Run unknown = run(answers("Elsewhere", null, null), Map.of());
        assertEquals("UatRunFailed", unknown.machine().end().error());
        assertTrue(unknown.machine().children().isEmpty());

        Run longName = run(answers("Offer", null, null), Map.of(), "n".repeat(56));
        assertEquals("UatRunNameTooLong", longName.machine().end().error());
        assertTrue(longName.ran().isEmpty());
        assertTrue(run(answers("Offer", null, null), Map.of(), "n".repeat(55)).machine().end().succeeded(),
                "55 characters: -fromid- and the longest stage word make 74, under Step Functions' 80");
    }

    @Test
    void whichStageHasABoxForEachStageInRunOrder() {
        List<String> named = new ArrayList<>();
        fromId.get("States").get("Which stage?").get("Choices").forEach(choice -> choice.get("And").forEach(rule -> {
            if (rule.has("StringEquals")) {
                named.add(rule.get("StringEquals").asText());
            }
        }));

        assertEquals(Domain.STAGES, named, "the runner's stages, as Start from id names them");
        assertEquals(new java.util.TreeSet<>(Domain.STAGES), new java.util.TreeSet<>(TAGS.keySet()));
    }

    @Test
    void theMachineHasTheTestsTimeLimitAndNoCleanup() {
        assertEquals(1800, fromId.get("TimeoutSeconds").asInt());
        assertEquals("Check run name", fromId.get("StartAt").asText());
        assertNull(fromId.get("States").get("Cleanup"), "no cleanup");
        assertNull(fromId.get("States").get("CleanupAfterError"));
    }

    /** A plan whose Preflight fails is a failed run: only Start from id's answer, even a refusal, ends a plan Done. */
    @Test
    void aPlanWhosePreflightFailsFailsAndStartFromIdGetsTheInputAsGiven() {
        Run plan = run(new Lambda(null, List.of(), null, "Preflight", null, false), Map.of("planOnly", true));
        assertEquals("UatRunFailed", plan.machine().end().error());
        assertEquals(List.of("Preflight"), plan.ran());
        Run thrown = run(new Lambda(null, List.of(), null, null, "Preflight", false), Map.of("planOnly", true));
        assertEquals("UatRunFailed", thrown.machine().end().error(), "a Preflight that threw too");

        OPTIONS.clear();
        run(answers("Loan", null, null), Map.of("id", "x", "planonly", true));
        Map<String, Object> given = new LinkedHashMap<>(Map.of("id", "x", "planonly", true, "expectStage", "",
                "scenario", "happy", "repayments", false, "planOnly", false, "merchantIndex", 0, "read", List.of(),
                "uatConfig", Map.of()));
        RunParameters.SETTINGS.forEach(key -> given.put(key, ""));
        assertEquals(Support.mapper().valueToTree(given), OPTIONS.get(0), "the misspelt key reaches Start from id,"
                + " which refuses it (HandlerTest)");
    }

    @Test
    void everyTaskKeepsTheSharedRetryAndCatch() {
        fromId.get("States").fields().forEachRemaining(e -> {
            JsonNode s = e.getValue();
            if (!"Task".equals(s.path("Type").asText())) {
                return;
            }
            assertFalse(s.path("Retry").isEmpty(), e.getKey() + ": retries");
            assertEquals("States.ALL", s.path("Catch").get(0).path("ErrorEquals").get(0).asText(), e.getKey()
                    + ": catches every error");
        });
    }
}
