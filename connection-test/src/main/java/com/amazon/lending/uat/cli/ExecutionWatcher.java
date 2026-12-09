/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryRequest;
import software.amazon.awssdk.services.sfn.model.GetExecutionHistoryResponse;
import software.amazon.awssdk.services.sfn.model.HistoryEvent;
import software.amazon.awssdk.services.sfn.model.HistoryEventType;

import java.io.PrintStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Follows one execution and the stages' child executions it starts, printing a line per finished step, and returns
 * its final state.
 */
final class ExecutionWatcher {
    private static final String STATES_RESOURCE = "states";
    static final Map<String, String> WAITS = Map.of("WaitAfterCreditApproval", "credit approval settles",
            "WaitAfterLoan", "loan settles");
    static final Duration POLL = Duration.ofSeconds(2);
    /** How long to wait, after the execution ends, for a child execution it started to end too (a stop reaches it). */
    static final Duration CHILD_GRACE = Duration.ofSeconds(30);
    /** A task's end other than success: for a box, its stage start or the stage it waited on failed. */
    private static final Set<HistoryEventType> TASK_FAILURES = Set.of(HistoryEventType.TASK_FAILED,
            HistoryEventType.TASK_TIMED_OUT, HistoryEventType.TASK_START_FAILED, HistoryEventType.TASK_SUBMIT_FAILED);
    private static final Set<HistoryEventType> ENDS = Set.of(HistoryEventType.EXECUTION_SUCCEEDED,
            HistoryEventType.EXECUTION_FAILED, HistoryEventType.EXECUTION_ABORTED,
            HistoryEventType.EXECUTION_TIMED_OUT);

    @FunctionalInterface
    interface Sleeper {
        Sleeper REAL = duration -> Thread.sleep(duration.toMillis());

        void sleep(Duration duration) throws InterruptedException;
    }

    /**
     * What a watched execution ended with; a null status means the wait timed out. {@code stageLost}: a stage's box
     * task failed after it had started the stage's execution, so the box's Catch went on with the state from before
     * the stage, and the test's cleanup may have missed what the stage created.
     */
    record Watched(String status, Execution execution, JsonNode state, Failure lambdaFailure, String inFlight,
            boolean stageLost) {
        boolean timedOut() {
            return status == null;
        }

        String name() {
            return execution.name();
        }

        String arn() {
            return execution.arn();
        }

        Instant start() {
            return execution.start();
        }

        Instant stop() {
            return execution.stop();
        }
    }

    /** The watched execution: its name, ARN, and when it started and stopped (null while it runs). */
    record Execution(String name, String arn, Instant start, Instant stop) {
    }

    /** A Lambda or task error: the step (or task state) it hit, its message, and when. */
    record Failure(String name, String message, String at) {
    }

    /** A history event and the execution it is in: the watched one or a child execution it started. */
    record Event(String execution, HistoryEvent event) {
    }

    private final SfnClient sfn;
    private final PrintStream out;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Duration timeout;

    ExecutionWatcher(SfnClient sfn, PrintStream out, Clock clock, Sleeper sleeper, Duration timeout) {
        this.sfn = sfn;
        this.out = out;
        this.clock = clock;
        this.sleeper = sleeper;
        this.timeout = timeout;
    }

