package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationSuiteEvaluationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JigsawSolverCli.ArtworkDownloader OFFLINE = (provider, seed, rows, columns, scale) -> {
        throw new IOException("offline " + seed);
    };

    @Test
    void scoresEverySceneAndHoldsOutTheThirdSeed(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("suite");
        String console = capture(() -> AnnotationSuiteEvaluation.run(new String[]{"evaluate", "annotation-suite",
                output.toString(), "-white", "-pieces", "9", "-seed", "42", "-completion", "50", "-megapixels", "0.3",
                "-annotation-algorithm", "threshold"}, OFFLINE));

        JsonNode report = JSON.readTree(output.resolve("annotation-suite.json").toFile());
        assertEquals(18, report.path("cases").size());
        for (JsonNode item : report.path("cases")) {
            assertEquals(item.path("seed").asInt() == 44 ? "holdout" : "tuning", item.path("partition").asText());
            assertTrue(item.path("report").path("detection").path("metrics").path("expectedPieces").asInt() > 0);
        }
        assertTrue(console.contains("42 tuning classic spaced: precision="));
        assertTrue(console.contains("44 holdout rounded touching: precision="));
    }

    @Test
    void recordsEveryFailedCaseAndReportsJson(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("suite");
        int[] exit = new int[1];
        String console = capture(() -> exit[0] = AnnotationSuiteEvaluation.run(
                new String[]{"evaluate", "annotation-suite", output.toString(), "-pieces", "9", "-seed", "7",
                        "-json"},
                OFFLINE));

        assertEquals(1, exit[0]);
        JsonNode report = JSON.readTree(console);
        assertEquals(report, JSON.readTree(output.resolve("annotation-suite.json").toFile()));
        assertEquals(18, report.path("cases").size());
        assertTrue(report.path("cases").get(17).path("error").asText().contains("offline 9"));
    }

    @Test
    void rejectsArgumentsThatWouldChangeTheMatrixOrOverwriteOtherFiles(@TempDir Path directory) throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> AnnotationSuiteEvaluation.run(new String[]{"evaluate", "annotation-suite"}, OFFLINE));
        for (String[] fixed : new String[][]{{"-cut", "classic"}, {"-arrangement", "touching"}}) {
            assertThrows(IllegalArgumentException.class, () -> AnnotationSuiteEvaluation.run(new String[]{"evaluate",
                    "annotation-suite", directory.resolve("new").toString(), fixed[0], fixed[1]}, OFFLINE));
        }
        Path unrelated = Files.writeString(directory.resolve("notes.txt"), "keep");
        assertThrows(IOException.class, () -> AnnotationSuiteEvaluation
                .run(new String[]{"evaluate", "annotation-suite", directory.toString()}, OFFLINE));
        assertEquals("keep", Files.readString(unrelated));
    }

    @Test
    void validatesStageArgumentsAndScoresSavedStagesAsText(@TempDir Path directory) throws Exception {
        for (String[] invalid : new String[][]{{"-json", "-json"}, {"-stage"},
                {"-stage", "touching-split", "-stage", "touching-split"}}) {
            String[] args = new String[4 + invalid.length];
            System.arraycopy(new String[]{"evaluate", "stages", "truth.json", "annotations.json"}, 0, args, 0, 4);
            System.arraycopy(invalid, 0, args, 4, invalid.length);
            assertThrows(IllegalArgumentException.class, () -> AnnotationStageEvaluation.run(args));
        }
        assertThrows(IllegalArgumentException.class,
                () -> AnnotationStageEvaluation.run(new String[]{"evaluate", "stages"}));

        Path output = directory.resolve("scene");
        JsonNode generated = JSON.readTree(capture(() -> JigsawSolverCli.run(new String[]{"evaluate", "annotation",
                output.toString(), "-white", "-pieces", "9", "-seed", "42", "-completion", "50", "-megapixels", "0.3",
                "-annotation-algorithm", "threshold", "-json"})));
        String truth = generated.path("groundTruth").asText();
        Path detected = Path.of(generated.path("annotationDirectory").asText());
        String annotations = detected.resolve("annotations.json").toString();

        String stages = capture(() -> AnnotationStageEvaluation
                .run(new String[]{"evaluate", "stages", truth, annotations, "-stage", "touching-split"}));
        String splitters = capture(
                () -> AnnotationStageEvaluation.run(new String[]{"evaluate", "splitters", truth, annotations}));

        assertTrue(stages.contains("TOUCHING_SPLIT ["));
        assertTrue(stages.contains("Detailed stage report: "));
        assertTrue(Files.isRegularFile(detected.resolve("annotation-stage-evaluation.json")));
        assertTrue(splitters.contains("Splitter: distance-partition"));
        assertTrue(splitters.contains("Detailed splitter report: "));
    }

    private interface Command {
        void run() throws Exception;
    }

    private static String capture(Command command) throws Exception {
        var bytes = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(bytes, true, "UTF-8"));
            command.run();
        } finally {
            System.setOut(original);
        }
        return bytes.toString("UTF-8");
    }
}
