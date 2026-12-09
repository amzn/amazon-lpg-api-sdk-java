/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import static com.amazon.lending.uat.steps.ChosenTerms.firstOf;

import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.model.AccountLock;
import com.amazon.lending.model.Application;
import com.amazon.lending.model.ApplicationDetails;
import com.amazon.lending.model.CreditApproval;
import com.amazon.lending.model.CreditApprovalDetails;
import com.amazon.lending.model.Loan;
import com.amazon.lending.model.LoanDetails;
import com.amazon.lending.model.Offer;
import com.amazon.lending.model.OfferDetails;
import com.amazon.lending.uat.config.RunParameters;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The FromId machine's first step: reads the LPG id the run starts from, once (and a confirmed application's lock,
 * an unapproved one's offer, or a credit approval's application), then lets {@link StartPlan} pick the stage to run
 * and the steps of it the partner's resource has done. It only reads. A resource no stage can go on from is refused,
 * with what to give instead, and nothing else runs.
 */
public final class StartFromId implements Step {
    /** {@code <prefix><type>.<cc>.<id>}, LPG's id form, with the SDK's id characters. */
    private static final Pattern FORM = Pattern.compile(Pattern.quote(Failures.TOKEN_PREFIX)
            + "([a-z]{1,32})\\.([a-z]{2})\\.[A-Za-z0-9._-]{1,128}");
    private static final Pattern REQUEST_ID = Pattern.compile("requestId=([^\\s)]+)");

    /** The read of a found application's lock failed: not a sign that the application is not found. */
    private static final class LockReadFailed extends Exception {
        private static final long serialVersionUID = 1L;
        private final transient LPGRequestException lpg;

        LockReadFailed(LPGRequestException lpg) {
            super(lpg.getMessage(), lpg, false, false);
            this.lpg = lpg;
        }
    }

    /** A resource of another product than the stack's; the message is its product code. */
    private static final class OtherProduct extends Exception {
        private static final long serialVersionUID = 1L;

        OtherProduct(String code) {
            super(code, null, false, false);
        }
    }

    private static final String YOUR_OFFER = "your offer";
    private static final String YOUR_APPLICATION = "your application";

    /** The most ids one read takes: a seller's open ids, a few runs' worth. */
    public static final int MAX_READ = 50;
    /** The row name of each id a read reads. */
    public static final String READ_ROW = "ReadId";

    /** What the read found: the decision's input, the ids the stage's first step needs, and the terms it holds. */
    private record Read(StartPlan.Found found, RunState.Ids ids, ChosenTerms.Held held) {
    }

    private static final ChosenTerms.Values NO_VALUES = new ChosenTerms.Values(null, null, null, null, null);

