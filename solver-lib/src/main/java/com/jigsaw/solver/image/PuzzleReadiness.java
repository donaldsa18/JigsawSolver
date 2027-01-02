package com.jigsaw.solver.image;

import java.io.Serializable;
import java.util.List;

/** Immutable, native-resource-free preflight result. An expected count of -1 means unknown. */
public record PuzzleReadiness(Grid grid, List<Cell> cells, int occupied, int empty, int uncertain,
        int expectedLoosePieces, int detectedLoosePieces, Capabilities capabilities, List<Issue> issues)
        implements
            Serializable {
    public PuzzleReadiness {
        cells = List.copyOf(cells);
        issues = List.copyOf(issues);
    }

    public boolean ready() {
        return issues.stream()
                .noneMatch(issue -> issue.code() != IssueCode.INVENTORY_MISMATCH || !capabilities.partialAssembly());
    }

    /** Source of the saved grid, not independent proof that its dimensions are correct. */
    public enum GridProvenance {
        INFERRED, EXACT, UNKNOWN
    }
    public enum CellState {
        OCCUPIED, EMPTY, UNCERTAIN
    }
    public enum IssueCode {
        MISSING_BOARD, MISSING_WORKSPACE, INVALID_GRID, UNRELIABLE_GRID, REFERENCE_OCCLUSION, MISSING_FOREGROUND, UNCERTAIN_OCCUPANCY, PLACED_COUNT_CONFLICT, FOREGROUND_WITHOUT_PLACEMENTS, INVENTORY_MISMATCH, DUPLICATE_ID, INVALID_ID, INVALID_CANDIDATE, MISSING_CUTOUT, INVALID_CUTOUT, EMPTY_CUTOUT, INVALID_SCALE, PARTIAL_BOARD_UNSUPPORTED
    }

    /** Grid may be null if no grid could be interpreted. */
    public record Grid(int columns, int rows, int totalPieces, int savedPlacedPieces, GridProvenance provenance)
            implements
                Serializable {
    }
    public record Cell(int row, int column, CellState state, double coverage) implements Serializable {
    }
    public record Capabilities(boolean fixedPlacements, boolean partialAssembly, boolean artworkScoring,
            boolean flips, boolean referenceScoring, boolean boardSpaceMasks) implements Serializable {
    }
    public record Issue(IssueCode code, String message, String action) implements Serializable {
    }
}
