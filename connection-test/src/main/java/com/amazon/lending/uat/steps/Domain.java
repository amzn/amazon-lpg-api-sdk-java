/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The names every part of the runner shares: the stages a run from an id goes through, the run state's id fields and
 * the resource each names, and the statuses after which a resource needs no cleanup. One place, so the plan, the
 * report and the seller listing cannot drift apart.
 */
public final class Domain {
    /** The stages, as the FromId machine's "Which stage?" names their boxes. */
    public static final String OFFER = "Offer";
    public static final String APPLICATION = "Application";
    public static final String ACCOUNT_LOCK = "AccountLock";
    public static final String CREDIT_APPROVAL = "CreditApproval";
    public static final String LOAN = "Loan";
    public static final String REPAYMENTS = "Repayments";
    public static final String REPORTING = "Reporting";
    /** Every stage a run from an id can run, in run order. */
    public static final List<String> STAGES = List.of(OFFER, APPLICATION, ACCOUNT_LOCK, CREDIT_APPROVAL, LOAN,
            REPAYMENTS, REPORTING);

    /** The run state's id fields. */
    public static final String OFFER_ID = "offerId";
    public static final String APPLICATION_ID = "applicationId";
    public static final String ACCOUNT_LOCK_ID = "accountLockId";
    public static final String CREDIT_APPROVAL_ID = "creditApprovalId";
    public static final String LOAN_ID = "loanId";
    /** The resource each id field names, in words, child first: the order a listing of open ids uses. */
    public static final Map<String, String> KINDS = kinds();
    /** The state's id field for each LPG id type a read or a cleanup takes. */
    public static final Map<String, String> ID_FIELDS = Map.of("offer", OFFER_ID, "application", APPLICATION_ID,
            "accountlock", ACCOUNT_LOCK_ID, "creditapproval", CREDIT_APPROVAL_ID, "loan", LOAN_ID);

    /** The status a read of an offer stands for when LPG answers that it has expired. */
    public static final String EXPIRED = "EXPIRED";
    /** The status a read of a lock stands for when LPG finds no such lock. */
    public static final String RELEASED = "RELEASED";
    /** A lock's unlocked status, which a released lock counts as. */
    public static final String UNLOCKED = "UNLOCKED";
    /** The offer statuses with no application: such an offer ends when it expires, and no cleanup can close it. */
    public static final Set<String> OFFER_WITHOUT_APPLICATION = Set.of("OPEN", "INQUIRED");
    /**
     * What an offer with no application leaves a new run on its seller free to do. Seen once (happy-20261204-082250,
     * LOC_BEO on NA_TEST): {@link #OFFER_REFUSED} says what to do on a product where LPG refuses it.
     */
    public static final String OFFER_NO_BLOCK = "a new run can still make its own offer";
    /** What to do when LPG refuses that new offer: an INQUIRED offer can stay open past its date on some products. */
    public static final String OFFER_REFUSED = "if LPG refuses it for your product, use another seller until this one"
            + " reads ended";
    /** Statuses after which a resource needs no cleanup. */
    public static final Set<String> ENDED = Set.of("CLOSED", "ABANDONED", "REJECTED", UNLOCKED, EXPIRED);

    private Domain() {
    }

    private static Map<String, String> kinds() {
        Map<String, String> kinds = new LinkedHashMap<>();
        kinds.put(LOAN_ID, "loan");
        kinds.put(CREDIT_APPROVAL_ID, "credit approval");
        kinds.put(ACCOUNT_LOCK_ID, "account lock");
        kinds.put(APPLICATION_ID, "application");
        kinds.put(OFFER_ID, "offer");
        return Collections.unmodifiableMap(kinds);
    }
}
