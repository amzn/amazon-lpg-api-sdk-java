/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import com.amazon.lending.config.LPGEndpoint;
import com.amazon.lending.config.SdkVersion;
import com.amazon.lending.uat.config.RunParameters;
import com.amazon.lending.uat.config.SdkClients;
import com.amazon.lending.uat.config.StackSettings;
import com.amazon.lending.uat.report.PdfReport;
import com.amazon.lending.uat.report.IdRun;
import com.amazon.lending.uat.report.FailureCategory;
import com.amazon.lending.uat.report.ReportMeta;
import com.amazon.lending.uat.report.RunReport;
import com.amazon.lending.uat.steps.ChosenTerms;
import com.amazon.lending.uat.steps.CreateOffer;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.RunState;
import com.amazon.lending.uat.steps.StartFromId;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.StepResult;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.cloudformation.model.CloudFormationException;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionAlreadyExistsException;
import software.amazon.awssdk.services.sfn.model.ExecutionDoesNotExistException;
import software.amazon.awssdk.services.sfn.model.ExecutionListItem;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.HistoryEventType;
import software.amazon.awssdk.services.sfn.model.ListExecutionsRequest;
import software.amazon.awssdk.services.sfn.model.ListExecutionsResponse;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The partner commands behind {@code uat.sh}. */
public final class Uat {
    static final String USAGE = "Usage: Uat check <uat.config> [--skip-secret]"
            + " | sfn-run <uat.config> [test] [key=value ...]"
            + " | sfn-cleanup <uat.config> <executionName|executionArn|LPG id|seller N> [--yes]"
            + " | sfn-sellers <uat.config> [--unassigned] | sfn-seller <uat.config> <N>"
            + " | sfn-report <uat.config> <executionName|executionArn>"
            + " | secret-prompt <uat.config> | secret-merge <uat.config> | deploy-parameters <uat.config>"
            + " | secret-file <uat.config> | help-run";
    static final Set<String> COMMANDS = Set.of("check", "sfn-run", "sfn-cleanup", "sfn-report", "secret-prompt",
            "secret-merge", "deploy-parameters", "secret-file", "sfn-sellers", "sfn-seller");
    /** The words {@code run} takes for its help. */
    private static final List<String> HELP = List.of("help", "-h", "--help");
    static final Duration WAIT = Duration.ofMinutes(40);
    /** The error codes AWS answers a request with when its credentials are invalid or expired. */
    static final Set<String> CREDENTIAL_ERRORS = Set.of("InvalidClientTokenId", "ExpiredToken", "ExpiredTokenException",
            "UnrecognizedClientException", "InvalidSignatureException", "SignatureDoesNotMatch");
    /** The error codes AWS answers a request with when the caller lacks a permission. */
    static final Set<String> PERMISSION_ERRORS = Set.of("AccessDenied", "AccessDeniedException");
    /** What a cleanup execution takes from the run's state: its runId, its ids and a lock it asked for. */
    static final List<String> CLEANUP_INPUT = List.of("runId", Domain.OFFER_ID, Domain.APPLICATION_ID,
            Domain.ACCOUNT_LOCK_ID, Domain.CREDIT_APPROVAL_ID, Domain.LOAN_ID, "repaymentScheduleId",
            "accountLockRequired");
    /** A run from an id's own input keys, beside merchantIndex and scenario. */
    static final List<String> ID_RUN_INPUT = List.of("id", "repayments", "planOnly", "expectStage");
    /** The input keys the runner reads, and so the ones a report shows. */
    static final Set<String> REPORTED_INPUT = Stream.of(RunParameters.OPTIONS, CLEANUP_INPUT, ID_RUN_INPUT,
            List.of(RunParameters.UAT_CONFIG)).flatMap(List::stream).collect(Collectors.toUnmodifiableSet());
    /** This runner's version; keep it equal to the one in {@code pom.xml}. */
    static final String VERSION = "1.0.0";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final DateTimeFormatter NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    /** The standard streams the commands use. */
    record Io(InputStream in, PrintStream out, PrintStream err) {
    }

    private final Io io;
    private final PrintStream out;
    private final Supplier<AwsClients> aws;
    private final Clock clock;
    private final ExecutionWatcher.Sleeper sleeper;
    private final Path reportsDir;
    private AwsClients clients;
    /** The hook that says, on Ctrl-C during a wait, that the run goes on; registered for the wait only. */
    Thread waitingHook;
    /** Where that hook is registered: the JVM's shutdown hooks (a test replaces them). */
    Hooks hooks = Hooks.RUNTIME;

    /** Registers and removes a JVM shutdown hook. */
    interface Hooks {
        Hooks RUNTIME = new Hooks() {
            @Override
            public void add(Thread hook) {
                Runtime.getRuntime().addShutdownHook(hook);
            }

            @Override
            public void remove(Thread hook) {
                Runtime.getRuntime().removeShutdownHook(hook);
            }
        };

        void add(Thread hook);

        /** Removes {@code hook}; throws IllegalStateException once the JVM has begun to shut down. */
        void remove(Thread hook);
    }

    Uat(Io io, Supplier<AwsClients> aws, Clock clock, ExecutionWatcher.Sleeper sleeper, Path reportsDir) {
        this.io = io;
        this.out = io.out();
        this.aws = aws;
        this.clock = clock;
        this.sleeper = sleeper;
        this.reportsDir = reportsDir;
    }

    int run(String[] args) throws InterruptedException {
        // Help needs no uat.config: help-run, and sfn-run <config> help.
        if (args.length == 1 && "help-run".equals(args[0])
                || args.length == 3 && "sfn-run".equals(args[0]) && HELP.contains(args[2])) {
            return helpRun();
        }
        if (args.length < 2 || !COMMANDS.contains(args[0])) {
            return usage();
        }
        List<String> rest = new ArrayList<>(Arrays.asList(args).subList(2, args.length));
        try {
            UatConfig config = UatConfig.load(Path.of(args[1]));
            return switch (args[0]) {
                case "check" -> rest.isEmpty() || rest.equals(List.of(SKIP_SECRET))
                        ? check(config, !rest.isEmpty()) : usage();
                case "sfn-run" -> sfnRun(config, rest);
                case "sfn-report" -> rest.size() == 1 ? sfnReport(config, rest.get(0)) : usage();
                case "secret-prompt" -> rest.isEmpty() ? secretPrompt(config, SecretPrompt.lines(
                        new BufferedReader(new InputStreamReader(io.in(), StandardCharsets.UTF_8)), io.err()))
                        : usage();
                case "secret-merge" -> rest.isEmpty() ? secretMerge(config) : usage();
                case "deploy-parameters" -> rest.isEmpty() ? deployParameters(config) : usage();
                case "secret-file" -> rest.isEmpty() ? printSecretFile(config) : usage();
                case "sfn-sellers" -> rest.isEmpty() || List.of("--unassigned").equals(rest)
                        ? sfnSellers(config, !rest.isEmpty()) : partnerUsage("./uat.sh sellers [--unassigned]");
                case "sfn-seller" -> rest.size() == 1 && rest.get(0).matches("\\d{1,3}")
                        ? sfnSeller(config, Integer.parseInt(rest.get(0))) : partnerUsage("./uat.sh seller <N>");
                default -> cleanupCommand(config, rest);
            };
        } catch (UncheckedIOException e) {
            io.err().println("Cannot read the terminal: " + e.getCause().getClass().getSimpleName());
            return 2;
        } catch (NoSuchFileException e) {
            io.err().println("No such file: " + e.getFile());
            return 2;
        } catch (FileSystemException e) {
            io.err().println("Cannot read " + e.getFile() + ": " + e.getClass().getSimpleName());
            return 2;
        } catch (IOException e) {
            io.err().println("Cannot read file: " + e.getClass().getSimpleName());
            return 2;
        } catch (IllegalArgumentException e) {
            io.err().println(e.getMessage());
            return 2;
        } catch (SdkException e) {
            io.err().println("AWS call failed: " + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + advice(e).map(a -> "\n  " + a).orElse(""));
            return 2;
        } catch (RuntimeException e) {
            io.err().println("Internal error: " + e.getClass().getSimpleName() + " (a bug in the tool; please report"
                    + " it)");
            return 2;
        }
    }

