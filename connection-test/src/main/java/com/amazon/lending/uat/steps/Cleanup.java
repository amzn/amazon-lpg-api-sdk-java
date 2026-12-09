/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.client.LendingPartnerGatewayClient;
import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.model.AccountLock;
import com.amazon.lending.model.AccountLockStatus;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationAbandonCode;
import com.amazon.lending.model.ApplicationStatus;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalStatus;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.LoanStatus;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferStatus;
import com.amazon.lending.model.Repayment;
import com.amazon.lending.model.RepaymentSchedule;
import com.amazon.lending.model.RepaymentStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Idempotent cleanup step that pays off, closes, abandons or unlocks what a run created, then verifies each resource,
 * so a test seller can be reused.
 */
public final class Cleanup implements Step {
    private static final String CLOSE_LOAN = "Cleanup.closeLoan";
    private static final String CLOSE_CREDIT_APPROVAL = "Cleanup.closeCreditApproval";
    private static final String ABANDON = "Cleanup.abandonApplication";
    static final String UNLOCK_REASON = "PARTNER_DENIED";
    /** Error text this code reads as an already released account lock. */
    static final String LOCK_NOT_FOUND = ErrorTexts.LOCK_NOT_FOUND;
    private static final String UNLOCK = "Cleanup.unlockAccount";
    /** Error text this code reads as a credit approval close refused for an active loan. */
    static final String LOAN_ACTIVE = ErrorTexts.ACTIVE_LOAN;
    /** Where {@link #OFFER_LEFT} gives the offer's expiry date. */
    static final String DATE = "<date>";
    /** {@link #OFFER_LEFT}'s date when LPG gives none. */
    static final String NO_EXPIRY = "its expiry date";
    /** What cleanup says of an offer with no application: {@link #DATE} is its expiry date. */
    static final String OFFER_LEFT = "offer left to expire on " + DATE + " (UTC), or later if your product keeps an"
            + " inquired offer open for a grace period; there is no partner API to expire an offer";
    /** Offer GET error text this code reads as an ended application or expired offer. */
    static final String ENDED = ErrorTexts.HAS_EXPIRED;
    static final String NOT_REUSABLE = "seller not reusable: run cleanupOnly again, or send Amazon Lending ";
    static final Duration SETTLE = Duration.ofSeconds(5);
    /** Time left before the Lambda deadline under which no further cleanup action starts. */
    static final Duration RESERVE = Duration.ofSeconds(30);
    static final String NOT_STARTED = "not started: under " + RESERVE.toSeconds() + " s of the Lambda's time was left;"
            + " run cleanupOnly with this run's ids";
    static final BigDecimal ZERO = new BigDecimal("0.00");
    /** Application statuses that mean the lock step was sent. */
    private static final Set<ApplicationStatus> LOCK_SENT =
            Set.of(ApplicationStatus.CONFIRMED, ApplicationStatus.CLOSED);
    static final Set<ApplicationStatus> APPLICATION_DONE =
            Set.of(ApplicationStatus.CLOSED, ApplicationStatus.ABANDONED, ApplicationStatus.REJECTED);

    @FunctionalInterface
    interface Pause {
        void sleep(Duration duration) throws InterruptedException;
    }

    @FunctionalInterface
    private interface Action {
        Done run() throws Exception;
    }

    private record Done(String status, String message) {
        static Done ok(String message) {
            return new Done(StepResult.SUCCEEDED, message);
        }

        static Done skipped(String message) {
            return new Done(StepResult.SKIPPED, message);
        }

        static Done stillOpen(String message) {
            return new Done(StepResult.FAILED, message);
        }
    }

    private final Pause pause;

    /** A cleanup that pauses with {@link Thread#sleep}. */
    public Cleanup() {
        this(duration -> Thread.sleep(duration.toMillis()));
    }

    Cleanup(Pause pause) {
        this.pause = pause;
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState given) {
        Pass pass = new Pass(ctx, given);
        pass.run();
        long failures = pass.rows.stream().filter(StepResult::isFailed).count();
        return Outcome.ok(pass.state.withResults(pass.rows).withCleanupFailed(failures > 0),
                failures == 0 ? "clean" : failures + " cleanup action(s) failed");
    }

    private final class Pass {
        private final RunnerContext ctx;
        private final LendingPartnerGatewayClient client;
        private final Date now;
        private final List<StepResult> rows = new ArrayList<>();
        private RunState state;
        private Application application;

