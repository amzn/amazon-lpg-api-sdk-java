/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

class RunInputTest {
    @Test
    void typesBooleansNumbersAndText() {
        assertEquals(Map.of("skipReporting", true, "accountLockRequired", false, "amount", 500L,
                "apr", new BigDecimal("0.08"), "failAfterStep", "CreateLoan", "scenario", "a=b"),
                RunInput.parse(List.of("skipReporting=true", "accountLockRequired=false", "amount=500", "apr=0.08",
                        "failAfterStep=CreateLoan", "scenario=a=b")));
        assertEquals(Map.of("merchantIndex", "99999999999999999999"),
                RunInput.parse(List.of("merchantIndex=99999999999999999999")), "too long: left to its check");
    }

    @Test
    void rejectsArgumentsWithoutAKey() {
        assertEquals("Run option 2 is not key=value, e.g. merchantIndex=1", assertThrows(
                IllegalArgumentException.class, () -> RunInput.parse(List.of("a=1", "=x"))).getMessage());
        assertThrows(IllegalArgumentException.class, () -> RunInput.parse(List.of("x")));
        assertEquals("Run option 1 (merchantIndex) has no value", assertThrows(IllegalArgumentException.class,
                () -> RunInput.parse(List.of("merchantIndex="))).getMessage());
        assertEquals("Run option 1 has no value", assertThrows(IllegalArgumentException.class,
                () -> RunInput.parse(List.of("fake-token-do-not-print="))).getMessage());
    }
}
