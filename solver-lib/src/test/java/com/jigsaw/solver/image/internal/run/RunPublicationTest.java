package com.jigsaw.solver.image.internal.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.JigsawImageService;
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
            assertTrue(annotationName.matches("annotation-\\d{8}T\\d{6}Z"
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
                RunPublication second = new RunPublication(root, "annotation", timestamp.plusMillis(500))) {
            assertNotEquals(first.completedDirectory(), second.completedDirectory());
            assertTrue(first.completedDirectory().getFileName().toString().startsWith("annotation-20261230T022938Z-"));
            assertEquals(first.completedDirectory().getFileName() + "-1",
                    second.completedDirectory().getFileName().toString());
            var messages = new ArrayList<String>();
            try (RunPublication solve = RunPublication.forSolve(root, second.completedDirectory(), messages::add)) {
                assertTrue(solve.completedDirectory().getFileName().toString().startsWith("solve-20261230T022938Z-v"));
                assertTrue(messages.isEmpty());
            }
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
        for (String name : new String[] {
                "annotation-v0.1.0-SNAPSHOT-gdde02290-bc92670337ed0-20261230T024902Z-16414243391560620943",
                "annotation-20261230T024902.792012300Z-v0.1.0-SNAPSHOT-gdde02290-bc92670337ed0"}) {
            var messages = new ArrayList<String>();
            try (RunPublication solve = RunPublication.forSolve(root, root.resolve("runs").resolve(name),
                    messages::add)) {
                assertTrue(solve.completedDirectory().getFileName().toString().startsWith("solve-20261230T024902Z-v"));
                assertTrue(messages.isEmpty());
            }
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

    @Test
    void migratesEmbeddedHistoryToImmutableReportsAndKeepsACompactIndex(@TempDir Path root) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Path reportPath = root.resolve("matches.json");
        String oldPayload = "x".repeat(10000);
        json.writeValue(reportPath.toFile(), Map.of(
                "formatVersion", 1, "animation", "runs/old/animation.mp4", "payload", oldPayload,
                "previousRuns", java.util.List.of(Map.of(
                        "formatVersion", 1, "animation", "runs/older/animation.mp4", "payload", oldPayload))));
        byte[] original = Files.readAllBytes(reportPath);
        String firstSnapshot;
        try (RunPublication run = new RunPublication(root, "solve")) {
            ObjectNode current = run.withHistory("matches.json",
                    Map.of("formatVersion", 1, "animation", "runs/new/animation.mp4", "payload", "new"), json);
            assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(reportPath)));
            assertEquals(2, current.path("previousRuns").size());
            assertFalse(current.path("previousRuns").get(0).has("payload"));
            firstSnapshot = current.path("previousRuns").get(0).path("report").asText();
            run.publish("matches.json", current, json);
        }
        var current = json.readTree(reportPath.toFile());
        assertEquals(1, current.path("historyFormatVersion").asInt());
        assertEquals(oldPayload, json.readTree(root.resolve(firstSnapshot).toFile()).path("payload").asText());
        String secondSnapshot = current.path("previousRuns").get(1).path("report").asText();
        assertEquals(oldPayload, json.readTree(root.resolve(secondSnapshot).toFile()).path("payload").asText());
        String currentSnapshot = current.path("report").asText();
        assertEquals("new", json.readTree(root.resolve(currentSnapshot).toFile()).path("payload").asText());
        assertFalse(json.readTree(root.resolve(currentSnapshot).toFile()).has("previousRuns"));
        assertTrue(Files.size(reportPath) < 2000);

        try (RunPublication run = new RunPublication(root, "solve")) {
            ObjectNode next = run.withHistory("matches.json",
                    Map.of("formatVersion", 1, "animation", "runs/next/animation.mp4"), json);
            assertEquals(3, next.path("previousRuns").size());
            assertEquals(firstSnapshot, next.path("previousRuns").get(0).path("report").asText());
            assertEquals(currentSnapshot, next.path("previousRuns").get(2).path("report").asText());
            run.publish("matches.json", next, json);
        }
    }

    @Test
    void removesStagedHistoryWhenPublicationFails(@TempDir Path root) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Path completed;
        try (RunPublication run = new RunPublication(root, "solve")) {
            completed = run.completedDirectory();
            ObjectNode report = run.withHistory("matches.json", Map.of("formatVersion", 1), json);
            Path occupied = Files.createDirectory(root.resolve("matches.json"));
            Files.writeString(occupied.resolve("keep.txt"), "keep");
            assertThrows(IOException.class, () -> run.publish("matches.json", report, json));
        }
        assertFalse(Files.exists(completed));
        assertTrue(Files.isRegularFile(root.resolve("matches.json").resolve("keep.txt")));
        try (var files = Files.list(root.resolve("history").resolve("matches"))) {
            assertFalse(files.findAny().isPresent());
        }
    }

    @Test
    void preservesTheOriginalWhenLegacyHistoryIsMalformed(@TempDir Path root) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Path report = root.resolve("matches.json");
        String original = "{\"formatVersion\":1,\"previousRuns\":[{\"report\":null}]}";
        Files.writeString(report, original);
        try (RunPublication run = new RunPublication(root, "solve")) {
            assertThrows(IOException.class, () -> run.withHistory("matches.json", Map.of("formatVersion", 1), json));
        }
        assertEquals(original, Files.readString(report));
        try (var files = Files.list(root.resolve("history").resolve("matches"))) {
            assertFalse(files.findAny().isPresent());
        }
    }
}
