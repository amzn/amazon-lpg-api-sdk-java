/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.uat.steps.Support;
import com.amazon.lending.uat.steps.TestCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

class PolicyDocsTest {
    static final String PREFIX = "lpg-uat-runner";
    static final String STATE_MACHINE_PREFIX = "ConnectionTest-";
    private static JsonNode template;
    private static JsonNode deployer;
    private static JsonNode run;
    private static JsonNode boundary;

    @BeforeAll
    static void load() throws IOException {
        template = new ObjectMapper(new YAMLFactory()).readTree(TemplateTest.TEMPLATE.toFile());
        deployer = policy("deployer-policy.json");
        run = policy("run-policy.json");
        boundary = policy("runner-boundary-policy.json");
    }

    @Test
    void theBoundaryAllowsExactlyWhatTheStacksRolesAreGranted() {
        JsonNode resources = template.get("Resources");
        List<JsonNode> granted = new ArrayList<>();
        resources.get("RunnerRoleBA0605C0").get("Properties").get("Policies")
                .forEach(p -> p.get("PolicyDocument").get("Statement").forEach(granted::add));
        resources.get("UatHappyPathRoleDefaultPolicy4F51C326").get("Properties").get("PolicyDocument")
                .get("Statement").forEach(granted::add);
        resources.get("UatStageRolePolicy").get("Properties").get("PolicyDocument").get("Statement")
                .forEach(granted::add);

        assertEquals(actions(granted), actions(statements(boundary)));
    }

    @Test
    void stateMachineResourcesAreTheTemplatesName() {
        Set<String> resources = new TreeSet<>();
        for (JsonNode statement : statements(deployer, run)) {
            if ("Deny".equals(statement.get("Effect").asText())) {
                continue; // aRunOnlyUserCannotStartOrStopAStage
            }
            values(statement.get("Resource")).stream().filter(r -> r.startsWith("arn:aws:states:"))
                    .forEach(resources::add);
        }

        assertEquals(Set.of("arn:aws:states:*:*:stateMachine:" + STATE_MACHINE_PREFIX + PREFIX + "*",
                "arn:aws:states:*:*:execution:" + STATE_MACHINE_PREFIX + PREFIX + "*:*"), resources);
    }

    @Test
    void theBoundaryLetsTheTestsFollowTheirStagesAndNoOtherMachine() {
        String stack = PREFIX + "-x";
        String arn = "arn:aws:states:us-west-2:123456789012:";
        List<JsonNode> granted = new ArrayList<>();
        template.get("Resources").get("UatHappyPathRoleDefaultPolicy4F51C326").get("Properties").get("PolicyDocument")
                .get("Statement").forEach(granted::add);
        int checked = 0;
        for (JsonNode statement : granted) {
            for (String action : values(statement.get("Action"))) {
                if (!action.startsWith("states:") && !action.startsWith("events:")) {
                    continue;
                }
                for (JsonNode resource : statement.get("Resource").isArray() ? statement.get("Resource")
                        : List.of(statement.get("Resource"))) {
                    // A stage's Ref is its ARN; ${<Stage>.Name} its name; the rest the region and account.
                    String resolved = resource.has("Ref")
                            ? arn + "stateMachine:" + STATE_MACHINE_PREFIX + stack + "-Stage-" + resource.get("Ref").asText()
                                    .replace("Stage", "")
                            : resource.get("Fn::Sub").asText().replace("${AWS::Partition}", "aws")
                                    .replace("${AWS::Region}", "us-west-2").replace("${AWS::AccountId}", "123456789012")
                                    .replaceAll("\\$\\{(\\w+)Stage\\.Name}", STATE_MACHINE_PREFIX + stack + "-Stage-$1");
                    // An execution ARN in place of the glob's run name (its last *).
                    assertTrue(allows(action, resolved.endsWith(":*") ? resolved.substring(0, resolved.length() - 1)
                            + "run-1" : resolved),
                            action + " on " + resolved);
                    checked++;
                }
            }
        }
        int stages = TemplateTest.STAGES.size();
        assertEquals(stages + stages * 2 + 3, checked, "StartExecution on each stage, Describe/Stop on their runs, the rule");
        // Every state machine of the template that is not a stage: the tests' (and any other).
        List<String> others = new ArrayList<>();
        template.get("Resources").forEach(r -> {
            if ("AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                String name = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText()
                        .replace("${AWS::StackName}", stack);
                if (!name.contains("-Stage-")) {
                    others.add(name);
                }
            }
        });
        assertEquals(TestCase.MACHINES.size() + 1, others.size(), "each test's machine, and FromId");
        for (String machine : others) {
            assertFalse(allows("states:StartExecution", arn + "stateMachine:" + machine), machine);
            assertFalse(allows("states:StopExecution", arn + "execution:" + machine + ":run-1"), machine);
        }
    }

