/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.steps;

import com.amazon.lending.http.exception.LPGForbiddenException;
import com.amazon.lending.http.exception.LPGRequestException;
import com.amazon.lending.uat.config.AwsCalls;
import com.amazon.lending.uat.config.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Checks the credentials, the assumed role and API access before anything is created, so an access problem fails fast.
 */
public final class Preflight implements Step {
    private static final String UNKNOWN_OFFER = "Cannot find resource for token";
    public static final String CREDENTIALS_FAILED = "Preflight failed: credentials";
    public static final String STS_CALL_FAILED = "Preflight failed: STS call";
    static final String LPG_REJECTED = "Preflight failed: LPG rejected the call";
    private static final String LPG_CALL_FAILED = "Preflight failed: LPG call";
    static final int MIN_SESSION_SECONDS = 900;
    private static final int FAKE_OFFER_ID_LENGTH = 20;

    private final Function<AwsCredentials, StsClient> sts;

    /** A Preflight step that reads the caller identity with its own STS client. */
    public Preflight() {
        this(Preflight::stsClient);
    }

    Preflight(Function<AwsCredentials, StsClient> sts) {
        this.sts = sts;
    }

    @Override
    public Outcome run(RunnerContext ctx, RunState state) {
        // The seller first, before any call: the CLI cannot check it without a secret file.
        Optional<String> seller = Support.sellerRefused(ctx);
        if (seller.isPresent()) {
            return Outcome.failed(state, seller.get());
        }
        if (ctx.parameters().scope().skipPreflight()) {
            return Outcome.skipped(state, "skipPreflight");
        }
        AwsCredentials aws = ctx.config().secret().aws();
        // STS is checked first: GetCallerIdentity tests the keys and AssumeRole tests the role.
        Optional<Outcome> refusal;
        try (StsClient client = sts.apply(aws)) {
            refusal = stsCall(state, "GetCallerIdentity", client::getCallerIdentity)
                    .or(() -> stsCall(state, "AssumeRole", () -> client.assumeRole(AssumeRoleRequest.builder()
                            .roleArn(aws.roleArn()).roleSessionName(aws.sessionName())
                            .durationSeconds(MIN_SESSION_SECONDS).build())));
        }
        if (refusal.isPresent()) {
            return refusal.get();
        }

        // A random offer id in LPG's form, which no offer has.
        String token = String.join(".", "amzn1", "lending", "offer",
                ctx.config().product().marketplace().toLowerCase(Locale.ROOT),
                UUID.randomUUID().toString().replace("-", "").substring(0, FAKE_OFFER_ID_LENGTH));
        try {
            ctx.client().getOffer(token);
            return Outcome.ok(state, "credentials OK, LPG reachable");
        } catch (LPGRequestException e) {
            if (Failures.lpgSays(e, 404, UNKNOWN_OFFER) || Failures.lpgSays(e, 400, UNKNOWN_OFFER)) {
                return Outcome.ok(state, "credentials OK, LPG accepted the call");
            }
            return failure(state, e instanceof LPGForbiddenException ? LPG_REJECTED : LPG_CALL_FAILED,
                    Failures.describe(e));
        } catch (Exception e) {
            return failure(state, LPG_CALL_FAILED, Failures.describe(e));
        }
    }

    private static Optional<Outcome> stsCall(RunState state, String call, Runnable request) {
        try {
            request.run();
            return Optional.empty();
        } catch (RuntimeException e) {
            String what = AwsCalls.refused(e) ? CREDENTIALS_FAILED : STS_CALL_FAILED;
            return Optional.of(failure(state, what, call + ": " + Failures.describe(e)));
        }
    }

    private static Outcome failure(RunState state, String what, String detail) {
        return Outcome.failed(state, what + " (" + detail + ")");
    }

    /** An STS client using only the IAM-user keys, at the global endpoint, with bounded calls. */
    static StsClient stsClient(AwsCredentials aws) {
        return AwsCalls.bounded(StsClient.builder()
                .region(Region.AWS_GLOBAL)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(aws.accessKey(), aws.secretKey()))))
                .build();
    }
}
