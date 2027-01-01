package com.jigsaw.solver.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CoverageProbeTest {
    @Test
    void describesPieceCounts() {
        assertEquals("invalid", CoverageProbe.describe(-1));
        assertEquals("empty", CoverageProbe.describe(0));
        assertEquals("one piece", CoverageProbe.describe(1));
        assertEquals("2 pieces", CoverageProbe.describe(2));
    }
}
