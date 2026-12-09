#!/usr/bin/env bash
# Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
# Checks uat.sh: syntax, shellcheck (if installed), and that `check` never prints a token or a secret value.
# Needs the built jar (mvn -B package) and openssl; makes no AWS calls that can change anything.
set -euo pipefail
unset SKIP_SECRET # set below where a case needs it, never from the caller
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
fail() { echo "FAIL $1"; echo "$2"; exit 1; }

# Each check fails the script on its own: `cmd && echo ok` would not, because set -e ignores && lists.
bash -n "$HERE/uat.sh" || fail "bash -n uat.sh" ""
echo "ok   bash -n uat.sh"
if command -v shellcheck >/dev/null; then
    shellcheck -S warning "$HERE/uat.sh" || fail "shellcheck" ""
    echo "ok   shellcheck"
else
    echo "skip shellcheck (not installed)"
fi
[ "$(wc -l <"$HERE/uat.sh")" -le 259 ] || fail "uat.sh is over 259 lines" ""
echo "ok   uat.sh stays thin"

TOKEN="fake-token-$RANDOM-do-not-print"
# Throwaway keys: loading the secret reads each key as the SDK will.
pem_body() { awk '!/-----/ { printf "%s%s", s, $0; s = "\\\\n" }'; }
command -v openssl >/dev/null || fail "needs openssl" ""
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP/key.pem" 2>/dev/null
PRIVATE="$(pem_body <"$TMP/key.pem")"; PUBLIC="$(openssl pkey -in "$TMP/key.pem" -pubout | pem_body)"
# The example secret with throwaway keys and $1 as its merchantTokens line (empty: no tokens).
fake_secret() { sed -e "s|<your [a-z]* private key, PKCS#8>|$PRIVATE|" -e "s|<Amazon's [a-z]* public key>|$PUBLIC|" \
    -e "s|^  \"merchantTokens\": .*|${1-  \"merchantTokens\": [\"$TOKEN\", \"second-$TOKEN\"],}|" \
    -e 's/<[^">]*>/fake-value/' "$HERE/secret.json.example" | sed '/^$/d'; }
sed -e "s#^secretFile=.*#secretFile=$TMP/secret.json#" "$HERE/uat.config.example" >"$TMP/uat.config"
echo "awsProfile=uat-sh-test-no-such-profile" >>"$TMP/uat.config"
fake_secret >"$TMP/secret.json"

# The fake profile has no credentials, so check stops at the identity step after printing the config.
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "(2 in the secret file, hidden)" <<<"$out" || fail "tokens not masked" "$out"
grep -q "NA_TEST (from marketplace US)" <<<"$out" || fail "endpoint not from the marketplace" "$out"
grep -q "is valid (values not shown)" <<<"$out" || fail "secret file check" "$out"
! grep -q "$TOKEN" <<<"$out" || fail "token printed" "$out"
! grep -q "fake-value" <<<"$out" || fail "secret value printed" "$out"
echo "ok   check masks tokens and secret values"

grep -v '"apiKey"' "$TMP/secret.json" >"$TMP/s2.json" && mv "$TMP/s2.json" "$TMP/secret.json"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "missing required text field: apiKey" <<<"$out" || fail "missing key not named" "$out"
echo "ok   check names a missing secret key"

sed -i.bak '/^currency=/d' "$TMP/uat.config"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "missing: currency" <<<"$out" || fail "missing config key not named" "$out"
echo "currency=USD" >>"$TMP/uat.config"
sed -i.bak 's/^secretFile=.*/secretFile=/' "$TMP/uat.config"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "missing: secretFile" <<<"$out" || fail "an empty secretFile accepted" "$out"
sed -i.bak '/^secretFile=/d' "$TMP/uat.config"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "missing: secretFile" <<<"$out" || fail "no secretFile line accepted" "$out"
echo "secretFile=$TMP/no-such-secret.json" >>"$TMP/uat.config"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "No secret file at $TMP/no-such-secret.json: secretFile is required" <<<"$out" \
    && ! grep -qE "AWS account|No AWS credentials" <<<"$out"; } || fail "a missing secret file: refused before AWS" "$out"
sed -i.bak '/^secretFile=/d' "$TMP/uat.config"
echo "ok   check names a missing config key, and refuses a missing secretFile or secret file before AWS"

