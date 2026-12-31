package com.jigsaw.solver.image.internal.solve;

import java.util.List;

import com.jigsaw.solver.image.JigsawImageService.SolveData;

public record ComputedSolve(
        SolveData data, BoardSlotReport boardSlotReport, List<BoardSlotMatch> suggestions) {
    public ComputedSolve {
        suggestions = List.copyOf(suggestions);
    }
}
