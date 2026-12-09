/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferStatus;

final class LpgModels {
    private LpgModels() {
    }

    static Offer offer(OfferStatus status) {
        return Offer.builder().offerId("offer-1").offerStatus(status).build();
    }

    static Application application(ApplicationStatus status) {
        return Application.builder().applicationId("app-1").applicationStatus(status).build();
    }

    static CreditApproval creditApproval(CreditApprovalStatus status) {
        return CreditApproval.builder().creditApprovalId("ca-1").creditApprovalStatus(status).build();
    }

    static Loan loan(LoanStatus status) {
        return Loan.builder().loanId("loan-1").loanStatus(status).build();
    }
}
