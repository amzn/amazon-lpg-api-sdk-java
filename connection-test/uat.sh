#!/usr/bin/env bash
# Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
#
# LPG connection test: deploy the stack into your AWS account, run the test, read the report, clean up, tear down.
#
#   ./uat.sh check                         validate uat.config and the secret file (names problems, never values)
#   ./uat.sh deploy                        build, upload, deploy, load secretFile (SKIP_SECRET=1: no file, no load)
#   ./uat.sh secret [--from-arn <arn> | --prompt]  load the stack's secret, merchantTokens included: from
#                                          secretFile (default), another secret, or typed in (no echo)
#   ./uat.sh run [test] [key=value ...]    run a test and wait, e.g. ./uat.sh run account-lock merchantIndex=0
#   ./uat.sh run [reject|abandon|repayments] <LPG id> [merchantIndex=N] [key=value ...] [--yes]  run the one
#                                          stage that goes on from your id (asked first), with the run settings
#                                          given; nothing is cleaned up. run offer: a new offer
#   ./uat.sh help run                      list the tests and the run options
#   ./uat.sh cleanup <execution|LPG id|seller N> [--yes]  close what a run left open, one resource, or a seller's
#   ./uat.sh sellers [--unassigned] | seller <N>  each test seller: clean, busy or needs cleanup (what is open)
#   ./uat.sh report <execution>            wait for an execution, then print and write its report
#   ./uat.sh destroy                       delete the stack, then (asked one by one) what it kept
#
# Exit: 0 passed or clean, 1 failed, 2 a usage, setup or AWS error, 3 still running when the wait ended.
# Needs: AWS CLI v2, JDK 17, Maven. Never prints secret values or merchant tokens.

set -euo pipefail

CALLER_DIR="$PWD"; HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # paths are printed from CALLER_DIR
CONFIG="${UAT_CONFIG:-$HERE/uat.config}"
JAR="$HERE/target/uat-runner-lambda.jar"   # uploaded for the Lambda
CLI_JAR="$HERE/target/uat-runner-cli.jar"

die() { echo "✘ $*" >&2; exit 2; }
cfg() { sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$CONFIG" | tail -n 1 | sed 's/[[:space:]]*$//'; }
# UTF-8 output (✔ ✘ …) whatever the shell's locale; aws and mvn keep theirs.
uat() { java -Dstdout.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 \
    -Duat.callerDir="$CALLER_DIR" -jar "$CLI_JAR" "$@"; }
ask() { local a; printf "%s [y/N] " "$1" >&2; read -r a; [[ "$a" =~ ^[yY]([eE][sS])?$ ]]; }
usage() { sed -n '5,/^$/s/^# \{0,1\}//p' "$0"; exit 2; }
secret_file() { uat secret-file "$CONFIG"; }   # as check reads it (needs the jar: build first)

load() {
    [ -f "$CONFIG" ] || die "No $CONFIG. Copy uat.config.example to uat.config and fill it in."
    CONFIG="$(cd "$(dirname "$CONFIG")" && pwd)/$(basename "$CONFIG")"
    STACK="$(cfg stackName)"; STACK="${STACK:-lpg-uat-runner}"
    case "$STACK" in lpg-uat-runner*) ;; *) die "stackName must start with lpg-uat-runner" ;; esac
    AWS_REGION="$(cfg region)"; export AWS_REGION AWS_DEFAULT_REGION="$AWS_REGION"
    [[ "$AWS_REGION" =~ ^[a-z]{2}(-[a-z]+)+-[0-9]$ ]] || die "Set region in $CONFIG to an AWS region, e.g. us-west-2"
    local profile; profile="$(cfg awsProfile)"
    if [ -n "$profile" ]; then export AWS_PROFILE="$profile"; fi
}

build() { # (re)builds the jar when it is missing or older than the sources; "force" always builds
    if [ "${1:-}" = force ] || [ ! -f "$JAR" ] || [ ! -f "$CLI_JAR" ] \
        || [ -n "$(find "$HERE/src/main" "$HERE/pom.xml" -newer "$JAR" | head -1)" ]; then
        echo "▸ Building the runner with Maven (the first build downloads its libraries)"
        (cd "$HERE" && mvn -B -q clean package -DskipTests) || die "Build failed"
    fi
}

output() {
    aws cloudformation describe-stacks --stack-name "$STACK" \
        --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text 2>/dev/null || true
}

resource() { # the stack's live resources of type $1; fails, with the error on stderr, if they cannot be listed
    aws cloudformation describe-stack-resources --stack-name "$STACK" \
        --query "StackResources[?ResourceType=='$1' && ResourceStatus!='DELETE_COMPLETE'].PhysicalResourceId" \
        --output text
}

