/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.cli.UatConfig;
import com.amazon.lending.uat.config.RunnerConfig;
import com.amazon.lending.uat.lambda.Handler;
import com.amazon.lending.uat.lambda.LambdaEnvironment;
import com.amazon.lending.uat.report.IdRun;
import com.amazon.lending.uat.steps.Domain;
import com.amazon.lending.uat.steps.ScenarioStart;
import com.amazon.lending.uat.steps.StepDispatcher;
import com.amazon.lending.uat.steps.StepPlan;
import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

class TemplateTest {
    static final Path TEMPLATE = Path.of("template", "uat-runner.yaml");
    private static final Object ABSENT = new Object();
    /** The happy test's state machine (the stack's StateMachineArn output, as before each test had its own). */
    static final String PARENT = "UatHappyPathD2D8D89C";
    /** The test machines' logical ids, by their name suffix. */
    static final Map<String, String> TESTS = orderedMap("Happy", PARENT, "AccountLock", "AccountLockTest",
            "Reject", "RejectTest", "Abandon", "AbandonTest", "All", "AllTest", "CleanupOnly", "CleanupOnlyTest",
            "FromId", "FromIdTest");
    static final List<String> STAGES = Domain.STAGES;
    private static JsonNode templateJson;

    @BeforeAll
    static void load() throws IOException {
        templateJson = new ObjectMapper(new YAMLFactory()).readTree(TEMPLATE.toFile());
    }

    @Test
    void hasExactlyTheseParameters() {
        like(templateJson.get("Parameters").get("PartnerCode"), Map.of("Type", "String"));
        like(templateJson.get("Parameters").get("Marketplace"), Map.of("Type", "String"));
        like(templateJson.get("Parameters").get("ProductCode"), Map.of("Type", "String"));
        like(templateJson.get("Parameters").get("Currency"), Map.of("Type", "String", "AllowedPattern", "^[A-Z]{3}$"));
        like(templateJson.get("Parameters").get("Endpoint"), Map.of("Type", "String",
                "AllowedValues", List.of("AP_TEST", "EU_TEST", "NA_TEST")));
        assertEquals(List.of("AP_TEST", "EU_TEST", "NA_TEST"),
                RunnerConfig.ALLOWED_ENDPOINTS.stream().map(Enum::name).sorted().toList());
        like(templateJson.get("Parameters").get("SecretName"), Map.of("Type", "String",
                "AllowedPattern", "^lpg-uat-runner[A-Za-z0-9/_+=.@-]*$"));
        like(templateJson.get("Parameters").get("LambdaMemoryMb"), Map.of("Type", "Number", "Default", "512",
                "AllowedValues", List.of("512", "1024", "2048", "3008")));
        like(templateJson.get("Parameters").get("CodeBucket"), Map.of("Type", "String",
                "AllowedPattern", "^lpg-uat-runner-[a-z0-9.-]+$"));
        like(templateJson.get("Parameters").get("CodeKey"), Map.of("Type", "String"));
        like(templateJson.get("Parameters").get("CodeObjectVersion"), Map.of("Type", "String", "Default", ""));
        like(templateJson.get("Parameters").get("PermissionsBoundaryArn"), Map.of("Type", "String", "Default", ""));
        like(templateJson.get("Parameters").get("AlarmTopicArn"), Map.of("Type", "String", "Default", ""));
        Set<String> names = new TreeSet<>();
        templateJson.get("Parameters").fieldNames().forEachRemaining(names::add);
        assertEquals(new TreeSet<>(List.of("PartnerCode", "Marketplace", "ProductCode", "Currency", "Endpoint",
                "SecretName", "LambdaMemoryMb", "CodeBucket", "CodeKey", "CodeObjectVersion",
                "PermissionsBoundaryArn", "AlarmTopicArn")),
                names);
    }

    @Test
    void lambdaCodeComesFromTheCodeParameters() {
        like(findResource("AWS::Lambda::Function").get("Properties"), Map.of("Code", Map.of(
                "S3Bucket", Map.of("Ref", "CodeBucket"),
                "S3Key", Map.of("Ref", "CodeKey"),
                "S3ObjectVersion", Map.of("Fn::If", List.of("HasCodeObjectVersion", Map.of("Ref", "CodeObjectVersion"),
                        Map.of("Ref", "AWS::NoValue"))))));
        assertEquals("{\"Fn::Not\":[{\"Fn::Equals\":[{\"Ref\":\"CodeObjectVersion\"},\"\"]}]}",
                templateJson.get("Conditions").get("HasCodeObjectVersion").toString());
    }