    @Override
    public Outcome run(RunnerContext ctx, RunState state) throws Exception {
        List<String> asked = Optional.ofNullable(state.fromId()).map(RunState.FromId::read).orElse(List.of());
        if (!asked.isEmpty()) {
            return readOnly(ctx, state, asked);
        }
        RunParameters.Scope scope = ctx.parameters().scope();
        StartPlan.Run run = new StartPlan.Run(scope.scenario(), scope.includeRepayments());
        String id = given(state, RunState.FromId::id).orElse(null);
        String expect = given(state, RunState.FromId::expect).orElse(null);
        Matcher m = id == null ? null : FORM.matcher(id);
        // A malformed id is neither echoed nor kept: it could be a token or a key pasted in the wrong place.
        if (m != null && !m.matches()) {
            return Outcome.failed(state.withFromId(new RunState.FromId(null, null, null, null, List.of(),
                    RunState.Ids.NONE), RunState.Ids.NONE, null), "Refused: that is not an LPG id"
                    + " (amzn1.lending.<type>.<marketplace>.<id>): give an offer, application, credit approval or loan"
                    + " id");
        }
        // A plan's stage, from the caller: never echoed unless it is one.
        if (expect != null && !Domain.STAGES.contains(expect)) {
            return refused(state, "expectStage is not a stage (stages: " + String.join(", ", Domain.STAGES) + ")");
        }
        // The seller is one of the stack's tokens: the CLI cannot check it without a secret file, and a stage that
        // makes no offer would otherwise take any index (and a seller view list it).
        Optional<String> seller = Support.sellerRefused(ctx);
        if (seller.isPresent()) {
            return refused(state, seller.get());
        }
        String type = m == null ? null : m.group(1);
        Optional<StartPlan.Refuse> before = StartPlan.before(type, run);
        if (before.isPresent()) {
            return refused(state, before.get().message());
        }
        if (type == null) {
            Outcome go = started(state, new RunState.FromId(null, "nothing", "", Domain.OFFER, List.of(),
                    RunState.Ids.NONE), RunState.Ids.NONE, StartPlan.none(), "no id: the offer stage");
            // The offer stage from nothing sends the run's own terms: kept once it starts, so a CreateOffer that fails
            // reports them (and a run refused here reports none).
            return StepResult.SUCCEEDED.equals(go.status()) ? Outcome.ok(go.state().withTerms(ChosenTerms.given(
                    ctx.parameters())), go.message()) : go;
        }
        String marketplace = ctx.config().product().marketplace().toUpperCase(Locale.ROOT);
        String cc = m.group(2).toUpperCase(Locale.ROOT);
        String kind = StartPlan.TYPES.get(type);
        if (!marketplace.equals(cc)) {
            return refused(state, "your " + kind + " is from marketplace " + cc + "; this stack tests " + marketplace);
        }
        Read read;
        try {
            read = read(ctx, id, type, run.happy());
        } catch (LPGRequestException e) {
            // LPG's "not found" for an id: a 404, or a 400 that says so.
            if (Failures.lpgAnswered(e, 404) || Failures.lpgSays(e, 400, "is not found")) {
                return refused(state, "LPG finds no " + kind + " with that id here: check the id, and that it is"
                        + " from this stack's partner and endpoint" + requestId(e));
            }
            throw e;
        } catch (LockReadFailed e) {
            throw e.lpg; // the application was found: its lock's read failed, which is the step's failure
        } catch (OtherProduct e) {
            return refused(state, "your " + kind + " is for product " + e.getMessage() + "; this stack tests "
                    + ctx.config().product().productCode());
        }
        StartPlan.Decision decision = StartPlan.of(read.found(), run);
        if (decision instanceof StartPlan.Refuse r) {
            return refused(state, r.message());
        }
        StartPlan.Go go = (StartPlan.Go) decision;
        // A reject or abandon run of a received application sends no terms: they are neither checked nor kept.
        boolean sendsTerms = run.happy() || !go.done().contains("ReceiveApplication");
        Optional<String> terms = sendsTerms ? ChosenTerms.refusal(ctx.parameters(), read.held()) : Optional.empty();
        if (terms.isPresent()) {
            return refused(state, terms.get());
        }
        String status = read.found().status();
        RunState.FromId from = new RunState.FromId(id, kind, status, go.stage(), go.done(), read.ids());
        return started(sendsTerms ? state.withTerms(ChosenTerms.of(ctx.parameters(), read.held())) : state, from,
                read.ids(), go, kind
                + " " + status + ": the " + words(go.stage()) + " stage" + (go.done().isEmpty() ? ""
                : "; done by you: " + String.join(", ", go.done())));
    }

    /**
     * Reads each id once and adds a {@link #READ_ROW} row with its status (or why it could not be read): no stage, no
     * change. A malformed id, or one of another marketplace, is named in its row and not read.
     */
    private Outcome readOnly(RunnerContext ctx, RunState state, List<String> ids) {
        // The ids asked for are not kept: a value pasted there could be a key, as a malformed id is not kept.
        RunState.FromId none = new RunState.FromId(null, null, null, null, List.of(), RunState.Ids.NONE);
        if (ids.size() > MAX_READ) {
            return Outcome.failed(state.withFromId(none, state.ids(), state.accountLockRequired()), "Refused: a read"
                    + " takes at most " + MAX_READ + " ids");
        }
        String marketplace = ctx.config().product().marketplace().toUpperCase(Locale.ROOT);
        List<StepResult> rows = new java.util.ArrayList<>();
        for (String id : ids) {
            Matcher m = FORM.matcher(id);
            String status;
            if (ctx.clock().instant().plus(Cleanup.RESERVE).isAfter(ctx.deadline())) {
                status = "not read: the Lambda's time ran out"; // the rest, rather than a timed-out read of all
            } else if (!m.matches() || !Domain.ID_FIELDS.containsKey(m.group(1))) {
                status = "not an id this tool reads";
            } else if (!marketplace.equals(m.group(2).toUpperCase(Locale.ROOT))) {
                status = "another marketplace's";
            } else {
                status = statusOf(ctx, m.group(1), id);
            }
            rows.add(new StepResult(READ_ROW, StepResult.SUCCEEDED, 0, status).withId(FORM.matcher(id).matches() ? id
                    : null).finishedAt(ctx.clock().instant()));
        }
        return Outcome.ok(state.withFromId(none, state.ids(), state.accountLockRequired()).withResults(rows), "read "
                + ids.size() + " id(s)");
    }

