/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationAbandonCode;
import com.amazon.lending.model.ApplicationRejectionCategory;
import com.amazon.lending.model.ApplicationRejectionCode;
import com.amazon.lending.model.ApplicationStatus;

import java.util.Date;

/**
 * The reject and abandon scenarios' step: the lender rejects the application or the seller withdraws it, and a lost
 * answer is reconciled by GET.
 */
public final class EndApplication implements Step {
    @FunctionalInterface
    private interface Send {
        Application send(LendingPartnerGatewayClient client, String applicationId, Date now) throws Exception;
    }

    private final String name;
    private final ApplicationStatus ended;
    private final Send send;

    private EndApplication(String name, ApplicationStatus ended, Send send) {
        this.name = name;
        this.ended = ended;
        this.send = send;
    }

    /** {@code RejectApplication}: the lender's rejection, for KYC. */
    public static EndApplication reject() {
        return new EndApplication("RejectApplication", ApplicationStatus.REJECTED, (client, id, now) ->
                client.rejectApplication(id, now, ApplicationRejectionCategory.KYC,
                        ApplicationRejectionCode.KYC.IDENTITY_PROOF_NOT_VERIFIABLE));
    }

    /** {@code AbandonApplication}: the seller withdraws the application. */
    public static EndApplication abandon() {
        return new EndApplication("AbandonApplication", ApplicationStatus.ABANDONED, (client, id, now) ->
                client.abandonApplication(id, now, ApplicationAbandonCode.SELLER_WITHDREW_APPLICATION));
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String applicationId = Support.require(name(), "applicationId", state.ids().applicationId());
        Support.Transition<Application> application = Support.transition(name(),
                () -> send.send(ctx.client(), applicationId, Support.now(ctx)),
                () -> ctx.client().getApplication(applicationId), a -> a.getApplicationStatus() == ended);
        return Support.noted(Support.check(state, "application", ended, application.value().getApplicationStatus()),
                application.note());
    }
}
