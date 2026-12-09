/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.RunParameters;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class ChosenTermsTest {
    private static final ChosenTerms.Values NONE = new ChosenTerms.Values(null, null, null, null, null);
    private static final ChosenTerms.Limits OFFER = new ChosenTerms.Limits(new BigDecimal("20000"),
            new BigDecimal("50000.00"), new BigDecimal("0.0800"), new BigDecimal("0.10"), 6, "MONTH");
    private static final ChosenTerms.Held AN_OFFER = new ChosenTerms.Held("your offer", NONE, OFFER);
    private static final ChosenTerms.Held RATED_OFFER = new ChosenTerms.Held("your offer", NONE, new ChosenTerms
            .Limits(ChosenTerms.Range.NONE, ChosenTerms.Range.NONE, new ChosenTerms.Range(new BigDecimal("0.02"),
            new BigDecimal("0.15")), null, null));
    private static final ChosenTerms.Held A_LOAN = new ChosenTerms.Held("your loan", new ChosenTerms.Values(
            new BigDecimal("30000"), new BigDecimal("0.09"), 6, "MONTH", new BigDecimal("5")), null);

    private static RunParameters run(Map<String, ?> input) {
        return RunParameters.from(input);
    }

    @Test
    void aRunsOwnTermsNameWhereEachCameFrom() {
        ChosenTerms terms = ChosenTerms.given(run(Map.of("amount", 5000, "uatConfig", Map.of("apr", "0.09"))));

        assertEquals("amount 5000 (run option) · apr 0.09 (uat.config) · term 12 (default) · termUnit MONTH (default)"
                + " · processingFee 0 (default)", terms.line());
        assertEquals(List.of("amount", "apr", "term", "termUnit", "processingFee"), List.copyOf(terms.from()
                .keySet()), "an APR product's: no repayment rate");
        assertEquals("amount 10000 (default) · apr 0.12 (default) · repaymentRate 0.07 (run option) · term 12"
                + " (default) · termUnit MONTH (default) · processingFee 0 (default)", ChosenTerms.given(run(Map.of(
                "pricing", "REPAYMENT_RATE", "repaymentRate", "0.07"))).line());
    }

    /**
     * An offer with a repayment-rate range prices the run by it, whatever uat.config's pricing: the offer's lowest rate,
     * a given one inside its range, or a refusal.
     */
    @Test
    void aRepaymentRateKeepsToTheOffersRangeAndTheResourceDecidesThePricing() {
        RunParameters mca = run(Map.of("pricing", "REPAYMENT_RATE"));

        assertEquals(new BigDecimal("0.02"), ChosenTerms.of(mca, RATED_OFFER).values().repaymentRate());
        assertEquals("repaymentRate 0.02 (your offer)", ChosenTerms.of(run(Map.of()), RATED_OFFER).line()
                .split(" · ")[2], "APR pricing in uat.config or by default gives way to the offer's");
        assertEquals(new BigDecimal("0.09"), ChosenTerms.of(run(Map.of("pricing", "REPAYMENT_RATE",
                "repaymentRate", "0.09")), RATED_OFFER).values().repaymentRate());
        assertEquals(Optional.of("repaymentRate 0.2 (run option) is outside your offer's 0.02-0.15: give one inside"
                + " it, or none"), ChosenTerms.refusal(run(Map.of("pricing", "REPAYMENT_RATE",
                "repaymentRate", "0.2")), RATED_OFFER));
        assertEquals(new BigDecimal("0.02"), ChosenTerms.of(run(Map.of("pricing", "REPAYMENT_RATE",
                "uatConfig", Map.of("repaymentRate", "0.5"))), RATED_OFFER).values().repaymentRate(), "uat.config's"
                + " rate outside the range gives way to the offer's");
        assertEquals(new BigDecimal("0.02"), ChosenTerms.of(run(Map.of("pricing", "APR", "uatConfig", Map.of(
                "pricing", "REPAYMENT_RATE", "repaymentRate", "0.05"))), RATED_OFFER).values().repaymentRate(),
                "a rate the run has none of is not given");
        assertEquals(Optional.of("your offer is priced by a repayment rate: run it without pricing="), ChosenTerms
                .refusal(run(Map.of("pricing", "APR")), RATED_OFFER));
        assertEquals(Optional.of("your offer is priced by APR: run it without pricing="), ChosenTerms.refusal(mca,
                AN_OFFER));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("uatConfig", Map.of("pricing",
                "REPAYMENT_RATE"))), AN_OFFER), "uat.config's pricing gives way");
        assertEquals(List.of("amount", "apr", "term", "termUnit", "processingFee"), List.copyOf(ChosenTerms.of(run(
                Map.of("uatConfig", Map.of("pricing", "REPAYMENT_RATE"))), AN_OFFER).from().keySet()), "an APR offer:"
                + " no rate");
        assertEquals(Optional.empty(), ChosenTerms.refusal(mca, RATED_OFFER), "a pricing that agrees");
        assertEquals(Optional.of("your offer is priced by APR: run it without repaymentRate="), ChosenTerms.refusal(
                run(Map.of("repaymentRate", "0.05", "uatConfig", Map.of("pricing", "REPAYMENT_RATE"))), AN_OFFER),
                "a rate run option is not dropped silently");
        ChosenTerms.Held request = new ChosenTerms.Held("your application", new ChosenTerms.Values(null, null, null,
                null, null, new BigDecimal("0.3")), RATED_OFFER.limits());
        assertEquals(Optional.of("repaymentRate 0.3 (your application) is outside your offer's 0.02-0.15: give"
                + " pricing=REPAYMENT_RATE repaymentRate= inside it"), ChosenTerms.refusal(run(Map.of()), request));
        assertEquals(Optional.of("repaymentRate 0.3 (your application) is outside your offer's 0.02-0.15: give"
                + " repaymentRate= inside it"), ChosenTerms.refusal(mca, request));
        assertNull(new ChosenTerms.Values(null, null, null, null, null, BigDecimal.ZERO).repaymentRate(), "a zero"
                + " rate is none, as a zero term is");
        ChosenTerms.Held fixed = new ChosenTerms.Held("your loan", new ChosenTerms.Values(null, null, null, null, null,
                new BigDecimal("0.04")), null);
        assertEquals("repaymentRate 0.04 (your loan)", ChosenTerms.of(mca, fixed).line().split(" · ")[2]);
        assertEquals(Optional.of("your loan fixes repaymentRate (0.04): run it without repaymentRate="), ChosenTerms
                .refusal(run(Map.of("pricing", "REPAYMENT_RATE", "repaymentRate", "0.05")), fixed));
        assertEquals(Optional.of("your loan is priced by a repayment rate, which has no repayments test: run it without"
                + " repayments"), ChosenTerms.refusal(run(Map.of("includeRepayments", true)), fixed));
    }

    @Test
    void nothingHeldKeepsARatePricedRunsOwnRate() {
        RunParameters mca = run(Map.of("pricing", "REPAYMENT_RATE"));
        assertEquals(ChosenTerms.given(mca), ChosenTerms.of(mca, ChosenTerms.Held.NONE));
    }

    @Test
    void onlyAPositiveRateOrRangePricesAResourceByARate() {
        assertTrue(ChosenTerms.rated(RATED_OFFER));
        assertTrue(ChosenTerms.rated(new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(
                ChosenTerms.Range.NONE, ChosenTerms.Range.NONE, new ChosenTerms.Range(BigDecimal.ZERO,
                new BigDecimal("0.1")), null, null))), "a zero minimum, a positive maximum");
        assertTrue(ChosenTerms.rated(new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(
                ChosenTerms.Range.NONE, ChosenTerms.Range.NONE, new ChosenTerms.Range(new BigDecimal("0.05"), null),
                null, null))), "a minimum only");
        assertFalse(ChosenTerms.rated(new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(
                ChosenTerms.Range.NONE, ChosenTerms.Range.NONE, new ChosenTerms.Range(BigDecimal.ZERO,
                BigDecimal.ZERO), null, null))), "a zero range");
        assertFalse(ChosenTerms.rated(AN_OFFER));
        assertFalse(ChosenTerms.rated(new ChosenTerms.Held("your loan", new ChosenTerms.Values(null, null, null, null,
                null, new BigDecimal("-1")), null)), "a placeholder rate");
        assertTrue(ChosenTerms.rated(new ChosenTerms.Held("your loan", new ChosenTerms.Values(null, null, null, null,
                null, new BigDecimal("0.04")), null)));
    }

    @Test
    void aRatedAndAutomatedChoiceRoundTripsThroughJson() throws Exception {
        ChosenTerms terms = ChosenTerms.of(run(Map.of()), new ChosenTerms.Held("your offer", NONE, RATED_OFFER
                .limits(), true));

        String json = Support.mapper().writeValueAsString(terms);

        assertEquals(terms, Support.mapper().readValue(json, ChosenTerms.class), json);
        assertTrue(json.contains("\"repaymentRate\":0.02") && json.contains("\"automatedRepayments\":true"), json);
    }

    @Test
    void anOfferWithAutomatedRepaymentsIsCarriedAndItsLoanRunsTheRepaymentsTest() {
        ChosenTerms.Held automated = new ChosenTerms.Held("your offer", NONE, OFFER, true);

        ChosenTerms terms = ChosenTerms.of(run(Map.of()), automated);

        assertEquals(Boolean.TRUE, terms.automatedRepayments());
        assertTrue(terms.line().endsWith(" · automated repayments"), terms.line());
        assertNull(ChosenTerms.of(run(Map.of()), AN_OFFER).automatedRepayments());
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("includeRepayments", true)), automated));
        assertEquals(Optional.of("your loan is priced by a repayment rate, which has no repayments test: run it without"
                + " repayments"), ChosenTerms.refusal(run(Map.of("includeRepayments", true)), new ChosenTerms.Held(
                "your loan", new ChosenTerms.Values(null, null, null, null, null, new BigDecimal("0.04")), null,
                true)), "a 3PAR loan priced by a rate is still a rate-priced loan");
        assertTrue(ChosenTerms.automated(RunState.empty().withTerms(terms)));
        assertFalse(ChosenTerms.automated(RunState.empty().withTerms(ChosenTerms.of(run(Map.of()), AN_OFFER))));
        assertFalse(ChosenTerms.automated(RunState.empty()), "no terms");
    }

    @Test
    void anOffersLowestTermsAreTakenUnlessAValueInsideItsLimitsIsGiven() {
        assertEquals("amount 20000 (your offer) · apr 0.08 (your offer) · term 6 (your offer) · termUnit MONTH (your"
                + " offer) · processingFee 0 (default)", ChosenTerms.of(run(Map.of()), AN_OFFER).line());
        assertEquals("amount 50000 (uat.config) · apr 0.1 (run option) · term 6 (your offer) · termUnit MONTH (your"
                + " offer) · processingFee 2 (run option)", ChosenTerms.of(run(Map.of("apr", "0.1", "processingFee",
                2, "uatConfig", Map.of("amount", "50000"))), AN_OFFER).line(), "each end is inside");
        ChosenTerms.Held noMinimum = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(BigDecimal.ZERO,
                new BigDecimal("9000"), null, new BigDecimal("0.2"), null, null));
        assertEquals("amount 9000 (your offer) · apr 0.2 (your offer) · term 12 (default) · termUnit MONTH (default)"
                + " · processingFee 0 (default)", ChosenTerms.of(run(Map.of()), noMinimum).line(), "a zero or missing"
                + " minimum gives way to the maximum");
    }

    @Test
    void aRunOptionOutsideTheOffersLimitsIsRefusedAndUatConfigsGivesWay() {
        assertEquals(Optional.of("amount 10000 (run option) is outside your offer's 20000-50000: give one inside it,"
                + " or none"), ChosenTerms.refusal(run(Map.of("amount", 10000)), AN_OFFER));
        assertEquals(Optional.of("apr 0.12 (run option) is outside your offer's 0.08-0.1: give one inside it, or"
                + " none"), ChosenTerms.refusal(run(Map.of("apr", "0.12")), AN_OFFER));
        assertEquals(Optional.of("apr 0.05 (run option) is outside your offer's 0.08-0.1: give one inside it, or"
                + " none"), ChosenTerms.refusal(run(Map.of("apr", "0.05")), AN_OFFER));
        assertEquals(Optional.of("term 12 (run option) is outside your offer's term 6: give one inside it, or none"),
                ChosenTerms.refusal(run(Map.of("term", 12)), AN_OFFER));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("amount", 20000, "apr", "0.1", "term", 6,
                "processingFee", 9)), AN_OFFER));
        RunParameters config = run(Map.of("uatConfig", Map.of("amount", "50000.01", "termUnit", "WEEK", "apr",
                "0.09")));
        assertEquals(Optional.empty(), ChosenTerms.refusal(config, AN_OFFER));
        assertEquals("amount 20000 (your offer) · apr 0.09 (uat.config) · term 6 (your offer) · termUnit MONTH (your"
                + " offer) · processingFee 0 (default)", ChosenTerms.of(config, AN_OFFER).line(), "uat.config's"
                + " values outside the offer give way to it; one inside is kept");
        ChosenTerms.Held open = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(null, null, null,
                null, null, null));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("amount", 1, "term", 3)), open),
                "an offer that names no limits refuses nothing");
    }

    @Test
    void aRequestOutsideTheOffersLimitsOrRepaymentsOnANonMonthlyTermIsRefused() {
        ChosenTerms.Held received = new ChosenTerms.Held("your application", new ChosenTerms.Values(null,
                new BigDecimal("0.11"), null, null, null), OFFER);
        assertEquals(Optional.of("apr 0.11 (your application) is outside your offer's 0.08-0.1: give apr= inside it"),
                ChosenTerms.refusal(run(Map.of()), received));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("apr", "0.09")), received), "a run option"
                + " inside the limits wins");
        assertEquals(new BigDecimal("0.11"), ChosenTerms.of(run(Map.of("uatConfig", Map.of("apr", "0.09"))),
                received).values().apr(), "uat.config gives way to the seller's request");
        ChosenTerms.Held capped = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(null,
                new BigDecimal("5000"), null, new BigDecimal("0.1"), null, null));
        assertEquals(Optional.of("amount 6000 (run option) is outside your offer's maximum 5000: give one inside it,"
                + " or none"), ChosenTerms.refusal(run(Map.of("amount", 6000)), capped));
        ChosenTerms.Held floored = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(new BigDecimal(
                "20000"), null, null, null, null, null));
        assertEquals(Optional.of("amount 100 (run option) is outside your offer's minimum 20000: give one inside it,"
                + " or none"), ChosenTerms.refusal(run(Map.of("amount", 100)), floored));
        ChosenTerms.Held weekly = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(null, null, null,
                null, 4, "WEEK"));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of()), weekly));
        ChosenTerms.Held zeroApr = new ChosenTerms.Held("your offer", NONE, new ChosenTerms.Limits(null, null,
                BigDecimal.ZERO, new BigDecimal("0.2"), null, null));
        assertEquals(new BigDecimal("0.2"), ChosenTerms.of(run(Map.of()), zeroApr).values().apr(), "a 0 minimum"
                + " APR gives way to the maximum, as a run option must be > 0");
    }

    @Test
    void aResourceThatFixesItsTermsRefusesARunOptionAndUatConfigGivesWay() {
        assertEquals(Optional.of("your loan fixes apr (0.09): run it without apr="), ChosenTerms.refusal(run(Map.of(
                "apr", "0.09")), A_LOAN));
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("uatConfig", Map.of("amount", "1", "apr",
                "0.5"))), A_LOAN));
        assertEquals("amount 30000 (your loan) · apr 0.09 (your loan) · term 6 (your loan) · termUnit MONTH (your"
                + " loan) · processingFee 5 (your loan)", ChosenTerms.of(run(Map.of("uatConfig", Map.of("amount",
                "1"))), A_LOAN).line());
        ChosenTerms.Held approved = new ChosenTerms.Held("your application", new ChosenTerms.Values(
                new BigDecimal("30000"), new BigDecimal("0.09"), 6, "MONTH", null), null);
        assertEquals(Optional.empty(), ChosenTerms.refusal(run(Map.of("processingFee", 3)), approved));
        assertEquals("amount 30000 (your application) · apr 0.09 (your application) · term 6 (your application) ·"
                + " termUnit MONTH (your application) · processingFee 3 (run option)", ChosenTerms.of(run(Map.of(
                "processingFee", 3)), approved).line(), "what the resource does not hold is the run's");
    }

    @Test
    void aReceivedApplicationsRequestIsTakenAndItsOffersLimitsFillTheRest() {
        ChosenTerms.Held received = new ChosenTerms.Held("your application", new ChosenTerms.Values(
                new BigDecimal("25000"), null, 6, "MONTH", null), OFFER);

        assertEquals("amount 25000 (your application) · apr 0.08 (your application) · term 6 (your application) ·"
                + " termUnit MONTH (your application) · processingFee 0 (default)", ChosenTerms.of(run(Map.of()),
                received).line());
        assertEquals(Optional.of("amount 60000 (run option) is outside your offer's 20000-50000: give one inside it,"
                + " or none"), ChosenTerms.refusal(run(Map.of("amount", 60000)), received));
        assertEquals("amount 30000 (run option)", ChosenTerms.of(run(Map.of("amount", 30000)), received).line()
                .split(" · ")[0], "a value inside the limits wins over the request");
    }

    @Test
    void nothingHeldIsTheRunsOwn() {
        RunParameters given = run(Map.of("term", 3));

        assertEquals(ChosenTerms.given(given), ChosenTerms.of(given, ChosenTerms.Held.NONE));
        assertEquals(Optional.empty(), ChosenTerms.refusal(given, ChosenTerms.Held.NONE));
    }

    @Test
    void anUnknownKeyIsNoTerm() {
        assertEquals("Not a term: x", org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> NONE.get("x")).getMessage());
    }

    /** A range or limits with no value give none: the run's own value is then used. */
    @Test
    void theLowestOfNothingIsEmpty() {
        BigDecimal two = new BigDecimal("0.02");
        assertEquals(Optional.of(two), new ChosenTerms.Range(two, new BigDecimal("0.05")).lowest());
        assertEquals(Optional.of(two), new ChosenTerms.Range(BigDecimal.ZERO, two).lowest(),
                "a 0 minimum: the maximum");
        assertEquals(Optional.of(two), new ChosenTerms.Range(null, two).lowest());
        assertEquals(Optional.empty(), ChosenTerms.Range.NONE.lowest());
        ChosenTerms.Limits none = new ChosenTerms.Limits(ChosenTerms.Range.NONE, ChosenTerms.Range.NONE,
                ChosenTerms.Range.NONE, null, null);
        for (String key : List.of("amount", "apr", "repaymentRate", "term", "termUnit", "processingFee")) {
            assertEquals(Optional.empty(), none.lowest(key), key);
        }
        ChosenTerms.Limits some = new ChosenTerms.Limits(ChosenTerms.Range.NONE, ChosenTerms.Range.NONE,
                ChosenTerms.Range.NONE, 6, "MONTH");
        assertEquals(List.of(Optional.of(6), Optional.of("MONTH")), List.of(some.lowest("term"),
                some.lowest("termUnit")));
    }
}
