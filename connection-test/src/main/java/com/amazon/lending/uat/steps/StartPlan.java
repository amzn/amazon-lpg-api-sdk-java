/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.Domain.ACCOUNT_LOCK;
import static com.amazon.lending.uat.steps.Domain.APPLICATION;
import static com.amazon.lending.uat.steps.Domain.CREDIT_APPROVAL;
import static com.amazon.lending.uat.steps.Domain.EXPIRED;
import static com.amazon.lending.uat.steps.Domain.LOAN;
import static com.amazon.lending.uat.steps.Domain.OFFER;
import static com.amazon.lending.uat.steps.Domain.RELEASED;
import static com.amazon.lending.uat.steps.Domain.REPAYMENTS;
import static com.amazon.lending.uat.steps.Domain.REPORTING;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where a run from an LPG id starts: from what LPG said about the id, the stage that goes on from it and the steps of
 * that stage the partner's resource has done, or a refusal saying what to give instead. A pure decision: it reads
 * nothing and changes nothing; {@link StartFromId} does the read and calls it.
 *
 * <pre>
 * Given                                     Stage            Done steps
 * none                                      Offer            -
 * offer OPEN                                Offer            CreateOffer
 * offer INQUIRED                            Application      -
 * application CREATED                       Application      CreateApplication
 * application RECEIVED                      Application      CreateApplication, ReceiveApplication
 * application APPROVED, no lock             Application      Create, Receive, ApproveApplication
 * application APPROVED, lock required       AccountLock      -
 * application CONFIRMED, lock LOCKED        AccountLock      LockAccountAndConfirm
 * application CONFIRMED, lock confirmed     CreditApproval   -
 *   (or no lock)
 * credit approval ACTIVE                    Loan             -
 * loan ACTIVE                               Reporting        - (Repayments with repayments)
 * </pre>
 *
 * A reject or abandon run goes on only from an offer INQUIRED (the application stage makes its application) or an
 * application CREATED or RECEIVED that names its offer; repayments only from a loan whose term is in months (its
 * unit read case-insensitively, or that LPG gives no term for). Anything else is refused, with what to give
 * instead: an OPEN offer (LPG takes an application only on an INQUIRED one), an id LPG gives no status for, and an
 * APPROVED or CONFIRMED application it gives no account-lock flag for, too.
 */
public final class StartPlan {
    /** The id types a run starts from, as LPG's ids name them, and in words. */
    static final Map<String, String> TYPES = Map.of("offer", "offer", "application", "application",
            "creditapproval", "credit approval", "loan", "loan");
    /** The id types a run cannot start from, and what to give instead. */
    static final Map<String, String> INSTEAD = Map.of("accountlock", "an account lock id: give its application's id",
            "repaymentschedule", "a repayment schedule id: give its loan's id");

    /** What a reject or abandon run starts from. */
    private static final String ENDS_FROM = "your offer's id, INQUIRED, or your application's id, CREATED or RECEIVED";

    private static final List<String> RECEIVED_DONE = List.of("CreateApplication", "ReceiveApplication");
    private static final List<String> APPROVED_DONE = List.of("CreateApplication", "ReceiveApplication",
            "ApproveApplication");

    private StartPlan() {
    }

    /** What the run asks for: its scenario (happy, reject, abandon) and whether it runs the repayments. */
    public record Run(String scenario, boolean repayments) {
        boolean happy() {
            return StepPlan.HAPPY.equals(scenario);
        }
    }

    /**
     * What LPG said about the id: its type word and status (empty or null if LPG gave none), for an application its
     * lock and whether it names an offer, and for a loan its term unit.
     */
    public record Found(String type, String status, Lock lock, boolean offerNamed, String termUnit) {
        /** An offer, credit approval or loan: only its status counts. */
        public static Found of(String type, String status) {
            return new Found(type, status, Lock.NONE, false, null);
        }
    }

    /**
     * An application's account lock, as LPG said.
     *
     * @param required the application's account-lock flag, or null if LPG gave none
     * @param named whether the application names a lock
     * @param status the lock's status when it was read (empty or null if not read, or LPG gave none)
     */
    public record Lock(Boolean required, boolean named, String status) {
        /** No lock known: not an application. */
        public static final Lock NONE = new Lock(null, false, null);
    }

    /** The decision: a stage to run, or a refusal. */
    public sealed interface Decision permits Go, Refuse {
    }

