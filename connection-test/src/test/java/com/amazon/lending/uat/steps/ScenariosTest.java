/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.LpgModels.application;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGForbiddenException;
import com.amazon.lending.http.exception.LPGInvalidRequestException;
import com.amazon.lending.http.exception.LPGNonTransientServiceException;
import com.amazon.lending.model.ApplicationAbandonCode;
import com.amazon.lending.model.ApplicationRejectionCategory;
import com.amazon.lending.model.ApplicationRejectionCode;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.uat.config.RunParameters;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;

class ScenariosTest {
    private final LendingPartnerGatewayClient client = mock(LendingPartnerGatewayClient.class);
    private final RunnerContext ctx = TestContexts.context(client);
    private final RunState applied = new RunState("run-1-reject", new RunState.Ids("offer-1", "app-1", null, null,
            null, null), null, null, null, List.of());

    private final VerifyEnded verifyRejected = new VerifyEnded(ApplicationStatus.REJECTED);
    private final VerifyEnded verifyAbandoned = new VerifyEnded(ApplicationStatus.ABANDONED);

    private static LPGForbiddenException forbidden(String message) {
        return new LPGForbiddenException("403", LpgErrors.http(403, "{\"message\":\"" + message + "\"}"));
    }

    @Test
    void aRunFromAnIdKeepsThePartnersIdsAndWhatStartFromIdFound() {
        RunState.FromId from = new RunState.FromId("a", "application", "RECEIVED", "Application",
                List.of("CreateApplication"), RunState.Ids.NONE.with("applicationId", "a"));
        ChosenTerms terms = ChosenTerms.given(RunParameters.from(Map.of("amount", 5000)));
        RunState found = new RunState("exec-1", RunState.Ids.NONE, null, null, null, List.of()).withFromId(from,
                RunState.Ids.NONE.with("applicationId", "a").with("offerId", "o"), true).withTerms(terms);

        RunState next = new ScenarioStart("reject").run(ctx, found).state();

        assertEquals("exec-1-reject", next.runId());
        assertEquals(found.ids(), next.ids());
        assertEquals(Boolean.TRUE, next.accountLockRequired());
        assertEquals(from, next.fromId());
        assertEquals(terms, next.terms(), "the terms chosen from the partner's resource");
        assertNull(new ScenarioStart("reject").run(ctx, new RunState("exec-2", RunState.Ids.NONE, null, null,
                null, List.of()).withTerms(terms)).state().terms(),
                "a test's next scenario makes its own offer, and chooses again");
    }

    @Test
    void scenarioStartClearsIdsAndGivesTheScenarioItsOwnRunId() {
        RunState previous = new RunState("exec-1-happy", new RunState.Ids("o", "a", "k", "c", "l", "s"), true, null,
                null, List.of())
                .withResult(new StepResult("Cleanup", StepResult.SUCCEEDED, 1, "clean"));

        Step.Outcome out = new ScenarioStart("reject").run(ctx, previous);

        assertEquals("scenario reject", out.message());
        assertEquals("exec-1-reject", out.state().runId());
        assertEquals(RunState.Ids.NONE, out.state().ids());
        assertNull(out.state().accountLockRequired());
        assertNull(out.state().failed());
        assertNull(out.state().cleanupFailed());
        for (RunState failed : List.of(previous.withFailed(), previous.withCleanupFailed(true))) {
            assertEquals("StartReject failed: the previous scenario failed or did not clean up", assertThrows(
                    StepFailedException.class, () -> new ScenarioStart("reject").run(ctx, failed)).getMessage());
        }
        assertEquals(previous.results(), out.state().results());
        assertEquals("exec-2-happy", new ScenarioStart("happy").run(ctx, runId("exec-2")).state().runId());
        assertThrows(StepFailedException.class, () -> new ScenarioStart("abandon").run(ctx, RunState.empty()));
        assertEquals("StartAbandon", ScenarioStart.stepName("abandon"));
        assertEquals("StartReject", new ScenarioStart("reject").name());
        assertEquals("x-reject-abandon", new ScenarioStart("abandon").run(ctx, runId("x-reject-happy")).state()
                .runId());
    }

    private static RunState runId(String runId) {
        return new RunState(runId, null, null, null, null, List.of());
    }

    @Test
    void rejectAndAbandonSendTheirReasonCodes() throws Exception {
        when(client.rejectApplication(eq("app-1"), eq(Date.from(TestContexts.NOW)),
                eq(ApplicationRejectionCategory.KYC), eq(ApplicationRejectionCode.KYC.IDENTITY_PROOF_NOT_VERIFIABLE)))
                .thenReturn(application(ApplicationStatus.REJECTED), application(ApplicationStatus.RECEIVED));
        when(client.abandonApplication(eq("app-1"), eq(Date.from(TestContexts.NOW)),
                eq(ApplicationAbandonCode.SELLER_WITHDREW_APPLICATION)))
                .thenReturn(application(ApplicationStatus.ABANDONED), application(ApplicationStatus.RECEIVED));

        assertEquals("REJECTED", EndApplication.reject().run(ctx, applied).message());
        assertEquals(StepResult.FAILED, EndApplication.reject().run(ctx, applied).status());
        assertEquals("ABANDONED", EndApplication.abandon().run(ctx, applied).message());
        assertEquals("application status expected ABANDONED, got RECEIVED",
                EndApplication.abandon().run(ctx, applied).message());
        assertThrows(StepFailedException.class, () -> EndApplication.reject().run(ctx, RunState.empty()));
        assertThrows(StepFailedException.class, () -> EndApplication.abandon().run(ctx, RunState.empty()));
    }

