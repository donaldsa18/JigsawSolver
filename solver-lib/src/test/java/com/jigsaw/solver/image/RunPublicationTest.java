package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunPublicationTest {
    @Test
    void namesRunsWithBuildIdentityAndUtcTimestamp(@TempDir Path root) throws Exception {
        Properties build = new Properties();
        try (var input = RunPublication.class.getResourceAsStream("build-info.properties")) {
            build.load(input);
        }
        String identity = "-v" + build.getProperty("version") + "-g" + build.getProperty("commit")
                + "-b" + RunPublication.buildFingerprint(RunCache.codeLocation(JigsawImageService.class));
        try (RunPublication annotation = new RunPublication(root, "annotation");
                RunPublication solve = new RunPublication(root, "solve");
                RunPublication another = new RunPublication(root, "solve")) {
            String annotationName = annotation.completedDirectory().getFileName().toString();
            String solveName = solve.completedDirectory().getFileName().toString();
            assertTrue(annotationName.startsWith("annotation" + identity));
            assertTrue(solveName.startsWith("solve" + identity));
            assertTrue(annotationName.substring(("annotation" + identity).length())
                    .matches("-\\d{8}T\\d{6}Z-[A-Za-z0-9_-]+"));
            assertEquals(root.resolve("runs").resolve(annotationName), annotation.completedDirectory());
            assertNotEquals(solve.completedDirectory(), another.completedDirectory());
        }
    }

    @Test
    void buildFingerprintChangesWithCode(@TempDir Path root) throws Exception {
        Path code = Files.writeString(root.resolve("solver.jar"), "first build");
        String first = RunPublication.buildFingerprint(code);
        Files.writeString(code, "second build");
        assertNotEquals(first, RunPublication.buildFingerprint(code));

        Path classes = Files.createDirectory(root.resolve("classes"));
        Path classFile = Files.writeString(classes.resolve("Solver.class"), "first build");
        String firstClasses = RunPublication.buildFingerprint(classes);
        Files.writeString(classFile, "second build");
        assertNotEquals(firstClasses, RunPublication.buildFingerprint(classes));
    }

    @Test
    void removesUnpublishedRunWhenDocumentCannotBeReplaced(@TempDir Path root) throws Exception {
        Path occupied = Files.createDirectory(root.resolve("matches.json"));
        Path marker = Files.writeString(occupied.resolve("keep.txt"), "keep");
        Path completed;
        try (RunPublication run = new RunPublication(root, "solve")) {
            completed = run.completedDirectory();
            Files.writeString(run.temporaryDirectory().resolve("image.png"), "image");
            assertThrows(IOException.class,
                    () -> run.publish("matches.json", Map.of("result", "new"), new ObjectMapper()));
        }
        assertTrue(Files.isRegularFile(marker));
        assertFalse(Files.exists(completed));
        try (var files = Files.list(root.resolve("runs"))) {
            assertFalse(files.findAny().isPresent());
        }
    }
}