    /** {@code id}'s LPG status, or why it could not be read: the error, as the report describes one. */
    private static String statusOf(RunnerContext ctx, String type, String id) {
        try {
            return switch (type) {
                case "offer" -> offerStatus(ctx.client().getOffer(id));
                case "application" -> ctx.client().getApplication(id).getApplicationStatus().name();
                case "accountlock" -> unlockedIfReleased(lockStatus(ctx, id));
                case "creditapproval" -> ctx.client().getCreditApproval(id).getCreditApprovalStatus().name();
                default -> ctx.client().getLoan(id).getLoanStatus().name();
            };
        } catch (Exception e) {
            // Only an offer's read answers "has expired" for an ended one.
            if ("offer".equals(type) && e instanceof LPGRequestException lpg && Failures.lpgSays(lpg, 403,
                    Cleanup.ENDED)) {
                return Domain.EXPIRED;
            }
            return "not read: " + Failures.describe(e);
        }
    }

    /** How a read offer's status goes on with its expiry date. */
    public static final String EXPIRES = ", expires ";

    /**
     * An offer's status and, when LPG gives it, its expiry date: {@code INQUIRED, expires 2026-12-11} (the seller view
     * says when it ends). An ended offer reads as {@link Domain#EXPIRED} instead (its read is refused).
     */
    static String offerStatus(Offer offer) {
        String status = offer.getOfferStatus().name();
        return Support.expiry(offer).map(day -> status + EXPIRES + day).orElse(status);
    }

    /** A lock LPG finds none of reads UNLOCKED, as Cleanup counts it. */
    private static String unlockedIfReleased(String status) {
        return Domain.RELEASED.equals(status) ? Domain.UNLOCKED : Objects.requireNonNull(status);
    }

