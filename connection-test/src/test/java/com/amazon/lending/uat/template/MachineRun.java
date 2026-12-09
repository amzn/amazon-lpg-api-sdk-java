/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.template;

import com.amazon.lending.uat.steps.Support;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Runs a state machine definition the way Step Functions would, for the parts of the language the template uses
 * (Pass, Task, Choice, Wait, Succeed, Fail, Catch, ResultPath, OutputPath, a Task that runs a
 * child state machine with startExecution.sync:2, Choice rules on the execution's name, and the one JSONata condition
 * the template has: the execution name's length), with a fake Lambda. Retries are not run: a thrown step counts as
 * thrown after its retries.
 */
final class MachineRun {
    /**
     * A Lambda call: the step it ran, the state and run input it was given, and the stage it ran in: the top-level
     * state that ran it (the Task itself, or the Task that started its child machine).
     */
    record Call(String step, JsonNode state, JsonNode input, String stage) {
    }

    /** A child execution the run started: its name, the child machine's substitution key and its input. */
    record Child(String name, String machine, JsonNode input) {
    }

    static final String START_CHILD = "arn:aws:states:::states:startExecution.sync:2";
    /** An execution ARN's start, before its machine's name; a test's machine is named by the stages' ${TestPrefix}. */
    static final String EXECUTION_ARN = "arn:aws:states:us-west-2:123456789012:execution:";
    private static final Pattern NAME_LONGER = Pattern.compile(
            "\\{% \\$length\\(\\$states\\.context\\.Execution\\.Name\\) > (\\d+) %}");

    /** How a run ended: its output, or the error and cause that ended it. */
    record End(String error, String cause, JsonNode output) {
        boolean succeeded() {
            return error == null;
        }
    }

    /** A thrown error, as the fake Lambda or a Fail state raises it. */
    static final class Thrown extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String error;
        final String cause;

        Thrown(String error, String cause) {
            super(error + ": " + cause, null, false, false);
            this.error = error;
            this.cause = cause;
        }
    }

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    /** The fields each state type may have here; any other is not modelled, so the run fails rather than guess. */
    private static final Map<String, Set<String>> FIELDS = Map.of(
            "Task", Set.of("Type", "Resource", "Parameters", "ResultPath", "OutputPath", "Retry", "Catch", "Next",
                    "End"),
            "Pass", Set.of("Type", "Parameters", "Result", "ResultPath", "Next", "End"),
            "Choice", Set.of("Type", "QueryLanguage", "Choices", "Default"),
            "Wait", Set.of("Type", "Seconds", "Next"),
            "Succeed", Set.of("Type"),
            "Fail", Set.of("Type", "Error", "Cause", "CausePath"));

    /** More states than any run of the template enters: a run past it is in a cycle. */
    private static final int MAX_STATES = 10_000;

    private final BiFunction<Call, JsonNode, JsonNode> lambda;
    private final Map<String, JsonNode> machines;
    private final List<Child> children = new ArrayList<>();
    private int failedChildren;
    private final List<Call> calls = new ArrayList<>();
    private final List<JsonNode> returned = new ArrayList<>();
    private final List<String> entered = new ArrayList<>();
    private final Deque<String> stages = new ArrayDeque<>();
    private End end;
    private int failStart = -1;

    /** {@code lambda} gets the call and its full payload and returns the new state, or throws {@link Thrown}. */
    MachineRun(BiFunction<Call, JsonNode, JsonNode> lambda) {
        this(lambda, Map.of());
    }

    /** As above, with the child machines' definitions by their ARN as the parent names it (a substitution). */
    MachineRun(BiFunction<Call, JsonNode, JsonNode> lambda, Map<String, JsonNode> machines) {
        this.lambda = lambda;
        this.machines = machines;
    }

    /** Makes child start {@code n} (0-based) fail, as a start error does after its retries. */
    MachineRun failingChildStart(int n) {
        failStart = n;
        return this;
    }

    /** Starts {@code definition} as execution {@code exec} of a machine named Test. */
    MachineRun start(JsonNode definition, JsonNode input) {
        return start(definition, input, "Test", "exec");
    }

    /** Starts {@code definition} as execution {@code name} of the stack's machine {@code machine} (e.g. Happy). */
    MachineRun start(JsonNode definition, JsonNode input, String machine, String name) {
        try {
            JsonNode output = run(definition.get("States"), definition.get("StartAt").asText(), input,
                    EXECUTION_ARN + "${TestPrefix}-" + machine + ":" + name);
            end = new End(null, null, output);
        } catch (Thrown e) {
            end = new End(e.error, e.cause, null);
        }
        return this;
    }

    List<Call> calls() {
        return calls;
    }

    /** The child executions started, in order. */
    List<Child> children() {
        return children;
    }

    /** How many child executions failed (a child should always succeed). */
    int failedChildren() {
        return failedChildren;
    }

    List<String> steps() {
        return calls.stream().map(Call::step).toList();
    }

    /** The state each call returned, for the calls that did not throw. */
    List<JsonNode> returned() {
        return returned;
    }

    /** Every state entered, in order, the states inside a stage included. */
    List<String> entered() {
        return entered;
    }

    End end() {
        return end;
    }

    private JsonNode run(JsonNode states, String start, JsonNode input, String execution) {
        String name = start;
        JsonNode data = input;
        while (true) {
            JsonNode s = states.get(name);
            if (s == null) {
                throw new AssertionError("no state " + name);
            }
            entered.add(name);
            if (entered.size() > MAX_STATES) {
                throw new AssertionError("no end after " + MAX_STATES + " states, the last " + name + ": a cycle?");
            }
            String type = s.get("Type").asText();
            Set<String> fields = FIELDS.get(type);
            if (fields == null) {
                throw new AssertionError("unsupported state type " + type + " in state " + name);
            }
            String current = name;
            s.fieldNames().forEachRemaining(field -> {
                if (!fields.contains(field)) {
                    throw new AssertionError("unsupported field " + field + " in " + type + " state " + current);
                }
            });
            try {
                switch (type) {
                    case "Pass" -> data = put(data, s.path("ResultPath").asText("$"),
                            s.has("Parameters") ? parameters(s.get("Parameters"), data, execution)
                                    : s.has("Result") ? s.get("Result") : data);
                    case "Task" -> {
                        JsonNode payload = parameters(s.get("Parameters"), data, execution);
                        if (START_CHILD.equals(s.get("Resource").asText())) {
                            data = at(put(data, s.path("ResultPath").asText("$"), child(name, payload)),
                                    s.path("OutputPath").asText("$"));
                            break;
                        }
                        Call call = new Call(payload.get("step").asText(), payload.get("state"), payload.get("input"),
                                stages.isEmpty() ? name : stages.peekFirst());
                        calls.add(call);
                        JsonNode result = lambda.apply(call, payload);
                        returned.add(result);
                        data = at(put(data, s.path("ResultPath").asText("$"), result),
                                s.path("OutputPath").asText("$"));
                    }
                    case "Choice" -> {
                        name = choose(s, data, execution);
                        continue;
                    }
                    case "Wait" -> {
                        // no time passes
                    }
                    case "Succeed" -> {
                        return data;
                    }
                    case "Fail" -> throw new Thrown(s.get("Error").asText(), s.has("Cause") ? s.get("Cause").asText()
                            : intrinsic(s.get("CausePath").asText(), data, execution).asText());
                }
            } catch (Thrown e) {
                JsonNode catcher = catcher(s, e);
                ObjectNode error = JSON.objectNode().put("Error", e.error).put("Cause", e.cause);
                data = put(data, catcher.path("ResultPath").asText("$"), error);
                name = catcher.get("Next").asText();
                continue;
            }
            if (s.path("End").asBoolean(false)) {
                return data;
            }
            name = s.get("Next").asText();
        }
    }

    /**
     * Runs a child machine as startExecution.sync:2 does: a name used before fails the start, a child that fails
     * fails the task (States.TaskFailed), and the result is the execution with its output as JSON.
     */
    private JsonNode child(String task, JsonNode payload) {
        String machine = payload.get("StateMachineArn").asText();
        JsonNode definition = machines.get(machine);
        if (definition == null) {
            throw new AssertionError("no child machine " + machine);
        }
        String name = payload.get("Name").asText();
        if (children.size() == failStart) {
            failStart = -1;
            throw new Thrown("StepFunctions.AWSStepFunctionsException", "Rate exceeded: " + name);
        }
        if (children.stream().anyMatch(c -> c.name().equals(name))) {
            throw new Thrown("StepFunctions.ExecutionAlreadyExistsException", name);
        }
        children.add(new Child(name, machine, payload.get("Input")));
        stages.addLast(task);
        try {
            JsonNode output = run(definition.get("States"), definition.get("StartAt").asText(), payload.get("Input"),
                    EXECUTION_ARN + "${TestPrefix}-Stage-" + machine.replaceAll("^\\$\\{(.*?)(Arn)?}$", "$1") + ":"
                            + name);
            return JSON.objectNode().put("Status", "SUCCEEDED").set("Output", output);
        } catch (Thrown e) {
            failedChildren++;
            throw new Thrown("States.TaskFailed", e.error);
        } finally {
            stages.removeLast();
        }
    }

    private static JsonNode catcher(JsonNode state, Thrown e) {
        if ("States.Runtime".equals(e.error)) {
            throw e; // a Catch, even on States.ALL, never takes it: the execution fails
        }
        for (JsonNode c : state.path("Catch")) {
            for (JsonNode error : c.get("ErrorEquals")) {
                if ("States.ALL".equals(error.asText()) || e.error.equals(error.asText())) {
                    return c;
                }
            }
        }
        throw e;
    }

    private static String choose(JsonNode s, JsonNode data, String execution) {
        boolean jsonata = "JSONata".equals(s.path("QueryLanguage").asText());
        for (JsonNode rule : s.get("Choices")) {
            if (jsonata ? longer(rule.get("Condition").asText(), execution) : holds(rule, data, execution)) {
                return rule.get("Next").asText();
            }
        }
        return s.get("Default").asText();
    }

    /** The one JSONata condition the template has: whether the execution's name is longer than a limit. */
    private static boolean longer(String condition, String execution) {
        Matcher m = NAME_LONGER.matcher(condition);
        if (!m.matches()) {
            throw new AssertionError("unsupported JSONata condition " + condition);
        }
        return name(execution).length() > Integer.parseInt(m.group(1));
    }

    private static String name(String execution) {
        return execution.substring(execution.lastIndexOf(':') + 1);
    }

    static boolean holds(JsonNode rule, JsonNode data) {
        return holds(rule, data, EXECUTION_ARN + "Test:exec");
    }

    private static boolean holds(JsonNode rule, JsonNode data, String execution) {
        if (rule.has("And")) {
            for (JsonNode r : rule.get("And")) {
                if (!holds(r, data, execution)) {
                    return false;
                }
            }
            return true;
        }
        if (rule.has("Or")) {
            for (JsonNode r : rule.get("Or")) {
                if (holds(r, data, execution)) {
                    return true;
                }
            }
            return false;
        }
        if (rule.has("Not")) {
            return !holds(rule.get("Not"), data, execution);
        }
        String variable = rule.get("Variable").asText();
        JsonNode value = "$$.Execution.Name".equals(variable) ? JSON.textNode(name(execution)) : at(data, variable);
        if (rule.has("IsPresent")) {
            return !value.isMissingNode() == rule.get("IsPresent").asBoolean();
        }
        if (value.isMissingNode()) {
            throw new Thrown("States.Runtime", "missing " + rule.get("Variable").asText());
        }
        if (rule.has("IsString")) {
            return value.isTextual() == rule.get("IsString").asBoolean();
        }
        if (rule.has("IsBoolean")) {
            return value.isBoolean() == rule.get("IsBoolean").asBoolean();
        }
        if (rule.has("StringEquals") && value.isTextual()) {
            return value.asText().equals(rule.get("StringEquals").asText());
        }
        if (rule.has("StringMatches") && value.isTextual()) {
            return glob(rule.get("StringMatches").asText(), value.asText());
        }
        if (rule.has("BooleanEquals") && value.isBoolean()) {
            return value.asBoolean() == rule.get("BooleanEquals").asBoolean();
        }
        if (rule.has("StringEquals") || rule.has("StringMatches") || rule.has("BooleanEquals")) {
            throw new Thrown("States.Runtime", "cannot compare " + value + " with " + rule);
        }
        throw new AssertionError("unsupported choice rule " + rule);
    }

    /** StringMatches: {@code *} matches any run of characters; the template's patterns escape nothing. */
    private static boolean glob(String pattern, String text) {
        if (pattern.contains("\\")) {
            throw new AssertionError("unsupported pattern " + pattern);
        }
        return text.matches(Arrays.stream(pattern.split("\\*", -1)).map(Pattern::quote)
                .collect(Collectors.joining(".*")));
    }

    private static JsonNode parameters(JsonNode template, JsonNode data, String execution) {
        if (!template.isObject()) {
            return template;
        }
        ObjectNode out = JSON.objectNode();
        for (Iterator<Map.Entry<String, JsonNode>> it = template.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> field = it.next();
            String key = field.getKey();
            if (key.endsWith(".$")) {
                out.set(key.substring(0, key.length() - 2), intrinsic(field.getValue().asText(), data, execution));
            } else {
                out.set(key, parameters(field.getValue(), data, execution));
            }
        }
        return out;
    }

    /**
     * A path, the execution's name or id, or the intrinsics the template uses: the run id's States.Format, a
     * States.Format of paths, a shallow States.JsonMerge of two paths, and States.JsonToString.
     */
    private static JsonNode intrinsic(String expression, JsonNode data, String execution) {
        if ("States.Format('{}-{}', $$.Execution.Name, States.UUID())".equals(expression)) {
            return JSON.textNode("execution-uuid");
        }
        if ("States.UUID()".equals(expression)) {
            return JSON.textNode("uuid");
        }
        if ("$$.Execution.Name".equals(expression)) {
            return JSON.textNode(name(execution));
        }
        if ("$$.Execution.Id".equals(expression)) {
            return JSON.textNode(execution);
        }
        String format = "States.Format('";
        if (expression.startsWith(format)) {
            int quote = expression.indexOf("',", format.length());
            String text = expression.substring(format.length(), quote);
            for (String arg : expression.substring(quote + 2, expression.length() - 1).split(",")) {
                int hole = text.indexOf("{}");
                text = text.substring(0, hole) + intrinsic(arg.strip(), data, execution).asText()
                        + text.substring(hole + 2);
            }
            return JSON.textNode(text);
        }
        String merge = "States.JsonMerge(";
        if (expression.startsWith(merge)) {
            String[] args = expression.substring(merge.length(), expression.length() - 1).split(",");
            if (args.length != 3 || !"false".equals(args[2].strip())) {
                throw new AssertionError("unsupported expression " + expression);
            }
            ObjectNode merged = ((ObjectNode) intrinsic(args[0].strip(), data, execution)).deepCopy();
            merged.setAll((ObjectNode) intrinsic(args[1].strip(), data, execution));
            return merged;
        }
        String toString = "States.JsonToString(";
        if (expression.startsWith(toString)) {
            try {
                return JSON.textNode(Support.mapper().writeValueAsString(
                        intrinsic(expression.substring(toString.length(), expression.length() - 1), data, execution)));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        if (!expression.startsWith("$")) {
            throw new AssertionError("unsupported expression " + expression);
        }
        JsonNode value = at(data, expression);
        if (value.isMissingNode()) {
            throw new Thrown("States.Runtime", "missing " + expression);
        }
        return value;
    }

    /** {@code $} or {@code $.a.b}; a missing node when absent. */
    private static JsonNode at(JsonNode data, String path) {
        if ("$".equals(path)) {
            return data;
        }
        return data.at(path.substring(1).replace('.', '/'));
    }

    private static JsonNode put(JsonNode data, String path, JsonNode value) {
        if ("$".equals(path)) {
            return value;
        }
        ObjectNode copy = data.deepCopy();
        String[] keys = path.substring(2).split("\\.");
        ObjectNode node = copy;
        for (int i = 0; i < keys.length - 1; i++) {
            node = node.has(keys[i]) ? (ObjectNode) node.get(keys[i]) : node.putObject(keys[i]);
        }
        node.set(keys[keys.length - 1], value);
        return copy;
    }
}
