/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import com.amazon.lending.uat.report.PdfCanvas.Cell;
import com.amazon.lending.uat.report.PdfCanvas.Column;
import com.amazon.lending.uat.report.PdfCanvas.Mark;
import com.amazon.lending.uat.report.PdfCanvas.Span;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.ErrorHints;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.TestCase;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType1Font;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.amazon.lending.uat.report.PdfCanvas.BOLD;
import static com.amazon.lending.uat.report.PdfCanvas.ITALIC;
import static com.amazon.lending.uat.report.PdfCanvas.LEFT;
import static com.amazon.lending.uat.report.PdfCanvas.MONO;
import static com.amazon.lending.uat.report.PdfCanvas.REGULAR;
import static com.amazon.lending.uat.report.PdfCanvas.WIDTH;

/**
 * Renders a {@link RunReport} as an A4 PDF for a reader with no context: the verdict band, what to do next (each
 * failure with whose move it is, see {@link FailureCategory}), the scenarios, each scenario's steps under the stage
 * names the Step Functions console shows, its cleanup, what the run proves, and an appendix with the run details and
 * the onboarding check list.
 */
public final class PdfReport {
    static final Color GREEN = new Color(0x1E, 0x7B, 0x34);
    static final Color RED = new Color(0xB0, 0x1E, 0x1E);
    static final Color GREY = new Color(0x6B, 0x6B, 0x6B);
    static final Color FAILED_FILL = new Color(0xFD, 0xE7, 0xE7);
    static final Color SKIPPED_FILL = new Color(0xEF, 0xEF, 0xEF);
    static final Color BLUE = new Color(0x1F, 0x5F, 0xA8);
    static final Color AMBER = new Color(0x8A, 0x52, 0x00);
    static final Color PURPLE = new Color(0x6E, 0x1F, 0x86);
    private static final Color BOX_FILL = new Color(0xF6, 0xF7, 0xF9);
    private static final Color COMMAND_FILL = new Color(0xFF, 0xFF, 0xFF);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss 'UTC'",
            Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final float BODY = 10;
    private static final float SMALL = 9;

    /** A step's plain name and the stage (the console's box) it runs in. */
    private record Info(String label, String group) {
    }

    private static final Map<String, Info> STEPS = new LinkedHashMap<>();
    static final String CLEAN_UP = "Clean up";
    static final String START_FROM_ID = "StartFromId";

    static {
        step(StepPlan.PREFLIGHT, "Check credentials and access", StepPlan.PREFLIGHT);
        step(START_FROM_ID, "Read your id", "Start from id");
        step("CreateOffer", "Create offer", stageLabel(Domain.OFFER));
        step("InquireOffer", "Inquire offer", stageLabel(Domain.OFFER));
        step("CreateApplication", "Create application", stageLabel(Domain.APPLICATION));
        step("ReceiveApplication", "Receive application", stageLabel(Domain.APPLICATION));
        step("ApproveApplication", "Approve application", stageLabel(Domain.APPLICATION));
        step("ConfirmApplication", "Confirm application", stageLabel(Domain.APPLICATION));
        step("RejectApplication", "Reject application", stageLabel(Domain.APPLICATION));
        step("VerifyRejected", "Check rejected, offer expired", stageLabel(Domain.APPLICATION));
        step("AbandonApplication", "Abandon application", stageLabel(Domain.APPLICATION));
        step("VerifyAbandoned", "Check abandoned, offer expired", stageLabel(Domain.APPLICATION));
        step("LockAccountAndConfirm", "Lock account, confirm application", stageLabel(Domain.ACCOUNT_LOCK));
        step("ConfirmAccountLock", "Confirm account lock", stageLabel(Domain.ACCOUNT_LOCK));
        step("CreateCreditApproval", "Create credit approval", stageLabel(Domain.CREDIT_APPROVAL));
        step("WaitAfterCreditApproval", "Wait for the credit approval to settle", stageLabel(Domain.CREDIT_APPROVAL));
        step(StepPlan.CREATE_LOAN, "Create loan", stageLabel(Domain.LOAN));
        step("WaitAfterLoan", "Wait for the loan to settle", stageLabel(Domain.LOAN));
        step("CreateRepaymentSchedule", "Upload repayment schedule", stageLabel(Domain.REPAYMENTS));
        step("PayInstallment", "Mark installment 1 paid", stageLabel(Domain.REPAYMENTS));
        step("VerifyRepaymentSchedule", "Read schedule back, check it", stageLabel(Domain.REPAYMENTS));
        step("GetRepaymentDetail", "Read Amazon-collected repayments", stageLabel(Domain.REPAYMENTS));
        step("ReportLoanData", "Report loan data", stageLabel(Domain.REPORTING));
        step(StepPlan.CLEANUP, "Close and check what the run created", CLEAN_UP);
        step(StepPlan.CLEANUP_ONLY, "Close and check the ids given", CLEAN_UP);
    }

    /** Whether {@code step} has a plain name in reports. */
    static boolean labelled(String step) {
        return STEPS.containsKey(step);
    }

    private static void step(String name, String label, String group) {
        STEPS.put(name, new Info(label, group));
    }

    private static final Map<String, String> SCENARIO_LABELS = Map.of(StepPlan.HAPPY, "Happy path",
            StepPlan.REJECT, "Reject", StepPlan.ABANDON, "Abandon");
    private static final Map<String, String> SCENARIO_ABOUT = Map.of(
            StepPlan.HAPPY, "A seller takes the offer: offer, application, credit approval and loan, then everything"
                    + " the scenario created is closed and checked.",
            StepPlan.REJECT, "The lender rejects the application; the offer must then read as expired.",
            StepPlan.ABANDON, "The seller withdraws (abandons) the application; the offer must then read as expired.");

    /** Each onboarding check's short name in the "proves" box; the appendix keeps the full one. */
    static final Map<String, String> SHORT_CHECKS = Map.ofEntries(
            Map.entry("Credentials, role, API key and allowlisting (preflight; keys are checked by the first create)",
                    "Your AWS keys, role, API key and allowlisting"),
            Map.entry("Offer created and inquired", "Offer: create, inquire"),
            Map.entry("Application lifecycle (create, receive, approve, confirm)",
                    "Application: create, receive, approve, confirm"),
            Map.entry("Account lock (lock, confirm)", "Account lock: lock, confirm"),
            Map.entry("Credit approval created", "Credit approval: create"),
            Map.entry("Loan created", "Loan: create"),
            Map.entry("Repayment schedule upload and update", "Repayment schedule: upload, mark paid, read back"),
            Map.entry("Loan data reported", "Loan data reporting"),
            Map.entry("Application rejected by the lender (reject scenario)", "Lender rejects an application"),
            Map.entry("Application withdrawn by the seller (abandon scenario)", "Seller withdraws an application"),
            Map.entry("Resources closed and verified (loan, credit approval, application, lock)",
                    "Closing what the run made, checked by reading it back"));

    private final RunReport report;
    private final PdfCanvas pdf;
    /** Whether the report has a "What to do next" card, which a failed step's row points to. */
    private final boolean hasCards;

    private PdfReport(RunReport report, PdfCanvas pdf) {
        this.report = report;
        this.pdf = pdf;
        this.hasCards = !Problems.of(report).isEmpty();
    }