    @Test
    void rejectAndAbandonReconcileALostAnswerByGet() throws Exception {
        when(client.rejectApplication(anyString(), any(), any(), any()))
                .thenThrow(new LPGNonTransientServiceException("500"))
                .thenThrow(new LPGNonTransientServiceException("500"))
                .thenReturn(application(ApplicationStatus.REJECTED));
        when(client.abandonApplication(anyString(), any(), any()))
                .thenThrow(new LPGNonTransientServiceException("500"))
                .thenThrow(new LPGNonTransientServiceException("500"))
                .thenReturn(application(ApplicationStatus.ABANDONED));
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.REJECTED),
                application(ApplicationStatus.RECEIVED), application(ApplicationStatus.ABANDONED),
                application(ApplicationStatus.RECEIVED));

        assertTrue(EndApplication.reject().run(ctx, applied).message().startsWith("REJECTED (answer lost: "));
        assertTrue(EndApplication.reject().run(ctx, applied).message().startsWith("REJECTED (retried: "));
        assertTrue(EndApplication.abandon().run(ctx, applied).message().startsWith("ABANDONED (answer lost: "));
        assertTrue(EndApplication.abandon().run(ctx, applied).message().startsWith("ABANDONED (retried: "));
        verify(client, times(3)).rejectApplication(anyString(), any(), any(), any());
        verify(client, times(3)).abandonApplication(anyString(), any(), any());
    }

    @Test
    void theEndedChecksAreNamedForTheirScenarios() {
        assertEquals("VerifyRejected", new VerifyEnded(ApplicationStatus.REJECTED).name());
        assertEquals("VerifyAbandoned", new VerifyEnded(ApplicationStatus.ABANDONED).name());
    }

    @Test
    void verifyRejectedNeedsRejectedAndAnExpiredOffer() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.REJECTED));
        doThrow(forbidden("Resource APPLICATION has expired"))
                .when(client).getOffer("offer-1");

        Step.Outcome out = verifyRejected.run(ctx, applied);

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        assertEquals("application REJECTED; offer reads as expired", out.message());
    }

    @Test
    void aLostOfferAnswerIsReadOnceMore() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.REJECTED));
        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500)),
                forbidden("Resource APPLICATION has expired")).when(client).getOffer("offer-1");

        assertEquals("application REJECTED; offer reads as expired", verifyRejected.run(ctx, applied).message());
        verify(client, times(2)).getOffer("offer-1");

        doThrow(new LPGNonTransientServiceException("500", LpgErrors.http(500))).doReturn(Offer.builder().build())
                .when(client).getOffer("offer-1");
        assertEquals("offer: expected to read as expired (403), but it was still readable",
                verifyRejected.run(ctx, applied).message());
    }

    @Test
    void verifyRejectedFailsOnAnyOtherAnswer() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.RECEIVED),
                application(ApplicationStatus.REJECTED));
        assertEquals("application status expected REJECTED, got RECEIVED",
                verifyRejected.run(ctx, applied).message());

        when(client.getOffer("offer-1")).thenReturn(Offer.builder().build());
        assertEquals("offer: expected to read as expired (403), but it was still readable",
                verifyRejected.run(ctx, applied).message());

        doThrow(new LPGInvalidRequestException("400", LpgErrors.http(400, "{\"message\":\"nope\"}")),
                forbidden("Resource OFFER has expired"))
                .when(client).getOffer("offer-1");
        assertEquals("offer: expected to read as expired (403), got LPGInvalidRequestException"
                + " status=400 message=nope", verifyRejected.run(ctx, applied).message());
        assertEquals(StepResult.FAILED, verifyRejected.run(ctx, applied).status());
        assertThrows(StepFailedException.class, () -> verifyRejected.run(ctx, applied.withOfferId(null)));
    }

    @Test
    void verifyAbandonedNeedsAbandonedAndAnExpiredOffer() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.ABANDONED));
        doThrow(forbidden("Resource APPLICATION has expired"))
                .when(client).getOffer("offer-1");

        Step.Outcome out = verifyAbandoned.run(ctx, applied);

        assertEquals(StepResult.SUCCEEDED, out.status(), out.message());
        assertEquals("application ABANDONED; offer reads as expired", out.message());
    }

    @Test
    void verifyAbandonedFailsOnAnyOtherAnswer() throws Exception {
        when(client.getApplication("app-1")).thenReturn(application(ApplicationStatus.REJECTED),
                application(ApplicationStatus.ABANDONED));
        assertEquals("application status expected ABANDONED, got REJECTED",
                verifyAbandoned.run(ctx, applied).message());
        verify(client, never()).getOffer(anyString());

        when(client.getOffer("offer-1")).thenReturn(Offer.builder().build());
        assertEquals("offer: expected to read as expired (403), but it was still readable",
                verifyAbandoned.run(ctx, applied).message());

        doThrow(forbidden("Resource OFFER has expired")).when(client).getOffer("offer-1");
        assertEquals("offer: expected to read as expired (403), got LPGForbiddenException"
                + " status=403 message=Resource OFFER has expired", verifyAbandoned.run(ctx, applied).message());
        assertThrows(StepFailedException.class, () -> verifyAbandoned.run(ctx, applied.withOfferId(null)));
    }
}
