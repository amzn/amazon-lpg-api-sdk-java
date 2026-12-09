/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import java.nio.file.Path;
import java.time.Clock;

/** Runs {@link Uat} for {@code uat.sh} on the real terminal, AWS clients and clock. */
public final class Main {

    private Main() {
    }

    /** Exits with {@link Uat#run}'s code. */
    public static void main(String[] args) throws InterruptedException {
        System.exit(new Uat(new Uat.Io(System.in, System.out, System.err), AwsClients::create, Clock.systemUTC(),
                ExecutionWatcher.Sleeper.REAL, Path.of("reports")).run(args));
    }
}
