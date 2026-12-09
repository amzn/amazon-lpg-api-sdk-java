/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.StartFromId;
import com.amazon.lending.uat.steps.TestCase;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The test sellers as this stack's executions show them: whether a run is going on each, and what the runs that did not
 * end clean left open there, once a later clean cleanup is taken off and each id's current status read. Only what this
 * tool did on this stack is known: a seller's other resources are not.
 */
final class Sellers {
    /** How far back the executions are read: Step Functions keeps a closed execution 90 days. */
    static final int DAYS = 90;
    /** The note every listing carries. */
    static final String SCOPE = "Only resources created by this tool on this stack (or given to a run from an id) are"
            + " shown.";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    /**
     * An execution: its name and ARN, the machine's suffix (e.g. Happy, FromId, CleanupOnly), its status (RUNNING,
     * SUCCEEDED, FAILED, ABORTED or TIMED_OUT) and a failed execution's error (e.g. UatCleanupFailed, or empty).
     */
    record Exec(String name, String arn, String machine, String status, String error) {
    }

    /**
     * When an execution ran.
     *
     * @param start when it started
     * @param stop when it ended, or null while it runs
     */
    record Span(Instant start, Instant stop) {
    }

    /**
     * One execution of the stack's machines.
     *
     * @param exec which execution, and how it ended
     * @param span when it started and ended
     * @param seller the merchantIndex it ran on, or null for a run from an id given none (and for a cleanup)
     * @param ids what it may have left open (a run that did not end clean, a run from an id), or what a cleanup was given
     * @param given the ids a run from an id was given: the partner's own
     * @param lostOffer whether its CreateOffer failed without an answer, so an offer may exist that it has no id for
     *     (and that offer may not have expired yet)
     */
    record Run(Exec exec, Span span, Integer seller, Map<String, String> ids, Set<String> given, boolean lostOffer) {
        /** A run that is not from an id, with no offer it lost the id of. */
        Run(Exec exec, Instant start, Integer seller, Map<String, String> ids) {
            this(exec, new Span(start, start), seller, ids, Set.of(), false);
        }

        Instant start() {
            return span.start();
        }

        Instant stop() {
            return span.stop();
        }

        String name() {
            return exec.name();
        }

        String arn() {
            return exec.arn();
        }

        String machine() {
            return exec.machine();
        }

        String status() {
            return exec.status();
        }

        String error() {
            return exec.error();
        }

        boolean cleanup() {
            return TestCase.CLEANUP_ONLY.equals(machine());
        }

        boolean fromId() {
            return TestCase.FROM_ID.equals(machine());
        }

        /** Whether what it made may still be open: stopped, a failed cleanup, or a run from an id (no cleanup). */
        boolean leftOpen() {
            return !cleanup() && !"RUNNING".equals(status()) && (fromId() || "ABORTED".equals(status())
                    || "TIMED_OUT".equals(status()) || "FAILED".equals(status()) && !CLEAN_FAILURES.contains(error()));
        }

        /**
         * {@code PASSED} (or {@code CLEAN} for a cleanup), {@code FAILED}, {@code CLEANUP FAILED}, {@code STOPPED},
         * {@code TIMED OUT} or RUNNING.
         */
        String verdict() {
            return switch (status()) {
                case "SUCCEEDED" -> cleanup() ? "CLEAN" : "PASSED";
                case "FAILED" -> "UatCleanupFailed".equals(error()) ? "CLEANUP FAILED" : "FAILED";
                case "ABORTED" -> "STOPPED";
                case "TIMED_OUT" -> "TIMED OUT";
                default -> status();
            };
        }

        String line() {
            return name() + " " + verdict() + " (" + WHEN.format(start()) + ")";
        }

        /** What the seller view says of the offer it lost the id of. */
        String lostOfferLine() {
            return name() + " " + verdict() + ": " + LOST_OFFER;
        }
    }

    /** An offer a run may have made without an id, as the seller view lists it. */
    static final String LOST_OFFER = "an offer may exist (id not recorded); " + Domain.OFFER_NO_BLOCK;
    /** What the seller view adds to an open offer: no cleanup can close it, and it does not hold the seller. */
    static final String OFFER_WAITS = "; " + Domain.OFFER_NO_BLOCK;

    /** A failed test's errors after which its own cleanup ran (or nothing was started). */
    private static final Set<String> CLEAN_FAILURES = Set.of("UatRunFailed", "UatRunNameTooLong",
            "UatStageStartedAlone");