echo "secretFile=$TMP/secret.json" >>"$TMP/uat.config"
fake_secret "  \"merchantTokens\": [\"a\", \"b\", \"c\", \"d\", \"e\", \"$TOKEN\"]," >"$TMP/secret.json"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "must hold 1-5" <<<"$out" || fail "6 tokens accepted" "$out"
! grep -q "$TOKEN" <<<"$out" || fail "token printed" "$out"
echo "ok   check rejects 6 tokens without printing them"

# The tokens go in the secret file only: uat.config refuses them, and check refuses a secret file without them.
fake_secret "" >"$TMP/secret.json"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
grep -q "The secret has no merchantTokens" <<<"$out" || fail "a secret file without tokens accepted" "$out"
fake_secret >"$TMP/secret.json"
echo "merchantTokens=$TOKEN" >>"$TMP/uat.config"
out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
{ grep -q "merchantTokens go in the secret file, not uat.config" <<<"$out" && ! grep -q "$TOKEN" <<<"$out"; } \
    || fail "uat.config's merchantTokens: refused, never printed" "$out"
sed -i.bak '/^merchantTokens=/d' "$TMP/uat.config"
echo "ok   merchantTokens: refused in uat.config and required in the secret file, never printed"

# The Java exit code must survive uat.sh: bash 3.2/4.2 with set -e turn a failing subshell into exit 1.
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run skipReport=true 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Unknown run option: skipReport" <<<"$out"; } \
    || fail "run with an unknown option: exit 2" "$out"
echo "ok   run keeps the Java exit code (2 for an unknown option)"
# Help needs no uat.config.
for help in "help run" "run help" "run -h" "run --help"; do
    read -ra words <<<"$help"
    code=0; out="$(UAT_CONFIG="$TMP/no-such.config" "$HERE/uat.sh" "${words[@]}" 2>&1)" || code=$?
    { [ "$code" = 0 ] && grep -q "Usage: ./uat.sh run \[test\]" <<<"$out" && grep -q "account-lock-full" <<<"$out"; } \
        || fail "$help lists the tests without a uat.config" "$out"
done
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" help 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "./uat.sh help run" <<<"$out"; } || fail "help alone prints the usage" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" help run x 2>&1)" || code=$?
[ "$code" = 2 ] || fail "help run with a stray word prints the usage" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run lock 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Unknown test: lock" <<<"$out"; } || fail "run with an unknown test: exit 2" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run "$TOKEN" 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Unknown test: (not shown)" <<<"$out" && ! grep -q "$TOKEN" <<<"$out"; } \
    || fail "run with a token for a test: not shown" "$out"
echo "ok   help run lists the tests; help alone the usage; an unknown test is refused"

# uat.sh reads uat.config with sed and never sources or evals it, or its arguments.
sources='(^|[;&|(]|then|do|else)[[:space:]]*(eval|source|\.)[[:space:]]'
! grep -nE "$sources" "$HERE/uat.sh" || fail "uat.sh sources or evals" ""
# shellcheck disable=SC2016 # the $(…) and backticks must reach uat.sh unexpanded
for v in '$(touch '"$TMP"'/pwned)' '`touch '"$TMP"'/pwned`' 'X; touch '"$TMP"'/pwned'; do
    sed -i.bak "s#^partnerCode=.*#partnerCode=$v#" "$TMP/uat.config"
    out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" check 2>&1 || true)"
    code=0; rout="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run "amount=$v" 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -q "Invalid run option: amount" <<<"$rout"; } || fail "run argument not kept: $v" "$rout"
    [ ! -e "$TMP/pwned" ] || fail "a config or argument value was executed: $v" "$out"
    grep -qF -- "$v" <<<"$out" || fail "config value not kept literally: $v" "$out"
done
echo "ok   config and argument values stay literal (\$(…), backticks, ;)"

code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" secret --from-arn 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Usage: ./uat.sh secret --from-arn" <<<"$out"; } || fail "secret --from-arn needs an arn" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" secret --prompt </dev/null 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "needs a terminal" <<<"$out"; } || fail "secret --prompt without a terminal" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" secret --nope 2>&1)" || code=$?
[ "$code" = 2 ] || fail "secret with an unknown option: exit 2" "$out"
echo "ok   secret --from-arn / --prompt argument checks"
for c in cleanup report; do
    code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" "$c" 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -q "Usage: ./uat.sh $c <executionName|executionArn" <<<"$out"; } || fail "$c usage" "$out"
