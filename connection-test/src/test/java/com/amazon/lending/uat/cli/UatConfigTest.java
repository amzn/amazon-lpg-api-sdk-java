/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class UatConfigTest {
    @TempDir
    Path dir;

    private UatConfig load(String text) throws IOException {
        return UatConfig.load(Files.writeString(dir.resolve("uat.config"), text));
    }

    private String refused(String text) {
        return assertThrows(IllegalArgumentException.class, () -> load(text)).getMessage();
    }

    @Test
    void loadsTheSettingsWithDefaultsAndTrimmedValues() throws IOException {
        UatConfig config = load("# a comment\n\n" + UatConfigs.with("region= eu-west-1 \n"));

        assertEquals(UatConfig.DEFAULT_STACK_NAME, config.stackName());
        assertEquals("eu-west-1", config.region());
        assertEquals(dir.resolve("secret.json"), config.secretFile());
        assertEquals(512, config.lambdaMemoryMb());
        assertEquals("NA_TEST", config.settings().endpoint());
        assertEquals("lpg-uat-runner/test", config.secretName());
    }

    @Test
    void keepsAnAbsoluteSecretFileAndANamedStack() throws IOException {
        Path elsewhere = dir.resolve("other").resolve("s.json").toAbsolutePath();
        UatConfig config = load(UatConfigs.with("secretFile=" + elsewhere
                + "\nstackName=lpg-uat-runner-x\nlambdaMemoryMb=512\n"));

        assertEquals(elsewhere, config.secretFile());
        assertEquals("lpg-uat-runner-x", config.stackName());
        assertEquals(512, config.lambdaMemoryMb());
        assertEquals(512, load(UatConfigs.with("lambdaMemoryMb=\n")).lambdaMemoryMb());
        assertEquals(2048, load(UatConfigs.with("lambdaMemoryMb=2048\n")).lambdaMemoryMb());
    }

    @Test
    void takesTheLongestStackNameAndStageAsAPartOfAWord() throws IOException {
        String longest = UatConfig.DEFAULT_STACK_NAME + "-" + "a".repeat(UatConfig.MAX_STACK_NAME
                - UatConfig.DEFAULT_STACK_NAME.length() - 1);
        // -Stage is matched case-sensitively, and only as a whole word part.
        for (String name : List.of(longest, "lpg-uat-runner-stage-1", "lpg-uat-runner-Stagex")) {
            assertEquals(name, load(UatConfigs.with("stackName=" + name + "\n")).stackName(), name);
        }
    }

    @Test
    void theStackGetsTheMarketplaceAsTheEndpointWasPickedBy() throws IOException {
        UatConfig lower = load(MINIMAL.replace("marketplace=DE", "marketplace=de"));

        assertEquals("DE", lower.settings().marketplace());
        assertTrue(lower.deployParameters().contains("Marketplace=DE"), lower.deployParameters().toString());
    }

    @Test
    void readsNonAsciiValuesAsUtf8() throws IOException {
        UatConfig config = load(UatConfigs.with("productCode=PRODUIT_\u00c9TAPE\n"));

        assertEquals("PRODUIT_\u00c9TAPE", config.settings().productCode());
    }

    @Test
    void theSecretNamePatternAndMemorySizesAreTheTemplates() throws IOException {
        JsonNode parameters = new ObjectMapper(new YAMLFactory()).readTree(Path.of("template", "uat-runner.yaml")
                .toFile()).get("Parameters");
        List<String> memory = new ArrayList<>();
        parameters.get("LambdaMemoryMb").get("AllowedValues").forEach(v -> memory.add(v.asText()));

        assertEquals("^" + UatConfig.SECRET_NAME.pattern() + "$",
                parameters.get("SecretName").get("AllowedPattern").asText());
        assertEquals(UatConfig.MEMORY_MB, memory);
        assertEquals(String.valueOf(UatConfig.DEFAULT_MEMORY_MB), parameters.get("LambdaMemoryMb").get("Default")
                .asText(), "the template's default is the CLI's");
    }

    @Test
    void refusesASettingGivenTwice() {
        assertEquals("uat.config line 9 gives endpoint again; keep one",
                refused(UatConfigs.text() + "endpoint=NA_TEST\n"));
    }

    @Test
    void namesEveryMissingSetting() {
        assertEquals("uat.config is missing: region",
                refused("partnerCode=P\nmarketplace=US\nproductCode=X\ncurrency=USD\nendpoint=NA_TEST\n"
                        + "secretFile=s.json\n"));
        assertEquals("uat.config is missing: partnerCode, productCode, currency, marketplace, region, secretFile",
                refused("# nothing set\n"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "endpoint=PROD_LIKE | Unknown endpoint",
        "endpoint=NA_PROD | not a test endpoint",
        "endpoint=NA_BETA | not a test endpoint",
        "endpoint=na_test | endpoint must be written as the stack takes it: NA_TEST",
        "marketplace=USA | two-letter country code",
        "currency=usd | upper-case ISO code",
        "lambdaMemoryMb=128 | lambdaMemoryMb must be",
        "lambdaMemoryMb=lots | lambdaMemoryMb must be",
        "stackName=other | must start with lpg-uat-runner",
        "secretName=other/secret | must start with lpg-uat-runner",
        "stackName=lpg-uat-runner_x | only the characters the stack accepts",
        "stackName=lpg-uat-runner-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | at most 44 in all",
        "stackName=lpg-uat-runner-Stage-1 | and no -Stage- or -Stage ending",
        "stackName=lpg-uat-runner-x-Stage | and no -Stage- or -Stage ending",
        "lambdaMemoryMb=0512 | lambdaMemoryMb must be",
        "secretName=lpg-uat-runner x | only the characters the stack accepts",
        "region=us_west_2 | region must be an AWS region name",
        "partnerCode: P | line 9 is not key=value",
        "lambdaMemory=512 | has unknown setting(s): lambdaMemory (see uat.config.example)",
        "partnerCode=a\\\\b | line 8 is not key=value"})
    void refusesAnInvalidSetting(String line, String message) {
        String text = refused(UatConfigs.with(line + "\n"));
        assertTrue(text.contains(message), text);
    }

    @Test
    void typedInTokensAreRefusedTooManyOrRepeatedWithoutShowingThem() {
        String six = assertThrows(IllegalArgumentException.class, () -> SecretPrompt.typedTokens(
                "fake-a,fake-b,fake-c,fake-d,fake-e,fake-secret-f")).getMessage();
        String repeated = assertThrows(IllegalArgumentException.class, () -> SecretPrompt.typedTokens(
                "fake-secret-a,fake-secret-a")).getMessage();

        assertEquals("merchantTokens must hold 1-5 tokens, found 6", six);
        assertEquals("merchantTokens lists the same token more than once", repeated);
        assertEquals("merchantTokens must hold 1-5 tokens, found 0", assertThrows(IllegalArgumentException.class,
                () -> SecretPrompt.typedTokens(" , ")).getMessage());
        assertEquals(List.of("fake-a", "fake-b"), SecretPrompt.typedTokens(" fake-a ,, fake-b ,"));
        assertFalse((six + repeated).contains("fake-secret"));
    }

    @Test
    void merchantTokensAreRefusedAndSecretFileIsRequired() {
        assertEquals("merchantTokens go in the secret file, not uat.config: move them there (docs/secret-file.md) and"
                + " delete the line", refused(UatConfigs.with("merchantTokens=fake-secret-a\n")));
        assertEquals("merchantTokens= is not read from uat.config: delete the line",
                refused(UatConfigs.with("merchantTokens= \n")), "an empty line left from before is told to go");
        assertEquals("uat.config is missing: secretFile", refused(UatConfigs.text().replace("secretFile=secret.json\n",
                "")));
        assertEquals("uat.config is missing: secretFile", refused(UatConfigs.with("secretFile= \n")), "empty");
    }

    @Test
    void describeCountsTheTokensAndNeitherItNorToStringShowsThem() throws IOException {
        UatConfig config = UatConfig.load(UatConfigs.write(dir, "fake-secret-token-1", "fake-secret-token-2"));
        String described = String.join("\n", config.describe());

        assertTrue(described.contains("merchantTokens   (2 in the secret file, hidden)"), described);
        assertTrue(described.contains("endpoint         NA_TEST (set in uat.config; marketplace US picks it too: delete"
                + " the line)"), described);
        String over = String.join("\n", load(UatConfigs.with("marketplace=UK\n")).describe());
        assertTrue(over.contains("NA_TEST (set in uat.config, over EU_TEST, which marketplace UK picks: check it)"),
                over);
        String unlisted = String.join("\n", load(UatConfigs.with("marketplace=BR\n")).describe());
        assertTrue(unlisted.contains("NA_TEST (set in uat.config)\n"), unlisted);
        assertTrue(described.contains("secretFile       " + dir.resolve("secret.json")), described);
        assertTrue(config.toString().contains(", secretName=lpg-uat-runner/test, secretFile="), config.toString());
        assertFalse((described + config).contains("fake-secret-token"));
        Files.delete(dir.resolve("secret.json"));
        String bare = String.join("\n", load(MINIMAL).describe());
        assertTrue(bare.contains("(no secret file)"), bare);
        Files.writeString(dir.resolve("secret.json"), "{}");
        assertTrue(String.join("\n", load(MINIMAL).describe()).contains("merchantTokens   (none in the secret file)"));
        assertTrue(bare.contains("endpoint         EU_TEST (from marketplace DE)"), bare);
    }

    @Test
    void theRunSettingsAreReadInTheirOrderAndCheckedAsARunChecksThem() throws IOException {
        UatConfig config = load(MINIMAL + "apr=0.09\n#amount=1\npricing=apr\nterm= 6 \n"
                + "processingFee=\n");

        assertEquals(Map.of("pricing", "apr", "apr", "0.09", "term", "6"), config.runSettings());
        assertEquals(List.of("pricing", "apr", "term"), List.copyOf(config.runSettings().keySet()));
        assertTrue(String.join("\n", config.describe()).contains("run settings     pricing=apr,"
                + " apr=0.09, term=6"), config.describe().toString());
        assertTrue(String.join("\n", load(MINIMAL).describe()).contains("run settings     (none: each run's"
                + " defaults)"));
        assertEquals("Invalid uat.config setting: amount (must be > 0)", assertThrows(IllegalArgumentException.class,
                () -> load(MINIMAL + "amount=-5\n").checkRunSettings()).getMessage(), "loaded, refused when checked");
        load(MINIMAL + "apr=0.09\n").checkRunSettings();
        assertEquals("Invalid uat.config setting: repaymentRate (only with pricing=REPAYMENT_RATE)", assertThrows(
                IllegalArgumentException.class, () -> load(MINIMAL + "repaymentRate=0.1\n").checkRunSettings())
                .getMessage(), "an APR product's uat.config");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> load(MINIMAL + "pricing=RATE\n")
                .checkRunSettings()).getMessage().startsWith("Invalid uat.config setting: pricing ("),
                "uat.config's pricing is checked as uat.config's");
    }

    /** The six required settings only. */
    private static final String MINIMAL = "partnerCode=P\nproductCode=X\ncurrency=EUR\nmarketplace=DE\nregion=eu-west-1\n"
            + "secretFile=secret.json\n";

    @Test
    void sixSettingsAreEnoughAndTheRestHaveDefaults() throws IOException {
        UatConfig config = load(MINIMAL);

        assertEquals(UatConfig.DEFAULT_STACK_NAME, config.stackName());
        assertEquals(UatConfig.DEFAULT_SECRET_NAME, config.secretName());
        assertEquals(UatConfig.DEFAULT_SECRET_NAME, load(MINIMAL + "stackName=lpg-uat-runner-two\n").secretName(),
                "one default, whatever the stack: a second stack sets its own");
        assertEquals("EU_TEST", config.settings().endpoint());
        assertEquals(List.of(), config.knownTokens(), "no secret file yet, so none known here");
        assertEquals(List.of("PartnerCode=P", "Marketplace=DE", "ProductCode=X", "Currency=EUR", "Endpoint=EU_TEST",
                "SecretName=lpg-uat-runner/credentials", "LambdaMemoryMb=512", "PermissionsBoundaryArn=",
                "AlarmTopicArn="), config.deployParameters());
        assertEquals(List.of("PermissionsBoundaryArn=arn:aws:iam::123456789012:policy/b",
                "AlarmTopicArn=arn:aws:sns:us-west-2:123456789012:t"), load(MINIMAL
                + "permissionsBoundaryArn=arn:aws:iam::123456789012:policy/b\n"
                + "alarmTopicArn=arn:aws:sns:us-west-2:123456789012:t\n").deployParameters().subList(7, 9));
    }

    /** Marketplace | the endpoint it picks. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"US | NA_TEST", "CA | NA_TEST", "MX | NA_TEST", "UK | EU_TEST",
        "DE | EU_TEST", "FR | EU_TEST", "IT | EU_TEST", "ES | EU_TEST", "NL | EU_TEST", "BE | EU_TEST",
        "AE | EU_TEST", "SA | EU_TEST", "EG | EU_TEST", "IN | EU_TEST", "JP | AP_TEST", "AU | AP_TEST",
        "us | NA_TEST"})
    void theMarketplacePicksTheEndpoint(String marketplace, String endpoint) throws IOException {
        assertEquals(endpoint, load(MINIMAL.replace("marketplace=DE", "marketplace=" + marketplace)).settings()
                .endpoint());
    }

    @Test
    void aMarketplaceOutsideTheTableNeedsTheEndpointSet() throws IOException {
        assertEquals("marketplace BR has no known test endpoint: set endpoint= in uat.config (ask Amazon Lending"
                + " which one)", refused(MINIMAL.replace("marketplace=DE", "marketplace=BR")));
        assertTrue(refused(MINIMAL.replace("marketplace=DE", "marketplace=GB")).contains("(LPG names the United"
                + " Kingdom UK)"));
        UatConfig set = load(MINIMAL.replace("marketplace=DE", "marketplace=BR") + "endpoint=NA_TEST\n");
        assertEquals("NA_TEST", set.settings().endpoint());
        assertTrue(set.endpointSet());
        assertEquals("endpoint NA_PROD is not a test endpoint", refused(MINIMAL + "endpoint=NA_PROD\n"));
    }

    @Test
    void theSecretFilesTokensAreTheOnesKnownHere() throws IOException {
        Files.writeString(dir.resolve("secret.json"), "{\"merchantTokens\": [\"fake-a\", \"fake-b\"]}");
        UatConfig config = load(MINIMAL);

        assertEquals(List.of("fake-a", "fake-b"), config.knownTokens());
        Files.writeString(dir.resolve("secret.json"), "\uFEFF{\"merchantTokens\": [\"fake-a\"], \"sesionName\": \"x\"}");
        assertEquals(List.of("fake-a"), load(MINIMAL).knownTokens(), "a misspelt field does not hide the tokens");
        Files.writeString(dir.resolve("secret.json"), "{\"merchantTokens\": [\"fake-a\", \"fake-b\"]}");
        assertTrue(String.join("\n", config.describe()).contains("(2 in the secret file, hidden)"));
        Files.writeString(dir.resolve("secret.json"), "{\"merchantTokens\": \"fake-a\"}");
        assertEquals(List.of(), load(MINIMAL).knownTokens(), "not an array: none known");
        assertTrue(String.join("\n", load(MINIMAL).describe()).contains("(none in the secret file)"),
                "not an array lists none");
        Files.writeString(dir.resolve("secret.json"), "{\"apiKey\": \"x\"}");
        assertEquals(List.of(), load(MINIMAL).knownTokens(), "no tokens in the file");
        Files.writeString(dir.resolve("secret.json"), "not json");
        assertEquals(List.of(), load(MINIMAL).knownTokens(), "an unreadable file: none known here");
        assertTrue(String.join("\n", load(MINIMAL).describe()).contains("merchantTokens"), "describe does not fail");
    }
}