    /**
     * An id a run left open: its resource in words, the id, its status now (or as last known), the run, its id field,
     * and whether the partner gave it (a run from an id).
     */
    record Open(String kind, String id, String status, String run, String field, boolean yours) {
        String line() {
            return kind + " " + id + " " + status + (waits() ? OFFER_WAITS : "") + (yours ? " (yours, given to "
                    : " (from ") + run + ")";
        }

        /**
         * Whether it is an offer with no application (OPEN or INQUIRED): no cleanup can close it, and a new run can
         * still make its own offer, so it does not count towards NEEDS CLEANUP. An offer LPG reads APPLIED has an application
         * cleanup can abandon; one not read may.
         */
        boolean waits() {
            return Domain.OFFER_ID.equals(field) && Domain.OFFER_WITHOUT_APPLICATION.contains(bare(status));
        }
    }

    /**
     * A read status without the expiry date an offer's goes on with: {@code INQUIRED, expires 2026-12-11} is
     * INQUIRED.
     */
    static String bare(String status) {
        int expires = status.indexOf(StartFromId.EXPIRES);
        return expires < 0 ? status : status.substring(0, expires);
    }

    /** What is known of one seller: the run going on, the runs, and what is open. */
    record Seller(int index, Optional<Run> busy, List<Run> runs, List<Open> open) {
        String state() {
            return busy.isPresent() ? "busy" : toClose().isEmpty() ? "clean" : "NEEDS CLEANUP";
        }

        /** What cleanup can close: every open id but an offer with no application. */
        List<Open> toClose() {
            return open.stream().filter(o -> !o.waits()).toList();
        }

        /** What is open but no cleanup closes: an offer with no application, and an offer a run may have made unseen. */
        List<String> waiting() {
            return Stream.concat(open.stream().filter(Open::waits).map(Open::line),
                    runs.stream().filter(Run::lostOffer).map(Run::lostOfferLine)).toList();
        }
    }

    private Sellers() {
    }

    /**
     * The ids each run left open, less the ones a later clean cleanup was given, by the run that left them. An offer
     * stays: cleanup cannot close one, so it is listed until it reads ended.
     */
    static Map<Run, Map<String, String>> leftOpen(List<Run> runs) {
        List<Run> inOrder = runs.stream().sorted(Comparator.comparing(Run::start)).toList();
        Map<Run, Map<String, String>> open = new LinkedHashMap<>();
        for (Run run : inOrder) {
            if (run.leftOpen() && !run.ids().isEmpty()) {
                open.put(run, new LinkedHashMap<>(run.ids()));
            }
            if (run.cleanup() && "SUCCEEDED".equals(run.status())) {
                open.forEach((from, ids) -> {
                    if (from.stop() != null && from.stop().isBefore(run.start())) {
                        ids.entrySet().removeIf(id -> !Domain.OFFER_ID.equals(id.getKey())
                                && run.ids().containsValue(id.getValue()));
                    }
                });
            }
        }
        open.values().removeIf(Map::isEmpty);
        return open;
    }

    /** Each id {@code leftOpen} lists, for the read of their statuses; with {@code unassigned}, id runs' too. */
    static List<String> ids(Map<Run, Map<String, String>> open, boolean unassigned) {
        return open.entrySet().stream().filter(e -> unassigned || e.getKey().seller() != null)
                .flatMap(e -> e.getValue().values().stream()).distinct().toList();
    }

    /**
     * The sellers {@code runs} ran on, each with its open ids at their {@code statuses} now (an id not read keeps "not
     * read"); a resource that reads ended is dropped.
     *
     * @param count how many sellers the secret has, or 0 when not known here (then the ones the runs name)
     */
    static List<Seller> of(List<Run> runs, Map<Run, Map<String, String>> open, Map<String, String> statuses,
            int count) {
        Set<Integer> indices = new TreeSet<>();
        for (int i = 0; i < count; i++) {
            indices.add(i);
        }
        runs.stream().map(Run::seller).filter(Objects::nonNull).filter(i -> i >= 0).forEach(indices::add);
        List<Seller> sellers = new ArrayList<>();
        for (int index : indices) {
            sellers.add(seller(index, runs, open, statuses));
        }
        return sellers;
    }

    /** The runs from an id given no seller, with what they left open: they are on a seller this tool does not know. */
    static List<Seller> unassigned(List<Run> runs, Map<Run, Map<String, String>> open, Map<String, String> statuses) {
        return List.of(seller(-1, runs, open, statuses));
    }