        Pass(RunnerContext ctx, RunState given) {
            this.ctx = ctx;
            this.client = ctx.client();
            this.now = Support.now(ctx);
            this.state = given;
        }

        void run() {
            if (ids().applicationId() == null && ids().offerId() != null) {
                act("Cleanup.offer", ids().offerId(), this::unseenApplication);
            }
            // Read only when an id is missing that neither the run nor its loan gives; a no-lock run has no lock.
            boolean mayHoldLock = !Boolean.FALSE.equals(state.accountLockRequired());
            boolean caUnknown = ids().creditApprovalId() == null && ids().loanId() == null;
            if (ids().applicationId() != null && (caUnknown || ids().accountLockId() == null && mayHoldLock)) {
                act("Cleanup.readApplication", ids().applicationId(), this::readApplication);
            }
            if (application != null && application.getApplicationStatus() == ApplicationStatus.CLOSED && caUnknown) {
                act("Cleanup.findCreditApproval", ids().applicationId(), this::findCreditApproval);
            }
            if (ids().loanId() != null) {
                act(CLOSE_LOAN, ids().loanId(), this::closeLoan);
            }
            if (ids().creditApprovalId() != null) {
                act(CLOSE_CREDIT_APPROVAL, ids().creditApprovalId(), this::closeCreditApproval);
            } else if (ids().applicationId() != null) {
                act(ABANDON, ids().applicationId(), this::abandonApplication);
            }
            if (ids().accountLockId() != null) {
                // Runs whatever the close or abandon did; an already released lock is skipped.
                act(UNLOCK, ids().accountLockId(), this::unlockAccountTwice);
            } else if (lockMayBeHeld()) {
                rows.add(new StepResult(UNLOCK, StepResult.FAILED, 0, NOT_REUSABLE + "applicationId="
                        + ids().applicationId() + " (an account lock may be held, and no account lock id names it)")
                        .withId(ids().applicationId()));
            }
            verify();
        }

        /**
         * Whether a lock no id names may be held, judged from the run's branch, its lock row and the application's
         * status.
         */
        private boolean lockMayBeHeld() {
            boolean required = Boolean.TRUE.equals(state.accountLockRequired()) || application != null
                    && application.getDetails() != null
                    && Boolean.TRUE.equals(application.getDetails().getAccountLockRequired());
            String lockStep = LockAccountAndConfirm.class.getSimpleName();
            // A lock LPG answered with a 404 (no deposit account, say) was never made: what it needs is missing, for a
            // first try or a retry. Any other failure may follow a lock that was made: a 409 or 400 on a retry can be
            // LPG finding the lock a lost first try made.
            boolean lockSent = state.results().stream().anyMatch(r -> lockStep.equals(r.step()) && !refused(r))
                    || application != null && application.getApplicationStatus() != null
                    && LOCK_SENT.contains(application.getApplicationStatus());
            return required && ids().applicationId() != null && lockSent;
        }

        private RunState.Ids ids() {
            return state.ids();
        }

        /** Whether {@code r} is LPG's 404 (a row that went through reads its result): then it made nothing. */
        private static boolean refused(StepResult r) {
            return r.message() != null && r.message().matches("(?s)LPG\\w*Exception status=404\\b.*");
        }

        /** Finds an APPLIED offer's unseen application by creating it again; any other offer is left to expire. */
        private Done unseenApplication() throws Exception {
            Offer offer;
            try {
                offer = client.getOffer(ids().offerId());
            } catch (LPGRequestException e) {
                if (Failures.lpgSays(e, 403, ENDED)) {
                    return Done.skipped("offer ended");
                }
                throw e;
            }
            if (offer.getOfferStatus() != OfferStatus.APPLIED) {
                return Done.skipped(OFFER_LEFT.replace(DATE, Support.expiry(offer).orElse(NO_EXPIRY)));
            }
            String offerId = ids().offerId();
            Application found;
            try {
                found = Support.resendLost("Cleanup.offer", () -> client.createApplication(offerId, now)).value();
                Support.require("Cleanup.offer", "applicationId", found.getApplicationId());
            } catch (Exception e) {
                return Done.stillOpen(NOT_REUSABLE + "offerId=" + offerId + " (it is APPLIED, and its application"
                        + " could not be found: " + reason(e) + ")");
            }
            if (found.getOfferId() != null && !found.getOfferId().equals(offerId)) {
                return Done.stillOpen(NOT_REUSABLE + "offerId=" + offerId
                        + " (creating again returned another offer's application; it was not touched)");
            }
            state = state.withApplicationId(found.getApplicationId());
            return Done.ok("APPLIED; its application " + found.getApplicationId() + " is cleaned up below");
        }

