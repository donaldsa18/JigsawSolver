package com.jigsaw.solver.core;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Completion of the selected assembly, including fixed pieces and unresolved loose-piece IDs. */
public record AssemblySummary(boolean complete, int clustersRemaining, int assembledPieces, int totalPieces,
        List<String> unresolvedPieceIds, @JsonInclude(JsonInclude.Include.NON_DEFAULT) int missingPieces) {
    public AssemblySummary(boolean complete, int clustersRemaining, int assembledPieces, int totalPieces,
            List<String> unresolvedPieceIds) {
        this(complete, clustersRemaining, assembledPieces, totalPieces, unresolvedPieceIds, 0);
    }

    public AssemblySummary {
        unresolvedPieceIds = List.copyOf(unresolvedPieceIds);
        if (clustersRemaining < 1 || assembledPieces < 1 || totalPieces < assembledPieces
                || missingPieces < 0 || unresolvedPieceIds.size() + missingPieces != totalPieces - assembledPieces
                || complete != (clustersRemaining == 1 && assembledPieces == totalPieces)) {
            throw new IllegalArgumentException("Assembly completion counts are inconsistent.");
        }
    }
}
