package com.studyhub.test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Keeps server-hosting tests out of the real workspace.
 *
 * <p>StudyHub stores everything relative to the working directory ({@code data/}, {@code certs/},
 * {@code shared_storage/}). Tests that start a host would otherwise add test rooms, a 30 KB
 * message in #general and test uploads to the workspace people actually use. The
 * {@code run_tests} scripts run them from a throwaway {@code build/test-workspace/} instead.
 */
final class TestWorkspace {
    private TestWorkspace() {}

    /** Exits with guidance when started from the repository root (the real workspace). */
    static void requireIsolated(String testName) {
        boolean inRepoRoot = Files.isDirectory(Path.of("src", "com", "studyhub"));
        if (inRepoRoot && !Boolean.getBoolean("studyhub.allowRealWorkspace")) {
            System.err.println(testName + " starts a real StudyHub host and writes to data/, certs/ and shared_storage/.");
            System.err.println("Run it with run_tests.bat (Windows) or bash run_tests.sh so it uses build/test-workspace/.");
            System.err.println("To run it here anyway, pass -Dstudyhub.allowRealWorkspace=true.");
            System.exit(2);
        }
        try {
            Files.createDirectories(Path.of("build")); // tests keep TOFU pins and fixtures under build/
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create build/ in " + Path.of("").toAbsolutePath(), e);
        }
    }

    /** This JVM's classpath with every entry made absolute, for child processes in other directories. */
    static String absoluteClasspath() {
        return Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
            .map(entry -> Path.of(entry).toAbsolutePath().toString())
            .collect(Collectors.joining(File.pathSeparator));
    }
}
