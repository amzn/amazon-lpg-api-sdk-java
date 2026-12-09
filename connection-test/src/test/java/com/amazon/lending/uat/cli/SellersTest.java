/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

class SellersTest {
    private static final String LOAN = "amzn1.lending.loan.us.l";
    private static final String CA = "amzn1.lending.creditapproval.us.c";
    private static final String APP = "amzn1.lending.application.us.a";

    /** A test execution: its name (its ARN is {@code arn:<name>}), machine, status and error. */
    private static Sellers.Exec ex(String name, String machine, String status, String error) {
        return new Sellers.Exec(name, "arn:" + name, machine, status, error);
    }

    private static Sellers.Run run(Sellers.Exec exec, int minute, Integer seller, Map<String, String> ids) {
        return new Sellers.Run(exec, Instant.parse("2026-11-20T10:00:00Z").plusSeconds(60L * minute), seller, ids);
    }

    @Test
    void aStatusWithAnExpiryDateIsStillReadAsEnded() {
        Sellers.Run offerRun = idRun("id-e", 1, Map.of("offerId", OFFER), Set.of());
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(List.of(offerRun));

        // Every comparison strips the date: an offer whose read carries one and an ended status is not listed.
        assertEquals(List.of(), Sellers.seller(4, List.of(offerRun), open, Map.of(OFFER, "EXPIRED, expires 2026-12-11"))
                .open());
    }

    @Test
    void aRunsLineGivesItsStartNotItsStop() {
        Sellers.Run run = new Sellers.Run(ex("id-t", "FromId", "SUCCEEDED", ""), new Sellers.Span(
                Instant.parse("2026-11-20T10:00:00Z"), Instant.parse("2026-11-20T11:30:00Z")), 4, Map.of(), Set.of(),
                false);
        assertEquals("id-t PASSED (2026-11-20 10:00 UTC)", run.line());
        assertEquals(Instant.parse("2026-11-20T11:30:00Z"), run.stop());
    }

    @Test
    void aStoppedRunsIdsAreOpenUntilACleanCleanupIsGivenThem() {
        Sellers.Run stopped = run(ex("happy-1", "Happy", "ABORTED", ""), 1, 0, Map.of("loanId", LOAN, "creditApprovalId",
                CA));
        Sellers.Run failedCleanup = run(ex("cleanup-1", "CleanupOnly", "FAILED", "UatCleanupFailed"), 2, null,
                Map.of("loanId", LOAN));
        Sellers.Run clean = run(ex("cleanup-2", "CleanupOnly", "SUCCEEDED", ""), 3, null, Map.of("loanId", LOAN));
        Sellers.Run passed = run(ex("happy-2", "Happy", "SUCCEEDED", ""), 4, 0, Map.of());

        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(List.of(passed, clean, failedCleanup, stopped));

        assertEquals(Map.of(stopped, Map.of("creditApprovalId", CA)), open, "the loan was cleaned, the CA was not");
        assertEquals(List.of(CA), Sellers.ids(open, false));
        Sellers.Run earlierClean = run(ex("cleanup-0", "CleanupOnly", "SUCCEEDED", ""), 0, null, Map.of("creditApprovalId",
                CA));
        assertEquals(Map.of(stopped, Map.of("creditApprovalId", CA)), Sellers.leftOpen(List.of(earlierClean, stopped,
                clean)), "a cleanup before the run cleans none of its ids");
        assertEquals(Map.of(stopped, Map.of("loanId", LOAN, "creditApprovalId", CA)), Sellers.leftOpen(List.of(stopped,
                failedCleanup)), "a failed cleanup cleans nothing");
        assertTrue(Sellers.leftOpen(List.of(stopped, run(ex("c", "CleanupOnly", "SUCCEEDED", ""), 9, null,
                Map.of("loanId", LOAN, "creditApprovalId", CA)))).isEmpty(), "every id cleaned: the run is gone");
    }

