package com.jigsaw.solver.core;

import java.util.List;
import java.util.Objects;

/** Independent geometric screening, not a probability or confirmation of piece identity. */
public record AssemblyValidation(Status status, Tolerances tolerances, List<PlacementCheck> placements,
        List<NeighborCheck> neighbors, List<String> issues, String note) {
    public AssemblyValidation {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(tolerances, "tolerances");
        placements = List.copyOf(placements);
        neighbors = List.copyOf(neighbors);
        issues = List.copyOf(issues);
        Objects.requireNonNull(note, "note");
    }

    public enum Status {
        CONSISTENT, INCONSISTENT, UNVERIFIED
    }

    public record Tolerances(double maximumOverlapFraction, double maximumOutsideBoardFraction,
            double minimumNeighborSupport, double contactDistancePixels) {
    }

    public record PlacementCheck(String pieceId, int row, int column, double occupiedOverlapFraction,
            double outsideBoardFraction) {
    }

    public record NeighborCheck(String firstPieceId, String secondPieceId, double overlapFraction,
            double supportFraction, boolean consistent) {
    }
}