done
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" report a b 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Usage: ./uat.sh report" <<<"$out"; } || fail "report takes one execution" "$out"
for args in "cleanup a --yes extra" "cleanup a -y" "seller x" "sellers --nope"; do
    read -ra words <<<"$args"
    code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" "${words[@]}" 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -q "Usage: ./uat.sh" <<<"$out" && ! grep -q "Usage: Uat" <<<"$out"; } \
        || fail "$args: ./uat.sh's usage, exit 2" "$out"
done
echo "ok   cleanup / report / sellers / seller check their arguments"
# A run from an id: its options are checked before any AWS call, and its id is never echoed.
LPG="amzn1.lending."
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run "${LPG}offer.us.x" extra=1 --yes 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "A run from an id takes only merchantIndex=N and --yes" <<<"$out"; } \
    || fail "run <id> with an unknown option: exit 2" "$out"
code=0; out="$(UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" run "$LPG$TOKEN" 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "That is not an LPG id (not shown)" <<<"$out" && ! grep -q "$TOKEN" <<<"$out"; } \
    || fail "run <malformed id>: refused, not shown" "$out"
echo "ok   run <id> checks its options and never echoes a malformed id"

# A fake aws on PATH records every argv and put-secret-value's stdin: the value goes on stdin only.
mkdir -p "$TMP/bin"
cat >"$TMP/bin/aws" <<'FAKE'
#!/usr/bin/env bash
echo "$*" >>"$FAKE_AWS.argv"
case "$1 $2" in
    "secretsmanager get-secret-value") echo "$FAKE_SECRET" ;;
    "secretsmanager put-secret-value") [[ "$*" != *file:///dev/stdin* ]] || cat >>"$FAKE_AWS.stdin"
        [ -z "${FAKE_PUT_FAILS:-}" ] || exit 255 ;;
    "s3api head-bucket") [ -z "${FAKE_NO_BUCKET:-}" ] || exit 254 ;;
    "secretsmanager delete-secret") [ -z "${FAKE_DELETE_FAILS:-}" ] || exit 255 ;;
    "cloudformation describe-stacks") if [ -n "${FAKE_STACK_ERROR:-}" ]; then echo "$FAKE_STACK_ERROR" >&2; exit 254
        elif [[ "$*" == *StackStatus* ]]; then echo "${FAKE_STATUS-CREATE_COMPLETE}"
        else echo "arn:aws:secretsmanager:us-west-2:123456789012:secret:the-stacks-secret"; fi ;;
    "cloudformation deploy") [ -z "${FAKE_DEPLOY_FAILS:-}" ] || exit 255 ;;
    "secretsmanager describe-secret") [ -n "${FAKE_KEPT_SECRET:-}" ] || exit 254 ;;
    "logs describe-log-groups") echo "${FAKE_KEPT_LOGS:-0}" ;;
    "stepfunctions list-executions") [ "${FAKE_RUNNING:-}" != fail ] || exit 255
        if [ -n "${FAKE_RUNNING_ON:-}" ] && [[ "$*" != *"$FAKE_RUNNING_ON"* ]]; then echo None
        else echo "${FAKE_RUNNING:-None}"; fi ;;
    "sts get-caller-identity") echo 123456789012 ;;
    "cloudformation describe-stack-resources") error="${FAKE_RESOURCES_ERROR:-${FAKE_STACK_ERROR:-}}"
        if [ -n "$error" ]; then echo "$error" >&2; exit 254; fi
        [ -z "${FAKE_NOTICE:-}" ] || echo "a notice the AWS CLI prints on stderr" >&2
        if [[ "$*" == *"ResourceType=='AWS::StepFunctions::StateMachine'"* ]]; then echo "${FAKE_MACHINES:-sm-Happy}"
        else echo fake-kept-resource; fi ;;
    "cloudformation describe-stack-events") printf '%b' "$FAKE_EVENTS" ;;
    "cloudformation wait") [ "${FAKE_WAIT:-}" = ok ] || { echo "Waiter StackDeleteComplete failed" >&2; exit 255; } ;;
esac
FAKE
chmod +x "$TMP/bin/aws"
SECRET_VALUE="fake-secret-$RANDOM-do-not-print"
fake_secret "  \"merchantTokens\": [\"$TOKEN\"]," | sed "s/\"apiKey\": \"fake-value\"/\"apiKey\": \"$SECRET_VALUE\"/" \
    >"$TMP/secret.json"
