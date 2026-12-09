/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.model.AccountLockStatus;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.OfferStatus;
import com.amazon.lending.model.TermUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The shared names, and the statuses the runner compares against pinned to the SDK's enums: a status the SDK renames
 * or drops fails here, not in a partner's run.
 */
class DomainTest {
    private static Set<String> names(Class<? extends Enum<?>> type) {
        return Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.toSet());
    }

    /** Type | a status StartPlan's table or a refusal names (kept in step with StartPlan by hand). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "offer          | OPEN", "offer | INQUIRED", "offer | APPLIED",
        "application    | CREATED", "application | RECEIVED", "application | APPROVED", "application | CONFIRMED",
        "application    | CLOSED",
        "creditapproval | ACTIVE",
        "loan           | ACTIVE",
        "accountlock    | LOCKED", "accountlock | PARTNER_CONFIRMED"})
    void theStatusesStartPlanNamesAreTheSdks(String type, String status) {
        assertTrue(names(sdkEnum(type)).contains(status), type + " " + status);
    }

    @Test
    void repaymentsReadTheSdksMonthUnit() {
        assertTrue(names(TermUnit.class).contains("MONTH"));
    }

    @Test
    void everyEndedStatusIsTheSdksOrTheRunnersOwn() {
        Set<String> sdk = new java.util.HashSet<>();
        List.of(ApplicationStatus.class, CreditApprovalStatus.class, LoanStatus.class, AccountLockStatus.class)
                .forEach(t -> sdk.addAll(names(t)));
        Domain.ENDED.forEach(s -> assertTrue(sdk.contains(s) || Domain.EXPIRED.equals(s), s));
        assertEquals(Set.of("CLOSED", "ABANDONED", "REJECTED", "UNLOCKED", "EXPIRED"), Domain.ENDED);
        assertTrue(names(AccountLockStatus.class).contains(Domain.UNLOCKED));
    }

    @Test
    void theNamesHangTogether() {
        assertEquals(List.of("Offer", "Application", "AccountLock", "CreditApproval", "Loan", "Repayments",
                "Reporting"), Domain.STAGES);
        assertEquals(List.of("loanId", "creditApprovalId", "accountLockId", "applicationId", "offerId"),
                List.copyOf(Domain.KINDS.keySet()), "child first");
        assertEquals(List.of("loan", "credit approval", "account lock", "application", "offer"),
                List.copyOf(Domain.KINDS.values()));
        assertEquals(Set.copyOf(Domain.KINDS.keySet()), Set.copyOf(Domain.ID_FIELDS.values()));
        assertEquals(Set.of("offer", "application", "accountlock", "creditapproval", "loan"), Domain.ID_FIELDS.keySet());
        Set<String> components = Arrays.stream(RunState.Ids.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).collect(Collectors.toSet());
        assertTrue(components.containsAll(Domain.KINDS.keySet()), "the run state's own id fields: " + components);
    }

    private static Class<? extends Enum<?>> sdkEnum(String type) {
        return switch (type) {
            case "offer" -> OfferStatus.class;
            case "application" -> ApplicationStatus.class;
            case "creditapproval" -> CreditApprovalStatus.class;
            case "loan" -> LoanStatus.class;
            default -> AccountLockStatus.class;
        };
    }
}
