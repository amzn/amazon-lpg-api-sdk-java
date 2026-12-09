/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.uat.config.Pricing;
import com.amazon.lending.uat.config.RunParameters;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The terms a run's application, credit approval and loan carry, chosen once, with where each came from: a run option,
 * uat.config, the partner's resource, or the default.
 *
 * @param values the chosen values; the repayment rate only for a product priced by one
 * @param from each chosen value's source, in words, in {@link #KEYS} order
 * @param automatedRepayments true when the partner's resource requires or has automated repayments (3PAR), else
 *     null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChosenTerms(Values values, Map<String, String> from, Boolean automatedRepayments) {

    public static final String AMOUNT = "amount";
    public static final String APR = "apr";
    public static final String REPAYMENT_RATE = "repaymentRate";
    public static final String TERM = "term";
    public static final String TERM_UNIT = "termUnit";
    public static final String PROCESSING_FEE = "processingFee";
    /** The chosen keys, in the order a report lists them. */
    public static final List<String> KEYS = List.of(AMOUNT, APR, REPAYMENT_RATE, TERM, TERM_UNIT, PROCESSING_FEE);

    /** Copies the sources, in {@link #KEYS} order; automatedRepayments is true or null. */
    public ChosenTerms {
        from = Collections.unmodifiableMap(ordered(from == null ? Map.of() : from));
        automatedRepayments = Boolean.TRUE.equals(automatedRepayments) ? Boolean.TRUE : null;
    }

    /** Terms without automated repayments. */
    public ChosenTerms(Values values, Map<String, String> from) {
        this(values, from, null);
    }

    private static Map<String, String> ordered(Map<String, String> from) {
        Map<String, String> ordered = new LinkedHashMap<>();
        KEYS.stream().filter(from::containsKey).forEach(key -> ordered.put(key, from.get(key)));
        return ordered;
    }

    /** A resource's or a run's terms; each null when not held. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Values(BigDecimal amount, BigDecimal apr, Integer term, String termUnit, BigDecimal processingFee,
            BigDecimal repaymentRate) {
        /** A term of 0 (how LPG gives none), and a rate that is not positive (a placeholder), are none. */
        public Values {
            term = term != null && term <= 0 ? null : term;
            repaymentRate = positiveRate(repaymentRate).orElse(null);
        }

        /** Values without a repayment rate. */
        public Values(BigDecimal amount, BigDecimal apr, Integer term, String termUnit, BigDecimal processingFee) {
            this(amount, apr, term, termUnit, processingFee, null);
        }

        static Values of(RunParameters p) {
            RunParameters.Terms t = p.terms();
            return new Values(t.amount(), t.apr(), t.term(), t.termUnit(), t.processingFee(),
                    p.profile().repaymentRate());
        }

        Object get(String key) {
            return switch (key) {
                case AMOUNT -> amount;
                case APR -> apr;
                case REPAYMENT_RATE -> repaymentRate;
                case TERM -> term;
                case TERM_UNIT -> termUnit;
                case PROCESSING_FEE -> processingFee;
                default -> throw new IllegalArgumentException("Not a term: " + key);
            };
        }
    }

    /**
     * What a partner's resource holds, and the offer's limits around it.
     *
     * @param source whose values they are, in words, e.g. {@code your offer}
     * @param values the values it holds
     * @param limits the offer's limits a given value must keep to; null when the resource fixes its values (an
     *     approved application, a credit approval or a loan), which a run option may then not change
     * @param automatedRepayments whether the resource requires or has automated repayments (3PAR)
     */
    public record Held(String source, Values values, Limits limits, boolean automatedRepayments) {
        /** Nothing held, and no limits: the run's own terms. */
        public static final Held NONE = new Held("", new Values(null, null, null, null, null), new Limits(null, null,
                null, null, null, null));

        /** A resource without automated repayments. */
        public Held(String source, Values values, Limits limits) {
            this(source, values, limits, false);
        }
    }

    /** A range; either end may be null. */
    public record Range(BigDecimal min, BigDecimal max) {
        static final Range NONE = new Range(null, null);

        /** The minimum, if positive, else the maximum; empty when the range has neither. */
        Optional<BigDecimal> lowest() {
            return Optional.ofNullable(min != null && min.signum() > 0 ? min : max);
        }

        Optional<String> broken(BigDecimal value) {
            boolean below = min != null && value.compareTo(min) < 0;
            boolean above = max != null && value.compareTo(max) > 0;
            if (!below && !above) {
                return Optional.empty();
            }
            return Optional.of(min == null ? "maximum " + shown(max) : max == null ? "minimum " + shown(min)
                    : shown(min) + "-" + shown(max));
        }
    }

    /** An offer's limits: its amount, APR and repayment-rate ranges, and its term. */
    public record Limits(Range amount, Range apr, Range repaymentRate, Integer term, String termUnit) {
        /** A term of 0 (how LPG gives none) is none. */
        public Limits {
            term = term != null && term <= 0 ? null : term;
        }

        /** Limits with no repayment-rate range. */
        public Limits(BigDecimal minAmount, BigDecimal maxAmount, BigDecimal minApr, BigDecimal maxApr, Integer term,
                String termUnit) {
            this(new Range(minAmount, maxAmount), new Range(minApr, maxApr), Range.NONE, term, termUnit);
        }

        /**
         * The lowest value the limits allow for {@code key}: the minimum, if positive, else the maximum; empty when
         * they give none.
         */
        Optional<?> lowest(String key) {
            return switch (key) {
                case AMOUNT -> amount.lowest();
                case APR -> apr.lowest();
                case REPAYMENT_RATE -> repaymentRate.lowest();
                case TERM -> Optional.ofNullable(term);
                case TERM_UNIT -> Optional.ofNullable(termUnit);
                default -> Optional.empty();
            };
        }

        /** The limits {@code value} breaks for {@code key}, in words; empty when it keeps to them. */
        Optional<String> broken(String key, Object value) {
            return switch (key) {
                case AMOUNT -> amount.broken((BigDecimal) value);
                case APR -> apr.broken((BigDecimal) value);
                case REPAYMENT_RATE -> repaymentRate.broken((BigDecimal) value);
                case TERM -> term == null || term.equals(value) ? Optional.empty() : Optional.of("term " + term);
                case TERM_UNIT -> termUnit == null || termUnit.equals(value) ? Optional.empty()
                        : Optional.of("termUnit " + termUnit);
                default -> Optional.empty();
            };
        }
    }

    /** How a run gives {@code key}: a repayment rate needs REPAYMENT_RATE pricing with it. */
    private static String setting(RunParameters parameters, String key) {
        return REPAYMENT_RATE.equals(key) && parameters.pricing() != Pricing.REPAYMENT_RATE
                ? RunParameters.PRICING + "=" + Pricing.REPAYMENT_RATE + " " + key : key;
    }

    /** The run's own terms: its run options, uat.config's, else the defaults. */
    public static ChosenTerms given(RunParameters parameters) {
        return new ChosenTerms(Values.of(parameters), keys(parameters.profile().repaymentRate() != null).stream()
                .collect(Collectors.toMap(key -> key, parameters::source)));
    }

    /** The keys a run chooses: the repayment rate only for a product priced by one. */
    private static List<String> keys(boolean rated) {
        return rated ? KEYS : KEYS.stream().filter(k -> !REPAYMENT_RATE.equals(k)).toList();
    }

    /**
     * Whether {@code held} is priced by a repayment rate: it holds one, or its offer gives a range for one. A run from
     * an id takes this pricing, not uat.config's.
     */
    static boolean rated(Held held) {
        return held.values().repaymentRate() != null || held.limits() != null
                && (positiveRate(held.limits().repaymentRate().min()).isPresent()
                || positiveRate(held.limits().repaymentRate().max()).isPresent());
    }

    /**
     * The first of {@code values} given: a resource's APR, else its interest (a product priced by a rate carries its
     * APR as interest), else a fallback; empty when none is.
     */
    static Optional<BigDecimal> firstOf(BigDecimal... values) {
        return Arrays.stream(values).filter(Objects::nonNull).findFirst();
    }

    /** {@code rate} when it is positive: a resource not priced by a rate gives none, or 0 or -1. */
    static Optional<BigDecimal> positiveRate(BigDecimal rate) {
        return Optional.ofNullable(rate).filter(r -> r.signum() > 0);
    }

    /**
     * Why a run of {@code parameters} on {@code held} is refused, before anything changes: a run option for a value the
     * resource fixes, or a chosen value outside the offer's limits (a run option, or a received application's
     * request), a pricing run option the resource's pricing disagrees with, or the repayments test on a loan priced by
     * a repayment rate. A repayments run on a term not in months is refused before:
     * by {@code RunParameters} for the run's own term, by {@code StartPlan} for its loan's.
     */
    public static Optional<String> refusal(RunParameters parameters, Held held) {
        boolean rated = rated(held);
        if (RunParameters.RUN_OPTION.equals(parameters.source(RunParameters.PRICING))
                && (parameters.pricing() == Pricing.REPAYMENT_RATE) != rated) {
            return Optional.of(held.source() + " is priced by " + (rated ? "a repayment rate" : "APR") + ": run it"
                    + " without pricing=");
        }
        if (RunParameters.RUN_OPTION.equals(parameters.source(REPAYMENT_RATE)) && !rated) {
            return Optional.of(held.source() + " is priced by APR: run it without repaymentRate=");
        }
        if (parameters.scope().includeRepayments() && rated) {
            return Optional.of(held.source() + " is priced by a repayment rate, which has no repayments test: run it"
                    + " without repayments");
        }
        ChosenTerms chosen = of(parameters, held);
        for (String key : keys(rated)) {
            Object own = held.values().get(key);
            if (held.limits() == null && own != null && RunParameters.RUN_OPTION.equals(parameters.source(key))) {
                return Optional.of(held.source() + " fixes " + key + " (" + shown(own) + "): run it without " + key
                        + "=");
            }
            Object value = chosen.values().get(key);
            Optional<String> broken = held.limits() == null ? Optional.empty() : held.limits().broken(key, value);
            if (broken.isPresent()) {
                String source = chosen.from().get(key);
                return Optional.of(key + " " + shown(value) + " (" + source + ") is outside your offer's "
                        + broken.get() + (RunParameters.RUN_OPTION.equals(source) ? ": give one inside it, or none"
                        : ": give " + setting(parameters, key) + "= inside it"));
            }
        }
        return Optional.empty();
    }

    /**
     * The terms a run of {@code parameters} on {@code held} uses, priced as the resource is. For each key: the run
     * option; else uat.config's, unless the resource holds the value (fixed, or a received request) or it is outside
     * the offer's limits; else the resource's, or the lowest its offer allows; else the default.
     */
    public static ChosenTerms of(RunParameters parameters, Held held) {
        Values run = Values.of(parameters);
        Map<String, Object> chosen = new LinkedHashMap<>();
        Map<String, String> from = new LinkedHashMap<>();
        // Nothing held: the run's own pricing.
        for (String key : keys(held == Held.NONE ? parameters.profile().repaymentRate() != null : rated(held))) {
            // A rate the run has none of (APR pricing) is not given, wherever uat.config's pricing said otherwise.
            String source = run.get(key) == null ? RunParameters.DEFAULT : parameters.source(key);
            Object own = held.values().get(key);
            Optional<?> resource = own != null || held.limits() == null ? Optional.ofNullable(own)
                    : held.limits().lowest(key);
            boolean yields = RunParameters.IN_UAT_CONFIG.equals(source) && (own != null || held.limits() != null
                    && held.limits().broken(key, run.get(key)).isPresent());
            boolean given = RunParameters.RUN_OPTION.equals(source) && (own == null || held.limits() != null)
                    || RunParameters.IN_UAT_CONFIG.equals(source) && !yields;
            chosen.put(key, given || resource.isEmpty() ? run.get(key) : resource.get());
            from.put(key, given || resource.isEmpty() ? source : held.source());
        }
        return new ChosenTerms(new Values((BigDecimal) chosen.get(AMOUNT), (BigDecimal) chosen.get(APR),
                (Integer) chosen.get(TERM), (String) chosen.get(TERM_UNIT), (BigDecimal) chosen.get(PROCESSING_FEE),
                (BigDecimal) chosen.get(REPAYMENT_RATE)), from, held.automatedRepayments());
    }

    /** Whether {@code state}'s terms are a 3PAR loan's: Amazon collects its repayments, not the partner. */
    static boolean automated(RunState state) {
        return state.terms() != null && Boolean.TRUE.equals(state.terms().automatedRepayments());
    }

    /** One line for a report: each value and its source, e.g. {@code amount 10000 (default)}. */
    public String line() {
        return from.keySet().stream().map(key -> key + " " + shown(values.get(key)) + " (" + from.get(key) + ")")
                .collect(Collectors.joining(" · ")) + (automatedRepayments == null ? ""
                : " · automated repayments");
    }

    /** A value as a report shows it: a decimal without trailing zeros. */
    private static String shown(Object value) {
        return value instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : String.valueOf(value);
    }
}
