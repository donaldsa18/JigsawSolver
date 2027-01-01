package com.jigsaw.solver.cli;

/** Temporary code that verifies the coverage gate; never merged. */
final class CoverageProbe {
    private CoverageProbe() {
    }

    static String describe(int pieces) {
        if (pieces < 0) {
            return "invalid";
        }
        if (pieces == 0) {
            return "empty";
        }
        return pieces == 1 ? "one piece" : pieces + " pieces";
    }
}