    Watched watch(String executionArn) throws InterruptedException {
        Instant deadline = clock.instant().plus(timeout);
        Instant childDeadline = null;
        Follow follow = new Follow(executionArn);
        DescribeExecutionResponse described;
        while (true) {
            // Status first, then history: a run that ends between the two calls still has its last events read.
            described = sfn.describeExecution(DescribeExecutionRequest.builder().executionArn(executionArn).build());
            nestedHistory(sfn, executionArn, follow.endedHistories).forEach(follow::read);
            if (described.status() != ExecutionStatus.RUNNING) {
                // An ended execution ends its child shortly after (a stop, or a box that failed); wait for its end.
                childDeadline = childDeadline == null ? clock.instant().plus(CHILD_GRACE) : childDeadline;
                List<String> running = follow.childrenRunning();
                if (running.isEmpty()) {
                    break;
                }
                if (!clock.instant().isBefore(childDeadline)) {
                    running.forEach(child -> out.println("! Stage execution " + child.substring(child.lastIndexOf(':')
                            + 1) + " is still running after its test ended: wait for it to end before ./uat.sh cleanup"
                            + " or another run on this seller"));
                    break;
                }
                sleeper.sleep(POLL);
                continue;
            }
            if (!clock.instant().isBefore(deadline)) {
                out.println("! Still running after " + timeout.toMinutes() + " min; stopped waiting. Check the"
                        + " execution in the Step Functions console.");
                return follow.watched(null, new Execution(described.name(), executionArn, described.startDate(),
                        null), orEmpty(follow.lastState));
            }
            sleeper.sleep(POLL);
        }
        return follow.watched(described.statusAsString(), new Execution(described.name(), executionArn,
                described.startDate(), described.stopDate()), finalState(described, follow.lastState));
    }

    /** What following an execution has read so far, across polls: each event of it and of its stages', once. */
    private final class Follow {
        private final String arn;
        private final Set<String> seen = new HashSet<>();
        /** The history of each execution that has ended, which can't change, so is read once. */
        private final Map<String, List<HistoryEvent>> endedHistories = new HashMap<>();
        private final Set<String> children = new HashSet<>();
        private final Set<String> ended = new HashSet<>();
        /** The boxes whose task starts a stage's execution. */
        private final Set<String> stages = new HashSet<>();
        /** The task each execution is in: a test's box, or a stage's step (a box's failure is the box's). */
        private final Map<String, String> tasks = new HashMap<>();
        /** The box, by execution, that has started its stage's execution. */
        private final Map<String, String> boxesStarted = new HashMap<>();
        /** The executions whose box's task last ended in a failure. */
        private final Set<String> boxesFailed = new HashSet<>();
        private JsonNode lastState;
        private Failure lambdaFailure;
        private int rowsIn;
        private String inFlight;
        private boolean stageLost;

        Follow(String arn) {
            this.arn = arn;
        }

        /** Reads an event the first time it comes, printing its line if it has one. */
        void read(Event event) {
            HistoryEvent e = event.event();
            if (!seen.add(event.execution() + "#" + e.id())) {
                return;
            }
            if (ENDS.contains(e.type())) {
                ended.add(event.execution());
            }
            String task = noteTask(event);
            boolean boxExited = noteBoxExit(event);
            lastState = (boxExited ? stageState(e) : onEvent(e, rowsIn)).orElse(lastState);
            failure(e, task).ifPresent(this::failed);
            // A retry that succeeded recovered from it: a step's Lambda call, or a box's stage start.
            if ((e.type() == HistoryEventType.LAMBDA_FUNCTION_SUCCEEDED || e.type() == HistoryEventType.TASK_SUCCEEDED)
                    && lambdaFailure != null && lambdaFailure.name().equals(task)) {
                lambdaFailure = null;
            }
        }

        /** Notes the task the event's execution is in after it, the step in flight and a stage start. */
        private String noteTask(Event event) {
            HistoryEvent e = event.event();
            String task = tasks.get(event.execution());
            if (e.type() == HistoryEventType.TASK_STATE_ENTERED) {
                task = e.stateEnteredEventDetails().name();
                rowsIn = rows(parse(e.stateEnteredEventDetails().input()).path("state"));
            }
            String box = task;
            childArn(e).ifPresent(child -> {
                children.add(child);
                boxesStarted.put(event.execution(), box);
            });
            if (e.type() == HistoryEventType.TASK_STATE_ENTERED || e.type() == HistoryEventType.WAIT_STATE_ENTERED) {
                inFlight = e.stateEnteredEventDetails().name();
            } else if (e.type() == HistoryEventType.LAMBDA_FUNCTION_SCHEDULED && task != null
                    && !StepResult.isCleanupStep(task)) {
                // The step the task runs, as one task state can run several (StartScenario); a cleanup state
                // (CleanupAfterError, which runs the Cleanup step) keeps its own name.
                String step = text(parse(e.lambdaFunctionScheduledEventDetails().input()), "step", task);
                task = step;
                inFlight = step;
            } else if (e.type() == HistoryEventType.TASK_SCHEDULED
                    && STATES_RESOURCE.equals(e.taskScheduledEventDetails().resourceType())) {
                stages.add(task); // a stage's box: its child execution's steps follow
                inFlight = null;
            } else if (e.type() == HistoryEventType.TASK_STATE_EXITED) {
                inFlight = null; // a stop now is between steps, not in the one that finished
            }
            tasks.put(event.execution(), task);
            return task;
        }

