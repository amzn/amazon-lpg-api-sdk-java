/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.report.RunReportTest.META;
import static com.amazon.lending.uat.report.RunReportTest.failed;
import static com.amazon.lending.uat.report.RunReportTest.forTest;
import static com.amazon.lending.uat.report.RunReportTest.meta;
import static com.amazon.lending.uat.report.RunReportTest.ok;
import static com.amazon.lending.uat.report.RunReportTest.state;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StepResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

class ProblemsTest {
    /** Step | failure description | the card's title. A step before it created an offer, except before Preflight. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Preflight | Preflight failed: credentials (GetCallerIdentity: StsException status=403"
                + " code=InvalidClientTokenId requestId=r) | Your AWS access key was rejected",
        "Preflight | StsException status=403 code=UnrecognizedClientException | Your AWS access key was rejected",
        "Preflight | StsException status=403 code=SignatureDoesNotMatch | Your AWS secret key was rejected",
        "Preflight | StsException status=403 code=ExpiredToken | Your AWS credentials have expired",
        "Preflight | Preflight failed: credentials (AssumeRole: StsException status=403 code=AccessDenied)"
                + " | Your IAM user could not assume the role in your secret",
        "Preflight | StsException status=403 code=AccessDenied | AWS denied your IAM user access",
        "Preflight | IllegalArgumentException: Secret has an unknown field: x | Your secret has a problem",
        "Preflight | IllegalArgumentException: Unknown run option: uatConfig (run options: amount) | A run option or"
            + " uat.config setting was refused",
        "Preflight | IllegalArgumentException: Invalid run option: amount (must be > 0) | A run option or uat.config"
            + " setting was refused",
        "Start from id | IllegalArgumentException: Unknown option: planonly (a run from an id reads: id); nothing ran"
            + " | A run option or uat.config setting was refused",
        "ReceiveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"requestApr\"] message=Illegal"
            + " | LPG refused the apr this run sent",
        "ApproveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"accountLockRequired\"]"
            + " message=Illegal | LPG refused the accountLockRequired this run sent",
        "CreateOffer | LPGInvalidRequestException status=400 illegalArguments=[\"minApr\",\"maxApr\","
            + " \"minRepaymentRate\"] message=Illegal | Your product is priced by a repayment rate",
        "CreateOffer | LPGNonTransientServiceException status=500 message=Unable to get UCI of token"
                + " | The merchant token was not accepted",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant token is invalid"
                + " | The merchant token was not accepted",
        "CreateLoan | LPGInvalidRequestException status=400 message=merchant limit | \"Create loan\" failed",
        "LockAccountAndConfirm | LPGInvalidRequestException status=404 message=Resource Payment Account details is not"
                + " found | The test seller has no deposit account",
        "CreateCreditApproval | IOException (cause SocketTimeoutException) | The test endpoint timed out",
        "CreateLoan | LPGTransientServiceException status=429 | The test endpoint was busy (throttled)",
        "CreateLoan | LPGNonTransientServiceException status=503 | The test endpoint had a server error",
        "CreateCreditApproval | LPGForbiddenException status=403 message=Resource LOAN is in invalid ACTIVE state"
                + " | The seller still has an active loan",
        "CreateApplication | LPGForbiddenException status=403 message=Resource OFFER is in invalid OPEN state,"
                + " expected INQUIRED | The offer wasn't ready for an application",
        "InquireOffer | LPGForbiddenException status=403 message=Resource OFFER is in invalid EXPIRED state"
                + " | The offer was in the wrong state (EXPIRED)",
        "CreateLoan | LPGForbiddenException status=403 message=Resource CREDIT_APPROVAL is in invalid CLOSED state"
                + " | The credit approval was in the wrong state (CLOSED)",
        "CreateApplication | LPGForbiddenException status=403 message=Resource OFFER has expired | The offer expired",
        "ConfirmAccountLock | LPGInvalidRequestException status=404 message=Requested resource was not found in x"
                + " | LPG could not find what this run just created",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=404 message=Resource is not found"
                + " | LPG could not find what this run just created",
        "Preflight | LPGInvalidRequestException status=404 message=No route | LPG could not find the resource",
        "CreateOffer | LPGUnknownErrorException status=401 | LPG did not accept your credentials, keys or API key",
        "CreateOffer | LPGForbiddenException status=403 message=Forbidden | LPG did not accept your credentials,"
                + " keys or API key",
        "CreateOffer | LPGException (cause JOSEException) | LPG did not accept your credentials, keys or API key",
        "CreateOffer | LPGInvalidRequestException status=400 message=Request failed validation | LPG refused the"
                + " request's data",
        "InquireOffer | offer status expected INQUIRED, got OPEN | \"Inquire offer\" failed",
        "Preflight | Preflight failed: STS call (AssumeRole: SdkClientException) | AWS STS did not answer",
        "CreateOffer | LPGInvalidRequestException from STS status=400 code=Throttling | AWS STS was busy",
        "CreateOffer | IllegalStateException: AssumeRole | Your IAM user could not assume the role in your secret",
        "CreateLoan | IllegalArgumentException | \"Create loan\" failed",
        "CreateLoan | States.Timeout | The step ran out of time",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant already has an open offer"
                + " | \"Create offer\" failed"})
    void eachKnownErrorHasAPlainTitle(String step, String message, String title) {
        RunState run = "Preflight".equals(step) ? state(failed(step, message), ok("StartHappy", "x"))
                : state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"), failed(step, message));
        List<Problems.Problem> problems = Problems.of(RunReport.from(run.withFailed(), META, true));

        assertEquals(title, problems.get(problems.size() - 1).title(), problems.toString());
    }

    @Test
    void aFourOhFourIsAboutTheDataWhenTheRunHadCreatedNothingYet() {
        RunState run = state(ok("StartHappy", "x"), failed("CreateApplication",
                "LPGInvalidRequestException status=404 message=Resource is not found"), ok("Cleanup", "clean"));

        Problems.Problem p = Problems.of(RunReport.from(run.withFailed(), META, true)).get(0);

        assertEquals(FailureCategory.PARTNER_DATA, p.tag());
        assertEquals("LPG could not find the resource", p.title());
    }

    @Test
    void aProblemsJsonHasEveryKeyInOrder() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("CreateApplication", "LPGForbiddenException status=403 requestId=r-7 message=Resource OFFER is"
                        + " in invalid OPEN state, expected INQUIRED").withId("o-1"), ok("Cleanup", "clean"));

        Map<String, Object> json = Problems.of(RunReport.from(run.withFailed(), META, true)).get(0).json();

        assertEquals(List.of("tag", "title", "howToFix", "command", "why", "stillOpen", "mayBeOpen", "step", "message",
                "status", "requestId", "resourceId", "time"), List.copyOf(json.keySet()));
        assertEquals("Your data", json.get("tag"));
        assertEquals("Resource OFFER is in invalid OPEN state, expected INQUIRED", json.get("message"));
        assertEquals("403", json.get("status"));
        assertEquals("r-7", json.get("requestId"));
        assertEquals("o-1", json.get("resourceId"));
        assertEquals("2026-10-12T10:00:20Z", json.get("time"));
        assertEquals("Create application", json.get("step"));
        assertEquals("", json.get("command"));
        assertEquals(List.of(), json.get("stillOpen"));
    }

    @Test
    void anErrorLineLeavesOutWhatItLacks() {
        assertEquals("x · HTTP 500 · request id r", new Problems.Error("x", "500", "r").line());
        assertEquals("x · request id r", new Problems.Error("x", "", "r").line());
        assertEquals("x", Problems.Error.of("x").line());
        assertEquals("outcome unknown after a retry: LPGNonTransientServiceException · HTTP 500 · request id r-1",
                Problems.Error.of("CreateOffer", "outcome unknown after a retry (LPGNonTransientServiceException"
                        + " status=500 requestId=r-1, then LPGNonTransientServiceException status=503 requestId=r-2); an"
                        + " offer may exist").line(), "the comma before \"then\" is not the request id's");
        assertEquals("Preflight failed: LPG call: Internal server error · HTTP 500 · request id r", Problems.Error.of(
                "Preflight failed: LPG call (LPGNonTransientServiceException status=500 requestId=r message=Internal"
                        + " server error)").line());
        assertEquals("LPGForbiddenException · HTTP 403", Problems.Error.of("LPGForbiddenException status=403")
                .line());
    }

    @Test
    void aStoppedRunsCardSaysWhyAndWhatMayBeOpen() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                ok("CreateCreditApproval", "ACTIVE").withId("ca-1"), failed("WaitAfterCreditApproval",
                        "execution ABORTED"));

        List<Problems.Problem> problems = Problems.of(RunReport.from(run.withFailed(), META, true));

        assertEquals(1, problems.size(), "the stop is the cleanup card, not a failure card");
        Problems.Problem p = problems.get(0);
        assertEquals(FailureCategory.CLEANUP_NEEDED, p.tag());
        assertEquals("Some test resources may still be open on seller #1", p.title());
        assertEquals("The run was stopped (ABORTED) during \"Wait for the credit approval to settle\", before its"
                + " cleanup ran.", p.why());
        assertEquals(List.of("Credit approval ca-1", "Offer o-1"), p.mayBeOpen());
        assertEquals("./uat.sh cleanup run-1", p.command());
    }

    @Test
    void theAccountLockTestNamesItsScenarioInWords() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("LockAccountAndConfirm", "LPGNonTransientServiceException status=500"));
        RunState all = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("CreateLoan", "LPGNonTransientServiceException status=500"));

        Problems.Problem lock = Problems.of(RunReport.from(run.withFailed(), forTest("account-lock", Map.of()), true))
                .get(0);
        List<Problems.Problem> multi = Problems.of(RunReport.from(all.withFailed(), forTest("all", Map.of()), true));

        assertEquals("Cleanup did not run for the account-lock test.", lock.why());
        assertEquals("Cleanup did not run for the happy path scenario.", multi.get(0).why());
        assertEquals("Create loan, Happy path", multi.get(1).step());
        assertTrue(multi.get(1).howToFix().endsWith(Problems.CLEANUP_FIRST), multi.get(1).howToFix());
    }

    @Test
    void theRequestedLineNamesTheInputAndTheCleanup() {
        RunState clean = state(ok("StartHappy", "x"), failed("CreateLoan", "failAfterStep requested (ACTIVE)"),
                ok("Cleanup", "clean"));
        RunState lost = state(ok("StartHappy", "x"), failed("CreateLoan", "loseAnswerAfterStep requested (ACTIVE)"),
                failed("Cleanup.closeLoan", "LPGNonTransientServiceException status=500"),
                failed("Cleanup", "1 cleanup action(s) failed"));

        RunReport ok = RunReport.from(clean.withFailed(), META, true);
        RunReport notOk = RunReport.from(lost.withFailed().withCleanupFailed(true), META, true);

        assertEquals(Optional.of("This failure was requested by failAfterStep; cleanup ended clean."),
                Problems.requested(ok));
        assertEquals(List.of(), Problems.of(ok));
        assertEquals(Optional.of("This failure was requested by loseAnswerAfterStep; cleanup did not end clean (see"
                + " below)."), Problems.requested(notOk));
        assertEquals(List.of(FailureCategory.CLEANUP_NEEDED), Problems.of(notOk).stream().map(Problems.Problem::tag).toList());
        assertEquals(Optional.empty(), Problems.requested(RunReport.from(RunReportTest.green(), META)));
        assertTrue(Problems.of(notOk).get(0).howToFix().startsWith(Problems.SERVER_ERRORS + "Run the command below"),
                "every call got a 5xx: " + Problems.of(notOk).get(0).howToFix());
    }

    @Test
    void aCleanupCardSaysToWaitOnlyWhenEveryFailedActionGotAServerError() {
        RunState mixed = state(ok("StartHappy", "x"), failed("CreateLoan", "loseAnswerAfterStep requested (ACTIVE)"),
                failed("Cleanup.closeLoan", "LPGNonTransientServiceException status=500"),
                failed("Cleanup.abandonApplication", "LPGForbiddenException status=403 message=x"),
                failed("Cleanup", "2 cleanup action(s) failed"));

        String howToFix = Problems.of(RunReport.from(mixed.withFailed().withCleanupFailed(true), META, true)).get(0)
                .howToFix();

        assertTrue(howToFix.startsWith("Run the command below"), howToFix);
        RunState busy = state(ok("StartHappy", "x"), failed("CreateLoan", "loseAnswerAfterStep requested (ACTIVE)"),
                failed("Cleanup.closeLoan", "LPGNonTransientServiceException status=429").withId("l-1"),
                failed("Cleanup.verifyLoan", "loan=ACTIVE still open").withId("l-1"),
                failed("Cleanup", "1 cleanup action(s) failed"));
        assertTrue(Problems.of(RunReport.from(busy.withFailed().withCleanupFailed(true), META, true)).get(0).howToFix()
                .startsWith(Problems.SERVER_ERRORS), "a throttled call, and the check that read the loan still open");
        // A check whose own read got a 5xx is a call.
        RunState readDown = state(ok("StartHappy", "x"), ok("Cleanup.closeLoan", "ACTIVE -> CLOSED").withId("l-1"),
                failed("Cleanup.verifyLoan", "LPGNonTransientServiceException status=503").withId("l-1"),
                failed("Cleanup", "1 cleanup action(s) failed"));
        assertTrue(Problems.of(RunReport.from(readDown.withCleanupFailed(true), META, false)).get(0).howToFix()
                .startsWith(Problems.SERVER_ERRORS), "a check whose read got a 5xx");
    }

    @Test
    void aCleanupRunsCardFallsBackToItsOwnRow() {
        RunState noIds = state(failed("CleanupOnly", "no ids to clean")).withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(noIds, meta("c-1", true, null, null), false)).get(0);

        assertEquals("no ids to clean", p.error().message());
        assertEquals("Close and check the ids given", p.step());
        assertEquals("Cleanup stopped before it closed anything", p.title(), "nothing is known to be open");
        assertEquals("", p.command(), "the same input would fail the same way");
        assertTrue(p.howToFix().startsWith("Check the ids it was given"), p.howToFix());
    }

    @Test
    void onlyWhatThisScenarioCreatedBeforeTheFailureMakesAFourOhFourAmazons() {
        String notFound = "LPGInvalidRequestException status=404 message=Resource is not found";
        RunState otherScenario = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                ok("Cleanup", "clean"), ok("StartReject", "x"), failed("CreateOffer", notFound), ok("Cleanup", "clean"));
        RunState skipped = state(ok("StartHappy", "x"), RunReportTest.skipped("CreateOffer", "given"),
                failed("InquireOffer", notFound), ok("Cleanup", "clean"));
        RunState after = state(ok("StartHappy", "x"), failed("InquireOffer", notFound),
                ok("CreateApplication", "CREATED").withId("a-1"), ok("Cleanup", "clean"));

        for (RunState run : List.of(otherScenario, skipped, after)) {
            List<Problems.Problem> problems = Problems.of(RunReport.from(run.withFailed(), meta("r", false, "all",
                    null), true));
            assertEquals(FailureCategory.PARTNER_DATA, problems.get(problems.size() - 1).tag(), problems.toString());
        }
    }

    @Test
    void aRunStoppedBeforeItCreatedAnythingStillNeedsItsCleanup() {
        RunState run = state(ok("Preflight", "ok"), ok("StartHappy", "x"), failed("CreateOffer", "execution ABORTED"));

        List<Problems.Problem> problems = Problems.of(RunReport.from(run.withFailed(), META, true));

        assertEquals(List.of(FailureCategory.CLEANUP_NEEDED), problems.stream().map(Problems.Problem::tag).toList(),
                "a stop can land mid-call, so the card stays");
        assertEquals(List.of(), problems.get(0).mayBeOpen());
    }

    @Test
    void aCleanupCardShowsAnActionsLpgErrorBeforeItsOwnWords() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("Cleanup.offer", "seller not reusable: send Amazon Lending offerId=o-1").withId("o-1"),
                failed("Cleanup.closeLoan", "LPGNonTransientServiceException status=500 requestId=r-9 message=down")
                        .withId("l-1"), failed("Cleanup", "2 cleanup action(s) failed")).withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(run, META, false)).get(0);

        assertEquals("down · HTTP 500 · request id r-9", p.error().line());
        assertEquals("Close loan", p.step());
    }

    private static final String PRODUCT_MISSING = "outcome unknown after a retry (LPGNonTransientServiceException status=500 requestId=r-1 message=Product Definition not found for partner code :P, product code: X, currency code: USD, then LPGNonTransientServiceException status=500 requestId=r-2 message=Product Definition not found for partner code :P, product code: X, currency code: USD); an offer may exist, holding the seller until it expires";
    private static final String TOKEN = "outcome unknown after a retry (LPGNonTransientServiceException status=500 requestId=r-3 message=Invalid token format, then LPGNonTransientServiceException status=500 requestId=r-4 message=Invalid token format); an offer may exist, holding the seller until it expires";
    private static final String MARKETPLACE = "Preflight failed: LPG call (LPGInvalidRequestException status=400 requestId=r-5 illegalArguments=[\"offerId\"] message=Resource ID belongs to a EUAmazon marketplace (country DE), which is not served by this USAmazon endpoint.)";

    @Test
    void partnerMistakesLpgAnswersWith500AreYourSetupWithWhatToCheck() {
        RunState product = state(ok("Preflight", "ok"), ok("StartHappy", "x"), failed("CreateOffer", PRODUCT_MISSING),
                ok("Cleanup.verify", "nothing to verify"), ok("Cleanup", "clean"));
        RunState token = state(ok("Preflight", "ok"), ok("StartHappy", "x"), failed("CreateOffer", TOKEN),
                ok("Cleanup", "clean"));

        Problems.Problem p = Problems.of(RunReport.from(product.withFailed(), META, true)).get(0);
        Problems.Problem t = Problems.of(RunReport.from(token.withFailed(), meta("r", false, null,
                Map.of("merchantIndex", 2)), true)).get(0);

        assertEquals(FailureCategory.PARTNER_SETUP, p.tag());
        assertEquals("LPG does not know your product in this currency", p.title());
        assertTrue(p.howToFix().startsWith("LPG has no product with this product code and currency"), p.howToFix());
        assertEquals("Product Definition not found for partner code :P, product code: X, currency code: USD · HTTP 500"
                + " · request id r-1", p.error().line(), "the first answer only, a definite one");
        assertEquals(FailureCategory.PARTNER_SETUP, t.tag());
        assertEquals("LPG could not read the merchant token", t.title());
        assertTrue(t.howToFix().startsWith("LPG could not read the merchant token at merchantIndex 2 as a token"),
                t.howToFix());
        assertFalse(p.howToFix().contains("retry") || t.howToFix().contains("retry"));
    }

    @Test
    void aMarketplaceTheEndpointDoesNotServeNamesNoFieldThePartnerNeverSent() {
        RunState run = state(failed("Preflight", MARKETPLACE), ok("StartHappy", "x"), ok("Cleanup", "clean"));

        Problems.Problem p = Problems.of(RunReport.from(run.withFailed(), META, true)).get(0);

        assertEquals(FailureCategory.PARTNER_SETUP, p.tag());
        assertEquals("Your marketplace and the endpoint do not match", p.title());
        assertTrue(p.howToFix().startsWith("Your marketplace and the endpoint do not match"), p.howToFix());
        assertEquals("Preflight failed: LPG call: Resource ID belongs to a EUAmazon marketplace (country DE), which is"
                + " not served by this USAmazon endpoint. · HTTP 400 · request id r-5", p.error().line());
        assertFalse(p.toString().contains("offerId"), p.toString());
        assertEquals("illegalArguments=[\"amount\"] message=bad · HTTP 400", Problems.Error.of("CreateOffer",
                "LPGInvalidRequestException status=400 illegalArguments=[\"amount\"] message=bad").line(),
                "only Preflight's probe is dropped");
    }

    @Test
    void anOlderReportGetsTodaysHints() {
        RunReport.Row row = new RunReport.Row("CreateOffer", StepResult.FAILED, new RunReport.Detail(1, "", TOKEN, "",
                "an old retry-later hint"), "happy");
        RunReport report = new RunReport(META, RunReport.FAILED, java.util.Optional.of(row), new RunReport.Rows(
                List.of(row), List.of()), List.of(new RunReport.Scenario("happy", RunReport.FAILED, 0, 0, 1, 1)),
                new RunReport.Evidence(List.of(), List.of()));

        assertTrue(Problems.of(report).get(0).howToFix().startsWith("LPG could not read the merchant token at"
                + " merchantIndex 1"), "the stored hint is not used");
        RunReport.Row stuck = new RunReport.Row("Cleanup.closeLoan", StepResult.FAILED, new RunReport.Detail(1, "l-1",
                "LPGForbiddenException status=403 message=Resource LOAN is in invalid ACTIVE state", "",
                "an old hint"), "happy");
        RunReport cleanup = new RunReport(META, RunReport.CLEANUP_FAILED, Optional.empty(), new RunReport.Rows(
                List.of(), List.of(stuck)), List.of(new RunReport.Scenario("happy", RunReport.CLEANUP_FAILED, 0, 0, 0,
                1)), new RunReport.Evidence(List.of(), List.of()));
        assertFalse(Problems.of(cleanup).get(0).howToFix().contains("an old hint"), "nor a cleanup row's");
    }

    @Test
    void aRequestedFailureWhoseCleanupNeverRanSaysSo() {
        RunState noCleanup = state(ok("StartHappy", "x"), failed("CreateLoan", "failAfterStep requested (ACTIVE)"));
        RunState beforeAnything = state(ok("StartHappy", "x"), failed("InquireOffer", "failAfterStep requested (x)"));

        assertEquals(java.util.Optional.of("This failure was requested by failAfterStep; cleanup did not end clean (see"
                + " below)."), Problems.requested(RunReport.from(noCleanup.withFailed(), META, true)),
                "the loan it made is still open");
        assertEquals(java.util.Optional.of("This failure was requested by failAfterStep."), Problems.requested(
                RunReport.from(beforeAnything.withFailed(), META, true)));
    }

    /** failAfterStep, loseAnswerAfterStep, a timeout or an unknown outcome fail a create that may have made it. */
    @Test
    void aCreateThatFailedAfterItsCallIsListedAsMaybeOpen() {
        RunState forced = state(ok("StartHappy", "x"), ok("CreateCreditApproval", "ACTIVE").withId("ca-1"),
                failed("CreateLoan", "failAfterStep requested (ACTIVE)").withId("l-1"));
        RunState lost = state(ok("StartHappy", "x"), failed("CreateOffer", "outcome unknown after a retry (x)"));
        RunState definite = state(ok("StartHappy", "x"), failed("CreateOffer", TOKEN));
        RunState timedOut = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("CreateApplication", "IOException (cause SocketTimeoutException)"));
        RunState refused = state(ok("StartHappy", "x"), failed("CreateOffer",
                "LPGInvalidRequestException status=400 message=bad"));

