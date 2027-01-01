package com.jigsaw.solver.cli;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ColorCheckCliTest {
    @Test
    void enablesAndRejectsDuplicateFlag(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("white");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42", "-completion", "0"
        }));
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif", "-color-check"}));
        var report = new ObjectMapper().readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals("UNAVAILABLE", report.path("colorCheck").path("status").asText());
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "missing", "-color-check", "-color-check"}));
    }
}
