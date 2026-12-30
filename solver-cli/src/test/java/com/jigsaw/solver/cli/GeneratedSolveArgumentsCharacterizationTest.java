package com.jigsaw.solver.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GeneratedSolveArgumentsCharacterizationTest {
    @Test
    void rejectsInvalidArgumentsBeforeReadingPuzzle() {
        expect("evaluate solve expects a generated puzzle directory", "solve");
        expect("evaluate solve accepts one -repeat value from 1 to 10", "solve", "missing", "-repeat");
        expect("-repeat must be an integer from 1 to 10", "solve", "missing", "-repeat", "0");
        expect("-repeat must be an integer from 1 to 10", "solve", "missing", "-repeat", "bad");
        expect("evaluate solve accepts one -repeat value from 1 to 10", "solve", "missing", "-repeat", "1",
                "-repeat", "2");
        expect("evaluate solve accepts -json only once", "solve", "missing", "-json", "-json");
        expect("evaluate solve accepts one -algorithm name", "solve", "missing", "-algorithm");
        expect("Unknown generated solve evaluation option: -unknown", "solve", "missing", "-unknown");
    }

    private static void expect(String message, String... args) {
        assertEquals(message, assertThrows(IllegalArgumentException.class,
                () -> GeneratedSolveEvaluation.run(args)).getMessage());
    }
}
