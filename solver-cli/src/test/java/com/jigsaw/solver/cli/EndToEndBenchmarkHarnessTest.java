package com.jigsaw.solver.cli;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class EndToEndBenchmarkHarnessTest {
    @Test
    void selectsSolveAlgorithmOnlyWhenRequested() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Class<?>[] signature = {Path.class, String.class};
        Path output = Path.of("work");
        assertArrayEquals(new String[]{"solve", "work"},
                (String[]) invoke(benchmark, "solveArguments", signature, output, null));
        assertArrayEquals(new String[]{"solve", "work", "-algorithm", "zolver"},
                (String[]) invoke(benchmark, "solveArguments", signature, output, "zolver"));
    }

    @Test
    void solveOnlyBenchmarkUsesGeneratedProjectDataset(@TempDir Path directory) throws Exception {
        Class<?> benchmark = benchmarkClass();
        OpenCV.loadLocally();
        ProjectLayout source = ProjectLayout.openOrCreate(directory.resolve("source"), "puzzle");
        SyntheticPuzzle.generate(source.generated(),
                new SyntheticPuzzle.Options(2, 2, 42, null, 0, false, SyntheticPuzzle.CutStyle.CLASSIC, 0.3));
        Path manifest = directory.resolve("manifest.txt");

        benchmark.getMethod("main", String[].class).invoke(null, (Object) new String[]{"-",
                source.generated().resolve("annotations.json").toString(),
                directory.resolve("work").toString(), manifest.toString()});

        assertTrue(Files.readAllLines(manifest).stream()
                .anyMatch(line -> line.endsWith(Path.of("generated", "annotations.json").toString())));
    }

    @Test
    void seedsReferencedAnnotationHistoryInFreshBenchmarkOutput() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path source = testDirectory("seed-source");
        Path destination = testDirectory("seed-output");
        Path history = Files.createDirectories(source.resolve("history/annotations"));
        Path report = history.resolve("report-a1b2.json");
        Files.writeString(report, "{\"formatVersion\":1}");
        Path unrelated = history.resolve("unrelated.json");
        Files.writeString(unrelated, "{}");
        Path annotations = source.resolve("annotations.json");
        Files.writeString(annotations, """
                {"historyFormatVersion":1,"report":"history/annotations/report-a1b2.json",
                 "previousRuns":[{"report":"history/annotations/report-a1b2.json"}]}
                """);

        invoke(benchmark, "seedAnnotations", new Class<?>[]{Path.class, Path.class}, annotations, destination);

        assertEquals(Files.readString(annotations), Files.readString(destination.resolve("annotations.json")));
        assertEquals(Files.readString(report),
                Files.readString(destination.resolve("history/annotations/report-a1b2.json")));
        assertFalse(Files.exists(destination.resolve("history/annotations/unrelated.json")));
    }

    @Test
    void rejectsMissingOrEscapingAnnotationHistoryReferences() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path source = testDirectory("invalid-source");
        Path destination = testDirectory("invalid-output");
        Path annotations = source.resolve("annotations.json");
        Files.writeString(annotations, "{\"report\":\"history/annotations/missing.json\"}");

        InvocationTargetException missing = assertThrows(InvocationTargetException.class,
                () -> invoke(benchmark, "seedAnnotations", new Class<?>[]{Path.class, Path.class},
                        annotations, destination));
        assertEquals(IOException.class, missing.getCause().getClass());

        Files.writeString(annotations, "{\"report\":\"../outside.json\"}");
        InvocationTargetException escaping = assertThrows(InvocationTargetException.class,
                () -> invoke(benchmark, "seedAnnotations", new Class<?>[]{Path.class, Path.class},
                        annotations, destination));
        assertEquals(IOException.class, escaping.getCause().getClass());
    }

    @Test
    void seedsOnlyReferencedRunArtifactsForSolveOnlyTrials() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path source = testDirectory("artifact-source");
        Path destination = testDirectory("artifact-output");
        Path artifact = Files.createDirectories(source.resolve("runs/synthetic")).resolve("piece-1.png");
        Files.write(artifact, new byte[]{7, 8, 9});
        Path annotations = source.resolve("annotations.json");
        Files.writeString(annotations, "{\"artifactDirectory\":\"runs/synthetic\"}");

        invoke(benchmark, "seedSolveAssets", new Class<?>[]{Path.class, Path.class}, annotations, destination);

        assertArrayEquals(Files.readAllBytes(artifact),
                Files.readAllBytes(destination.resolve("runs/synthetic/piece-1.png")));
    }

    @Test
    void normalizesRuntimeMetadataWithoutMaskingReportContent() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path output = Path.of("C:\\benchmark\\run-123");
        String before = """
                {"artifactDirectory":"runs/annotation-20260101-v1-gabcdef-b123/report",
                 "report":"history/annotations/report-ab12.json",
                 "cache":{"input":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},
                 "pieces":[{"score":0.75}],"note":"report-ab12.json"}
                """;
        String after = """
                {"artifactDirectory":"runs/annotation-20260102-v1-gabcdef-b456/report",
                 "report":"history/annotations/report-cd34.json",
                 "cache":{"input":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"},
                 "pieces":[{"score":0.75}],"note":"report-ab12.json"}
                """;
        String normalizedBefore = (String) invoke(benchmark, "normalizeJson",
                new Class<?>[]{String.class, Path.class}, before, output);
        String normalizedAfter = (String) invoke(benchmark, "normalizeJson",
                new Class<?>[]{String.class, Path.class}, after, output);
        assertEquals(normalizedBefore, normalizedAfter);
        assertTrue(normalizedAfter.contains("\"note\":\"report-ab12.json\""));

        String changedContent = after.replace("\"score\":0.75", "\"score\":0.76");
        assertNotEquals(normalizedAfter, invoke(benchmark, "normalizeJson",
                new Class<?>[]{String.class, Path.class}, changedContent, output));
    }

    @Test
    void comparesObjectKeysWithoutReorderingArraysOrChangingValues() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path output = testDirectory("key-order");
        Class<?>[] signature = {String.class, Path.class};
        String first = "{\"limits\":{\"b\":2,\"a\":1},\"values\":[2,1]}";
        String reordered = "{\"values\":[2,1],\"limits\":{\"a\":1,\"b\":2}}";
        Object normalized = invoke(benchmark, "normalizeJson", signature, first, output);
        assertEquals(normalized, invoke(benchmark, "normalizeJson", signature, reordered, output));
        assertNotEquals(normalized, invoke(benchmark, "normalizeJson", signature,
                reordered.replace("[2,1]", "[1,2]"), output));
        assertNotEquals(normalized, invoke(benchmark, "normalizeJson", signature,
                reordered.replace("\"b\":2", "\"b\":3"), output));
    }

    @Test
    void normalizesRunImagePathsWithoutHidingExternalPathsOrImageNames() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path before = testDirectory("image-before");
        Path after = testDirectory("image-after");
        ObjectMapper json = new ObjectMapper();
        String image = before.resolve("runs").resolve("annotation-123").resolve("photo.jpg").toString();
        String first = json.writeValueAsString(Map.of("photo", image, "referenceImage", image,
                "boardSlotReport", Map.of("boardImage", image)));
        String second = first.replace(before.toString().replace("\\", "\\\\"),
                after.toString().replace("\\", "\\\\")).replace("annotation-123", "annotation-456");
        Class<?>[] signature = {String.class, Path.class};
        Object normalized = invoke(benchmark, "normalizeJson", signature, first, before);
        assertEquals(normalized, invoke(benchmark, "normalizeJson", signature, second, after));
        assertNotEquals(normalized, invoke(benchmark, "normalizeJson", signature,
                second.replace("photo.jpg", "other.jpg"), after));

        String external = json.writeValueAsString(Map.of("photo",
                before.getParent().resolve("annotation-123").resolve("photo.jpg").toString()));
        assertNotEquals(invoke(benchmark, "normalizeJson", signature, external, before),
                invoke(benchmark, "normalizeJson", signature,
                        external.replace("annotation-123", "annotation-456"), after));
    }

    @Test
    void artifactManifestStillIncludesImageContent() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Path output = testDirectory("manifest-output");
        Path image = output.resolve("preview.png");
        Files.write(image, new byte[]{1, 2, 3});
        @SuppressWarnings("unchecked")
        List<String> first = (List<String>) invoke(benchmark, "manifest",
                new Class<?>[]{Path.class, List.class}, output, List.of());

        Files.write(image, new byte[]{1, 2, 4});
        @SuppressWarnings("unchecked")
        List<String> second = (List<String>) invoke(benchmark, "manifest",
                new Class<?>[]{Path.class, List.class}, output, List.of());
        assertNotEquals(first, second);
    }

    @Test
    void configuresOnlyExplicitPositiveOpenCvThreadCounts() throws Exception {
        Class<?> benchmark = benchmarkClass();
        Method configure = benchmark.getDeclaredMethod("configureOpenCvThreads", String.class);
        configure.setAccessible(true);
        OpenCV.loadLocally();
        int original = Core.getNumThreads();
        try {
            configure.invoke(null, (Object) null);
            assertEquals(original, Core.getNumThreads());
            configure.invoke(null, "1");
            assertEquals(1, Core.getNumThreads());
            configure.invoke(null, "4");
            assertEquals(4, Core.getNumThreads());
            for (String invalid : new String[]{"0", "-1", "abc", ""}) {
                InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                        () -> configure.invoke(null, invalid));
                assertEquals(IllegalArgumentException.class, failure.getCause().getClass());
                assertEquals(4, Core.getNumThreads());
            }
        } finally {
            Core.setNumThreads(original);
        }
    }

    private static Path testDirectory(String name) throws IOException {
        Path directory = Path.of("target", "benchmark-harness-tests",
                name + "-" + UUID.randomUUID()).toAbsolutePath().normalize();
        return Files.createDirectories(directory);
    }

    private static Class<?> benchmarkClass() throws ClassNotFoundException {
        try {
            return Class.forName("com.jigsaw.solver.cli.EndToEndBenchmark");
        } catch (ClassNotFoundException exception) {
            assumeTrue(false, "Benchmark profile not enabled");
            throw exception;
        }
    }

    private static Object invoke(Class<?> type, String name, Class<?>[] parameterTypes, Object... arguments)
            throws Exception {
        Method method = type.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method.invoke(null, arguments);
    }
}
