/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import static com.amazon.lending.uat.steps.Domain.ACCOUNT_LOCK;
import static com.amazon.lending.uat.steps.Domain.ACCOUNT_LOCK_ID;
import static com.amazon.lending.uat.steps.Domain.APPLICATION;
import static com.amazon.lending.uat.steps.Domain.APPLICATION_ID;
import static com.amazon.lending.uat.steps.Domain.CREDIT_APPROVAL;
import static com.amazon.lending.uat.steps.Domain.CREDIT_APPROVAL_ID;
import static com.amazon.lending.uat.steps.Domain.LOAN;
import static com.amazon.lending.uat.steps.Domain.LOAN_ID;
import static com.amazon.lending.uat.steps.Domain.OFFER;
import static com.amazon.lending.uat.steps.Domain.OFFER_ID;
import static com.amazon.lending.uat.steps.Domain.REPAYMENTS;
import static com.amazon.lending.uat.steps.Domain.REPORTING;

import com.amazon.lending.uat.steps.CreateOffer;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A run from an LPG id (the FromId state machine), as the CLI and the report tell it: where it started, what the stage
 * changes on the partner's resources, what is open after it, the commands to go on and to clean up. Nothing is cleaned
 * up by such a run.
 *
 * @param start where the run started: the id given, what LPG said of it, the stage and the steps it had done
 * @param planned the stage's steps this run ran or was to run: the stage's steps less the done ones
 * @param changes what the stage changes on the partner's resources, in words
 * @param open every id open after the run, the partner's marked
 * @param next the commands that go on from what is open, when the run passed
 * @param cleanupCommand the command that closes what is open
 */