SECRET="$(cat "$TMP/secret.json")"
fake_aws() { PATH="$TMP/bin:$PATH" FAKE_AWS="$TMP/aws" FAKE_SECRET="$SECRET" UAT_CONFIG="$TMP/uat.config" "$HERE/uat.sh" "$@"; }
code=0; out="$(fake_aws secret --from-arn arn:aws:secretsmanager:us-west-2:123456789012:secret:src 2>&1)" || code=$?
from_arn_out="$out"
{ [ "$code" = 0 ] && grep -q "loaded (--from-arn" <<<"$out"; } || fail "secret --from-arn" "$out"
grep -qF -- "\"apiKey\":\"$SECRET_VALUE\"" "$TMP/aws.stdin" || fail "secret value not sent on stdin" "$out"
grep -qF -- "\"merchantTokens\":[\"$TOKEN\"]" "$TMP/aws.stdin" || fail "the secret's tokens not loaded" "$out"
grep -q "put-secret-value --secret-id arn:aws:secretsmanager:us-west-2:123456789012:secret:the-stacks-secret" \
    "$TMP/aws.argv" || fail "secret not written to the stack's SecretArn output" "$(cat "$TMP/aws.argv")"
rm -f "$TMP/aws.stdin"
code=0; out="$(fake_aws secret 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -qF -- "\"merchantTokens\":[\"$TOKEN\"]" "$TMP/aws.stdin"; } || fail "secret from secretFile" "$out"
! grep -qE "fake-secret|fake-value|$TOKEN" "$TMP/aws.argv" - <<<"$from_arn_out$out" \
    || fail "a secret or token reached argv or output" "$from_arn_out$out"
echo "ok   secret values and tokens reach aws on stdin only, never in argv or output"

# The secret file's own tokens: loaded as they are.
cp "$TMP/secret.json" "$TMP/secret.json.old"
fake_secret >"$TMP/secret.json"; rm -f "$TMP/aws.stdin" "$TMP/aws.argv"
code=0; out="$(fake_aws secret 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -qF -- "\"merchantTokens\":[\"$TOKEN\",\"second-$TOKEN\"]" "$TMP/aws.stdin"; } \
    || fail "secret with the file's own tokens" "$out"
! grep -qE "fake-value|$TOKEN" "$TMP/aws.argv" - <<<"$out" || fail "a token reached argv or output" "$out"
# A token made only of letters and '-', in the secret file only: still not shown back.
PLAIN="plain-token-do-not-print"
fake_secret "  \"merchantTokens\": [\"$PLAIN\"]," >"$TMP/secret.json"
code=0; out="$(fake_aws run "$PLAIN" 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Unknown test: (not shown)" <<<"$out" && ! grep -q "$PLAIN" <<<"$out"; } \
    || fail "a secret-file token given as the test: not shown" "$out"
mv "$TMP/secret.json.old" "$TMP/secret.json"
echo "ok   secret: the file's own tokens, never shown back"

rm -f "$TMP/aws.stdin"
grep -v '"roleArn"' "$TMP/secret.json" >"$TMP/s2.json" && mv "$TMP/s2.json" "$TMP/secret.json"
code=0; out="$(fake_aws secret 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "roleArn" <<<"$out" && [ ! -e "$TMP/aws.stdin" ]; } || fail "an invalid secret was loaded" "$out"
echo "ok   an invalid secret file is refused before anything is written"

# deploy, with a no-op mvn: the jar is already built.
printf '#!/bin/sh\n' >"$TMP/bin/mvn" && chmod +x "$TMP/bin/mvn"
cp "$TMP/uat.config" "$TMP/uat.config.keep"
fake_secret >"$TMP/deploy-secret.json"
sed -e "s#^secretFile=.*#secretFile=$TMP/deploy-secret.json#" "$HERE/uat.config.example" >"$TMP/uat.config"
export SKIP_SECRET=1 # until the loop below, which tests loading the secret on deploy
for kept in FAKE_KEPT_SECRET FAKE_KEPT_LOGS; do
    rm -f "$TMP/aws.argv"
    code=0; out="$(export "$kept=1"; FAKE_STACK_ERROR="Stack with id lpg-uat-runner does not exist" fake_aws deploy 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -qE "(Secret lpg-uat-runner/credentials|Log group lpg-uat-runner-logs) already exists" \
        <<<"$out" && grep -qE -- "--region us-west-2(\)|$)" <<<"$out" && ! grep -qE "put-object|cloudformation deploy" \
        "$TMP/aws.argv" && { [ "$kept" != FAKE_KEPT_SECRET ] || grep -q "one destroy kept): set another secretName" \
        <<<"$out"; }; } || fail "deploy over a kept $kept: refused before anything is uploaded" "$out"
