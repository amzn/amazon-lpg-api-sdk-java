/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StepPlan;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** The run options, read from the execution input with a default for each; any unknown key is rejected. */
public record RunParameters(Terms terms, Profile profile, Approval approval, int merchantIndex, Scope scope,
        Hooks hooks) {

    /** Where a run setting's value came from: given as a run option, set in uat.config, or the default. */
    public static final String RUN_OPTION = "run option";
    public static final String IN_UAT_CONFIG = "uat.config";
    public static final String DEFAULT = "default";

    public static final String PRICING = "pricing";
    private static final String AMOUNT = "amount";
    private static final String APR = "apr";
    private static final String REPAYMENT_RATE = "repaymentRate";
    /** The repayment rate a product priced by one is offered at when none is given. */
    private static final BigDecimal DEFAULT_REPAYMENT_RATE = new BigDecimal("0.1");
    private static final String TERM = "term";
    public static final String TERM_UNIT = "termUnit";
    private static final String PROCESSING_FEE = "processingFee";
    private static final String OFFER_EXPIRY_DAYS = "offerExpiryDays";
    private static final String ACCOUNT_LOCK_REQUIRED = StepPlan.ACCOUNT_LOCK_OPTION;
    private static final String ACCOUNT_CHANGE_REQUIRED = "accountChangeRequired";
    private static final String MERCHANT_INDEX = "merchantIndex";
    private static final String SKIP_PREFLIGHT = "skipPreflight";
    private static final String SKIP_REPORTING = "skipReporting";
    private static final String INCLUDE_REPAYMENTS = StepPlan.REPAYMENTS_OPTION;
    private static final String SCENARIO = StepPlan.SCENARIO_OPTION;
    private static final String FAIL_AFTER_STEP = "failAfterStep";
    private static final String LOSE_ANSWER_AFTER_STEP = "loseAnswerAfterStep";
    private static final String REPORT_LOAN_DATA = "ReportLoanData";
    /** The input key that holds the uat.config run settings; a run option of the same name wins over each. */
    public static final String UAT_CONFIG = "uatConfig";
    /** The run settings uat.config may hold: the product's pricing and terms. */
    public static final List<String> SETTINGS = List.of(PRICING, AMOUNT, APR, REPAYMENT_RATE, TERM, TERM_UNIT,
            PROCESSING_FEE);
    /** The uat.config settings a loan decides for itself on its repayments run: its pricing and term unit. */
    public static final List<String> LOAN_DECIDES = List.of(PRICING, REPAYMENT_RATE, TERM_UNIT);
    /** The run options: the override keys {@link #from} reads. */
    public static final List<String> OPTIONS = List.of(PRICING, AMOUNT, APR, REPAYMENT_RATE, TERM, TERM_UNIT,
            PROCESSING_FEE, OFFER_EXPIRY_DAYS, ACCOUNT_LOCK_REQUIRED, ACCOUNT_CHANGE_REQUIRED, MERCHANT_INDEX,
            SKIP_PREFLIGHT, SKIP_REPORTING, INCLUDE_REPAYMENTS, SCENARIO, FAIL_AFTER_STEP, LOSE_ANSWER_AFTER_STEP);
    private static final List<String> TERM_UNITS = List.of("DAY", "WEEK", "MONTH");
    private static final String INVALID = "Invalid run option: ";
    private static final String POSITIVE = "must be > 0";
    private static final String NOT_NEGATIVE = "must be >= 0";
    /** The test hooks: a test takes them, a run from an id does not. */
    public static final List<String> HOOKS = List.of(FAIL_AFTER_STEP, LOSE_ANSWER_AFTER_STEP);
    /** The most days a run may give its offer before it expires. */
    public static final int MAX_OFFER_EXPIRY_DAYS = 30;
    private static final int MAX_ECHOED_KEY = 40;

    /** What the run's offer, application, credit approval and loan carry. */
    public record Terms(BigDecimal amount, BigDecimal apr, int term, String termUnit, BigDecimal processingFee,
            int offerExpiryDays) {
    }

    /**
     * The product's pricing, and where each run setting came from.
     *
     * @param repaymentRate the rate a product priced by one is offered at; null for an APR-priced product
     * @param from each of {@link #SETTINGS} given, as {@link #RUN_OPTION} or {@link #IN_UAT_CONFIG}
     */
    public record Profile(Pricing pricing, BigDecimal repaymentRate, Map<String, String> from) {
        /** Copies the sources. */
        public Profile {
            from = Map.copyOf(from);
        }
    }

    /** The run's approveApplication flags. */
    public record Approval(boolean accountLockRequired, boolean accountChangeRequired) {
    }

    /** Which optional steps run. */
    public record Scope(boolean skipPreflight, boolean skipReporting, boolean includeRepayments, String scenario) {
    }

    /** Test-only failures on demand, so a failure and its cleanup can be exercised. */
    public record Hooks(Optional<String> failAfterStep, Optional<String> loseAnswerAfterStep) {
    }

    /** Run parameters with every option at its default. */
    public static RunParameters defaults() {
        return from(Map.of());
    }

    /**
     * The defaults overridden by {@code input}: its run options, over the uat.config run settings in its
     * {@link #UAT_CONFIG} object; a blank run setting is not given. An unknown or invalid option or setting is
     * rejected.
     */
    public static RunParameters from(Map<String, ?> input) {
        Map<String, Object> config = uatConfig(input.get(UAT_CONFIG));
        Map<String, Object> overrides = new LinkedHashMap<>(config);
        Map<String, String> from = new LinkedHashMap<>();
        config.keySet().stream().filter(key -> text(config, key).isPresent()).forEach(key -> from.put(key,
                IN_UAT_CONFIG));
        input.forEach((key, value) -> {
            if (!UAT_CONFIG.equals(key) && !(SETTINGS.contains(key) && text(input, key).isEmpty())) {
                overrides.put(key, value);
            }
        });
        SETTINGS.stream().filter(key -> text(input, key).isPresent()).forEach(key -> from.put(key, RUN_OPTION));
        checkKeys(overrides.keySet());
        Source given = new Source(overrides, INVALID);
        Terms terms = terms(given);
        Pricing pricing = pricing(given);
        BigDecimal repaymentRate = repaymentRate(given, pricing, from).orElse(null);
        Scope scope = new Scope(bool(overrides, SKIP_PREFLIGHT), bool(overrides, SKIP_REPORTING),
                bool(overrides, INCLUDE_REPAYMENTS), scenario(overrides));
        if (scope.includeRepayments() && repaymentRate != null) {
            throw new IllegalArgumentException(INVALID + INCLUDE_REPAYMENTS + " (pricing REPAYMENT_RATE has no"
                    + " repayment schedule in this test" + (RUN_OPTION.equals(from.get(PRICING)) ? ""
                    : "; uat.config sets pricing REPAYMENT_RATE") + ")");
        }
        if (scope.includeRepayments() && !"MONTH".equals(terms.termUnit())) {
            throw new IllegalArgumentException(INVALID + INCLUDE_REPAYMENTS + " (needs termUnit MONTH:"
                    + " installments are monthly" + (text(input, TERM_UNIT).isEmpty()
                    ? "; uat.config sets termUnit " + terms.termUnit() : "") + ")");
        }
        Approval approval = new Approval(bool(overrides, ACCOUNT_LOCK_REQUIRED),
                bool(overrides, ACCOUNT_CHANGE_REQUIRED));
        // Reject and abandon end before the approval, so approval flags and repayments cannot apply to them.
        if (!StepPlan.scenarioOrder(scope.scenario()).contains(StepPlan.HAPPY)) {
            Map<String, Boolean> happyOnly = new LinkedHashMap<>();
            happyOnly.put(ACCOUNT_LOCK_REQUIRED, approval.accountLockRequired());
            happyOnly.put(ACCOUNT_CHANGE_REQUIRED, approval.accountChangeRequired());
            happyOnly.put(INCLUDE_REPAYMENTS, scope.includeRepayments());
            happyOnly.entrySet().stream().filter(Map.Entry::getValue).findFirst().ifPresent(option -> {
                throw new IllegalArgumentException(INVALID + option.getKey() + " (scenario "
                        + scope.scenario() + " never reaches it)");
            });
        }
        RunParameters checked = new RunParameters(terms, new Profile(pricing, repaymentRate, from), approval,
                given.param(MERCHANT_INDEX, 0, Integer::valueOf, v -> v >= 0, NOT_NEGATIVE), scope,
                new Hooks(oneOf(overrides, FAIL_AFTER_STEP, StepPlan.stepNames()),
                        oneOf(overrides, LOSE_ANSWER_AFTER_STEP, new TreeSet<>(RunState.ID_BY_STEP.keySet()))));
        checked.hookSkippedOn(approval.accountLockRequired()).ifPresent(step -> {
            String option = checked.hooks().failAfterStep().filter(step::equals).isPresent() ? FAIL_AFTER_STEP
                    : LOSE_ANSWER_AFTER_STEP;
            throw new IllegalArgumentException(skipped(option, step, ""));
        });
        return checked;
    }

    /**
     * The uat.config run settings {@code given} holds, each checked by its run option's rule and refused in
     * uat.config's words; none when it is absent.
     */
    private static Map<String, Object> uatConfig(Object given) {
        if (given == null) {
            return Map.of();
        }
        if (!(given instanceof Map<?, ?> settings)) {
            throw new IllegalArgumentException(INVALID + UAT_CONFIG
                    + " (the uat.config run settings, as an object)");
        }
        Map<String, Object> values = new LinkedHashMap<>();
        settings.forEach((key, value) -> values.put(String.valueOf(key), value));
        values.keySet().stream().filter(key -> !SETTINGS.contains(key)).sorted().findFirst().ifPresent(key -> {
            throw new IllegalArgumentException("Unknown uat.config setting: " + shown(key, "[A-Za-z]")
                    + " (run settings: " + String.join(", ", SETTINGS) + ")");
        });
        Source source = new Source(values, "Invalid uat.config setting: ");
        terms(source);
        pricing(source);
        rate(source);
        return values;
    }

    private static Terms terms(Source given) {
        String termUnit = given.text(TERM_UNIT).map(unit -> unit.toUpperCase(Locale.ROOT)).orElse("MONTH");
        if (!TERM_UNITS.contains(termUnit)) {
            throw given.invalid(TERM_UNIT, "DAY, WEEK or MONTH");
        }
        return new Terms(
                given.param(AMOUNT, new BigDecimal("10000"), BigDecimal::new, v -> v.signum() > 0, POSITIVE),
                given.param(APR, new BigDecimal("0.12"), BigDecimal::new,
                        v -> v.signum() > 0 && v.compareTo(BigDecimal.ONE) < 0, "a fraction, e.g. 0.12 for 12%"),
                given.param(TERM, 12, Integer::valueOf, v -> v > 0, POSITIVE),
                termUnit,
                given.param(PROCESSING_FEE, BigDecimal.ZERO, BigDecimal::new, v -> v.signum() >= 0, NOT_NEGATIVE),
                given.param(OFFER_EXPIRY_DAYS, 7, Integer::valueOf, v -> v > 0 && v <= MAX_OFFER_EXPIRY_DAYS,
                        "1-" + MAX_OFFER_EXPIRY_DAYS + ": the days until the offer expires"));
    }

    /** The pricing, APR when not given; an unknown one is refused. */
    private static Pricing pricing(Source given) {
        String name = given.text(PRICING).map(t -> t.toUpperCase(Locale.ROOT)).orElse(Pricing.APR.name());
        return Arrays.stream(Pricing.values()).filter(p -> p.name().equals(name)).findFirst()
                .orElseThrow(() -> given.invalid(PRICING, "APR or REPAYMENT_RATE"));
    }

    /**
     * The repayment rate a product priced by one is offered at, else none. Given with APR pricing, it is refused,
     * unless it is uat.config's and a run option chose APR, which it then gives way to.
     */
    private static Optional<BigDecimal> repaymentRate(Source given, Pricing pricing, Map<String, String> from) {
        BigDecimal rate = rate(given);
        if (pricing == Pricing.REPAYMENT_RATE) {
            return Optional.of(rate);
        }
        String source = from.get(REPAYMENT_RATE);
        if (RUN_OPTION.equals(source) || IN_UAT_CONFIG.equals(source) && !RUN_OPTION.equals(from.get(PRICING))) {
            throw new IllegalArgumentException((IN_UAT_CONFIG.equals(source) ? "Invalid uat.config setting: "
                    : INVALID) + REPAYMENT_RATE + " (only with pricing=REPAYMENT_RATE)");
        }
        return Optional.empty();
    }

    private static BigDecimal rate(Source given) {
        return given.param(REPAYMENT_RATE, DEFAULT_REPAYMENT_RATE, BigDecimal::new,
                v -> v.signum() > 0 && v.compareTo(BigDecimal.ONE) < 0, "a fraction, e.g. 0.1 for 10%");
    }

    /**
     * {@code input} with uat.config's run {@code settings}, when it sets any.
     *
     * @throws IllegalArgumentException when {@code input} gives uatConfig itself: it comes from uat.config only
     */
    public static Map<String, Object> withUatConfig(Map<String, Object> input, Map<String, String> settings) {
        if (input.containsKey(UAT_CONFIG)) {
            throw new IllegalArgumentException(INVALID + UAT_CONFIG + " (it comes from uat.config: give the"
                    + " settings themselves, e.g. amount=5000)");
        }
        if (settings.isEmpty()) {
            return input;
        }
        Map<String, Object> with = new LinkedHashMap<>(input);
        with.put(UAT_CONFIG, settings);
        return with;
    }

    /** Checks uat.config's run {@code settings} as a run would, naming the uat.config key it refuses. */
    public static void checkSettings(Map<String, String> settings) {
        from(Map.of(UAT_CONFIG, settings));
    }

    public Pricing pricing() {
        return profile.pricing();
    }

    /** Where run setting {@code key} came from: {@link #RUN_OPTION}, {@link #IN_UAT_CONFIG} or {@link #DEFAULT}. */
    public String source(String key) {
        return profile.from().getOrDefault(key, DEFAULT);
    }

    /** The steps this run plans before cleanup, with the lock if the run asks for it. */
    public List<String> plan() {
        return StepPlan.linear(scope.scenario(), approval.accountLockRequired(), scope.includeRepayments());
    }

    /** The first hook step a run on the {@code accountLocked} branch never reaches, if any. */
    public Optional<String> hookSkippedOn(boolean accountLocked) {
        List<String> runs = StepPlan.linear(scope.scenario(), accountLocked, scope.includeRepayments());
        return Stream.of(hooks.failAfterStep(), hooks.loseAnswerAfterStep()).flatMap(Optional::stream)
                .filter(step -> scope.skipPreflight() && StepPlan.PREFLIGHT.equals(step)
                        || scope.skipReporting() && REPORT_LOAN_DATA.equals(step) || !runs.contains(step))
                .findFirst();
    }

    /**
     * Why test {@code test}, which reaches only {@code reachable} of this run's {@link #plan}, refuses this run, as
     * {@link #from} refuses a hook on a step the whole plan skips and in the same words: a hook on a step it does not
     * reach, or an option whose planned steps it reaches none of (includeRepayments: the repayment steps;
     * skipReporting: ReportLoanData).
     */
    public Optional<String> refusedBy(String test, List<String> reachable) {
        List<String> plan = plan();
        Map<String, List<String>> acts = new LinkedHashMap<>();
        hooks.failAfterStep().ifPresent(step -> acts.put(FAIL_AFTER_STEP, List.of(step)));
        hooks.loseAnswerAfterStep().ifPresent(step -> acts.put(LOSE_ANSWER_AFTER_STEP, List.of(step)));
        if (scope.includeRepayments()) {
            acts.put(INCLUDE_REPAYMENTS, StepPlan.REPAYMENTS);
        }
        if (scope.skipReporting()) {
            acts.put(SKIP_REPORTING, List.of(REPORT_LOAN_DATA));
        }
        return acts.entrySet().stream().filter(act -> act.getValue().stream().anyMatch(plan::contains)
                        && act.getValue().stream().noneMatch(reachable::contains)).findFirst()
                .map(act -> skipped(act.getKey(), act.getValue().stream().filter(plan::contains).findFirst()
                        .orElseThrow(), " by the " + test + " test"));
    }

    /** The refusal of {@code option}, which acts on {@code step}, a step the run skips ({@code by}: what does). */
    private static String skipped(String option, String step, String by) {
        return INVALID + option + " (" + step + " is skipped" + by + ")";
    }

    /**
     * {@code word} when it is short and plain, a lower-case letter then at most 39 characters of {@code rest} (a
     * regex character class), else "(not shown)": an error echoes a mistyped word, never a value or a token.
     */
    public static String shown(String word, String rest) {
        return word.matches("[a-z]" + rest + "{0," + (MAX_ECHOED_KEY - 1) + "}") ? word : "(not shown)";
    }

    private static void checkKeys(Collection<String> keys) {
        keys.stream().filter(key -> !OPTIONS.contains(key)).sorted().findFirst().ifPresent(key -> {
            throw new IllegalArgumentException(unknownOption(key));
        });
    }

    private static String unknownOption(String key) {
        // Only a short camelCase key is echoed, so the error never shows a value.
        return "Unknown run option: " + shown(key, "[A-Za-z]") + " (run options: " + String.join(", ", OPTIONS) + ")";
    }

    private static Optional<String> text(Map<String, ?> values, String option) {
        return Optional.ofNullable(values.get(option)).map(Object::toString).map(String::strip)
                .filter(value -> !value.isEmpty());
    }

    /** Values to read options from, and the words that start the refusal of an invalid one. */
    private record Source(Map<String, ?> values, String refusal) {
        Optional<String> text(String option) {
            return RunParameters.text(values, option);
        }

        <T> T param(String option, T fallback, Function<String, T> parser, Predicate<T> valid, String rule) {
            T value;
            try {
                value = text(option).map(parser).orElse(fallback);
            } catch (NumberFormatException e) {
                throw invalid(option, "a number");
            }
            if (!valid.test(value)) {
                throw invalid(option, rule);
            }
            return value;
        }

        IllegalArgumentException invalid(String option, String rule) {
            return new IllegalArgumentException(refusal + option + " (" + rule + ")");
        }
    }

    private static Optional<String> oneOf(Map<String, ?> values, String option, Collection<String> allowed) {
        Optional<String> value = text(values, option);
        if (value.isPresent() && !allowed.contains(value.get())) {
            throw new IllegalArgumentException(INVALID + option + " (one of "
                    + String.join(", ", allowed) + ")");
        }
        return value;
    }

    /** The scenario, untrimmed: StepPlan compares it exactly. */
    private static String scenario(Map<String, ?> values) {
        String scenario = values.containsKey(SCENARIO) ? String.valueOf(values.get(SCENARIO)) : StepPlan.HAPPY;
        if (!StepPlan.isScenario(scenario)) {
            throw new IllegalArgumentException(INVALID + SCENARIO + " ("
                    + String.join(", ", StepPlan.ALL_SCENARIOS) + " or " + StepPlan.ALL + ")");
        }
        return scenario;
    }

    private static boolean bool(Map<String, ?> values, String option) {
        if (!values.containsKey(option)) {
            return false;
        }
        String value = String.valueOf(values.get(option));
        if (!"true".equals(value) && !"false".equals(value)) {
            throw new IllegalArgumentException(INVALID + option + " (true or false)");
        }
        return "true".equals(value);
    }
}
