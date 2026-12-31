package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.JigsawImageService.SolveData;

import java.util.List;

public record ComputedSolve(
        SolveData data, BoardSlotReport boardSlotReport, List<BoardSlotMatch> suggestions) {
    public ComputedSolve {
        suggestions = List.copyOf(suggestions);
    }
}
