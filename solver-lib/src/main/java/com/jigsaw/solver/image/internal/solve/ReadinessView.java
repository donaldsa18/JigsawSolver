package com.jigsaw.solver.image.internal.solve;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.JigsawImageService.GridHint;
import com.jigsaw.solver.image.PuzzleReadiness;
import com.jigsaw.solver.image.internal.model.AnnotationData;

/** Converts native preparation diagnostics into the stable public value model. */
public final class ReadinessView {
    private ReadinessView() {
    }

    public static PuzzleReadiness from(PreparedPuzzle.Readiness source, AnnotationData.Annotations annotations,
            boolean boardOccluded, boolean missingBoard, String foregroundProblem,
            List<PuzzleReadiness.Issue> annotationIssues, GridHint hint) {
        var savedGrid = source.grid();
        var grid = savedGrid == null
                ? null
                : new PuzzleReadiness.Grid(savedGrid.columns(), savedGrid.rows(),
                        savedGrid.totalPieces(), savedGrid.savedPlacedPieces(), provenance(annotations));
        var cap = source.capabilities();
        var capabilities = new PuzzleReadiness.Capabilities(cap.fixedPlacements(), cap.partialAssembly(),
                cap.artworkScoring(), cap.flips(), cap.referenceScoring(), cap.boardSpaceMasks());
        List<PuzzleReadiness.Issue> issues = new ArrayList<>(annotationIssues);
        if (missingBoard) {
            issues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.MISSING_BOARD,
                    "The saved board image is missing or unreadable.", "Recreate or restore the board annotation."));
        }
        String gridProblem = gridProblem(grid, hint, annotations.confirmedPieceCount());
        String referenceProblem = referenceProblem(annotations);
        if (gridProblem != null) {
            issues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.UNRELIABLE_GRID, gridProblem,
                    action(PuzzleReadiness.IssueCode.UNRELIABLE_GRID)));
        }
        if (referenceProblem != null) {
            issues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.REFERENCE_OCCLUSION,
                    referenceProblem,
                    action(PuzzleReadiness.IssueCode.REFERENCE_OCCLUSION)));
        }
        boolean unknownGrid = gridProblem != null || referenceProblem != null;
        boolean unknownInventory = unknownGrid || missingBoard
                || source.issues().stream().anyMatch(issue -> switch (issue.code()) {
                    case INVALID_GRID, MISSING_FOREGROUND, UNCERTAIN_OCCUPANCY, PLACED_COUNT_CONFLICT,
                            FOREGROUND_WITHOUT_PLACEMENTS ->
                        true;
                    default -> false;
                });
        var cells = source.cells().stream().map(cell -> new PuzzleReadiness.Cell(cell.row(), cell.column(),
                unknownGrid
                        ? PuzzleReadiness.CellState.UNCERTAIN
                        : PuzzleReadiness.CellState.valueOf(cell.state().name()),
                cell.coverage())).toList();
        for (var issue : source.issues()) {
            var code = PuzzleReadiness.IssueCode.valueOf(issue.code().name());
            if (unknownInventory && code == PuzzleReadiness.IssueCode.INVENTORY_MISMATCH) {
                continue;
            }
            String message = issue.message();
            if (code == PuzzleReadiness.IssueCode.MISSING_FOREGROUND && foregroundProblem != null) {
                message += ": " + foregroundProblem;
            }
            if (code == PuzzleReadiness.IssueCode.UNCERTAIN_OCCUPANCY
                    && boardOccluded) {
                message += ". The selected reference object hides cells; move it outside the assembled border "
                        + "and reannotate before solving.";
            }
            issues.add(new PuzzleReadiness.Issue(code, message, action(code)));
        }
        return new PuzzleReadiness(grid, cells, unknownGrid ? 0 : source.occupied(), unknownGrid ? 0 : source.empty(),
                unknownGrid ? cells.size() : source.uncertain(),
                unknownInventory ? -1 : source.expectedLoosePieces(), source.detectedLoosePieces(), capabilities,
                issues);
    }

    private static String gridProblem(PuzzleReadiness.Grid grid, GridHint hint, Integer confirmedPieceCount) {
        if (grid == null) {
            return null;
        }
        if (confirmedPieceCount != null && confirmedPieceCount != grid.totalPieces()) {
            return "Saved grid has " + grid.totalPieces() + " cells, conflicting with the user-confirmed puzzle "
                    + "piece count " + confirmedPieceCount + ".";
        }
        if (hint != null && hint.pieceCount() != null && hint.pieceCount() != grid.totalPieces()) {
            return "Saved grid has " + grid.totalPieces() + " cells, conflicting with the supplied count "
                    + hint.pieceCount() + ".";
        }
        if (hint != null && hint.rows() != null
                && (hint.rows() != grid.rows() || hint.columns() != grid.columns())) {
            return "Saved grid is " + grid.rows() + " x " + grid.columns() + ", conflicting with supplied dimensions "
                    + hint.rows() + " x " + hint.columns() + ".";
        }
        if (grid.provenance() != PuzzleReadiness.GridProvenance.EXACT
                && (hint == null || (hint.rows() == null && !hint.useEstimate()))) {
            return "The saved grid is inferred or has unknown provenance; its dimensions are not independently confirmed.";
        }
        return null;
    }

    private static String referenceProblem(AnnotationData.Annotations annotations) {
        List<AnnotationData.PixelPoint> board = annotations.board();
        List<AnnotationData.PixelPoint> reference = annotations.referenceCorners();
        if (reference == null && annotations.referenceImage() == null) {
            return null;
        }
        if (board == null || board.size() != 4 || board.stream().anyMatch(p -> p == null)
                || (reference != null && (reference.size() != 4 || reference.stream().anyMatch(p -> p == null)))) {
            return "Cannot determine whether the selected reference overlaps the board.";
        }
        Point[] referencePoints;
        if (reference == null) {
            var bounds = annotations.referenceImage();
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                return "Cannot determine whether the selected reference overlaps the board.";
            }
            referencePoints = new Point[]{new Point(bounds.x(), bounds.y()),
                    new Point(bounds.x() + (double) bounds.width(), bounds.y()),
                    new Point(bounds.x() + (double) bounds.width(), bounds.y() + (double) bounds.height()),
                    new Point(bounds.x(), bounds.y() + (double) bounds.height())};
        } else {
            referencePoints = reference.stream().map(p -> new Point(p.x(), p.y())).toArray(Point[]::new);
        }
        Point[] boardPoints = board.stream().map(p -> new Point(p.x(), p.y())).toArray(Point[]::new);
        if (!isConvex(boardPoints) || !isConvex(referencePoints)) {
            return "Cannot determine whether the selected reference overlaps the board.";
        }
        MatOfPoint2f boardPolygon = new MatOfPoint2f(boardPoints);
        MatOfPoint2f referencePolygon = new MatOfPoint2f(referencePoints);
        Mat intersection = new Mat();
        try {
            double area = Imgproc.intersectConvexConvex(boardPolygon, referencePolygon, intersection);
            if (area < 0) {
                return "Cannot determine whether the selected reference overlaps the board.";
            }
            return area > 0
                    ? "The selected reference overlaps the board; its physical extent and hidden cells are unknown."
                    : null;
        } finally {
            intersection.release();
            referencePolygon.release();
            boardPolygon.release();
        }
    }

    private static boolean isConvex(Point[] points) {
        MatOfPoint contour = new MatOfPoint(points);
        try {
            return Imgproc.isContourConvex(contour);
        } finally {
            contour.release();
        }
    }

    private static PuzzleReadiness.GridProvenance provenance(AnnotationData.Annotations annotations) {
        var trace = annotations.boardTrace();
        return trace == null || trace.gridProvenance() == null
                ? PuzzleReadiness.GridProvenance.UNKNOWN
                : trace.gridProvenance();
    }

    private static String action(PuzzleReadiness.IssueCode code) {
        return switch (code) {
            case INVENTORY_MISMATCH ->
                "Review inventory and annotations; split suspected merged candidates or remove extra candidates, then reannotate if needed.";
            case DUPLICATE_ID, INVALID_ID -> "Review and correct piece IDs; reannotate if necessary.";
            case INVALID_CANDIDATE -> "Review the candidate geometry and reannotate or recut the piece.";
            case MISSING_CUTOUT, INVALID_CUTOUT, EMPTY_CUTOUT ->
                "Restore the cutout or reannotate and recut this piece.";
            case UNCERTAIN_OCCUPANCY, PLACED_COUNT_CONFLICT, FOREGROUND_WITHOUT_PLACEMENTS ->
                "Review the board mask and placed cells; correct or reannotate the board.";
            case INVALID_GRID -> "Review the grid and reannotate the board if it is incorrect.";
            case UNRELIABLE_GRID -> "Check the puzzle count and grid dimensions; reannotate if they do not match.";
            case REFERENCE_OCCLUSION ->
                "Move the physical reference outside the board and reannotate; hidden cells cannot be assumed empty.";
            case MISSING_BOARD, MISSING_FOREGROUND -> "Restore the board artifacts or reannotate the board.";
            case MISSING_WORKSPACE -> "Restore the rectified workspace or reannotate the puzzle.";
            case INVALID_SCALE -> "Review piece geometry and scale; recut or reannotate the piece.";
            case PARTIAL_BOARD_UNSUPPORTED -> "Select a solver supporting fixed placements or use an unstarted puzzle.";
        };
    }
}