    @Test
    void secretIsEmptyAndRetainedExceptOnAFailedCreate() {
        like(findResource("AWS::Logs::LogGroup"), Map.of("DeletionPolicy", "RetainExceptOnCreate",
                "UpdateReplacePolicy", "Retain"));
        like(findResource("AWS::KMS::Key"), Map.of("DeletionPolicy", "RetainExceptOnCreate",
                "UpdateReplacePolicy", "Retain"));
        like(findResource("AWS::SecretsManager::ResourcePolicy"), Map.of("DeletionPolicy", "RetainExceptOnCreate",
                "UpdateReplacePolicy", "Retain"));
        like(findResource("AWS::SecretsManager::Secret"), Map.of(
                "DeletionPolicy", "RetainExceptOnCreate",
                "UpdateReplacePolicy", "Retain",
                "Properties", Map.of(
                        "SecretString", ABSENT,
                        "GenerateSecretString", ABSENT)));
    }

    @Test
    void lambdaIsJava17WithParameterisedMemoryAndFiveMinutes() {
        like(findResource("AWS::Lambda::Function").get("Properties"), Map.of(
                "Runtime", "java17.al2023",
                "Handler", Handler.class.getName() + "::handleRequest",
                "MemorySize", Map.of("Ref", "LambdaMemoryMb"),
                "Timeout", 300,
                "Role", Map.of("Fn::GetAtt", List.of("RunnerRoleBA0605C0", "Arn")),
                "LoggingConfig", Map.of("LogGroup", Map.of("Ref", logicalId("AWS::Logs::LogGroup")))));
        assertEquals(json("""
                {"CURRENCY": {"Ref": "Currency"}, "ENDPOINT": {"Ref": "Endpoint"},
                 "MARKETPLACE": {"Ref": "Marketplace"},
                 "PARTNER_CODE": {"Ref": "PartnerCode"}, "PRODUCT_CODE": {"Ref": "ProductCode"},
                 "SECRET_ARN": {"Ref": "PartnerSecret"}}"""),
                findResource("AWS::Lambda::Function").get("Properties").get("Environment").get("Variables"));
        Set<String> names = new TreeSet<>();
        findResource("AWS::Lambda::Function").get("Properties").get("Environment").get("Variables").fieldNames()
                .forEachRemaining(names::add);
        assertEquals(new TreeSet<>(List.of(LambdaEnvironment.CURRENCY, LambdaEnvironment.ENDPOINT,
                LambdaEnvironment.MARKETPLACE, LambdaEnvironment.PARTNER_CODE,
                LambdaEnvironment.PRODUCT_CODE, LambdaEnvironment.SECRET_ARN)), names);
    }

    @Test
    void logGroupIsEncryptedWithTheStackKeyAndKeepsThirtyDays() {
        assertEquals(json("""
                {"KmsKeyId": {"Fn::GetAtt": ["PartnerSecretKeyE6E93E02", "Arn"]},
                 "LogGroupName": {"Fn::Sub": "${AWS::StackName}-logs"}, "RetentionInDays": 30}"""),
                findResource("AWS::Logs::LogGroup").get("Properties"));
    }

    @Test
    void theStackHasExactlyTheseResourceTypes() {
        List<String> types = new ArrayList<>();
        templateJson.get("Resources").forEach(r -> types.add(r.get("Type").asText()));
        types.sort(null);
        List<String> expected = new ArrayList<>(List.of("AWS::CloudWatch::Alarm", "AWS::CloudWatch::Alarm",
                "AWS::CloudWatch::Alarm",
                "AWS::IAM::Policy", "AWS::IAM::Policy", "AWS::IAM::Role", "AWS::IAM::Role", "AWS::IAM::Role",
                "AWS::KMS::Key", "AWS::Lambda::Function", "AWS::Logs::LogGroup", "AWS::SecretsManager::ResourcePolicy",
                "AWS::SecretsManager::Secret"));
        for (int i = 0; i < TESTS.size() + STAGES.size(); i++) {
            expected.add("AWS::StepFunctions::StateMachine");
        }
        assertEquals(expected, types);
    }

