package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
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
            assertTrue(annotationName.matches("annotation-\\d{8}T\\d{6}\\.\\d{9}Z"
                    + java.util.regex.Pattern.quote(identity)));
            assertTrue(solveName.startsWith("solve" + identity));
            assertEquals(root.resolve("runs").resolve(annotationName), annotation.completedDirectory());
            assertNotEquals(solve.completedDirectory(), another.completedDirectory());
        }
    }

    @Test
    void preservesAnnotationRunsWithTheSameTimestamp(@TempDir Path root) throws Exception {
        Instant timestamp = Instant.parse("2026-12-30T02:29:38Z");
        ObjectMapper json = new ObjectMapper();
        try (RunPublication first = new RunPublication(root, "annotation", timestamp);
                RunPublication second = new RunPublication(root, "annotation", timestamp)) {
            assertNotEquals(first.completedDirectory(), second.completedDirectory());
            Files.writeString(first.temporaryDirectory().resolve("image.png"), "first");
            first.publish("annotations.json", Map.of("run", "first"), json);
            try (RunPublication third = new RunPublication(root, "annotation", timestamp)) {
                assertNotEquals(first.completedDirectory(), third.completedDirectory());
                assertNotEquals(second.completedDirectory(), third.completedDirectory());
                Files.writeString(third.temporaryDirectory().resolve("image.png"), "third");
                third.publish("annotations.json", Map.of("run", "third"), json);
                assertEquals("first", Files.readString(first.completedDirectory().resolve("image.png")));
                assertEquals("third", Files.readString(third.completedDirectory().resolve("image.png")));
            }
        }
    }

    @Test
    void solveNamesUseTheAnnotationTimestampAndRemainUnique(@TempDir Path root) throws Exception {
        Instant timestamp = Instant.parse("2026-12-30T03:20:11.792012300Z");
        var messages = new ArrayList<String>();
        ObjectMapper json = new ObjectMapper();
        try (RunPublication annotation = new RunPublication(root, "annotation", timestamp);
                RunPublication first = RunPublication.forSolve(root, annotation.completedDirectory(), messages::add);
                RunPublication second = RunPublication.forSolve(root, annotation.completedDirectory(), messages::add)) {
            String annotationName = annotation.completedDirectory().getFileName().toString();
            String solvePrefix = annotationName.replaceFirst("^annotation-", "solve-") + "-";
            assertTrue(first.completedDirectory().getFileName().toString().startsWith(solvePrefix));
            assertTrue(second.completedDirectory().getFileName().toString().startsWith(solvePrefix));
            assertNotEquals(first.completedDirectory(), second.completedDirectory());
            assertTrue(messages.isEmpty());
            Files.writeString(first.temporaryDirectory().resolve("image.png"), "first");
            Files.writeString(second.temporaryDirectory().resolve("image.png"), "second");
            first.publish("matches.json", Map.of("run", "first"), json);
            second.publish("matches.json", Map.of("run", "second"), json);
            assertEquals("first", Files.readString(first.completedDirectory().resolve("image.png")));
            assertEquals("second", Files.readString(second.completedDirectory().resolve("image.png")));
        }
    }

    @Test
    void olderTimestampedAnnotationsKeepTheirTimestamp(@TempDir Path root) throws Exception {
        Path annotation = root.resolve("runs").resolve(
                "annotation-v0.1.0-SNAPSHOT-gdde02290-bc92670337ed0-20261230T024902Z-16414243391560620943");
        var messages = new ArrayList<String>();
        try (RunPublication solve = RunPublication.forSolve(root, annotation, messages::add)) {
            assertTrue(solve.completedDirectory().getFileName().toString().startsWith("solve-20261230T024902Z-v"));
            assertTrue(messages.isEmpty());
        }
    }

    @Test
    void untimestampedOrInvalidAnnotationsUseSolveTimeWithNotice(@TempDir Path root) throws Exception {
        for (String name : new String[] {
                "annotation-10405293662964838502",
                "annotation-20260230T032011.792012300Z-v0.1.0-gdde02290-bc92670337ed0"}) {
            var messages = new ArrayList<String>();
            try (RunPublication solve = RunPublication.forSolve(root, root.resolve("runs").resolve(name),
                    messages::add)) {
                assertTrue(solve.completedDirectory().getFileName().toString().startsWith("solve-v"));
                assertEquals(1, messages.size());
                assertTrue(messages.get(0).contains("no recognizable timestamp"));
            }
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