    @Test
    void whatLeavesThingsOpenAndHowARunReads() {
        assertTrue(run(ex("a", "Happy", "TIMED_OUT", ""), 0, 0, Map.of()).leftOpen());
        assertTrue(run(ex("a", "Happy", "FAILED", "UatCleanupFailed"), 0, 0, Map.of()).leftOpen());
        assertFalse(run(ex("a", "Happy", "FAILED", "UatRunFailed"), 0, 0, Map.of()).leftOpen(), "its cleanup ran clean");
        assertTrue(run(ex("a", "FromId", "SUCCEEDED", ""), 0, 0, Map.of()).leftOpen(), "an id run cleans nothing");
        assertFalse(run(ex("a", "FromId", "RUNNING", ""), 0, 0, Map.of()).leftOpen());
        assertFalse(run(ex("a", "CleanupOnly", "ABORTED", ""), 0, null, Map.of()).leftOpen());
        assertEquals(List.of("CLEAN", "PASSED", "CLEANUP FAILED", "FAILED", "STOPPED", "TIMED OUT", "RUNNING"),
                List.of(run(ex("a", "CleanupOnly", "SUCCEEDED", ""), 0, null, Map.of()).verdict(),
                        run(ex("a", "Happy", "SUCCEEDED", ""), 0, 0, Map.of()).verdict(),
                        run(ex("a", "Happy", "FAILED", "UatCleanupFailed"), 0, 0, Map.of()).verdict(),
                        run(ex("a", "Happy", "FAILED", "UatRunFailed"), 0, 0, Map.of()).verdict(),
                        run(ex("a", "Happy", "ABORTED", ""), 0, 0, Map.of()).verdict(),
                        run(ex("a", "Happy", "TIMED_OUT", ""), 0, 0, Map.of()).verdict(),
                        run(ex("a", "Happy", "RUNNING", ""), 0, 0, Map.of()).verdict()));
        assertEquals("a PASSED (2026-11-20 10:00 UTC)", run(ex("a", "Happy", "SUCCEEDED", ""), 0, 0, Map.of()).line());
        assertEquals("credit approval", Sellers.kind("creditApprovalId"));
    }

    @Test
    void eachSellerIsCleanBusyOrNeedsCleanupAtItsIdsStatusesNow() {
        Sellers.Run busy = run(ex("happy-3", "Happy", "RUNNING", ""), 5, 1, Map.of());
        Sellers.Run stopped = run(ex("happy-1", "Happy", "ABORTED", ""), 1, 2, Map.of("loanId", LOAN, "creditApprovalId",
                CA, "applicationId", APP));
        Sellers.Run id = run(ex("id-1", "FromId", "SUCCEEDED", ""), 2, null, Map.of("applicationId", APP));
        List<Sellers.Run> runs = List.of(busy, stopped, id, run(ex("happy-0", "Happy", "SUCCEEDED", ""), 0, 0, Map.of()));
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(runs);
        Map<String, String> now = Map.of(LOAN, "CLOSED", CA, "ACTIVE");

        List<Sellers.Seller> sellers = Sellers.of(runs, open, now, 4);

        assertEquals(List.of("clean", "busy", "NEEDS CLEANUP", "clean"), sellers.stream().map(Sellers.Seller::state)
                .toList());
        assertEquals(List.of(new Sellers.Open("credit approval", CA, "ACTIVE", "happy-1", "creditApprovalId", false),
                new Sellers.Open("application", APP, "not read", "happy-1", "applicationId", false)), sellers.get(2)
                .open().stream()
                .sorted(java.util.Comparator.comparing(Sellers.Open::kind).reversed()).toList(), "the loan is CLOSED");
        List<String> lines = Sellers.lines(sellers);
        assertEquals("  #0  clean         last: happy-0 PASSED (2026-11-20 10:00 UTC)", lines.get(0));
        assertEquals("  #1  busy          happy-3 is running", lines.get(1));
        assertEquals("  #2  NEEDS CLEANUP 2 open: ./uat.sh cleanup seller 2", lines.get(2));
        assertTrue(lines.contains("        credit approval " + CA + " ACTIVE (from happy-1)"), lines.toString());
        assertEquals("  #3  clean         no run in the last 90 days", lines.get(lines.size() - 1));
        assertEquals(List.of(1, 2), Sellers.of(runs, open, now, 0).stream().map(Sellers.Seller::index).skip(1)
                .toList(), "with no count, the sellers the runs name");
        Sellers.Seller none = Sellers.unassigned(runs, open, now).get(0);
        assertEquals(List.of(id), none.runs());
        assertEquals(1, none.open().size());
    }

    /** A run from an id on seller 4, started at {@code minute}, ending a minute later. */
    private static Sellers.Run idRun(String name, int minute, Map<String, String> ids, Set<String> given) {
        Instant start = Instant.parse("2026-11-20T10:00:00Z").plusSeconds(60L * minute);
        return new Sellers.Run(ex(name, "FromId", "SUCCEEDED", ""), new Sellers.Span(start, start.plusSeconds(60)), 4,
                ids, given, false);
    }