done
# Only a stack that does not exist is checked: not one being updated, nor one that could not be read.
for stack_error in "" "Rate exceeded"; do
    code=0; out="$(FAKE_KEPT_SECRET=1 FAKE_KEPT_LOGS=1 FAKE_STACK_ERROR="$stack_error" fake_aws deploy 2>&1)" || code=$?
    { [ "$code" = 0 ] && ! grep -q "already exists" <<<"$out"; } || fail "deploy refused a stack it could update" "$out"
done
# The cause is the latest operation's first failure, not an older one's.
now='\t2999-01-01T00:00:00Z\n' old='\t2000-01-01T00:00:00Z\n'
older="UPDATE_FAILED\tOldResource\tan earlier deploy${old}UPDATE_IN_PROGRESS\tlpg-uat-runner\tUser Initiated$old"
events="UPDATE_ROLLBACK_COMPLETE\tlpg-uat-runner\tNone${now}UPDATE_FAILED\tRunner\tthe rollback$now"
events+="UPDATE_FAILED\tRunner\tthis deploy.${now}UPDATE_IN_PROGRESS\tlpg-uat-runner\tUser Initiated$now$older"
code=0; out="$(FAKE_DEPLOY_FAILS=1 FAKE_EVENTS="$events" fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Deploy failed: Runner: this deploy$" <<<"$out"; } || fail "deploy failure: cause" "$out"
code=0; out="$(FAKE_DEPLOY_FAILS=1 FAKE_EVENTS="$older" fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Deploy failed: see the AWS CLI's error above" <<<"$out"; } \
    || fail "a deploy that wrote no events: no older failure named" "$out"
code=0; out="$(FAKE_STATUS=ROLLBACK_COMPLETE FAKE_EVENTS="$events" fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "ROLLBACK_COMPLETE: its first deploy failed (Runner: this deploy)" <<<"$out"; } \
    || fail "deploy over ROLLBACK_COMPLETE: refused with its cause" "$out"
rm -f "$TMP/aws.argv"
code=0; out="$(FAKE_STACK_ERROR="Stack with id lpg-uat-runner does not exist" fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "✔ Deployed lpg-uat-runner" <<<"$out" && ! grep -q "Could not list" <<<"$out" \
    && grep -qF "✔ Next: ./uat.sh secret --prompt (or --from-arn <arn>) if the secret is not loaded yet, then ./uat.sh run" \
        <<<"$out" \
    && grep -q "^s3api put-object .*--expected-bucket-owner 123456789012" "$TMP/aws.argv" \
    && grep -q "^cloudformation deploy --stack-name lpg-uat-runner .*Endpoint=NA_TEST SecretName=lpg-uat-runner/credentials LambdaMemoryMb=512 PermissionsBoundaryArn= AlarmTopicArn= CodeBucket=" "$TMP/aws.argv"; } \
    || fail "deploy" "$out"
rm -f "$TMP/aws.argv"
code=0; out="$(FAKE_NO_BUCKET=1 fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "^s3api create-bucket --bucket lpg-uat-runner-123456789012-us-west-2 .*=us-west-2" \
    "$TMP/aws.argv" && grep -q "^s3api put-public-access-block .*BlockPublicPolicy=true" "$TMP/aws.argv" \
    && grep -q "^s3api put-bucket-encryption" "$TMP/aws.argv"; } || fail "deploy creates a private code bucket" "$out"
unset SKIP_SECRET
for skip in 1 0; do
    rm -f "$TMP/aws.argv"
    code=0; out="$(SKIP_SECRET=$skip fake_aws deploy 2>&1)" || code=$?
    loaded=0; ! grep -q "put-secret-value" "$TMP/aws.argv" || loaded=1
    next="✔ Next: ./uat.sh run"; [ "$skip" = 0 ] || next="✔ Next: ./uat.sh secret --prompt (or --from-arn <arn>) if"
    { [ "$code" = 0 ] && [ "$loaded" != "$skip" ] && grep -qF "$next" <<<"$out"; } \
        || fail "deploy loads secretFile unless SKIP_SECRET=1, and says what is next" "$out"
