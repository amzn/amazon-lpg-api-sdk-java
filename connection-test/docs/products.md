# Describe your product

The connection test runs your product with terms it chooses. By default it offers 10000 at an APR of 0.12 over
12 months, with no processing fee. If your product allows other terms, tell the test in `uat.config`.

## The settings

Set any of these in `uat.config`; each run uses them. A run option of the same name (`./uat.sh run happy
amount=5000`) wins for that run. Runs need a stack deployed from this version (`./uat.sh deploy`).

| Key | Default | What it is |
|---|---|---|
| `pricing` | `APR` | How your product is priced: `APR`, or `REPAYMENT_RATE` if LPG asks your product for a repayment rate (e.g. a merchant cash advance or flexible funding line; see below). |
| `repaymentRate` | `0.1` | The repayment rate as a fraction; only with `pricing=REPAYMENT_RATE`. |
| `amount` | `10000` | The offer and loan amount, in your product's currency. The test's own offer is for exactly this amount. |
| `apr` | `0.12` | The APR as a fraction: `0.085` is 8.5%. |
| `term` | `12` | The term, in `termUnit`s. |
| `termUnit` | `MONTH` | `DAY`, `WEEK` or `MONTH`. The repayments test needs `MONTH` (from a loan id: the loan's own). |
| `processingFee` | `0` | The credit approval's fee: an amount in your product's currency, not a percentage. |

`./uat.sh check` (and `deploy`, which checks first) refuses a bad value and names the key. Pick values your product
allows: the test cannot read your product's limits. To test your lowest offer, set `amount` and `apr` to its minimums.

## Where each value comes from

**A named test** (`./uat.sh run happy`, `repayments`, …) makes its own offer: a run option, else `uat.config`, else
the default.

**A run from an id** (`./uat.sh run <id>`, or `run reject|abandon|repayments <id>`) uses your resource:

| Your id | Values used | A run option | A `uat.config` value |
|---|---|---|---|
| an offer, or an application not yet received | the offer's lowest amount, APR and repayment rate, its term | wins inside the offer's limits; refused outside them | wins inside the offer's limits; gives way to the offer outside them |
| a received application | what the seller asked for | wins inside the offer's limits; refused outside them | gives way to the request |
| an approved application, a credit approval, a loan | its own (fixed) | refused for a value it holds | gives way |

On a run from an id, the pricing is your resource's: an offer (or application, credit approval or loan) that
carries a repayment rate is priced by it, whatever `uat.config`'s `pricing` says (`pricing` in `uat.config` is for the
named tests); a `pricing=` run option that disagrees with your resource is refused. The rate is chosen as the APR is:
the offer's lowest, or a value inside its range given as `pricing=REPAYMENT_RATE repaymentRate=…`.

The processing fee is not on an offer or application, so for those (an approved application included) it comes from
the run option, `uat.config` or the default; a credit approval or loan has its own. A received request outside its
offer's limits, and the repayments test on a loan whose term is not in months, are refused too (`uat.config`'s
`termUnit` does not apply to `run repayments <loan id>`). Refusals come in the plan, before anything changes; the plan
prints the Terms
line before it asks you to go ahead.

The report's **Terms** line names each value's source: `run option`, `uat.config`, `your offer`, `your application`,
`your credit approval`, `your loan`, or `default`. For example:

`amount 20000 (your offer) · apr 0.08 (your offer) · term 6 (your offer) · termUnit MONTH (your offer) ·
processingFee 0 (default)`

A resource priced by a rate adds `repaymentRate 0.02 (your offer)`, and a 3PAR resource ends the line with
`automated repayments`.

If your product uses automated repayments (3PAR), the full tests prove the non-3PAR path (the same product without
3PAR); run from your own 3PAR offer id for the 3PAR path (below).

## When LPG refuses a value

