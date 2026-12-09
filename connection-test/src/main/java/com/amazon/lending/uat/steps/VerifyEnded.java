/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationStatus;

import java.util.Locale;

/**
 * The reject and abandon scenarios' check that the application reads its ended status and its offer can no longer be
 * read.
 */
public final class VerifyEnded implements Step {
    /** The expected offer-read message for an ended application, not the one for the offer's own expiry. */
    static final String APPLICATION_ENDED = "Resource APPLICATION " + Cleanup.ENDED;

    private final ApplicationStatus ended;

    /** The check that the application reads {@code ended}: REJECTED or ABANDONED. */
    public VerifyEnded(ApplicationStatus ended) {
        this.ended = ended;
    }

    /** {@code VerifyRejected} for REJECTED, {@code VerifyAbandoned} for ABANDONED. */
    @Override
    public String name() {
        String status = ended.name().toLowerCase(Locale.ROOT);
        return "Verify" + status.substring(0, 1).toUpperCase(Locale.ROOT) + status.substring(1);
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        Application application = ctx.client().getApplication(
                Support.require(name(), "applicationId", state.ids().applicationId()));
        if (application.getApplicationStatus() != ended) {
            return Support.check(state, "application", ended, application.getApplicationStatus());
        }
        String offerId = Support.require(name(), "offerId", state.ids().offerId());
        try {
            readOffer(ctx, offerId);
        } catch (LPGRequestException e) {
            if (Failures.lpgSays(e, 403, APPLICATION_ENDED)) {
                return Outcome.ok(state, "application " + ended + "; offer reads as expired");
            }
            return Outcome.failed(state, "offer: expected to read as expired (403), got " + Failures.describe(e));
        }
        return Outcome.failed(state, "offer: expected to read as expired (403), but it was still readable");
    }

    private static void readOffer(RunnerContext ctx, String offerId) throws Exception {
        try {
            ctx.client().getOffer(offerId);
        } catch (Exception e) {
            if (!Failures.answerLost(e)) {
                throw e;
            }
            ctx.client().getOffer(offerId);
        }
    }
}