        private Done readApplication() throws Exception {
            application = client.getApplication(ids().applicationId());
            String message = String.valueOf(application.getApplicationStatus());
            Optional<String> lockId = LockAccountAndConfirm.lockId(application);
            if (ids().accountLockId() == null && lockId.isPresent()) {
                state = state.withAccountLockId(lockId.get());
                message += "; account lock " + lockId.get() + " found";
            }
            return Done.ok(message);
        }

        /** Finds the credit approval of a CLOSED application by creating it again. */
        private Done findCreditApproval() {
            String applicationId = ids().applicationId();
            try {
                CreditApproval ca = CreateCreditApproval.create(ctx, applicationId, application.getDetails());
                String id = Support.require("Cleanup.findCreditApproval", "creditApprovalId",
                        ca.getCreditApprovalId());
                if (ca.getApplicationId() != null && !ca.getApplicationId().equals(applicationId)) {
                    return Done.stillOpen(NOT_REUSABLE + "applicationId=" + applicationId
                            + " (creating again returned another application's credit approval)");
                }
                state = state.withCreditApprovalId(id);
                return Done.ok("application CLOSED: its credit approval " + id + " is closed below");
            } catch (Exception e) {
                return Done.stillOpen(NOT_REUSABLE + "applicationId=" + applicationId
                        + " (a credit approval exists that could not be found: " + reason(e) + ")");
            }
        }

        /**
         * Closes the loan, paying off the run's schedule and retrying once after a 400 (never on a 3PAR loan, whose
         * repayments are Amazon's to collect), and leaves open one that names another credit approval or product.
         */
        private Done closeLoan() throws Exception {
            Loan loan = client.getLoan(ids().loanId());
            Optional<String> other = otherOwner(loan);
            if (other.isPresent()) {
                return Done.stillOpen(NOT_REUSABLE + "loanId=" + ids().loanId() + " (it names " + other.get()
                        + "; it was not closed)");
            }
            String found = "";
            if (ids().creditApprovalId() == null && loan.getCreditApprovalId() != null) {
                state = state.withCreditApprovalId(loan.getCreditApprovalId());
                found = "; its credit approval " + loan.getCreditApprovalId() + " is closed below";
            }
            if (loan.getLoanStatus() == LoanStatus.CLOSED) {
                return Done.skipped("loan already CLOSED" + found);
            }
            LoanStatus before = loan.getLoanStatus();
            try {
                Support.Transition<Loan> closed = close(loan);
                return Done.ok(before + " -> " + closed.value().getLoanStatus() + closed.note() + found);
            } catch (LPGRequestException e) {
                if (Installments.automated(loan) && Failures.lpgAnswered(e, 400)) {
                    return Done.stillOpen(NOT_REUSABLE + "loanId=" + ids().loanId() + " (LPG refused the close of a"
                            + " 3PAR loan, whose installments are Amazon's to collect, so none was reported paid; first"
                            + " close: " + Failures.describe(e) + ")" + found);
                }
                if (!Failures.lpgAnswered(e, 400) || ids().repaymentScheduleId() == null && !mayHaveSchedule()) {
                    throw e;
                }
                try {
                    String scheduleId = ids().repaymentScheduleId() != null ? ids().repaymentScheduleId()
                            : findSchedule(loan);
                    int paid = payOffSchedule(client, scheduleId, ids().loanId(), now);
                    Loan again = client.getLoan(ids().loanId());
                    return Done.ok(before + " -> " + close(again).value().getLoanStatus()
                            + " (after marking " + paid + " installment(s) paid; first close: " + Failures.describe(e)
                            + ")" + found);
                } catch (Exception second) {
                    throw new StepFailedException(CLOSE_LOAN, reason(second) + " (first close: "
                            + Failures.describe(e) + ")");
                }
            }
        }