The test endpoint enforces some of your product's rules, not all (README, "What a run proves"): a value it accepts may
still be refused in production, so use the terms your product really offers. If LPG refuses one of these values for your
product, the report's card is tagged **Your setup** and names the key,
for example: "LPG refused the apr this run sent for your product: set apr= in uat.config (or give it on the run) to a
value your product allows, then rerun". The Terms line shows the value sent. If it came from your own resource, the
resource holds it: start from an earlier id, or make a new offer in your system. A product that asks for a repayment
rate gets such a card too: set `pricing=REPAYMENT_RATE` and a `repaymentRate`.

Some refusals no setting can fix. The card then says what to do:

- one active loan per credit approval: run from the loan's id, or close the loan first;
- an active loan on the seller: use another seller, or clean up the run that made it;
- a loan-data period LPG refuses, which may overlap data already reported for the loan: run a new loan;
- your product's rules refusing the monthly repayment schedule: run without `includeRepayments`;
- an `accountLockRequired` your product refuses: run the test that matches it (happy, or account-lock);
- an offer that requires automated repayments on a test: create the offer in your system and run from its id;
- a receipt (ReceiveApplication) refused without a field: LPG may refuse a second automated-repayments loan on the
  same seller: use another seller;
- a 3PAR loan's schedule refused: LPG may refuse a schedule whose installments are above the credit approval's
  threshold (amounts in your product's repayment currency): send Amazon Lending the step and time.

## Other notes

- The loan matures at the end of its term, and the repayments test's installments are a calendar month apart.
- `accountChangeRequired=true` asks LPG to require an account change; ask Amazon Lending whether your onboarding
  includes account changes.
- An offer the test leaves open (a run stopped after the offer) expires on the date cleanup and `./uat.sh sellers`
  show, or later if your product keeps an inquired offer open for a grace period.

## Products priced by a repayment rate, and 3PAR

Each follows the API's rules, and unit tests cover each call's fields.

**Products priced by a repayment rate** (`pricing=REPAYMENT_RATE`). The offer carries `repaymentRate` as its range,
with the APR as today; receive and approve send the rate, with the APR as interest; the credit approval takes the
approved rate; the loan copies the credit approval's. A run from your offer's id takes the offer's lowest rate.
`amount`, `apr` (sent as interest), `term` and `termUnit` are still sent, so set them to what your product takes. The
repayments test does not run for these products (`includeRepayments` is refused). Loan-data reporting runs as for
any product: if LPG refuses it, rerun with `skipReporting=true` and ask Amazon Lending. The repayment-rate rules and
loan-data reporting for rate-priced products have not been verified end to end with this tool.

**3PAR from your offer's id.** A run from an offer (or its application) that requires automated repayments approves
with them; LPG then confirms the application itself, which the run accepts. A test's own offer cannot require
automated repayments: create the offer in your system, then `./uat.sh run <your offer id>`.
`./uat.sh run repayments <your 3PAR loan id>` uploads the schedule, sends no payment (Amazon collects a 3PAR loan's
repayments), reads the schedule back and shows the repayments Amazon has collected: "none yet" passes, as a test
endpoint may collect none (a 3PAR loan priced by a repayment rate has no repayments test, as for any rate-priced loan).
`./uat.sh cleanup <loan id>` closes the loan with its schedule unpaid. Cleanup never reports a 3PAR installment paid,
so it cannot pay off and retry as it does for other loans: if LPG ever refuses the close (a 400), the cleanup says so
and leaves the loan open. LPG may then refuse the seller another 3PAR loan: send Amazon Lending the loan id, and use
another seller for 3PAR until they close it. A run from an id cleans nothing up: close the 3PAR loan with
`./uat.sh cleanup <loan id>`, as LPG may refuse a second automated-repayments loan on the same seller.

The first run on such a product should confirm, in its report: CreateOffer (or your offer) carries the rate; Approve
ends CONFIRMED for 3PAR; the credit approval and the loan show the rate; loan-data reporting is accepted; a 3PAR
loan's schedule is accepted. Send Amazon Lending the report if any step is refused.