        /** Notes how a box's task ended, and a stage it lost; returns whether the event is a stage's box exiting. */
        private boolean noteBoxExit(Event event) {
            HistoryEvent e = event.event();
            if (TASK_FAILURES.contains(e.type())) {
                boxesFailed.add(event.execution());
            } else if (e.type() == HistoryEventType.TASK_SUCCEEDED) {
                boxesFailed.remove(event.execution()); // a retry that worked, or the stage it waited on ended well
            }
            boolean exited = e.type() == HistoryEventType.TASK_STATE_EXITED && event.execution().equals(arn)
                    && stages.contains(e.stateExitedEventDetails().name());
            if (exited) {
                // Its task failed once its stage had started (the stage stopped or failed, or the box failed after it):
                // the box's Catch passed on the state from before the stage, without the stage's ids. A box whose task
                // succeeded passed on the stage's own state, an "error" a step's Catch wrote included.
                boolean started = e.stateExitedEventDetails().name().equals(boxesStarted.remove(event.execution()));
                stageLost |= boxesFailed.remove(event.execution()) && started;
            }
            return exited;
        }

        /** The latest failure wins, except that cleanup's never hides a step's before it. */
        private void failed(Failure failure) {
            if (lambdaFailure == null || StepResult.isCleanupStep(lambdaFailure.name())
                    || !StepResult.isCleanupStep(failure.name())) {
                lambdaFailure = failure;
            }
        }

        /** The stage executions started that have not ended, by ARN. */
        List<String> childrenRunning() {
            return children.stream().filter(child -> !ended.contains(child)).sorted().toList();
        }

        Watched watched(String status, Execution execution, JsonNode state) {
            return new Watched(status, execution, state, lambdaFailure, inFlight, stageLost);
        }
    }

    /** The execution's history with each child execution's history right after the event that started it. */
    static List<Event> nestedHistory(SfnClient sfn, String arn) {
        return nestedHistory(sfn, arn, new HashMap<>());
    }

    /**
     * As above, reading an execution that has ended only once: {@code endedHistories} caches, and is filled with, the
     * history of each execution that has ended, across polls.
     */
    private static List<Event> nestedHistory(SfnClient sfn, String arn,
            Map<String, List<HistoryEvent>> endedHistories) {
        List<HistoryEvent> own = endedHistories.containsKey(arn) ? endedHistories.get(arn) : history(sfn, arn);
        if (own.stream().anyMatch(e -> ENDS.contains(e.type()))) {
            endedHistories.put(arn, own);
        }
        List<Event> events = new ArrayList<>();
        for (HistoryEvent e : own) {
            events.add(new Event(arn, e));
            childArn(e).ifPresent(child -> events.addAll(nestedHistory(sfn, child, endedHistories)));
        }
        return events;
    }

    /** The child execution a startExecution task started, from its submitted event. */
    private static Optional<String> childArn(HistoryEvent e) {
        if (e.type() != HistoryEventType.TASK_SUBMITTED
                || !STATES_RESOURCE.equals(e.taskSubmittedEventDetails().resourceType())) {
            return Optional.empty();
        }
        return Optional.ofNullable(text(parse(e.taskSubmittedEventDetails().output()), "ExecutionArn", null));
    }

    private static List<HistoryEvent> history(SfnClient sfn, String arn) {
        List<HistoryEvent> events = new ArrayList<>();
        String token = null;
        do {
            GetExecutionHistoryResponse page = sfn.getExecutionHistory(GetExecutionHistoryRequest.builder()
                    .executionArn(arn).maxResults(1000).nextToken(token).build());
            events.addAll(page.events());
            token = page.nextToken();
        } while (token != null);
        return events;
    }

