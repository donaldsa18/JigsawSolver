package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.AssemblyValidation;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.contour.ContourSolveStage;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;

/** Matches and fits pieces against the saved board; input images and piece masks are borrowed. */
public final class BoardMatchingStage {
    private BoardMatchingStage() {
    }

    public static Result process(Input input, Consumer<String> progress) throws IOException {
        Path boardPath = input.artifacts().resolve("board-region.jpg");
        if (!Files.isRegularFile(boardPath)) {
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                throw new IOException("Zolver requires the saved board image: " + boardPath);
            }
            String label = input.algorithm() == JigsawImageService.SolveAlgorithm.PUZZLESOLVER
                    ? "PuzzleSolver"
                    : input.algorithm().cliName();
            throw new IOException(label + " requires the saved board image: " + boardPath);
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
            try {
                PreparedPuzzle prepared = prepare(input, board, foreground);
                return process(input, prepared, progress);
            } finally {
                if (foreground != null) {
                    foreground.release();
                }
            }
        } finally {
            board.release();
        }
    }

    /** Assembles a prepared puzzle while its borrowed images remain alive. */
    public static Result process(Input input, PreparedPuzzle prepared, Consumer<String> progress) throws IOException {
        prepared.readiness().requireReady();
        if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
            return ZolverSolveStage.process(input, prepared, progress);
        }
        return ContourSolveStage.process(input, prepared, progress);
    }

    /** Borrows the board while loading and releasing the associated foreground mask. */
    public static Result process(Input input, Mat board, Consumer<String> progress) throws IOException {
        Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
        try {
            return process(input, prepare(input, board, foreground), progress);
        } finally {
            if (foreground != null) {
                foreground.release();
            }
        }
    }

    /** Borrows both images and the cutouts in input; their owner releases them after the result is consumed. */
    public static PreparedPuzzle prepare(Input input, Mat board, Mat foreground) throws IOException {
        return prepare(input, board, foreground, null);
    }

    /** Optional cutouts are indexed by candidate, allowing duplicate IDs to be diagnosed independently. */
    public static PreparedPuzzle prepare(Input input, Mat board, Mat foreground, List<Mat> cutouts) throws IOException {
        return prepare(input, board, foreground, cutouts, null);
    }

    public static PreparedPuzzle prepare(Input input, Mat board, Mat foreground, List<Mat> cutouts,
            List<String> candidateIds) throws IOException {
        if (cutouts != null && cutouts.size() != input.pieces().size()) {
            throw new IllegalArgumentException("Cutout inventory must match the candidate list.");
        }
        if (candidateIds != null && candidateIds.size() != input.pieces().size()) {
            throw new IllegalArgumentException("ID inventory must match the candidate list.");
        }
        var trace = input.boardTrace();
        var progress = trace == null ? null : trace.progress();
        PreparedPuzzle.Grid grid = progress == null || trace.boardWidth() != board.cols()
                || trace.boardHeight() != board.rows()
                        ? null
                        : new PreparedPuzzle.Grid(progress.columns(), progress.rows(),
                                progress.totalPieces(), progress.placedPieces());
        var size = trace == null ? null : trace.estimatedPieceSize();
        if (size == null && grid != null && grid.columns() > 0 && grid.rows() > 0) {
            size = new AnnotationData.EstimatedPieceSize(board.cols() / grid.columns(), board.rows() / grid.rows());
        }
        var workspace = input.workspacePieceSize();
        List<PreparedPuzzle.Piece> pieces = new ArrayList<>();
        for (int index = 0; index < input.pieces().size(); index++) {
            PieceCandidate candidate = input.pieces().get(index);
            String id = candidateIds != null
                    ? candidateIds.get(index)
                    : candidate == null ? null : candidate.piece().id();
            Mat cutout = cutouts != null
                    ? cutouts.get(index)
                    : id == null ? null : input.canonicalPieces().get(id);
            if (candidate == null) {
                pieces.add(new PreparedPuzzle.Piece(id, cutout, Double.NaN, "Invalid candidate geometry"));
                continue;
            }
            pieces.add(preparePiece(input, index, candidate, id, cutout, size, workspace));
        }
        return PreparedPuzzle.prepare(board, foreground, grid, pieces, input.algorithm(), input.artworkAvailable());
    }

    private static PreparedPuzzle.Piece preparePiece(Input input, int index, PieceCandidate candidate,
            String id, Mat cutout, AnnotationData.EstimatedPieceSize size,
            AnnotationData.EstimatedPieceSize workspace) {
        double scale = input.synthetic() ? 1 : Double.NaN;
        String scaleProblem = null;
        if (input.coordinateMetadata() != null) {
            scale = Double.NaN;
            var annotation = input.pieceAnnotations() == null || index >= input.pieceAnnotations().size()
                    ? null
                    : input.pieceAnnotations().get(index);
            try {
                var transform = input.coordinateMetadata().cutoutToBoard(annotation);
                if (cutout != null && !cutout.empty() && (transform.sourceWidth() != cutout.cols()
                        || transform.sourceHeight() != cutout.rows())) {
                    scaleProblem = "Persisted transform dimensions do not match the canonical cutout image";
                } else {
                    scale = transform.similarityScale();
                }
            } catch (IllegalArgumentException exception) {
                scaleProblem = exception.getMessage();
            }
        } else if (!input.synthetic() && size != null && size.width() > 0 && size.height() > 0
                && workspace != null && workspace.width() > 0 && workspace.height() > 0
                && cutout != null && !cutout.empty() && cutout.channels() == 4) {
            Mat alpha = new Mat();
            try {
                Core.extractChannel(cutout, alpha, 3);
                Imgproc.threshold(alpha, alpha, 127, 255, Imgproc.THRESH_BINARY);
                int area = Core.countNonZero(alpha);
                if (area > 0) {
                    try {
                        scale = PieceGeometrySupport.sourceScale(candidate, area)
                                * Math.max(size.width(), size.height())
                                / Math.max(workspace.width(), workspace.height());
                    } catch (IOException exception) {
                        scaleProblem = exception.getMessage();
                    }
                }
            } finally {
                alpha.release();
            }
        }
        return new PreparedPuzzle.Piece(id, cutout, scale, scaleProblem);
    }

    public static Result screen(PreparedPuzzle prepared, Result result,
            Map<String, AssemblyValidator.Center> centers, Consumer<String> progress) throws IOException {
        var grid = prepared.grid();
        List<AssemblyValidator.PlacedMask> placed = new ArrayList<>();
        AssemblyValidation validation;
        try {
            if (prepared.readiness().capabilities().boardSpaceMasks()) {
                Map<String, PreparedPuzzle.Piece> pieces = new HashMap<>();
                prepared.pieces().forEach(piece -> pieces.put(piece.id(), piece));
                Map<String, Integer> slots = new HashMap<>();
                for (int index = 0; index < result.traces().gaps().size(); index++) {
                    slots.put(String.format(java.util.Locale.ROOT, "slot-%04d", index + 1), index);
                }
                for (BoardSlotMatch match : result.suggestions()) {
                    PreparedPuzzle.Piece piece = pieces.get(match.pieceId());
                    Integer slot = slots.get(match.slotId());
                    AssemblyValidator.Center center = centers.get(match.pieceId());
                    if (piece == null || slot == null || center == null
                            || match.targetX() == null || match.targetY() == null) {
                        throw new IOException("Cannot screen an assembly with missing piece, slot or pose geometry: "
                                + match.pieceId());
                    }
                    Mat mask = piece.boardMask();
                    try {
                        placed.add(AssemblyValidator.place(piece.id(), slot / grid.columns(), slot % grid.columns(),
                                mask, 1, match.rotationDegrees(), match.targetX(), match.targetY(), match.flipped(),
                                center.x(), center.y()));
                    } catch (IllegalArgumentException exception) {
                        throw new IOException("Invalid assembly pose for " + piece.id(), exception);
                    } finally {
                        mask.release();
                    }
                }
                validation = AssemblyValidator.validate(prepared.foreground(), grid.rows(), grid.columns(), placed);
            } else {
                var unavailable = AssemblyValidator.validate(
                        prepared.foreground(), grid.rows(), grid.columns(), List.of());
                String reason = "Board-scale cutout geometry is unavailable; no suggested masks were measured.";
                validation = new AssemblyValidation(AssemblyValidation.Status.UNVERIFIED,
                        unavailable.tolerances(), List.of(), List.of(), List.of(reason),
                        unavailable.note() + " " + reason);
            }
        } finally {
            placed.forEach(AssemblyValidator.PlacedMask::close);
        }
        BoardSlotReport report = result.report();
        progress.accept(validation.note());
        return new Result(new BoardSlotReport(report.boardImage(), report.referenceImage(), report.slotCount(),
                report.colorAvailable(), report.note() + " " + validation.note(), report.matches(),
                report.assembly(), validation), result.traces(), result.suggestions());
    }

    public record Input(Path artifacts, AnnotationData.BoardPieceTraceReport boardTrace,
            Path referencePath, List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces, AnnotationData.EstimatedPieceSize workspacePieceSize,
            JigsawImageService.SolveAlgorithm algorithm, boolean synthetic, boolean artworkAvailable,
            AnnotationData.CoordinateMetadata coordinateMetadata,
            List<AnnotationData.PieceCandidateAnnotation> pieceAnnotations) {
        public Input {
            // Keep null entries so preflight can report invalid saved piece data.
            pieces = Collections.unmodifiableList(new ArrayList<>(pieces));
            canonicalPieces = Collections.unmodifiableMap(new LinkedHashMap<>(canonicalPieces));
            pieceAnnotations = pieceAnnotations == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(pieceAnnotations));
        }
        public Input(Path artifacts, AnnotationData.BoardPieceTraceReport boardTrace,
                Path referencePath, List<PieceCandidate> pieces, Map<String, Mat> canonicalPieces,
                AnnotationData.EstimatedPieceSize workspacePieceSize,
                JigsawImageService.SolveAlgorithm algorithm, boolean synthetic, boolean artworkAvailable) {
            this(artifacts, boardTrace, referencePath, pieces, canonicalPieces, workspacePieceSize,
                    algorithm, synthetic, artworkAvailable, null, null);
        }
    }

    public record Result(BoardSlotReport report, BoardTraceStage.Result traces,
            List<BoardSlotMatch> suggestions) {
        public Result {
            suggestions = List.copyOf(suggestions);
        }

        public Result(BoardSlotReport report, BoardTraceStage.Result traces) {
            this(report, traces, report.matches().stream()
                    .filter(BoardSlotMatch::globallyAssigned).toList());
        }
    }
}
