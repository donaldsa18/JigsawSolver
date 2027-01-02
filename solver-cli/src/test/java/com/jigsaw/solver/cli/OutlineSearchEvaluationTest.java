package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutlineSearchEvaluationTest {
    @Test
    void ranksWeakestBestScoresSeparatelyAndLeavesUnavailableLast() {
        var grid = new SceneSolveEvaluation.GridInference(4, 4, 4, 4, true);
        var first = new OutlineSearchEvaluation.Case(1, grid, null, List.of(), 0.9, 0.2, null, null, null,
                null, null, null, List.of(), 0);
        var second = new OutlineSearchEvaluation.Case(2, grid, null, List.of(), 0.4, 0.8, null, null, null,
                null, null, null, List.of(), 0);
        var unavailable = new OutlineSearchEvaluation.Case(3, grid, null, List.of(), null, null, null, null, null,
                null, null, null, List.of(), 0);
        var report = OutlineSearchEvaluation.report(List.of(1L, 2L, 3L),
                List.of(first, second, unavailable), List.of());
        assertEquals(List.of(2L, 1L, 3L), report.rankedByPieces());
        assertEquals(List.of(1L, 2L, 3L), report.rankedBySeams());
    }

    @Test
    void acceptsExplicitAndRandomSeedsAndRejectsAmbiguousInputs() {
        assertEquals(List.of(48007L, -2L, 3L),
                OutlineSearchEvaluation.parseSeeds(List.of("-seeds", "48007,-2,3")).seeds());
        var random = OutlineSearchEvaluation.parseSeeds(List.of("-count", "3")).seeds();
        assertEquals(3, random.size());
        assertEquals(3, random.stream().distinct().count());
        assertEquals(List.of(42L), OutlineSearchEvaluation.parseSeeds(List.of("-seed", "42")).seeds());
        assertEquals(List.of(42L, 43L),
                OutlineSearchEvaluation.parseSeeds(List.of("-seed", "42", "-count", "2")).seeds());
        assertThrows(IllegalArgumentException.class,
                () -> OutlineSearchEvaluation.parseSeeds(List.of("-seeds", "1,1")));
        assertThrows(IllegalArgumentException.class,
                () -> OutlineSearchEvaluation.parseSeeds(List.of("-seeds", "1,2", "-count", "2")));
        assertThrows(IllegalArgumentException.class,
                () -> OutlineSearchEvaluation.parseSeeds(List.of("-count", "0")));
        assertThrows(IllegalArgumentException.class,
                () -> OutlineSearchEvaluation.parseSeeds(List.of("-seed", Long.toString(Long.MAX_VALUE),
                        "-count", "2")));
    }

    @Test
    void comparesSameSceneAndKeepsReplayableBadSeedReport(@TempDir Path temp) throws Exception {
        Path output = temp.resolve("outline-search");
        var bytes = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(bytes, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{"evaluate", "outline-search", output.toString(),
                    "-seeds", "42,43", "-white", "-pieces", "16", "-completion", "50",
                    "-megapixels", "0.5", "-no-board-pieces", "-json"}));
        } finally {
            System.setOut(original);
        }
        var json = new ObjectMapper();
        var report = json.readTree(bytes.toByteArray());
        assertEquals(report, json.readTree(output.resolve("outline-search.json").toFile()));
        assertEquals(2, report.path("cases").size());
        assertEquals(2, report.path("summaries").size());
        assertEquals(2, report.path("summaries").get(0).path("scenes").asInt());
        var item = report.path("cases").get(0);
        assertEquals(42, item.path("seed").asLong());
        assertEquals("standard", item.path("outlines").path("standard").path("algorithm").asText());
        assertEquals("interlock-photo", item.path("outlines").path("experimental").path("algorithm").asText());
        assertEquals(2, item.path("algorithms").size());
        assertTrue(Files.isRegularFile(Path.of(item.path("standardPreview").asText())));
        assertTrue(Files.isRegularFile(Path.of(item.path("experimentalPreview").asText())));
        assertTrue(Files.isRegularFile(Path.of(item.path("foregroundPreview").asText())));
        assertTrue(Files.isRegularFile(Path.of(item.path("sceneImage").asText())));
        assertTrue(item.path("replayArguments").toString().contains("42"));
        assertTrue(item.path("replayArguments").toString().contains("outline-search"));
        assertEquals(2, report.path("rankedByPieces").size());
        assertEquals(2, report.path("rankedBySeams").size());
        assertEquals(43, report.path("cases").get(1).path("seed").asLong());
        assertFalse(report.path("cases").get(0).path("outlines").path("standard").isNull());
        var later = report.path("cases").get(1);
        List<String> replay = new java.util.ArrayList<>();
        later.path("replayArguments").forEach(value -> replay.add(value.asText()));
        replay.set(2, temp.resolve("replay").toString());
        replay.add("-json");
        var replayBytes = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(replayBytes, true));
            assertEquals(0, JigsawSolverCli.run(replay.toArray(String[]::new)));
        } finally {
            System.setOut(original);
        }
        var repeated = json.readTree(replayBytes.toByteArray()).path("cases").get(0);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                Files.readAllBytes(Path.of(later.path("sceneImage").asText())),
                Files.readAllBytes(Path.of(repeated.path("sceneImage").asText())));
        assertEquals(later.path("gridInference"), repeated.path("gridInference"));
        assertEquals(later.path("outlines"), repeated.path("outlines"));
    }

    @Test
    void retainsEachFailedSeedAndContinues(@TempDir Path temp) throws Exception {
        Path output = temp.resolve("failures");
        var bytes = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(bytes, true));
            assertEquals(1, JigsawSolverCli.run(new String[]{"evaluate", "outline-search", output.toString(),
                    "-seeds", "10,20", "-pieces", "16", "-json"},
                    (provider, seed, rows, columns, scale) -> {
                        throw new java.io.IOException("download failed " + seed);
                    }));
        } finally {
            System.setOut(original);
        }
        var report = new ObjectMapper().readTree(bytes.toByteArray());
        assertEquals(2, report.path("failures").size());
        assertEquals(10, report.path("failures").get(0).path("seed").asLong());
        assertEquals(20, report.path("failures").get(1).path("seed").asLong());
        assertEquals("generation", report.path("failures").get(0).path("stage").asText());
        assertTrue(report.path("failures").get(0).path("replayArguments").toString().contains("10"));
        assertEquals(report, new ObjectMapper().readTree(output.resolve("outline-search.json").toFile()));
    }
}
