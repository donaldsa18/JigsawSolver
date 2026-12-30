package com.jigsaw.solver.core;

import java.util.List;

/** Completion of the selected assembly, including fixed pieces and unresolved loose-piece IDs. */
public record AssemblySummary(boolean complete, int clustersRemaining, int assembledPieces, int totalPieces,
        List<String> unresolvedPieceIds) {
    public AssemblySummary {
        unresolvedPieceIds = List.copyOf(unresolvedPieceIds);
        if (clustersRemaining < 1 || assembledPieces < 1 || totalPieces < assembledPieces
                || unresolvedPieceIds.size() != totalPieces - assembledPieces
                || complete != (clustersRemaining == 1 && assembledPieces == totalPieces)) {
            throw new IllegalArgumentException("Assembly completion counts are inconsistent.");
        }
    }
}
