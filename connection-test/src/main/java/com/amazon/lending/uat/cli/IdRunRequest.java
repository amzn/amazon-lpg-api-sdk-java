/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.steps.StartPlan;
import com.amazon.lending.uat.steps.StepPlan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What {@code ./uat.sh run [reject|abandon|repayments] <LPG id> [merchantIndex=N] [setting=value ...] [--yes]} or
 * {@code ./uat.sh run offer [merchantIndex=N] [setting=value ...]} asks: a run of the FromId state machine.
 *
 * @param id the LPG id to start from, or null for the offer stage
 * @param scenario happy, reject or abandon
 * @param repayments whether a loan's run uploads repayments instead of reporting
 * @param merchantIndex the seller, or null when not given (with an id, the seller is the partner's to know)
 * @param settings the run settings given (see {@link RunParameters#SETTINGS}), and uat.config's once added
 * @param yes whether to go ahead without asking
 */
record IdRunRequest(String id, String scenario, boolean repayments, Integer merchantIndex, Map<String, Object> settings,
        boolean yes) {
    /** The word that runs the offer stage from nothing. */
    static final String OFFER = "offer";
    static final String YES = "--yes";
    private static final String ID_PREFIX = "amzn1.lending.";
    private static final List<String> MODES = List.of(StepPlan.REJECT, StepPlan.ABANDON, "repayments");

    /** Copies the settings. */
    IdRunRequest {
        settings = Collections.unmodifiableMap(new LinkedHashMap<>(settings));
    }

    /** Whether {@code args} ask for a run from an id: {@code offer}, or an LPG id first or after a mode word. */
    static boolean asked(List<String> args) {
        return !args.isEmpty() && (OFFER.equals(args.get(0)) || args.get(0).startsWith(ID_PREFIX)
                || args.size() > 1 && MODES.contains(args.get(0)) && args.get(1).startsWith(ID_PREFIX));
    }

    /**
     * The request {@code args} make, {@link #asked} being true.
     *
     * @throws IllegalArgumentException for any other option than merchantIndex=N, a run setting and --yes, or an
     *     invalid setting, never echoing a value
     */
    static IdRunRequest parse(List<String> args) {
        return parse(args, List.of());
    }

    /** LPG's id form; the plan's Start from id names what to give instead of a type a run cannot start from. */
    private static final java.util.regex.Pattern FORM = com.amazon.lending.uat.report.RunReport.LPG_ID;

    /** As {@link #parse(List)}; a word that is one of {@code tokens} is refused without being shown. */
    static IdRunRequest parse(List<String> args, List<String> tokens) {
        List<String> rest = new ArrayList<>(args);
        String first = rest.remove(0);
        String scenario = StepPlan.HAPPY;
        boolean repayments = false;
        String id = null;
        if (MODES.contains(first)) {
            repayments = "repayments".equals(first);
            scenario = repayments ? StepPlan.HAPPY : first;
            id = rest.remove(0);
        } else if (!OFFER.equals(first)) {
            id = first;
        }
        // Only an id a run can start from (or say what to give instead of) is shown or sent: any other type, such as a
        // merchant token in LPG's form, could be a secret, and with no secret file the tokens are not known here.
        if (id != null && (!FORM.matcher(id).matches() || tokens.contains(id) || !StartPlan.namesIdType(id))) {
            throw new IllegalArgumentException("That is not an LPG id (not shown): a run starts from an offer,"
                    + " application, credit approval or loan id");
        }
        boolean yes = rest.remove(YES);
        Integer merchantIndex = null;
        List<String> given = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (String option : rest) {
            String key = option.substring(0, Math.max(option.indexOf('='), 0));
            boolean seller = option.matches("merchantIndex=\\d{1,3}");
            if (RunParameters.HOOKS.contains(key)) {
                throw new IllegalArgumentException(key + " is for tests, not a run from an id");
            }
            if (!seller && !RunParameters.SETTINGS.contains(key)) {
                throw new IllegalArgumentException("A run from an id takes only merchantIndex=N and --yes, and the run"
                        + " settings (" + String.join(", ", RunParameters.SETTINGS) + ") as key=value: ./uat.sh run"
                        + " [reject|abandon|repayments] <LPG id> [merchantIndex=N] [key=value ...] [--yes], or"
                        + " ./uat.sh run offer [merchantIndex=N] [key=value ...]");
            }
            if (!keys.add(key)) {
                throw new IllegalArgumentException("Give " + key + " once");
            }
            if (seller) {
                merchantIndex = Integer.valueOf(option.substring(key.length() + 1));
            } else {
                given.add(option);
            }
        }
        if (id == null && merchantIndex == null) {
            merchantIndex = 0; // the offer stage makes an offer for a seller: the first, as every test
        }
        return new IdRunRequest(id, scenario, repayments, merchantIndex, RunInput.parse(given), yes).checked();
    }

    /** This request with uat.config's run settings, which its own win over; checked before any AWS call. */
    IdRunRequest withSettings(Map<String, String> uatConfig) {
        RunParameters.checkSettings(uatConfig); // a bad one blocks this run too, even one the loan decides
        Map<String, String> config = new LinkedHashMap<>(uatConfig);
        if (repayments) {
            config.keySet().removeAll(RunParameters.LOAN_DECIDES); // the loan's own values decide (StartPlan)
        }
        return new IdRunRequest(id, scenario, repayments, merchantIndex, RunParameters.withUatConfig(settings,
                config), yes).checked();
    }

    /** This request, once its settings pass the run's own checks: with its scenario and repayments. */
    private IdRunRequest checked() {
        Map<String, Object> run = new LinkedHashMap<>(settings);
        run.put(StepPlan.SCENARIO_OPTION, scenario);
        run.put(StepPlan.REPAYMENTS_OPTION, repayments);
        RunParameters.from(run);
        return this;
    }

    /** The FromId execution's input; {@code plan}: stop after reading the id. */
    Map<String, Object> input(boolean plan) {
        Map<String, Object> input = new LinkedHashMap<>();
        Optional.ofNullable(id).ifPresent(i -> input.put("id", i));
        if (!StepPlan.HAPPY.equals(scenario)) {
            input.put(StepPlan.SCENARIO_OPTION, scenario);
        }
        if (repayments) {
            input.put("repayments", true);
        }
        Optional.ofNullable(merchantIndex).ifPresent(i -> input.put("merchantIndex", i));
        input.putAll(settings);
        if (plan) {
            input.put("planOnly", true);
        }
        return input;
    }
}