status() {
    aws cloudformation describe-stacks --stack-name "$STACK" --query "Stacks[0].StackStatus" --output text 2>/dev/null \
        || true
}

first_failure() { # the latest operation's oldest *_FAILED event (none before $1, if given): the cause, not the rollback
    aws cloudformation describe-stack-events --stack-name "$STACK" --output text --query \
        "StackEvents[].[ResourceStatus, LogicalResourceId, ResourceStatusReason, Timestamp]" 2>/dev/null | awk -F'\t' \
        -v stack="$STACK" -v since="${1:-}" '$4 < since { exit }
            $2 == stack && ($1 == "CREATE_IN_PROGRESS" || $1 == "UPDATE_IN_PROGRESS") { exit }
            $1 ~ /_FAILED$/ { sub(/\.$/, "", $3); f = $2 ": " $3 } END { if (f) print f }' || true
}

delete_failure() { # this attempt's newest resource DELETE_FAILED event; events come newest first
    aws cloudformation describe-stack-events --stack-name "$STACK" --output text \
        --query "StackEvents[].[ResourceStatus, LogicalResourceId, ResourceStatusReason]" 2>/dev/null | awk -F'\t' \
        -v stack="$STACK" '$2 == stack && $1 == "DELETE_IN_PROGRESS" { exit }
            $1 == "DELETE_FAILED" && $2 != stack { sub(/\.$/, "", $3); print $2 ": " $3; exit }' || true
}

no_run() { # dies while any of the stack's state machines has a running execution, which "./uat.sh $1" would break
    local machine machines running="" unlisted="" error; error="$(mktemp)"
    # A lookup that fails warns once and lets the command go on; a stack that does not exist yet runs nothing.
    machines="$(resource AWS::StepFunctions::StateMachine 2>"$error")" \
        || { grep -q "does not exist" "$error" || unlisted=1; machines=""; }; rm -f "$error"
    # The tests' machines first, so a running test is named rather than its stage; a stage can outlive its test.
    machines="$(tr -s '[:space:]' '\n' <<<"$machines" | awk '/-Stage-/ { s = s $0 " "; next } 1; END { print s }')"
    for machine in $machines; do
        running="$(aws stepfunctions list-executions --state-machine-arn "$machine" --status-filter RUNNING \
            --max-items 1 --query 'executions[0].name' --output text 2>/dev/null | awk 'NR == 1')" || unlisted=1
        [ -z "$running" ] || [ "$running" = None ] || break
    done
    [ -z "$unlisted" ] || echo "! Could not list the stack's executions: make sure none is running"
    [ -z "$running" ] || [ "$running" = None ] || [[ "$machine" == *-Stage-* ]] \
        || die "Execution $running is still running: let it finish (a test cleans up; a run from an id does not), then run ./uat.sh $1 again"
    [ -z "$running" ] || [ "$running" = None ] \
        || die "The stage execution $running is still running: let it end, then run ./uat.sh $1 again"
}

cmd_check() { # sets ACCOUNT
    load; build
    # SKIP_SECRET=1 (a deploy that leaves the stack's secret alone): no secret file is needed.
    if [ "${SKIP_SECRET:-0}" = 1 ]; then uat check "$CONFIG" --skip-secret; else uat check "$CONFIG"; fi
    ACCOUNT="$(aws sts get-caller-identity --query Account --output text)" \
        || die "No AWS credentials (refresh them, or set awsProfile in uat.config)"
    echo "✔ AWS account $ACCOUNT, region $AWS_REGION"
}

