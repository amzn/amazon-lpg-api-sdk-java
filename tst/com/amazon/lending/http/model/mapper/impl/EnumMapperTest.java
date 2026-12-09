/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.amazon.lending.http.model.mapper.impl;

import com.amazon.lending.model.LoanStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnumMapperTest {

    @Test
    void knownValueMapsToTheEnumConstant() {
        assertEquals(LoanStatus.ACTIVE, EnumMapper.stringToEnum("ACTIVE", LoanStatus.class));
    }

    @Test
    void invalidLoanStatusMapsToInvalid() {
        assertEquals(LoanStatus.INVALID, EnumMapper.stringToEnum("INVALID", LoanStatus.class));
    }

    /**
     * A status the SDK does not know must fail loudly, not map to null: a silent null would hide a
     * new status from the partner. This pins that behaviour so a future EnumMapper change cannot
     * quietly swallow unknown values.
     */
    @Test
    void stringToEnum_unknownLoanStatus_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class,
                () -> EnumMapper.stringToEnum("UNKNOWN_STATUS", LoanStatus.class));
    }

    @Test
    void nullValueMapsToNull() {
        assertNull(EnumMapper.stringToEnum(null, LoanStatus.class));
    }
}