    /** Whether a boundary statement allows {@code action} on {@code resource} (its globs, * matching anything). */
    private static boolean allows(String action, String resource) {
        return statements(boundary).stream().filter(st -> values(st.get("Action")).contains(action))
                .flatMap(st -> values(st.get("Resource")).stream())
                .anyMatch(pattern -> glob(pattern).matcher(resource).matches());
    }

    @Test
    void aRunOnlyUserCannotStartOrStopAStage() {
        List<JsonNode> denies = statements(run).stream().filter(st -> "Deny".equals(st.get("Effect").asText())).toList();
        assertEquals(List.of("states:StartExecution", "states:StopExecution"),
                denies.stream().map(d -> d.get("Action").asText()).toList(), "the two Denies");
        String machines = "arn:aws:states:*:*:stateMachine:" + STATE_MACHINE_PREFIX + PREFIX + "*-Stage-*";
        assertEquals(List.of(machines, machines.replace(":stateMachine:", ":execution:") + ":*"),
                denies.stream().map(d -> d.get("Resource").asText()).toList());
        // They name every stage machine and its runs, and no test machine or run (UatConfig refuses a stack name with
        // -Stage- in it); stopping a test still stops its stage, as the test's role does that.
        Pattern start = glob(denies.get(0).get("Resource").asText());
        Pattern stop = glob(denies.get(1).get("Resource").asText());
        template.get("Resources").forEach(r -> {
            if ("AWS::StepFunctions::StateMachine".equals(r.get("Type").asText())) {
                String name = r.get("Properties").get("StateMachineName").get("Fn::Sub").asText()
                        .replace("${AWS::StackName}", PREFIX + "-x");
                assertEquals(name.contains("-Stage-"), start.matcher("arn:aws:states:us-west-2:1:stateMachine:"
                        + name).matches(), name);
                assertEquals(name.contains("-Stage-"), stop.matcher("arn:aws:states:us-west-2:1:execution:"
                        + name + ":run-1-happy-offer").matches(), name);
            }
        });
    }

    /** A policy resource glob as a pattern: * matches anything, the rest only itself. */
    private static Pattern glob(String glob) {
        return Pattern.compile(Pattern.quote(glob).replace("*", "\\E.*\\Q"));
    }

    @Test
    void secretAndCodeBucketResourcesMatchTheParametersPatterns() {
        assertTrue(template.get("Parameters").get("SecretName").get("AllowedPattern").asText()
                .startsWith("^" + PREFIX + "["));
        assertTrue(template.get("Parameters").get("CodeBucket").get("AllowedPattern").asText()
                .startsWith("^" + PREFIX + "-["));
        assertTrue(resources(deployer).contains("arn:aws:secretsmanager:*:*:secret:" + PREFIX + "*"));
        assertTrue(resources(deployer).containsAll(List.of("arn:aws:s3:::" + PREFIX + "-*",
                "arn:aws:s3:::" + PREFIX + "-*/*")));
    }

