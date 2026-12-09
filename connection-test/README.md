# LPG connection test

Runs the Lending Partner Gateway (LPG) test lifecycle from **your own AWS account**, against an LPG test endpoint, with your credentials, and cleans up after itself so your test sellers can be reused: offer → application → (account lock) → credit approval → loan → (repayment schedule) → loan-data report → cleanup. It can also run one stage at a time from your own offer, application, credit approval or loan id; such a run cleans nothing up (see "Running one stage from your own LPG id"). Every run ends with a PDF and JSON report on your machine, which you can attach to your onboarding ticket.

## What a run proves, and what it does not

A green run shows, for the partner code, product and test endpoint it ran on, that:

- LPG accepted your IAM user's keys, role, API key and allowlisting (the first step checks them before anything is created);
- LPG accepted a create signed and encrypted with your keys (the test endpoint's own offer create);
- these partner calls worked for your product: receive, approve and reject an application; create the credit approval and the loan; the repayment schedule (the `repayments` test); loan-data reporting (unless skipped); confirm the account lock (the lock tests); and closing everything, read back closed;
- run from your own 3PAR offer id, the 3PAR calls too: the approval with automated repayments (when LPG confirms the application itself, the report says "as LPG confirmed it on approval"), and, with `run repayments <loan id>`, the 3PAR schedule upload and the read of Amazon-collected repayments ("none yet" on the test endpoint).

It is evidence for your pre-UAT, not UAT itself. It does **not** test:

- the production pass (the tool calls test endpoints only, and refuses production);
- your own integration: the calls are made by this tool's code with your credentials, not by your system;
- your production offer submission: a test makes its offer through a create call only the test endpoint has, not the way your system submits offers to LPG. Running from one of your own offer ids (see "Running one stage from your own LPG id") covers your offer;
- your own confirm or lock-and-confirm call: a test confirms the application, and locks the account, as the seller would;
- approve with pending seller action;
- product rules the test endpoint may not enforce: a green run there does not show production would accept the same request;
- your product's amount and term limits, which the test cannot read (set terms your product allows: [`docs/products.md`](docs/products.md));
- products whose test endpoint keeps status only (no amounts or rates), which cannot create a credit approval or loan here;
- the EU test endpoint, and JP and AU (`AP_TEST`), end to end (not yet verified with this tool);
- products priced by a repayment rate: the repayment-rate rules and loan-data reporting for rate-priced products have not been verified end to end with this tool (see "Your product");
- Seller Central (offer display, redirect and landing page, application journey, account-lock consent);
- notifications (SNS) to your topic, SP-API calls, credit approval and loan updates after they are created, portfolio and credit-approval data reporting, bank account verification, key rotation, refinance or multi-product offers.

A test's report ends with the onboarding checks and which of them the run covered.

## Prerequisites

- **AWS CLI v2**, signed in to the account you deploy into (see "Signing in to AWS").
- **JDK 17** and **Maven 3.9+**: the tool is built from source. The first build downloads the LPG Java SDK and the other libraries from Maven Central (about 75 MB).
- **bash**: Linux, macOS, or WSL on Windows.
- **Permissions to deploy**: CloudFormation, IAM role creation (`CAPABILITY_IAM`), Lambda, Step Functions, Secrets Manager, KMS, S3, CloudWatch Logs and alarms. Without an administrator role, use the policies in [`docs/`](docs/) (see "Security"): the deployer policy deploys and the run policy runs, so a person who does both needs both.
- From your Amazon Lending onboarding: partner code, product code and currency; the role ARN you gave Amazon Lending, which it allowlisted for your partner code, and the access keys of an IAM user in your AWS account that may assume it (see "Security"); the API key; your signing and encryption private keys and Amazon's public keys with their key ids; and 1–5 **test merchant tokens** (one per test seller) issued for your partner code and the test endpoint. They all go in one secret file (see "The secret file").
- Test sellers need a **deposit method for the marketplace** for runs with `accountLockRequired=true`. Ask Amazon Lending if unsure.
- **Test sellers for this tool only.** Don't use them for your own testing at the same time: cleanup knows only what the tool created. One run per seller at a time: `./uat.sh run` refuses to start while another run on the same `merchantIndex` is running.

## Quick start

```bash
cp uat.config.example uat.config          # fill in the six required settings
install -m 600 secret.json.example secret.json   # readable by you only; fill in every field
./uat.sh check                            # builds the tool, validates both files; prints no secret value
./uat.sh deploy                           # uploads the jar, deploys the stack, loads the secret file
./uat.sh run                              # runs the happy test and waits; prints each step and the verdict
```

`./uat.sh run` runs on the first merchant token; `merchantIndex=N` picks another (see "Run options").

`deploy` loads the secret file, so `./uat.sh secret` is only needed after you change it. `run` prints the execution's name and console link when it starts (`✔ Started happy-…`); Ctrl-C stops the waiting, not the run, and `./uat.sh report <execution>` picks it up again. To stop a run, stop its test's execution in the Step Functions console, then run `./uat.sh cleanup <execution>`.

`./uat.sh run <test>` runs one test: `happy`, `account-lock`, `account-lock-full`, `repayments`, `reject`, `abandon` or `all` (`./uat.sh help run`, or `./uat.sh run --help`, lists them with the run options; neither needs `uat.config`).

A green run takes about **2 minutes**, `all` with repayments about 4. The report is written to `reports/<execution>.pdf` and `.json`.

## Signing in to AWS

`uat.sh` uses your normal AWS CLI credentials, and the tool's Java code uses the same default credential chain:

- **AWS IAM Identity Center (SSO):** `aws sso login --profile X`, then set `awsProfile=X` in `uat.config` (or `export AWS_PROFILE=X`).
- **A named profile** with keys or a role: set `awsProfile`.
- **Environment credentials** (`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN`): leave `awsProfile` empty.

`awsProfile` wins over an `AWS_PROFILE` already set. `./uat.sh check` shows the account it will use. When credentials expire, sign in again; nothing in the stack needs to change.

## uat.config

`uat.config` holds plain `key=value` lines and comments; `check` refuses any other line and any unknown key. Six settings are required:

| Key | Stack parameter | Meaning |
|---|---|---|
| `partnerCode`, `productCode` | `PartnerCode`, `ProductCode` | the product under test, from your onboarding |
| `currency` | `Currency` | the product's ISO currency, e.g. `USD`; it is not derived from the marketplace |
| `marketplace` | `Marketplace` | the marketplace as LPG names it, e.g. `US` (`UK`, not `GB`); it picks the test endpoint |
| `region` | | the AWS region to deploy the stack in: any region you choose, whatever the marketplace |
| `secretFile` | | your secret file (see "The secret file"); a relative path is read from `uat.config`'s folder, and `~` is not expanded |

The marketplace picks the endpoint: US, CA, MX → `NA_TEST`; UK, DE, FR, IT, ES, NL, BE, AE, SA, EG, IN → `EU_TEST`; JP, AU → `AP_TEST` (the LPG documentation's "Development" endpoints). `./uat.sh check` says which endpoint it picked and why.

When a change takes effect: a key with a stack parameter (in this table and in "Stack settings") on the next `./uat.sh deploy`; the product settings below and `awsProfile` on the next run; a change to the secret file once `./uat.sh secret` (or `deploy`) loads it.

### Your product

Optional settings describe your product; every run uses them, and a run option of the same name wins for one run. [`docs/products.md`](docs/products.md) has the details, including which values a run from your own id takes instead:

```properties
# How your product is priced: APR (default) or REPAYMENT_RATE (if LPG asks your product for a repayment rate, e.g.
# a merchant cash advance or flexible funding line).
pricing=APR
# The repayment rate, as a fraction: only with pricing=REPAYMENT_RATE.
#repaymentRate=0.10
#amount=10000
#apr=0.12
#term=12
#termUnit=MONTH
#processingFee=0
```

If your product uses automated repayments (3PAR), the full tests prove the non-3PAR path (the same product without 3PAR); run from your own 3PAR offer id for the 3PAR path. A test's own offer cannot require automated repayments, so if LPG refuses an approval for lacking them, the card says to run from your 3PAR offer's id.

### Stack settings

Everything else is an optional override. `uat.config.example` shows each one commented out with its default; remove the `#` to change it:

| Key | Stack parameter | Default | Meaning |
|---|---|---|---|
| `stackName` | | `lpg-uat-runner` | it must start with `lpg-uat-runner` and have at most 44 characters (letters, digits and `-`), not contain `-Stage-` and not end in `-Stage` |
| `awsProfile` | | your default credentials | the AWS CLI profile |
| `lambdaMemoryMb` | `LambdaMemoryMb` | 512 | 512, 1024, 2048 or 3008; new AWS accounts may only allow 512 |
| `permissionsBoundaryArn` | `PermissionsBoundaryArn` | none | the boundary for the stack's roles, needed with `docs/deployer-policy.json` (see "Security") |
| `alarmTopicArn` | `AlarmTopicArn` | none | an SNS topic the stack's three alarms notify when a test or cleanup fails, times out or is stopped, and when a run from an id fails (a refused id included) |
| `secretName` | `SecretName` | `lpg-uat-runner/credentials` | the secret the stack creates; it must start with `lpg-uat-runner`, and a second stack in the account needs its own |
| `endpoint` | `Endpoint` | from `marketplace` | only for a marketplace the list above does not name, and only when Amazon Lending gives you one: `NA_TEST`, `EU_TEST` or `AP_TEST`; production is refused. When it repeats the marketplace's choice, `check` says to delete the line |
| | `CodeBucket`, `CodeKey` | set by `deploy` | where the Lambda jar is |
| | `CodeObjectVersion` | none | the jar's version in a versioned bucket, for a console deploy only: `deploy` does not set it, and CloudFormation keeps an earlier value, so clear it in the console before you switch a stack to `./uat.sh deploy` |

## The secret file

Your credentials, keys and merchant tokens go in one JSON file, never in `uat.config`. `./uat.sh secret` (and `deploy`) loads it into the stack's secret in AWS Secrets Manager, where only the runner reads it. The exact format is in [`docs/secret-file.md`](docs/secret-file.md); `secret.json.example` shows its shape.

| Field | Required | What it holds |
|---|---|---|
| `awsAccessKey`, `awsSecretKey` | yes | your IAM user's access keys; the tool uses them to assume `roleArn` |
| `roleArn` | yes | the role ARN you gave Amazon Lending, which it allowlisted for your partner code |
| `apiKey` | yes | your API key |
| `signingPrivateKey`, `signingKeyId` | yes | your signing private key (PEM, PKCS#8) and its key id |
| `encryptionPrivateKey`, `encryptionKeyId` | yes | your encryption private key (PEM, PKCS#8) and its key id |
| `amazonSigningPublicKey`, `amazonSigningKeyId` | yes | Amazon's signing public key (PEM, X.509) and its key id |
| `amazonEncryptionPublicKey`, `amazonEncryptionKeyId` | yes | Amazon's encryption public key (PEM, X.509) and its key id |
| `merchantTokens` | yes | a JSON array of 1–5 test merchant tokens, each once; `merchantIndex=N` picks the Nth, from 0 |
| `sessionName` | no | the role session name, 2–64 letters, digits or `,.@_-` (default `lpg-uat-runner`) |

- Every value is a JSON string, except `merchantTokens`, an array of strings. Any other field is refused, and so is a value still holding the example's `<...>` text.
- A key is the whole PEM, from its `-----BEGIN` line to its `-----END` line, with each line break written as `\n`: `awk 'NF {printf "%s\\n", $0}' key.pem` prints a PEM file that way, ready to paste between the quotes (or use `./uat.sh secret --prompt`, which takes the PEM as it is). Private keys are PKCS#8 (`-----BEGIN PRIVATE KEY-----`; convert a PKCS#1 key with `openssl pkcs8 -topk8 -nocrypt -in key.pem -out key-pkcs8.pem`), public keys X.509 (`-----BEGIN PUBLIC KEY-----`; convert a PKCS#1 one with `openssl rsa -RSAPublicKey_in -in key.pem -pubout -out key-x509.pem`).
- `./uat.sh check` validates the file as the runner will read it and names a problem by its field, never by its value. It warns when other users can read the file.
- Instead of a file: `./uat.sh secret --prompt` asks for each field with echo off (a PEM line by line, the optional `sessionName`, then the merchant tokens), and `./uat.sh secret --from-arn <arn>` copies another Secrets Manager secret in the same format, through pipes only (it needs read access to that secret, which `docs/deployer-policy.json` does not grant). To keep the keys only in Secrets Manager: run `SKIP_SECRET=1 ./uat.sh deploy` (it needs no secret file), then load the stack's secret with `./uat.sh secret --prompt` or `--from-arn <arn>`, and deploy with `SKIP_SECRET=1` from then on. Keep the `secretFile=` line in `uat.config` (the file it names need not exist), and delete an old secret file, or keep it up to date: `run` and `sellers` read its tokens whenever it exists.
- Every form of `secret` checks the whole secret first, and leaves the stack's secret unchanged if a field is missing or malformed. Nobody but the runner can read the secret back, so it is always loaded whole: run `./uat.sh secret` again after changing any field.

## Commands

| Command | What it does |
|---|---|
| `./uat.sh check` | validates `uat.config` and the secret file (naming a problem, never a value); shows your AWS account and the endpoint (`SKIP_SECRET=1` needs no secret file) |
| `./uat.sh deploy` | builds, uploads the Lambda jar, deploys or updates the stack; loads the secret file (`SKIP_SECRET=1` leaves the stack's secret alone, and then needs no secret file) |
| `./uat.sh secret [--prompt \| --from-arn <arn>]` | loads the stack's secret from the secret file, from your typing, or from another secret |
| `./uat.sh run [test] [key=value ...]` | runs a test (default `happy`) and waits; see "Tests" and "Run options" |
| `./uat.sh run [reject\|abandon\|repayments] <LPG id> [merchantIndex=N] [key=value ...] [--yes]` | runs the one stage that goes on from your own resource, after showing what it will change; see "Running one stage from your own LPG id" |
| `./uat.sh run offer [merchantIndex=N] [key=value ...]` | makes a new offer to go on from (it expires after 7 days) |
| `./uat.sh help run` | lists the tests and the run options |
| `./uat.sh sellers [--unassigned]`, `./uat.sh seller <N>` | each test seller: clean, busy or NEEDS CLEANUP, with what is open; see "Test sellers" |
| `./uat.sh cleanup <execution> [--yes]` | cleans up what a failed or stopped run left (name or ARN; give the ARN when two tests have an execution of that name) |
| `./uat.sh cleanup seller <N> [--yes]` | cleans up what this tool knows is open on seller N; an offer with no application is listed as not closed (no cleanup can close it) |
| `./uat.sh cleanup <LPG id> [--yes]` | closes one of your resources |
| `./uat.sh report <execution>` | waits for an execution (one started in the console too), then prints and writes its report |
| `./uat.sh destroy` | deletes the stack, then asks about each resource it kept |

`deploy` and `secret` refuse while an execution is running, as `destroy` does: a new jar, setting or secret would change its later steps.

Exit codes: 0 passed or clean (or you answered no to a question: nothing was changed), 1 failed (for `sellers` and `seller`: an execution could not be read; for `cleanup seller`: something may be left open, or could not be read), 2 a usage, setup or AWS error (an unknown option, no stack, expired credentials, an id the plan refuses, a question with no terminal to answer it, except `destroy`'s, which then deletes nothing and exits 0), 3 still running when the wait ended, after 40 minutes or because an AWS call failed while waiting (the execution goes on: `./uat.sh report <execution>` follows it and writes its report); a failed AWS CLI call in `deploy` or `destroy` can also exit with the AWS CLI's own code. A run from an id that the stage refuses once started ("changed since the plan") is a failed run: 1. `sellers` and `seller <N>` exit 0 whatever state a seller is in: to gate a script on a clean seller, look for `NEEDS CLEANUP` or `busy` in `./uat.sh seller <N>`'s output. None of the commands prints a token or a secret value.

Commands that ask first take `--yes` for scripts and CI: `run <LPG id>`, `cleanup seller <N>`, `cleanup <LPG id>`, and `cleanup <execution>` when that execution is a run from an id. `secret --prompt` needs a terminal, and `destroy` always asks; everything else works in scripts and CI.

### Deploying from the console instead

Build with `mvn -B package`, upload `target/uat-runner-lambda.jar` to a private S3 bucket in the stack's region whose name starts with `lpg-uat-runner-`, then create a stack from `template/uat-runner.yaml` in the CloudFormation console with the parameters above (`CodeBucket` and `CodeKey` point at the jar; type a `SecretName`, which the template has no default for; `LambdaMemoryMb` defaults to 512, as `uat.config` does) and acknowledge IAM resource creation. Name the stack with the `lpg-uat-runner` prefix and set that name and its region as `stackName` and `region` in `uat.config`: `secret` and `report` find the stack by them. Then load the secret with `./uat.sh secret` (or `--prompt`, or `--from-arn <arn>`, so no file is needed; later `deploy`s then take `SKIP_SECRET=1`). Start executions of a test's state machine, `ConnectionTest-<stackName>-<Test>` (see "Tests"; not of the `-Stage-<Stage>` machines, which the tests start themselves), with `{}` or run options; `./uat.sh report <execution>` builds the report of a console run.

## Tests

Each test is its own state machine, `ConnectionTest-<stackName>-<Test>`, that runs Preflight, its stages and Clean up. A stage with its steps is a state machine too, `ConnectionTest-<stackName>-Stage-<Stage>` (Offer, Application, AccountLock, CreditApproval, Loan, Repayments, Reporting), shared by the tests that run it; in an execution, select a stage's box to open its run. A test's diagram reads top to bottom: each stage's box, then its `Check <stage>` choice (a failure goes through `<stage> failed` to `Clean up`); a choice that picks the way on asks a question (`Account lock needed?`, `Include repayments?`, and in `all`, `Reject or abandon?` and `Next scenario?`).

| `./uat.sh run <test>` | State machine | What it runs |
|---|---|---|
| `happy` (the default) | `-Happy` | offer, application, credit approval, loan, reporting, cleanup; takes `accountLockRequired` and `includeRepayments` |
| `account-lock` | `-AccountLock` | offer, an application approved with an account lock, the lock confirmed, cleanup: no credit approval or loan, which its report shows as NOT RUN; refuses `includeRepayments`, `skipReporting` and a `failAfterStep`/`loseAnswerAfterStep` after the lock |
| `account-lock-full` | `-Happy` | `happy` with `accountLockRequired=true` |
| `repayments` | `-Happy` | `happy` with `includeRepayments=true` |
| `reject`, `abandon` | `-Reject`, `-Abandon` | offer, application rejected by you or withdrawn by the seller, cleanup |
| `all` | `-All` | happy, reject and abandon in turn on one seller, each cleaned up before the next; it stops after a scenario that fails, and its report covers all three |
| (`./uat.sh cleanup`) | `-CleanupOnly` | cleans up a run's ids, or one resource |
| (`./uat.sh run <LPG id>`) | `-FromId` | the one stage that goes on from your id; no cleanup |

Without a test, `scenario` picks it: `./uat.sh run scenario=all accountLockRequired=true` runs `all`. A test's state machine sets its own options over its input (for example `-AccountLock` always asks for the lock), so starting it in the console with `{}` runs that test. The report names the test (`test` in the JSON).

`./uat.sh run` names each run after its test and the time (`happy-20261111-120000`, `account-lock-full-…`, `all-…`; a cleanup `cleanup-…`, a run from an id `id-…`). A stage's run is named `<execution>-<test>-<stage>` (in `all`, `<execution>-all-<stage>-<scenario>`), so an execution name may have at most 55 characters: a test started in the console with a longer name stops in its first state, `Check run name`, before anything runs (the console's own names and the CLI's fit). A stage started on its own, not by a test, fails at once and names the tests to start. A stage that runs over 10 minutes fails its box, and its test cleans up what it knows of; the CLI then says to run `./uat.sh cleanup <execution>`, which also finds what that stage made.

Stop a test, not one of its stages: a stage stopped on its own hands its test the state from before it, so the test's cleanup can miss what the stage made; the CLI then says to run `./uat.sh cleanup <execution>`, which takes those ids from the stage's history.

Each stage's steps, in order (a test starts with `Preflight`; these are the names `failAfterStep` takes):

| Stage | Steps |
|---|---|
| Offer | CreateOffer, InquireOffer |
| Application | CreateApplication, ReceiveApplication, then: ApproveApplication and ConfirmApplication (happy); ApproveApplication only, when the account lock is next; RejectApplication, VerifyRejected (reject); AbandonApplication, VerifyAbandoned (abandon) |
| Account lock | LockAccountAndConfirm, ConfirmAccountLock |
| Credit approval | CreateCreditApproval |
| Loan | CreateLoan |
| Repayments | CreateRepaymentSchedule, PayInstallment, VerifyRepaymentSchedule, GetRepaymentDetail |
| Reporting | ReportLoanData |

## Run options

`./uat.sh run [test] key=value ...` (or an execution input in the console; `{}` uses the defaults). `pricing`, `amount`, `apr`, `repaymentRate`, `term`, `termUnit` and `processingFee` may also be set in `uat.config`, which every run then uses. `./uat.sh run` refuses an unknown key, a value of the wrong kind, an option the test sets to another value, or an option the chosen test or scenario never reaches, before anything starts, and the message says why. A console start is checked by the runner for keys, values and options the scenario never reaches; the per-test checks are the CLI's alone, so in the console an option the test never reaches is ignored, and one the test sets is overridden by the test. Flags are exactly `true` or `false`.

| Key | Default | Notes |
|---|---|---|
| `pricing` | APR | APR or REPAYMENT_RATE (see "Your product"); a run from an id is priced as your resource is |
| `amount` | 10000 | offer, application, credit approval and loan |
| `apr` | 0.12 | a fraction above 0 and below 1: 0.12 means 12% |
| `repaymentRate` | 0.1 | only with `pricing=REPAYMENT_RATE`: a fraction above 0 and below 1 |
| `term`, `termUnit` | 12, MONTH | `termUnit` is DAY, WEEK or MONTH |
| `processingFee` | 0 | the credit approval's fee (see [`docs/products.md`](docs/products.md)) |
| `offerExpiryDays` | 7 | 1–30; the tool cannot close an unused offer (there is no partner API for it), so it stays open until it expires; a new run can still make its own offer (if LPG refuses it for your product, use another seller until this one reads ended) |
| `accountLockRequired` | false | true takes the account-lock branch |
| `accountChangeRequired` | false | sent with the approval; happy path only |
| `merchantIndex` | 0 | which of the secret's `merchantTokens` to use (0 is the first) |
| `skipPreflight` | false | skips the first access check |
| `skipReporting` | false | skips the loan-data report |
| `includeRepayments` | false | after the loan: upload a repayment schedule, report installment 1 paid (not on a 3PAR loan), read it back, and list Amazon-collected repayments; needs `termUnit=MONTH`; happy path only; refused with `pricing=REPAYMENT_RATE` |
| `scenario` | happy | `happy`; `reject` (the lender rejects the application, and the tool checks that the offer can then no longer be used); `abandon` (the seller withdraws it); or `all`: the three in turn on the same seller, each cleaned up before the next. `accountLockRequired`, `accountChangeRequired` and `includeRepayments` apply to the happy path only |
| `failAfterStep` | none | **testing the failure path**: fails the run right after the named step succeeds, so its cleanup can be seen; the step must be one the run reaches (see the stage table under "Tests") |
| `loseAnswerAfterStep` | none | **testing recovery**: like `failAfterStep` for a step that creates something (CreateOffer, CreateApplication, LockAccountAndConfirm, CreateCreditApproval, CreateLoan, CreateRepaymentSchedule), and its id is dropped too, as when an answer is lost: cleanup must find the resource itself |

## Running one stage from your own LPG id

When your own integration has made an offer, application, credit approval or loan on the test endpoint, the tool can run the next LPG call on it. If the resource is on one of the secret's test sellers, pass that seller's `merchantIndex`, so the tool counts the seller as busy while it runs and lists what is left open on it:

```bash
./uat.sh run <LPG id> merchantIndex=1            # the stage that goes on from your resource
./uat.sh run reject <offer or application id>    # or abandon: end it instead
./uat.sh run repayments <loan id>                # the repayment steps instead of the loan-data report
./uat.sh run offer merchantIndex=1               # no id yet: a new offer to go on from
```

Each run moves your resource one stage on and ends with **Next**, the command for the next stage, with the next id in it. A whole chain on the first test seller (`merchantIndex=0`), each id taken from the run before's Next:

```bash
./uat.sh run offer merchantIndex=0                              # Offer: a new offer, OPEN -> INQUIRED
./uat.sh run <offer id> merchantIndex=0                         # Application: created, received, approved, confirmed
./uat.sh run <application id> merchantIndex=0                   # Credit approval (or the account lock first, if your product needs one)
./uat.sh run <credit approval id> merchantIndex=0               # Loan
./uat.sh run repayments <loan id> merchantIndex=0               # Repayments
./uat.sh run <loan id> merchantIndex=0                          # Reporting
./uat.sh cleanup <loan id> --yes                                # closes the loan and its credit approval
./uat.sh seller 0                                               # clean
```

A loan takes both `run repayments` and `run <loan id>`, in either order; a second report on the same loan can be refused as overlapping the first (each starts on the loan's first day), so make a new loan to report again (after a report, Next still offers `run <loan id>`).

Give the id LPG returned to your integration (it names its type and marketplace: `amzn1.lending.<type>.<marketplace>.<id>`), from the stack's marketplace. The tool does not check which seller an id is on: give the `merchantIndex` of the token your integration used, and keep the order of `merchantTokens` in the secret, as the seller view goes by that number. The tool reads the id, and from its status picks one stage:

| Your id and its status | Stage that runs | Done by you (passed through) |
|---|---|---|
| none (`run offer`) | Offer | – |
| offer OPEN | Offer | CreateOffer |
| offer INQUIRED | Application | – |
| application CREATED | Application | CreateApplication |
| application RECEIVED | Application | CreateApplication, ReceiveApplication |
| application APPROVED, no account lock | Application | CreateApplication, ReceiveApplication, ApproveApplication |
| application APPROVED, account lock required | Account lock | – |
| application CONFIRMED, account lock LOCKED | Account lock | LockAccountAndConfirm |
| application CONFIRMED, account lock PARTNER_CONFIRMED (or no lock) | Credit approval | – |
| credit approval ACTIVE | Loan | – |
| loan ACTIVE | Reporting (`run repayments`: Repayments) | – |

`run reject` and `run abandon` go on from an offer INQUIRED or an application CREATED or RECEIVED that names its offer. From an offer, the Application stage creates and receives the application, then rejects (or abandons) it, and checks that the offer can no longer be used: nothing is left open. An OPEN offer is refused ("your offer is OPEN; a reject run needs it INQUIRED: ./uat.sh run <offer id> inquires it first"), as LPG takes an application only on an INQUIRED offer. `run repayments` goes on only from a loan whose term is in months, and not one priced by a repayment rate. On a 3PAR loan, `run repayments` uploads the schedule and sends no payment (Amazon collects), then shows what Amazon has collected: "none yet" passes on the test endpoint. A run from an id takes the terms (`amount=`, `apr=`, …) as `key=value`, and its values come from your resource: see [`docs/products.md`](docs/products.md). Anything else is refused before anything changes, and the message says what to give instead: for example the credit approval's id for a CLOSED application, the application's id for an APPLIED offer, a new offer for an expired one. An account lock or repayment schedule id, an id from another marketplace or product than the stack's, an id LPG does not find, and `all` are refused too. An id not in LPG's form is refused without being shown.

What happens, in order:

1. **The plan.** The tool reads your id and changes nothing (a few seconds). It prints `Detected: <type> <status> -> <stage>` (with the scenario and the steps done by you, e.g. `Detected: offer INQUIRED -> the application stage (reject)`), the Terms line, and every change the stage will make to your resources, for example "your application will go RECEIVED -> CONFIRMED", or "a credit approval is created for your application, and LPG closes the application (CONFIRMED -> CLOSED) when it is".
2. **The question.** `Go ahead? [y/N]`. A no prints "Not run: nothing was changed" and exits 0. With no terminal to answer, it exits 2 and says to pass `--yes`, which skips the question (for CI).
3. **The run.** It checks the seller again, then runs the stage, telling it the stage the plan showed (`expectStage`). If your resource moved since the plan, so another stage would run, the run refuses ("changed since the plan"), nothing runs, and it exits 1: run the command again to see the new plan. With `--yes` the plan still comes first, so a script never runs a stage it did not plan.
4. **Nothing is cleaned up**: it is your resource. The CLI and the report end with **Open now** (what is open, yours marked), **Next** (the command that goes on from here) and **Clean up** (the command that closes it all). `./uat.sh cleanup <execution>` lists every id it would close and asks first. An offer can't be closed by any partner call: it ends when it expires (`offerExpiryDays`, 7 by default). `sellers` lists an OPEN or INQUIRED offer, with its expiry date when LPG gives one, until it reads ended, and doesn't count it as NEEDS CLEANUP: a new run on the same seller can still make its own offer (if LPG refuses it for your product, use another seller until this one reads ended; a product may keep an inquired offer open past its date).

With `merchantIndex`, the one-run-per-seller check applies. Without it, the run refuses while any run is going on the stack, and blocks every seller while it runs; `./uat.sh sellers --unassigned` lists such runs afterwards.

**From the console:** start an execution of `ConnectionTest-<stackName>-FromId` with `{"id": "<your LPG id>"}`, adding `"scenario": "reject"` or `"abandon"`, `"repayments": true` or `"merchantIndex": N` as needed, and `{}` for a new offer. The console asks no question: start it first with `"planOnly": true` to see the plan without changing anything, then start it again with `"expectStage": "<the stage the plan named>"` (Offer, Application, AccountLock, CreditApproval, Loan, Repayments or Reporting), so it refuses if your resource has moved on. `./uat.sh report <execution>` then writes its report.

## Test sellers

Each test seller (a merchant token, by its `merchantIndex`) must be clean before a run. The tool keeps no list of its own: it reads this stack's executions of the last 90 days (as long as Step Functions keeps them) and asks LPG for each open id's status now.

| Command | What it shows or does |
|---|---|
| `./uat.sh sellers` | each seller: clean, busy (a run is going on it) or NEEDS CLEANUP, with its last run and the ids left open |
| `./uat.sh sellers --unassigned` | the runs from an id that were given no `merchantIndex` |
| `./uat.sh seller <N>` | seller N's runs, newest first, and what each left open (N is the `merchantIndex`: 0 is the first token) |
| `./uat.sh cleanup seller <N> [--yes]` | lists what is open on seller N, asks, then cleans up after each run that left it; an offer with no application is listed apart, as not closed |
| `./uat.sh cleanup <LPG id> [--yes]` | says what it will close, asks, then closes it: a loan, then its credit approval; an application is abandoned and its account lock unlocked; an offer's application, if it has one, is abandoned. An offer with no application is left to expire |

An OPEN or INQUIRED offer is listed, with its expiry date when LPG gives one ("offer … INQUIRED, expires 2026-12-11; a new run can still make its own offer"), until it reads ended; it doesn't make the seller NEEDS CLEANUP. (If LPG refuses a new run's offer on that seller for your product, use another seller until the offer reads ended: a product may keep an inquired offer open past its date.) A run whose offer call got no answer is listed the same way ("id-… FAILED: an offer may exist (id not recorded); a new run can still make its own offer"), until its offer would have expired.

Every listing says "Only resources created by this tool on this stack (or given to a run from an id) are shown." That means: what this stack's executions made in the last 90 days, and the ids you gave to `run <LPG id>`. A resource your own integration made and never gave to the tool, or one made from another stack or account, is not shown, so a seller listed clean can still hold it. `cleanup seller` and `cleanup <LPG id>` refuse while a cleanup is running (and `cleanup <LPG id>` while any run is going on the stack, as an id names no seller), and check again after their question. `run` refuses only a seller that is busy, not one that NEEDS CLEANUP: check `./uat.sh seller <N>` before you reuse one. To read each id's status, `sellers` starts a plan-only execution of `-FromId` (named `read-…`), which only reads; a failed one notifies the FromId alarm.

## The report

When an execution ends, `run`, `cleanup` and `report` build its report on your machine from the execution's result, and write `reports/<execution>.pdf` and `reports/<execution>.json` in the folder that holds `uat.sh`, readable by you only (the path `run` prints is relative to the folder you started `uat.sh` from). Nothing is stored in AWS. A report holds ids, statuses and error messages only: no credentials, keys, merchant tokens or request bodies.

- **The band** at the top: the verdict (`PASSED`, `FAILED` or `CLEANUP FAILED`; for a cleanup run `CLEAN` or `CLEANUP FAILED`), the run's count ("10 of 10 planned steps passed · 1 of 1 scenarios" for a happy run), and the test endpoint it ran against.
- **What to do next**: one card per problem, with a plain title, **How to fix**, the error (message, HTTP status and request id), the step, the resource id and the time. A failure you asked for (`failAfterStep`, `loseAnswerAfterStep`) gets one line instead. Each card's tag says whose move it is:

  | Tag | Meaning |
  |---|---|
  | Your setup | the secret's keys or fields, the IAM user or role, the API key or allowlisting, or a setting such as `productCode`: fix it, then rerun |
  | Your data | LPG refused the request for what it said, or for the state of a resource it names: check that the seller holds nothing open from earlier testing (`./uat.sh seller <N>`), or use another seller, then rerun |
  | Amazon side | the test endpoint failed or did not answer in time: rerun; if it fails the same way again, send Amazon Lending the request id and time |
  | Cleanup needed | something the run created may still be open: the card gives the `./uat.sh cleanup` command; check it ends CLEAN before you reuse the seller |
  | Needs a look | none of the rules matched: send Amazon Lending the run name, the step, the time and the request id |

- **A card that names a setting.** When LPG refuses a value the run sent, the card is tagged Your setup and names the key, for example "LPG refused the apr this run sent for your product: set apr= in uat.config (or give it on the run) to a value your product allows, then rerun". A product setting needs no deploy; the Terms line shows what was sent and from where.
- **Terms**: each value the run sent (amount, APR, repayment rate, term, fee) and where it came from: `run option`, `uat.config`, `your offer` (or `your application`, `your credit approval`, `your loan`) or `default`; `automated repayments` at the end when your resource is 3PAR. A run from an id prints the same line in its plan, before it asks.
- **Each scenario**: its steps grouped by stage, with NOT RUN rows for the steps a failure skipped and the scenario's Clean up row; each resource's cleanup (what was done, before → after, and how it read afterwards).
- **A run from an id** has, instead of the scenarios: "Your starting point", "What ran" (the steps done by you marked), "Changes to your resources", "Open now", "Next" and "Clean up".
- **What this run proves** (tests only), then Appendix A (the run's details: execution ARN, account, region, input, the tool and SDK versions, the deployed jar) and, for a test, Appendix B (the onboarding checks, each COVERED, PARTLY RUN, NOT RUN or FAILED in this run, or DONE BY LPG when LPG confirmed the application on approval, so the run's confirm call was not made).

`report.json` holds the same content for machines (`schemaVersion` 3): `problems[]` for the cards and, for a run from an id, `idRun`, `open`, `next` and `cleanupCommand`.

A test is `PASSED` only when every planned scenario ran and cleaned up; a run from an id, which cleans nothing up, when no step failed. A `FAILED` run with no Cleanup needed card cleaned up after itself, and its seller can be reused, unless `run` also printed "A stage's own execution was stopped or failed …": then run the `./uat.sh cleanup <execution>` it names first. A run that was stopped or timed out is `FAILED` too, with a Cleanup needed card saying that its cleanup did not run.

## Troubleshooting

| You see | Do this |
|---|---|
| `No AWS credentials` | sign in again, or set `awsProfile` (see "Signing in to AWS") |
| `AWS call failed: ... security token ... invalid` or `... expired` (with "Sign in to AWS again") | your AWS sign-in expired or is not the one you meant: sign in again, or set `awsProfile`, then re-run |
| `AWS call failed: ... AccessDenied ...` | your AWS identity lacks a permission: it needs [`docs/run-policy.json`](docs/run-policy.json) to run, or the deployer policy to deploy |
| every test fails at its first stage with AccessDenied, after an upgrade | with `permissionsBoundaryArn`: update the boundary policy (see "Security"), then rerun |
| `Stack ... not found ...: run ./uat.sh deploy first` | deploy, or check `stackName` and `region` |
| `... has no FromId state machine (it predates runs from an id)` | `./uat.sh deploy` (see "Upgrading a stack") |
| `Secret ... has no value yet` (in the first step) | load the secret: `./uat.sh secret` |
| a secret field is named (missing, blank, still the example's `<...>`, or "not one PEM ...") | fix that field (see "The secret file") |
| the first step fails at credentials or the role | check `awsAccessKey`, `awsSecretKey` and that `roleArn` trusts that IAM user |
| the first step fails with LPG refusing the call | check that `roleArn` is allowlisted for this endpoint and that `apiKey` matches; ask Amazon Lending |
| "Product Definition not found" (an HTTP 500) | `productCode` or `currency` is not your product's: fix it in `uat.config`, `./uat.sh deploy`, then rerun; retrying alone does not help |
| "Invalid token format" (an HTTP 500), or `CreateOffer` refuses the merchant token | the token at that `merchantIndex` must be issued for your partner code and this endpoint |
| `No secret file at …: secretFile is required` | create the file from `secret.json.example`; or, with the keys only in Secrets Manager, use `SKIP_SECRET=1 ./uat.sh deploy` (and `check`) |
| "Your marketplace and the endpoint do not match" | delete `endpoint=` from `uat.config` so the marketplace picks it (keep it only if Amazon Lending gave you one), deploy again, then rerun |
| "Payment Account details is not found" (the lock step) | the seller has no deposit method for the marketplace; use another seller, or ask Amazon Lending |
| "Unable to get UCI of token" (an HTTP 500) | the merchant token, or your id, was made for another endpoint or partner code: use one issued for this endpoint and your partner code |
| "Request failed validation" at `CreateOffer` | check `productCode`, `currency` and the terms against your product, and that the seller has no open application or credit approval from earlier testing (`./uat.sh seller <N>`); if LPG refuses a second offer on the seller, use another seller until the first reads ended |
| "Resource OFFER has expired" | rerun: a test makes a new offer; from an id, start from a new offer |
| a card naming `amount`, `apr`, `term`, `termUnit`, `processingFee` or `repaymentRate` | set it in `uat.config` (or on the run) to a value your product allows; no deploy needed (see "The report") |
| `ReportingFrequency` in the reporting step's error | rerun with `skipReporting=true`, and ask Amazon Lending about your product's reporting |
| the loan-data report refused as overlapping | a report for that loan was already sent: run a new loan |
| "Product validation failed" in a repayments step | your product's rules refuse a monthly schedule: run without `includeRepayments`, and ask Amazon Lending |
| a 3PAR schedule refused, "exceeds credit approval threshold" | LPG may refuse a schedule whose installments are above the credit approval's threshold (amounts in your product's repayment currency): send Amazon Lending the step and time |
| on your 3PAR offer, the receipt (ReceiveApplication) refused without naming a field | LPG may refuse a second automated-repayments loan on the same seller: use another seller |
| `cleanup <loan id>` cannot close a 3PAR loan (LPG refuses with a 400) | the loan stays open, and LPG may refuse the seller another 3PAR loan: send Amazon Lending the loan id, and use another seller for 3PAR meanwhile |
| "LOAN is in invalid ACTIVE state" | an earlier run's loan is still open on that seller: `./uat.sh sellers`, then `./uat.sh cleanup seller <N>` |
| `... is still running on the same seller` | wait for it (`./uat.sh report <execution>`), or use another `merchantIndex` |
| `... is still running, and this run's seller is not known to this tool` | wait for it; on `run <LPG id>`, give `merchantIndex=N` so only that seller is checked (`cleanup <LPG id>` takes no `merchantIndex`: wait) |
| `... is still cleaning up` | wait for that cleanup (`./uat.sh report <execution>`), then run the command again |
| `check` names a line or key in `uat.config` | fix that line: only `key=value` lines, comments and the keys in this README are allowed |
| a console execution stops at `Check run name` | its name is over 55 characters: start it again with a shorter one |
| `deploy`, `secret` or `destroy`: `Execution ... is still running` | let that run finish (`./uat.sh report <execution>` follows it), then run the command again |
| `run <LPG id>` is refused | the message says what to give instead (see "Running one stage from your own LPG id") |
| "changed since the plan" | your resource moved between the plan and the run, and nothing ran: run the command again |
| `CLEANUP FAILED` | run the printed `./uat.sh cleanup <execution>` once more; if it still fails, don't reuse that seller until Amazon Lending has looked at it |
| a run was stopped or timed out | it did not clean up: run `./uat.sh cleanup <execution>` |
| `seller not reusable: ...` | something may exist that cleanup cannot find; send Amazon Lending the ids in the message |
| a message says "run cleanupOnly" | that is `./uat.sh cleanup <execution>` (a cleanupOnly execution of the stack) |
| a server error or no answer in time | usually transient: retry; if it persists, send Amazon Lending the step, the time and the request id from the report |
| deploy fails: `'MemorySize' ... less than or equal to 512` | set `lambdaMemoryMb=512` |
| `deploy` says the first deploy failed (`ROLLBACK_COMPLETE`) | fix the reason it gives, run `./uat.sh destroy`, then deploy again |
| deploy says the secret or log group already exists | an earlier `destroy` kept it: delete it with the command printed, or use another `secretName` or `stackName` |

Known failures also get a hint in the report and in `run`'s output. The runner's own log is the log group `<stackName>-logs` (steps, ids, statuses, LPG's error text and request ids; no secrets or request bodies), for when Amazon Lending asks. Every run starts with a check that creates nothing (`skipPreflight=true` turns it off), so access problems fail in seconds. When an answer is lost on the way back, the tool reads the state again or resends with the same idempotency key, and uses an answer only when it matches the request; cleanup does the same for anything a stopped run has no id for.

**Keep a failed run's execution.** Cleanup needs the run's ids, and there is no partner API to list a seller's open offers, applications or credit approvals. `./uat.sh cleanup <execution>` takes them from the execution's result, or from its last finished step if it was stopped.

## Upgrading a stack

`./uat.sh deploy` updates a stack in place. Unpack a new version beside the old folder rather than over it: the old `uat.sh` may be needed to clean up its runs. Copy your `uat.config` and secret file into the new folder (keep the secret file readable by you only), run `./uat.sh check`, then `./uat.sh deploy`, which loads the secret file again (with the keys only in Secrets Manager: `SKIP_SECRET=1 ./uat.sh check`, then `SKIP_SECRET=1 ./uat.sh deploy`). `uat.config` must set `secretFile` and must not hold `merchantTokens`: every command refuses it otherwise, cleanup and report included, so move a `merchantTokens=` line into the secret file as `"merchantTokens": ["..."]` and delete it, and set `secretFile=` if it is empty. Keep every setting the stack was deployed with (`stackName`, `secretName`, `permissionsBoundaryArn`, `alarmTopicArn`, `lambdaMemoryMb`, `awsProfile`) in `uat.config`: one left out deploys its default on the next `deploy` (a new `secretName` replaces the stack's secret with an empty one; an empty `alarmTopicArn` stops the alarm emails). If you set `permissionsBoundaryArn`, update the boundary policy from the new `docs/runner-boundary-policy.json` on every upgrade (see "Security"; a new version that changes nothing is harmless, but IAM keeps at most 5: delete the oldest first).

## Teardown

Before you destroy a stack, run `./uat.sh sellers` and `./uat.sh cleanup seller <N>` for each seller that NEEDS CLEANUP: cleanup reads the stack's executions, which go with it.

`./uat.sh destroy` names the account and region and asks before it deletes the stack, and refuses while an execution is still running (deleting the state machine would end it before its cleanup). The stack keeps the secret, its KMS key and the log group, so deleting it never loses data by accident; `destroy` then asks about each of them, and about the code bucket, one by one (default: no). A KMS key is scheduled for deletion after 7 days. If the stack delete fails, `destroy` names the resource and the reason and touches nothing the stack kept: fix that, then run `./uat.sh destroy` again. If you cannot fix it (for example, your identity may not delete the stack's IAM roles), `aws cloudformation delete-stack --stack-name <stack> --retain-resources <LogicalId of the resource destroy named>` deletes the rest; then delete that resource yourself.

| Kept | Delete it later with |
|---|---|
| the secret (`secretName`) | `aws secretsmanager delete-secret --secret-id <secretName> --force-delete-without-recovery` |
| its KMS key (`destroy` names it) | `aws kms schedule-key-deletion --key-id <keyId> --pending-window-in-days 7` |
| the log group `<stackName>-logs` | `aws logs delete-log-group --log-group-name <stackName>-logs` |
| the code bucket `lpg-uat-runner-<account>-<region>` (shared by every stack in that account and region: delete it only with the last of them; `deploy` creates it again) | `aws s3 rb s3://lpg-uat-runner-<account>-<region> --force` |
| local reports | `rm -r reports/` (ids and statuses, no secrets) |

Run these in the stack's region and account (add `--region <region>`, and `--profile <awsProfile>` if you set one). The IAM user, its keys and the test role you made for onboarding are yours, not the stack's: `destroy` leaves them.

## Security

- **A test-only IAM user.** Give the tool an IAM user whose only permission is `sts:AssumeRole` on the test role, with no console access, and rotate its keys regularly (run `./uat.sh secret` after each rotation).
- **Test keys only.** Use signing and encryption keys made for testing, never your production keys.
- **The secret file is the only copy on disk.** Keep it readable by you only (`check` warns otherwise) and out of git (this folder's `.gitignore` lists `secret.json`), or keep no file at all (see "Instead of a file" above: `SKIP_SECRET=1 ./uat.sh deploy` first, then `secret --prompt` or `--from-arn`). Without `SKIP_SECRET=1`, `check` (which `deploy` runs first) refuses a missing file, and `deploy` loads the file over the stack's secret every time: after `secret --prompt` or `--from-arn`, update the file too, or deploy with `SKIP_SECRET=1`. With no file, the CLI knows none of your tokens: it shows back no word it cannot tell from one, and it does not check `merchantIndex` itself; the run's first step refuses an index past the stack's tokens (the run fails, so a test's failure alarm fires). `--from-arn` copies the other secret's `merchantTokens` too, so both stacks then use the same test sellers, and neither stack's one-run-per-seller check, `sellers` or `cleanup seller` sees the other's runs: don't run both on a seller at once, and to give this stack its own sellers, load it with `secret --prompt` or from a secret file with its own `merchantTokens`.
- **Only the tool reads the secret.** The secret's resource policy denies `GetSecretValue` to every principal but the tool's role, administrators included, unless they first change that policy (which CloudTrail records). Anyone who can change the stack or the tool's function can still have the function read it, so give those permissions only to people you would trust with the secret. The secret and the log group are encrypted with the stack's own KMS key (rotation on), used only through Secrets Manager and CloudWatch Logs. Logs are kept 30 days. The code bucket `deploy` creates blocks public access, and every `deploy` makes it refuse requests not made over TLS; a bucket you create yourself for a console deploy needs the same.
- **Nothing sensitive in logs or reports**: step names, ids, statuses and error fields only. The HTTP client's request and response logging is off in code.
- **Deploying without an administrator role.** [`docs/deployer-policy.json`](docs/deployer-policy.json) lets its holder create `lpg-uat-runner*` roles only with the permissions boundary `lpg-uat-runner-boundary` ([`docs/runner-boundary-policy.json`](docs/runner-boundary-policy.json)), which an administrator creates once (`aws iam create-policy --policy-name lpg-uat-runner-boundary --policy-document file://docs/runner-boundary-policy.json`; then set `permissionsBoundaryArn`). When a new version of this tool changes that file, the administrator updates the policy before you deploy it (`aws iam create-policy-version --policy-arn <arn> --policy-document file://docs/runner-boundary-policy.json --set-as-default`); otherwise every test fails at its first stage with AccessDenied. Role, Lambda, state machine, key policy and secret policy changes go only through CloudFormation. Its holder can still deploy code of their choice through CloudFormation, so give it only to someone you would trust with the secret.
- **Running without deploy rights.** [`docs/run-policy.json`](docs/run-policy.json) is all that `run`, `sellers`, `seller`, `cleanup` and `report` need. It cannot read the secret or change the stack, or start or stop a stage's state machine (only its test does). It can start `-FromId`, which, like `-CleanupOnly`, acts on the ids its caller gives, and moves them forward on the test endpoint.
- **Report a security issue** as `SECURITY.md` in this repository's root says; please do not open a public issue.
- **The jars are built on your machine** from this source and are not distributed; each carries `LICENSE` and `NOTICE`.

## Adding a test case

For maintainers of this tool; partners can skip this section and the next. A test case is a step: a class that makes one LPG call (or a few) and checks the answer.

1. **The step**: a class in `src/main/java/com/amazon/lending/uat/steps/` implementing `Step`: `name()`, and `run(ctx, state)`, which calls `ctx.client()` and returns `Outcome.ok(...)`, `Outcome.failed(...)` or `Outcome.skipped(...)` with the ids it created in the new state (so cleanup can act on them even when it fails), and a short message in its own words, or an error line from `Failures.describe` (`StepDispatcher` masks merchant tokens in it). Throw `StepFailedException` when the step cannot proceed with no id to keep (a missing input, a lost answer, no id in LPG's answer); once LPG has returned an id, return `Outcome.failed` with it in the state instead, so cleanup can reach it. An id it creates goes in `RunState.Ids` and `RunState.ID_BY_STEP` (an id it only acts on in `RunState.ACTS_ON`; `CleanupOnly` checks ids from those), and in `Uat.CLEANUP_INPUT` so `./uat.sh cleanup` passes it on.
2. **The order**: add its name to `StepPlan` (the one step order), and register it in `StepDispatcher.defaultSteps()`.
3. **The state machine**: add a Task state for it in `template/uat-runner.yaml`, inside its stage's own state machine (`ConnectionTest-<stack>-Stage-Offer`, `-Application`, `-AccountLock`, `-CreditApproval`, `-Loan`, `-Repayments` or `-Reporting`, which the tests' machines `ConnectionTest-<stack>-<Test>` start and wait for), chained straight after the step before it, with a Catch to the stage's `<stage> failed` state, like its neighbours. A stage's steps run in a line: once one fails, the Lambda passes every later step but cleanup through without calling LPG or adding a row (as it does for a step your resource has already done, in a run from an id), and the stage's one `Stage result` Choice, at its end, sends a failure through `<stage> failed`. A stage always ends in Succeed with the run state, so the ids it made reach cleanup; the test's `Check <stage>` Choice then sends a failure through `<stage> failed` to `Clean up`, and only a question-named Choice routes. The stage's first state, `Started by a test?`, needs the stage's name pattern for a new stage (`*-<tag>` and `*-all-<tag>-*`). The reject, abandon and happy scenarios share the Offer and Application stages, chosen by `$.scenario`. Give it the full Retry of its neighbours only if running it twice is safe (it reads, or resends with the same idempotency key); a step that creates something without one retries only throttling, like `CreateCreditApproval`, and goes in `StateMachineTest.THROTTLE_ONLY`. `StateMachineTest` runs every test's machine for every run it plans (and the old option forms on the machine they map to), with each step failing in turn, and gives each step its stage. A new test is a `TestCase` and a state machine named after it.
4. **Cleanup**: if it creates something, teach `Cleanup` to close and verify it.
5. **A run from an id**: if the step moves a resource on, give it its effect in `IdRun` (the status it leaves) and, if a resource can stop at a new status, a row in `StartPlan`.
6. **The report**: give it a plain name and group in `PdfReport`, and, if it covers an onboarding test case, a check in `RunReport.coverage`.
7. **Tests**: a unit test with a mocked `LendingPartnerGatewayClient` for each answer it handles. `mvn -B verify` must stay at 100% line coverage.

## Developing

| Path | What |
|---|---|
| `src/main/java/com/amazon/lending/uat/steps/` | `Step`, `RunState`, `StepPlan`, one class per step, `Cleanup`, `StartPlan`: run by the Lambda |
| `.../config/` | the partner secret, run options and the adapters to the LPG SDK's configuration |
| `.../lambda/` | `Handler`: input `{step, state, input}` (and `options`, for a run from an id) → the updated state |
| `.../report/` | the report and its PDF, built by the CLI |
| `.../cli/` | `Uat` behind `uat.sh`, `UatConfig`, `Sellers` |
| `template/uat-runner.yaml` | the template partners deploy |
| `docs/` | the deployer, run and boundary policies; the secret file's format; your product's settings (`products.md`) |

`mvn -B verify` compiles, runs the tests (100% line coverage is enforced) and builds `target/uat-runner-lambda.jar` (the Lambda: no CLI, report or PDFBox code) and `target/uat-runner-cli.jar` (what `uat.sh` runs). `tools/lint-template.sh` runs `cfn-lint` on the template, and `tools/test-uat-sh.sh` checks `uat.sh` (syntax, shellcheck, no token or secret value printed, no eval, values kept literal). The repository's [`connection-test` workflow](../.github/workflows/connection-test.yml) runs all three on every change under `connection-test/`.

## Third-party licences

The jars `mvn -B package` builds bundle these libraries (the Lambda jar leaves out PDFBox and the AWS SDK modules only the CLI uses); the versions are this release's (`mvn dependency:list -DincludeScope=runtime` lists them). Each keeps its own licence.

| Library | Version | Licence |
|---|---|---|
| `com.amazonaws:aws-lambda-java-core` | 1.4.0 | Apache-2.0 |
| `com.fasterxml.jackson.core`: jackson-annotations, jackson-core, jackson-databind | 2.22, 2.22.3, 2.22.3 | Apache-2.0 |
| `com.google.code.findbugs:jsr305` | 3.0.2 | Apache-2.0 |
| `com.google.errorprone:error_prone_annotations` | 2.50.0 | Apache-2.0 |
| `com.google.guava`: guava, failureaccess, listenablefuture | 33.7.2-jre, 1.0.3, 9999.0-empty-to-avoid-conflict-with-guava | Apache-2.0 |
| `com.google.http-client`: google-http-client, google-http-client-jackson2 | 1.47.1 | Apache-2.0 |
| `com.google.j2objc:j2objc-annotations` | 3.1 | Apache-2.0 |
| `com.nimbusds:nimbus-jose-jwt` (with the gson and jcip-annotations it bundles) | 9.48 | Apache-2.0 |
| `commons-codec:commons-codec` | 1.22.1 | Apache-2.0 |
| `commons-logging:commons-logging` (CLI only) | 1.4.0 | Apache-2.0 |
| `io.grpc`: grpc-api, grpc-context | 1.70.0 | Apache-2.0 |
| `io.opencensus`: opencensus-api, opencensus-contrib-http-util | 0.31.1 | Apache-2.0 |
| `net.minidev`: accessors-smart, json-smart | 2.6.0 | Apache-2.0 |
| `org.apache.pdfbox`: pdfbox, pdfbox-io, fontbox (CLI only) | 3.0.8 | Apache-2.0 |
| `org.jspecify:jspecify` | 1.0.1 | Apache-2.0 |
| `org.ow2.asm:asm` | 9.7.1 | BSD-3-Clause |
| `org.reactivestreams:reactive-streams` | 1.0.4 | MIT-0 |
| `org.slf4j`: slf4j-api, slf4j-nop | 1.7.36 | MIT |
| `software.amazon.awssdk`: annotations, auth, aws-core, aws-json-protocol, aws-query-protocol, checksums, checksums-spi, cloudformation, endpoints-spi, http-auth, http-auth-aws, http-auth-aws-eventstream, http-auth-spi, http-client-spi, identity-spi, json-utils, metrics-spi, profiles, protocol-core, regions, retries, retries-spi, sdk-core, secretsmanager, sfn, sso, ssooidc, sts, third-party-jackson-core, url-connection-client, utils, utils-lite (sfn, cloudformation, sso, ssooidc: CLI only) | 2.55.11 | Apache-2.0 |
| `software.amazon.eventstream:eventstream` | 1.0.1 | Apache-2.0 |
| `software.amazon.lending:amazon-lpg-api-sdk-java` (the LPG Java SDK) | 1.0.0 | Apache-2.0 |

The tests also use JUnit 5 (EPL-2.0), Mockito (MIT) and Jackson YAML (Apache-2.0); they are not bundled.

This tool is licensed under Apache-2.0 (`LICENSE`, `NOTICE`).
