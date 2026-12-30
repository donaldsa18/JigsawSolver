package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.PuzzleReadiness;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import java.util.ArrayList;
import java.util.List;

/** Converts native preparation diagnostics into the stable public value model. */
public final class ReadinessView {
    private ReadinessView() {
    }

    public static PuzzleReadiness from(PreparedPuzzle.Readiness source, AnnotationData.Annotations annotations,
            boolean missingBoard, String foregroundProblem, List<PuzzleReadiness.Issue> annotationIssues) {
        var savedGrid = source.grid();
        var grid = savedGrid == null ? null : new PuzzleReadiness.Grid(savedGrid.columns(), savedGrid.rows(),
                savedGrid.totalPieces(), savedGrid.savedPlacedPieces(), provenance(annotations));
        var cells = source.cells().stream().map(cell -> new PuzzleReadiness.Cell(cell.row(), cell.column(),
                PuzzleReadiness.CellState.valueOf(cell.state().name()), cell.coverage())).toList();
        var cap = source.capabilities();
        var capabilities = new PuzzleReadiness.Capabilities(cap.fixedPlacements(), cap.partialAssembly(),
                cap.artworkScoring(), cap.flips(), cap.referenceScoring(), cap.boardSpaceMasks());
        List<PuzzleReadiness.Issue> issues = new ArrayList<>(annotationIssues);
        if (missingBoard) {
            issues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.MISSING_BOARD,
                    "The saved board image is missing or unreadable.", "Recreate or restore the board annotation."));
        }
        for (var issue : source.issues()) {
            var code = PuzzleReadiness.IssueCode.valueOf(issue.code().name());
            String message = issue.message();
            if (code == PuzzleReadiness.IssueCode.MISSING_FOREGROUND && foregroundProblem != null) {
                message += ": " + foregroundProblem;
            }
            issues.add(new PuzzleReadiness.Issue(code, message, action(code)));
        }
        return new PuzzleReadiness(grid, cells, source.occupied(), source.empty(), source.uncertain(),
                source.expectedLoosePieces(), source.detectedLoosePieces(), capabilities, issues);
    }

    private static PuzzleReadiness.GridProvenance provenance(AnnotationData.Annotations annotations) {
        var trace = annotations.boardTrace();
        String note = trace == null ? null : trace.note();
        if ("synthetic".equals(annotations.photo())
                && "Generated synthetic board with known slots.".equals(note)) {
            return PuzzleReadiness.GridProvenance.EXACT;
        }
        if (note != null && note.contains("Grid inferred from board image seams.")) {
            return PuzzleReadiness.GridProvenance.INFERRED;
        }
        return PuzzleReadiness.GridProvenance.UNKNOWN;
    }

    private static String action(PuzzleReadiness.IssueCode code) {
        return switch (code) {
            case INVENTORY_MISMATCH -> "Review inventory and annotations; split suspected merged candidates or remove extra candidates, then reannotate if needed.";
            case DUPLICATE_ID, INVALID_ID -> "Review and correct piece IDs; reannotate if necessary.";
            case INVALID_CANDIDATE -> "Review the candidate geometry and reannotate or recut the piece.";
            case MISSING_CUTOUT, INVALID_CUTOUT, EMPTY_CUTOUT ->
                    "Restore the cutout or reannotate and recut this piece.";
            case UNCERTAIN_OCCUPANCY, PLACED_COUNT_CONFLICT, FOREGROUND_WITHOUT_PLACEMENTS ->
                    "Review the board mask and placed cells; correct or reannotate the board.";
            case INVALID_GRID -> "Review the grid and reannotate the board if it is incorrect.";
            case MISSING_BOARD, MISSING_FOREGROUND -> "Restore the board artifacts or reannotate the board.";
            case MISSING_WORKSPACE -> "Restore the rectified workspace or reannotate the puzzle.";
            case INVALID_SCALE -> "Review piece geometry and scale; recut or reannotate the piece.";
            case PARTIAL_BOARD_UNSUPPORTED -> "Select a solver supporting fixed placements or use an unstarted puzzle.";
        };
    }
}
