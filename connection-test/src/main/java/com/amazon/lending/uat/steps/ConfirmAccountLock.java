/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.model.AccountLock;
import com.amazon.lending.model.AccountLockStatus;

/** {@code confirmAccountLock}, expecting the lock PARTNER_CONFIRMED; a lost answer is reconciled by GET. */
public final class ConfirmAccountLock implements Step {
    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        String accountLockId = Support.require(name(), "accountLockId", state.ids().accountLockId());
        Support.Transition<AccountLock> lock = Support.transition(name(),
                () -> ctx.client().confirmAccountLock(accountLockId),
                () -> ctx.client().getAccountLock(accountLockId),
                l -> l.getAccountLockStatus() == AccountLockStatus.PARTNER_CONFIRMED);
        return Support.noted(Support.check(state, "account lock", AccountLockStatus.PARTNER_CONFIRMED,
                lock.value().getAccountLockStatus()), lock.note());
    }
}