cmd_deploy() {
    load; build force; cmd_check
    local account="$ACCOUNT" bucket key params overrides
    params="$(uat deploy-parameters "$CONFIG")" || die "Fix $CONFIG (see above)"
    IFS=$'\n' read -r -d '' -a overrides <<<"$params" || true
    no_run deploy # a new jar or setting would change a running execution's later steps
    local status; status="$(status)"
    [ "$status" != ROLLBACK_COMPLETE ] || die "Stack $STACK is ROLLBACK_COMPLETE: its first deploy failed" \
        "($(first_failure)). Delete it with ./uat.sh destroy, then deploy again."
    # A destroy keeps these, and a new stack can't create them again; only a stack that doesn't exist is checked.
    if [ -z "$status" ] \
        && [[ "$(aws cloudformation describe-stacks --stack-name "$STACK" 2>&1 >/dev/null)" == *"does not exist"* ]]; then
        local secret_name to; secret_name="$(sed -n 's/^SecretName=//p' <<<"$params")"
        to="--region $AWS_REGION${AWS_PROFILE:+ --profile $AWS_PROFILE}"
        ! aws secretsmanager describe-secret --secret-id "$secret_name" >/dev/null 2>&1 || die "Secret $secret_name" \
            "already exists (another stack's, or one destroy kept): set another secretName in $CONFIG, or if it is" \
            "this stack's old one: aws secretsmanager delete-secret --force-delete-without-recovery --secret-id $secret_name $to"
        [ "$(aws logs describe-log-groups --log-group-name-prefix "$STACK-logs" --output text \
            --query "length(logGroups[?logGroupName=='$STACK-logs'])" 2>/dev/null)" != 1 ] || die "Log group" \
            "$STACK-logs already exists: delete it (aws logs delete-log-group --log-group-name $STACK-logs $to)" \
            "or set another stackName in $CONFIG"
    fi
    bucket="lpg-uat-runner-$account-$AWS_REGION"
    # The name is predictable: only ever use it when this account owns it.
    if ! aws s3api head-bucket --bucket "$bucket" --expected-bucket-owner "$account" >/dev/null 2>&1; then
        echo "▸ Creating code bucket $bucket"
        if [ "$AWS_REGION" = us-east-1 ]; then aws s3api create-bucket --bucket "$bucket" >/dev/null
        else aws s3api create-bucket --bucket "$bucket" \
            --create-bucket-configuration "LocationConstraint=$AWS_REGION" >/dev/null; fi
        aws s3api put-public-access-block --bucket "$bucket" --public-access-block-configuration \
            BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
        aws s3api put-bucket-encryption --bucket "$bucket" --server-side-encryption-configuration \
            '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
    fi
    # Deny any request to the code bucket that is not over TLS.
    aws s3api put-bucket-policy --bucket "$bucket" --expected-bucket-owner "$account" --policy "$(printf '%s' \
        '{"Version":"2012-10-17","Statement":[{"Sid":"TlsOnly","Effect":"Deny","Principal":"*","Action":"s3:*",' \
        '"Resource":["arn:aws:s3:::BUCKET","arn:aws:s3:::BUCKET/*"],' \
        '"Condition":{"Bool":{"aws:SecureTransport":"false"}}}]}' | sed "s/BUCKET/$bucket/g")"
    key="uat-runner/$( (sha256sum "$JAR" 2>/dev/null || shasum -a 256 "$JAR") | cut -c1-16).jar"
    aws s3api put-object --bucket "$bucket" --key "$key" --body "$JAR" --expected-bucket-owner "$account" >/dev/null
    echo "▸ Deploying stack $STACK (jar s3://$bucket/$key); this takes 1-4 minutes"
    local since; since="$(date -u +%Y-%m-%dT%H:%M:%S)"
    aws cloudformation deploy --stack-name "$STACK" --template-file "$HERE/template/uat-runner.yaml" \
        --s3-bucket "$bucket" --s3-prefix uat-runner/templates --capabilities CAPABILITY_IAM \
        --no-fail-on-empty-changeset --parameter-overrides "${overrides[@]}" "CodeBucket=$bucket" "CodeKey=$key" \
        >/dev/null \
        || die "Deploy failed: $(first_failure "$since" | grep . || echo "see the AWS CLI's error above")"
    echo "✔ Deployed $STACK"
    local next="./uat.sh secret --prompt (or --from-arn <arn>) if the secret is not loaded yet, then ./uat.sh run"
    if [ "${SKIP_SECRET:-0}" = 1 ]; then echo "! SKIP_SECRET=1: the stack's secret is unchanged (load it with ./uat.sh secret --prompt or --from-arn <arn>)"
    else cmd_secret; next="./uat.sh run"; fi # check has found the secret file
    echo "✔ Next: $next"
}

# shellcheck disable=SC2120 # deploy calls it with none; the dispatcher passes the arguments (cmd_secret "$@")
cmd_secret() {
    load
    local name file value
    case "${1:-}" in
        --from-arn) [ -n "${2:-}" ] || die "Usage: ./uat.sh secret --from-arn <secretArn>" ;;
        --prompt) [ -t 0 ] || die "secret --prompt needs a terminal" ;;
        "") build; file="$(secret_file)"
            [ -f "$file" ] || die "No secret file at $file; or use --prompt or --from-arn <arn>" ;;
        *) die "Usage: ./uat.sh secret [--from-arn <secretArn> | --prompt]" ;;
    esac
    name="$(output SecretArn)"   # the stack's own secret, whatever uat.config says
    [ -n "$name" ] && [ "$name" != None ] \
        || die "Stack $STACK not found in $AWS_REGION (or no AWS credentials): run ./uat.sh deploy first"
    no_run secret
    # The value moves only through pipes: never echoed, in argv or on disk.
    build
    if [ -z "${1:-}" ]; then value="$(uat secret-merge "$CONFIG" <"$file")" || die "The secret is unchanged"
    elif [ "$1" = --from-arn ]; then
        value="$(aws secretsmanager get-secret-value --secret-id "$2" --query SecretString --output text \
            | uat secret-merge "$CONFIG")" || die "The secret is unchanged"
    else
        stty -echo; trap 'stty echo' EXIT
        value="$(uat secret-prompt "$CONFIG")" || { stty echo; die "The secret is unchanged"; }; stty echo; echo >&2
    fi
    printf '%s' "$value" | aws secretsmanager put-secret-value --secret-id "$name" \
        --secret-string file:///dev/stdin >/dev/null || die "Could not write the secret to $name"
    echo "✔ Secret loaded (${1:-from $file})"
    if [ -z "${1:-}" ]; then echo "  The secret lives in AWS from here on: keep $file only where only you can read it."; fi
}

cmd_run() {
    load; build
    # "|| return": bash 3.2/4.2 with set -e turn a failing subshell's status into 1; this keeps 2 and 3.
    (cd "$HERE" && uat sfn-run "$CONFIG" "$@") || return
}

cmd_java() { # cleanup, report, sellers, seller: the Java command checks its own arguments
    load; build
    [ "$1" != report ] || [ $# -eq 2 ] || die "Usage: ./uat.sh report <executionName|executionArn>"
    [ "$1" != cleanup ] || [ $# -gt 1 ] || die "Usage: ./uat.sh cleanup <executionName|executionArn|LPG id|seller N> [--yes]"
    (cd "$HERE" && uat "sfn-$1" "$CONFIG" "${@:2}") || return
}

cmd_destroy() {
    load
    local secret key logs account left=""
    # From the resources, not the outputs: a stack whose first deploy failed has none.
    [ -n "$(status)" ] || die "Stack $STACK not found in $AWS_REGION (or no AWS credentials)."
    secret="$(resource AWS::SecretsManager::Secret 2>/dev/null)" || true
    key="$(resource AWS::KMS::Key 2>/dev/null)" || true; logs="$(resource AWS::Logs::LogGroup 2>/dev/null)" || true
    account="$(aws sts get-caller-identity --query Account --output text)" || die "No AWS credentials"
    no_run destroy # deleting the state machine would end a running execution before its cleanup
    ask "Delete stack $STACK in account $account, region $AWS_REGION?" || { echo "Nothing deleted."; return 0; }
    aws cloudformation delete-stack --stack-name "$STACK"
    aws cloudformation wait stack-delete-complete --stack-name "$STACK" || die "Stack delete failed:" \
        "$(delete_failure | grep . || echo "see the stack's events")." \
        "Nothing it kept was touched; fix that, then run ./uat.sh destroy again" \
        "(a stack deployed without permissionsBoundaryArn can need delete-stack --retain-resources)."
    echo "✔ Stack deleted."
    [ -z "$secret$key$logs" ] || echo "  It kept these, so nothing is lost by accident:"
    if [ -n "$secret" ] && ask "  Delete the secret (no recovery)?"; then
        aws secretsmanager delete-secret --secret-id "$secret" --force-delete-without-recovery >/dev/null \
            || left+=" the secret"
    elif [ -n "$secret" ]; then echo "  Kept the secret: the next deploy needs another secretName, or delete it first"; fi
    local code_bucket="lpg-uat-runner-$account-$AWS_REGION"
    if aws s3api head-bucket --bucket "$code_bucket" --expected-bucket-owner "$account" >/dev/null 2>&1 \
        && ask "  Empty and delete the code bucket $code_bucket (every lpg-uat-runner stack here uses it)?"; then
        aws s3 rb "s3://$code_bucket" --force >/dev/null || left+=" the code bucket"; fi
    if [ -n "$logs" ] && ask "  Delete the log group $logs?"; then
        aws logs delete-log-group --log-group-name "$logs" || left+=" the log group"
    elif [ -n "$logs" ]; then echo "  Kept the log group: the next deploy needs another stackName, or delete it first"; fi
    if [ -n "$key" ] && ask "  Schedule the KMS key $key for deletion (7 days; a kept secret can no longer be read)?"
    then
        aws kms schedule-key-deletion --key-id "$key" --pending-window-in-days 7 >/dev/null || left+=" the KMS key"; fi
    [ -z "$left" ] || die "Not deleted:$left (see the errors above); delete them later or run ./uat.sh destroy again"
}

case "${1:-}" in
    check|deploy|destroy) "cmd_$1" ;;
    run) [ $# = 2 ] && [[ "$2" =~ ^(help|-h|--help)$ ]] || { shift; cmd_run "$@"; exit; }; build; uat help-run ;;
    secret) shift; cmd_secret "$@" ;;
    cleanup|report|sellers|seller) cmd_java "$@" ;;
    help) [ "${2:-}" = run ] && [ $# = 2 ] || usage; build; uat help-run ;;
    *) usage ;;
esac