        private Support.Transition<Loan> close(Loan read) throws Exception {
            String loanId = ids().loanId();
            return Support.transition(CLOSE_LOAN, () -> client.updateLoan(closing(read, now)),
                    () -> client.getLoan(loanId), l -> l.getLoanStatus() == LoanStatus.CLOSED);
        }

        /** Whether the run may hold a schedule it has no id for, including after a Lambda failure that left no row. */
        private boolean mayHaveSchedule() {
            return ran(CreateRepaymentSchedule.class.getSimpleName()) || ctx.parameters().scope().includeRepayments()
                    && state.failed() == null && ran(StepPlan.CREATE_LOAN);
        }

        private boolean ran(String step) {
            return state.results().stream().anyMatch(r -> step.equals(r.step()));
        }

        /** Finds a schedule whose create answer was lost by sending the run's plan again. */
        private String findSchedule(Loan loan) throws Exception {
            RepaymentSchedule schedule = client.createRepaymentSchedule(ids().loanId(), now,
                    Installments.plan(loan, now));
            String id = Support.require(CLOSE_LOAN, "repaymentScheduleId", schedule.getRepaymentScheduleId());
            state = state.withRepaymentScheduleId(id);
            return id;
        }

        private Optional<String> otherOwner(Loan loan) {
            String caId = loan.getCreditApprovalId();
            if (ids().creditApprovalId() != null && caId != null && !caId.equals(ids().creditApprovalId())) {
                return Optional.of("another credit approval");
            }
            String product = loan.getProductCode();
            return product != null && !product.equals(ctx.config().product().productCode())
                    ? Optional.of("another product") : Optional.empty();
        }

        private Done closeCreditApproval() throws Exception {
            String id = ids().creditApprovalId();
            CreditApproval ca = client.getCreditApproval(id);
            if (ca.getCreditApprovalStatus() == CreditApprovalStatus.CLOSED) {
                return Done.skipped("credit approval already CLOSED");
            }
            CreditApprovalStatus after;
            String note;
            try {
                Support.Transition<CreditApproval> closed = closeOnce(id);
                after = closed.value().getCreditApprovalStatus();
                note = closed.note();
            } catch (LPGRequestException e) {
                if (!Failures.lpgSays(e, 403, LOAN_ACTIVE) || !loanClosed(ca)) {
                    throw e;
                }
                pause.sleep(SETTLE);
                Support.Transition<CreditApproval> again = closeOnce(id);
                after = again.value().getCreditApprovalStatus();
                note = " (second try, once its loan read CLOSED" + again.note() + ")";
            }
            return after == CreditApprovalStatus.CLOSED ? Done.ok(ca.getCreditApprovalStatus() + " -> " + after + note)
                    : Done.stillOpen("creditApproval=" + after + " still open after close");
        }

        private Support.Transition<CreditApproval> closeOnce(String id) throws Exception {
            return Support.transition(CLOSE_CREDIT_APPROVAL, () -> client.closeCreditApproval(id, now),
                    () -> client.getCreditApproval(id),
                    c -> c.getCreditApprovalStatus() == CreditApprovalStatus.CLOSED);
        }

        /**
         * After a close refused for an active loan, closes the run's loan if needed and returns whether it reads
         * CLOSED.
         */
        private boolean loanClosed(CreditApproval ca) throws Exception {
            if (ids().loanId() == null) {
                if (act("Cleanup.findLoan", ca.getCreditApprovalId(), () -> findLoan(ca)).isFailed()) {
                    return false;
                }
                act(CLOSE_LOAN, ids().loanId(), this::closeLoan);
            }
            return client.getLoan(ids().loanId()).getLoanStatus() == LoanStatus.CLOSED;
        }

        private Done findLoan(CreditApproval ca) {
            String caId = ca.getCreditApprovalId();
            if (state.runId() == null) {
                return Done.stillOpen(NOT_REUSABLE + "creditApprovalId=" + caId
                        + " (it has an ACTIVE loan, and without the runId its key cannot be rebuilt)");
            }
            try {
                Loan loan = client.createLoan(CreateLoan.request(ctx, state.runId(), caId, ca.getDetails()));
                String loanId = Support.require("Cleanup.findLoan", "loanId", loan.getLoanId());
                if (loan.getCreditApprovalId() != null && !loan.getCreditApprovalId().equals(caId)) {
                    return Done.stillOpen(NOT_REUSABLE + "creditApprovalId=" + caId
                            + " (the run's loan key returned another credit approval's loan; it was not closed)");
                }
                state = state.withLoanId(loanId);
                return Done.ok("the run's loan key returned loan " + loanId + " on this credit approval (the lost one,"
                        + " or a new one if the first create never reached LPG); closed below");
            } catch (Exception e) {
                return Done.stillOpen(NOT_REUSABLE + "creditApprovalId=" + caId
                        + " (it has an ACTIVE loan that could not be found: " + reason(e) + ")");
            }
        }

