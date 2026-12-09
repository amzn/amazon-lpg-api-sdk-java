/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.uat.config.RunParameters;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Immutable state carried between steps: the run's id, the created ids, the account-lock and failure flags, one
 * {@link StepResult} per step, and the terms the run chose, serialised as JSON between Step Functions states.
 *
 * @param terms the terms the run's steps send: set by its offer, by the partner's resource, or, for a run from
 *     nothing, once it starts; null before
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RunState(String runId, @JsonUnwrapped Ids ids, @JsonUnwrapped Flags flags, List<StepResult> results,
        FromId fromId, ChosenTerms terms) {

    /** The id field each step that creates a resource fills in. */
    public static final Map<String, String> ID_BY_STEP = Map.of("CreateOffer", "offerId",
            "CreateApplication", "applicationId", "LockAccountAndConfirm", "accountLockId",
            "CreateCreditApproval", "creditApprovalId", "CreateLoan", "loanId",
            "CreateRepaymentSchedule", "repaymentScheduleId");

    private static final Map<String, String> ACTS_ON = Map.ofEntries(Map.entry("InquireOffer", "offerId"),
            Map.entry("ReceiveApplication", "applicationId"), Map.entry("ApproveApplication", "applicationId"),
            Map.entry("ConfirmApplication", "applicationId"), Map.entry("RejectApplication", "applicationId"),
            Map.entry("VerifyRejected", "applicationId"), Map.entry("AbandonApplication", "applicationId"),
            Map.entry("VerifyAbandoned", "applicationId"), Map.entry("ConfirmAccountLock", "accountLockId"),
            Map.entry("ReportLoanData", "loanId"), Map.entry("GetRepaymentDetail", "loanId"),
            Map.entry("PayInstallment", "repaymentScheduleId"),
            Map.entry("VerifyRepaymentSchedule", "repaymentScheduleId"));

    /** The ids the run created, each null until its step ran. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Ids(String offerId, String applicationId, String accountLockId, String creditApprovalId,
            String loanId, String repaymentScheduleId) {
        static final Ids NONE = new Ids(null, null, null, null, null, null);

        /** Treats a blank id as no id. */
        public Ids {
            offerId = orNull(offerId);
            applicationId = orNull(applicationId);
            accountLockId = orNull(accountLockId);
            creditApprovalId = orNull(creditApprovalId);
            loanId = orNull(loanId);
            repaymentScheduleId = orNull(repaymentScheduleId);
        }

        /** Whether no id is set: nothing exists that cleanup could act on. */
        public boolean none() {
            return equals(NONE);
        }

        static String orNull(String id) {
            return id == null || id.isBlank() ? null : id;
        }

        Optional<String> get(String field) {
            return Optional.ofNullable(switch (field) {
                case "offerId" -> offerId;
                case "applicationId" -> applicationId;
                case "accountLockId" -> accountLockId;
                case "creditApprovalId" -> creditApprovalId;
                case "loanId" -> loanId;
                case "repaymentScheduleId" -> repaymentScheduleId;
                default -> throw new IllegalArgumentException("Not an id: " + field);
            });
        }

        Ids with(String field, String value) {
            return switch (field) {
                case "offerId" -> new Ids(value, applicationId, accountLockId, creditApprovalId, loanId,
                        repaymentScheduleId);
                case "applicationId" -> new Ids(offerId, value, accountLockId, creditApprovalId, loanId,
                        repaymentScheduleId);
                case "accountLockId" -> new Ids(offerId, applicationId, value, creditApprovalId, loanId,
                        repaymentScheduleId);
                case "creditApprovalId" -> new Ids(offerId, applicationId, accountLockId, value, loanId,
                        repaymentScheduleId);
                case "loanId" -> new Ids(offerId, applicationId, accountLockId, creditApprovalId, value,
                        repaymentScheduleId);
                case "repaymentScheduleId" -> new Ids(offerId, applicationId, accountLockId, creditApprovalId,
                        loanId, value);
                default -> throw new IllegalArgumentException("Not an id: " + field);
            };
        }
    }

    /**
     * The run's flags, each absent until set.
     *
     * @param accountLockRequired whether the application needs an account lock, as its approval said
     * @param failed true once a step failed the run (never false)
     * @param cleanupFailed true once a cleanup could not close or check something (never false)
     * @param confirmedOnApproval true when LPG confirmed the application as it approved it (never false)
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Flags(Boolean accountLockRequired, Boolean failed, Boolean cleanupFailed,
            Boolean confirmedOnApproval) {
        static final Flags NONE = new Flags(null, null, null);

        /** Normalises failed, cleanupFailed and confirmedOnApproval to true or absent. */
        public Flags {
            failed = Boolean.TRUE.equals(failed) ? Boolean.TRUE : null;
            cleanupFailed = Boolean.TRUE.equals(cleanupFailed) ? Boolean.TRUE : null;
            confirmedOnApproval = Boolean.TRUE.equals(confirmedOnApproval) ? Boolean.TRUE : null;
        }

        /** Flags of an application not confirmed on approval. */
        public Flags(Boolean accountLockRequired, Boolean failed, Boolean cleanupFailed) {
            this(accountLockRequired, failed, cleanupFailed, null);
        }
    }

    /**
     * A run from an LPG id (the FromId state machine): the id given, what LPG said it is, the stage the run starts at,
     * the steps of that stage the partner's resource has done already, and the ids the partner gave.
     *
     * @param id the LPG id the run starts from, or null for a run from nothing (the offer stage)
     * @param type the id's resource in words, e.g. {@code application}, once read
     * @param status its LPG status, once read
     * @param plan the stage it starts at, the steps done and the stage a plan showed
     * @param given the ids the partner gave (the run's own are in {@link #ids()}): what a cleanup must say is theirs
     * @param read ids to read only, each once, for their status (the CLI's {@code sellers}); empty for a run
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FromId(String id, String type, String status, @JsonUnwrapped Plan plan, Ids given,
            List<String> read) {
        /**
         * Where the run starts.
         *
         * @param stage the stage machine the run starts at, e.g. {@code Application}
         * @param doneSteps the stage's steps the resource has done: they pass through, never a cleanup step
         * @param expect the stage a plan showed and the partner agreed to, which the run must find again; null for
         *     none
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public record Plan(String stage, List<String> doneSteps, String expect) {
            static final Plan NONE = new Plan(null, List.of(), null);

            /** Treats a blank expect as none and missing steps as none done. */
            public Plan {
                doneSteps = doneSteps == null ? List.of() : List.copyOf(doneSteps);
                expect = Ids.orNull(expect);
            }
        }

        /** Treats a blank id as none and missing ids or plan as empty ones. */
        @JsonCreator
        public FromId {
            id = Ids.orNull(id);
            plan = plan == null ? Plan.NONE : plan;
            given = given == null ? Ids.NONE : given;
            read = read == null ? List.of() : List.copyOf(read);
        }

        /** A run from {@code id} that expects no stage and reads nothing else. */
        public FromId(String id, String type, String status, String stage, List<String> doneSteps, Ids given) {
            this(id, type, status, new Plan(stage, doneSteps, null), given, List.of());
        }

        public String stage() {
            return plan.stage();
        }

        public List<String> doneSteps() {
            return plan.doneSteps();
        }

        public String expect() {
            return plan.expect();
        }
    }

    /** A state whose terms are not chosen yet. */
    public RunState(String runId, Ids ids, Flags flags, List<StepResult> results, FromId fromId) {
        this(runId, ids, flags, results, fromId, null);
    }

    /** A state without a {@link FromId}: every run but one from an LPG id. */
    public RunState(String runId, Ids ids, Boolean accountLockRequired, Boolean failed, Boolean cleanupFailed,
            List<StepResult> results) {
        this(runId, ids, new Flags(accountLockRequired, failed, cleanupFailed), results, null, null);
    }

    /** Treats missing ids, flags or results as empty ones. */
    @JsonCreator
    public RunState {
        ids = ids == null ? Ids.NONE : ids;
        flags = flags == null ? Flags.NONE : flags;
        results = results == null ? List.of() : List.copyOf(results);
    }

    public Boolean accountLockRequired() {
        return flags.accountLockRequired();
    }

    public Boolean failed() {
        return flags.failed();
    }

    public Boolean cleanupFailed() {
        return flags.cleanupFailed();
    }

    public Boolean confirmedOnApproval() {
        return flags.confirmedOnApproval();
    }

    /** These flags, with this state's confirmedOnApproval. */
    private Flags keeping(Boolean lockRequired, Boolean failed, Boolean cleanupFailed) {
        return new Flags(lockRequired, failed, cleanupFailed, confirmedOnApproval());
    }

    /** This state, its application confirmed by LPG on approval. */
    RunState withConfirmedOnApproval() {
        return new RunState(runId, ids, new Flags(accountLockRequired(), failed(), cleanupFailed(), true), results,
                fromId, terms);
    }

    /** A state with no id, no flag and no results. */
    public static RunState empty() {
        return new RunState(null, Ids.NONE, null, null, null, List.of());
    }

    /** This state with {@code result} appended to {@link #results()}. */
    public RunState withResult(StepResult result) {
        return withResults(List.of(result));
    }

    /** This state with {@code more} appended to {@link #results()}. */
    public RunState withResults(Collection<StepResult> more) {
        List<StepResult> next = new ArrayList<>(results);
        next.addAll(more);
        return new RunState(runId, ids, flags, next, fromId, terms);
    }

    RunState withMessages(int from, UnaryOperator<String> clean) {
        List<StepResult> next = new ArrayList<>(results);
        for (int i = Math.min(from, next.size()); i < next.size(); i++) {
            next.set(i, next.get(i).withMessage(clean.apply(next.get(i).message())));
        }
        return new RunState(runId, ids, flags, next, fromId, terms);
    }

    /** This state, marked failed. */
    public RunState withFailed() {
        return new RunState(runId, ids, keeping(accountLockRequired(), true, cleanupFailed()), results, fromId, terms);
    }

    /** This state, with {@code cleanupFailed} set when {@code value} is true and cleared otherwise. */
    public RunState withCleanupFailed(boolean value) {
        return new RunState(runId, ids, keeping(accountLockRequired(), failed(), value), results, fromId, terms);
    }

    RunState withOfferId(String value) {
        return withId("offerId", value);
    }

    RunState withApplicationId(String value) {
        return withId("applicationId", value);
    }

    RunState withAccountLockId(String value) {
        return withId("accountLockId", value);
    }

    /** This state starting from {@code from}, with the ids the stage's first step needs. */
    RunState withFromId(FromId from, Ids start, Boolean lockRequired) {
        return new RunState(runId, start, keeping(lockRequired, failed(), cleanupFailed()), results, from, terms);
    }

    /** The steps a run from an LPG id found done, which pass through; empty for any other run. */
    @JsonIgnore
    public List<String> doneSteps() {
        return fromId == null ? List.of() : fromId.doneSteps();
    }

    /** This state with the terms its steps send. */
    public RunState withTerms(ChosenTerms chosen) {
        return new RunState(runId, ids, flags, results, fromId, chosen);
    }

    /** The terms the run chose, or, for a state from before they were kept, the run's own. */
    ChosenTerms termsOr(RunParameters parameters) {
        return terms == null ? ChosenTerms.given(parameters) : terms;
    }

    RunState withAccountLockRequired(boolean value) {
        return new RunState(runId, ids, keeping(value, failed(), cleanupFailed()), results, fromId, terms);
    }

    RunState withCreditApprovalId(String value) {
        return withId("creditApprovalId", value);
    }

    RunState withLoanId(String value) {
        return withId("loanId", value);
    }

    RunState withRepaymentScheduleId(String value) {
        return withId("repaymentScheduleId", value);
    }

    RunState withoutId(String field) {
        return withId(field, null);
    }

    private RunState withId(String field, String value) {
        return new RunState(runId, ids.with(field, value), flags, results, fromId, terms);
    }

    /** Whether a step marked the run failed. */
    @JsonIgnore
    public boolean hasFailed() {
        return Boolean.TRUE.equals(failed());
    }

    /** Whether cleanup left something open or unverified. */
    @JsonIgnore
    public boolean hasCleanupFailed() {
        return Boolean.TRUE.equals(cleanupFailed());
    }

    Optional<String> idFor(String step) {
        return Optional.ofNullable(ID_BY_STEP.getOrDefault(step, ACTS_ON.get(step))).flatMap(ids::get);
    }
}