    @Test
    void iamIsExactlyTheseStatements() {
        JsonNode runner = templateJson.get("Resources").get("RunnerRoleBA0605C0").get("Properties");
        assertEquals(trust("lambda.amazonaws.com"), runner.get("AssumeRolePolicyDocument"));
        assertEquals(json("""
                [{"PolicyName": "UatRunner", "PolicyDocument": {"Version": "2012-10-17", "Statement": [
                  {"Action": "secretsmanager:GetSecretValue", "Effect": "Allow", "Resource": {"Ref": "PartnerSecret"}},
                  {"Action": "kms:Decrypt", "Effect": "Allow",
                   "Resource": {"Fn::GetAtt": ["PartnerSecretKeyE6E93E02", "Arn"]},
                   "Condition": {"StringEquals": {"kms:ViaService": {
                     "Fn::Sub": "secretsmanager.${AWS::Region}.amazonaws.com"}}}},
                  {"Action": ["logs:CreateLogStream", "logs:PutLogEvents"], "Effect": "Allow",
                   "Resource": {"Fn::GetAtt": ["RunnerLogsF9B1C0E8", "Arn"]}}]}}]"""),
                runner.get("Policies"));
        JsonNode stateMachineRole = templateJson.get("Resources").get("UatHappyPathRole1DDE5F27").get("Properties");
        JsonNode childRole = templateJson.get("Resources").get("UatStageRole").get("Properties");
        assertEquals(trust("states.amazonaws.com"), stateMachineRole.get("AssumeRolePolicyDocument"));
        assertEquals(trust("states.amazonaws.com"), childRole.get("AssumeRolePolicyDocument"));
        assertEquals(List.of("AssumeRolePolicyDocument", "PermissionsBoundary", "Policies"), fieldNames(runner));
        assertEquals(List.of("AssumeRolePolicyDocument", "PermissionsBoundary"), fieldNames(stateMachineRole));
        assertEquals(List.of("AssumeRolePolicyDocument", "PermissionsBoundary"), fieldNames(childRole));
        JsonNode boundary = json("""
                {"Fn::If": ["HasPermissionsBoundary", {"Ref": "PermissionsBoundaryArn"}, {"Ref": "AWS::NoValue"}]}""");
        assertEquals(boundary, runner.get("PermissionsBoundary"));
        assertEquals(boundary, stateMachineRole.get("PermissionsBoundary"));
        assertEquals(boundary, childRole.get("PermissionsBoundary"));
        assertEquals("{\"Fn::Not\":[{\"Fn::Equals\":[{\"Ref\":\"PermissionsBoundaryArn\"},\"\"]}]}",
                templateJson.get("Conditions").get("HasPermissionsBoundary").toString());
        String invoke = """
                {"Action": "lambda:InvokeFunction", "Effect": "Allow", "Resource": [
                  {"Fn::GetAtt": ["UatRunner496F9A21", "Arn"]}, {"Fn::Sub": "${UatRunner496F9A21.Arn}:*"}]}""";
        String execution = "{\"Fn::Sub\": \"arn:${AWS::Partition}:states:${AWS::Region}:${AWS::AccountId}:execution:"
                + "${%sStage.Name}:*\"}";
        assertEquals(json("""
                {"PolicyName": "UatHappyPathRoleDefaultPolicy4F51C326",
                 "Roles": [{"Ref": "UatHappyPathRole1DDE5F27"}],
                 "PolicyDocument": {"Version": "2012-10-17", "Statement": [%s,
                   {"Action": "states:StartExecution", "Effect": "Allow", "Resource": [%s]},
                   {"Action": ["states:DescribeExecution", "states:StopExecution"], "Effect": "Allow",
                    "Resource": [%s]},
                   {"Action": ["events:PutTargets", "events:PutRule", "events:DescribeRule"], "Effect": "Allow",
                    "Resource": {"Fn::Sub": "arn:${AWS::Partition}:events:${AWS::Region}:${AWS::AccountId}:rule/\
                StepFunctionsGetEventsForStepFunctionsExecutionRule"}}]}}""".formatted(invoke,
                String.join(", ", STAGES.stream().map(s -> "{\"Ref\": \"" + s + "Stage\"}").toList()),
                String.join(", ", STAGES.stream().map(execution::formatted).toList()))),
                templateJson.get("Resources").get("UatHappyPathRoleDefaultPolicy4F51C326").get("Properties"));
        assertEquals(json("""
                {"PolicyName": "UatStageRolePolicy", "Roles": [{"Ref": "UatStageRole"}],
                 "PolicyDocument": {"Version": "2012-10-17", "Statement": [%s]}}""".formatted(invoke)),
                templateJson.get("Resources").get("UatStageRolePolicy").get("Properties"));
        assertFalse(templateJson.toString().contains("\"NotAction\"") || templateJson.toString().contains(
                "\"NotResource\"") || templateJson.toString().contains("\"NotPrincipal\""));
    }