    static Seller seller(int index, List<Run> runs, Map<Run, Map<String, String>> open,
            Map<String, String> statuses) {
        Integer seller = index < 0 ? null : index;
        List<Run> on = runs.stream().filter(r -> !r.cleanup() && Objects.equals(seller, r.seller()))
                .sorted(Comparator.comparing(Run::start).reversed()).toList();
        // A run from an id given no seller may be on any: it makes every seller busy while it runs.
        Optional<Run> busy = on.stream().filter(r -> "RUNNING".equals(r.status())).findFirst().or(() -> runs.stream()
                .filter(r -> seller != null && r.fromId() && r.seller() == null && "RUNNING".equals(r.status()))
                .findFirst());
        List<Open> ids = new ArrayList<>();
        open.forEach((run, left) -> {
            if (Objects.equals(seller, run.seller())) {
                left.forEach((field, id) -> {
                    String now = statuses.getOrDefault(id, "not read");
                    // The runner treats a CLOSED application as one with a credit approval: one whose credit
                    // approval neither its run nor a later run given it on this seller holds is open.
                    boolean unseenApproval = Domain.APPLICATION_ID.equals(field) && "CLOSED".equals(now)
                            && !run.ids().containsKey(Domain.CREDIT_APPROVAL_ID) && !approvalHeldLater(run, id, runs);
                    if (unseenApproval) {
                        now = "CLOSED, its credit approval not known: cleanup finds and closes it";
                    }
                    if (unseenApproval || !Domain.ENDED.contains(bare(now))) {
                        ids.add(new Open(kind(field), id, now, run.name(), field, run.given().contains(id)));
                    }
                });
            }
        });
        return new Seller(index, busy, on, List.copyOf(ids));
    }

    /**
     * Whether a later run from an id on {@code run}'s seller was given {@code applicationId} and holds a credit
     * approval: the one it made from that application, listed (and read) as that run's.
     */
    private static boolean approvalHeldLater(Run run, String applicationId, List<Run> runs) {
        return runs.stream().anyMatch(later -> Objects.equals(later.seller(), run.seller())
                && later.start().isAfter(run.start()) && later.given().contains(applicationId)
                && later.ids().containsKey(Domain.CREDIT_APPROVAL_ID));
    }

    /** The listing of {@code ./uat.sh sellers}. */
    static List<String> lines(List<Seller> sellers) {
        List<String> lines = new ArrayList<>();
        for (Seller s : sellers) {
            String head = String.format(Locale.ROOT, "  #%d  %-14s", s.index(), s.state());
            if (s.busy().isPresent()) {
                Run busy = s.busy().get();
                lines.add(head + busy.name() + " is running" + (busy.seller() == null
                        ? " (a run from an id on a seller this tool does not know)" : ""));
            } else if (s.toClose().isEmpty()) {
                lines.add(head + s.runs().stream().findFirst().map(r -> "last: " + r.line()).orElse("no run in the"
                        + " last " + DAYS + " days"));
            } else {
                lines.add(head + s.toClose().size() + " open: ./uat.sh cleanup seller " + s.index());
                s.toClose().forEach(o -> lines.add("        " + o.line()));
            }
            if (s.busy().isEmpty()) {
                s.waiting().forEach(w -> lines.add("        " + w));
            }
        }
        return lines;
    }

    /** The detail of {@code ./uat.sh seller <N>}. */
    static List<String> detail(Seller s) {
        List<String> lines = new ArrayList<>();
        lines.add("Seller #" + s.index() + ": " + s.state() + s.busy().map(r -> " (" + r.name() + " is running)")
                .orElse(""));
        lines.add("Runs in the last " + DAYS + " days" + (s.runs().isEmpty() ? ": none" : ", newest first:"));
        s.runs().forEach(r -> lines.add("  " + r.line()));
        List<String> waiting = s.waiting();
        if (!s.toClose().isEmpty() || !waiting.isEmpty()) {
            lines.add("Open now:");
            s.toClose().forEach(o -> lines.add("  " + o.line()));
            waiting.forEach(w -> lines.add("  " + w));
        }
        if (!s.toClose().isEmpty()) {
            lines.add("Clean up: ./uat.sh cleanup seller " + s.index());
        }
        return lines;
    }

    /** {@code creditApprovalId} as {@code credit approval}. */
    static String kind(String field) {
        return Objects.requireNonNull(Domain.KINDS.get(field), field);
    }
}