    /**
     * Run {@code stage}, its {@code done} steps passing through; {@code lockRequired} is the lock flag to carry, or
     * null when none is known yet (this run's own approval sets it) or none is needed (a stage after the
     * application's).
     */
    public record Go(String stage, List<String> done, Boolean lockRequired) implements Decision {
    }

    /** Nothing runs; {@code message} says what was found and what to give instead. */
    public record Refuse(String message) implements Decision {
    }

    /**
     * The refusal of a run before LPG is read: a test of its own, an id of a type no run starts from, or a test that
     * needs another type. Empty when the id should be read.
     *
     * @param type the id's type word, or null for a run with no id
     */
    public static Optional<Refuse> before(String type, Run run) {
        if (StepPlan.ALL.equals(run.scenario())) {
            return refuse("scenario all is a test of its own: ./uat.sh run all");
        }
        if (type == null) {
            return !run.happy() ? refuse(article(run.scenario()) + " run needs " + ENDS_FROM)
                    : run.repayments() ? refuse("repayments needs your loan's id, ACTIVE") : Optional.empty();
        }
        if (INSTEAD.containsKey(type)) {
            return refuse("that is " + INSTEAD.get(type));
        }
        if (!TYPES.containsKey(type)) {
            return refuse("a run starts from an offer, application, credit approval or loan id, not " + article(type)
                    + " id");
        }
        if (!run.happy() && !"application".equals(type) && !"offer".equals(type)) {
            return refuse(article(run.scenario()) + " run needs " + ENDS_FROM + ", not " + article(TYPES.get(type))
                    + " id");
        }
        if (run.repayments() && !"loan".equals(type)) {
            return refuse("repayments needs your loan's id, ACTIVE, not " + article(TYPES.get(type)) + " id");
        }
        return Optional.empty();
    }

    /** What a refusal says to do when the partner's resource is done with: one wording, the seller kept. */
    static final String NEW_OFFER = "start from a new offer (./uat.sh run offer, with the same merchantIndex)";

    /** Whether {@code id}, in LPG's form, has a type a run starts from or names what to give instead of. */
    public static boolean namesIdType(String id) {
        String[] parts = id.split("\\.");
        return parts.length > 2 && (TYPES.containsKey(parts[2]) || INSTEAD.containsKey(parts[2]));
    }

    /** Where a run with no id starts: the offer stage, making a new offer. */
    public static Go none() {
        return new Go(OFFER, List.of(), null);
    }

    /**
     * Whether a read of the application's lock is needed: a CONFIRMED application that requires a lock and names one.
     * The one case the application's own read cannot settle: whether its lock is confirmed yet.
     */
    public static boolean needsLock(Found application) {
        return "CONFIRMED".equals(application.status()) && Boolean.TRUE.equals(application.lock().required())
                && application.lock().named();
    }

    /**
     * Where a run from {@code found} starts for {@code run}, {@link #before} having passed.
     *
     * @throws IllegalArgumentException for a type no run starts from, which {@link #before} refuses
     */
    public static Decision of(Found found, Run run) {
        String status = found.status();
        if (none(status)) {
            return new Refuse("LPG gives no status for your " + kind(found.type()) + "; a run needs to know where"
                    + " it stands");
        }
        return switch (found.type()) {
            case "offer" -> offer(status, run);
            case "application" -> application(found, run);
            case "creditapproval" -> "ACTIVE".equals(status) ? new Go(LOAN, List.of(), null)
                    : new Refuse("your credit approval is " + status + "; a run needs it ACTIVE, or " + NEW_OFFER);
            case "loan" -> loan(found, run);
            default -> throw notStartable(found.type());
        };
    }

    /** The word for {@code type}, one of {@link #TYPES}. */
    private static String kind(String type) {
        String kind = TYPES.get(type);
        if (kind == null) {
            throw notStartable(type);
        }
        return kind;
    }

    private static IllegalArgumentException notStartable(String type) {
        return new IllegalArgumentException("no run starts from " + article(type) + " id");
    }