    /**
     * The read of {@code id} (and a confirmed application's lock, an unapproved application's offer, or a credit
     * approval's application): what StartPlan decides on, and the ids. {@code approves}: the run goes on to an
     * approval (happy), the only use of an unapproved application's offer.
     *
     * @throws OtherProduct for a resource of another product: LPG's read scopes to this partner, and one that names no
     *     product is taken, as Cleanup.otherOwner does
     */
    private static Read read(RunnerContext ctx, String id, String type, boolean approves) throws Exception {
        String product = ctx.config().product().productCode();
        switch (type) {
            case "offer" -> {
                Offer offer;
                try {
                    offer = ctx.client().getOffer(id);
                } catch (LPGRequestException e) {
                    // LPG may answer a read of an expired offer, or one whose application ended, with a 403.
                    if (Failures.lpgSays(e, 403, Cleanup.ENDED)) {
                        return new Read(StartPlan.Found.of("offer", Domain.EXPIRED), RunState.Ids.NONE,
                                ChosenTerms.Held.NONE);
                    }
                    throw e;
                }
                ours(offer.getProductCode(), product);
                OfferDetails d = Objects.requireNonNullElseGet(offer.getDetails(), OfferDetails::new);
                ChosenTerms.Limits limits = new ChosenTerms.Limits(new ChosenTerms.Range(d.getMinAmount(),
                        d.getMaxAmount()), new ChosenTerms.Range(firstOf(d.getMinApr(), d.getMinInterest())
                        .orElse(null), firstOf(d.getMaxApr(), d.getMaxInterest()).orElse(null)), new ChosenTerms.Range(
                        d.getMinRepaymentRate(), d.getMaxRepaymentRate()), d.getTerm(), d.getTermUnit());
                return new Read(StartPlan.Found.of("offer", name(offer.getOfferStatus())), RunState.Ids.NONE
                        .with(Domain.OFFER_ID, id), new ChosenTerms.Held(YOUR_OFFER, NO_VALUES, limits,
                        Boolean.TRUE.equals(d.getAutomatedRepaymentsRequired())));
            }
            case "application" -> {
                Application app = ctx.client().getApplication(id);
                ours(app.getProductCode(), product);
                // The offer too: a reject or abandon run reads it after ending the application.
                RunState.Ids ids = RunState.Ids.NONE.with(Domain.APPLICATION_ID, id).with(Domain.OFFER_ID,
                        app.getOfferId());
                Boolean flag = app.getDetails() == null ? null : app.getDetails().getAccountLockRequired();
                Optional<String> lockId = LockAccountAndConfirm.lockId(app);
                StartPlan.Found found = new StartPlan.Found("application", name(app.getApplicationStatus()),
                        new StartPlan.Lock(flag, lockId.isPresent(), null), ids.offerId() != null, null);
                // Only an approval uses the offer's 3PAR flag: a reject or abandon run does not read it.
                boolean automated = approves && offerRequiresAutomatedRepayments(ctx, found.status(), ids.offerId());
                ChosenTerms.Held held = held(found.status(), app.getDetails(), automated);
                if (!StartPlan.needsLock(found)) {
                    return new Read(found, ids, held);
                }
                return new Read(new StartPlan.Found(found.type(), found.status(), new StartPlan.Lock(flag, true,
                        lockStatus(ctx, lockId.get())), found.offerNamed(), null), ids.with(Domain.ACCOUNT_LOCK_ID,
                        lockId.get()), held);
            }
            case "creditapproval" -> {
                CreditApproval ca = ctx.client().getCreditApproval(id);
                ours(ca.getProductCode(), product);
                CreditApprovalDetails d = Objects.requireNonNullElseGet(ca.getDetails(), CreditApprovalDetails::new);
                return new Read(StartPlan.Found.of("creditapproval", name(ca.getCreditApprovalStatus())),
                        RunState.Ids.NONE.with(Domain.CREDIT_APPROVAL_ID, id), new ChosenTerms.Held(
                        "your credit approval", new ChosenTerms.Values(d.getAmount(), firstOf(d.getApr(),
                        d.getInterest()).orElse(null), d.getTerm(), d.getTermUnit(), d.getProcessingFee(),
                        d.getRepaymentRate()), null,
                        applicationRequiresAutomatedRepayments(ctx, RunState.Ids.orNull(ca.getApplicationId()))));
            }
            default -> {
                Loan loan = ctx.client().getLoan(id);
                LoanDetails d = Objects.requireNonNullElseGet(loan.getDetails(), LoanDetails::new);
                ours(loan.getProductCode(), product);
                return new Read(new StartPlan.Found("loan", name(loan.getLoanStatus()), StartPlan.Lock.NONE, false,
                        d.getTermUnit()), RunState.Ids.NONE.with(Domain.LOAN_ID, id), new ChosenTerms.Held("your loan",
                        new ChosenTerms.Values(d.getAmount(), firstOf(d.getApr(), d.getInterest()).orElse(null),
                        d.getTerm(), d.getTermUnit(), d.getProcessingFee(), d.getRepaymentRate()), null,
                        Boolean.TRUE.equals(
                        d.getAutomatedRepaymentsEnabled())));
            }
        }
    }

    /**
     * An application's terms: a CREATED one's offer, a RECEIVED one's request inside its offer's limits, an approved
     * one's approval, which fixes them.
     */
    private static ChosenTerms.Held held(String status, ApplicationDetails details, boolean offerAutomated) {
        ApplicationDetails d = Objects.requireNonNullElseGet(details, ApplicationDetails::new);
        // A product priced by a rate carries its APR as interest: either is the APR here.
        ChosenTerms.Limits offer = new ChosenTerms.Limits(new ChosenTerms.Range(d.getOfferMinAmount(),
                d.getOfferMaxAmount()), new ChosenTerms.Range(firstOf(d.getOfferMinApr(), d.getOfferMinInterest())
                .orElse(null), firstOf(d.getOfferMaxApr(), d.getOfferMaxInterest()).orElse(null)),
                new ChosenTerms.Range(d.getOfferMinRepaymentRate(), d.getOfferMaxRepaymentRate()), d.getOfferTerm(),
                d.getOfferTermUnit());
        boolean automated = offerAutomated || Boolean.TRUE.equals(d.getAutomatedRepaymentsEnabled());
        return switch (status) {
            case "CREATED" -> new ChosenTerms.Held(YOUR_OFFER, NO_VALUES, offer, automated);
            case "RECEIVED" -> new ChosenTerms.Held(YOUR_APPLICATION, new ChosenTerms.Values(d.getRequestAmount(),
                    firstOf(d.getRequestApr(), d.getRequestInterest()).orElse(null), d.getRequestTerm(),
                    d.getRequestTermUnit(), null, d.getRequestRepaymentRate()), offer, automated);
            default -> new ChosenTerms.Held(YOUR_APPLICATION, new ChosenTerms.Values(d.getApprovedAmount(),
                    firstOf(d.getApprovedApr(), d.getApprovedInterest()).orElse(null), d.getApprovedTerm(),
                    d.getApprovedTermUnit(), null, d.getApprovedRepaymentRate()), null, automated);
        };
    }