        Problems.Problem p = Problems.of(RunReport.from(forced.withFailed(), META, true)).stream()
                .filter(x -> x.tag() == FailureCategory.CLEANUP_NEEDED).findFirst().orElseThrow();
        Problems.Problem q = Problems.of(RunReport.from(lost.withFailed(), META, true)).stream()
                .filter(x -> x.tag() == FailureCategory.CLEANUP_NEEDED).findFirst().orElseThrow();

        assertEquals(List.of("Loan l-1", "Credit approval ca-1"), p.mayBeOpen());
        assertEquals(List.of("Offer (id not recorded)"), q.mayBeOpen());
        assertTrue(Problems.of(RunReport.from(refused.withFailed(), META, true)).stream()
                .noneMatch(x -> x.tag() == FailureCategory.CLEANUP_NEEDED), "a refused create made nothing");
        assertEquals(List.of("Application (id not recorded)", "Offer o-1"), Problems.of(RunReport.from(
                timedOut.withFailed(), META, true)).stream().filter(x -> x.tag() == FailureCategory.CLEANUP_NEEDED).findFirst()
                .orElseThrow().mayBeOpen(), "a create that got no answer may have made it");
        assertTrue(Problems.of(RunReport.from(definite.withFailed(), META, true)).stream()
                .noneMatch(x -> x.tag() == FailureCategory.CLEANUP_NEEDED), "LPG's definite 500 made nothing");
    }

    /** Cleanup writes a check that read the resource open as {@code loan=ACTIVE still open}. */
    @Test
    void stillOpenShowsTheStateTheCheckReadNotTheClosesAnswer() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateLoan", "ACTIVE").withId("l-1"),
                ok("Cleanup.closeLoan", "ACTIVE -> CLOSED").withId("l-1"),
                failed("Cleanup.verifyLoan", "loan=ACTIVE still open").withId("l-1"), failed("Cleanup", "1 failed"))
                .withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(run, META, false)).get(0);

        assertEquals(List.of("Loan l-1 (ACTIVE)"), p.stillOpen());
        assertEquals(Problems.Error.NONE, p.error(), "the check's reading is in the list, not the error line");
        assertFalse(p.howToFix().startsWith(Problems.SERVER_ERRORS), "only a reading failed: no call got a 5xx");
    }

    @Test
    void anStsServerErrorIsAmazonsSideAndSaysRetry() {
        RunState run = state(ok("StartHappy", "x"), failed("CreateOffer",
                "LPGTransientServiceException from STS status=503"), ok("Cleanup", "clean"));

        Problems.Problem p = Problems.of(RunReport.from(run.withFailed(), META, true)).get(0);

        assertEquals(FailureCategory.AMAZON_SIDE, p.tag());
        assertEquals(FailureCategory.AMAZON_SIDE.action(), p.howToFix(), "the card's tag and its fix agree");
    }

    @Test
    void stillOpenListsEachScenariosResourcesApart() {
        RunState all = state(ok("StartHappy", "x"), ok("CreateApplication", "CREATED").withId("a-happy"),
                failed("Cleanup.verifyApplication", "application=APPROVED still open").withId("a-happy"),
                failed("Cleanup", "1 failed"), ok("StartReject", "x"), ok("CreateApplication", "CREATED")
                        .withId("a-reject"), failed("Cleanup.verifyApplication",
                        "application=RECEIVED still open").withId("a-reject"), failed("Cleanup", "1 failed")).withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(all, meta("r", false, "all", null), false)).get(0);

        assertEquals(List.of("Application a-happy (APPROVED)", "Application a-reject (RECEIVED)"), p.stillOpen());
    }

    @Test
    void aRetryWhoseFirstTryTimedOutShowsTheTimeout() {
        assertEquals("No answer in time (outcome unknown after a retry (IOException (cause SocketTimeoutException)))",
                Problems.Error.of("CreateOffer", "outcome unknown after a retry (IOException (cause"
                        + " SocketTimeoutException), then LPGNonTransientServiceException status=500 requestId=r-2"
                        + " message=Internal server error); an offer may exist").line());
        assertEquals("outcome unknown: the send failed (SocketException)", Problems.Error.of("CreateOffer",
                "outcome unknown: the send failed (SocketException), then the GET (x)").line(), "brackets balance");
        assertEquals("No answer in time (outcome unknown after a retry (IOException (cause SocketTimeoutException)))",
                Problems.Error.of("CreateOffer", "outcome unknown after a retry (IOException (cause"
                        + " SocketTimeoutException").line(), "a message cut off before its brackets close");
        assertEquals("LPG said: a) b", Problems.Error.of("LPG said: a) b").line(), "a stray closer is kept as said");
    }

    @Test
    void aPreflightProbeFieldWithoutAMessageIsDropped() {
        assertFalse(Problems.Error.of("Preflight", "Preflight failed: LPG call (LPGInvalidRequestException status=400"
                + " requestId=r illegalArguments=[\"offerId\"])").line().contains("offerId"));
    }

    @Test
    void theMerchantIndexIsFilledInTheRowsHintToo() {
        RunState token = state(ok("StartHappy", "x"), failed("CreateOffer", TOKEN), ok("Cleanup", "clean"));

        RunReport report = RunReport.from(token.withFailed(), meta("r", false, null, Map.of("merchantIndex", 2)), true);

        assertTrue(report.failure().orElseThrow().hint().contains("at merchantIndex 2 as a token"),
                report.failure().orElseThrow().hint());
        assertTrue(RunReport.from(token.withFailed(), meta("r", false, null, null), true).failure().orElseThrow().hint().contains(
                "at merchantIndex 0 as a token"), "no merchantIndex is seller 0");
    }

    @Test
    void anActiveLoanCardWithNoHintSaysWhatToRun() {
        RunState run = state(ok("StartHappy", "x"), failed("CreateCreditApproval",
                "LPGInvalidRequestException status=400 message=Resource LOAN is in invalid ACTIVE state"),
                ok("Cleanup", "clean"));

        Problems.Problem p = Problems.of(RunReport.from(run.withFailed(), meta("r-2", false, null, null), true)).get(0);

        assertEquals(FailureCategory.CLEANUP_NEEDED, p.tag());
        assertTrue(p.howToFix().startsWith(ErrorHints.ACTIVE_LOAN), p.howToFix());
    }

    @Test
    void anOutcomeUnknownCreateSaysItMayExist() {
        String lost = "outcome unknown after a retry (LPGNonTransientServiceException status=500 requestId=r-1"
                + " message=Internal, then LPGNonTransientServiceException status=500 requestId=r-2 message=Internal)";
        RunState offer = state(ok("StartHappy", "x"), failed("CreateOffer", lost), ok("Cleanup", "clean"));
        RunState app = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("CreateApplication", lost), ok("Cleanup", "clean"));

        Problems.Problem o = Problems.of(RunReport.from(offer.withFailed(), META, true)).get(0);
        Problems.Problem a = Problems.of(RunReport.from(app.withFailed(), META, true)).get(0);

        assertTrue(o.howToFix().startsWith("LPG may have created the offer without answering: it ends when it"
                + " expires, and a new run can still make its own offer, so rerun (if LPG refuses it"), o.howToFix());
        assertTrue(a.howToFix().startsWith("LPG may have created the application without answering, and the run has"
                + " no id"), a.howToFix());
        RunState ca = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"), failed(
                "CreateCreditApproval", ErrorHints.ANSWER_LOST + "LPGNonTransientServiceException status=500), the"
                + " application reads CLOSED, and creating again failed (LPGInvalidRequestException status=400"
                + " illegalArguments=[\"apr\"])"), ok("Cleanup", "clean"));
        Problems.Problem c = Problems.of(RunReport.from(ca.withFailed(), META, true)).get(0);
        assertTrue(c.howToFix().startsWith("LPG may have created the credit approval without answering, and cleanup"
                + " finds it through its application: check that the cleanup ended CLEAN"), c.howToFix());
        RunState reset = state(ok("StartHappy", "x"), failed("CreateOffer", "outcome unknown after a retry"
                + " (IOException (cause SocketException), then IOException (cause SocketException))"), ok("Cleanup",
                "clean"));
        assertTrue(Problems.of(RunReport.from(reset.withFailed(), META, true)).get(0).howToFix().startsWith("LPG may"
                + " have created the offer"), "a connection reset, as a timeout");
    }

    @Test
    void aStopAfterItsCleanupSaysSo() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"), ok("Cleanup", "clean"),
                failed("Cleanup", "execution ABORTED"));

        List<Problems.Problem> problems = Problems.of(RunReport.from(run.withFailed(), META, true));

        assertEquals(1, problems.size(), problems.toString());
        assertEquals("The run was stopped (ABORTED)", problems.get(0).title());
        assertTrue(problems.get(0).howToFix().startsWith("Its cleanup had already run"), problems.get(0).howToFix());
    }

    @Test
    void aStopDuringCleanupIsNotItsResult() {
        RunState run = state(ok("StartHappy", "x"), ok("CreateOffer", "OPEN").withId("o-1"),
                failed("Cleanup", "execution TIMED_OUT"));

        RunReport report = RunReport.from(run.withFailed(), META, true);
        Problems.Problem p = Problems.of(report).get(0);

        assertEquals(Optional.empty(), Problems.cleanupResult(report, "happy"));
        assertEquals(FailureCategory.CLEANUP_NEEDED, p.tag());
        assertEquals(List.of("Offer o-1"), p.mayBeOpen());
        assertTrue(p.why().endsWith("before its cleanup finished."), p.why());
    }

    /** A cleanup run is given ids, not a seller: its card names none. */
    @Test
    void aCleanupRunsCardNamesNoSeller() {
        RunState stuck = state(failed("Cleanup.closeLoan", "LPGForbiddenException status=403 message=x").withId("l-1"),
                failed("Cleanup.verifyLoan", "loan=ACTIVE still open").withId("l-1"), failed("CleanupOnly",
                "loan still open")).withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(stuck, meta("c-2", true, null, null), false)).get(0);

        assertEquals("Some test resources are still open on the seller", p.title());
    }

    /** A lock no id names is cleaned up by its application: the card says so, and says what to do once. */
    @Test
    void aLockNoIdNamesIsNotCalledByItsApplicationsIdAndTheCardSaysOneThing() {
        RunState run = state(ok("StartHappy", "x"), ok("ApproveApplication", "APPROVED")
                .withId("amzn1.lending.application.us.a1"), failed("Cleanup.unlockAccount", "seller not reusable: run"
                + " cleanupOnly again, or send Amazon Lending applicationId=a1 (an account lock may be held, and no"
                + " account lock id names it)")
                .withId("amzn1.lending.application.us.a1"), failed("Cleanup", "1 cleanup action(s) failed"))
                .withCleanupFailed(true);

        Problems.Problem p = Problems.of(RunReport.from(run, META, false)).get(0);

        assertEquals(List.of("Account lock (no lock id known) of application amzn1.lending.application.us.a1"
                + " (unknown, it could not be read)"), p.stillOpen());
        assertFalse(p.howToFix().contains(ErrorHints.NOT_REUSABLE), p.howToFix());
    }
}