    /** The run state a stage's box passed on: its child execution's, whose steps have printed their lines. */
    private static Optional<JsonNode> stageState(HistoryEvent e) {
        JsonNode output = parse(e.stateExitedEventDetails().output());
        if (output.has("error")) {
            return Optional.empty(); // the state from before its stage, through its Catch; the stage's own is newer
        }
        JsonNode state = output.path("state");
        return state.isObject() ? Optional.of(state) : Optional.empty();
    }

    /** How many rows a run state holds. */
    private static int rows(JsonNode state) {
        return state.path("results").size();
    }

    /**
     * Prints the event's line, if it has one; returns the run state a finished task left. A step task that added no
     * row to the {@code rowsIn} it was given passed through after a failure, and prints nothing.
     */
    private Optional<JsonNode> onEvent(HistoryEvent e, int rowsIn) {
        if (e.type() == HistoryEventType.WAIT_STATE_ENTERED) {
            String name = e.stateEnteredEventDetails().name();
            out.println("  … waiting (" + WAITS.getOrDefault(name, name) + ")");
            return Optional.empty();
        }
        if (e.type() != HistoryEventType.TASK_STATE_EXITED) {
            return Optional.empty();
        }
        String name = e.stateExitedEventDetails().name();
        JsonNode output = parse(e.stateExitedEventDetails().output());
        JsonNode state = output.path("state");
        // A caught Lambda error leaves the task's input as its state; the error line is already printed.
        if (name.startsWith(StepPlan.CLEANUP)) {
            boolean failed = output.has("cleanupError") || state.path("cleanupFailed").asBoolean(false);
            line(failed ? StepResult.FAILED : StepResult.SUCCEEDED,
                    StepPlan.CLEANUP.equals(name) ? cleanupName(state) : name, durationOf(state),
                    failed ? "cleanup failed" : "cleanup done");
            return Optional.of(state);
        }
        if (output.has("error")) {
            return Optional.of(state);
        }
        // The task's own row is the last result, named by its step: a state's name need not be its step's.
        JsonNode results = state.path("results");
        JsonNode result = results.size() <= rowsIn ? null : results.get(results.size() - 1);
        if (result != null && !ScenarioStart.hidden(result.path("step").asText(), result.path("status").asText())) {
            String status = result.path("status").asText();
            String detail = text(result, "message", "");
            String idKey = RunState.ID_BY_STEP.get(result.path("step").asText());
            if (StepResult.SUCCEEDED.equals(status) && idKey != null && state.hasNonNull(idKey)) {
                detail = idKey + "=" + state.get(idKey).asText();
            } else if (StepResult.FAILED.equals(status) && result.hasNonNull("at")) {
                detail = detail + "  at " + result.get("at").asText();
            }
            line(status, result.path("step").asText(name), result.path("durationMs").asLong() / 1000.0, detail);
        }
        return Optional.of(state);
    }

