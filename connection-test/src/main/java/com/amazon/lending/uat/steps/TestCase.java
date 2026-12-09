/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The tests {@code ./uat.sh run <test>} runs: each starts its state machine, {@code ConnectionTest-<stack>-<machine>},
 * with the run options it sets.
 */
public enum TestCase {
    HAPPY("happy", "Happy", Map.of(), "offer, application, credit approval, loan, reporting, cleanup"),
    ACCOUNT_LOCK("account-lock", "AccountLock", Map.of(StepPlan.ACCOUNT_LOCK_OPTION, true),
            "offer, application approved with an account lock, lock confirmed, cleanup (no credit approval or loan)",
            StepPlan.CONFIRM_ACCOUNT_LOCK),
    ACCOUNT_LOCK_FULL("account-lock-full", "Happy", Map.of(StepPlan.ACCOUNT_LOCK_OPTION, true),
            "happy with the account lock (accountLockRequired=true)"),
    REPAYMENTS("repayments", "Happy", Map.of(StepPlan.REPAYMENTS_OPTION, true),
            "happy with the repayment schedule steps (includeRepayments=true)"),
    REJECT("reject", "Reject", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.REJECT),
            "offer, application rejected by you, cleanup"),
    ABANDON("abandon", "Abandon", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.ABANDON),
            "offer, application withdrawn by the seller, cleanup"),
    ALL("all", "All", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.ALL),
            "happy, reject and abandon in turn on one seller");

    /**
     * The state machine the cleanup command starts, named after the one step it runs; its reports name the test
     * {@link #CLEANUP_ONLY_NAME}.
     */
    public static final String CLEANUP_ONLY = StepPlan.CLEANUP_ONLY;
    /** The report's test name for a cleanup execution. */
    public static final String CLEANUP_ONLY_NAME = "cleanup-only";
    /** The state machine that runs one stage from an LPG id; not a test: the CLI's {@code run <id>} starts it. */
    public static final String FROM_ID = "FromId";
    /** The report's test name for a run from an id, and the start of its run names. */
    public static final String FROM_ID_NAME = "from-id";
    public static final String FROM_ID_TAG = "id";
    /** Every test state machine's suffix, the cleanup one last. */
    public static final List<String> MACHINES = List.of("Happy", "AccountLock", "Reject", "Abandon", "All",
            CLEANUP_ONLY);
    /** Each test machine's word, which its stages' run names carry; the cleanup command's run names start with it. */
    private static final Map<String, String> TAGS = Map.of("Happy", "happy", "AccountLock", "account-lock",
            "Reject", "reject", "Abandon", "abandon", "All", "all", CLEANUP_ONLY, "cleanup");
    /** Each test machine's {@code Test settings}, which it lays over its input (the settings win); CleanupOnly none. */
    private static final Map<String, Map<String, Object>> SETTINGS = Map.of(
            "Happy", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.HAPPY),
            "AccountLock", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.HAPPY, StepPlan.ACCOUNT_LOCK_OPTION, true),
            "Reject", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.REJECT),
            "Abandon", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.ABANDON),
            "All", Map.of(StepPlan.SCENARIO_OPTION, StepPlan.ALL), CLEANUP_ONLY, Map.of());

    private final String testName;
    private final String machine;
    private final Map<String, Object> options;
    private final String description;
    /** The step the test ends with before its cleanup, or null when it runs its whole plan. */
    private final String lastStep;

    TestCase(String testName, String machine, Map<String, Object> options, String description) {
        this(testName, machine, options, description, null);
    }

    TestCase(String testName, String machine, Map<String, Object> options, String description, String lastStep) {
        this.testName = testName;
        this.machine = machine;
        this.options = options;
        this.description = description;
        this.lastStep = lastStep;
    }

    /** The name {@code ./uat.sh run} takes, e.g. {@code account-lock}. */
    public String testName() {
        return testName;
    }

    /** The state machine suffix, e.g. {@code AccountLock} for {@code ConnectionTest-<stack>-AccountLock}. */
    public String machine() {
        return machine;
    }

    /** The run options this test sets. */
    public Map<String, Object> options() {
        return options;
    }

    /** What the test runs, in a few words. */
    public String description() {
        return description;
    }

    /** The scenario option the test's state machine runs with. */
    public String scenario() {
        return String.valueOf(options.getOrDefault(StepPlan.SCENARIO_OPTION, StepPlan.HAPPY));
    }

    /** The word of test machine {@code machine}, e.g. {@code account-lock} for {@code AccountLock}. */
    public static String tagOf(String machine) {
        return Objects.requireNonNull(TAGS.get(machine), machine);
    }

    /** The settings test machine {@code machine} lays over its input; none for a machine that is not a test's. */
    public static Map<String, Object> settingsOf(String machine) {
        return SETTINGS.getOrDefault(machine, Map.of());
    }

    /**
     * The input a run of machine {@code machine} given {@code input} ran with: the machine's settings over it. The
     * happy scenario, the default, is added only over another one.
     */
    public static Map<String, Object> ranWith(String machine, Map<String, Object> input) {
        Map<String, Object> ran = new LinkedHashMap<>(input);
        settingsOf(machine).forEach((key, value) -> {
            if (!StepPlan.SCENARIO_OPTION.equals(key) || !StepPlan.HAPPY.equals(value) || input.containsKey(key)) {
                ran.put(key, value);
            }
        });
        return ran;
    }

    /** The test called {@code name}, if any. */
    public static Optional<TestCase> named(String name) {
        return Arrays.stream(values()).filter(t -> t.testName.equals(name)).findFirst();
    }

    /** Every test's name, in order. */
    public static List<String> names() {
        return Arrays.stream(values()).map(TestCase::testName).toList();
    }

    /** The test the old option form runs: {@code scenario} picks the machine; the other options stay as given. */
    public static TestCase forScenario(String scenario) {
        return switch (Objects.requireNonNullElse(scenario, StepPlan.HAPPY)) {
            case StepPlan.REJECT -> REJECT;
            case StepPlan.ABANDON -> ABANDON;
            case StepPlan.ALL -> ALL;
            default -> HAPPY;
        };
    }

    /**
     * The test an execution of state machine {@code machine} with {@code input} ran, as a report names it: the
     * machine's test, a cleanup's {@link #CLEANUP_ONLY_NAME}, empty for a machine that is not a test's. The Happy
     * machine runs three tests: the input's options say which (the lock alone: account-lock-full, repayments alone:
     * repayments, neither: happy), and when it holds both, the run's name does, as the CLI names a run after its test
     * ({@code <test>-<time>}); else happy.
     */
    public static Optional<String> nameOf(String machine, String runName, Map<String, ?> input) {
        if (CLEANUP_ONLY.equals(machine)) {
            return Optional.of(CLEANUP_ONLY_NAME);
        }
        if (FROM_ID.equals(machine)) {
            return Optional.of(FROM_ID_NAME);
        }
        List<TestCase> on = Arrays.stream(values()).filter(t -> t.machine.equals(machine)).toList();
        if (on.size() < 2) {
            return on.stream().findFirst().map(TestCase::testName);
        }
        List<TestCase> fit = on.stream().filter(t -> !t.options.isEmpty()
                && t.options.keySet().stream().allMatch(key -> flag(input, key))).toList();
        return Optional.of(fit.stream()
                .filter(t -> runName != null && runName.matches(Pattern.quote(t.testName) + "-\\d.*")).findFirst()
                .orElse(fit.size() == 1 ? fit.get(0) : HAPPY).testName);
    }

    /** The scenario a report plans for test {@code name}, if it is a test's. */
    public static Optional<String> scenarioOf(String name) {
        return named(name).map(TestCase::scenario);
    }

    /**
     * The execution input: the test's options, then the given ones; one it sets otherwise fails (one it never reaches
     * is refused by {@code RunParameters.refusedBy}, from {@link #reachable}).
     */
    public Map<String, Object> input(Map<String, Object> given) {
        Map<String, Object> input = new LinkedHashMap<>(options);
        given.forEach((key, value) -> {
            // Every test's machine sets its scenario, so a test without a scenario option still refuses another one.
            Object set = StepPlan.SCENARIO_OPTION.equals(key) ? scenario() : options.get(key);
            if (set != null && !String.valueOf(set).equals(String.valueOf(value))) {
                throw new IllegalArgumentException("Invalid run option: " + key + " (the " + testName
                        + " test sets it to " + set + ")");
            }
            input.put(key, value);
        });
        return input;
    }

    /** The steps a run of this test can reach, before cleanup: all of {@code planned}, or up to its last step. */
    public List<String> reachable(List<String> planned) {
        int last = lastStep == null ? -1 : planned.indexOf(lastStep);
        return last >= 0 ? planned.subList(0, last + 1) : planned;
    }

    private static boolean flag(Map<String, ?> input, String key) {
        return "true".equals(String.valueOf(input.get(key)));
    }

}
