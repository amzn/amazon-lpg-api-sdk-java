/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferStatus;

/** The {@code inquireOffer} step as the simulated seller, reconciling a lost answer by GET. */
public final class InquireOffer implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String offerId = Support.require(name(), "offerId", state.ids().offerId());
        Support.Transition<Offer> offer = Support.transition(name(), () -> ctx.client().inquireOffer(offerId),
                () -> ctx.client().getOffer(offerId), o -> o.getOfferStatus() == OfferStatus.INQUIRED);
        return Support.noted(Support.check(state, "offer", OfferStatus.INQUIRED, offer.value().getOfferStatus()),
                offer.note());
    }
}