    @Test
    void theKeyIsManagedByThisAccountAndUsedOnlyThroughSecretsManagerAndForTheLogGroup() {
        assertEquals(json("""
                {"Version": "2012-10-17", "Statement": [{"Action": ["kms:CreateAlias", "kms:Describe*", "kms:Enable*",
                   "kms:List*", "kms:Put*", "kms:Update*", "kms:Revoke*", "kms:Disable*", "kms:Get*", "kms:Delete*",
                   "kms:TagResource", "kms:UntagResource", "kms:ScheduleKeyDeletion", "kms:CancelKeyDeletion",
                   "kms:RotateKeyOnDemand"], "Effect": "Allow", "Resource": "*",
                  "Principal": {"AWS": {"Fn::Sub": "arn:${AWS::Partition}:iam::${AWS::AccountId}:root"}},
                  "Condition": {"StringEquals": {"aws:PrincipalAccount": {"Ref": "AWS::AccountId"}}}},
                 {"Action": ["kms:Encrypt", "kms:Decrypt", "kms:ReEncrypt*", "kms:GenerateDataKey*"], "Effect": "Allow",
                  "Resource": "*",
                  "Principal": {"AWS": {"Fn::Sub": "arn:${AWS::Partition}:iam::${AWS::AccountId}:root"}},
                  "Condition": {"StringEquals": {"aws:PrincipalAccount": {"Ref": "AWS::AccountId"},
                    "kms:ViaService": {"Fn::Sub": "secretsmanager.${AWS::Region}.amazonaws.com"}}}},
                 {"Action": ["kms:Encrypt*", "kms:Decrypt*", "kms:ReEncrypt*", "kms:GenerateDataKey*",
                   "kms:Describe*"], "Effect": "Allow", "Resource": "*",
                  "Principal": {"Service": {"Fn::Sub": "logs.${AWS::Region}.amazonaws.com"}},
                  "Condition": {"ArnEquals": {"kms:EncryptionContext:aws:logs:arn": {"Fn::Sub":
                    "arn:${AWS::Partition}:logs:${AWS::Region}:${AWS::AccountId}:log-group:${AWS::StackName}-logs"}}}}
                ]}"""),
                findResource("AWS::KMS::Key").get("Properties").get("KeyPolicy"));
    }

