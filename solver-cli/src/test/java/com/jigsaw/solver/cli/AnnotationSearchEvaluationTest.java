package com.jigsaw.solver.cli;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationSearchEvaluationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void ranksMissesAndExtrasByObjectF1WithSeedTies() {
        var missed = AnnotationSearchEvaluation.metrics(10, 8, 8, 1.0, 0.8, 0.9, 0.9);
        var extra = AnnotationSearchEvaluation.metrics(10, 12, 10, 10.0 / 12, 1.0, 0.9, 0.9);
        var perfect = AnnotationSearchEvaluation.metrics(10, 10, 10, 1.0, 1.0, 0.9, 0.9);
        var empty = AnnotationSearchEvaluation.metrics(0, 0, 0, null, null, null, null);
        assertEquals(1.0, empty.objectF1());
        assertEquals(2, missed.missedPieces());
        assertEquals(2, extra.extraDetections());
        var cases = List.of(caseWithMetrics(12, extra), caseWithMetrics(10, missed),
                caseWithMetrics(11, perfect), caseWithMetrics(9, missed));
        var report = AnnotationSearchEvaluation.report(new AnnotationSearchEvaluation.Settings(9, 4, List.of()),
                cases, List.of());
        assertEquals(List.of(9L, 10L, 12L, 11L),
                report.ranked().stream().map(AnnotationSearchEvaluation.Case::seed).toList());
    }

    private static AnnotationSearchEvaluation.Case caseWithMetrics(long seed,
            AnnotationSearchEvaluation.Metrics metrics) {
        return new AnnotationSearchEvaluation.Case(seed, "classic", "test", metrics, null, null, null, List.of());
    }

    @Test
    void searchesSeedsAndProducesReproducibleRankedReports(@TempDir Path directory) throws Exception {
        var first = search(directory.resolve("first"));
        var second = search(directory.resolve("second"));
        assertEquals(2, first.path("ranked").size());
        assertEquals(0, first.path("failures").size());
        assertEquals(2, first.path("settings").path("count").asInt());
        assertTrue(first.path("settings").path("options").toString().contains("-pieces"));
        for (int index = 0; index < 2; index++) {
            var item = first.path("ranked").get(index);
            com.fasterxml.jackson.databind.JsonNode repeated = null;
            for (var candidate : second.path("ranked")) {
                if (item.path("seed").equals(candidate.path("seed"))) {
                    repeated = candidate;
                }
            }
            assertNotNull(repeated);
            assertArrayEquals(Files.readAllBytes(Path.of(item.path("sceneImage").asText())),
                    Files.readAllBytes(Path.of(repeated.path("sceneImage").asText())));
            assertTrue(Files.isRegularFile(Path.of(item.path("sceneImage").asText())));
            assertTrue(Files.isRegularFile(Path.of(item.path("annotationDirectory").asText())
                    .resolve("annotations.json")));
            assertTrue(item.path("replayArguments").toString().contains("-seed"));
            assertTrue(item.path("replayArguments").toString().contains("-pieces"));
            if (index > 0) {
                assertTrue(first.path("ranked").get(index - 1).path("metrics").path("objectF1").asDouble() <= item
                        .path("metrics").path("objectF1").asDouble());
            }
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode search(Path folder) throws Exception {
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{"evaluate", "annotation-search", folder.toString(),
                    "-white", "-pieces", "16", "-seed", "322", "-count", "2", "-completion", "50",
                    "-cut", "rounded", "-arrangement", "spaced", "-megapixels", "0.5",
                    "-annotation-algorithm", "threshold", "-json"}));
        } finally {
            System.setOut(original);
        }
        var report = JSON.readTree(output.toByteArray());
        assertEquals(report, JSON.readTree(folder.resolve("annotation-search.json").toFile()));
        return report;
    }

    @Test
    void reportsEveryGenerationFailureSeparatelyAndReturnsFailure(@TempDir Path directory) throws Exception {
        Path folder = directory.resolve("failed-search");
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(1, JigsawSolverCli.run(new String[]{"evaluate", "annotation-search", folder.toString(),
                    "-seed", "10", "-count", "2", "-pieces", "16", "-megapixels", "0.3",
                    "-artwork-source", "met", "-json"},
                    (provider, seed, rows, columns, scale) -> {
                        assertEquals(ArtworkProvider.MET, provider);
                        throw new IOException("download failed for " + seed);
                    }));
        } finally {
            System.setOut(original);
        }
        var report = JSON.readTree(output.toByteArray());
        assertEquals(0, report.path("ranked").size());
        assertEquals(2, report.path("failures").size());
        assertEquals(10, report.path("failures").get(0).path("seed").asInt());
        assertEquals("generation", report.path("failures").get(0).path("stage").asText());
        assertTrue(report.path("failures").get(0).path("error").asText().contains("download failed for 10"));
        assertTrue(report.path("settings").path("options").toString().contains("-artwork-source"));
        assertTrue(report.path("failures").get(0).path("replayArguments").toString().contains("met"));
        assertEquals(report, JSON.readTree(folder.resolve("annotation-search.json").toFile()));
    }

    @Test
    void reportsAnnotationFailureAndContinuesToNextSeed(@TempDir Path directory) throws Exception {
        Path folder = directory.resolve("mixed-search");
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(1, JigsawSolverCli.run(new String[]{"evaluate", "annotation-search", folder.toString(),
                    "-seed", "322", "-count", "2", "-pieces", "16", "-completion", "50",
                    "-megapixels", "0.5", "-annotation-algorithm", "threshold", "-json"},
                    (provider, seed, rows, columns, scale) -> {
                        assertEquals(ArtworkProvider.RIJKSMUSEUM, provider);
                        if (seed == 322) {
                            Files.createFile(folder.resolve("seed-322").resolve("detected"));
                        }
                        Path image = Files.createTempFile(directory, "artwork-", ".png");
                        ImageIO.write(new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
                        return new DownloadedArtwork(image,
                                new SyntheticPuzzle.ArtworkSource("test", 1, "", "", "", "", ""));
                    }));
        } finally {
            System.setOut(original);
        }
        var report = JSON.readTree(output.toByteArray());
        assertEquals(1, report.path("failures").size());
        assertEquals(322, report.path("failures").get(0).path("seed").asInt());
        assertEquals("annotation", report.path("failures").get(0).path("stage").asText());
        assertEquals(1, report.path("ranked").size());
        assertEquals(323, report.path("ranked").get(0).path("seed").asInt());
    }

    @Test
    void rejectsUnboundedInvalidOrOverwritingSearches(@TempDir Path directory) throws Exception {
        Path existing = directory.resolve("existing");
        Files.createDirectory(existing);
        Files.writeString(existing.resolve("keep.txt"), "keep");
        String out = directory.resolve("new-search").toString();
        for (String[] args : new String[][]{
                {"evaluate", "annotation-search", out, "-white", "-count", "2"},
                {"evaluate", "annotation-search", out, "-white", "-seed", "1"},
                {"evaluate", "annotation-search", out, "-white", "-seed", "1", "-count", "0"},
                {"evaluate", "annotation-search", out, "-white", "-seed", "1", "-count", "1001"},
                {"evaluate", "annotation-search", out, "-white", "-seed", "1", "-count", "2", "-count", "2"},
                {"evaluate", "annotation-search", out, "-white", "-seed", Long.toString(Long.MAX_VALUE),
                        "-count", "2"}}) {
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(args));
        }
        assertFalse(Files.exists(Path.of(out)));
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{"evaluate", "annotation-search",
                existing.toString(), "-white", "-seed", "1", "-count", "1"}));
        assertEquals("keep", Files.readString(existing.resolve("keep.txt")));
    }
}