done
# No secret file on disk (the stack's secret loaded by secret --prompt or --from-arn): SKIP_SECRET=1 deploys and says
# the file isn't checked; without SKIP_SECRET, deploy is refused before anything is uploaded.
mv "$TMP/deploy-secret.json" "$TMP/deploy-secret.json.aside"
rm -f "$TMP/aws.argv"; code=0; out="$(SKIP_SECRET=1 fake_aws deploy 2>&1)" || code=$?
NOT_CHECKED="! SKIP_SECRET=1: no secret file, so none is checked; the stack's secret is left as it is"
{ [ "$code" = 0 ] && grep -qF "$NOT_CHECKED" <<<"$out" && grep -q "✔ Deployed lpg-uat-runner" <<<"$out" \
    && ! grep -q "No secret file" <<<"$out" && ! grep -q "put-secret-value" "$TMP/aws.argv"; } \
    || fail "SKIP_SECRET=1 deploy with no secret file" "$out"
rm -f "$TMP/aws.argv"; code=0; out="$(fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "No secret file at $TMP/deploy-secret.json: secretFile is required" <<<"$out" \
    && ! grep -qE "put-object|put-secret-value" "$TMP/aws.argv" 2>/dev/null; } \
    || fail "deploy with no secret file and no SKIP_SECRET: refused before upload" "$out"
mv "$TMP/deploy-secret.json.aside" "$TMP/deploy-secret.json"
# With the file present, SKIP_SECRET=1 still checks it: a bad one is refused.
cp "$TMP/deploy-secret.json" "$TMP/deploy-secret.json.keep"
grep -v '"apiKey"' "$TMP/deploy-secret.json.keep" >"$TMP/deploy-secret.json"
rm -f "$TMP/aws.argv"; code=0; out="$(SKIP_SECRET=1 fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "missing required text field: apiKey" <<<"$out" \
    && ! grep -qF "$NOT_CHECKED" <<<"$out"; } || fail "SKIP_SECRET=1 with a bad secret file" "$out"
mv "$TMP/deploy-secret.json.keep" "$TMP/deploy-secret.json"
rm -f "$TMP/aws.argv"; code=0; out="$(SKIP_SECRET=1 fake_aws deploy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "is valid (values not shown)" <<<"$out" && ! grep -qF "$NOT_CHECKED" <<<"$out" \
    && ! grep -q "put-secret-value" "$TMP/aws.argv"; } || fail "SKIP_SECRET=1 with a valid secret file: checked, not loaded" "$out"
echo "ok   SKIP_SECRET=1 deploys with no secret file; a file that exists is still checked"
# An empty secretFile: deploy is refused by its check, before anything is uploaded.
sed -i.bak "s#^secretFile=.*#secretFile=#" "$TMP/uat.config"
rm -f "$TMP/aws.argv"; code=0; out="$(fake_aws deploy 2>&1)" || code=$?
{ [ "$code" != 0 ] && grep -q "missing: secretFile" <<<"$out" && ! grep -qE "put-object|put-secret-value" \
    "$TMP/aws.argv" 2>/dev/null; } || fail "deploy with an empty secretFile: refused" "$out"
sed -i.bak "s#^secretFile=.*#secretFile=$TMP/deploy-secret.json#" "$TMP/uat.config"
code=0; out="$(FAKE_PUT_FAILS=1 fake_aws secret 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Could not write the secret to" <<<"$out"; } || fail "a failed secret write: exit 2" "$out"
for c in deploy secret; do
    rm -f "$TMP/aws.argv"
    code=0; out="$(FAKE_RUNNING=uat-1 fake_aws "$c" 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -q "Execution uat-1 is still running: .* ./uat.sh $c again" <<<"$out" \
        && ! grep -qE "put-object|put-secret-value" "$TMP/aws.argv"; } || fail "$c during a run: refused" "$out"
