#!/usr/bin/env bash
# Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
# Lints template/uat-runner.yaml with cfn-lint, failing when cfn-lint is missing and ignoring any .cfnlintrc.
set -euo pipefail
PROJECT="$(CDPATH='' cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
if ! command -v cfn-lint >/dev/null; then
    echo "ERROR: cfn-lint is not installed (pip install cfn-lint)" >&2
    exit 1
fi
cfn-lint --config-file /dev/null "$PROJECT/template/uat-runner.yaml"
echo "template/uat-runner.yaml is cfn-lint-clean ($(cfn-lint --version))"
