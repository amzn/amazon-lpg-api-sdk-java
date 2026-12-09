/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import com.amazon.lending.uat.config.RunParameters;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

class FailureCategoryTest {
    /**
     * Step | failure description | created here | category. The descriptions are in the runner's form.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        // A run setting, a repayment rate or the lock the product refused: the run's setup. Other fields stay data.
        "ReceiveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"requestApr\"] | true"
                + " | PARTNER_SETUP",
        "CreateOffer | LPGInvalidRequestException status=400 illegalArguments=[\"minRepaymentRate\"] | false"
                + " | PARTNER_SETUP",
        "ApproveApplication | LPGInvalidRequestException status=400 illegalArguments=[\"accountLockRequired\"]"
                + " | true | PARTNER_SETUP",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"productCode\"] | true | PARTNER_DATA",
        "CreateLoan | LPGNonTransientServiceException status=500 illegalArguments=[\"apr\"] | true | AMAZON_SIDE",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"apr\"] (retried:"
                + " SocketTimeoutException) | true | AMAZON_SIDE",
        "Preflight | IllegalArgumentException: Unknown run option: uatConfig (run options: amount) | false"
                + " | PARTNER_SETUP",
        "Preflight | IllegalArgumentException: Unknown uat.config setting: x (run settings: amount) | false"
                + " | PARTNER_SETUP",
        "Start from id | IllegalArgumentException: Unknown option: uatConfig (a run from an id reads: id); nothing"
                + " ran | false | PARTNER_SETUP",
        // A lost create answer keeps its tag: a setting field in the retry's 400 does not make it Your setup.
        "CreateLoan | outcome unknown after a retry (LPGInvalidRequestException status=400 illegalArguments=[\"apr\"])"
                + " | true | PARTNER_DATA",
        "CreateLoan | outcome unknown after a retry (LPGNonTransientServiceException status=500, then"
                + " LPGInvalidRequestException status=400 illegalArguments=[\"apr\"]) | true | AMAZON_SIDE",
        "CreateLoan | LPGInvalidRequestException status=400 illegalArguments=[\"apr\"] (retried: SocketException)"
                + " | true | AMAZON_SIDE",
        "CreateLoan | outcome unknown after a retry (IOException (cause SocketTimeoutException), then"
                + " LPGInvalidRequestException status=400 illegalArguments=[\"apr\"]) | true | AMAZON_SIDE",
        "CreateCreditApproval | answer lost (LPGNonTransientServiceException status=500), the application reads"
                + " CLOSED, and creating again failed (LPGInvalidRequestException status=400 illegalArguments="
                + "[\"apr\"]) | true | AMAZON_SIDE",
        // Product rules and an overlapping loan-data period: the data, as a field no setting changes.
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 message=Product validation failed | true"
                + " | PARTNER_DATA",
        "ReportLoanData | LPGInvalidRequestException status=400 message=period overlap | true | PARTNER_DATA",
        // A 3PAR installment above the credit approval's amount: the product's data, which its card explains.
        "CreateRepaymentSchedule | LPGInvalidRequestException status=400 message=Repayment amount exceeds credit"
                + " approval threshold for loan 1 | true | PARTNER_DATA",
        // STS refuses the access key.
        "Preflight | Preflight failed: credentials (GetCallerIdentity: StsException status=403"
                + " code=InvalidClientTokenId requestId=r-1) | true | PARTNER_SETUP",
        // The secret has an unknown field.
        "Preflight | IllegalArgumentException: Secret has an unknown field: x; see the README | true | PARTNER_SETUP",
        // A 500 to the preflight call.
        "Preflight | Preflight failed: LPG call (LPGNonTransientServiceException status=500 requestId=r-2"
                + " message=Internal server error) | true | AMAZON_SIDE",
        "Preflight | Preflight failed: STS call (SdkClientException) | true | AMAZON_SIDE",
        "Preflight | StsException status=403 code=AccessDenied requestId=r-3 | true | PARTNER_SETUP",
        "Preflight | LPGForbiddenException from STS status=403 requestId=r-4 | true | PARTNER_SETUP",
        "CreateOffer | LPGForbiddenException status=403 | true | PARTNER_SETUP",
        "CreateOffer | LPGForbiddenException status=403 message=Forbidden | true | PARTNER_SETUP",
        "CreateOffer | LPGUnknownErrorException status=401 | true | PARTNER_SETUP",
        "CreateOffer | LPGException (cause JOSEException) | true | PARTNER_SETUP",
        "CreateOffer | LPGForbiddenException status=403 message=Signature expired | true | PARTNER_SETUP",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant token is invalid | true | PARTNER_SETUP",
        "CreateOffer | LPGNonTransientServiceException status=500 message=Unable to get UCI of token | true | PARTNER_SETUP",
        // A productCode or currency LPG does not know, an invalid merchant token, a marketplace the endpoint does not
        // serve.
        "CreateOffer | LPGNonTransientServiceException status=500 message=Product Definition not found | true"
                + " | PARTNER_SETUP",
        "CreateOffer | LPGNonTransientServiceException status=500 message=Invalid token format | true | PARTNER_SETUP",
        "Preflight | Preflight failed: LPG call (LPGInvalidRequestException status=400 message=Resource ID belongs"
                + " to a EUAmazon marketplace (country DE), which is not served by this USAmazon endpoint.) | false"
                + " | PARTNER_SETUP",
        "CreateOffer | LPGInvalidRequestException status=400 message=Resource ID belongs to a USAmazon marketplace"
                + " (country US), which is not served by this EUAmazon endpoint. | false | PARTNER_SETUP",
        // A 500 to CreateLoan.
        "CreateLoan | LPGNonTransientServiceException status=500 requestId=r-5 message=Internal server error | true | AMAZON_SIDE",
        "CreateLoan | LPGTransientServiceException status=503 | true | AMAZON_SIDE",
        "CreateLoan | LPGTransientServiceException status=429 | true | AMAZON_SIDE",
        // A test endpoint timeout.
        "CreateCreditApproval | IOException (cause SocketTimeoutException) | true | AMAZON_SIDE",
        "CreateLoan | LPGInvalidRequestException status=400 (retried: SocketTimeoutException) | true | AMAZON_SIDE",
        "ReportLoanData | SocketException | true | AMAZON_SIDE",
        // A resource this run just created that reads as not found is Amazon's side.
        "CreateRepaymentSchedule | LPGInvalidRequestException status=404 requestId=r-6 message=Resource is not found"
                + " | true | AMAZON_SIDE",
        "ConfirmAccountLock | LPGInvalidRequestException status=404 message=Requested resource was not found in x"
                + " | true | AMAZON_SIDE",
        // A refusal is about the id, whatever words it uses.
        "StartFromId | Refused: your application is CLOSED: it has a credit approval; give its credit approval id | false"
                + " | PARTNER_DATA",
        "StartFromId | Refused: your secret field is wrong | false | PARTNER_DATA",
        // A not-found for a resource the run made is Amazon's side; for an id the partner gave, it is their data.
        "StartFromId | LPGInvalidRequestException status=404 message=Requested resource was not found in x | false"
                + " | PARTNER_DATA",
        // A loan that still reads ACTIVE: the seller has something to close.
        "CreateLoan | LPGForbiddenException status=403 message=Resource LOAN is in invalid ACTIVE state | true | CLEANUP_NEEDED",
        // A 404 for an id the run did not create (given, or before anything was created) is about the data.
        "CreateApplication | LPGInvalidRequestException status=404 message=Resource is not found | false | PARTNER_DATA",
        "Preflight | LPGInvalidRequestException status=404 message=No route | false | PARTNER_SETUP",
        // Only CreateOffer sends the merchant token; STS throttling or 5xx is not the partner's setup.
        "InquireOffer | LPGNonTransientServiceException status=500 message=Invalid token format | true | AMAZON_SIDE",
        "Preflight | LPGThrottlingException from STS status=503 | false | AMAZON_SIDE",
        "CreateOffer | LPGInvalidRequestException from STS status=400 code=Throttling | true | AMAZON_SIDE",
        // Each setup term on its own, where the fallback would give another category.
        "CreateLoan | StsException status=400 code=ExpiredToken | true | PARTNER_SETUP",
        "CreateLoan | StsException status=400 code=UnrecognizedClientException | true | PARTNER_SETUP",
        "CreateLoan | StsException status=400 code=AccessDenied | true | PARTNER_SETUP",
        "CreateLoan | StsException status=400 code=InvalidClientTokenId | true | PARTNER_SETUP",
        "CreateLoan | StsException status=400 code=SignatureDoesNotMatch | true | PARTNER_SETUP",
        "CreateLoan | Preflight failed: credentials (x) | true | PARTNER_SETUP",
        "CreateLoan | LPGForbiddenException from STS status=400 | true | PARTNER_SETUP",
        // An exception of the runner's own is not the partner's setup; a 5xx naming a secret is not either.
        "CreateLoan | IllegalArgumentException | true | UNCLASSIFIED",
        "Preflight | SecretsManagerException status=500 code=InternalFailure message=secret | false | AMAZON_SIDE",
        // Only a 400 that says the merchant token is not valid is the token.
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant already has an open offer | false"
                + " | PARTNER_DATA",
        "CreateOffer | LPGInvalidRequestException status=400 message=Merchant token is not valid | false"
                + " | PARTNER_SETUP",
        "CreateLoan | LPGInvalidRequestException status=400 message=Merchant token is not valid | true | PARTNER_DATA",
        // A Lambda or task timeout is a timeout.
        "CreateLoan | States.Timeout | true | AMAZON_SIDE",
        "CreateOffer | LPGTransientServiceException from STS status=429 | true | AMAZON_SIDE",
        // STS that did not answer is no setup problem.
        "CreateOffer | LPGException from STS (cause SocketException) | true | AMAZON_SIDE",
        "Preflight | Preflight failed: STS call (AssumeRole: SdkClientException) | false | AMAZON_SIDE",
        // CreateApplication refused for the offer's state.
        "CreateApplication | LPGForbiddenException status=403 requestId=r-7 message=Resource OFFER is in invalid"
                + " OPEN state, expected INQUIRED | true | PARTNER_DATA",
        "CreateApplication | LPGForbiddenException status=403 message=Resource OFFER has expired | true | PARTNER_DATA",
        "LockAccountAndConfirm | LPGInvalidRequestException status=404 message=Resource Payment Account details is"
                + " not found | true | PARTNER_DATA",
        "CreateOffer | LPGInvalidRequestException status=400 message=Request failed validation | true | PARTNER_DATA",
        "ReportLoanData | LPGInvalidRequestException status=409 message=Conflict | true | PARTNER_DATA",
        "WaitAfterCreditApproval | execution ABORTED | true | CLEANUP_NEEDED",
        // A cleanup action answered with a 500, and a credit approval close refused while the loan reads ACTIVE.
        "Cleanup.verifyCreditApproval | LPGNonTransientServiceException status=500 message=Internal server error"
                + " | true | CLEANUP_NEEDED",
        "Cleanup.closeCreditApproval | LPGForbiddenException status=403 message=Resource LOAN is in invalid ACTIVE"
                + " state | true | CLEANUP_NEEDED",
        "CleanupOnly | no ids to clean | true | CLEANUP_NEEDED",
        "InquireOffer | offer status expected INQUIRED, got OPEN | true | UNCLASSIFIED",
        "StartReject | the previous scenario failed or did not clean up | true | UNCLASSIFIED"})
    void eachFailureHasOneCategory(String step, String message, boolean createdHere, FailureCategory category) {
        assertEquals(category, FailureCategory.of(step, message, createdHere));
    }

    @Test
    void aCleanupRowsCauseIsTheErrorsCategory() {
        assertEquals(FailureCategory.AMAZON_SIDE, FailureCategory.cause("Cleanup.verifyCreditApproval",
                "LPGNonTransientServiceException status=500 message=Internal server error", true));
        assertEquals(FailureCategory.PARTNER_SETUP, FailureCategory.cause("Cleanup.closeLoan", "LPGForbiddenException status=403", true));
        assertEquals(FailureCategory.UNCLASSIFIED, FailureCategory.of(null, null, false));
        assertEquals(FailureCategory.PARTNER_SETUP, FailureCategory.of(null, "LPGInvalidRequestException status=400"
                + " illegalArguments=[\"apr\"]", false), "no step: a refused setting all the same");
        assertEquals(0, FailureCategory.status("no status"));
        assertEquals(404, FailureCategory.status("x status=404 y status=500"));
    }

    @Test
    void everyCategoryHasASentenceCaseTagAndAnAction() {
        Arrays.stream(FailureCategory.values()).forEach(o -> {
            assertFalse(o.action().isEmpty(), o.name());
            assertEquals(o.tag().substring(0, 1).toUpperCase(java.util.Locale.ROOT) + o.tag().substring(1)
                    .toLowerCase(java.util.Locale.ROOT), o.tag(), o.name());
        });
        assertEquals(List.of("Your setup", "Your data", "Amazon side", "Cleanup needed", "Needs a look"),
                Arrays.stream(FailureCategory.values()).map(FailureCategory::tag).toList());
    }

    /** The runner's own refusals, in the words RunParameters gives them, are Your setup. */
    @Test
    void theRunnersOwnRefusalsAsItWordsThemAreYourSetup() {
        List.<Map<String, ?>>of(Map.of("amount", "-1"), Map.of("bogus", 1), Map.of("uatConfig", Map.of("amount",
                "-1")), Map.of("uatConfig", Map.of("bogus", "1"))).forEach(input -> {
                    String m = "IllegalArgumentException: " + assertThrows(IllegalArgumentException.class,
                            () -> RunParameters.from(input)).getMessage();
                    assertTrue(com.amazon.lending.uat.steps.ErrorHints.runnerRefused(m), m);
                    assertEquals(FailureCategory.PARTNER_SETUP, FailureCategory.of("Preflight", m, false), m);
                });
    }
}
