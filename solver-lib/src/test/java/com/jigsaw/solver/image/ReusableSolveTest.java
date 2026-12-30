package com.jigsaw.solver.image;

import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReusableSolveTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void solvesWithoutDesktopRendererOrPublishedFiles(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        JigsawImageService service = new JigsawImageService();
        var defaults = JigsawImageService.SolveOptions.defaults();
        assertEquals(JigsawImageService.SolveAlgorithm.GENETIC, defaults.algorithm());
        assertEquals(defaults.algorithm(), new JigsawImageService.SolveOptions(null, false, false, 0, 0).algorithm());
        var result = service.solveWithoutPublishing(puzzle, defaults);
        assertEquals(2, result.detectedPieces().size());
        assertEquals(2, result.suggestions().size());
        assertTrue(result.note().contains("Algorithm: genetic"));
        assertEquals(2, result.validation().placements().size());
        assertTrue(result.validation().note().contains("not proof"));
        assertFalse(Files.exists(puzzle.resolve("matches.json")));

        IOException error = assertThrows(IOException.class,
                () -> service.solve(puzzle, defaults));
        assertTrue(error.getMessage().contains("No solve renderer"));
    }

    @Test
    void retainsMatcherOrderWhenPlacementFittingIsUnavailable() {
        var first = new BoardSlotMatch(
                "slot-0002", "first", 0, 1, 0, null, 0.9, 1, 0.4, true);
        var rejected = new BoardSlotMatch(
                "slot-0001", "rejected", 0, 1, 0, null, 0.8, 1, 0.2, false);
        var second = new BoardSlotMatch(
                "slot-0001", "second", 0, 1, 0, null, 0.7, 2, 0.2, true);
        var report = new BoardSlotReport(
                null, null, 2, false, "", List.of(first, rejected, second));
        var result = new BoardMatchingStage.Result(report, null);
        assertEquals(List.of(first, second), result.suggestions());
    }

    @Test
    void screensEveryAssemblerWithoutPublishing(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        JigsawImageService service = new JigsawImageService();
        for (var algorithm : JigsawImageService.SolveAlgorithm.values()) {
            var result = service.solveWithoutPublishing(puzzle,
                    new JigsawImageService.SolveOptions(null, false, false, 0, 0, algorithm));
            assertEquals(result.suggestions().size(), result.validation().placements().size(), algorithm.cliName());
            assertTrue(result.note().contains("Post-assembly geometry screen"), algorithm.cliName());
            assertFalse(Files.exists(puzzle.resolve("matches.json")));
        }
    }
}
