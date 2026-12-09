/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.steps.StepPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class RunParametersTest {
    private static final String OPTIONS = "(run options: pricing, amount, apr, repaymentRate, term, termUnit,"
            + " processingFee, offerExpiryDays, accountLockRequired, accountChangeRequired, merchantIndex,"
            + " skipPreflight, skipReporting, includeRepayments, scenario, failAfterStep, loseAnswerAfterStep)";

    @Test
    void defaults() {
        assertFalse(RunParameters.defaults().scope().skipPreflight());
        assertEquals(Pricing.APR, RunParameters.defaults().pricing());
    }

    @Test
    void eachPricingIsTakenAndOnlyRepaymentRatePricingHasARate() {
        assertEquals(Pricing.APR, RunParameters.from(Map.of("pricing", "apr")).pricing(), "any case, as termUnit");
        assertNull(RunParameters.defaults().profile().repaymentRate(), "an APR product has no rate");
        RunParameters mca = RunParameters.from(Map.of("pricing", "REPAYMENT_RATE"));
        assertEquals(Pricing.REPAYMENT_RATE, mca.pricing());
        assertEquals(new BigDecimal("0.1"), mca.profile().repaymentRate(), "the stated default");
        assertEquals(new BigDecimal("0.05"), RunParameters.from(Map.of("pricing", "REPAYMENT_RATE",
                "uatConfig", Map.of("repaymentRate", "0.05"))).profile().repaymentRate());
        assertEquals(RunParameters.IN_UAT_CONFIG, RunParameters.from(Map.of("pricing", "REPAYMENT_RATE",
                "uatConfig", Map.of("repaymentRate", "0.05"))).source("repaymentRate"));
        assertEquals("Invalid run option: repaymentRate (a fraction, e.g. 0.1 for 10%)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("pricing", "REPAYMENT_RATE",
                        "repaymentRate", "1.5"))).getMessage());
        assertNull(RunParameters.from(Map.of("pricing", "APR", "uatConfig", Map.of("pricing", "REPAYMENT_RATE",
                "repaymentRate", "0.1"))).profile().repaymentRate(), "a run option's APR sets uat.config's rate"
                + " aside");
        assertEquals("Invalid run option: includeRepayments (pricing REPAYMENT_RATE has no repayment schedule in this"
                + " test)", assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of(
                "pricing", "REPAYMENT_RATE", "includeRepayments", true))).getMessage());
        assertEquals("Invalid run option: includeRepayments (pricing REPAYMENT_RATE has no repayment schedule in this"
                + " test; uat.config sets pricing REPAYMENT_RATE)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of("uatConfig", Map.of("pricing", "REPAYMENT_RATE"),
                        "includeRepayments", true))).getMessage());
        assertEquals("Invalid uat.config setting: repaymentRate (only with pricing=REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("uatConfig", Map.of("repaymentRate",
                        "0.1")))).getMessage());
        assertEquals("Invalid run option: repaymentRate (only with pricing=REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("repaymentRate", "0.1")))
                .getMessage());
        assertEquals("Invalid run option: pricing (APR or REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("pricing", "TERM_LOAN")))
                .getMessage());
    }

    @Test
    void uatConfigsRepaymentRatePricingIsTakenAndCheckedAsARunWould() {
        RunParameters.checkSettings(Map.of("pricing", "REPAYMENT_RATE", "repaymentRate", "0.05"));
        assertEquals("Invalid uat.config setting: repaymentRate (only with pricing=REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.checkSettings(Map.of("pricing", "APR",
                        "repaymentRate", "0.05"))).getMessage(), "the two settings together");
    }

    @Test
    void uatConfigsSettingsApplyAndARunOptionWinsOverEach() {
        RunParameters run = RunParameters.from(Map.of("amount", 5000, "uatConfig", Map.of("amount", "7000", "apr",
                "0.09", "termUnit", "week", "pricing", "apr")));

        assertEquals(0, new BigDecimal("5000").compareTo(run.terms().amount()), "the run option wins");
        assertEquals(new BigDecimal("0.09"), run.terms().apr());
        assertEquals("WEEK", run.terms().termUnit());
        assertEquals(Pricing.APR, run.pricing());
        Map<String, Object> none = new HashMap<>();
        none.put("uatConfig", null);
        assertEquals(RunParameters.defaults(), RunParameters.from(none), "a null uatConfig is none");
    }

    /** A run setting given blank, as the FromId machine gives each one not set, leaves uat.config's in place. */
    @Test
    void aBlankRunSettingIsNotGivenAndLeavesUatConfigsValue() {
        Map<String, Object> blanks = new HashMap<>(Map.of("amount", "", "apr", " ", "uatConfig", Map.of("apr",
                "0.09")));
        blanks.put("term", null);

        RunParameters run = RunParameters.from(blanks);

        assertEquals(new BigDecimal("0.09"), run.terms().apr());
        assertEquals(0, new BigDecimal("10000").compareTo(run.terms().amount()));
        assertEquals(12, run.terms().term());
    }

    @Test
    void repaymentsOnANonMonthlyTermNameUatConfigWhenItSetTheUnit() {
        assertEquals("Invalid run option: includeRepayments (needs termUnit MONTH: installments are monthly; uat.config"
                + " sets termUnit WEEK)", assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of(
                "includeRepayments", true, "uatConfig", Map.of("termUnit", "week")))).getMessage());
        assertEquals("Invalid run option: includeRepayments (needs termUnit MONTH: installments are monthly)",
                assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of("includeRepayments",
                        true, "termUnit", "DAY", "uatConfig", Map.of("termUnit", "WEEK")))).getMessage());
    }

    @Test
    void uatConfigsSettingsAreAddedToAnInputThatDoesNotGiveItsOwn() {
        assertEquals(Map.of("amount", 1), RunParameters.withUatConfig(Map.of("amount", 1), Map.of()));
        assertEquals(Map.of("amount", 1, "uatConfig", Map.of("apr", "0.1")), RunParameters.withUatConfig(Map.of(
                "amount", 1), Map.of("apr", "0.1")));
        assertEquals("Invalid run option: uatConfig (it comes from uat.config: give the settings themselves, e.g."
                + " amount=5000)", assertThrows(IllegalArgumentException.class, () -> RunParameters.withUatConfig(
                Map.of("uatConfig", "x"), Map.of())).getMessage());
    }

    @Test
    void eachRunSettingNamesWhereItCameFrom() {
        RunParameters run = RunParameters.from(Map.of("amount", 5000, "term", "", "uatConfig", Map.of("amount", "1",
                "apr", "0.1", "termUnit", "")));

        assertEquals(RunParameters.RUN_OPTION, run.source("amount"));
        assertEquals(RunParameters.IN_UAT_CONFIG, run.source("apr"));
        assertEquals(RunParameters.DEFAULT, run.source("term"), "an empty value is not given");
        assertEquals(RunParameters.DEFAULT, run.source("termUnit"));
        assertEquals(RunParameters.DEFAULT, run.source("processingFee"));
        assertEquals(RunParameters.DEFAULT, RunParameters.from(Map.of("merchantIndex", 1)).source("merchantIndex"),
                "only the run settings are named");
        RunParameters blank = RunParameters.from(Map.of("term", "", "uatConfig", Map.of("term", "6")));
        assertEquals(RunParameters.IN_UAT_CONFIG, blank.source("term"), "a blank run option leaves uat.config's");
        assertEquals(6, blank.terms().term());
    }

    /** A bad uat.config value is named as uat.config's, even when a run option would replace it. */
    @Test
    void uatConfigsSettingsAreCheckedAsUatConfigs() {
        assertEquals("Invalid uat.config setting: apr (a fraction, e.g. 0.12 for 12%)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("apr", "0.1", "uatConfig", Map.of(
                        "apr", "12")))).getMessage());
        assertEquals("Invalid uat.config setting: termUnit (DAY, WEEK or MONTH)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("uatConfig", Map.of("termUnit",
                        "YEAR")))).getMessage());
        assertEquals("Invalid uat.config setting: pricing (APR or REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("uatConfig", Map.of("pricing",
                        "PERSONAL")))).getMessage());
        assertEquals("Invalid uat.config setting: term (a number)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of("uatConfig", Map.of("term", "twelve")))).getMessage());
        assertEquals("Unknown uat.config setting: merchantIndex (run settings: pricing, amount, apr, repaymentRate,"
                + " term, termUnit, processingFee)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(
                Map.of("uatConfig", Map.of("merchantIndex", "1", "amount", "1")))).getMessage());
        assertEquals("Unknown uat.config setting: (not shown) (run settings: pricing, amount, apr, repaymentRate,"
                + " term, termUnit, processingFee)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(
                Map.of("uatConfig", Map.of("fake-merchant-token-0", "1")))).getMessage());
        assertEquals("Invalid run option: uatConfig (the uat.config run settings, as an object)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("uatConfig", "apr=0.1")))
                .getMessage());
    }

    @Test
    void overridesFromStringsAndJsonValues() {
        assertTrue(RunParameters.from(Map.of("skipPreflight", true)).scope().skipPreflight());
        assertTrue(RunParameters.from(Map.of("skipPreflight", "true")).scope().skipPreflight());
        assertFalse(RunParameters.from(Map.of("skipPreflight", "false")).scope().skipPreflight());
        assertFalse(RunParameters.from(Map.of("skipPreflight", false)).scope().skipPreflight());
    }

    @Test
    void aNumberIsNotAFlag() {
        assertEquals("Invalid run option: skipPreflight (true or false)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of("skipPreflight", 1))).getMessage());
    }

    @Test
    void aNullFlagIsNotAFlag() {
        Map<String, Object> input = new HashMap<>();
        input.put("skipPreflight", null);

        assertEquals("Invalid run option: skipPreflight (true or false)", assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(input)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "True", " true", ""})
    void aFlagIsExactlyTrueOrFalse(String value) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of("skipPreflight", value)));

        assertEquals("Invalid run option: skipPreflight (true or false)", e.getMessage());
    }

    @Test
    void anUnknownKeyIsRejectedWithTheOptions() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of("skipPreflight", "true", "skipPreflite", "true")));

        assertEquals("Unknown run option: skipPreflite " + OPTIONS, e.getMessage());
    }

    @Test
    void anEchoedKeyIsLettersOnly() {
        for (String key : List.of("skipPreflight\nFAKE log line", "fake-merchant-token-0", "amzn1x",
                "AFAKECUSTOMERID")) {
            assertEquals("Unknown run option: (not shown) " + OPTIONS, assertThrows(IllegalArgumentException.class,
                    () -> RunParameters.from(Map.of(key, 1))).getMessage(), key);
        }
    }

    @Test
    void aKeyLongerThan40CharactersIsNotShown() {
        assertEquals("Unknown run option: (not shown) " + OPTIONS, assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("x".repeat(41), 1))).getMessage());
        assertEquals("Unknown run option: " + "x".repeat(40) + " " + OPTIONS, assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("x".repeat(40), 1))).getMessage());
    }

    @Test
    void theFirstUnknownKeyIsNamed() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("skipPrefliiite", 1);
        input.put("amonut", 1);

        assertEquals("Unknown run option: amonut " + OPTIONS, assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(input)).getMessage());
    }

    @Test
    void everyOptionHasItsDefault() {
        RunParameters p = RunParameters.defaults();

        assertEquals(new RunParameters.Terms(new BigDecimal("10000"), new BigDecimal("0.12"), 12, "MONTH",
                BigDecimal.ZERO, 7), p.terms());
        assertEquals(new RunParameters.Approval(false, false), p.approval());
        assertEquals(0, p.merchantIndex());
        assertEquals(new RunParameters.Scope(false, false, false, "happy"), p.scope());
        assertEquals(new RunParameters.Hooks(Optional.empty(), Optional.empty()), p.hooks());
    }

    @Test
    void everyOptionCanBeOverridden() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("amount", "500.50");
        input.put("apr", 0.2);
        input.put("term", 30);
        input.put("termUnit", " month ");
        input.put("processingFee", "1.5");
        input.put("offerExpiryDays", "1");
        input.put("accountLockRequired", "true");
        input.put("accountChangeRequired", true);
        input.put("merchantIndex", "1");
        input.put("skipPreflight", "true");
        input.put("skipReporting", true);
        input.put("includeRepayments", "true");
        input.put("scenario", "all");
        input.put("failAfterStep", "CreateLoan");
        input.put("loseAnswerAfterStep", " CreateOffer ");

        RunParameters p = RunParameters.from(input);

        assertEquals(new RunParameters.Terms(new BigDecimal("500.50"), new BigDecimal("0.2"), 30, "MONTH",
                new BigDecimal("1.5"), 1), p.terms());
        assertEquals(new RunParameters.Approval(true, true), p.approval());
        assertEquals(1, p.merchantIndex());
        assertEquals(new RunParameters.Scope(true, true, true, "all"), p.scope());
        assertEquals(new RunParameters.Hooks(Optional.of("CreateLoan"), Optional.of("CreateOffer")), p.hooks());
        assertEquals(RunParameters.defaults().terms(), RunParameters.from(Map.of("amount", " ")).terms());
    }

    @Test
    void anInvalidValueIsNamedWithItsRule() {
        assertInvalid("amount", "0", "Invalid run option: amount (must be > 0)");
        assertInvalid("apr", "1", "Invalid run option: apr (a fraction, e.g. 0.12 for 12%)");
        assertInvalid("apr", "0", "Invalid run option: apr (a fraction, e.g. 0.12 for 12%)");
        assertInvalid("apr", "0.99", null);
        assertInvalid("term", "0", "Invalid run option: term (must be > 0)");
        assertInvalid("processingFee", "-1", "Invalid run option: processingFee (must be >= 0)");
        assertInvalid("offerExpiryDays", "0", "Invalid run option: offerExpiryDays (1-30: the days until the offer"
                + " expires)");
        assertInvalid("offerExpiryDays", "31", "Invalid run option: offerExpiryDays (1-30: the days until the offer"
                + " expires)");
        assertInvalid("offerExpiryDays", "30", null);
        assertInvalid("merchantIndex", "-1", "Invalid run option: merchantIndex (must be >= 0)");
        assertInvalid("termUnit", "YEAR", "Invalid run option: termUnit (DAY, WEEK or MONTH)");
        assertInvalid("amount", "12x-secret", "Invalid run option: amount (a number)");
        assertInvalid("term", "1.5", "Invalid run option: term (a number)");
    }

    @Test
    void aHookMustNameAStepItCanActOn() {
        assertInvalid("failAfterStep", "Cleanup", "Invalid run option: failAfterStep (one of "
                + String.join(", ", StepPlan.stepNames()) + ")");
        assertInvalid("loseAnswerAfterStep", "InquireOffer", "Invalid run option: loseAnswerAfterStep (one of"
                + " CreateApplication, CreateCreditApproval, CreateLoan, CreateOffer, CreateRepaymentSchedule,"
                + " LockAccountAndConfirm)");
    }

    @Test
    void aHookOnASkippedStepIsRejected() {
        assertEquals("Invalid run option: failAfterStep (Preflight is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep", "Preflight",
                        "skipPreflight", true))).getMessage());
        assertEquals("Invalid run option: failAfterStep (ReportLoanData is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep", "ReportLoanData",
                        "skipReporting", true))).getMessage());
        assertEquals("Invalid run option: failAfterStep (PayInstallment is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep", "PayInstallment")))
                .getMessage());
        assertEquals(Optional.of("PayInstallment"), RunParameters.from(Map.of("failAfterStep", "PayInstallment",
                "includeRepayments", true)).hooks().failAfterStep());
        assertEquals("Invalid run option: loseAnswerAfterStep (CreateRepaymentSchedule is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("loseAnswerAfterStep",
                        "CreateRepaymentSchedule"))).getMessage());
        assertEquals(Optional.of("CreateRepaymentSchedule"), RunParameters.from(Map.of("loseAnswerAfterStep",
                "CreateRepaymentSchedule", "includeRepayments", true)).hooks().loseAnswerAfterStep());
        assertEquals(Optional.of("Preflight"), RunParameters.from(Map.of("failAfterStep", "Preflight",
                "skipReporting", true)).hooks().failAfterStep());
        assertEquals(Optional.of("ReportLoanData"), RunParameters.from(Map.of("failAfterStep", "ReportLoanData",
                "skipPreflight", true)).hooks().failAfterStep());
    }

    @Test
    void aHookOnTheOtherLockBranchIsRejected() {
        assertEquals("Invalid run option: failAfterStep (ConfirmAccountLock is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep",
                        "ConfirmAccountLock"))).getMessage());
        assertEquals("Invalid run option: loseAnswerAfterStep (LockAccountAndConfirm is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("loseAnswerAfterStep",
                        "LockAccountAndConfirm"))).getMessage());
        assertEquals("Invalid run option: failAfterStep (ConfirmApplication is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep", "ConfirmApplication",
                        "accountLockRequired", true))).getMessage());
        assertEquals(Optional.of("LockAccountAndConfirm"), RunParameters.from(Map.of("loseAnswerAfterStep",
                "LockAccountAndConfirm", "accountLockRequired", true)).hooks().loseAnswerAfterStep());
        assertEquals(Optional.of("ConfirmApplication"), RunParameters.from(Map.of("failAfterStep",
                "ConfirmApplication")).hooks().failAfterStep());
    }

    @Test
    void repaymentsNeedATermInMonths() {
        for (String unit : List.of("DAY", "WEEK")) {
            assertEquals("Invalid run option: includeRepayments (needs termUnit MONTH: installments are monthly)",
                    assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of(
                            "includeRepayments", true, "termUnit", unit))).getMessage());
        }
        assertTrue(RunParameters.from(Map.of("includeRepayments", true, "termUnit", "month")).scope()
                .includeRepayments());
    }

    @Test
    void aHookOnAnotherScenariosStepIsRejected() {
        assertEquals("Invalid run option: failAfterStep (RejectApplication is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep",
                        "RejectApplication"))).getMessage());
        assertEquals("Invalid run option: failAfterStep (CreateLoan is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep", "CreateLoan",
                        "scenario", "abandon"))).getMessage());
        assertEquals("Invalid run option: loseAnswerAfterStep (CreateLoan is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("loseAnswerAfterStep",
                        "CreateLoan", "scenario", "reject"))).getMessage());
        for (String scenario : List.of("reject", "all")) {
            assertEquals(Optional.of("RejectApplication"), RunParameters.from(Map.of("failAfterStep",
                    "RejectApplication", "scenario", scenario)).hooks().failAfterStep(), scenario);
        }
        assertEquals(Optional.of("CreateOffer"), RunParameters.from(Map.of("loseAnswerAfterStep",
                "CreateOffer", "scenario", "abandon")).hooks().loseAnswerAfterStep());
        assertEquals(Optional.of("ConfirmAccountLock"), RunParameters.from(Map.of("failAfterStep",
                "ConfirmAccountLock", "accountLockRequired", true, "scenario", "all")).hooks().failAfterStep());
        assertEquals("Invalid run option: failAfterStep (ConfirmAccountLock is skipped)", assertThrows(
                IllegalArgumentException.class, () -> RunParameters.from(Map.of("failAfterStep",
                        "ConfirmAccountLock", "scenario", "all"))).getMessage());
    }

    @Test
    void rejectAndAbandonRefuseTheHappyPathsOptions() {
        for (String scenario : List.of("reject", "abandon")) {
            assertEquals("Invalid run option: accountLockRequired (scenario " + scenario + " never reaches it)",
                    assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of("scenario",
                            scenario, "accountLockRequired", true))).getMessage());
            assertEquals("Invalid run option: accountChangeRequired (scenario " + scenario + " never reaches it)",
                    assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of("scenario",
                            scenario, "accountChangeRequired", true))).getMessage());
            assertEquals("Invalid run option: includeRepayments (scenario " + scenario + " never reaches it)",
                    assertThrows(IllegalArgumentException.class, () -> RunParameters.from(Map.of("scenario",
                            scenario, "includeRepayments", true))).getMessage());
            assertEquals(scenario, RunParameters.from(Map.of("scenario", scenario, "accountLockRequired", false,
                    "accountChangeRequired", false, "includeRepayments", false)).scope().scenario());
        }
        assertTrue(RunParameters.from(Map.of("scenario", "all", "accountLockRequired", true, "includeRepayments",
                true)).scope().includeRepayments());
        Map<String, Object> nullScenario = new HashMap<>();
        nullScenario.put("scenario", null);
        assertThrows(IllegalArgumentException.class, () -> RunParameters.from(nullScenario), "a JSON null is no"
                + " scenario");
    }

    @Test
    void theScenarioIsExactAndLowerCase() {
        for (String scenario : List.of("happy", "reject", "abandon", "all")) {
            assertEquals(scenario, RunParameters.from(Map.of("scenario", scenario)).scope().scenario());
        }
        for (String other : List.of("Happy", " reject", "")) {
            assertInvalid("scenario", other, "Invalid run option: scenario (happy, reject, abandon or all)");
        }
    }

    /** A null {@code expected} asserts that the value is valid. */
    private static void assertInvalid(String option, String value, String expected) {
        if (expected == null) {
            RunParameters.from(Map.of(option, value));
            return;
        }
        assertEquals(expected, assertThrows(IllegalArgumentException.class,
                () -> RunParameters.from(Map.of(option, value))).getMessage());
    }
}