    private static Decision offer(String status, Run run) {
        // LPG takes an application only on an INQUIRED offer: the offer stage inquires an OPEN one.
        if ("OPEN".equals(status)) {
            return run.happy() ? new Go(OFFER, List.of("CreateOffer"), null) : new Refuse("your offer is OPEN; "
                    + article(run.scenario()) + " run needs it INQUIRED: ./uat.sh run <offer id> inquires it first");
        }
        // The application stage makes the application, then ends it as the run's scenario says.
        if ("INQUIRED".equals(status)) {
            return new Go(APPLICATION, List.of(), null);
        }
        return new Refuse(switch (status) {
            case "APPLIED" -> "your offer is APPLIED: it has an application; give the application's id";
            case EXPIRED -> "your offer has expired (or its application ended): " + NEW_OFFER;
            default -> "your offer is " + status + "; " + (run.happy() ? "a run needs it OPEN or INQUIRED"
                    : article(run.scenario()) + " run needs it INQUIRED");
        });
    }

    private static Decision application(Found app, Run run) {
        String status = app.status();
        boolean early = "CREATED".equals(status) || "RECEIVED".equals(status);
        if (!run.happy() && !early) {
            return new Refuse("your application is " + status + "; " + article(run.scenario()) + " run needs it"
                    + " CREATED or RECEIVED");
        }
        // Ending the application is final: a reject or abandon run checks its offer reads ended after, so it needs one.
        if (!run.happy() && !app.offerNamed()) {
            return new Refuse("your application names no offer; " + article(run.scenario()) + " run checks that its"
                    + " offer reads ended, so it needs one");
        }
        // CREATED or RECEIVED: this run's approval sets the lock flag, so none is carried.
        if ("CREATED".equals(status)) {
            return new Go(APPLICATION, List.of("CreateApplication"), null);
        }
        if ("RECEIVED".equals(status)) {
            return new Go(APPLICATION, RECEIVED_DONE, null);
        }
        if ("CLOSED".equals(status)) {
            return new Refuse("your application is CLOSED: it has a credit approval; give its credit approval id");
        }
        if (!"APPROVED".equals(status) && !"CONFIRMED".equals(status)) {
            return new Refuse("your application is " + status + "; a run needs it CREATED, RECEIVED, APPROVED or"
                    + " CONFIRMED");
        }
        if (app.lock().required() == null) {
            return new Refuse("your application is " + status + ", and LPG gave no account-lock flag for it; a run"
                    + " needs to know whether it has a lock");
        }
        boolean lock = app.lock().required();
        if ("APPROVED".equals(status)) {
            return lock ? new Go(ACCOUNT_LOCK, List.of(), true) : new Go(APPLICATION, APPROVED_DONE, false);
        }
        if (!lock) {
            return new Go(CREDIT_APPROVAL, List.of(), false);
        }
        if (!app.lock().named()) {
            return new Refuse("your application requires an account lock and names none");
        }
        if (none(app.lock().status())) {
            return new Refuse("LPG gives no status for your application's account lock; a run needs it LOCKED or"
                    + " PARTNER_CONFIRMED");
        }
        return switch (app.lock().status()) {
            case "LOCKED" -> new Go(ACCOUNT_LOCK, List.of("LockAccountAndConfirm"), true);
            case "PARTNER_CONFIRMED" -> new Go(CREDIT_APPROVAL, List.of(), true);
            case RELEASED -> new Refuse("your application's account lock is released (LPG finds none); a run needs it"
                    + " LOCKED or PARTNER_CONFIRMED");
            default -> new Refuse("your application's account lock is " + app.lock().status() + "; a run needs it"
                    + " LOCKED or PARTNER_CONFIRMED");
        };
    }

    private static Decision loan(Found loan, Run run) {
        if (!"ACTIVE".equals(loan.status())) {
            // A CLOSED loan is done with; an OVERDUE or COLLECTIONS one is still open on the seller.
            String instead = "CLOSED".equals(loan.status()) ? ", or " + NEW_OFFER : "";
            return new Refuse("your loan is " + loan.status() + "; a run needs it ACTIVE" + instead);
        }
        if (run.repayments() && loan.termUnit() != null && !"MONTH".equals(CreateLoan.unit(loan.termUnit()))) {
            return new Refuse("repayments needs a loan whose term is in months (installments are monthly); yours is in "
                    + loan.termUnit());
        }
        return new Go(run.repayments() ? REPAYMENTS : REPORTING, List.of(), null);
    }

    /** Whether LPG gave no status. */
    private static boolean none(String status) {
        return status == null || status.isEmpty();
    }

    private static Optional<Refuse> refuse(String message) {
        return Optional.of(new Refuse(message));
    }

    /** {@code offer} as {@code an offer}. */
    static String article(String kind) {
        return (!kind.isEmpty() && "aeiou".indexOf(kind.charAt(0)) >= 0 ? "an " : "a ") + kind;
    }
}
