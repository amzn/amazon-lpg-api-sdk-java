/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.List;

/**
 * The words of LPG's and STS's answers that the runner reads to say whose move a failure is and what to do about it.
 * ErrorTextsTest pins each LPG text that has an example answer to that answer, and names the ones that have none. It
 * cannot tell that LPG has since reworded an answer.
 */
public final class ErrorTexts {
    /** LPG's answer for a product code and currency it has no product for, for the partner code. */
    public static final String PRODUCT_NOT_FOUND = "Product Definition not found";
    /** LPG's answer for a merchant token it cannot read as one. */
    public static final String BAD_TOKEN_FORMAT = "Invalid token format";
    /** LPG's answer for a merchant token issued for another partner or endpoint. */
    public static final String TOKEN_NOT_KNOWN = "Unable to get UCI of token";
    /** LPG's 400 for an id of a marketplace the endpoint does not serve. */
    public static final String OTHER_MARKETPLACE = "which is not served by this";
    /** LPG's 404 for a seller with no deposit method for the marketplace. */
    public static final String NO_PAYMENT_ACCOUNT = "Payment Account details is not found";
    /** LPG's 403 for a credit approval that cannot close while its loan reads ACTIVE. */
    public static final String ACTIVE_LOAN = "LOAN is in invalid ACTIVE state";
    /** LPG's 404 for a record it may not show yet. */
    public static final String NOT_FOUND_IN = "Requested resource was not found in ";
    /** LPG's 403 for an offer that has expired. */
    public static final String OFFER_EXPIRED = "Resource OFFER has expired";
    /** LPG's 400 for an offer it refuses without saying why. */
    public static final String FAILED_VALIDATION = "Request failed validation";
    /** LPG's answer for an account lock it finds none of. */
    public static final String LOCK_NOT_FOUND = "Resource ACCOUNT_LOCK is not found";
    /** How LPG's 403 for an ended offer (or an offer whose application ended) ends. */
    public static final String HAS_EXPIRED = "has expired";
    /** The field LPG names when loan data reporting is refused for the product. */
    public static final String REPORTING_FREQUENCY = "ReportingFrequency";
    /** In LPG's 400 for loan data whose period overlaps data already reported for the loan. */
    public static final String OVERLAP = "overlap";
    /** LPG's 400 when a product's own rules refuse a request. */
    public static final String PRODUCT_RULES = "Product validation failed";
    /** LPG's 400 for a 3PAR installment above the credit approval's threshold (in the repayment currency). */
    public static final String THREE_PAR_THRESHOLD = "exceeds credit approval threshold";

    /** How the runner's failure description (Failures.describe) marks an error STS answered the SDK's AssumeRole. */
    public static final String FROM_STS = " from STS ";
    /** STS's error codes for credentials or a role it refuses. */
    public static final String STS_INVALID_KEY = "InvalidClientTokenId";
    public static final String STS_BAD_SIGNATURE = "SignatureDoesNotMatch";
    public static final String STS_EXPIRED = "ExpiredToken";
    public static final String STS_UNRECOGNIZED = "UnrecognizedClient";
    public static final String STS_ACCESS_DENIED = "AccessDenied";
    public static final List<String> STS_REFUSED = List.of(STS_INVALID_KEY, STS_BAD_SIGNATURE, STS_EXPIRED,
            STS_UNRECOGNIZED, STS_ACCESS_DENIED);

    private ErrorTexts() {
    }
}