    @Test
    void eachTestsStateMachineIsNamedAfterTheStackAndTheTestAndEachStageAfterTheStack() {
        List<String> machines = new ArrayList<>(TestCase.MACHINES);
        machines.add("FromId");
        assertEquals(machines, List.copyOf(TESTS.keySet()));
        TESTS.forEach((test, logical) -> assertEquals(json("{\"Fn::Sub\": \"" + PolicyDocsTest.STATE_MACHINE_PREFIX
                + "${AWS::StackName}-" + test + "\"}"), templateJson.get("Resources").get(logical).get("Properties")
                .get("StateMachineName")));
        for (String stage : STAGES) {
            assertEquals(json("{\"Fn::Sub\": \"" + PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}-Stage-"
                    + stage + "\"}"), templateJson.get("Resources").get(stage + "Stage").get("Properties")
                    .get("StateMachineName"));
        }
    }

    @Test
    void everyStateMachineNameFitsStepFunctionsEightyCharactersWithTheLongestStackName() {
        String longest = UatConfig.DEFAULT_STACK_NAME + "a".repeat(UatConfig.MAX_STACK_NAME
                - UatConfig.DEFAULT_STACK_NAME.length());
        int[] most = {0};
        templateJson.get("Resources").forEach(r -> {
            if ("AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                String name = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText()
                        .replace("${AWS::StackName}", longest);
                assertTrue(name.length() <= 80, name + " is " + name.length());
                most[0] = Math.max(most[0], name.length());
            }
        });
        assertEquals(80, most[0], "the limit is tight: one more character would not fit");
    }

    @Test
    void onlyTheRunnersRoleReadsTheSecret() {
        assertEquals(json("""
                {"SecretId": {"Ref": "PartnerSecret"}, "BlockPublicPolicy": true, "ResourcePolicy": {
                  "Version": "2012-10-17", "Statement": [{"Sid": "OnlyTheRunnerReadsIt", "Effect": "Deny",
                    "Principal": "*", "Action": "secretsmanager:GetSecretValue", "Resource": "*",
                    "Condition": {"ArnNotEquals": {"aws:PrincipalArn": {"Fn::GetAtt": ["RunnerRoleBA0605C0", "Arn"]}}}},
                   {"Sid": "OnlyTheRunnerFunctionReadsIt", "Effect": "Deny", "Principal": "*",
                    "Action": "secretsmanager:GetSecretValue", "Resource": "*", "Condition": {"ArnNotEquals":
                      {"lambda:SourceFunctionArn": {"Fn::GetAtt": ["UatRunner496F9A21", "Arn"]}}}}
                  ]}}"""), findResource("AWS::SecretsManager::ResourcePolicy").get("Properties"));
    }

    @Test
    void theStateMachinesRunAsTheirRolesOnceTheirPoliciesAreAttached() {
        for (Map.Entry<String, String> test : TESTS.entrySet()) {
            String logical = test.getValue();
            JsonNode stateMachine = templateJson.get("Resources").get(logical);
            // The run tests start stages; CleanupOnly starts none, so it runs as the stages' invoke-only role.
            boolean cleanup = TestCase.CLEANUP_ONLY.equals(test.getKey());
            assertEquals(json(cleanup ? "{\"Fn::GetAtt\": [\"UatStageRole\", \"Arn\"]}"
                    : "{\"Fn::GetAtt\": [\"UatHappyPathRole1DDE5F27\", \"Arn\"]}"),
                    stateMachine.get("Properties").get("RoleArn"), logical);
            assertEquals(json(cleanup ? "[\"UatStageRolePolicy\"]" : "[\"UatHappyPathRoleDefaultPolicy4F51C326\"]"),
                    stateMachine.get("DependsOn"), logical);
        }
        for (String stage : STAGES) {
            JsonNode child = templateJson.get("Resources").get(stage + "Stage");
            assertEquals(json("{\"Fn::GetAtt\": [\"UatStageRole\", \"Arn\"]}"), child.get("Properties").get("RoleArn"));
            assertEquals(json("[\"UatStageRolePolicy\"]"), child.get("DependsOn"));
        }
    }

    @Test
    void outputsAreEachTestsStateMachineAndTheSecret() {
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("StateMachineArn", Map.of("Value", Map.of("Ref", PARENT))); // the Happy test's, as before
        TESTS.forEach((test, logical) -> outputs.put(test + "StateMachineArn", Map.of("Value", Map.of("Ref", logical))));
        outputs.put("SecretArn", Map.of("Value", Map.of("Ref", "PartnerSecret")));
        assertEquals(Support.mapper().valueToTree(outputs), templateJson.get("Outputs"));
    }

    @Test
    void theSubstitutionsAreTheRunnerAndTheHappyTestsStagesAndTheStagesNameTheTests() {
        assertEquals(json("""
                {"RunnerArn": {"Fn::GetAtt": ["UatRunner496F9A21", "Arn"]},
                 "OfferArn": {"Ref": "OfferStage"}, "ApplicationArn": {"Ref": "ApplicationStage"},
                 "AccountLockArn": {"Ref": "AccountLockStage"}, "CreditApprovalArn": {"Ref": "CreditApprovalStage"},
                 "LoanArn": {"Ref": "LoanStage"}, "RepaymentsArn": {"Ref": "RepaymentsStage"},
                 "ReportingArn": {"Ref": "ReportingStage"}}"""),
                templateJson.get("Resources").get(PARENT).get("Properties").get("DefinitionSubstitutions"));
        for (String stage : STAGES) {
            assertEquals(json("{\"RunnerArn\": {\"Fn::GetAtt\": [\"UatRunner496F9A21\", \"Arn\"]}, \"TestPrefix\":"
                    + " {\"Fn::Sub\": \"" + PolicyDocsTest.STATE_MACHINE_PREFIX + "${AWS::StackName}\"}}"),
                    templateJson.get("Resources").get(stage + "Stage").get("Properties").get("DefinitionSubstitutions"));
        }
    }

    @Test
    void secretUsesARotatingKey() {
        like(findResource("AWS::KMS::Key"), Map.of("Properties", Map.of("EnableKeyRotation", true)));
        assertEquals(json("[{\"Key\": \"lpg-uat-runner:stack\", \"Value\": {\"Ref\": \"AWS::StackName\"}}]"),
                findResource("AWS::KMS::Key").get("Properties").get("Tags"));
        JsonNode keyArn = Support.mapper().valueToTree(
                Map.of("Fn::GetAtt", List.of(logicalId("AWS::KMS::Key"), "Arn")));
        assertEquals(keyArn, findResource("AWS::SecretsManager::Secret").get("Properties").get("KmsKeyId"));
    }

    @Test
    void failedTimedOutOrStoppedExecutionsOfAnyTestRaiseAnAlarm() {
        Map<String, List<String>> alarms = orderedMap("RunFailedAlarm2D8E4400", List.of("Happy", "AccountLock", "All"),
                "RunFailedAlarmOtherTests", List.of("Reject", "Abandon", "CleanupOnly"),
                "RunFailedAlarmFromId", List.of("FromId"));
        List<String> covered = new ArrayList<>();
        alarms.forEach((logical, tests) -> {
            JsonNode alarm = templateJson.get("Resources").get(logical);
            assertEquals("AWS::CloudWatch::Alarm", alarm.get("Type").asText());
            like(alarm.get("Properties"), Map.of("Threshold", 1, "EvaluationPeriods", 1,
                    "ComparisonOperator", "GreaterThanOrEqualToThreshold", "TreatMissingData", "notBreaching",
                    "AlarmActions", Map.of("Fn::If", List.of("HasAlarmTopic", List.of(Map.of("Ref", "AlarmTopicArn")),
                            Map.of("Ref", "AWS::NoValue")))));
            List<String> ids = new ArrayList<>();
            List<Object> metrics = new ArrayList<>();
            for (String test : tests) {
                covered.add(test);
                for (String[] m : new String[][] {{"failed", "ExecutionsFailed"}, {"timedOut", "ExecutionsTimedOut"},
                    {"aborted", "ExecutionsAborted"}}) {
                    ids.add(m[0] + test);
                    metrics.add(Map.of("Id", m[0] + test, "ReturnData", false, "MetricStat", Map.of("Period", 300,
                            "Stat", "Sum", "Metric", Map.of("MetricName", m[1], "Namespace", "AWS/States",
                                    "Dimensions", List.of(Map.of("Name", "StateMachineArn",
                                            "Value", Map.of("Ref", TESTS.get(test))))))));
                }
            }
            metrics.add(0, Map.of("Expression", String.join(" + ", ids.stream().map(i -> "FILL(" + i + ", 0)")
                    .toList()), "Id", "expr_1", "ReturnData", true));
            assertEquals(Support.mapper().valueToTree(metrics), alarm.get("Properties").get("Metrics"), logical);
            assertTrue(metrics.size() <= 10, "an alarm takes at most 10 metrics, the expression included");
        });
        assertEquals(new TreeSet<>(TESTS.keySet()), new TreeSet<>(covered), "every test's machine, once");
        assertEquals(covered.size(), new TreeSet<>(covered).size());
        assertEquals("{\"Fn::Not\":[{\"Fn::Equals\":[{\"Ref\":\"AlarmTopicArn\"},\"\"]}]}",
                templateJson.get("Conditions").get("HasAlarmTopic").toString());
    }

    /**
     * A run from an id lists, counts and marks NOT RUN its stage's steps from {@link IdRun#stageSteps}: they are the
     * steps the stage's machine in this template runs, found here by running it, for every scenario and lock.
     */
    @Test
    void eachStageMachineRunsTheStepsARunFromAnIdListsForIt() {
        for (String stage : STAGES) {
            JsonNode machine = templateJson.get("Resources").get(stage + "Stage").get("Properties").get("Definition");
            String name = "uat-1-fromid-" + FromIdMachineTest.TAGS.get(stage);
            for (String scenario : StepPlan.ALL_SCENARIOS) {
                for (boolean lock : List.of(false, true)) {
                    ObjectNode input = Support.mapper().createObjectNode();
                    input.putObject("input");
                    input.putObject("state").putArray("results");
                    input.putObject("scenario").put("name", scenario).put("start", ScenarioStart.stepName(scenario));
                    input.put("AWS_STEP_FUNCTIONS_STARTED_BY_EXECUTION_ID", MachineRun.EXECUTION_ARN
                            + "${TestPrefix}-FromId:uat-1");
                    MachineRun run = new MachineRun((call, payload) -> "ApproveApplication".equals(call.step())
                            ? ((ObjectNode) call.state().deepCopy()).put("accountLockRequired", lock) : call.state())
                            .start(machine, input, "Stage-" + stage, name);
                    String what = stage + " " + scenario + (lock ? " locked" : "");
                    assertTrue(run.end().succeeded(), what + ": " + run.end().cause());
                    // The offer stage first runs the scenario's start, which no report counts or lists.
                    assertEquals(run.steps().stream().filter(s -> ScenarioStart.scenarioOf(s).isEmpty()).toList(),
                            IdRun.stageSteps(stage, scenario, lock), what);
                }
            }
        }
        assertEquals("not a stage: Done", assertThrows(IllegalArgumentException.class,
                () -> IdRun.stageSteps("Done", StepPlan.HAPPY, false)).getMessage());
    }

    @Test
    void everyTaskNamesARegisteredStep() {
        StepDispatcher steps = StepDispatcher.defaultSteps();
        Set<String> named = new TreeSet<>();
        List<JsonNode> all = new ArrayList<>();
        templateJson.get("Resources").forEach(r -> {
            if ("AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                r.get("Properties").get("Definition").get("States").forEach(all::add);
            }
        });
        for (JsonNode state : all) {
            if ("Task".equals(state.get("Type").asText()) && state.get("Parameters").has("step")) {
                named.add(state.get("Parameters").get("step").asText());
            } else if (state.path("Result").has("start")) {
                named.add(state.get("Result").get("start").asText()); // the scenario's StartScenario step
            }
        }
        named.forEach(step -> assertEquals(step, steps.get(step).name()));
        Set<String> expected = new TreeSet<>(StepPlan.stepNames());
        expected.addAll(Set.of(StepPlan.CLEANUP, StepPlan.CLEANUP_ONLY, "StartFromId"));
        assertEquals(expected, named);
    }

    private static String logicalId(String type) {
        return templateJson.get("Resources").properties().stream()
                .filter(r -> type.equals(r.getValue().get("Type").asText()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
    }

    private static JsonNode findResource(String type) {
        return templateJson.get("Resources").get(logicalId(type));
    }

    /**
     * Asserts {@code actual} has every key of an expected map (deeply), the same list elements, and no {@link #ABSENT}
     * key.
     */
    private static void like(JsonNode actual, Object expected) {
        if (expected instanceof Map<?, ?> map) {
            assertTrue(actual != null && actual.isObject(), "expected an object, got " + actual);
            map.forEach((key, value) -> {
                if (value == ABSENT) {
                    assertFalse(actual.has(key.toString()), key + " must be absent");
                } else {
                    like(actual.get(key.toString()), value);
                }
            });
        } else if (expected instanceof List<?> list) {
            assertTrue(actual != null && actual.isArray() && actual.size() == list.size(), list + " vs " + actual);
            for (int i = 0; i < list.size(); i++) {
                like(actual.get(i), list.get(i));
            }
        } else {
            assertEquals(Support.mapper().valueToTree(expected), actual);
        }
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static JsonNode json(String text) {
        try {
            return Support.mapper().readTree(text);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode trust(String service) {
        return json("{\"Version\": \"2012-10-17\", \"Statement\": [{\"Action\": \"sts:AssumeRole\","
                + " \"Effect\": \"Allow\", \"Principal\": {\"Service\": \"" + service + "\"},"
                + " \"Condition\": {\"StringEquals\": {\"aws:SourceAccount\": {\"Ref\": \"AWS::AccountId\"}}}}]}");
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> orderedMap(Object... keysAndValues) {
        Map<String, V> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], (V) keysAndValues[i + 1]);
        }
        return map;
    }
}