    @Test
    void aChainOfRunsFromAnIdLeavesNoApplicationWithAnUnknownCreditApproval() {
        String offer = "amzn1.lending.offer.us.o";
        Sellers.Run made = idRun("id-2", 2, Map.of("applicationId", APP), Set.of(offer));
        Sellers.Run approval = idRun("id-3", 3, Map.of("applicationId", APP, "creditApprovalId", CA), Set.of(APP));
        Sellers.Run loan = idRun("id-4", 4, Map.of("creditApprovalId", CA, "loanId", LOAN), Set.of(CA));
        Sellers.Run cleanup = run(ex("cleanup-5", "CleanupOnly", "SUCCEEDED", ""), 6, null, Map.of("loanId", LOAN,
                "creditApprovalId", CA));
        List<Sellers.Run> runs = List.of(made, approval, loan, cleanup);
        Map<String, String> now = Map.of(APP, "CLOSED", CA, "CLOSED", LOAN, "CLOSED");

        assertEquals(List.of(), Sellers.seller(4, runs, Sellers.leftOpen(runs), now).open(), "the credit approval of"
                + " the application id-2 made is id-3's, and the cleanup closed it");
        List<Sellers.Run> unseen = List.of(made, cleanup);
        assertEquals(List.of(new Sellers.Open("application", APP, "CLOSED, its credit approval not known: cleanup"
                + " finds and closes it", "id-2", "applicationId", false)), Sellers.seller(4, unseen,
                Sellers.leftOpen(unseen), now).open(), "no run holds its credit approval");
        Sellers.Run refused = idRun("id-3", 3, Map.of(), Set.of(APP));
        Sellers.Run earlier = idRun("id-1", 1, Map.of("applicationId", APP, "creditApprovalId", CA), Set.of(APP));
        Sellers.Run elsewhere = new Sellers.Run(ex("id-6", "FromId", "SUCCEEDED", ""), new Sellers.Span(Instant.parse(
                "2026-11-20T10:07:00Z"), null), 3, Map.of("applicationId", APP, "creditApprovalId", CA), Set.of(APP),
                false);
        Sellers.Run another = idRun("id-7", 7, Map.of("applicationId", APP + "2", "creditApprovalId", CA + "2"),
                Set.of(APP + "2"));
        for (Sellers.Run other : List.of(refused, earlier, elsewhere, another)) {
            List<Sellers.Run> these = List.of(made, other);
            assertEquals(List.of("id-2 CLOSED, its credit approval not known: cleanup finds and closes it"),
                    Sellers.seller(4, these, Sellers.leftOpen(these), now).open().stream().filter(o -> APP.equals(
                    o.id())).map(o -> o.run() + " " + o.status()).toList(), other.name() + ": no later run on this"
                    + " seller holds the credit approval");
        }
        List<Sellers.Run> held = List.of(approval, cleanup);
        assertEquals(List.of(), Sellers.seller(4, held, Sellers.leftOpen(held), now).open(), "a run that held the"
                + " credit approval a cleanup then closed");
    }

    @Test
    void aSellersDetailListsItsRunsAndWhatIsOpen() {
        Sellers.Run stopped = run(ex("happy-1", "Happy", "ABORTED", ""), 1, 2, Map.of("creditApprovalId", CA));
        Sellers.Seller s = Sellers.of(List.of(stopped), Sellers.leftOpen(List.of(stopped)), Map.of(CA, "ACTIVE"), 3)
                .get(2);

        assertEquals(List.of("Seller #2: NEEDS CLEANUP", "Runs in the last 90 days, newest first:",
                "  happy-1 STOPPED (2026-11-20 10:01 UTC)", "Open now:", "  credit approval " + CA + " ACTIVE (from"
                + " happy-1)", "Clean up: ./uat.sh cleanup seller 2"), Sellers.detail(s));
        Sellers.Seller idle = Sellers.of(List.of(), Map.of(), Map.of(), 1).get(0);
        assertEquals(List.of("Seller #0: clean", "Runs in the last 90 days: none"), Sellers.detail(idle));
        Sellers.Run going = run(ex("happy-9", "Happy", "RUNNING", ""), 1, 0, Map.of());
        assertEquals("Seller #0: busy (happy-9 is running)", Sellers.detail(Sellers.of(List.of(going), Map.of(),
                Map.of(), 1).get(0)).get(0));
    }

    @Test
    void aNegativeMerchantIndexIsNoSellerAndACleanupClearsOnlyRunsThatHadEnded() {
        Sellers.Run odd = run(ex("console-1", "Happy", "ABORTED", ""), 1, -1, Map.of("loanId", LOAN));
        assertEquals(List.of(0), Sellers.of(List.of(odd), Sellers.leftOpen(List.of(odd)), Map.of(), 1).stream()
                .map(Sellers.Seller::index).toList());
        Sellers.Run going = new Sellers.Run(new Sellers.Exec("id-9", "arn", "FromId", "SUCCEEDED", ""),
                new Sellers.Span(Instant.parse("2026-11-20T10:00:00Z"), Instant.parse("2026-11-20T10:10:00Z")), 2,
                Map.of("loanId", LOAN), Set.of(), false);
        Sellers.Run during = run(ex("cleanup-9", "CleanupOnly", "SUCCEEDED", ""), 5, null, Map.of("loanId", LOAN));
        assertEquals(Map.of(going, Map.of("loanId", LOAN)), Sellers.leftOpen(List.of(going, during)),
                "a cleanup started before the run ended cleans none of it");
        assertEquals(List.of(), Sellers.ids(Sellers.leftOpen(List.of(new Sellers.Run(new Sellers.Exec("u", "a",
                "FromId", "SUCCEEDED", ""), new Sellers.Span(Instant.EPOCH, Instant.EPOCH), null,
                Map.of("loanId", LOAN), Set.of(), false))),
                false),
                "an unassigned run's ids are read only with --unassigned");
    }

