/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.amazon.lending.model.OfferStatus;
import com.amazon.lending.uat.config.Product;
import com.amazon.lending.uat.config.RunParameters;

import java.math.BigDecimal;

/**
 * {@code createOffer} for the run's terms, used only when the response matches the run's partner, product and amount;
 * the run's later steps send the same terms.
 */
public final class CreateOffer implements Step {
    static final String MISMATCH = "LPG returned an offer that does not match this run's request (partner, product"
            + " or amount); it is not used. Re-run.";

    /**
     * What a CreateOffer that got no answer adds to its error: an offer may exist that the run has no id for. The
     * seller view and the report find such a run by this text in its stored cause ({@link #mayExist}), so it must not
     * change.
     */
    public static final String MAY_EXIST = "; an offer may exist";

    /** What a run from nothing that lost its offer's id lists as open: the offer, with no id to give. */
    public static final String NO_ID = "(id not recorded)";

    /**
     * Whether a result row ({@code step}, {@code status}, {@code message}) is a CreateOffer whose answer was lost, so an
     * offer may exist that the run has no id for: it carries {@link #MAY_EXIST}, or the test hook dropped the id.
     */
    public static boolean mayExist(String step, String status, String message) {
        return "CreateOffer".equals(step) && StepResult.FAILED.equals(status) && message != null
                && (message.contains(MAY_EXIST) || message.startsWith(StepDispatcher.LOSE_ANSWER));
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        Product product = ctx.config().product();
        RunParameters.Terms run = ctx.parameters().terms();
        ChosenTerms chosen = ChosenTerms.given(ctx.parameters());
        ChosenTerms.Values terms = chosen.values();
        String runId = Support.require(name(), "runId", state.runId());
        String merchantToken;
        try {
            merchantToken = ctx.config().merchantToken(ctx.parameters().merchantIndex());
        } catch (IllegalArgumentException e) {
            // The runner's own message, which never contains a token.
            throw new StepFailedException(name(), e.getMessage());
        }
        Offer request = Offer.builder()
                .partnerCode(product.partnerCode())
                .productCode(product.productCode())
                .marketplaceCountry(product.marketplace())
                .details(OfferDetails.builder()
                        .term(terms.term())
                        .termUnit(terms.termUnit())
                        .minAmount(terms.amount())
                        .maxAmount(terms.amount())
                        .minApr(terms.apr())
                        .maxApr(terms.apr())
                        .minRepaymentRate(terms.repaymentRate())
                        .maxRepaymentRate(terms.repaymentRate())
                        .currency(product.currency())
                        .expireOn(Support.daysFromNow(ctx, run.offerExpiryDays()))
                        .build())
                .build();
        String key = Support.idempotencyKey(ctx, runId, name());
        Support.Transition<Offer> created;
        try {
            created = Support.resendLost(name(), () -> ctx.client().createOffer(request, merchantToken, key));
        } catch (StepFailedException unknown) {
            throw new StepFailedException(name(), unknown.result().message()
                    + MAY_EXIST + "; it ends when it expires, and " + Domain.OFFER_NO_BLOCK + " (" + Domain.OFFER_REFUSED
                    + ")");
        }
        Offer offer = created.value();
        String offerId = Support.require(name(), "offerId", offer.getOfferId());
        if (!ours(offer, product, terms.amount())) {
            // Its id is not kept: cleanup must not act on an offer that may not be this run's.
            return Outcome.failed(state, MISMATCH);
        }
        return Support.noted(Support.check(state.withOfferId(offerId).withTerms(chosen), "offer", OfferStatus.OPEN,
                offer.getOfferStatus()), created.note());
    }

    /** Whether the offer's partner, product and amount are this run's; a missing field is not judged. */
    static boolean ours(Offer offer, Product product, BigDecimal amount) {
        OfferDetails d = offer.getDetails();
        return same(offer.getPartnerCode(), product.partnerCode())
                && same(offer.getProductCode(), product.productCode())
                && (d == null || sameAmount(d.getMinAmount(), amount) && sameAmount(d.getMaxAmount(), amount));
    }

    private static boolean same(String returned, String expected) {
        return returned == null || returned.equals(expected);
    }

    private static boolean sameAmount(BigDecimal returned, BigDecimal expected) {
        return returned == null || returned.compareTo(expected) == 0;
    }
}