        /** Abandons the application, reusing an earlier read; a CLOSED one is reported as not reusable. */
        private Done abandonApplication() throws Exception {
            Application app = application != null ? application : client.getApplication(ids().applicationId());
            if (application == null && app.getApplicationStatus() == ApplicationStatus.CLOSED) {
                return Done.stillOpen(NOT_REUSABLE + "applicationId=" + ids().applicationId() + " (it is CLOSED, so"
                        + " it has a credit approval the run has no id for)");
            }
            if (ended(app.getApplicationStatus())) {
                return Done.skipped("application already " + app.getApplicationStatus());
            }
            String applicationId = ids().applicationId();
            Support.Transition<Application> abandoned = Support.transition(ABANDON,
                    () -> client.abandonApplication(applicationId, now, ApplicationAbandonCode.UNFINISHED_APPLICATION),
                    () -> client.getApplication(applicationId),
                    a -> a.getApplicationStatus() == ApplicationStatus.ABANDONED
                            || a.getApplicationStatus() == ApplicationStatus.REJECTED);
            if (abandoned.value().getApplicationStatus() == ApplicationStatus.CLOSED) {
                // A CLOSED application means a credit approval exists that the run has no id for.
                return Done.stillOpen(NOT_REUSABLE + "applicationId=" + applicationId + " (it read CLOSED after the"
                        + " abandon, so it has a credit approval the run has no id for)");
            }
            return Done.ok(app.getApplicationStatus() + " -> " + abandoned.value().getApplicationStatus()
                    + abandoned.note());
        }

        private Done unlockAccountTwice() throws Exception {
            try {
                return unlockAccount();
            } catch (Exception first) {
                pause.sleep(SETTLE);
                try {
                    Done second = unlockAccount();
                    return new Done(second.status(), second.message() + " (second try; first: " + reason(first)
                            + ")");
                } catch (Exception second) {
                    throw new StepFailedException(UNLOCK, reason(second) + " (second try; first: " + reason(first)
                            + ")");
                }
            }
        }

        private Done unlockAccount() throws Exception {
            String id = ids().accountLockId();
            return unlessLockNotFound(() -> {
                AccountLock lock = client.getAccountLock(id);
                if (lock.getAccountLockStatus() == AccountLockStatus.UNLOCKED) {
                    return Done.skipped("account lock already UNLOCKED");
                }
                return Done.ok(lock.getAccountLockStatus() + " -> "
                        + client.unlockAccount(id, UNLOCK_REASON).getAccountLockStatus());
            }).orElseGet(() -> Done.skipped("account lock released (not found)"));
        }

        private Optional<Done> unlessLockNotFound(Action action) throws Exception {
            try {
                return Optional.of(action.run());
            } catch (LPGRequestException e) {
                if (isLockNotFound(e)) {
                    return Optional.empty();
                }
                throw e;
            }
        }

        private void verify() {
            int before = rows.size();
            if (ids().loanId() != null) {
                act("Cleanup.verifyLoan", ids().loanId(), () -> {
                    LoanStatus status = client.getLoan(ids().loanId()).getLoanStatus();
                    return closedOrOpen("loan", status, status == LoanStatus.CLOSED);
                });
            }
            if (ids().creditApprovalId() != null) {
                act("Cleanup.verifyCreditApproval", ids().creditApprovalId(), () -> {
                    CreditApprovalStatus status =
                            client.getCreditApproval(ids().creditApprovalId()).getCreditApprovalStatus();
                    return closedOrOpen("creditApproval", status, status == CreditApprovalStatus.CLOSED);
                });
            }
            if (ids().applicationId() != null) {
                act("Cleanup.verifyApplication", ids().applicationId(), () -> {
                    ApplicationStatus status = client.getApplication(ids().applicationId()).getApplicationStatus();
                    return closedOrOpen("application", status, ended(status));
                });
            }
            if (ids().accountLockId() != null) {
                act("Cleanup.verifyAccountLock", ids().accountLockId(), this::verifyAccountLock);
            }
            if (rows.size() == before) {
                rows.add(new StepResult("Cleanup.verify", StepResult.SUCCEEDED, 0, "nothing to verify"));
            }
        }