    /** The report as PDF bytes. */
    public static byte[] render(RunReport report) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PdfReport r = new PdfReport(report, new PdfCanvas(doc));
            r.write();
            r.pdf.finish(r::footer);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            return bytes.toByteArray();
        }
    }

    private boolean cleanupOnly() {
        return report.meta().execution().cleanupOnly();
    }

    private void write() throws IOException {
        band();
        facts();
        pdf.down(6);
        pdf.paragraph(new Span(headline(), BOLD, 11, Color.BLACK), LEFT, WIDTH);
        Optional<String> requested = Problems.requested(report);
        if (requested.isPresent()) {
            pdf.down(2);
            pdf.paragraph(new Span(requested.get(), REGULAR, BODY, Color.BLACK), LEFT, WIDTH);
        }
        pdf.down(8);
        nextSteps();
        if (report.idRun().isPresent()) {
            idRun(report.idRun().get());
        } else if (cleanupOnly()) {
            cleanupSection("", report.cleanup());
        } else {
            summary();
            int n = 1;
            for (RunReport.Scenario sc : report.scenarios()) {
                scenario(n++, sc);
            }
            proves();
        }
        appendix();
    }

    // ---- 1. Header band ----

    private void band() throws IOException {
        float h = 94;
        float top = pdf.y();
        pdf.fill(verdictColour(report.verdict()), LEFT, top - h, WIDTH, h);
        pdf.text(BOLD, 30, Color.WHITE, LEFT + 14, top - 36, report.verdict());
        pdf.text(BOLD, 12, Color.WHITE, LEFT + 14, top - 55, PdfCanvas.fit(counts(), BOLD, 12, WIDTH - 28));
        String test = cleanupOnly() || testName().isEmpty() ? "" : "  ·  test " + testName();
        pdf.text(REGULAR, BODY, Color.WHITE, LEFT + 14, top - 70, (cleanupOnly() ? "LPG connection test: cleanup"
                : "LPG connection test") + test);
        pdf.text(BOLD, BODY, Color.WHITE, LEFT + 14, top - 84, environment(report.meta().product()));
        ReportMeta.Execution e = report.meta().execution();
        right(BOLD, 11, top - 20, PdfCanvas.fit(Objects.requireNonNullElse(e.runName(), ""), BOLD, 11,
                WIDTH - 44 - PdfCanvas.width(report.verdict(), BOLD, 30)));
        right(REGULAR, BODY, top - 36, e.start() == null ? "" : DATE_TIME.format(e.start()));
        right(REGULAR, BODY, top - 52, "Took " + duration(report.elapsed().toMillis()));
        pdf.down(h + 10);
    }

    private void right(PDType1Font font, float size, float baseline, String s) throws IOException {
        pdf.text(font, size, Color.WHITE, LEFT + WIDTH - 14 - PdfCanvas.width(s, font, size), baseline, s);
    }

    /**
     * The band's count: {@code 9 of 10 planned steps passed · 0 of 1 scenarios}. A planned step the run never reached counts
     * as not passed; a cleanup run counts the resources it closed and checked.
     */
    String counts() {
        Optional<IdRun> id = report.idRun();
        if (id.isPresent()) {
            IdRun run = id.get();
            if (run.stage().isEmpty()) {
                return "Nothing ran: no stage started";
            }
            long passed = run.planned().stream().filter(step -> report.steps().stream().anyMatch(r -> step.equals(
                    r.name()) && StepResult.SUCCEEDED.equals(r.status()))).count();
            return passed + " of " + run.planned().size() + " steps passed  ·  stage " + stageLabel(run.stage())
                    + (run.done().isEmpty() ? "" : " (" + run.done().size() + " done by you)");
        }
        if (cleanupOnly()) {
            if (cleanupResult("").isEmpty()) {
                // Stopped or timed out: what it was given may still be open, whatever rows it carries.
                return "Cleanup did not finish";
            }
            Map<String, Resource> resources = resources(report.cleanup());
            long ok = resources.values().stream().filter(r -> !r.open()).count();
            long checked = resources.values().stream().filter(r -> r.verify != null && !r.open()).count();
            return resources.isEmpty() ? "Nothing to close" : ok + " of " + resources.size() + " resources closed"
                    + (ok == 0 ? "" : checked == ok ? " and checked" : ", " + checked + " checked");
        }
        int passed = 0;
        int skipped = 0;
        int total = 0;
        boolean first = true;
        for (RunReport.Scenario sc : report.scenarios()) {
            List<RunReport.Row> own = report.steps().stream().filter(r -> sc.name().equals(r.scenario())).toList();
            List<RunReport.Row> rows = (RunReport.NOT_RUN.equals(sc.verdict()) ? planned(sc.name(), first).stream()
                    .filter(st -> !st.startsWith("Wait")).map(st -> new RunReport.Row(st, NOT_RUN_STATUS,
                            new RunReport.Detail(0, "", "", "", ""), sc.name())).toList()
                    : withNotRun(sc.name(), own, first)).stream()
                    .filter(r -> ScenarioStart.scenarioOf(r.name()).isEmpty()).toList();
            // The step a stopped run was in counts as a step that did not pass.
            for (RunReport.Row r : rows) {
                total++;
                passed += StepResult.SUCCEEDED.equals(r.status()) ? 1 : 0;
                skipped += StepResult.SKIPPED.equals(r.status()) ? 1 : 0;
            }
            first = false;
        }
        long scenariosPassed = report.scenarios().stream().filter(sc -> RunReport.PASSED.equals(sc.verdict())).count();
        return passed + " of " + total + " planned steps passed" + (skipped == 0 ? "" : " (" + skipped + " skipped)")
                + "  ·  " + scenariosPassed + " of " + report.scenarios().size()
                + " scenarios";
    }

    private void facts() throws IOException {
        ReportMeta.Product p = report.meta().product();
        String test = testName().isEmpty() ? "not recorded" : testName() + TestCase.named(testName())
                .map(t -> " (" + t.description() + ")").orElse("");
        List<String[]> facts = List.of(new String[] {"Partner", p.partnerCode(), "Product", p.productCode()},
                new String[] {"Marketplace", p.marketplace() + " · " + p.currency(), "Test", test});
        float labelW = 62;
        float[] x = {LEFT, LEFT + 200};
        float[] valueW = {200 - labelW - 8, WIDTH - 200 - labelW};
        for (String[] row : facts) {
            float h = 0;
            float top = pdf.y();
            for (int c = 0; c < 2; c++) {
                List<Span> value = List.of(new Span(row[2 * c + 1], REGULAR, BODY, Color.BLACK));
                h = Math.max(h, PdfCanvas.height(value, valueW[c]));
                pdf.text(BOLD, SMALL, GREY, x[c], top - BODY, row[2 * c]);
                pdf.spans(value, x[c] + labelW, top, valueW[c]);
            }
            pdf.down(h + 2);
        }
    }

    /** The endpoint the run used, said to be a test one. */
    static String environment(ReportMeta.Product p) {
        return "Test environment (" + p.endpoint() + "), not production";
    }

    /** One sentence on the outcome. */
    String headline() {
        String verdict = report.verdict();
        if (report.idRun().isPresent()) {
            return idHeadline(report.idRun().get());
        }
        if (cleanupOnly()) {
            return RunReport.CLEAN.equals(verdict) ? "Cleanup closed and checked everything it was given."
                    : "Cleanup failed: something may still be open (see below).";
        }
        long ran = report.scenarios().stream().filter(sc -> !RunReport.NOT_RUN.equals(sc.verdict())).count();
        if (RunReport.PASSED.equals(verdict)) {
            return (ran == 1 ? "The " + scenarioWords(report.scenarios().get(0).name()) + " passed"
                    : "All " + ran + " scenarios passed")
                    + ", and cleanup closed and checked everything the run created.";
        }
        Optional<RunReport.Row> f = report.failure();
        if (f.isPresent()) {
            RunReport.Row row = f.get();
            String where = "\"" + label(row) + "\" in the " + scenarioWords(row.scenario());
            if (stopped(row)) {
                return "The run was stopped (" + row.message().substring("execution ".length()) + ") during "
                        + where + ", before cleanup ran: what it created may still be open.";
            }
            if (StepPlan.PREFLIGHT.equals(row.name())) {
                return "The run failed at " + where + ", before it created anything: nothing needs cleaning up.";
            }
            return "The run failed at " + where + (forced(row) ? ", as its inputs asked."
                    : "; " + cleanupClause(row.scenario()) + ".");
        }
        return RunReport.CLEANUP_FAILED.equals(verdict) ? "The steps passed, but cleanup failed: something may still"
                + " be open (see below)." : "The run did not pass (see below).";
    }

    private String cleanupClause(String scenario) {
        Optional<RunReport.Row> done = cleanupResult(scenario);
        if (done.isEmpty()) {
            return Problems.leftOpen(report, scenario) ? "cleanup did not run, so what it created may still be open"
                    : "it created nothing, so nothing needs cleaning up";
        }
        return StepResult.FAILED.equals(done.get().status()) ? "cleanup also failed, so something may still be open"
                : "cleanup then closed and checked everything it created";
    }

    // ---- 2. What to do next ----

    /** The "What to do next" cards for {@code report}. */
    static List<Problems.Problem> cards(RunReport report) {
        return Problems.of(report);
    }

    private String seller() {
        Object index = report.meta().execution().input().get("merchantIndex");
        return index == null && report.idRun().filter(r -> r.id() != null).isPresent()
                ? "seller not managed by this tool" : "seller #" + Objects.requireNonNullElse(index, "0");
    }

    private static Color categoryColour(FailureCategory category) {
        return switch (category) {
            case AMAZON_SIDE -> BLUE;
            case PARTNER_SETUP -> RED;
            case PARTNER_DATA -> AMBER;
            case CLEANUP_NEEDED -> PURPLE;
            default -> GREY;
        };
    }

    private void nextSteps() throws IOException {
        List<Problems.Problem> cards = Problems.of(report);
        if (cards.isEmpty()) {
            return;
        }
        pdf.need(60);
        pdf.text(BOLD, 13, Color.BLACK, LEFT, pdf.y() - 13, "What to do next");
        pdf.down(19);
        for (Problems.Problem card : cards) {
            card(card);
        }
        pdf.down(4);
    }

    private static final float CARD_PAD = 8;
    private static final float CARD_LABEL = 80;
    private static final float CARD_VALUE = WIDTH - 2 * CARD_PAD - 4 - CARD_LABEL;
    static final String HOW_TO_FIX = "How to fix";

    /** A card's lines below its title: how to fix first, then what cleanup found, the error, step, id and time. */
    static List<String[]> lines(Problems.Problem p) {
        List<String[]> lines = new ArrayList<>();
        lines.add(new String[] {HOW_TO_FIX, p.howToFix()});
        if (!p.why().isEmpty()) {
            lines.add(new String[] {"Why", p.why()});
        }
        if (!p.stillOpen().isEmpty()) {
            lines.add(new String[] {"Still open", String.join("\n", p.stillOpen())});
        }
        if (!p.mayBeOpen().isEmpty()) {
            lines.add(new String[] {"May be open", String.join("\n", p.mayBeOpen())});
        } else if (!p.why().isEmpty() && p.stillOpen().isEmpty()) {
            lines.add(new String[] {"May be open", "nothing the run recorded an id for"});
        }
        if (!p.error().message().isEmpty()) {
            lines.add(new String[] {"Error", p.error().line()});
        }
        if (!p.step().isEmpty()) {
            lines.add(new String[] {"Step", p.step()});
        }
        if (!p.resourceId().isEmpty()) {
            lines.add(new String[] {"Resource id", p.resourceId()});
        }
        if (!p.at().isEmpty()) {
            lines.add(new String[] {"Time", DATE_TIME.format(Instant.parse(p.at()))});
        }
        return lines;
    }

    private void card(Problems.Problem card) throws IOException {
        Color colour = categoryColour(card.tag());
        List<String[]> lines = lines(card);
        float h = CARD_PAD + 18 + 15;
        for (String[] l : lines) {
            h += PdfCanvas.height(values(l), CARD_VALUE) + 3;
        }
        h += card.command().isEmpty() ? 0 : commandHeight(card.command()) + 3;
        h += CARD_PAD;
        pdf.need(h);
        float top = pdf.y();
        pdf.fill(BOX_FILL, LEFT, top - h, WIDTH, h);
        pdf.fill(colour, LEFT, top - h, 4, h);
        float x = LEFT + CARD_PAD + 4;
        String pill = card.tag().tag();
        float pillW = PdfCanvas.width(pill, BOLD, SMALL) + 12;
        pdf.fill(colour, x, top - CARD_PAD - 14, pillW, 14);
        pdf.text(BOLD, SMALL, Color.WHITE, x + 6, top - CARD_PAD - 10, pill);
        float at = top - CARD_PAD - 18;
        pdf.text(BOLD, 11, Color.BLACK, x, at - 11, PdfCanvas.fit(card.title(), BOLD, 11, WIDTH - 2 * CARD_PAD - 4));
        at -= 15;
        for (String[] l : lines) {
            pdf.text(BOLD, SMALL, GREY, x, at - SMALL, l[0]);
            at -= pdf.spans(values(l), x + CARD_LABEL, at, CARD_VALUE) + 3;
            if (l[0].equals(HOW_TO_FIX) && !card.command().isEmpty()) {
                at -= command(card.command(), x + CARD_LABEL, at) + 3;
            }
        }
        pdf.down(h + 8);
    }

    private static float commandHeight(String command) throws IOException {
        return PdfCanvas.height(List.of(new Span(command, MONO, BODY, Color.BLACK)), CARD_VALUE - 12) + 6;
    }

    /** {@code command} on a white strip; returns its height. */
    private float command(String command, float x, float top) throws IOException {
        float h = commandHeight(command);
        pdf.fill(COMMAND_FILL, x, top - h, CARD_VALUE, h);
        pdf.spans(List.of(new Span(command, MONO, BODY, Color.BLACK)), x + 6, top - 3, CARD_VALUE - 12);
        return h;
    }

    /** A card line's value, one span per line, cut at {@link #MAX_BOX_VALUE} characters so a card fits a page. */
    private static List<Span> values(String[] line) {
        boolean todo = HOW_TO_FIX.equals(line[0]);
        String text = line[1].length() > MAX_BOX_VALUE ? line[1].substring(0, MAX_BOX_VALUE) + "..." : line[1];
        return text.lines().map(l -> new Span(l, todo ? BOLD : REGULAR, BODY, Color.BLACK)).toList();
    }

    static final int MAX_BOX_VALUE = 600;

    private static boolean stopped(RunReport.Row row) {
        return RunReport.stopped(row);
    }

    private static boolean forced(RunReport.Row row) {
        return ErrorHints.forced(row.message());
    }

    // ---- A run from an LPG id ----

    /** {@code CreditApproval} as {@code Credit approval}, the stage's box name. */
    static String stageLabel(String stage) {
        String words = stage.replaceAll("(?<=[a-z])([A-Z])", " $1").toLowerCase(Locale.ROOT);
        return capitalise(words);
    }

    private String idHeadline(IdRun run) {
        Optional<RunReport.Row> f = report.failure();
        if (run.stage().isEmpty()) {
            return f.map(r -> StepPlan.PREFLIGHT.equals(r.name()) ? "The run failed at \"" + label(r)
                    + "\", before it read your id: nothing was changed."
                    : r.message().startsWith(FailureCategory.REFUSED) ? "Nothing ran: your id can't start a run as"
                    + " it is (see below), and nothing was changed."
                    : "The run failed at \"" + label(r) + "\", before it picked a stage: nothing was changed.")
                    .orElse("Nothing ran.");
        }
        String from = run.id() == null ? "from nothing (a new offer)" : "from your " + run.type() + " (" + run.status()
                + ")";
        if (f.isPresent()) {
            return "The run of " + IdRun.stageWords(run.stage()) + " " + from + " failed at \"" + label(f.get())
                    + "\". Nothing was cleaned up: see Open now.";
        }
        return "The run of " + IdRun.stageWords(run.stage()) + " " + from + " passed. Nothing was cleaned up: see Open"
                + " now.";
    }

    private void idRun(IdRun run) throws IOException {
        sectionTitle("Your starting point");
        // An id the run did not read is shown only in LPG's form: a value pasted there could be a key.
        String given = String.valueOf(RunReport.shownInput(Map.of("id", Objects.requireNonNullElse(run.id(), "")))
                .get("id"));
        pdf.paragraph(new Span(run.id() == null && run.stage().isEmpty() ? "Your id was not read: the run stopped"
                + " before it, and nothing was changed." : run.id() == null ? "No id: the run made a new offer, on "
                + seller() + "." : run.type().isEmpty() ? "Your id " + given + ", which the run refused or did not get"
                + " as far as reading." : "Your " + run.type() + " " + run.id() + ", which LPG read as " + run.status()
                + ".", REGULAR, BODY, Color.BLACK), LEFT, WIDTH);
        if (run.id() != null) {
            pdf.paragraph(new Span("Seller: " + seller() + ".", REGULAR, BODY, Color.BLACK), LEFT, WIDTH);
        }
        if (!run.stage().isEmpty()) {
            pdf.paragraph(new Span("It goes on in " + IdRun.stageWords(run.stage()) + (run.done().isEmpty() ? "."
                    : ", whose first " + (run.done().size() == 1 ? "step" : run.done().size() + " steps")
                    + " your resource had done."), REGULAR, BODY, Color.BLACK), LEFT, WIDTH);
        }
        terms();
        pdf.down(10);
        sectionTitle("What ran");
        List<PdfCanvas.Row> table = new ArrayList<>();
        Set<String> shown = new HashSet<>();
        List<String> lead = List.of(StepPlan.PREFLIGHT, START_FROM_ID);
        report.steps().stream().filter(r -> lead.contains(r.name())).forEach(r -> table.add(stepRow(r, shown.add(
                r.id()))));
        if (!run.stage().isEmpty()) {
            table.add(PdfCanvas.Row.heading(stageLabel(run.stage())));
            run.done().forEach(step -> table.add(PdfCanvas.Row.of(SKIPPED_FILL, new Cell(new Span(STEPS.get(step)
                    .label(), REGULAR, SMALL, GREY)), new Cell(new Span("DONE BY YOU", BOLD, SMALL, GREY)),
                    new Cell(new Span("-", REGULAR, SMALL, GREY)), new Cell(new Span("your resource had done it: it"
                            + " passed through", ITALIC, SMALL, GREY)))));
            String reason = report.failure().filter(r -> !stopped(r)).isPresent() ? NOT_RUN_FAILED : NOT_RUN_STOPPED;
            for (String step : run.planned()) {
                Optional<RunReport.Row> row = report.steps().stream().filter(r -> step.equals(r.name())).findFirst();
                table.add(row.isPresent() ? stepRow(row.get(), shown.add(row.get().id()))
                        : notRunRow(STEPS.get(step).label(), reason));
            }
            // A failed row the stage's plan does not name (its box, or the stop) is shown too.
            report.steps().stream().filter(r -> StepResult.FAILED.equals(r.status()) && !lead.contains(r.name())
                    && !run.planned().contains(r.name())).forEach(r -> table.add(stepRow(r, shown.add(r.id()))));
        }
        pdf.table(STEP_COLUMNS, table, "What ran  (continued)");
        if (!report.repayments().isEmpty()) {
            repayments();
        }
        List<String> others = Domain.STAGES.stream().filter(st -> !st.equals(run.stage())).map(PdfReport::stageLabel)
                .toList();
        pdf.down(4);
        pdf.paragraph(new Span("Not part of this run: " + String.join(", ", others) + ".", ITALIC, SMALL, GREY), LEFT,
                WIDTH);
        pdf.down(10);
        sectionTitle("Changes to your resources");
        bullets(!run.changes().isEmpty() ? run.changes() : List.of(run.stage().isEmpty() ? "None: nothing ran."
                : run.id() == null ? "None: the run started from nothing of yours." : "None."));
        pdf.down(10);
        sectionTitle("Open now");
        if (run.open().isEmpty()) {
            pdf.paragraph(new Span(run.stage().isEmpty() ? "Nothing: the run made nothing and changed nothing of yours."
                    : "Nothing: every id the run knows is ended.", REGULAR, BODY, GREY), LEFT, WIDTH);
        } else {
            List<PdfCanvas.Row> rows = new ArrayList<>();
            for (IdRun.Open o : run.open()) {
                rows.add(PdfCanvas.Row.of(null, new Cell(new Span(capitalise(o.kind()), BOLD, SMALL, Color.BLACK)),
                        new Cell(new Span(o.id(), REGULAR, SMALL, Color.BLACK)),
                        new Cell(new Span(o.status(), BOLD, SMALL, Color.BLACK)),
                        new Cell(new Span(o.yours() ? "yours" : "made by this run", REGULAR, SMALL, Color.BLACK))));
            }
            pdf.table(List.of(new Column("Resource", 100), new Column("Id", WIDTH - 300), new Column("Status", 100),
                    new Column("Whose", 100)), rows);
        }
        pdf.down(10);
        sectionTitle("Next");
        if (run.next().isEmpty()) {
            pdf.paragraph(new Span("Nothing goes on from this run" + (report.failure().isPresent() ? ": see What to do"
                    + " next at the top." : "."), REGULAR, BODY, GREY), LEFT, WIDTH);
        } else {
            for (String command : run.next()) {
                pdf.paragraph(new Span(command, MONO, BODY, Color.BLACK), LEFT, WIDTH);
            }
        }
        pdf.down(10);
        sectionTitle("Clean up");
        if (run.cleanupCommand().isEmpty()) {
            pdf.paragraph(new Span(run.open().isEmpty() ? "Nothing to clean up." : "Nothing cleanup can close: the"
                    + " offer ends when it expires, and " + Domain.OFFER_NO_BLOCK + " (" + Domain.OFFER_REFUSED + ").",
                    REGULAR, BODY, GREY), LEFT, WIDTH);
        } else {
            pdf.paragraph(new Span("This run cleaned nothing up. To close what is open, yours included:", REGULAR,
                    BODY, Color.BLACK), LEFT, WIDTH);
            pdf.paragraph(new Span(run.cleanupCommand(), MONO, BODY, Color.BLACK), LEFT, WIDTH);
        }
    }

    private void bullets(List<String> items) throws IOException {
        for (String item : items) {
            float top = pdf.y();
            pdf.mark(Mark.BULLET, Color.BLACK, LEFT, top - SMALL, SMALL * 0.9f);
            pdf.down(pdf.spans(List.of(new Span(item, REGULAR, BODY, Color.BLACK)), LEFT + 12, top, WIDTH - 12) + 2);
        }
    }

    // ---- 3. Summary ----

    private void summary() throws IOException {
        sectionTitle("Scenarios");
        List<Column> columns = List.of(new Column("Scenario", 130), new Column("Result", 100),
                new Column("Steps passed", 125), new Column("Cleanup", 90), new Column("Duration", 70));
        List<PdfCanvas.Row> rows = new ArrayList<>();
        for (RunReport.Scenario sc : report.scenarios()) {
            boolean notRun = RunReport.NOT_RUN.equals(sc.verdict());
            Color colour = notRun ? GREY : verdictColour(sc.verdict());
            rows.add(PdfCanvas.Row.of(notRun ? SKIPPED_FILL : null,
                    new Cell(new Span(scenarioTitle(sc.name()), BOLD, BODY, Color.BLACK)),
                    new Cell(new Span(sc.verdict(), BOLD, BODY, colour)),
                    new Cell(new Span(notRun ? "-" : stepsPassed(sc), REGULAR, BODY, Color.BLACK)),
                    cleanupCell(sc),
                    new Cell(new Span(notRun ? "-" : duration(sc.durationMs()), REGULAR, BODY, Color.BLACK))));
        }
        pdf.table(columns, rows);
        pdf.down(5);
        pdf.paragraph(new Span("Options: " + options(), REGULAR, SMALL, GREY), LEFT, WIDTH);
        terms();
    }

    /** The terms the run sent, each with its source. */
    private void terms() throws IOException {
        pdf.paragraph(new Span("Terms: " + report.evidence().terms().map(ChosenTerms::line).orElse("none (this run sent"
                + " none)"), REGULAR, SMALL, GREY), LEFT, WIDTH);
    }

    private String stepsPassed(RunReport.Scenario sc) {
        int failed = sc.stepsTotal() - sc.stepsPassed() - sc.stepsSkipped();
        List<String> notes = new ArrayList<>();
        if (failed > 0) {
            notes.add(failed + " failed");
        }
        if (sc.stepsSkipped() > 0) {
            notes.add(sc.stepsSkipped() + " skipped");
        }
        if (report.steps().stream().anyMatch(r -> sc.name().equals(r.scenario()) && stopped(r))) {
            notes.add("then stopped");
        }
        return sc.stepsPassed() + " of " + sc.stepsTotal() + (notes.isEmpty() ? "" : " (" + String.join(", ", notes)
                + ")");
    }

    private Cell cleanupCell(RunReport.Scenario sc) {
        if (RunReport.NOT_RUN.equals(sc.verdict())) {
            return new Cell(new Span("-", REGULAR, BODY, GREY));
        }
        Optional<RunReport.Row> done = cleanupResult(sc.name());
        if (done.isEmpty()) {
            return new Cell(new Span("Did not run", BOLD, BODY, RED));
        }
        boolean failed = StepResult.FAILED.equals(done.get().status());
        return new Cell(List.of(new Span(failed ? "Failed" : "Clean", BOLD, BODY, failed ? RED : GREEN)),
                failed ? Mark.CROSS : Mark.TICK);
    }

    /** The scenario's cleanup row, if its cleanup ran. */
    private Optional<RunReport.Row> cleanupResult(String scenario) {
        return Problems.cleanupResult(report, scenario);
    }

    /** The run's options in words; lock and repayments come from the steps when the input does not set them. */
    String options() {
        Map<String, Object> input = report.meta().execution().input();
        List<String> parts = new ArrayList<>(List.of("account lock " + (lockOn() ? "ON" : "off"),
                "repayments " + (repaymentsOn() ? "ON" : "off"), seller(),
                "scenario " + report.meta().execution().scenario().orElse(StepPlan.HAPPY)));
        input.forEach((k, v) -> {
            if (!List.of("accountLockRequired", "includeRepayments", "merchantIndex", "scenario").contains(k)) {
                parts.add(k + "=" + v);
            }
        });
        return String.join("  ·  ", parts);
    }

    private boolean lockOn() {
        return flag("accountLockRequired", "LockAccountAndConfirm");
    }

    private boolean repaymentsOn() {
        return flag("includeRepayments", "CreateRepaymentSchedule");
    }

    /** Whether option {@code key} was on: in the input, set by the test, or shown by {@code step}'s row. */
    private boolean flag(String key, String step) {
        return truthy(key) || TestCase.named(testName()).filter(t -> Boolean.TRUE.equals(t.options().get(key)))
                .isPresent() || report.steps().stream().anyMatch(r -> step.equals(r.name()));
    }

    private boolean truthy(String key) {
        return Boolean.parseBoolean(String.valueOf(report.meta().execution().input().get(key)));
    }

    // ---- 4. Steps by stage ----

    private static final List<Column> STEP_COLUMNS = List.of(new Column("Step", 150), new Column("Result", 60),
            new Column("Took", 45), new Column("Detail", WIDTH - 255));

    private void scenario(int n, RunReport.Scenario sc) throws IOException {
        pdf.down(10);
        pdf.need(90);
        float top = pdf.y();
        String title = n + "   " + scenarioTitle(sc.name());
        pdf.text(BOLD, 15, Color.BLACK, LEFT, top - 15, title);
        badge(LEFT + PdfCanvas.width(title, BOLD, 15) + 10, top - 15, sc.verdict());
        if (!RunReport.NOT_RUN.equals(sc.verdict())) {
            String took = "Steps passed: " + stepsPassed(sc) + "  ·  took " + duration(sc.durationMs());
            pdf.text(REGULAR, SMALL, GREY, LEFT + WIDTH - PdfCanvas.width(took, REGULAR, SMALL), top - 14, took);
        }
        pdf.down(20);
        pdf.line(Color.BLACK, 0.8f, LEFT, pdf.y(), LEFT + WIDTH, pdf.y());
        pdf.down(4);
        String about = lockTest() && StepPlan.HAPPY.equals(sc.name())
                ? "The account-lock test: " + TestCase.ACCOUNT_LOCK.description() + "."
                : SCENARIO_ABOUT.getOrDefault(sc.name(), "");
        pdf.paragraph(new Span((about + " Stages are named as in the Step Functions console.").strip(), ITALIC,
                SMALL, GREY), LEFT, WIDTH);
        pdf.down(4);
        if (RunReport.NOT_RUN.equals(sc.verdict())) {
            pdf.paragraph(new Span("Not run: the run ended before this scenario started.", REGULAR, BODY, GREY),
                    LEFT, WIDTH);
            return;
        }
        List<RunReport.Row> own = report.steps().stream().filter(r -> sc.name().equals(r.scenario())).toList();
        List<RunReport.Row> rows = withNotRun(sc.name(), own, n == 1);
        List<PdfCanvas.Row> table = new ArrayList<>();
        Set<String> shown = new HashSet<>();
        String group = null;
        for (int i = 0; i < rows.size(); i++) {
            RunReport.Row r = rows.get(i);
            String g = info(r).group();
            if (!g.equals(group)) {
                table.add(PdfCanvas.Row.heading(g));
                group = g;
            }
            if (NOT_RUN_STATUS.equals(r.status())) {
                List<String> labels = new ArrayList<>(List.of(info(r).label()));
                while (i + 1 < rows.size() && NOT_RUN_STATUS.equals(rows.get(i + 1).status())
                        && g.equals(info(rows.get(i + 1)).group())) {
                    labels.add(info(rows.get(++i)).label());
                }
                table.add(notRunRow(String.join(", ", labels), r.message()));
                continue;
            }
            table.add(stepRow(r, shown.add(r.id())));
        }
        table.add(PdfCanvas.Row.heading(CLEAN_UP));
        table.add(cleanupStepRow(sc.name()));
        pdf.table(STEP_COLUMNS, table, title + "  (continued)");
        if (StepPlan.HAPPY.equals(sc.name()) && !report.repayments().isEmpty()) {
            repayments();
        }
        cleanupSection(sc.name(), report.cleanup().stream().filter(r -> sc.name().equals(r.scenario())).toList());
    }

    /** A row status for a planned step the run never reached; never in report.json. */
    static final String NOT_RUN_STATUS = RunReport.NOT_RUN;
    static final String NOT_RUN_FAILED = "not run (earlier step failed)";
    static final String NOT_RUN_STOPPED = "not run (the run was stopped)";

    /**
     * {@code rows} with a {@link #NOT_RUN_STATUS} row for each planned step after the scenario's first failure that
     * has no row: once a step fails, the rest of the scenario passes through without calling LPG.
     */
    private List<RunReport.Row> withNotRun(String scenario, List<RunReport.Row> rows, boolean first) {
        Optional<RunReport.Row> failed = rows.stream().filter(r -> StepResult.FAILED.equals(r.status())).findFirst();
        List<String> plan = planned(scenario, first);
        if (failed.isEmpty()) {
            return rows;
        }
        int at = plan.indexOf(failed.get().name());
        if (at < 0) {
            // A failed start (nothing after Preflight ran), or a row the plan does not name (a stage box, or a stop
            // between steps): after the last planned step that has a row.
            boolean start = ScenarioStart.scenarioOf(failed.get().name()).isPresent();
            at = start ? plan.indexOf(StepPlan.PREFLIGHT) : rows.stream().mapToInt(r -> plan.indexOf(r.name())).max()
                    .orElse(-1);
            if (!start && at < 0) {
                // Nothing the plan names ran: where the run stopped is not known.
                return rows;
            }
        }
        Set<String> seen = new HashSet<>(rows.stream().map(RunReport.Row::name).toList());
        String reason = stopped(failed.get()) ? NOT_RUN_STOPPED : NOT_RUN_FAILED;
        List<RunReport.Row> out = new ArrayList<>(rows);
        for (String step : plan.subList(at + 1, plan.size())) {
            if (!step.startsWith("Wait") && !seen.contains(step)) {
                out.add(new RunReport.Row(step, NOT_RUN_STATUS, new RunReport.Detail(0, "", reason, "", ""),
                        scenario));
            }
        }
        return out;
    }

    /** The steps {@code scenario} plans, waits included, with Preflight first in the run's first scenario. */
    private List<String> planned(String scenario, boolean first) {
        List<String> steps = new ArrayList<>();
        if (first && !truthy("skipPreflight")) {
            steps.add(StepPlan.PREFLIGHT);
        }
        if (!StepPlan.ALL_SCENARIOS.contains(scenario)) {
            return steps;
        }
        List<String> plan = StepPlan.scenario(scenario, lockOn(), repaymentsOn());
        plan = plan.subList(1, plan.size());
        steps.addAll(lockTest() ? TestCase.ACCOUNT_LOCK.reachable(plan) : plan);
        if (truthy("skipReporting")) {
            steps.remove("ReportLoanData");
        }
        return steps;
    }

    private void badge(float x, float baseline, String verdict) throws IOException {
        Color colour = RunReport.NOT_RUN.equals(verdict) ? GREY : verdictColour(verdict);
        float w = PdfCanvas.width(verdict, BOLD, SMALL) + 12;
        pdf.fill(colour, x, baseline - 4, w, 15);
        pdf.text(BOLD, SMALL, Color.WHITE, x + 6, baseline, verdict);
    }

    /** A step's row; {@code newId}: its id is not on an earlier row, so it is shown. */
    private PdfCanvas.Row stepRow(RunReport.Row r, boolean newId) {
        boolean failed = StepResult.FAILED.equals(r.status());
        boolean skipped = StepResult.SKIPPED.equals(r.status());
        List<Span> detail = new ArrayList<>();
        if (!r.message().isEmpty()) {
            detail.add(new Span(compact(withoutProbe(r)), REGULAR, SMALL, Color.BLACK));
        }
        if (newId && !r.id().isEmpty() && !r.message().contains(r.id())) {
            detail.add(new Span(r.id(), REGULAR, SMALL, GREY));
        }
        if (failed && hasCards) {
            detail.add(new Span(SEE_ABOVE, BOLD, SMALL, Color.BLACK));
        }
        String label = stopped(r) ? "Execution stopped (" + info(r).label() + ")" : info(r).label();
        return PdfCanvas.Row.of(failed ? FAILED_FILL : skipped ? SKIPPED_FILL : null,
                new Cell(new Span(label, REGULAR, SMALL, Color.BLACK)),
                new Cell(List.of(new Span(statusWord(r.status()), BOLD, SMALL, statusColour(r.status()))),
                        failed ? Mark.CROSS : skipped ? Mark.NONE : Mark.TICK),
                new Cell(new Span(duration(r.durationMs()), REGULAR, SMALL, Color.BLACK)),
                new Cell(detail, Mark.NONE));
    }

    private static PdfCanvas.Row notRunRow(String labels, String reason) {
        return PdfCanvas.Row.of(SKIPPED_FILL, new Cell(new Span(labels, REGULAR, SMALL, GREY)),
                new Cell(new Span(NOT_RUN_STATUS, BOLD, SMALL, GREY)), new Cell(new Span("-", REGULAR, SMALL, GREY)),
                new Cell(new Span(reason, ITALIC, SMALL, GREY)));
    }

    /** The scenario's Clean up box as a steps row: its result, or that it did not run. */
    private PdfCanvas.Row cleanupStepRow(String scenario) {
        Optional<RunReport.Row> done = cleanupResult(scenario);
        if (done.isEmpty() && !Problems.leftOpen(report, scenario)) {
            return PdfCanvas.Row.of(SKIPPED_FILL, new Cell(new Span(STEPS.get(StepPlan.CLEANUP).label(), REGULAR,
                    SMALL, Color.BLACK)), new Cell(new Span("DID NOT RUN", BOLD, SMALL, GREY)),
                    new Cell(new Span("-", REGULAR, SMALL, GREY)), new Cell(new Span(NOTHING_CREATED, ITALIC, SMALL,
                    GREY)));
        }
        if (done.isEmpty()) {
            return PdfCanvas.Row.of(FAILED_FILL, new Cell(new Span(STEPS.get(StepPlan.CLEANUP).label(), REGULAR,
                    SMALL, Color.BLACK)), new Cell(new Span("DID NOT RUN", BOLD, SMALL, RED)),
                    new Cell(new Span("-", REGULAR, SMALL, GREY)), new Cell(List.of(new Span("Run ./uat.sh cleanup "
                    + runName() + " before you reuse this seller.", BOLD, SMALL, Color.BLACK)), Mark.NONE));
        }
        RunReport.Row r = done.get();
        boolean failed = StepResult.FAILED.equals(r.status());
        return PdfCanvas.Row.of(failed ? FAILED_FILL : null, new Cell(new Span(info(r).label(), REGULAR, SMALL,
                Color.BLACK)), new Cell(List.of(new Span(statusWord(r.status()), BOLD, SMALL,
                statusColour(r.status()))), failed ? Mark.CROSS : StepResult.SKIPPED.equals(r.status()) ? Mark.NONE
                : Mark.TICK), new Cell(new Span(duration(r.durationMs()), REGULAR, SMALL, Color.BLACK)),
                new Cell(new Span(compact(r.message()) + "  (each resource: see Clean up below)", REGULAR, SMALL,
                        Color.BLACK)));
    }

    static final String NOTHING_CREATED = "nothing was created, so nothing to close";

    /** A row's message; a Preflight error without the field names of its probe, which the partner never sent. */
    static String withoutProbe(RunReport.Row r) {
        return StepPlan.PREFLIGHT.equals(r.name()) ? r.message().replaceFirst(" illegalArguments=\\[[^]]*]", "")
                : r.message();
    }

    private static final String SEE_ABOVE = "See \"What to do next\" at the top.";

    /** A failure description in words, such as {@code LPG error 400: <message> (request id <id>)}. */
    static String compact(String message) {
        Optional<Problems.ErrorParts> parts = Problems.ErrorParts.parse(message);
        if (parts.isEmpty()) {
            return retried(message);
        }
        Problems.ErrorParts e = parts.get();
        String text = e.text();
        String lead = e.lead();
        String first = Problems.firstAnswer(text);
        if (Problems.definite(first)) {
            // An unknown-product or bad-token answer is shown as the first answer only, as the card says.
            text = first;
            lead = "";
        }
        return (lead.isEmpty() ? "" : lead + ": ") + e.label() + " " + e.status() + ": " + (!text.isEmpty() ? text
                : e.code().isEmpty() ? e.type() : e.code()) + (e.requestId().isEmpty() ? "" : " (request id "
                + e.requestId() + ")");
    }

    private static final Pattern RETRIED = Pattern.compile("(.*?) \\(retried: (.*?)(?:; (.*))?\\)(.*)", Pattern.DOTALL);
    private static final Pattern ERROR = Pattern.compile("(\\w+Exception)(?: status=(\\d+))?");

    /**
     * {@code message} with a retry note such as {@code (retried: <error>, then <error>; GET shows it done)} cut to
     * the errors' statuses: {@code (retried 2x after HTTP 500; GET shows it done)}.
     */
    static String retried(String message) {
        Matcher m = RETRIED.matcher(message);
        if (!m.matches()) {
            return message;
        }
        List<String> errors = new ArrayList<>();
        Matcher e = ERROR.matcher(m.group(2));
        while (e.find()) {
            errors.add(e.group(2) == null ? e.group(1) : "HTTP " + e.group(2));
        }
        return m.group(1) + " (retried " + errors.size() + "x after " + String.join(", ", errors.stream()
                .distinct().toList()) + (m.group(3) == null ? "" : "; " + m.group(3)) + ")" + m.group(4);
    }

    /** {@code 3433.3} as {@code 3433.30}; anything that is not a number as is. */
    static String money(String amount) {
        try {
            return new java.math.BigDecimal(amount).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
        } catch (NumberFormatException e) {
            return amount;
        }
    }

    private void repayments() throws IOException {
        subTitle("Repayment schedule (as read back from LPG)");
        String currency = report.meta().product().currency();
        List<PdfCanvas.Row> rows = new ArrayList<>();
        for (RunReport.Installment in : report.repayments()) {
            rows.add(PdfCanvas.Row.of(null, new Cell(new Span(Integer.toString(in.number()), REGULAR, SMALL,
                            Color.BLACK)),
                    new Cell(new Span(in.dueDate().isEmpty() ? "not recorded" : in.dueDate(), REGULAR, SMALL,
                            in.dueDate().isEmpty() ? GREY : Color.BLACK)),
                    new Cell(new Span(money(in.due()) + " " + currency, REGULAR, SMALL, Color.BLACK)),
                    new Cell(new Span(money(in.paid()) + " " + currency, REGULAR, SMALL, Color.BLACK)),
                    new Cell(new Span(in.status(), BOLD, SMALL, "PAID".equals(in.status()) ? GREEN : Color.BLACK))));
        }
        pdf.table(List.of(new Column("Installment", 70), new Column("Due date", 100), new Column("Due", 115),
                new Column("Paid", 115), new Column("Status", 115)), rows);
    }

    // ---- 5. Cleanup ----

    /** One resource's cleanup actions and its check. */
    static final class Resource {
        final String name;
        final List<RunReport.Row> actions = new ArrayList<>();
        RunReport.Row verify;

        Resource(String name) {
            this.name = name;
        }

        boolean failed() {
            return actions.stream().anyMatch(r -> StepResult.FAILED.equals(r.status()))
                    || verify != null && StepResult.FAILED.equals(verify.status());
        }

        /** Whether it may still be open: its check failed, or it had no check and an action failed. */
        boolean open() {
            return verify != null ? StepResult.FAILED.equals(verify.status()) : failed();
        }

        String id() {
            return verify != null ? verify.id() : actions.get(0).id();
        }

        /** The state its check read, else the state its last action reached, else "unknown". */
        String state() {
            Matcher read = verify == null ? null : READING.matcher(verify.message());
            if (read != null && read.matches()) {
                return read.group(1);
            }
            RunReport.Row last = actions.isEmpty() ? null : actions.get(actions.size() - 1);
            Matcher moved = last == null ? null : MOVED.matcher(last.message());
            return moved != null && moved.find() ? moved.group(1) + " by its " + Action.of(last.name()).orElseThrow()
                    .verb() + ", not verified" : "unknown, it could not be read";
        }

        private static final Pattern MOVED = Pattern.compile("^\\w+ -> (\\w+)");
    }

    /** A check's reading as Cleanup writes it, {@code loan=CLOSED} or {@code loan=ACTIVE still open}; group 1 the state. */
    static final Pattern READING = Pattern.compile("[A-Za-z]+=([A-Za-z_]+)(?: still open.*)?");

    /** A cleanup action row's verb and resource, such as close and Loan for {@code Cleanup.closeLoan}. */
    record Action(String verb, String noun) {
        private static final Pattern NAME = Pattern.compile("Cleanup\\.([a-z]+)([A-Z][A-Za-z]*)?");

        /** The action a row names; empty for the cleanup's own row and its "nothing to verify" row. */
        static Optional<Action> of(String row) {
            Matcher m = NAME.matcher(row);
            if (!m.matches() || "verify".equals(m.group(1)) && m.group(2) == null) {
                return Optional.empty();
            }
            if (m.group(2) == null) {
                return Optional.of(new Action("check", capitalise(m.group(1))));
            }
            return Optional.of(new Action(m.group(1), "Account".equals(m.group(2)) ? "AccountLock" : m.group(2)));
        }
    }

    /** {@code rows}' resources in first-seen order. */
    static Map<String, Resource> resources(List<RunReport.Row> rows) {
        Map<String, Resource> resources = new LinkedHashMap<>();
        for (RunReport.Row r : rows) {
            Optional<Action> action = Action.of(r.name());
            if (action.isPresent()) {
                Resource res = resources.computeIfAbsent(action.get().noun(), Resource::new);
                if ("verify".equals(action.get().verb())) {
                    res.verify = r;
                } else {
                    res.actions.add(r);
                }
            }
        }
        return resources;
    }

    private void cleanupSection(String scenario, List<RunReport.Row> rows) throws IOException {
        Optional<RunReport.Row> done = cleanupResult(scenario);
        String title = scenario.isEmpty() ? CLEAN_UP : scenarioTitle(scenario) + ": clean up";
        String result = done.map(d -> (StepResult.FAILED.equals(d.status()) ? "FAILED: " : "") + d.message()
                + "  ·  took " + duration(d.durationMs())).orElse("did not run");
        subTitle(title + "  -  " + result);
        Map<String, Resource> resources = resources(rows);
        if (resources.isEmpty()) {
            boolean failed = done.filter(d -> StepResult.FAILED.equals(d.status())).isPresent();
            pdf.paragraph(new Span(failed ? "Cleanup failed before it acted on anything: see \"What to do next\"."
                    : done.isPresent() ? "Nothing to clean up: the scenario created nothing that stays open."
                    : !Problems.leftOpen(report, scenario) ? "Cleanup did not run: " + NOTHING_CREATED + "."
                    : "Cleanup did not run, so what this scenario created may still be open: run ./uat.sh cleanup "
                            + runName() + ".", REGULAR, BODY, done.isPresent() && !failed || done.isEmpty()
                    && !Problems.leftOpen(report, scenario) ? GREY : RED), LEFT, WIDTH);
            return;
        }
        List<PdfCanvas.Row> table = new ArrayList<>();
        List<String> open = new ArrayList<>();
        for (Resource res : resources.values()) {
            table.add(resourceRow(res));
            if (res.open()) {
                open.add(resourceText(res));
            }
        }
        pdf.table(List.of(new Column("Resource", 160), new Column("Action", 95), new Column("Before -> after", 145),
                new Column("Verified", WIDTH - 400)), table);
        if (!open.isEmpty()) {
            pdf.down(4);
            pdf.paragraph(new Span("Left open or not verified: " + String.join("; ", open) + ". Run ./uat.sh cleanup "
                    + runName() + " before you reuse this seller.", BOLD, BODY, RED), LEFT, WIDTH);
        }
    }

    private PdfCanvas.Row resourceRow(Resource res) {
        List<Span> action = new ArrayList<>();
        List<Span> change = new ArrayList<>();
        for (RunReport.Row a : res.actions) {
            String verb = capitalise(Action.of(a.name()).orElseThrow().verb());
            boolean skipped = StepResult.SKIPPED.equals(a.status());
            boolean failed = StepResult.FAILED.equals(a.status());
            action.add(new Span(verb + (skipped ? " (skipped)" : failed ? " (FAILED)" : ""), failed ? BOLD : REGULAR,
                    SMALL, failed ? RED : skipped ? GREY : Color.BLACK));
            change.add(new Span(compact(a.message()), REGULAR, SMALL, skipped ? GREY : Color.BLACK));
        }
        if (action.isEmpty()) {
            action.add(new Span("none needed", REGULAR, SMALL, GREY));
        }
        Cell checked;
        if (res.verify == null) {
            checked = new Cell(new Span("not checked", REGULAR, SMALL, GREY));
        } else {
            boolean ok = StepResult.SUCCEEDED.equals(res.verify.status());
            String msg = res.verify.message();
            String state = msg.matches("[A-Za-z]+=.*") ? msg.substring(msg.indexOf('=') + 1) : compact(msg);
            checked = new Cell(List.of(new Span(state, BOLD, SMALL, ok ? GREEN : RED)), ok ? Mark.TICK : Mark.CROSS);
        }
        boolean noLockId = noLockId(res);
        List<Span> name = new ArrayList<>(List.of(new Span(noLockId ? "Account lock (no lock id known)"
                : resourceLabel(res.name), BOLD, SMALL, Color.BLACK)));
        if (!res.id().isEmpty()) {
            name.add(new Span((noLockId ? "of application " : "") + res.id(), REGULAR, SMALL, GREY));
        }
        return PdfCanvas.Row.of(res.failed() ? FAILED_FILL : null, new Cell(name, Mark.NONE),
                new Cell(action, Mark.NONE), new Cell(change.isEmpty() ? List.of(new Span("-", REGULAR, SMALL, GREY))
                        : change, Mark.NONE), checked);
    }

    /**
     * A resource as a list names it, {@code Loan <id> (<state>)}. A lock no id names is cleaned up by its application,
     * whose id the row carries: it is said so, not called the lock's.
     */
    static String resourceText(Resource res) {
        String id = res.id();
        if (noLockId(res)) {
            return "Account lock (no lock id known) of application " + id + " (" + res.state() + ")";
        }
        return resourceLabel(res.name) + (id.isEmpty() ? "" : " " + id) + " (" + res.state() + ")";
    }

    /** A lock row that carries its application's id, as cleanup gives it when no lock id names the lock. */
    private static boolean noLockId(Resource res) {
        return "AccountLock".equals(res.name) && res.id().contains(".lending.application.");
    }

    static String resourceLabel(String noun) {
        return switch (noun) {
            case "CreditApproval" -> "Credit approval";
            case "AccountLock" -> "Account lock";
            default -> noun;
        };
    }

    // ---- 6. Proves / does not prove ----

    private record Item(Mark mark, Color colour, String text) {
    }

    /** A titled list of items drawn as one column. */
    private record ItemColumn(String title, Color colour, List<Item> items) {
    }

    private void proves() throws IOException {
        List<Item> shown = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        List<String> notReached = new ArrayList<>();
        for (RunReport.Check c : report.coverage()) {
            String text = SHORT_CHECKS.getOrDefault(c.name(), c.name());
            if (RunReport.COVERED.equals(c.covered())) {
                shown.add(new Item(Mark.TICK, GREEN, text));
            } else if (RunReport.DONE_BY_LPG.equals(c.covered())) {
                shown.add(new Item(Mark.BULLET, GREY, text
                        + ": LPG confirmed the application on approval, so the run's confirm (or lock-and-confirm)"
                        + " call was not made"));
            } else if (RunReport.FAILED.equals(c.covered())) {
                failed.add(text);
            } else {
                notReached.add(text);
            }
        }
        boolean signed = report.steps().stream().anyMatch(r -> "CreateOffer".equals(r.name())
                && StepResult.SUCCEEDED.equals(r.status()));
        if (signed) {
            shown.add(Math.min(1, shown.size()), new Item(Mark.TICK, GREEN, "Request signing with your keys"
                    + " (LPG accepted the first create)"));
        }
        if (shown.isEmpty()) {
            shown.add(new Item(Mark.BULLET, GREY, "Nothing yet: no check passed before the run stopped"));
        }
        failed.forEach(f -> shown.add(new Item(Mark.CROSS, RED, "Failed in this run: " + f)));
        if (!notReached.isEmpty()) {
            shown.add(new Item(Mark.BULLET, GREY, "Not in this run: " + String.join("; ", notReached)));
        }
        ItemColumn checks = new ItemColumn("This run proves, on the " + endpointWords(report.meta().product()) + ":",
                GREEN, shown);
        Span scope = new Span(RunReport.SCOPE + " The full onboarding check list is in Appendix B.", ITALIC, SMALL,
                GREY);
        float w = WIDTH - 2 * CARD_PAD;
        float h = CARD_PAD + columnHeight(checks, w) + 4 + PdfCanvas.height(List.of(scope), w) + CARD_PAD;
        pdf.down(12);
        pdf.need(19 + h);
        sectionTitle("What this run proves");
        float top = pdf.y();
        pdf.fill(BOX_FILL, LEFT, top - h, WIDTH, h);
        float used = drawColumn(checks, LEFT + CARD_PAD, top - CARD_PAD, w);
        pdf.spans(List.of(scope), LEFT + CARD_PAD, top - CARD_PAD - used - 4, w);
        pdf.down(h);
    }

    /** The test endpoint in words, such as {@code test endpoint (NA_TEST)}. */
    static String endpointWords(ReportMeta.Product p) {
        return "test endpoint (" + p.endpoint() + ")";
    }

    private static Span titleSpan(ItemColumn column) {
        return new Span(column.title(), BOLD, BODY, column.colour());
    }

    private static float columnHeight(ItemColumn column, float w) throws IOException {
        float h = PdfCanvas.height(List.of(titleSpan(column)), w) + 3;
        for (Item item : column.items()) {
            h += PdfCanvas.height(List.of(itemSpan(item)), w - 12) + 2;
        }
        return h;
    }

    /** Draws {@code column} from {@code top}; returns its height. */
    private float drawColumn(ItemColumn column, float x, float top, float w) throws IOException {
        float at = top - pdf.spans(List.of(titleSpan(column)), x, top, w) - 3;
        for (Item item : column.items()) {
            pdf.mark(item.mark(), item.colour(), x, at - SMALL, SMALL * 0.9f);
            at -= pdf.spans(List.of(itemSpan(item)), x + 12, at, w - 12) + 2;
        }
        return top - at;
    }

    private static Span itemSpan(Item item) {
        return new Span(item.text(), REGULAR, SMALL, item.colour() == GREEN ? Color.BLACK : item.colour());
    }

    // ---- 7. Appendix ----

    private void appendix() throws IOException {
        pdf.down(14);
        pdf.need(100);
        sectionTitle("Appendix A: run details");
        ReportMeta.Execution e = report.meta().execution();
        ReportMeta.Product p = report.meta().product();
        ReportMeta.Build b = report.meta().build();
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"Run name", e.runName()});
        rows.add(new String[] {"Test", e.test()});
        rows.add(new String[] {"Execution ARN", e.arn()});
        rows.add(new String[] {"AWS account, region", e.account().isEmpty() ? "" : e.account() + ", " + e.region()});
        rows.add(new String[] {"Started", e.start() == null ? "" : DATE_TIME.format(e.start())});
        rows.add(new String[] {"Finished", e.end() == null ? "" : DATE_TIME.format(e.end())});
        rows.add(new String[] {"Took", duration(report.elapsed().toMillis())});
        rows.add(new String[] {"Inputs", e.input().isEmpty() ? "" : String.join("\n", RunReport.shownInput(e.input())
                .entrySet().stream().map(en -> en.getKey() + " = " + en.getValue()).toList())});
        rows.add(new String[] {"Endpoint", p.endpoint() + (p.endpointHost().isEmpty() ? "" : " (" + p.endpointHost()
                + ")")});
        rows.add(new String[] {"Partner, product", p.partnerCode() + ", " + p.productCode() + ", " + p.marketplace()
                + ", " + p.currency()});
        rows.add(new String[] {"Runner version", b.runnerVersion()});
        rows.add(new String[] {"LPG SDK version", b.sdkVersion()});
        rows.add(new String[] {"Deployed jar", b.codeKey()});
        rows.add(new String[] {"Report format", "report.json schemaVersion " + RunReport.SCHEMA_VERSION});
        List<PdfCanvas.Row> table = new ArrayList<>();
        for (String[] r : rows) {
            String v = Objects.requireNonNullElse(r[1], "");
            List<Span> value = v.isEmpty() ? List.of(new Span("not recorded", ITALIC, SMALL, GREY))
                    : v.lines().map(l -> new Span(l, REGULAR, SMALL, Color.BLACK)).toList();
            table.add(PdfCanvas.Row.of(null, new Cell(new Span(r[0], BOLD, SMALL, GREY)), new Cell(value, Mark.NONE)));
        }
        pdf.table(List.of(new Column("Field", 130), new Column("Value", WIDTH - 130)), table);
        pdf.down(6);
        pdf.paragraph(new Span("The report holds ids, statuses and LPG's error messages only: no credentials, keys,"
                + " merchant tokens or request payloads. report.json next to this file has the same content for"
                + " machines.", ITALIC, SMALL, GREY), LEFT, WIDTH);
        if (!cleanupOnly() && report.idRun().isEmpty()) {
            checkList();
        }
    }

    private void checkList() throws IOException {
        pdf.down(14);
        sectionTitle("Appendix B: onboarding check list");
        List<PdfCanvas.Row> rows = new ArrayList<>();
        for (RunReport.Check c : report.coverage()) {
            boolean covered = RunReport.COVERED.equals(c.covered());
            boolean failed = RunReport.FAILED.equals(c.covered());
            rows.add(PdfCanvas.Row.of(failed ? FAILED_FILL : null, new Cell(new Span(c.name(), REGULAR, SMALL,
                    Color.BLACK)), new Cell(List.of(new Span(c.covered(), BOLD, SMALL, covered ? GREEN : failed ? RED
                    : GREY)), covered ? Mark.TICK : failed ? Mark.CROSS : Mark.NONE)));
        }
        pdf.table(List.of(new Column("Check", 300), new Column("This run", WIDTH - 300)), rows);
    }

    // ---- 8. Footer and helpers ----

    private void footer(PdfCanvas c, int page, int pages) throws IOException {
        float base = 30;
        c.line(PdfCanvas.RULE, 0.5f, LEFT, base + 14, LEFT + WIDTH, base + 14);
        String page1 = "Page " + page + " of " + pages;
        String env = "Test environment only, not production  ·  ";
        float x = LEFT + WIDTH - PdfCanvas.width(page1, REGULAR, SMALL);
        String verdict = "  ·  " + report.verdict();
        String run = PdfCanvas.fit(Objects.requireNonNullElse(report.meta().execution().runName(), ""), REGULAR,
                SMALL, x - PdfCanvas.width(env, BOLD, SMALL) - LEFT - PdfCanvas.width(verdict, REGULAR, SMALL) - 12);
        c.text(REGULAR, SMALL, GREY, LEFT, base, run + verdict);
        c.text(REGULAR, SMALL, GREY, x, base, page1);
        c.text(BOLD, SMALL, GREY, x - PdfCanvas.width(env, BOLD, SMALL), base, env);
    }

    private void sectionTitle(String title) throws IOException {
        pdf.need(50);
        pdf.text(BOLD, 13, Color.BLACK, LEFT, pdf.y() - 13, title);
        pdf.down(19);
    }

    private void subTitle(String title) throws IOException {
        pdf.down(8);
        pdf.need(45);
        pdf.paragraph(new Span(title, BOLD, BODY, Color.BLACK), LEFT, WIDTH);
        pdf.down(2);
    }

    private static Info info(RunReport.Row r) {
        Info known = STEPS.get(r.name());
        if (known != null) {
            return known;
        }
        return ScenarioStart.scenarioOf(r.name()).isPresent() ? new Info("Start scenario", "Scenario start")
                : new Info(r.name(), "Other");
    }

    static String label(RunReport.Row r) {
        return Action.of(r.name()).map(a -> capitalise(a.verb()) + " " + resourceLabel(a.noun())
                .toLowerCase(Locale.ROOT)).orElse(info(r).label());
    }

    /** Whether the report is of the account-lock test, whose happy scenario ends once the lock is confirmed. */
    private boolean lockTest() {
        return TestCase.ACCOUNT_LOCK.testName().equals(testName());
    }

    /** How a headline names scenario {@code scenario}: the account-lock test's happy one is that test. */
    private String scenarioWords(String scenario) {
        return lockTest() && StepPlan.HAPPY.equals(scenario) ? TestCase.ACCOUNT_LOCK.testName() + " test"
                : scenarioLabel(scenario).toLowerCase(Locale.ROOT) + " scenario";
    }

    private String testName() {
        return Objects.requireNonNullElse(report.meta().execution().test(), "");
    }

    private String runName() {
        return Objects.requireNonNullElse(report.meta().execution().runName(), ErrorHints.RUN);
    }

    /** Scenario {@code name}'s label in this report: the account-lock test's happy scenario is its account lock. */
    private String scenarioTitle(String name) {
        return lockTest() && StepPlan.HAPPY.equals(name) ? "Account lock" : scenarioLabel(name);
    }

    static String scenarioLabel(String name) {
        return SCENARIO_LABELS.getOrDefault(name, name.isEmpty() ? "cleanup" : name);
    }

    private static String capitalise(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static String statusWord(String status) {
        return StepResult.SUCCEEDED.equals(status) ? "PASSED" : status;
    }

    /** {@code 0.4 s}, {@code 12.0 s}, {@code 1 min 16 s}. */
    static String duration(long ms) {
        if (ms < 60_000) {
            return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        }
        Duration d = Duration.ofMillis(ms);
        return d.toMinutes() + " min " + d.toSecondsPart() + " s";
    }

    static Color verdictColour(String verdict) {
        return RunReport.PASSED.equals(verdict) || RunReport.CLEAN.equals(verdict) ? GREEN : RED;
    }

    static Color statusColour(String status) {
        return StepResult.FAILED.equals(status) ? RED : StepResult.SUCCEEDED.equals(status) ? GREEN : GREY;
    }

}