    /** Prints and returns a Lambda or task error in the history; empty for any other event. */
    private Optional<Failure> failure(HistoryEvent e, String task) {
        String error;
        String cause;
        switch (e.type()) {
            case LAMBDA_FUNCTION_FAILED -> {
                error = e.lambdaFunctionFailedEventDetails().error();
                cause = e.lambdaFunctionFailedEventDetails().cause();
            }
            case LAMBDA_FUNCTION_TIMED_OUT -> {
                error = e.lambdaFunctionTimedOutEventDetails().error();
                cause = e.lambdaFunctionTimedOutEventDetails().cause();
            }
            case LAMBDA_FUNCTION_START_FAILED -> {
                error = e.lambdaFunctionStartFailedEventDetails().error();
                cause = e.lambdaFunctionStartFailedEventDetails().cause();
            }
            case LAMBDA_FUNCTION_SCHEDULE_FAILED -> {
                error = e.lambdaFunctionScheduleFailedEventDetails().error();
                cause = e.lambdaFunctionScheduleFailedEventDetails().cause();
            }
            case TASK_FAILED -> {
                error = e.taskFailedEventDetails().error();
                cause = e.taskFailedEventDetails().cause();
            }
            case TASK_TIMED_OUT -> {
                error = e.taskTimedOutEventDetails().error();
                cause = e.taskTimedOutEventDetails().cause();
            }
            case TASK_START_FAILED -> {
                error = e.taskStartFailedEventDetails().error();
                cause = e.taskStartFailedEventDetails().cause();
            }
            case TASK_SUBMIT_FAILED -> {
                error = e.taskSubmitFailedEventDetails().error();
                cause = e.taskSubmitFailedEventDetails().cause();
            }
            default -> {
                return Optional.empty();
            }
        }
        String message = lambdaMessage(parse(cause), error == null ? "error" : error);
        String at = e.timestamp() == null ? null : Support.iso(e.timestamp());
        out.println("  ✘ " + message + "  at " + at);
        return Optional.of(new Failure(task == null ? "Run" : task, message, at));
    }

    /** The output's state when it succeeded, the Fail cause (the state JSON) when it failed, else the last seen. */
    private static JsonNode finalState(DescribeExecutionResponse d, JsonNode lastState) {
        if (d.output() != null) {
            JsonNode state = parse(d.output()).path("state");
            if (state.isObject()) {
                return state;
            }
        }
        if (d.status() == ExecutionStatus.FAILED && d.cause() != null) {
            JsonNode cause = parse(d.cause());
            if (cause.isObject() && cause.size() > 0) {
                return cause;
            }
        }
        return orEmpty(lastState);
    }

    private static JsonNode orEmpty(JsonNode state) {
        return state == null ? JsonNodeFactory.instance.objectNode() : state;
    }

    /**
     * The name the shared Cleanup state's line shows for the scenario it cleaned up: Cleanup, CleanupReject or
     * CleanupAbandon, from the scenario suffix of the run id, so an All run's lines say which scenario each cleanup
     * was.
     */
    private static String cleanupName(JsonNode state) {
        return scenarioOf(state.path("runId").asText()).filter(s -> !StepPlan.HAPPY.equals(s))
                .map(s -> StepPlan.CLEANUP + s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1))
                .orElse(StepPlan.CLEANUP);
    }

    /** The scenario a run id's suffix names (a scenario's start names its run id after it), if any. */
    static Optional<String> scenarioOf(String runId) {
        return StepPlan.ALL_SCENARIOS.stream().filter(s -> runId.endsWith("-" + s)).findFirst();
    }

    /** Seconds the run's Cleanup or CleanupOnly step took (its last row), or 0. */
    private static double durationOf(JsonNode state) {
        double seconds = 0;
        for (JsonNode r : state.path("results")) {
            if (Set.of(StepPlan.CLEANUP, StepPlan.CLEANUP_ONLY).contains(r.path("step").asText())) {
                seconds = r.path("durationMs").asLong() / 1000.0;
            }
        }
        return seconds;
    }

    static String mark(String status) {
        return switch (status) {
            case StepResult.SUCCEEDED -> "✔";
            case StepResult.SKIPPED -> "–";
            case StepResult.FAILED -> "✘";
            default -> "?";
        };
    }

    private void line(String status, String name, double seconds, String detail) {
        out.println(String.format(Locale.ROOT, "  %s %-26s %5.1fs  %s", mark(status), name, seconds, detail)
                .stripTrailing());
    }

    /** A Lambda error by its class only (its message is in the runner's log group), else the error's name. */
    static String lambdaMessage(JsonNode cause, String fallback) {
        String type = text(cause, "errorType", null);
        return type == null ? fallback
                : type.substring(type.lastIndexOf('.') + 1) + " (message not shown; see the runner's log group)";
    }

    static JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return JsonNodeFactory.instance.objectNode();
        }
        try {
            return Support.mapper().readTree(json);
        } catch (JsonProcessingException e) {
            return JsonNodeFactory.instance.objectNode();
        }
    }

    static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? fallback : value.asText();
    }
}