        /** Counts the lock released only when it reads UNLOCKED or is not found. */
        private Done verifyAccountLock() throws Exception {
            return unlessLockNotFound(() -> {
                AccountLockStatus status = client.getAccountLock(ids().accountLockId()).getAccountLockStatus();
                return closedOrOpen("accountLock", status, status == AccountLockStatus.UNLOCKED);
            }).orElseGet(() -> Done.ok("accountLock=released (not found)"));
        }

        /**
         * Runs one action and adds its row; a failure, or too little time before the deadline, becomes a FAILED row.
         */
        private StepResult act(String name, String id, Action action) {
            long start = System.nanoTime();
            StepResult row;
            if (ctx.clock().instant().plus(RESERVE).isAfter(ctx.deadline())) {
                row = new StepResult(name, StepResult.FAILED, 0, NOT_STARTED).withId(id);
                rows.add(row);
                return row;
            }
            try {
                Done done = action.run();
                row = new StepResult(name, done.status(), StepDispatcher.elapsedMs(start), done.message());
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                row = new StepResult(name, StepResult.FAILED, StepDispatcher.elapsedMs(start), reason(e));
            }
            row = row.withId(id);
            rows.add(row);
            return row;
        }
    }

    /** Marks every unpaid installment paid and returns the count; a schedule for another loan is not changed. */
    static int payOffSchedule(LendingPartnerGatewayClient client, String scheduleId, String loanId, Date now)
            throws Exception {
        RepaymentSchedule schedule = client.getRepaymentSchedule(scheduleId);
        if (schedule.getLoanId() != null && !schedule.getLoanId().equals(loanId)) {
            throw new StepFailedException(CLOSE_LOAN, NOT_REUSABLE + "loanId=" + loanId
                    + " (repayment schedule " + scheduleId + " names another loan; it was not changed)");
        }
        List<Repayment> repayments = new ArrayList<>(Installments.of(schedule));
        int marked = 0;
        for (int i = 0; i < repayments.size(); i++) {
            if (repayments.get(i).getRepaymentStatus() == RepaymentStatus.UNPAID) {
                repayments.set(i, Installments.paid(repayments.get(i), now));
                marked++;
            }
        }
        if (marked > 0) {
            client.updateRepaymentSchedule(Installments.withRepayments(schedule, repayments));
        }
        return marked;
    }

    /** A copy of the loan set to CLOSED with zero balances and a closedOn after createdOn, no later than now. */
    static Loan closing(Loan read, Date now) {
        Loan loan = Support.mapper().convertValue(read, Loan.class);
        LoanDetails details = loan.getDetails() == null ? new LoanDetails() : loan.getDetails();
        Date earliest = Date.from(now.toInstant().minus(5, ChronoUnit.SECONDS));
        Date createdOn = details.getCreatedOn();
        Date afterCreated = createdOn == null ? earliest : Date.from(createdOn.toInstant().plusSeconds(1));
        details.setOutstandingPrincipalBalance(ZERO);
        details.setPastDueAmount(ZERO);
        details.setPastDuePeriod(0);
        Date closedOn = afterCreated.after(earliest) ? afterCreated : earliest;
        details.setClosedOn(closedOn.after(now) ? now : closedOn);
        loan.setDetails(details);
        loan.setLoanStatus(LoanStatus.CLOSED);
        return loan;
    }

    private static boolean ended(ApplicationStatus status) {
        return status != null && APPLICATION_DONE.contains(status);
    }

    /** Matches by HTTP status and message rather than exception class, so a 400 and a 404 are handled alike. */
    static boolean isLockNotFound(LPGRequestException e) {
        return Failures.lpgSays(e, 400, LOCK_NOT_FOUND) || Failures.lpgSays(e, 404, LOCK_NOT_FOUND);
    }

    private static String reason(Exception e) {
        return e instanceof StepFailedException failed ? failed.result().message() : Failures.describe(e);
    }

    private static Done closedOrOpen(String resource, Enum<?> status, boolean done) {
        return done ? Done.ok(resource + "=" + status) : Done.stillOpen(resource + "=" + status + " still open");
    }
}
