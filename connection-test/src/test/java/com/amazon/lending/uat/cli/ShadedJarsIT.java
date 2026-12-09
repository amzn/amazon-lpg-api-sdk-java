/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amazon.lending.config.SdkVersion;
import com.amazon.lending.uat.lambda.Handler;
import com.amazon.lending.uat.report.ReportMeta;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

/** On the shaded jars: the CLI starts Main and stamps the bundled SDK, and the Lambda holds only what it runs. */
class ShadedJarsIT {
    private static final Path CLI_JAR = Path.of(System.getProperty("cliJar", "target/uat-runner-cli.jar"));
    private static final Path LAMBDA_JAR = Path.of(System.getProperty("lambdaJar", "target/uat-runner-lambda.jar"));
    /** What only the CLI runs: the report's PDF library and the AWS SDK modules for runs and SSO sign-in. */
    private static final String[] CLI_ONLY = {"org/apache/pdfbox/", "org/apache/commons/logging/",
        "software/amazon/awssdk/services/sfn/", "software/amazon/awssdk/services/cloudformation/",
        "software/amazon/awssdk/services/sso/", "software/amazon/awssdk/services/ssooidc/"};

    private static List<String> entries(Path jar, String... prefixes) throws Exception {
        try (JarFile file = new JarFile(jar.toFile())) {
            return file.stream().map(e -> e.getName()).filter(name -> List.of(prefixes).stream()
                    .anyMatch(name::startsWith)).toList();
        }
    }

    @Test
    void theCliJarStartsMainAndStampsTheBundledSdk() throws Exception {
        try (JarFile jar = new JarFile(CLI_JAR.toFile())) {
            assertEquals(Main.class.getName(), jar.getManifest().getMainAttributes().getValue("Main-Class"));
        }
        try (URLClassLoader shaded = new URLClassLoader(new URL[] {CLI_JAR.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Object stamp = shaded.loadClass(ReportMeta.Build.class.getName()).getMethod("sdkVersion", Class.class)
                    .invoke(null, shaded.loadClass(SdkVersion.class.getName()));

            assertEquals(ReportMeta.Build.sdkVersion(SdkVersion.class), stamp);
        }
        for (String cliOnly : CLI_ONLY) {
            assertFalse(entries(CLI_JAR, cliOnly).isEmpty(), "the CLI jar lacks " + cliOnly);
        }
    }

    @Test
    void theRunnersClassesCarryTheFixedBuildTimeSoTheSameSourceBuildsTheSameJar() throws Exception {
        for (Path jar : List.of(CLI_JAR, LAMBDA_JAR)) {
            try (JarFile file = new JarFile(jar.toFile())) {
                assertEquals(Set.of(LocalDateTime.of(2026, 1, 1, 0, 0)), file.stream()
                        .filter(e -> e.getName().startsWith("com/amazon/lending/uat/")).map(e -> e.getTimeLocal())
                        .collect(Collectors.toSet()), jar.toString());
            }
        }
    }

    @Test
    void bothJarsCarryTheRunnersLicenceAndNotice() throws Exception {
        for (Path jar : List.of(CLI_JAR, LAMBDA_JAR)) {
            try (JarFile file = new JarFile(jar.toFile())) {
                assertEquals(Files.readString(Path.of("LICENSE")), text(file, "META-INF/LICENSE"), jar.toString());
                String notice = text(file, "META-INF/NOTICE");
                List<String> own = List.of(Files.readString(Path.of("NOTICE")).strip().split("\n\n"));
                assertTrue(notice.strip().startsWith(own.get(0)), "the runner's copyright comes first: " + jar);
                own.forEach(paragraph -> assertTrue(notice.contains(paragraph), jar + " lacks: " + paragraph));
            }
        }
    }

    private static String text(JarFile file, String entry) throws Exception {
        assertNotNull(file.getJarEntry(entry), file.getName() + " has no " + entry);
        try (InputStream in = file.getInputStream(file.getJarEntry(entry))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theLambdaJarLoadsItsHandlerWithoutTheCliReportOrPdfBox() throws Exception {
        assertEquals(List.of(), entries(LAMBDA_JAR, CLI_ONLY));
        assertEquals(List.of(), entries(LAMBDA_JAR, "com/amazon/lending/uat/report/", "com/amazon/lending/uat/cli/"));
        try (URLClassLoader shaded = new URLClassLoader(new URL[] {LAMBDA_JAR.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            assertTrue(shaded.loadClass(Handler.class.getName()).getDeclaredMethods().length > 0);
        }
    }
}