    @Test
    void everyTagConditionNamesTheKeysTag() {
        String tag = template.get("Resources").get("PartnerSecretKeyE6E93E02").get("Properties").get("Tags").get(0)
                .get("Key").asText();
        Set<String> keys = new TreeSet<>();
        for (JsonNode statement : statements(deployer, boundary)) {
            statement.path("Condition").forEach(operator -> operator.fieldNames().forEachRemaining(key -> {
                if (key.contains("Tag/")) {
                    keys.add(key);
                }
            }));
        }

        assertEquals(Set.of("aws:RequestTag/" + tag, "aws:ResourceTag/" + tag), keys);
    }

    @Test
    void theDeployerCreatesRolesOnlyWithTheBoundary() {
        List<JsonNode> creating = statements(deployer).stream().filter(s -> values(s.get("Action")).contains(
                "iam:CreateRole")).toList();

        assertEquals(1, creating.size());
        for (JsonNode statement : creating) {
            assertEquals("arn:aws:iam::*:policy/" + PREFIX + "-boundary",
                    statement.get("Condition").get("StringLike").get("iam:PermissionsBoundary").asText());
        }
    }

    @Test
    void onlyTheRunnerLambdaReadsTheSecret() {
        assertFalse(actions(statements(deployer, run)).stream().anyMatch(a -> List.of("secretsmanager:GetSecretValue",
                "secretsmanager:Get*", "secretsmanager:*", "*").contains(a)));
        List<JsonNode> reads = statements(boundary).stream().filter(s -> values(s.get("Action")).stream()
                .anyMatch(a -> a.equals("secretsmanager:GetSecretValue") || a.equals("secretsmanager:*"))).toList();

        assertEquals(1, reads.size());
        for (JsonNode read : reads) {
            assertEquals("arn:aws:lambda:*:*:function:" + PREFIX + "*",
                    read.get("Condition").get("ArnLike").get("lambda:SourceFunctionArn").asText());
        }
    }

    @Test
    void theDeployerChangesRolesCodeAndPoliciesOnlyThroughCloudFormation() {
        Set<String> direct = new TreeSet<>();
        for (JsonNode statement : statements(deployer)) {
            boolean viaStack = statement.path("Condition").path("ForAnyValue:StringEquals").path("aws:CalledVia")
                    .toString().equals("[\"cloudformation.amazonaws.com\"]");
            values(statement.get("Action")).stream().filter(a -> a.startsWith("iam:") || a.startsWith("lambda:")
                    || a.startsWith("states:") && !a.equals("states:ListExecutions") || a.endsWith("ResourcePolicy")
                    || a.equals("kms:PutKeyPolicy"))
                    .filter(a -> !viaStack).forEach(direct::add);
        }

        assertEquals(Set.of(), direct);
    }

    private static JsonNode policy(String file) throws IOException {
        return Support.mapper().readTree(Path.of("docs", file).toFile());
    }

    private static List<JsonNode> statements(JsonNode... policies) {
        List<JsonNode> statements = new ArrayList<>();
        for (JsonNode policy : policies) {
            policy.get("Statement").forEach(statements::add);
        }
        return statements;
    }

    private static Set<String> actions(List<JsonNode> statements) {
        Set<String> actions = new TreeSet<>();
        statements.forEach(s -> actions.addAll(values(s.get("Action"))));
        return actions;
    }

    private static Set<String> resources(JsonNode policy) {
        Set<String> resources = new TreeSet<>();
        statements(policy).forEach(s -> resources.addAll(values(s.get("Resource"))));
        return resources;
    }

    /** A policy field's string values, none for a template intrinsic; any other shape fails. */
    private static List<String> values(JsonNode field) {
        List<String> values = new ArrayList<>();
        if (field == null || field.isObject() && field.size() == 1 && field.fieldNames().next().matches("Ref|Fn::.*")) {
            return values;
        }
        if (field.isTextual()) {
            values.add(field.asText());
            return values;
        }
        assertTrue(field.isArray(), "not a policy value: " + field);
        field.forEach(v -> {
            assertTrue(v.isTextual(), "not a policy value: " + v);
            values.add(v.asText());
        });
        return values;
    }
}