done
# Every state machine of the stack is checked, found by its resource type, the tests' first: a test's run blocks the
# command at once and is named (not its stage, though the stage machine comes first in the stack); a stage that runs
# on after its test ended blocks it too, said as a stage.
for c in deploy secret; do
    for on in "sm-Stage-Loan:3:The stage execution run-1 is still running: let it end, then run ./uat.sh $c again" \
        "sm-:1:Execution run-1 is still running: let it finish (a test cleans up; a run from an id does not), then run ./uat.sh $c again"; do
        rm -f "$TMP/aws.argv"
        code=0; out="$(FAKE_MACHINES="sm-Stage-Loan sm-Happy sm-All" FAKE_RUNNING_ON="${on%%:*}" FAKE_RUNNING=run-1 \
            fake_aws "$c" 2>&1)" || code=$?
        calls="${on#*:}"
        { [ "$code" = 2 ] && grep -qF "${calls#*:}" <<<"$out" \
            && [ "$(grep -c "list-executions" "$TMP/aws.argv")" = "${calls%%:*}" ] \
            && ! grep -qE "put-object|put-secret-value" "$TMP/aws.argv"; } || fail "$c: a run on ${on%%:*} blocks" "$out"
    done
done
echo "ok   deploy and secret refuse during a run, on any of the stack's state machines"
# A lookup that fails warns once and lets the command go on: the state machines, or several machines' executions.
for fails in FAKE_RESOURCES_ERROR="Rate exceeded" FAKE_RUNNING=fail; do
    rm -f "$TMP/aws.argv" "$TMP/aws.stdin"
    code=0; out="$(export "${fails?}"; FAKE_MACHINES="sm-Happy sm-All sm-Stage-Loan" fake_aws secret 2>&1)" || code=$?
    { [ "$code" = 0 ] && [ "$(grep -c "! Could not list the stack's executions: make sure none is running" \
        <<<"$out")" = 1 ] && [ -e "$TMP/aws.stdin" ]; } || fail "secret when a lookup fails ($fails): warns once" "$out"
done
echo "ok   a lookup that fails warns once, and the command goes on"
# A lookup that works but prints a notice on stderr: the notice is no state machine.
rm -f "$TMP/aws.argv"
code=0; out="$(FAKE_NOTICE=1 FAKE_MACHINES="sm-Happy sm-All" fake_aws secret 2>&1)" || code=$?
{ [ "$code" = 0 ] && ! grep -q "Could not list" <<<"$out" && [ "$(grep -c "list-executions" "$TMP/aws.argv")" = 2 ] \
    && ! grep -q "list-executions.*notice" "$TMP/aws.argv"; } || fail "a lookup's stderr notice: not a machine" "$out"
echo "ok   a lookup's stderr is never read as a state machine"
mv "$TMP/uat.config.keep" "$TMP/uat.config"
echo "ok   deploy: kept resources, its own failure, the bucket, the secret, a running execution"

# A failed delete names this attempt's failed resource (not an earlier attempt's, nor the create's) and touches nothing
# kept; a delete that did not finish names none. Events come newest first, as describe-stack-events returns them.
started='DELETE_IN_PROGRESS\tlpg-uat-runner\tUser Initiated\n'
failed="DELETE_FAILED\tlpg-uat-runner\tThe following resource(s) failed to delete: [RunnerRole]. \n"
failed+="DELETE_FAILED\tRunnerRole\tnot authorized to perform iam:DeleteRolePolicy.\n"
failed+="DELETE_IN_PROGRESS\tRunnerRole\tNone\nDELETE_COMPLETE\tRunnerLogs\tNone\nDELETE_IN_PROGRESS\tRunnerLogs\tNone\n$started"
earlier="DELETE_FAILED\tlpg-uat-runner\tThe following resource(s) failed to delete: [OldResource]. \n"
earlier+="DELETE_FAILED\tOldResource\tan earlier attempt\nDELETE_IN_PROGRESS\tOldResource\tNone\n$started"
created="ROLLBACK_COMPLETE\tlpg-uat-runner\tNone\nDELETE_COMPLETE\tOldResource\tNone\n"
created+="CREATE_FAILED\tOldResource\tthe create\nCREATE_IN_PROGRESS\tlpg-uat-runner\tUser Initiated\n"
unfinished="DELETE_IN_PROGRESS\tRunnerRole\tNone\n$started"
for events in "$failed$earlier" "$failed$created" "$unfinished$earlier" ""; do
    rm -f "$TMP/aws.argv"
    expected="Stack delete failed: RunnerRole: not authorized to perform iam:DeleteRolePolicy."
    [[ "$events" == "$failed"* ]] || expected="Stack delete failed: see the stack's events."
    code=0; out="$(printf 'y\ny\ny\ny\n' | FAKE_EVENTS="$events" fake_aws destroy 2>&1)" || code=$?
    { [ "$code" = 2 ] && grep -qF "$expected Nothing it kept was touched; fix that, then run ./uat.sh destroy again" \
        <<<"$out"; } || fail "destroy on DELETE_FAILED: this attempt's failure, exit 2" "$out"
    ! grep -q "OldResource" <<<"$out" || fail "destroy reported an older failure" "$out"
    grep -q "^cloudformation delete-stack" "$TMP/aws.argv" || fail "destroy did not delete the stack" "$out"
    ! grep -qE "delete-secret|delete-log-group|schedule-key-deletion|^s3 rb|head-bucket" "$TMP/aws.argv" \
        || fail "destroy touched a kept resource after a failed delete" "$(cat "$TMP/aws.argv")"
done
echo "ok   destroy on DELETE_FAILED names this attempt's failed resource and touches nothing kept"

rm -f "$TMP/aws.argv"
code=0; out="$(printf 'n\n' | fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "Delete stack lpg-uat-runner in account 123456789012, region us-west-2?" <<<"$out" \
    && grep -q "Nothing deleted" <<<"$out" && ! grep -q "delete-stack" "$TMP/aws.argv"; } \
    || fail "destroy answered no: nothing deleted" "$out"
code=0; out="$(printf 'y\n' | FAKE_RUNNING=uat-1 fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Execution uat-1 is still running" <<<"$out" && ! grep -q delete-stack "$TMP/aws.argv"; } \
    || fail "destroy during a run: refused" "$out"
code=0; out="$(printf 'n\n' | FAKE_RUNNING=fail fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "Could not list the stack's executions" <<<"$out" && grep -q "Delete stack" <<<"$out"; } \
    || fail "destroy when the executions cannot be listed: warns, still asks" "$out"
sed 's/^region=.*/region=us-west-2x/' "$TMP/uat.config" >"$TMP/bad-region.config"
code=0; out="$(UAT_CONFIG="$TMP/bad-region.config" "$HERE/uat.sh" destroy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Set region in .* to an AWS region" <<<"$out"; } || fail "a bad region: refused" "$out"
rm -f "$TMP/aws.argv"
code=0; out="$(printf 'y\ny\ny\ny\ny\n' | FAKE_WAIT=ok fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "Stack deleted" <<<"$out"; } || fail "destroy answered yes: exit 0" "$out"
for call in "secretsmanager delete-secret --secret-id fake-kept-resource --force-delete-without-recovery" "s3 rb" \
    "logs delete-log-group --log-group-name fake-kept-resource" "kms schedule-key-deletion --key-id fake-kept-resource"; do
    grep -qF -- "$call" "$TMP/aws.argv" || fail "destroy answered yes: no $call" "$(cat "$TMP/aws.argv")"
