/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.config.FakeSecrets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

class ErrorHintsTest {
    @ParameterizedTest(name = "{0}: {2}")
    @CsvSource(delimiter = '|', value = {
        "Preflight | Preflight failed: credentials (StsException status=403 InvalidClientTokenId) | CREDENTIALS",
        "CreateOffer | IllegalStateException: AssumeRole | CREDENTIALS",
        "CreateOffer | LPGNonTransientServiceException status=500 message=Unable to get UCI of token | TOKEN_STAGE",
        // Messages the test endpoint returns for a malformed token and for a marketplace it does not serve.
        "CreateOffer | LPGNonTransientServiceException status=500 message=Invalid token format | TOKEN_FORMAT",
        "InquireOffer | LPGNonTransientServiceException status=500 message=Invalid token format | SERVER_ERROR",
        "CreateCreditApproval | LPGForbiddenException status=403 message=Resource LOAN is in invalid ACTIVE state"
            + " | ACTIVE_LOAN",
        "CreateOffer | LPGNonTransientServiceException status=500 message=Product Definition not found for partner"
            + " code :P | PRODUCT_UNKNOWN",
        "Preflight | Preflight failed: LPG call (LPGInvalidRequestException status=400 message=Resource ID belongs to"
            + " a EUAmazon marketplace (country DE), which is not served by this USAmazon endpoint.)"
            + " | MARKETPLACE_ENDPOINT",
        "Cleanup.closeLoan | LPGInvalidRequestException status=400 message=Requested resource was not found in the"
            + " store | SYNC_DELAY",
        "Cleanup.closeCreditApproval | LPGForbiddenException status=403 message=LOAN is in invalid ACTIVE state"
            + " | SYNC_DELAY",
        "CreateLoan | LPGInvalidRequestException status=400 message=Requested resource was not found in the"
            + " store | RECORD_INCONSISTENT",
        "CleanupOnly | LPGForbiddenException status=403 message=LOAN is in invalid ACTIVE state | SYNC_DELAY",
        "LockAccountAndConfirm | LPGInvalidRequestException status=400 message=Resource Payment Account details is"
            + " not found | NO_DEPOSIT_METHOD",
        "LockAccountAndConfirm | LPGInvalidRequestException status=404 message=Resource Payment Account details is"
            + " not found | NO_DEPOSIT_METHOD",
        "InquireOffer | LPGForbiddenException status=403 message=Resource OFFER has expired | OFFER_EXPIRED",
        "ReportLoanData | LPGInvalidRequestException status=400 illegalArguments=[\"loanDataReportingFrequency\"]"
            + " | REPORTING",
        "CreateOffer | LPGInvalidRequestException status=400 message=Request failed validation | OFFER_VALIDATION",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant token is invalid | TOKEN_STAGE",
        "CreateOffer | LPGInvalidRequestException status=400 message=Invalid merchant token | TOKEN_STAGE",
        "ReportLoanData | SocketTimeoutException | TIMEOUT",
        "Preflight | Preflight failed: LPG call (IOException (cause JOSEException)) | KEYS",
        "Preflight | Preflight failed: LPG rejected the call (LPGForbiddenException status=403 message=Forbidden)"
            + " | ALLOWLIST",
        "CreateOffer | LPGForbiddenException status=403 | ALLOWLIST",
        "CreateCreditApproval | LPGNonTransientServiceException status=500 requestId=abc message=Internal server"
            + " error | SERVER_ERROR",
        "Cleanup.findLoan | seller not reusable: run cleanupOnly again, or send Amazon Lending creditApprovalId=ca-1 (x)"
            + " | NOT_REUSABLE",
        "CreateCreditApproval | execution ABORTED | STOPPED",
        "CreateLoan | LPGInvalidRequestException status=400 message=Illegal argument(s) from the client"
            + " | ACTIVE_LOAN",
        "CreateCreditApproval | IOException (cause SocketTimeoutException) | TIMEOUT_CREATED",
        "CreateLoan | SocketTimeoutException | TIMEOUT_CREATED",
        "CreateLoan | LPGInvalidRequestException status=400 (retried: SocketTimeoutException) | TIMEOUT_CREATED",
        "Preflight | Preflight failed: STS call (AssumeRole: StsException status=503) | SERVER_ERROR",
        "CreateOffer | LPGForbiddenException from STS status=403 | CREDENTIALS",
        // STS busy is Amazon's side, as FailureCategory says: a retry, not a key check.
        "CreateOffer | LPGTransientServiceException from STS status=503 | SERVER_ERROR",
        "ReportLoanData | States.Timeout | TIMEOUT",
        "CreateLoan | States.Timeout | TIMEOUT_CREATED",
        "ReportLoanData | LPGInvalidRequestException status=400 message=period overlap (retried: SocketException)"
            + " | TIMEOUT",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"apr\"] (retried: SocketException)"
            + " | TIMEOUT_CREATED",
        "CreateOffer | LPGThrottlingException from STS status=429 | SERVER_ERROR",
        "CreateOffer | LPGInvalidRequestException from STS status=400 code=Throttling | SERVER_ERROR",
        "CreateOffer | LPGForbiddenException status=403 message=The request signature we calculated does not match"
            + " | CREDENTIALS",
        "CreateOffer | LPGNonTransientServiceException status=503 | SERVER_ERROR",
        "CreateOffer | LPGNonTransientServiceException status=429 | SERVER_ERROR",
        "CreateOffer | LPGNonTransientServiceException status=502 | SERVER_ERROR",
        "CreateOffer | LPGNonTransientServiceException status=504 | SERVER_ERROR",
        "Cleanup.closeLoan | IOException (cause SocketTimeoutException) | CLEANUP_UNFINISHED",
        "CreateOffer | LPGInvalidRequestException status=400 illegalArguments=[\"minRepaymentRate\","
            + " \"maxRepaymentRate\"] message=Illegal argument(s) from the client | REPAYMENT_RATE",
        "ApproveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"accountLockRequired\"]"
            + " message=Illegal | LOCK_NOT_ALLOWED",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"productCode\"] message=Illegal"
            + " | ONE_LOAN",
        "ReportLoanData | LPGInvalidRequestException status=400 illegalArguments=[\"interval overlaps\"]"
            + " message=Illegal | REPORTED_ALREADY",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 illegalArguments=[\"Product validation"
            + " failed: RepaymentFrequencyMustBeAllowed\"] message=Illegal | REPAYMENT_RULES",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 illegalArguments=[\"totalAmountDue\"]"
            + " message=Repayment amount exceeds credit approval threshold for loan 1 | THREE_PAR_SCHEDULE",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 message=Repayment amount exceeds credit"
            + " approval threshold for loan 1 | THREE_PAR_SCHEDULE",
        "CreateRepaymentSchedule | outcome unknown after a retry (IOException (cause SocketTimeoutException), then"
            + " LPGInvalidRequestException status=400 message=Repayment amount exceeds credit approval threshold for"
            + " loan 1) | TIMEOUT",
        "ApproveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"automatedRepaymentsEnabled\"]"
            + " message=Illegal | THREE_PAR_OFFER",
        "ReceiveApplication | LPGInvalidRequestException status=400 message=Illegal argument(s) from the client"
            + " | ONE_THREE_PAR_LOAN",
        "ReceiveApplication | LPGInvalidRequestException status=400 message=jose decrypt failed | KEYS",
        "ReceiveApplication | outcome unknown: the send failed (LPGInvalidRequestException status=400), then the GET"
            + " (SocketTimeoutException) | TIMEOUT"})
    void eachKnownFailureGetsItsHint(String step, String message, String hint) throws ReflectiveOperationException {
        assertEquals(ErrorHints.class.getDeclaredField(hint).get(null), ErrorHints.hint(step, message));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
        "CreateCreditApproval | credit approval status expected ACTIVE, got X",
        "CreateOffer | LPGInvalidRequestException status=400 message=Odd",
        "ConfirmApplication | LPGForbiddenException status=403 message=Resource CREDIT_APPROVAL has expired",
        "InquireOffer | LPGInvalidRequestException status=400 message=Merchant ok",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant ok",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"matureOn\"] message=Illegal",
        "CreateCreditApproval | LPGInvalidRequestException status=400 illegalArguments=[\"productCode\"]",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 illegalArguments=[\"period overlap\"]",
        "PayInstallment | LPGInvalidRequestException status=400 message=Repayment amount exceeds credit approval"
            + " threshold for loan 1",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=409 message=Repayment amount exceeds credit"
            + " approval threshold for loan 1",
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 illegalArguments=[\"totalAmountDue\"]",
        "CreateOffer | LPGInvalidRequestException status=400 message=Product validation failed",
        "Preflight | IllegalArgumentException: Invalid run option: failAfterStep (one of VerifyRejected, x)",
        "ApproveApplication | lock problem (refused: LPGInvalidRequestException status=400 illegalArguments="
            + "[\"apr\"]; GET shows it done)",
        "ApproveApplication | lock problem (retried: LPGInvalidRequestException status=400 illegalArguments="
            + "[\"apr\"]; GET shows it done)",
        "ReceiveApplication | LPGInvalidRequestException status=400 message=Product validation failed",
        "Cleanup.closeLoan | LPGInvalidRequestException status=400 illegalArguments=[\"apr\"]",
        "NULL | LPGInvalidRequestException status=400 message=Request failed validation",
        "CreateLoan | failAfterStep requested (ACTIVE (retried: SocketTimeoutException))",
        "CreateCreditApproval | loseAnswerAfterStep requested (ACTIVE (retried: SocketTimeoutException))",
        "Start from id | IllegalArgumentException: Unknown option: read (a run from an id reads: id); nothing ran",
        "Preflight | IllegalArgumentException: Unknown run option: amount (run options: scenario)",
        "Start from id | IllegalArgumentException: Unknown option: amount (a run from an id reads: id); nothing ran",
        // What a Lambda from before the run settings said: no stack of the first public release can.
        "Preflight | IllegalArgumentException: Unknown run option: uatConfig (run options: amount, apr)",
        "Start from id | IllegalArgumentException: Unknown option: uatConfig (a run from an id reads: id); nothing ran",
        "CreateOffer | NULL"})
    void unknownFailuresGetNoHint(String step, String message) {
        assertEquals("", ErrorHints.hint(step, message));
    }

    /** LPG's field, and the run setting a partner changes for it. */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(delimiter = '|', value = {
        "ReceiveApplication | requestApr | apr",
        "ApproveApplication | approvedApr | apr",
        "ApproveApplication | approvedInterest | apr",
        "CreateCreditApproval | apr | apr",
        "CreateOffer | minAmount | amount",
        "ApproveApplication | approvedTerm | term",
        "ReceiveApplication | requestTermUnit | termUnit",
        "CreateCreditApproval | processingFee | processingFee",
        "CreateLoan | amount | amount",
        "CreateOffer | maxAmount | amount",
        "ReceiveApplication | requestAmount | amount",
        "ApproveApplication | approvedAmount | amount",
        "CreateOffer | minApr | apr",
        "CreateOffer | maxApr | apr",
        "CreateLoan | interest | apr",
        "CreateOffer | minInterest | apr",
        "CreateOffer | maxInterest | apr",
        "ReceiveApplication | requestInterest | apr",
        "CreateLoan | term | term",
        "ReceiveApplication | requestTerm | term",
        "CreateLoan | termUnit | termUnit",
        "ApproveApplication | approvedTermUnit | termUnit"})
    void aRefusedFieldNamesTheSettingToChange(String step, String field, String setting) {
        assertEquals("LPG refused the " + setting + " this run sent for your product: set " + setting + "= in"
                + " uat.config (or give it on the run) to a value your product allows, then rerun. The report's Terms"
                + " line shows what was sent and from where: if it came from your own resource, start from an earlier"
                + " id.", ErrorHints.hint(step,
                "LPGInvalidRequestException status=400"
                + " illegalArguments=[\"currency\", \"" + field + "\"] message=Illegal argument(s) from the client"));
        assertEquals("", ErrorHints.hint(step, "LPGInvalidRequestException status=409 illegalArguments=[\"" + field
                + "\"]"), "a 400 only");
    }

    /** A create whose answer was lost may have made something: that hint wins over the value's. */
    @Test
    void aLostCreateAnswerKeepsItsHintOverARefusedValue() {
        assertEquals(ErrorHints.TIMEOUT_CREATED, ErrorHints.hint("CreateLoan", "LPGInvalidRequestException status=400"
                + " illegalArguments=[\"apr\"] (retried: SocketTimeoutException)"));
        assertEquals(ErrorHints.SERVER_ERROR, ErrorHints.hint("CreateLoan", "outcome unknown after a retry"
                + " (LPGNonTransientServiceException status=500, then LPGInvalidRequestException status=400"
                + " illegalArguments=[\"apr\"])"), "a retry after a 5xx: may have created, not a value to change");
        assertEquals(ErrorHints.SERVER_ERROR, ErrorHints.hint("CreateLoan", "outcome unknown after a retry"
                + " (LPGNonTransientServiceException status=500, then LPGInvalidRequestException status=400"
                + " illegalArguments=[\"productCode\"])"), "not one loan per credit approval either");
        assertEquals(ErrorHints.SERVER_ERROR, ErrorHints.hint("CreateCreditApproval", "answer lost"
                + " (LPGNonTransientServiceException status=500), the application reads CLOSED, and creating again"
                + " failed (LPGInvalidRequestException status=400 illegalArguments=[\"apr\"])"), "nor a credit"
                + " approval's lost answer");
    }

    @Test
    void aMessageWithoutAFieldListNamesNoFields() {
        assertEquals(List.of(), FieldHints.fields("LPGInvalidRequestException status=400 message=Illegal"));
        assertEquals(List.of(), FieldHints.fields("illegalArguments=[]"));
        assertEquals(List.of("a", "b"), FieldHints.fields("illegalArguments=[\"a\",b ] x=[\"c\"]"));
        assertEquals(List.of("offerId"), FieldHints.fields("Preflight failed: LPG call (LPGInvalidRequestException"
                + " status=400 requestId=r-5 illegalArguments=[\"offerId\"] message=Resource ID belongs to a EUAmazon"
                + " marketplace)"), "as a recorded answer gives them");
        assertFalse(FieldHints.setting("illegalArguments=[\"offerId\"]").isPresent());
    }

    @Test
    void aCleanupActionNotStartedForLackOfTimeSaysToFinishTheCleanup() {
        assertEquals(ErrorHints.CLEANUP_UNFINISHED, ErrorHints.hint("Cleanup.closeLoan", Cleanup.NOT_STARTED));
    }

    @Test
    void hintsThatNameARunSayWhere() {
        assertTrue(ErrorHints.SYNC_DELAY.contains("./uat.sh cleanup " + ErrorHints.RUN + " later"));
        assertTrue(ErrorHints.TIMEOUT_CREATED.contains("./uat.sh cleanup " + ErrorHints.RUN));
        assertTrue(ErrorHints.SERVER_ERROR.startsWith("The service returned a server error"));
    }

    @Test
    void hintsNeverEchoTheMessage() {
        String hint = ErrorHints.hint("CreateOffer", "LPGNonTransientServiceException status=500 message="
                + FakeSecrets.value("apiKey"));

        assertEquals(ErrorHints.SERVER_ERROR, hint);
    }

    @Test
    void onlyTheRetryHintsAreRetryOnly() {
        assertTrue(ErrorHints.retryOnly(ErrorHints.SERVER_ERROR));
        assertTrue(ErrorHints.retryOnly(ErrorHints.TIMEOUT));
        assertFalse(ErrorHints.retryOnly(ErrorHints.TIMEOUT_CREATED));
        assertFalse(ErrorHints.retryOnly(ErrorHints.TOKEN_FORMAT));
        assertFalse(ErrorHints.retryOnly(""));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
        "Cleanup.closeLoan    | LPGNonTransientServiceException status=500 | true",
        "Cleanup.closeLoan    | LPGNonTransientServiceException status=503 | true",
        "Cleanup.closeLoan    | LPGTransientServiceException status=429    | true",
        "Cleanup.verifyLoan   | LPGNonTransientServiceException status=502 | true",
        "Cleanup.closeLoan    | LPGForbiddenException status=403 message=x | false",
        "Cleanup.closeLoan    | SocketTimeoutException: Read timed out     | false",
        "Cleanup.closeLoan    | loan=ACTIVE still open                     | false",
        "Cleanup.closeLoan    | NULL                                       | false"})
    void aServerErrorIsTheServiceBusyOrFailingNotARefusalOrATimeout(String step, String message, boolean busy) {
        assertEquals(busy, ErrorHints.serverError(step, message), step + ": " + message);
    }
}