    private static final String OFFER = "amzn1.lending.offer.us.o";

    @Test
    void anOfferWithNoApplicationIsListedButNeedsNoCleanupAndStaysUntilItReadsEnded() {
        Sellers.Run offerRun = run(ex("id-1", "FromId", "SUCCEEDED", ""), 1, 4, Map.of("offerId", OFFER));
        Sellers.Run clean = run(ex("cleanup-1", "CleanupOnly", "SUCCEEDED", ""), 2, null, Map.of("offerId", OFFER));
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(List.of(offerRun, clean));
        assertEquals(Map.of(offerRun, Map.of("offerId", OFFER)), open, "no cleanup can close an offer");

        Sellers.Seller inquired = Sellers.seller(4, List.of(offerRun, clean), open, Map.of(OFFER,
                "INQUIRED, expires 2026-12-11"));
        assertEquals("clean", inquired.state());
        assertEquals(List.of(), inquired.toClose());
        String line = "offer " + OFFER + " INQUIRED, expires 2026-12-11; a new run can still make its own offer (from id-1)";
        assertEquals(List.of(line), inquired.waiting());
        assertEquals(List.of("  #4  clean         last: id-1 PASSED (2026-11-20 10:01 UTC)", "        " + line),
                Sellers.lines(List.of(inquired)));
        assertEquals(List.of("Seller #4: clean", "Runs in the last 90 days, newest first:",
                "  id-1 PASSED (2026-11-20 10:01 UTC)", "Open now:", "  " + line), Sellers.detail(inquired));
        assertEquals("clean", Sellers.seller(4, List.of(offerRun), open, Map.of(OFFER, "OPEN")).state());

        Sellers.Seller applied = Sellers.seller(4, List.of(offerRun), open, Map.of(OFFER, "APPLIED, expires 2026-12-11"));
        assertEquals("NEEDS CLEANUP", applied.state(), "an APPLIED offer has an application cleanup can abandon");
        assertEquals(List.of(), applied.waiting());
        assertTrue(Sellers.detail(applied).contains("Clean up: ./uat.sh cleanup seller 4"));
        assertEquals("NEEDS CLEANUP", Sellers.seller(4, List.of(offerRun), open, Map.of()).state(), "not read");
        assertEquals(List.of(), Sellers.seller(4, List.of(offerRun), open, Map.of(OFFER, "EXPIRED")).open());
        assertFalse(new Sellers.Open("application", APP, "INQUIRED", "r", "applicationId", false).waits(),
                "only an offer waits");
    }

    @Test
    void aRunThatLostItsOffersIdIsListedWithoutBlockingTheSeller() {
        Sellers.Run lost = new Sellers.Run(ex("id-2", "FromId", "FAILED", "UatRunFailed"), new Sellers.Span(
                Instant.parse("2026-11-20T10:00:00Z"), null), 4, Map.of(), Set.of(), true);
        Sellers.Run stopped = run(ex("happy-1", "Happy", "ABORTED", ""), 3, 4, Map.of("loanId", LOAN));
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(List.of(lost, stopped));

        Sellers.Seller seller = Sellers.seller(4, List.of(lost, stopped), open, Map.of(LOAN, "ACTIVE"));

        String note = "id-2 FAILED: an offer may exist (id not recorded); a new run can still make its own offer";
        assertEquals(List.of(note), seller.waiting());
        assertEquals(List.of("  #4  NEEDS CLEANUP 1 open: ./uat.sh cleanup seller 4",
                "        loan " + LOAN + " ACTIVE (from happy-1)", "        " + note), Sellers.lines(List.of(seller)));
        assertEquals(List.of("Open now:", "  loan " + LOAN + " ACTIVE (from happy-1)", "  " + note,
                "Clean up: ./uat.sh cleanup seller 4"), Sellers.detail(seller).subList(4, 8));
        Sellers.Seller busy = Sellers.seller(4, List.of(lost, run(ex("happy-2", "Happy", "RUNNING", ""), 9, 4,
                Map.of())), Map.of(), Map.of());
        assertEquals(List.of("  #4  busy          happy-2 is running"), Sellers.lines(List.of(busy)),
                "busy says only that");
        assertEquals("INQUIRED", Sellers.bare("INQUIRED, expires 2026-12-11"));
        assertEquals("INQUIRED", Sellers.bare("INQUIRED"));
    }
}