    /**
     * Whether a created or received application's offer requires automated repayments: the application says so only
     * once approved, so its offer is read too. An offer LPG will not show (ended, or not found) is taken as not
     * requiring them; any other failure fails the step.
     */
    private static boolean offerRequiresAutomatedRepayments(RunnerContext ctx, String status, String offerId)
            throws Exception {
        if (offerId == null || !List.of("CREATED", "RECEIVED").contains(status)) {
            return false;
        }
        return unlessHidden(() -> Optional.ofNullable(ctx.client().getOffer(offerId)).map(Offer::getDetails).map(
                OfferDetails::getAutomatedRepaymentsRequired).orElse(false));
    }

    /**
     * Whether a credit approval's application has automated repayments: the credit approval does not say, so its
     * application is read. Only the Terms line uses it, so a failed read counts as none rather than failing the step.
     */
    private static boolean applicationRequiresAutomatedRepayments(RunnerContext ctx, String applicationId) {
        if (applicationId == null) {
            return false;
        }
        try {
            return Optional.ofNullable(ctx.client().getApplication(applicationId)).map(Application::getDetails)
                    .map(ApplicationDetails::getAutomatedRepaymentsEnabled).orElse(false);
        } catch (Exception e) {
            return false;
        }
    }

    /** {@code read}'s answer; false when LPG says the resource ended or is not found. */
    private static boolean unlessHidden(Callable<Boolean> read) throws Exception {
        try {
            return read.call();
        } catch (LPGRequestException e) {
            if (Failures.lpgSays(e, 403, Cleanup.ENDED) || Failures.lpgAnswered(e, 404)
                    || Failures.lpgSays(e, 400, "is not found")) {
                return false;
            }
            throw e;
        }
    }

    /** The lock's status; one LPG finds none of is released. */
    private static String lockStatus(RunnerContext ctx, String lockId) throws Exception {
        try {
            AccountLock lock = ctx.client().getAccountLock(lockId);
            return name(lock.getAccountLockStatus());
        } catch (LPGRequestException e) {
            if (Cleanup.isLockNotFound(e)) {
                return Domain.RELEASED;
            }
            throw new LockReadFailed(e);
        }
    }

    /** LPG's request id for {@code e}, as {@code  (LPG request id <id>)}, for a refusal someone may need to trace. */
    private static String requestId(Exception e) {
        Matcher m = REQUEST_ID.matcher(Failures.describe(e));
        return m.find() ? " (LPG request id " + m.group(1) + ")" : "";
    }

    /** What the run was given, read from its fromId: empty when it has none. */
    private static Optional<String> given(RunState state, java.util.function.Function<RunState.FromId, String> field) {
        return Optional.ofNullable(state.fromId()).map(field);
    }

    private static void ours(String code, String product) throws OtherProduct {
        if (code != null && !code.equals(product)) {
            throw new OtherProduct(code);
        }
    }

    /** The status as LPG names it; empty when LPG gave none. */
    private static String name(Enum<?> status) {
        return status == null ? "" : status.name();
    }

    private static Outcome refused(RunState state, String message) {
        return Outcome.failed(state, "Refused: " + message);
    }

    private static Outcome started(RunState state, RunState.FromId from, RunState.Ids ids, StartPlan.Go go,
            String message) {
        String expect = given(state, RunState.FromId::expect).orElse(null);
        if (expect != null && !expect.equals(from.stage()) && from.id() == null) {
            return refused(state, "a run with no id goes on in the offer stage, not the " + words(expect) + " one;"
                    + " nothing ran");
        }
        if (expect != null && !expect.equals(from.stage())) {
            return refused(state, "your " + from.type() + " changed since the plan: it now reads " + from.status()
                    + ", which goes on in the " + words(from.stage()) + " stage, not the " + words(expect) + " one;"
                    + " nothing ran: run it again to see the new plan");
        }
        RunState.FromId kept = new RunState.FromId(from.id(), from.type(), from.status(), new RunState.FromId.Plan(
                from.stage(), from.doneSteps(), expect), from.given(), List.of());
        return Outcome.ok(state.withFromId(kept, ids, go.lockRequired()), message);
    }

    /** {@code CreditApproval} as {@code credit approval}. */
    static String words(String stage) {
        return Objects.requireNonNull(stage).replaceAll("(?<=[a-z])([A-Z])", " $1").toLowerCase(Locale.ROOT);
    }
}