    static boolean readableByOthers(Path file) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return false;
        }
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
        return permissions.contains(PosixFilePermission.GROUP_READ)
                || permissions.contains(PosixFilePermission.OTHERS_READ);
    }

    /** Prints the secret typed in on {@code terminal}, its merchant tokens included. */
    int secretPrompt(UatConfig config, SecretPrompt.Terminal terminal) {
        return printSecret(SecretPrompt.withMerchantTokens(SecretPrompt.read(terminal), config, terminal));
    }

    /** Like {@link #secretPrompt}, for a secret JSON read from stdin. */
    int secretMerge(UatConfig config) throws IOException {
        String json = new String(io.in().readAllBytes(), StandardCharsets.UTF_8);
        return printSecret(SecretPrompt.withMerchantTokens(json, config, null));
    }

    /** Prints the stack's parameters, one {@code Key=value} line each, for uat.sh's deploy. */
    int deployParameters(UatConfig config) {
        config.deployParameters().forEach(out::println);
        return 0;
    }

    private int printSecret(String json) {
        out.print(json);
        out.flush();
        return 0;
    }

    /** The usage a partner typed the command as: ./uat.sh's, not this CLI's. */
    private int partnerUsage(String usage) {
        io.err().println("Usage: " + usage);
        return 2;
    }

    private int usage() {
        io.err().println(USAGE);
        return 2;
    }

    /** {@code check}'s option for {@code SKIP_SECRET=1 ./uat.sh deploy}: no secret file is needed. */
    static final String SKIP_SECRET = "--skip-secret";

    /** What {@code check --skip-secret} says when there is no secret file: it cannot see the stack's secret. */
    static final String SECRET_NOT_CHECKED = "! SKIP_SECRET=1: no secret file, so none is checked; the stack's secret"
            + " is left as it is (load it with ./uat.sh secret --prompt or --from-arn <arn>)";

    /** How a missing secret file's refusal says to work without one. */
    static final String WITHOUT_A_FILE = "; or, to keep the keys only in Secrets Manager, run SKIP_SECRET=1 ./uat.sh"
            + " deploy (and check)";

    /**
     * Prints the settings and checks the secret file's shape (every field, the keys' PEM form, key ids, 1-5 merchant
     * tokens), naming problems but never values; refuses a missing secret file, unless {@code skipSecret} (a deploy
     * that leaves the stack's secret alone), which then says so. A secret file that exists is checked either way:
     * run and sellers read its tokens (the merchantIndex check, token hiding), so a stale one would mislead them.
     */
    int check(UatConfig config, boolean skipSecret) throws IOException {
        config.checkRunSettings();
        out.println("Config:");
        config.describe().forEach(out::println);
        Path file = config.secretFile();
        if (!Files.exists(file) && skipSecret) {
            out.println(SECRET_NOT_CHECKED);
            return 0;
        }
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("No secret file at " + file + ": secretFile is required; create it"
                    + " from secret.json.example (see docs/secret-file.md)" + WITHOUT_A_FILE);
        }
        if (readableByOthers(file)) {
            out.println("! Other users can read " + file.getFileName() + ": chmod 600 it");
        }
        try {
            SecretPrompt.withMerchantTokens(Files.readString(file), config, null);
        } catch (IllegalArgumentException e) {
            // The message names fields, never values; with SKIP_SECRET=1 the file is the partner's to fix or delete.
            throw skipSecret ? new IllegalArgumentException(e.getMessage() + " (with SKIP_SECRET=1, fix or delete "
                    + file.getFileName() + ": a secret file that exists is still checked, since run reads its tokens)",
                    e) : e;
        }
        out.println("✔ Secret file " + file.getFileName() + " is valid (values not shown)");
        return 0;
    }

    /** Prints the secret file uat.config names, resolved as check reads it, for uat.sh. */
    private int printSecretFile(UatConfig config) {
        out.println(config.secretFile());
        return 0;
    }

    /** The first field of a parsed secret whose value (or a token) is still secret.json.example's {@code <...>} text. */
    static Optional<String> placeholder(JsonNode root) {
        List<String> found = new ArrayList<>();
        root.fields().forEachRemaining(f -> {
            boolean example = f.getValue().isArray() ? f.getValue().valueStream().anyMatch(Uat::example)
                    : example(f.getValue());
            if (example) {
                found.add(f.getKey());
            }
        });
        return found.stream().findFirst();
    }

    private static boolean example(JsonNode value) {
        return value.isTextual() && value.asText().strip().matches("<[^<>]*>");
    }

    /** Prints the tests {@code run} takes and the run options. */
    int helpRun() {
        out.println("Usage: ./uat.sh run [test] [key=value ...]");
        out.println();
        out.println("Tests (each runs on a state machine, ConnectionTest-<stack>-<Machine>):");
        for (TestCase test : TestCase.values()) {
            out.println(String.format("  %-18s %-12s %s", test.testName(), test.machine(), test.description()));
        }
        out.println("  Without a test: happy, or the test the scenario option names (reject, abandon, all).");
        out.println();
        out.println("Run options (key=value): " + String.join(", ", RunParameters.OPTIONS));
        out.println("  e.g. ./uat.sh run account-lock merchantIndex=0, ./uat.sh run happy failAfterStep=CreateLoan");
        out.println("  uat.config may set " + String.join(", ", RunParameters.SETTINGS) + " for every run; a run"
                + " option wins.");
        out.println();
        out.println("From an LPG id, one stage, no cleanup: ./uat.sh run [reject|abandon|repayments] <LPG id>"
                + " [merchantIndex=N] [key=value ...] [--yes] (the run settings only)");
        out.println("  The stage that goes on from the id runs (shown first, then asked); ./uat.sh run offer"
                + " [merchantIndex=N] makes a new offer.");
        return 0;
    }

    int sfnRun(UatConfig config, List<String> args) throws InterruptedException {
        if (IdRunRequest.asked(args)) {
            return sfnRunFromId(config, IdRunRequest.parse(args, config.knownTokens()).withSettings(
                    config.runSettings()));
        }
        List<String> options = new ArrayList<>(args);
        TestCase test = null;
        if (!options.isEmpty() && !options.get(0).contains("=")) {
            String word = options.remove(0);
            // Shown back only when it looks like a test name and is not one of the merchant tokens; with no tokens
            // known here (no secret file), any word may be one, so none is shown.
            boolean token = config.knownTokens().isEmpty() || config.knownTokens().contains(word);
            String shown = token ? "(not shown)" : RunParameters.shown(word, "[a-z-]");
            test = TestCase.named(word).orElseThrow(() -> new IllegalArgumentException("Unknown test: " + shown
                    + " (tests: " + String.join(", ", TestCase.names()) + "; run options are key=value; see"
                    + " ./uat.sh help run)"));
        }
        if (options.stream().anyMatch(word -> TestCase.named(word).isPresent())) {
            throw new IllegalArgumentException("Give one test, before the run options: ./uat.sh run [test]"
                    + " [key=value ...]");
        }
        Map<String, Object> given = RunInput.parse(options);
        Map<String, Object> input = RunParameters.withUatConfig(test == null ? given : test.input(given),
                config.runSettings());
        RunParameters run = RunParameters.from(input); // before any AWS call
        if (test == null) {
            test = TestCase.forScenario(run.scope().scenario());
        }
        // Only the CLI's starts are checked so: a console start of the AccountLock machine is checked by its Lambda
        // against the happy plan alone, so a hook on a step after the lock is accepted there and never fires.
        Optional<String> refused = run.refusedBy(test.testName(), test.reachable(run.plan()));
        if (refused.isPresent()) {
            throw new IllegalArgumentException(refused.get());
        }
        checkMerchantIndex(config, run.merchantIndex());
        Deployed stack = deployed(config);
        refuseSecondRunOnSeller(stack, run.merchantIndex());
        out.println("▸ Running the LPG UAT on " + stack.setting("Endpoint") + " (" + stack.setting("PartnerCode")
                + ", " + stack.setting("ProductCode") + ") input=" + json(input));
        // Named after its test: names are unique per machine, and no two tests' names can match.
        return startAndWatch(config, stack, stack.machine(test.machine()), test.testName(), input, false);
    }

    /** Refuses a merchantIndex past the tokens known here, naming where they were counted; none known: the run checks. */
    private static void checkMerchantIndex(UatConfig config, int merchantIndex) {
        int tokens = config.knownTokens().size();
        if (tokens > 0 && merchantIndex >= tokens) {
            throw new IllegalArgumentException("merchantIndex=" + merchantIndex + ", but "
                    + config.secretFile().getFileName() + " has "
                    + tokens + " merchant token" + (tokens == 1 ? ": use 0" : "s: use 0 to " + (tokens - 1))
                    + "; if you changed them, load the secret again with ./uat.sh secret");
        }
    }

    /** {@code cleanup <execution>}, {@code cleanup <LPG id>} or {@code cleanup seller <N>}, each with --yes. */
    private int cleanupCommand(UatConfig config, List<String> args) throws InterruptedException {
        List<String> rest = new ArrayList<>(args);
        boolean yes = rest.remove(IdRunRequest.YES);
        if (rest.size() == 2 && "seller".equals(rest.get(0)) && rest.get(1).matches("\\d{1,3}")) {
            return cleanupSeller(config, Integer.parseInt(rest.get(1)), yes);
        }
        if (rest.size() != 1 || "seller".equals(rest.get(0))) {
            return partnerUsage("./uat.sh cleanup <executionName|executionArn|LPG id|seller N> [--yes]");
        }
        return rest.get(0).startsWith(ID_PREFIX) ? cleanupId(config, rest.get(0), yes)
                : sfnCleanup(config, rest.get(0), yes);
    }

    private static final String ID_PREFIX = "amzn1.lending.";
    /** The ids {@code cleanup <LPG id>} takes, in LPG's form; the types sorted, so the pattern does not vary. */
    private static final java.util.regex.Pattern CLEANUP_FORM = java.util.regex.Pattern.compile(
            java.util.regex.Pattern.quote(ID_PREFIX) + "(" + String.join("|", new java.util.TreeSet<>(
                    Domain.ID_FIELDS.keySet())) + ")\\.([a-z]{2})\\.[A-Za-z0-9._-]{1,128}");

    /**
     * Closes the partner's resource {@code id} with CleanupOnly, which reads it first: a loan then its credit
     * approval, a credit approval, an application (abandoned; a CLOSED one's credit approval found and closed), an
     * account lock (unlocked). An offer is left to expire.
     */
    private int cleanupId(UatConfig config, String id, boolean yes) throws InterruptedException {
        java.util.regex.Matcher form = CLEANUP_FORM.matcher(id);
        if (!form.matches()) {
            throw new IllegalArgumentException("That is not an application, account lock, credit approval, loan or offer"
                    + " id (not shown)");
        }
        String type = form.group(1);
        String marketplace = config.settings().marketplace().toUpperCase(Locale.ROOT);
        if (!marketplace.equals(form.group(2).toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("That id is from marketplace " + form.group(2).toUpperCase(Locale.ROOT)
                    + "; this stack tests " + marketplace);
        }
        String field = Domain.ID_FIELDS.get(type);
        Deployed stack = deployed(config);
        refuseAnyRun(stack); // an id names no seller: any running test may be using it
        refuseRunningCleanup(stack); // a second cleanup on the same ids would race it
        out.println("This closes your " + Sellers.kind(field) + " " + id + switch (type) {
            case "loan" -> ", then its credit approval";
            case "application" -> " (abandoned; a CLOSED one's credit approval is found and closed; its account lock,"
                    + " if any, is unlocked)";
            case "offer" -> " if it has an application (abandoned); an offer with none is left to expire";
            default -> "";
        } + ".");
        java.util.OptionalInt stop = confirmThenRecheck(yes, "Close it?", () -> {
            refuseAnyRun(stack);
            refuseRunningCleanup(stack);
        });
        if (stop.isPresent()) {
            return stop.getAsInt();
        }
        int code = startAndWatch(config, stack, stack.machine(TestCase.CLEANUP_ONLY),
                TestCase.tagOf(TestCase.CLEANUP_ONLY), Map.of(field, id), true);
        if (code != 0 && "creditapproval".equals(type)) {
            out.println("If the credit approval has a loan, close the loan first: ./uat.sh cleanup <loan id>");
        }
        return code;
    }

    /** {@code ./uat.sh sellers}: each seller clean, busy or needing cleanup, from this stack's executions. */
    int sfnSellers(UatConfig config, boolean unassigned) throws InterruptedException {
        Deployed stack = deployed(config);
        List<Sellers.Run> runs = history(stack);
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(runs);
        Map<String, String> now = read(stack, Sellers.ids(open, unassigned));
        out.println("Sellers (this stack's runs in the last " + Sellers.DAYS + " days):");
        Sellers.lines(Sellers.of(runs, open, now, config.knownTokens().size())).forEach(out::println);
        if (unread > 0) {
            out.println("! " + unread + " execution(s) could not be read: a seller shown clean may not be");
        }
        if (unassigned) {
            Sellers.Seller none = Sellers.unassigned(runs, open, now).get(0);
            out.println("Runs from an id given no seller" + (none.runs().isEmpty() ? ": none" : ":"));
            none.runs().forEach(r -> out.println("  " + r.line()));
            none.toClose().forEach(o -> out.println("    open: " + o.line()));
            // What no cleanup closes (an offer with no application) is listed apart, as on a seller.
            none.waiting().forEach(w -> out.println("    waiting: " + w));
        }
        out.println(Sellers.SCOPE);
        return unread > 0 ? 1 : 0;
    }

    /** {@code ./uat.sh seller <N>}: its runs, and what is open on it. */
    int sfnSeller(UatConfig config, int index) throws InterruptedException {
        Sellers.Seller seller = seller(config, index);
        Sellers.detail(seller).forEach(out::println);
        if (unread > 0) {
            out.println("! " + unread + " execution(s) could not be read: what they left is not shown");
        }
        out.println(Sellers.SCOPE);
        return unread > 0 ? 1 : 0;
    }

    private Sellers.Seller seller(UatConfig config, int index) throws InterruptedException {
        Deployed stack = deployed(config);
        List<Sellers.Run> runs = history(stack);
        Map<Sellers.Run, Map<String, String>> open = Sellers.leftOpen(runs);
        open.keySet().removeIf(r -> !Integer.valueOf(index).equals(r.seller()));
        Map<String, String> now = read(stack, Sellers.ids(open, false));
        return Sellers.seller(index, runs, open, now);
    }

    /** The offers {@code cleanup seller} leaves alone, under their own heading; nothing when there are none. */
    private void printWaiting(List<String> waiting) {
        if (!waiting.isEmpty()) {
            out.println("Not closed (no cleanup can close it; " + Domain.OFFER_NO_BLOCK + "):");
            waiting.forEach(w -> out.println("  " + w));
        }
    }

    /** {@code ./uat.sh cleanup seller <N>}: lists what is open on it, asks, then one CleanupOnly per run that left it. */
    int cleanupSeller(UatConfig config, int index, boolean yes) throws InterruptedException {
        Deployed stack = deployed(config);
        refuseSecondRunOnSeller(stack, index);
        refuseRunningCleanup(stack);
        Sellers.Seller seller = seller(config, index);
        List<String> waiting = seller.waiting();
        if (seller.toClose().isEmpty()) {
            out.println(unread > 0 ? "! Nothing open on seller #" + index + " that could be read: " + unread
                    + " execution(s) could not be read" : "✔ Nothing open on seller #" + index + " that this tool"
                    + " knows of" + (waiting.isEmpty() ? "." : " and cleanup can close."));
            printWaiting(waiting);
            out.println(Sellers.SCOPE);
            return unread > 0 ? 1 : 0;
        }
        out.println("This closes what is open on seller #" + index + ":");
        seller.toClose().forEach(o -> out.println("  " + o.line()));
        printWaiting(waiting);
        out.println(Sellers.SCOPE);
        java.util.OptionalInt stop = confirmThenRecheck(yes, "Close them?", () -> {
            refuseSecondRunOnSeller(stack, index);
            refuseRunningCleanup(stack);
        });
        if (stop.isPresent()) {
            return stop.getAsInt();
        }
        int worst = 0;
        // Newest first: a later run's loan closes before an earlier run's credit approval it was made from.
        List<String> runs = new ArrayList<>(seller.toClose().stream().map(Sellers.Open::run).distinct().toList());
        java.util.Collections.reverse(runs);
        for (String run : runs) {
            String arn = seller.runs().stream().filter(r -> run.equals(r.name())).map(Sellers.Run::arn).findFirst()
                    .orElse(run);
            try {
                Found found = find(stack, arn);
                // What cleanup <execution> sends for the run (a schedule, the lock it asked for), less what has ended:
                // what the read above found ended, or a later cleanup closed (an id it could not read goes on).
                Map<String, Object> ids = new LinkedHashMap<>(cleanupIds(found.arn(), found.described()));
                Set<String> open = seller.toClose().stream().filter(o -> run.equals(o.run())).map(Sellers.Open::field)
                        .collect(Collectors.toSet());
                ids.keySet().removeIf(key -> Domain.KINDS.containsKey(key) && !open.contains(key));
                if (!(ids.get("runId") instanceof String r) || !r.matches(".*-("
                        + String.join("|", StepPlan.ALL_SCENARIOS) + ")")) {
                    ids.remove("runId"); // only a run id CleanupOnly takes: a lost loan's key
                }
                out.println("▸ Cleaning up after " + run + ": " + String.join(", ", ids.keySet()));
                int code = startAndWatch(config, stack, stack.machine(TestCase.CLEANUP_ONLY),
                        TestCase.tagOf(TestCase.CLEANUP_ONLY), ids, true);
                worst = worse(worst, code);
            } catch (IllegalArgumentException | SdkException e) {
                out.println("! Not cleaned up after " + run + ": " + (e instanceof SdkException ? "AWS call failed: "
                        + e.getClass().getSimpleName() + ": " : "") + e.getMessage());
                worst = afterError(worst, e);
            }
        }
        return worst;
    }

    /** The worse of two exit codes: 1 (something may be left open) over any other, else the higher. */
    static int worse(int a, int b) {
        return a == 1 || b == 1 ? 1 : Math.max(a, b);
    }

    /** The worst exit code once a cleanup could not start: a refusal (1) or an AWS error (2), the worse of it. */
    static int afterError(int worst, RuntimeException e) {
        return worse(worst, e instanceof IllegalArgumentException ? 1 : 2);
    }

    /** Whether a FromId execution's input makes it a plan, as the machine reads it: any planOnly but false or "false". */
    static boolean planOnly(JsonNode input) {
        JsonNode plan = input.path("planOnly");
        return !plan.isMissingNode() && !plan.isNull() && !(plan.isBoolean() && !plan.asBoolean())
                && !"false".equals(plan.asText());
    }

    /** Refuses while a CleanupOnly runs: a second one on the same ids would race it. */
    private void refuseRunningCleanup(Deployed stack) {
        String machine = stack.machine(TestCase.CLEANUP_ONLY);
        clients().sfn().listExecutions(ListExecutionsRequest.builder().stateMachineArn(machine)
                .statusFilter(ExecutionStatus.RUNNING).build()).executions().stream().findFirst().ifPresent(r -> {
                    throw new IllegalArgumentException(r.name() + " is still cleaning up: wait for it (./uat.sh report "
                            + r.name() + "), then run this again");
                });
    }

    /** How many executions the last {@link #history} could not read: what they left is unknown. */
    private int unread;

    /** Every execution of the stack's tests, cleanups and runs from an id in the last {@link Sellers#DAYS} days. */
    private List<Sellers.Run> history(Deployed stack) {
        Instant since = clock.instant().minus(Duration.ofDays(Sellers.DAYS));
        List<Sellers.Run> runs = new ArrayList<>();
        unread = 0;
        for (Map.Entry<String, String> machine : stack.machines().entrySet()) {
            String token = null;
            boolean older = false;
            do {
                ListExecutionsResponse page = clients().sfn().listExecutions(ListExecutionsRequest.builder()
                        .stateMachineArn(machine.getValue()).nextToken(token).build());
                // ListExecutions lists newest first: past the first older one, every one is older.
                for (ExecutionListItem e : page.executions()) {
                    older = older || e.startDate() != null && e.startDate().isBefore(since);
                    // The CLI's plans and reads, on FromId only: elsewhere the name is the caller's.
                    boolean quiet = TestCase.FROM_ID.equals(machine.getKey()) && (e.name().startsWith("plan-")
                            || e.name().startsWith("read-"));
                    if (!older && !quiet) {
                        try {
                            run(machine.getKey(), e).ifPresent(runs::add);
                        } catch (RuntimeException failed) { // an AWS error, or a state of an odd shape
                            unread++;
                            out.println("! " + e.name() + " could not be read (" + failed.getClass().getSimpleName()
                                    + "): what it left is not shown");
                        }
                    }
                }
                token = page.nextToken();
            } while (token != null && !older);
        }
        return runs;
    }

    /** One execution as {@link Sellers} reads it; empty for a plan or a read, which change nothing. */
    private Optional<Sellers.Run> run(String machine, ExecutionListItem e) {
        DescribeExecutionResponse d = describe(e.executionArn());
        JsonNode input = ExecutionWatcher.parse(d.input());
        if (planOnly(input)) {
            return Optional.empty();
        }
        boolean cleanup = TestCase.CLEANUP_ONLY.equals(machine);
        boolean fromId = TestCase.FROM_ID.equals(machine);
        Integer seller = cleanup ? null : sellerOf(input).orElse(null);
        Sellers.Run run = new Sellers.Run(new Sellers.Exec(d.name(), e.executionArn(), machine, d.statusAsString(),
                Objects.requireNonNullElse(d.error(), "")), Objects.requireNonNullElse(d.startDate(), e.startDate()),
                seller, Map.of());
        Map<String, String> ids = new LinkedHashMap<>();
        // A run that failed clean (its cleanup ran) may still have lost a stage whose own execution failed or was
        // stopped: what cleanup finds beyond its Fail cause is that stage's, and open.
        boolean cleanFailure = "FAILED".equals(run.status()) && !run.leftOpen() && !cleanup;
        JsonNode cause = ExecutionWatcher.parse(d.cause());
        Map<String, Object> found = cleanup ? Support.mapper().convertValue(input, MAP)
                : run.leftOpen() || cleanFailure ? cleanupIds(e.executionArn(), d) : Map.of();
        found.forEach((key, value) -> {
            // An offer stays even so: the run's own cleanup cannot close one, so it is listed until it reads ended.
            boolean seen = cleanFailure && !Domain.OFFER_ID.equals(key) && value.equals(cause.path(key).asText(null));
            if (value instanceof String id && id.startsWith(ID_PREFIX) && Domain.KINDS.containsKey(key) && !seen) {
                ids.put(key, id);
            }
        });
        dropParentOffer(ids);
        String error = cleanFailure && !ids.isEmpty() ? run.error() + " (a stage's own execution was lost)"
                : run.error();
        Set<String> given = Set.of();
        if (fromId) {
            JsonNode output = ExecutionWatcher.parse(d.output()).path("state");
            given = given(input, output.isObject() ? output : cause);
        }
        boolean lostOffer = "FAILED".equals(run.status()) && !cleanup && !ids.containsKey(Domain.OFFER_ID)
                && lostOffer(cause) && clock.instant().isBefore(run.start().plus(Duration.ofDays(offerDays(input))));
        return Optional.of(new Sellers.Run(new Sellers.Exec(run.name(), run.arn(), machine, run.status(), error),
                new Sellers.Span(run.start(), d.stopDate()), seller, Collections.unmodifiableMap(ids), given,
                lostOffer));
    }

    /** Whether the failed run's {@code cause} says its CreateOffer got no answer: an offer may exist without its id. */
    private static boolean lostOffer(JsonNode cause) {
        for (JsonNode row : cause.path("results")) {
            if (CreateOffer.mayExist(row.path("step").asText(), row.path("status").asText(),
                    row.path("message").asText())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The days the run's offer was asked to last, read from its run options and uat.config settings alone (a run from
     * an id's input also holds its id and expectStage, which are dropped); the longest a run may ask for when they
     * cannot be read.
     */
    private static int offerDays(JsonNode input) {
        try {
            Map<String, Object> options = new LinkedHashMap<>(Support.mapper().convertValue(input, MAP));
            options.keySet().retainAll(Stream.concat(RunParameters.OPTIONS.stream(),
                    Stream.of(RunParameters.UAT_CONFIG)).toList());
            return RunParameters.from(options).terms().offerExpiryDays();
        } catch (IllegalArgumentException e) {
            return RunParameters.MAX_OFFER_EXPIRY_DAYS;
        }
    }

    /** The ids the partner gave a run from an id: the one its {@code input} names, and those its {@code state} read. */
    private static Set<String> given(JsonNode input, JsonNode state) {
        Set<String> given = new java.util.HashSet<>();
        Optional.of(input.path("id").asText("")).filter(i -> !i.isEmpty()).ifPresent(given::add);
        state.path("fromId").path("given").forEach(v -> given.add(v.asText()));
        return Set.copyOf(given);
    }

    /**
     * Each id's LPG status now, read by read-only FromId runs of up to {@link StartFromId#MAX_READ} ids each; none
     * when nothing is open, or when the stack has no FromId machine (then said).
     */
    private Map<String, String> read(Deployed stack, List<String> ids) throws InterruptedException {
        String machine = stack.machine(TestCase.FROM_ID);
        if (ids.isEmpty()) {
            return Map.of();
        }
        if (machine == null) {
            out.println("! The statuses were not read: this stack has no FromId state machine (it predates runs from"
                    + " an id): run ./uat.sh deploy to read them");
            return Map.of();
        }
        Map<String, String> statuses = new LinkedHashMap<>();
        for (int from = 0; from < ids.size(); from += StartFromId.MAX_READ) {
            List<String> batch = ids.subList(from, Math.min(ids.size(), from + StartFromId.MAX_READ));
            Optional<JsonNode> read = quietRun(machine, "read", Map.of("read", batch, "planOnly", true),
                    "so these statuses were not read");
            if (read.isEmpty()) {
                continue;
            }
            JsonNode state = read.get();
            if (state.path("failed").asBoolean(false) || state.path(PLAN_FAILED).asBoolean(false)) {
                String why = lastFailed(state).path("message").asText("the read ended in an error");
                out.println("! The statuses were not read: " + (why.contains("Unknown option: read")
                        ? "the stack predates ./uat.sh sellers: run ./uat.sh deploy" : why));
            }
            state.path("results").forEach(r -> {
                if (StartFromId.READ_ROW.equals(r.path("step").asText()) && r.hasNonNull("id")) {
                    statuses.put(r.get("id").asText(), r.path("message").asText());
                }
            });
        }
        return statuses;
    }

    /** Cleans up after {@code execution}; a run from an id lists what it closes, yours marked, and asks first. */
    int sfnCleanup(UatConfig config, String execution, boolean yes) throws InterruptedException {
        Deployed stack = deployed(config);
        Found found = find(stack, execution);
        String arn = found.arn();
        Map<String, Object> ids = cleanupIds(arn, found.described());
        String name = arn.substring(arn.lastIndexOf(':') + 1);
        if (ids.isEmpty()) {
            out.println("✔ Nothing to clean: " + name + " left no offer, application, account lock, credit approval"
                    + " or loan.");
            return 0;
        }
        if (TestCase.FROM_ID.equals(Deployed.machineOf(arn))) {
            DescribeExecutionResponse d = found.described() == null ? describe(arn) : found.described();
            // The ids cleanup found count too: a failed run's cause lacks what a stage that failed had made.
            ObjectNode merged = (ObjectNode) fromIdState(arn, ids).deepCopy();
            ids.forEach((key, value) -> {
                if (!merged.hasNonNull(key)) {
                    merged.set(key, Support.mapper().valueToTree(value));
                }
            });
            RunState state = Support.mapper().convertValue(merged, RunState.class);
            Map<String, String> held = held(ids);
            Map<String, String> now = statuses(stack, held);
            List<IdRun.Open> open = openNow(name, held, now, d, merged);
            // An application the run made without its id is on an offer LPG reads APPLIED (or could not read): one
            // that reads OPEN, INQUIRED or ended has none.
            String offerNow = Sellers.bare(now.getOrDefault(Objects.requireNonNullElse(state.ids().offerId(), ""),
                    ""));
            boolean lost = IdRun.lostApplication(state) && !Domain.OFFER_WITHOUT_APPLICATION.contains(offerNow)
                    && !Domain.ENDED.contains(offerNow);
            // Only an offer with no application is nothing to clean: one read APPLIED has one cleanup abandons.
            boolean onlyWaiting = open.stream().allMatch(o -> Domain.KINDS.get(Domain.OFFER_ID).equals(o.kind())
                    && Domain.OFFER_WITHOUT_APPLICATION.contains(Sellers.bare(o.status())));
            if (onlyWaiting && !lost) {
                out.println("✔ Nothing to clean: what " + name + " made or was given has ended" + (open.isEmpty() ? "."
                        : ", but for an offer, which no cleanup can close: it ends when it expires, and "
                        + Domain.OFFER_NO_BLOCK + " (" + Domain.OFFER_REFUSED + ")."));
                return 0;
            }
            out.println("This closes what " + name + " left open, yours included:");
            open.forEach(o -> out.println("  " + o.kind() + " " + o.id() + " " + o.status() + (o.yours() ? " (yours)"
                    : " (made by the run)")));
            if (lost) {
                out.println("  an application the run may have made without its id: cleanup looks for it on offer "
                        + state.ids().offerId());
            }
            if (!yes) {
                Answer go = confirmed("Close them?");
                if (go != Answer.YES) {
                    out.println("Not run: nothing was changed.");
                    return go.exitCode();
                }
            }
        }
        out.println("▸ Cleaning up after " + name + ": " + String.join(", ", ids.keySet()));
        return startAndWatch(config, stack, stack.machine(TestCase.CLEANUP_ONLY), TestCase.tagOf(TestCase.CLEANUP_ONLY),
                ids, true);
    }

    /**
     * What of the run from an id {@code name}'s {@code held} ids is open at their {@code statuses} now, the way
     * {@code ./uat.sh sellers} lists them: what reads ended is left out, an id not read is listed, the partner's own
     * marked. Cleanup still gets every id: it reads each and skips what has ended.
     */
    private List<IdRun.Open> openNow(String name, Map<String, String> held, Map<String, String> statuses,
            DescribeExecutionResponse d, JsonNode state) {
        Sellers.Run run = new Sellers.Run(new Sellers.Exec(name, d.executionArn(), TestCase.FROM_ID,
                d.statusAsString(), ""), new Sellers.Span(Objects.requireNonNullElse(d.startDate(), clock.instant()),
                d.stopDate()), null, held, given(ExecutionWatcher.parse(d.input()), state), false);
        // The run is on no seller this tool knows: its own ids are all that seller holds.
        return Sellers.unassigned(List.of(run), Map.of(run, held), statuses).get(0).open().stream()
                .map(o -> new IdRun.Open(o.kind(), o.id(), o.status(), o.yours())).toList();
    }

    /**
     * The ids of {@code ids} cleanup lists, child first as the run's report lists them; the offer only when it is the
     * only one. Every one, in LPG's form or not: the partner is asked about each id cleanup acts on.
     */
    private static Map<String, String> held(Map<String, Object> ids) {
        Map<String, String> held = new LinkedHashMap<>();
        Domain.KINDS.keySet().forEach(key -> {
            if (ids.get(key) instanceof String id) {
                held.put(key, id);
            }
        });
        dropParentOffer(held);
        return held;
    }

    /** Drops the offer from {@code ids} that hold more: the offer the run went on from is its application's. */
    private static void dropParentOffer(Map<String, String> ids) {
        if (ids.size() > 1) {
            ids.remove(Domain.OFFER_ID);
        }
    }

    /** {@code held}'s statuses now, as {@link #read} gives them; none when the read cannot even start (then said). */
    private Map<String, String> statuses(Deployed stack, Map<String, String> held) throws InterruptedException {
        try {
            return read(stack, List.copyOf(held.values()));
        } catch (SdkException e) {
            out.println("! The statuses were not read (AWS call failed: " + e.getClass().getSimpleName() + ")");
            return Map.of();
        }
    }

    /**
     * The seller an execution's {@code input} is on: its merchantIndex, read as the report reads it
     * ({@link RunReport#seller}), or 0 when it names none (or a blank one, as the runner reads it) and is no run from
     * an id (it makes its offer for seller 0).
     * Empty for a run from an id given no merchantIndex, or a merchantIndex that is no number: such a run is on a
     * seller this tool does not know (the run refuses one that is no number before it makes anything).
     */
    static Optional<Integer> sellerOf(JsonNode input) {
        JsonNode given = input.path("merchantIndex");
        if (given.isMissingNode() || given.isNull() || given.isTextual() && given.asText().isBlank()) {
            return input.hasNonNull("id") ? Optional.empty() : Optional.of(0);
        }
        return RunReport.seller(Support.mapper().convertValue(given, Object.class));
    }

    /**
     * Refuses a run on a seller that a running execution of any of the stack's tests uses. One on no seller this tool
     * knows ({@link #sellerOf} empty: a run from an id without a merchantIndex, or a merchantIndex that is no number)
     * may be on any seller, so it blocks every one.
     */
    private void refuseSecondRunOnSeller(Deployed stack, int merchantIndex) {
        for (ExecutionListItem running : running(stack)) {
            JsonNode input = ExecutionWatcher.parse(describe(running.executionArn()).input());
            if (planOnly(input)) {
                continue; // a plan only reads
            }
            Optional<Integer> seller = sellerOf(input);
            boolean anySeller = seller.isEmpty();
            // A test's machine runs a test whatever its input says; the cleanup machine is not listed.
            if (anySeller) {
                String which = input.hasNonNull("merchantIndex") ? " with a merchantIndex that is no number, on a"
                        + " seller this tool does not know," : ", a run from an id on a seller this tool does not know"
                        + " (no merchantIndex),";
                throw new IllegalArgumentException(running.name() + " is still running" + which + " so it blocks"
                        + " every seller: wait for it (./uat.sh report " + running.name() + ")");
            }
            if (seller.get() == merchantIndex) {
                throw new IllegalArgumentException(running.name() + " is still running on the same seller"
                        + " (merchantIndex=" + merchantIndex + "), and two runs on one seller break each other: wait"
                        + " for it (./uat.sh report " + running.name() + "), or use another merchantIndex");
            }
        }
    }

    /**
     * Runs the FromId machine: first a plan (it reads the id and says which stage would run, changing nothing), then,
     * once the partner agrees to what the stage changes on their resources, the run itself. Nothing is cleaned up.
     */
    int sfnRunFromId(UatConfig config, IdRunRequest request) throws InterruptedException {
        if (request.merchantIndex() != null) {
            checkMerchantIndex(config, request.merchantIndex());
        }
        Deployed stack = deployed(config);
        String machine = stack.machine(TestCase.FROM_ID);
        if (machine == null) {
            throw new IllegalArgumentException("Stack " + config.stackName() + " has no FromId state machine (it"
                    + " predates runs from an id): run ./uat.sh deploy first");
        }
        refuseBusySeller(stack, request);
        String expect = null;
        if (request.id() != null) {
            out.println("▸ Reading " + request.id() + " (a plan: nothing changes)");
            Optional<JsonNode> planned = plan(machine, request);
            if (planned.isEmpty()) {
                return 3; // still running when the wait ended, as a test's run
            }
            JsonNode plan = planned.get();
            JsonNode from = plan.path("fromId");
            if (plan.path(PLAN_FAILED).asBoolean(false) || plan.path("failed").asBoolean(false)
                    || from.path("stage").asText().isEmpty()) {
                JsonNode last = lastFailed(plan);
                String why = last.path("message").asText("");
                // A refusal is the id's, and nothing ran: as a setup error. Anything else failed the plan's run.
                boolean refused = why.startsWith(FailureCategory.REFUSED);
                String step = last.path("step").asText();
                out.println("✘ " + (refused ? why : why.isEmpty() ? "The plan ended in an error: see its execution"
                        + " " + plan.path(PLAN_NAME).asText() + " in the Step Functions console"
                        : (why.startsWith(step + " failed") ? "" : step + " failed: ") + why));
                return refused ? 2 : 1;
            }
            RunState.FromId found = Support.mapper().convertValue(from, RunState.FromId.class);
            List<String> about = new ArrayList<>();
            if (!StepPlan.HAPPY.equals(request.scenario())) {
                about.add(request.scenario());
            }
            if (!found.doneSteps().isEmpty()) {
                about.add("done by you: " + String.join(", ", found.doneSteps()));
            }
            out.println("Detected: " + found.type() + " " + found.status() + " -> " + IdRun.stageWords(found.stage())
                    + (about.isEmpty() ? "" : " (" + String.join("; ", about) + ")"));
            if (plan.hasNonNull("terms")) {
                out.println("Terms: " + Support.mapper().convertValue(plan.get("terms"), ChosenTerms.class).line());
            }
            // Null until LPG's approval says whether an account lock is next.
            List<String> changes = IdRun.planned(found, request.scenario(), plan.hasNonNull("accountLockRequired")
                    ? plan.get("accountLockRequired").asBoolean() : null);
            out.println("This run changes your resources, and cleans nothing up:");
            changes.forEach(c -> out.println("  - " + c));
            if (!request.yes()) {
                Answer go = confirmed("Go ahead?");
                if (go != Answer.YES) {
                    out.println("Not run: nothing was changed (in CI, pass --yes).");
                    return go.exitCode();
                }
            }
            // The question can take a while: the seller is checked again before the run.
            refuseBusySeller(stack, request);
            expect = found.stage();
        }
        Map<String, Object> input = new LinkedHashMap<>(request.input(false));
        if (expect != null) {
            input.put("expectStage", expect); // the run refuses if the resource moved on since the plan
        }
        out.println("▸ Running from " + (request.id() == null ? "nothing (a new offer)" : request.id()) + " on "
                + stack.setting("Endpoint") + " (" + stack.setting("PartnerCode") + ", " + stack.setting("ProductCode")
                + ") input=" + json(input));
        return startAndWatch(config, stack, machine, TestCase.FROM_ID_TAG, input, false);
    }

    /** The plan's state: a planOnly FromId run, waited for without following its steps; empty if it did not end. */
    private Optional<JsonNode> plan(String machine, IdRunRequest request) throws InterruptedException {
        return quietRun(machine, "plan", request.input(true), "so nothing else ran: run the id again");
    }

    /** Runs a planOnly FromId execution and waits for its state without following it; empty if it did not end. */
    private Optional<JsonNode> quietRun(String machine, String prefix, Map<String, Object> input, String otherwise)
            throws InterruptedException {
        String name = prefix + "-" + NAME_TIME.format(clock.instant()) + "-" + randomSuffix();
        String arn = start(machine, name, input);
        if ("plan".equals(prefix)) {
            out.println("  plan " + name + ": " + consoleUrl(arn));
        }
        Instant until = clock.instant().plus(PLAN_WAIT);
        DescribeExecutionResponse d = describe(arn);
        while (d.status() == ExecutionStatus.RUNNING) {
            if (!clock.instant().isBefore(until)) {
                out.println("! " + name + " did not end within " + PLAN_WAIT.toSeconds() + " s, " + otherwise
                        + " (see it in the Step Functions console)");
                return Optional.empty();
            }
            sleeper.sleep(ExecutionWatcher.POLL);
            d = describe(arn);
        }
        JsonNode state = stateOf(d);
        if (state instanceof ObjectNode o) {
            o.put(PLAN_NAME, name);
            if (d.status() != ExecutionStatus.SUCCEEDED) {
                o.put(PLAN_FAILED, true); // an error past the Lambda's retries, not a refusal
            }
        }
        return Optional.of(state);
    }

    /** A FromId execution's last state: its output's, or for one that failed, its Fail cause's. */
    private static JsonNode stateOf(DescribeExecutionResponse d) {
        JsonNode output = ExecutionWatcher.parse(d.output()).path("state");
        return output.isObject() ? output : ExecutionWatcher.parse(d.cause());
    }

    /** Set on a plan's state when its execution failed rather than answered. */
    private static final String PLAN_FAILED = "planFailed";
    /** Set on a plan's state: its execution's name. */
    private static final String PLAN_NAME = "planName";

    /** How long a plan may take: Preflight and one LPG read or two. */
    static final Duration PLAN_WAIT = Duration.ofMinutes(3);

    /** The state's last FAILED row, or a missing node: why a plan stopped. */
    private static JsonNode lastFailed(JsonNode state) {
        JsonNode found = state.path("results").path(-1);
        for (JsonNode r : state.path("results")) {
            if (StepResult.FAILED.equals(r.path("status").asText())) {
                found = r;
            }
        }
        return found;
    }

    /** Four hex digits that tell apart two executions started in the same second. */
    static String randomSuffix() {
        return Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
    }

    /**
     * Asks {@code question} unless {@code yes}; on a yes, runs {@code recheck}, as the question can take a while.
     * Empty to go ahead; else the exit code, and nothing was changed.
     */
    private java.util.OptionalInt confirmThenRecheck(boolean yes, String question, Runnable recheck) {
        if (!yes) {
            Answer go = confirmed(question);
            if (go != Answer.YES) {
                out.println("Nothing was changed.");
                return java.util.OptionalInt.of(go.exitCode());
            }
            recheck.run();
        }
        return java.util.OptionalInt.empty();
    }

    /** A y/N question's answer. */
    enum Answer {
        /** y or yes. */
        YES,
        /** Any other answer: nothing runs, and that is not an error. */
        NO,
        /** No answer at all (no terminal): nothing runs, and the caller is told to pass --yes. */
        NO_ANSWER;

        /** The exit code of a command that did not go ahead: 0 for a no, 2 for no answer. */
        int exitCode() {
            return this == NO_ANSWER ? 2 : 0;
        }
    }

    /** Asks {@code question} once: YES for y or yes, NO for any other answer, NO_ANSWER for none (no terminal). */
    private Answer confirmed(String question) {
        io.err().print(question + " [y/N] ");
        io.err().flush();
        String answer;
        try {
            answer = new BufferedReader(new InputStreamReader(io.in(), StandardCharsets.UTF_8)).readLine();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (answer == null) {
            io.err().println();
            out.println("! No answer (no terminal?): pass --yes to go ahead without asking.");
            return Answer.NO_ANSWER;
        }
        return answer.strip().matches("(?i)y|yes") ? Answer.YES : Answer.NO;
    }

    /**
     * A FromId execution's final state: from its output, or a failed one's cause; a stopped one has neither, so the
     * ids cleanup found stand in for it.
     */
    private JsonNode fromIdState(String arn, Map<String, Object> ids) {
        DescribeExecutionResponse d = describe(arn);
        JsonNode state = stateOf(d);
        if (state.path("fromId").isObject()) {
            return state;
        }
        ObjectNode stood = Support.mapper().valueToTree(ids);
        stood.putObject("fromId").put("id", ExecutionWatcher.parse(d.input()).path("id").asText(null));
        return stood;
    }

    /** A run from an id on a seller named: one run per seller; on none, no other run of the stack at all. */
    private void refuseBusySeller(Deployed stack, IdRunRequest request) {
        if (request.merchantIndex() == null) {
            refuseAnyRun(stack);
        } else {
            refuseSecondRunOnSeller(stack, request.merchantIndex());
        }
    }

    /** Refuses while any execution of the stack's tests runs: a run from an id names no seller to check. */
    private void refuseAnyRun(Deployed stack) {
        running(stack).stream().filter(r -> !planOnly(ExecutionWatcher.parse(describe(r.executionArn()).input()))).findFirst().ifPresent(r -> {
            throw new IllegalArgumentException(r.name() + " is still running, and this run's seller is not known to"
                    + " this tool: wait for it (./uat.sh report " + r.name() + "), or give merchantIndex=N");
        });
    }

    /** The stack's running executions that hold a seller: every machine's but the cleanup one's. */
    private List<ExecutionListItem> running(Deployed stack) {
        List<ExecutionListItem> runs = new ArrayList<>();
        for (String machine : stack.machines().keySet()) {
            if (TestCase.CLEANUP_ONLY.equals(machine)) {
                continue; // a cleanup holds no seller
            }
            String token = null;
            do {
                ListExecutionsResponse page = clients().sfn().listExecutions(ListExecutionsRequest.builder()
                        .stateMachineArn(stack.machine(machine)).statusFilter(ExecutionStatus.RUNNING)
                        .nextToken(token).build());
                runs.addAll(page.executions());
                token = page.nextToken();
            } while (token != null);
        }
        return runs;
    }

    /** Waits for an execution to finish, then prints and writes its report. */
    int sfnReport(UatConfig config, String execution) throws InterruptedException {
        Deployed stack = deployed(config);
        Found found = find(stack, execution);
        String arn = found.arn();
        DescribeExecutionResponse d = found.described() == null ? describe(arn) : found.described();
        if (stack.updated() != null && d.startDate() != null && stack.updated().isAfter(d.startDate())) {
            out.println("! The stack was updated after " + d.name() + " started: its report shows the stack's"
                    + " settings and code key now, which may not be the ones it ran with.");
        }
        JsonNode input = ExecutionWatcher.parse(d.input());
        if (planOnly(input)) {
            out.println("✔ " + d.name() + " is a plan: it read the id and changed nothing, so it has no report.");
            return 0;
        }
        String machine = Deployed.machineOf(arn);
        // What the run ran with: a test started elsewhere may be given a scenario its machine overrides.
        Map<String, Object> run = TestCase.ranWith(machine, Support.mapper().convertValue(input, MAP));
        return watchAndReport(stack, arn, reported(run), TestCase.CLEANUP_ONLY.equals(machine));
    }

    /** The input a report shows: the keys the runner reads, and of uat.config's, only its run settings. */
    static Map<String, Object> reported(Map<String, Object> input) {
        Map<String, Object> run = new LinkedHashMap<>(input);
        run.keySet().retainAll(REPORTED_INPUT); // an execution started elsewhere can carry any input
        if (run.get(RunParameters.UAT_CONFIG) instanceof Map<?, ?> config) {
            Map<Object, Object> settings = new LinkedHashMap<>(config);
            settings.keySet().retainAll(RunParameters.SETTINGS);
            run.put(RunParameters.UAT_CONFIG, settings);
        }
        return run;
    }

    /** An execution of one of the stack's tests, and its description when finding it read it. */
    record Found(String arn, DescribeExecutionResponse described) {
    }

    /** The stack's execution {@code execution}: an ARN, or a name on exactly one of its tests' machines. */
    Found find(Deployed stack, String execution) {
        if (execution.startsWith("arn:")) {
            return new Found(stack.executionArn(execution), null);
        }
        List<Found> found = new ArrayList<>();
        for (String machine : stack.machines().keySet()) {
            String arn = stack.machine(machine).replace(":stateMachine:", ":execution:") + ":" + execution;
            try {
                found.add(new Found(arn, describe(arn)));
            } catch (ExecutionDoesNotExistException e) {
                // not this test's
            }
        }
        if (found.size() > 1) {
            throw new IllegalArgumentException(execution + " names an execution of more than one test: give its ARN, "
                    + found.stream().map(Found::arn).collect(Collectors.joining(" or ")));
        }
        if (found.isEmpty()) {
            throw new IllegalArgumentException("No execution " + execution + " on the tests of stack "
                    + stack.stack() + " (" + String.join(", ", stack.machines().keySet()) + ")");
        }
        return found.get(0);
    }

    Map<String, Object> cleanupIds(String arn) {
        return cleanupIds(arn, null);
    }

    /** The ids a cleanup of {@code arn} needs; {@code described} is its description, or null to read it. */
    Map<String, Object> cleanupIds(String arn, DescribeExecutionResponse described) {
        DescribeExecutionResponse d = described == null ? describe(arn) : described;
        if (d.status() == ExecutionStatus.RUNNING) {
            throw new IllegalArgumentException(d.name() + " is still running: wait for it (./uat.sh report "
                    + d.name() + ") or stop it, then clean up");
        }
        boolean fromId = TestCase.FROM_ID.equals(Deployed.machineOf(arn));
        if (planOnly(ExecutionWatcher.parse(d.input()))) {
            return Map.of(); // a plan only read the id
        }
        if (d.status() == ExecutionStatus.SUCCEEDED && !fromId) {
            return Map.of(); // it cleaned up and verified everything it created
        }
        // A stopped execution's cause is the operator's text, not a state.
        JsonNode state = d.status() == ExecutionStatus.FAILED ? ExecutionWatcher.parse(d.cause())
                : ExecutionWatcher.parse(null);
        if (!hasCleanable(state)) {
            state = ExecutionWatcher.parse(d.output()).path("state");
        }
        // The stages' child executions included: a stop can land in one.
        List<ExecutionWatcher.Event> nested = ExecutionWatcher.nestedHistory(clients().sfn(), arn);
        if (!hasCleanable(state)) {
            state = nested.stream().map(ExecutionWatcher.Event::event)
                    .filter(e -> e.type() == HistoryEventType.TASK_STATE_EXITED)
                    .map(e -> ExecutionWatcher.parse(e.stateExitedEventDetails().output()).path("state"))
                    .filter(JsonNode::isObject)
                    .reduce((first, second) -> second)
                    .orElse(ExecutionWatcher.parse(null));
        }
        state = withStageIds(arn, state, nested);
        if (!hasCleanable(state) && TestCase.CLEANUP_ONLY.equals(Deployed.machineOf(arn))) {
            state = ExecutionWatcher.parse(d.input()); // a stopped cleanup: the ids it was given
        }
        if (!hasCleanable(state)) {
            return Map.of();
        }
        JsonNode found = state;
        Map<String, Object> ids = new LinkedHashMap<>();
        CLEANUP_INPUT.stream().filter(key -> found.hasNonNull(key) && !found.get(key).asText().isBlank())
                .forEach(key -> ids.put(key,
                found.get(key).isBoolean() ? found.get(key).booleanValue() : found.get(key).asText()));
        if (Boolean.FALSE.equals(ids.get("accountLockRequired"))) {
            ids.remove("accountLockRequired");
        }
        // A run from an id that started no scenario (any stage but the offer's) has a run id CleanupOnly refuses; its
        // loan, if any, is in its ids, so the run id (only a lost loan's key) is left out.
        if (fromId && !String.valueOf(ids.get("runId")).matches(".*-(" + String.join("|", StepPlan.ALL_SCENARIOS)
                + ")")) {
            ids.remove("runId");
        }
        return ids;
    }

    /**
     * {@code state} with the ids its stage executions made and it lacks: a box whose stage ended on its own passes on
     * the state from before it. A stage state of the same scenario fills the ids missing; one of a later scenario
     * (whose Offer stage started it, once the one before had cleaned up) takes the state's place.
     */
    private static JsonNode withStageIds(String arn, JsonNode state, List<ExecutionWatcher.Event> nested) {
        ObjectNode merged = ((ObjectNode) state).deepCopy(); // every source above ends in an object
        List<JsonNode> stages = nested.stream()
                .filter(ev -> !ev.execution().equals(arn) && ev.event().type() == HistoryEventType.TASK_STATE_EXITED)
                .map(ev -> ExecutionWatcher.parse(ev.event().stateExitedEventDetails().output()).path("state"))
                .filter(JsonNode::isObject).toList();
        for (JsonNode stage : stages) {
            String runId = stage.path("runId").asText();
            if (laterScenario(merged.path("runId").asText(), runId)) {
                merged = ((ObjectNode) stage).deepCopy();
            } else if (runId.equals(merged.path("runId").asText())) {
                ObjectNode into = merged;
                // What cleanup takes (the runId is the same): the ids, and a lock the stage found required.
                CLEANUP_INPUT.stream().filter(key -> unset(into, key) && !unset(stage, key))
                        .forEach(key -> into.set(key, stage.get(key)));
            }
        }
        return merged;
    }

    /**
     * Whether run id {@code later} is a later scenario of the run {@code earlier} is in: a scenario's start names its
     * run id after it, r → r-happy → r-reject.
     */
    static boolean laterScenario(String earlier, String later) {
        String base = scenarioBase(earlier);
        return !base.isEmpty() && base.equals(scenarioBase(later)) && scenarioIndex(later) > scenarioIndex(earlier);
    }

    private static String scenarioBase(String runId) {
        int index = scenarioIndex(runId);
        return index < 0 ? runId
                : runId.substring(0, runId.length() - StepPlan.ALL_SCENARIOS.get(index).length() - 1);
    }

    /** The scenario a run id's suffix names, as its index in run order, or -1 before any scenario started. */
    private static int scenarioIndex(String runId) {
        return ExecutionWatcher.scenarioOf(runId).map(StepPlan.ALL_SCENARIOS::indexOf).orElse(-1);
    }

    /** Whether {@code state} lacks {@code key}: absent, blank, or false. */
    private static boolean unset(JsonNode state, String key) {
        return !state.hasNonNull(key) || state.get(key).asText().isBlank()
                || state.get(key).isBoolean() && !state.get(key).booleanValue();
    }

    /** Whether {@code state} holds an id cleanup can act on (a schedule id alone is not one). */
    private static boolean hasCleanable(JsonNode state) {
        return RunState.ID_BY_STEP.values().stream().filter(key -> !"repaymentScheduleId".equals(key))
                .anyMatch(key -> state.hasNonNull(key) && !state.get(key).asText().isBlank());
    }

    private int startAndWatch(UatConfig config, Deployed stack, String machine, String prefix,
            Map<String, Object> input, boolean cleanupOnly) throws InterruptedException {
        String name = prefix + "-" + NAME_TIME.format(clock.instant());
        String arn;
        try {
            try {
                arn = start(machine, name, input);
            } catch (ExecutionAlreadyExistsException e) {
                // Another run of this test started in the same second: only the name needs to differ.
                name = name + "-" + randomSuffix();
                arn = start(machine, name, input);
            }
        } catch (SdkException e) {
            out.println("! Starting " + name + " failed; if it started anyway, ./uat.sh report " + name + " finds it");
            throw e;
        }
        out.println("✔ Started " + name + " (Ctrl-C stops the waiting, not the run: ./uat.sh report " + name
                + " then writes its report)");
        out.println("  " + consoleUrl(arn));
        return watchAndReport(stack, arn, input, cleanupOnly);
    }

    /** The Step Functions console page of execution {@code arn}, in the ARN's region. */
    static String consoleUrl(String arn) {
        String region = arn.split(":")[3];
        return "https://" + region + ".console.aws.amazon.com/states/home?region=" + region
                + "#/v2/executions/details/" + arn;
    }

    private String start(String machine, String name, Map<String, Object> input) {
        return clients().sfn().startExecution(StartExecutionRequest.builder().stateMachineArn(machine)
                .name(name).input(json(input)).build()).executionArn();
    }

    private int watchAndReport(Deployed stack, String arn, Map<String, Object> input, boolean cleanupOnly)
            throws InterruptedException {
        ExecutionWatcher.Watched watched;
        String name = arn.substring(arn.lastIndexOf(':') + 1);
        // Ctrl-C ends the JVM, not the run: say so then, and how to follow it. Removed once the wait ends.
        waitingHook = new Thread(() -> stoppedWaiting(name));
        hooks.add(waitingHook);
        try {
            watched = new ExecutionWatcher(clients().sfn(), out, clock, sleeper, WAIT).watch(arn);
        } catch (SdkException e) {
            out.println("! Stopped waiting: AWS call failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            out.println("  " + name + " was not stopped. Refresh your AWS credentials if they expired, then"
                    + " ./uat.sh report " + name + " follows it and writes its report.");
            return 3;
        } finally {
            try {
                hooks.remove(waitingHook);
            } catch (IllegalStateException e) {
                // A Ctrl-C began the JVM's shutdown as the wait ended: the hook runs anyway, so nothing to remove.
            }
        }
        if (watched.timedOut()) {
            out.println("  ./uat.sh report " + watched.name() + " writes its report once it has finished.");
            return 3;
        }
        String verdict = summarise(watched, stack, input, cleanupOnly);
        return RunReport.PASSED.equals(verdict) || RunReport.CLEAN.equals(verdict) ? 0 : 1;
    }

    /** What a Ctrl-C during the wait prints: the run goes on, and how to follow it. */
    void stoppedWaiting(String name) {
        out.println();
        out.println("! Stopped waiting: the run goes on. ./uat.sh report " + name + " follows it and writes its"
                + " report.");
        out.flush();
    }

    /** What to do about an AWS error: sign in again for credentials AWS refused, check the policy for a denial. */
    static Optional<String> advice(SdkException e) {
        String code = e instanceof AwsServiceException service && service.awsErrorDetails() != null
                ? Objects.requireNonNullElse(service.awsErrorDetails().errorCode(), "") : "";
        if (CREDENTIAL_ERRORS.contains(code) || e instanceof SdkClientException && e.getMessage() != null
                && e.getMessage().contains("Unable to load credentials")) {
            return Optional.of("Sign in to AWS again (or set awsProfile in uat.config), then re-run.");
        }
        return PERMISSION_ERRORS.contains(code) ? Optional.of("Your AWS identity lacks a permission this needs: see"
                + " docs/run-policy.json.") : Optional.empty();
    }

    private DescribeExecutionResponse describe(String executionArn) {
        return clients().sfn().describeExecution(DescribeExecutionRequest.builder().executionArn(executionArn).build());
    }

    AwsClients clients() {
        if (clients == null) {
            clients = aws.get();
        }
        return clients;
    }

    /** Prints the verdict and what to do next, writes the report, and returns the verdict printed. */
    String summarise(ExecutionWatcher.Watched watched, Deployed stack, Map<String, Object> input,
            boolean cleanupOnly) {
        RunReport report;
        try {
            report = report(watched, stack, input, cleanupOnly);
        } catch (RuntimeException e) {
            out.println();
            String verdict = verdict(watched.status(), null);
            out.println("Verdict: " + verdict + "  (" + watched.status() + ", " + watched.name() + ")");
            out.println("! Report not built (" + e.getClass().getSimpleName() + "); the execution's own result is in"
                    + " the Step Functions console");
            printNext(watched, null);
            if (TestCase.FROM_ID.equals(Deployed.machineOf(watched.arn()))) {
                out.println("! A run from an id cleans nothing up: ./uat.sh cleanup " + watched.name() + " lists what it"
                        + " left open");
            }
            return verdict;
        }
        out.println();
        String printed = verdict(watched.status(), report.verdict());
        out.println("Verdict: " + printed + "  (" + watched.status() + ", "
                + watched.name() + ")");
        printCleanup(report.cleanup());
        report.idRun().ifPresent(this::printIdRun);
        List<RunReport.Scenario> scenarios = report.scenarios();
        if (scenarios.size() > 1 || scenarios.size() == 1 && !StepPlan.HAPPY.equals(scenarios.get(0).name())) {
            out.println("Scenarios: " + scenarios.stream().map(sc -> sc.name() + " " + sc.verdict())
                    .collect(Collectors.joining(" · ")));
        }
        if (report.failure().isPresent()) {
            printFailure(report.failure().get());
        }
        printNext(watched, report.verdict());
        writeReport(report, watched.name());
        return printed;
    }

    /** What to clean up next: after a stop, a lost stage or a failed cleanup ({@code reported}; null: no report). */
    private void printNext(ExecutionWatcher.Watched watched, String reported) {
        if (stopped(watched.status())) {
            out.println("! The execution was " + watched.status() + (watched.inFlight() == null ? ""
                    : " in " + watched.inFlight()) + ": what it created may still be open. Clean up with ./uat.sh"
                    + " cleanup " + watched.name());
            return;
        }
        if (watched.stageLost()) {
            out.println("! A stage's own execution was stopped or failed, or its box failed after starting it, so"
                    + " this run's cleanup may have missed what that stage created. Clean up with ./uat.sh cleanup "
                    + watched.name());
        }
        if (RunReport.CLEANUP_FAILED.equals(reported)) {
            out.println("Next: ./uat.sh cleanup " + watched.name() + " (if it still fails, don't reuse this"
                    + " seller until Amazon Lending has looked at it)");
        }
    }

    /** Stopped or timed out: the run's own cleanup did not run. */
    private static boolean stopped(String status) {
        return ExecutionStatus.ABORTED.toString().equals(status) || ExecutionStatus.TIMED_OUT.toString().equals(status);
    }

    private RunReport report(ExecutionWatcher.Watched watched, Deployed stack, Map<String, Object> input,
            boolean cleanupOnly) {
        boolean afterError = !succeeded(watched.status());
        RunState state = Support.mapper().convertValue(watched.state(), RunState.class);
        boolean explained = state.results().stream().anyMatch(r -> r.isFailed() && !r.isCleanup())
                || watched.lambdaFailure() == null && state.results().stream().anyMatch(StepResult::isFailed);
        if (afterError && !explained) {
            ExecutionWatcher.Failure lambda = watched.lambdaFailure();
            state = state.withResult(lambda == null
                    ? new StepResult(Objects.requireNonNullElse(watched.inFlight(), "Run"), StepResult.FAILED, 0,
                            "execution " + watched.status(),
                            watched.stop() == null ? null : Support.iso(watched.stop()), null)
                    : new StepResult(lambda.name(), StepResult.FAILED, 0, lambda.message(), lambda.at(), null));
        }
        String endpoint = stack.setting("Endpoint");
        ReportMeta.Product product = new ReportMeta.Product(stack.setting("PartnerCode"), stack.setting("Marketplace"),
                stack.setting("ProductCode"), stack.setting("Currency"), endpoint, host(endpoint));
        ReportMeta.Execution execution = new ReportMeta.Execution(watched.name(), cleanupOnly,
                new ReportMeta.Execution.Period(watched.start(),
                        watched.stop() == null ? clock.instant() : watched.stop()),
                watched.arn(), input,
                TestCase.nameOf(Deployed.machineOf(watched.arn()), watched.name(), input).orElse(null));
        ReportMeta.Build build = new ReportMeta.Build(VERSION, ReportMeta.Build.sdkVersion(SdkVersion.class),
                Objects.requireNonNullElse(stack.setting("CodeKey"), ""));
        return RunReport.from(state, new ReportMeta(product, execution, build), afterError);
    }

    private void printCleanup(List<RunReport.Row> cleanup) {
        List<RunReport.Row> actions = cleanup.stream().filter(r -> r.name().startsWith(StepResult.CLEANUP_ACTION))
                .toList();
        if (!actions.isEmpty()) {
            List<RunReport.Row> results = cleanup.stream().filter(r -> StepPlan.CLEANUP.equals(r.name())
                    || StepPlan.CLEANUP_ONLY.equals(r.name())).toList();
            // As the report's Cleanup column: clean, or failed; neither when it ended before its own row.
            out.println("Cleanup: " + (results.isEmpty() ? "did not finish"
                    : results.stream().anyMatch(r -> StepResult.FAILED.equals(r.status())) ? "FAILED" : "clean"));
            actions.forEach(r -> out.println(String.format("  %s %-24s %s", ExecutionWatcher.mark(r.status()),
                    r.name().substring(StepResult.CLEANUP_ACTION.length()), r.message()).stripTrailing()));
        }
    }

    /** What a run from an id left: every open id, the commands that go on, and the one that cleans up. */
    private void printIdRun(IdRun run) {
        if (run.open().isEmpty()) {
            // As the report says it: a run that knows no id may still have made what it has no id for.
            out.println(run.stage().isEmpty() ? "Open now: nothing: the run made nothing and changed nothing of yours"
                    : "Open now: nothing: every id the run knows is ended");
        } else {
            out.println("Open now (nothing was cleaned up):");
            run.open().forEach(o -> out.println("  " + o.line()));
        }
        run.next().forEach(n -> out.println("Next: " + n));
        if (!run.cleanupCommand().isEmpty()) {
            out.println("Clean up: " + run.cleanupCommand());
        } else if (!run.open().isEmpty()) {
            out.println("Clean up: nothing cleanup can close: the offer ends when it expires, and "
                    + Domain.OFFER_NO_BLOCK + " (" + Domain.OFFER_REFUSED + ")");
        }
    }

    private void printFailure(RunReport.Row failure) {
        out.println("Failed at: " + failure.name() + "  " + failure.at());
        out.println("  " + failure.message());
        if (!failure.hint().isEmpty()) {
            out.println("  Hint: " + failure.hint());
        }
    }

    private void writeReport(RunReport report, String name) {
        Path pdf = reportsDir.resolve(name + ".pdf");
        boolean posix = reportsDir.getFileSystem().supportedFileAttributeViews().contains("posix");
        try {
            Files.createDirectories(reportsDir);
            ownerOnly(reportsDir, "rwx------", posix);
        } catch (IOException | RuntimeException e) {
            out.println("! Report not written (" + e.getClass().getSimpleName() + "): " + pdf);
            return;
        }
        // Each file on its own: report.json does not need the PDF to render.
        Path json = reportsDir.resolve(name + ".json");
        boolean jsonWritten = write(json, () -> Support.mapper().writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(report.json()), posix);
        if (write(pdf, () -> PdfReport.render(report), posix)) {
            out.println("Report: " + shown(pdf));
        } else if (jsonWritten) {
            out.println("Report data: " + shown(json));
        }
    }

    private interface Content {
        byte[] bytes() throws IOException;
    }

    private boolean write(Path file, Content content, boolean posix) {
        try {
            Files.write(file, content.bytes());
            ownerOnly(file, "rw-------", posix);
            return true;
        } catch (IOException | RuntimeException e) {
            out.println("! " + file.getFileName() + " not written (" + e + "): send Amazon Lending this line and the"
                    + " run name");
            return false;
        }
    }

    /**
     * {@code path} as typed from the folder uat.sh was started in ({@code uat.callerDir}, else the current one) when it
     * is under it, else in full.
     */
    static String shown(Path path) {
        Path here = Path.of(System.getProperty("uat.callerDir", "")).toAbsolutePath().normalize();
        Path full = path.toAbsolutePath().normalize();
        return full.startsWith(here) ? here.relativize(full).toString() : full.toString();
    }

    private static void ownerOnly(Path path, String permissions, boolean posix) throws IOException {
        if (posix) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        }
    }

    static String host(String endpoint) {
        try {
            return LPGEndpoint.valueOf(endpoint).getEndpoint().replaceFirst("^https?://", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** The report's verdict when the execution's status agrees with it, else FAILED. */
    static String verdict(String status, String reported) {
        boolean succeeded = succeeded(status);
        if (reported == null) {
            return succeeded ? "PASSED" : "FAILED";
        }
        boolean pass = RunReport.PASSED.equals(reported) || RunReport.CLEAN.equals(reported);
        return succeeded == pass ? reported : "FAILED";
    }

    private static boolean succeeded(String status) {
        return ExecutionStatus.SUCCEEDED.toString().equals(status);
    }

    Deployed deployed(UatConfig config) {
        Stack stack;
        try {
            stack = clients().cloudFormation().describeStacks(
                    DescribeStacksRequest.builder().stackName(config.stackName()).build()).stacks().get(0);
        } catch (CloudFormationException e) {
            if (e.getMessage() != null && e.getMessage().contains("does not exist")) {
                throw new IllegalArgumentException("Stack " + config.stackName() + " not found in "
                        + config.region() + ": run ./uat.sh deploy first");
            }
            throw e;
        }
        Map<String, String> outputs = new HashMap<>();
        stack.outputs().forEach(o -> outputs.put(o.outputKey(), o.outputValue()));
        if (!outputs.containsKey("StateMachineArn")) {
            throw new IllegalArgumentException("Stack " + config.stackName() + " has no StateMachineArn output; run"
                    + " ./uat.sh deploy first");
        }
        Map<String, String> machines = new LinkedHashMap<>();
        for (String machine : TestCase.MACHINES) {
            String arn = outputs.get(machine + Deployed.OUTPUT);
            if (arn == null) {
                throw new IllegalArgumentException("Stack " + config.stackName() + " has no " + machine + " test"
                        + " state machine (it predates it): before ./uat.sh deploy, let any running run end and clean"
                        + " up any failed, stopped or timed-out run with the uat.sh it was deployed with, as deploying"
                        + " replaces ConnectionTest-" + config.stackName() + " and its executions");
            }
            machines.put(machine, arn);
        }
        // A stack deployed before runs from an id has no FromId machine: every other command still works.
        Optional.ofNullable(outputs.get(TestCase.FROM_ID + Deployed.OUTPUT))
                .ifPresent(arn -> machines.put(TestCase.FROM_ID, arn));
        StackSettings local = config.settings();
        Map<String, String> settings = new LinkedHashMap<>(Map.of("PartnerCode", local.partnerCode(),
                "Marketplace", local.marketplace(), "ProductCode", local.productCode(), "Currency", local.currency(),
                "Endpoint", local.endpoint()));
        List<String> differ = new ArrayList<>();
        for (Parameter parameter : stack.parameters()) {
            String key = parameter.parameterKey();
            if ("CodeKey".equals(key)) {
                settings.put(key, parameter.parameterValue()); // the deployed jar, for the report; not in uat.config
                continue;
            }
            if (settings.containsKey(key) && parameter.parameterValue() != null) {
                if (!parameter.parameterValue().equals(settings.get(key))) {
                    differ.add(key);
                }
                settings.put(key, parameter.parameterValue());
            }
        }
        if (!differ.isEmpty()) {
            out.println("! uat.config differs from the deployed stack (" + String.join(", ", differ)
                    + "); the run and its report use the stack's. Run ./uat.sh deploy to apply uat.config.");
        }
        return new Deployed(config.stackName(), Collections.unmodifiableMap(machines), Map.copyOf(settings),
                stack.lastUpdatedTime());
    }

    /**
     * A deployed stack: its name, each test's state machine by its suffix (the stack's {@code <suffix>StateMachineArn}
     * outputs), its settings and when it was last updated.
     */
    record Deployed(String stack, Map<String, String> machines, Map<String, String> settings, Instant updated) {
        /** The output key of a test's state machine, after its suffix. */
        static final String OUTPUT = "StateMachineArn";

        /** {@code ConnectionTest-<stack>}, the stack's machines' common name. */
        String name() {
            return "ConnectionTest-" + stack;
        }

        String setting(String key) {
            return settings.get(key);
        }

        /** The ARN of the stack's test state machine {@code ConnectionTest-<stack>-<suffix>}. */
        String machine(String suffix) {
            return machines.get(suffix);
        }

        /** The suffix of the test state machine an execution ARN names, e.g. AccountLock, or empty. */
        static String machineOf(String executionArn) {
            String[] parts = Objects.requireNonNullElse(executionArn, "").split(":");
            String machine = parts.length > 1 ? parts[parts.length - 2] : "";
            return machine.substring(machine.lastIndexOf('-') + 1);
        }

        /** The ARN of an execution of one of this stack's tests' state machines, refusing any other. */
        String executionArn(String execution) {
            boolean ours = machines.values().stream().anyMatch(m -> execution.startsWith(
                    m.replace(":stateMachine:", ":execution:") + ":"));
            if (!ours) {
                throw new IllegalArgumentException(execution + " is not an execution of this stack's tests' state"
                        + " machines (" + name() + "-" + String.join(", -", machines.keySet()) + ")");
            }
            return execution;
        }
    }

    private static String json(Map<String, Object> input) {
        return Support.mapper().valueToTree(input).toString();
    }
}