public record IdRun(Start start, List<String> planned, List<String> changes, List<Open> open, List<String> next,
        String cleanupCommand) {

    /**
     * Where a run from an id started.
     *
     * @param id the id given, or null for a run from nothing (the offer stage)
     * @param type the id's resource in words, e.g. {@code application}; {@code nothing} with no id
     * @param status its LPG status when read, or empty
     * @param stage the stage the run started at, e.g. {@code Application}, or empty when it did not get that far
     * @param done the stage's steps the partner's resource had done
     */
    public record Start(String id, String type, String status, String stage, List<String> done) {
    }

    public String id() {
        return start.id();
    }

    public String type() {
        return start.type();
    }

    public String status() {
        return start.status();
    }

    public String stage() {
        return start.stage();
    }

    public List<String> done() {
        return start.done();
    }

    /** An id open after the run: its resource, its last status known, and whether the partner gave it. */
    public record Open(String kind, String id, String status, boolean yours) {
        /** {@code application <id> CONFIRMED (yours)}. */
        public String line() {
            return kind + " " + id + " " + status + (yours ? " (yours)" : " (made by this run)");
        }
    }

    /** Lays out a run from an id in a few words: {@code the application stage}. */
    public static String stageWords(String stage) {
        return "the " + PdfReport.stageLabel(stage).toLowerCase(Locale.ROOT) + " stage";
    }

    /**
     * The run from an id {@code state} records, if it is one.
     *
     * @param run the execution's name, for the cleanup command
     * @param scenario happy, reject or abandon
     * @param passed whether the run passed, so the next commands apply
     * @param seller the merchantIndex the run was given, or null when none
     */
    public static Optional<IdRun> of(RunState state, String run, String scenario, boolean passed, Integer seller) {
        RunState.FromId from = state.fromId();
        if (from == null) {
            return Optional.empty();
        }
        String stage = Objects.requireNonNullElse(from.stage(), "");
        List<String> steps = stage.isEmpty() ? List.of() : stageSteps(stage, scenario,
                Boolean.TRUE.equals(state.accountLockRequired()));
        List<String> planned = steps.stream().filter(s -> !from.doneSteps().contains(s)).toList();
        List<Open> open = open(state, from);
        // A run from nothing whose CreateOffer got no answer has no offer id, but an offer may exist.
        if (open.isEmpty() && state.ids().offerId() == null && state.results().stream().anyMatch(r ->
                CreateOffer.mayExist(r.step(), r.status(), r.message()))) {
            open = List.of(new Open("offer", CreateOffer.NO_ID, "may exist", false));
        }
        String suffix = seller == null ? "" : " merchantIndex=" + seller;
        // A loan priced by a repayment rate has no repayments test, so Next does not offer it.
        boolean repayable = state.terms() == null || state.terms().values().repaymentRate() == null;
        List<String> next = passed ? next(stage, scenario, state.ids(), suffix, repayable) : List.of();
        return Optional.of(new IdRun(new Start(from.id(), Objects.requireNonNullElse(from.type(), ""),
                Objects.requireNonNullElse(from.status(), ""), stage, from.doneSteps()), planned,
                changes(from, scenario, Boolean.TRUE.equals(state.accountLockRequired()), byLpg(state)), open, next,
                nothingToClose(open, state) ? "" : "./uat.sh cleanup " + run));
    }

    /** What an approval LPG confirmed left the application at, in words; empty when LPG did not confirm it. */
    private static Optional<String> byLpg(RunState state) {
        return Boolean.TRUE.equals(state.confirmedOnApproval()) ? Optional.of("CONFIRMED" + (state.ids()
                .accountLockId() == null ? "" : " with its account lock LOCKED") + ", as LPG confirmed it on approval")
                : Optional.empty();
    }

    /**
     * Whether cleanup has nothing it can close: what is open is at most an offer (it expires), and no application the
     * run may have made without an id.
     */
    public static boolean nothingToClose(List<Open> open, RunState state) {
        return open.stream().allMatch(o -> "offer".equals(o.kind())) && !lostApplication(state);
    }

    /**
     * Whether the run's application stage may have made an application it has no id for (its create's answer lost, or
     * the run stopped): then a cleanup of its offer finds and abandons it.
     */
    public static boolean lostApplication(RunState state) {
        return state.fromId() != null && APPLICATION.equals(state.fromId().stage())
                && state.ids().applicationId() == null && state.ids().offerId() != null;
    }

    /**
     * The steps of {@code stage}, in order, as its state machine runs them for {@code scenario}, LPG asking for the
     * account lock when {@code lock}: the steps the template's stage machine for {@code stage} calls, in its order.
     *
     * @throws IllegalArgumentException for a stage not in {@link Domain#STAGES}
     */
    public static List<String> stageSteps(String stage, String scenario, boolean lock) {
        return switch (stage) {
            case OFFER -> List.of("CreateOffer", "InquireOffer");
            case APPLICATION -> switch (scenario) {
                case StepPlan.REJECT -> List.of("CreateApplication", "ReceiveApplication", "RejectApplication",
                        "VerifyRejected");
                case StepPlan.ABANDON -> List.of("CreateApplication", "ReceiveApplication", "AbandonApplication",
                        "VerifyAbandoned");
                default -> lock ? List.of("CreateApplication", "ReceiveApplication", "ApproveApplication")
                        : List.of("CreateApplication", "ReceiveApplication", "ApproveApplication", "ConfirmApplication");
            };
            case ACCOUNT_LOCK -> List.of("LockAccountAndConfirm", "ConfirmAccountLock");
            case CREDIT_APPROVAL -> List.of("CreateCreditApproval");
            case LOAN -> List.of(StepPlan.CREATE_LOAN);
            case REPAYMENTS -> StepPlan.REPAYMENTS;
            case REPORTING -> List.of("ReportLoanData");
            default -> throw new IllegalArgumentException("not a stage: " + stage);
        };
    }

    /**
     * What the stage {@code from} names will do to the partner's resources, in words, before it runs. {@code lock}:
     * whether an account lock is next, or null when the plan cannot know yet (LPG says so on approval).
     */
    public static List<String> planned(RunState.FromId from, String scenario, Boolean lock) {
        return changes(from, scenario, lock, Optional.empty());
    }

    /**
     * What the stage does to the partner's resources, in words; none for a run from nothing. {@code byLpg}: what LPG's
     * approval left the application at when it confirmed it on approval, which a report knows and a plan does not;
     * empty when LPG did not.
     */
    static List<String> changes(RunState.FromId from, String scenario, Boolean lock, Optional<String> byLpg) {
        String status = Objects.requireNonNullElse(from.status(), "");
        String stage = Objects.requireNonNullElse(from.stage(), "");
        if (from.id() == null || stage.isEmpty()) {
            return List.of();
        }
        String ended = switch (scenario) {
            case StepPlan.REJECT -> "REJECTED";
            case StepPlan.ABANDON -> "ABANDONED";
            default -> null;
        };
        return switch (stage) {
            case OFFER -> List.of("your offer will go OPEN -> INQUIRED");
            case APPLICATION -> "offer".equals(from.type()) ? List.of("an application is created on your offer, which"
                    + " goes INQUIRED -> APPLIED" + (ended == null ? "; the new application goes CREATED -> "
                    + happyEnd(lock, byLpg) : "; then the application is " + ended + ", and the offer ends"))
                    : List.of("your application will go " + status + " -> " + (ended != null ? ended
                    + ", and its offer ends" : happyEnd(lock, byLpg)));
            case ACCOUNT_LOCK -> "APPROVED".equals(status)
                    ? List.of("your application will go APPROVED -> CONFIRMED with an account lock, which goes LOCKED"
                            + " -> PARTNER_CONFIRMED")
                    : List.of("your application's account lock will go LOCKED -> PARTNER_CONFIRMED");
            case CREDIT_APPROVAL -> List.of("a credit approval is created for your application, and LPG closes the"
                    + " application (CONFIRMED -> CLOSED) when it is");
            case LOAN -> List.of("a loan is created on your credit approval (it stays ACTIVE; it cannot close while"
                    + " the loan is open; on a 3PAR loan, LPG may refuse a second automated-repayments loan on the"
                    + " same seller until this one is closed)");
            case REPAYMENTS -> List.of("a repayment schedule is uploaded for your loan, and installment 1 marked"
                    + " paid (on a 3PAR loan none is: Amazon collects, so the schedule stays unpaid, and"
                    + " ./uat.sh cleanup <loan id> can still close the loan)");
            default -> List.of("loan data is reported for your loan (its status does not change)");
        };
    }

    /**
     * The status a happy run leaves the application in: {@code byLpg} when LPG's auto-confirm set it, else APPROVED
     * when its account lock is next, else CONFIRMED; with {@code lock} not yet known, CONFIRMED or APPROVED.
     */
    private static String happyEnd(Boolean lock, Optional<String> byLpg) {
        if (lock == null) {
            return byLpg.orElse("CONFIRMED") + " (or APPROVED, if LPG asks for an account lock: its account lock is"
                    + " next then: ./uat.sh run <application id>)";
        }
        return lock ? byLpg.orElse("APPROVED") + " (its account lock is next: ./uat.sh run <application id> then)"
                : byLpg.orElse("CONFIRMED");
    }

    private static final String APPROVE = "ApproveApplication";

    /** What each step, once passed, leaves its resources at: the id field and the status, LPG's couplings too. */
    private static final Map<String, List<String[]>> EFFECTS = Map.ofEntries(
            Map.entry("CreateOffer", List.<String[]>of(new String[] {OFFER_ID, "OPEN"})),
            Map.entry("InquireOffer", List.<String[]>of(new String[] {OFFER_ID, "INQUIRED"})),
            Map.entry("CreateApplication", List.of(new String[] {APPLICATION_ID, "CREATED"},
                    new String[] {OFFER_ID, "APPLIED"})),
            Map.entry("ReceiveApplication", List.<String[]>of(new String[] {APPLICATION_ID, "RECEIVED"})),
            Map.entry(APPROVE, List.<String[]>of(new String[] {APPLICATION_ID, "APPROVED"})),
            Map.entry("ConfirmApplication", List.<String[]>of(new String[] {APPLICATION_ID, "CONFIRMED"})),
            Map.entry("LockAccountAndConfirm", List.of(new String[] {APPLICATION_ID, "CONFIRMED"},
                    new String[] {ACCOUNT_LOCK_ID, "LOCKED"})),
            Map.entry("ConfirmAccountLock", List.<String[]>of(new String[] {ACCOUNT_LOCK_ID, "PARTNER_CONFIRMED"})),
            Map.entry("RejectApplication", List.<String[]>of(new String[] {APPLICATION_ID, "REJECTED"})),
            Map.entry("AbandonApplication", List.<String[]>of(new String[] {APPLICATION_ID, "ABANDONED"})),
            Map.entry("CreateCreditApproval", List.of(new String[] {CREDIT_APPROVAL_ID, "ACTIVE"},
                    new String[] {APPLICATION_ID, "CLOSED"})),
            Map.entry(StepPlan.CREATE_LOAN, List.<String[]>of(new String[] {LOAN_ID, "ACTIVE"})));

    /**
     * Every id in the state that is not ended, child first, with the status the run left it at: the given one's as
     * LPG read it, then each passed step's effect. An approval LPG confirmed leaves the application CONFIRMED, and
     * the lock it named LOCKED, whether or not the run went on from it. An offer with an application is the
     * application's, not listed.
     */
    private static List<Open> open(RunState state, RunState.FromId from) {
        Map<String, String> status = new LinkedHashMap<>();
        Domain.KINDS.keySet().forEach(field -> {
            String given = field(from.given(), field);
            if (given != null) {
                status.put(field, ACCOUNT_LOCK_ID.equals(field) ? ACCOUNT_LOCK.equals(from.stage()) ? "LOCKED"
                        : "PARTNER_CONFIRMED" : Objects.requireNonNullElse(from.status(), "open"));
            }
        });
        for (StepResult r : state.results()) {
            if (StepResult.SUCCEEDED.equals(r.status())) {
                EFFECTS.getOrDefault(r.step(), List.of()).forEach(e -> status.put(e[0], e[1]));
            }
            // LPG's CONFIRMED answer, even when the run then stopped on it (a lock it needs and names none, say).
            if (APPROVE.equals(r.step()) && Boolean.TRUE.equals(state.confirmedOnApproval())) {
                status.put(APPLICATION_ID, "CONFIRMED");
                status.put(ACCOUNT_LOCK_ID, "LOCKED"); // the lock LPG named on approval, if any: the only one yet
            }
        }
        List<Open> open = new ArrayList<>();
        Domain.KINDS.forEach((field, kind) -> {
            String id = field(state.ids(), field);
            String now = status.getOrDefault(field, "open");
            boolean parent = OFFER_ID.equals(field) && state.ids().applicationId() != null;
            if (id != null && !parent && !Domain.ENDED.contains(now)) {
                open.add(new Open(kind, id, now, id.equals(field(from.given(), field))));
            }
        });
        return List.copyOf(open);
    }

    private static List<String> next(String stage, String scenario, RunState.Ids ids, String suffix,
            boolean repayable) {
        if (!StepPlan.HAPPY.equals(scenario)) {
            return List.of();
        }
        String id = switch (stage) {
            case OFFER -> ids.offerId();
            case APPLICATION, ACCOUNT_LOCK -> ids.applicationId();
            case CREDIT_APPROVAL -> ids.creditApprovalId();
            default -> ids.loanId();
        };
        if (id == null) {
            return List.of();
        }
        if (Set.of(LOAN, REPORTING).contains(stage) && repayable) {
            return List.of("./uat.sh run " + id + suffix, "./uat.sh run repayments " + id + suffix);
        }
        return List.of("./uat.sh run " + id + suffix);
    }

    private static String field(RunState.Ids ids, String field) {
        return switch (field) {
            case LOAN_ID -> ids.loanId();
            case CREDIT_APPROVAL_ID -> ids.creditApprovalId();
            case ACCOUNT_LOCK_ID -> ids.accountLockId();
            case APPLICATION_ID -> ids.applicationId();
            default -> ids.offerId();
        };
    }

    /** The run as plain JSON values, for report.json. */
    public Map<String, Object> json() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id() == null || RunReport.lpgId(id()) ? id() : "(not shown)");
        out.put("type", type());
        out.put("status", status());
        out.put("stage", stage());
        out.put("doneSteps", done());
        out.put("plannedSteps", planned);
        out.put("changes", changes);
        return out;
    }

    /** Each open id as JSON. */
    public List<Map<String, Object>> openJson() {
        return open.stream().map(o -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", o.kind());
            m.put("id", o.id());
            m.put("status", o.status());
            m.put("yours", o.yours());
            return m;
        }).toList();
    }
}