done
rm -f "$TMP/aws.argv"
code=0; out="$(printf 'y\nn\nn\nn\nn\n' | FAKE_WAIT=ok fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 0 ] && grep -q "Kept the secret: the next deploy needs another secretName" <<<"$out" \
    && grep -q "Kept the log group: the next deploy needs another stackName" <<<"$out"; } \
    || fail "destroy keeping everything says what that means for the next deploy" "$out"
! grep -qE "delete-secret|delete-log-group|schedule-key-deletion|^s3 rb" "$TMP/aws.argv" \
    || fail "destroy deleted something it was told to keep" "$(cat "$TMP/aws.argv")"
rm -f "$TMP/aws.argv"
code=0; out="$(printf 'y\ny\ny\ny\ny\n' | FAKE_WAIT=ok FAKE_DELETE_FAILS=1 fake_aws destroy 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "Not deleted: the secret (see the errors above)" <<<"$out" \
    && grep -q "kms schedule-key-deletion" "$TMP/aws.argv"; } || fail "a failed delete: the rest still asked, exit 2" "$out"
echo "ok   destroy deletes only what each answer allows, and goes on past a failed delete"

[ -n "$("$HERE/uat.sh" nope 2>&1 | head -1)" ] || fail "usage is empty" ""
echo "ok   usage"
code=0; out="$("$HERE/uat.sh" 2>&1)" || code=$?
{ [ "$code" = 2 ] && grep -q "check" <<<"$out"; } || fail "no args must print usage, exit 2" "$out"
echo "ok   no args: usage, exit 2"
echo "PASS"
