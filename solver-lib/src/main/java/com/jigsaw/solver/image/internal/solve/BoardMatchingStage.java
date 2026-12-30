package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.puzzlesolver.PuzzleSolverSolveStage;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;
import org.opencv.core.Mat;
import org.opencv.core.Core;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Consumer;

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
                    ? "PuzzleSolver" : input.algorithm().cliName();
            throw new IOException(label + " requires the saved board image: " + boardPath);
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
            try {
                PreparedPuzzle prepared = prepare(input, board, foreground);
                prepared.readiness().requireReady();
                if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                    return ZolverSolveStage.process(input, prepared, progress);
                }
                return PuzzleSolverSolveStage.process(input, prepared, progress);
            } finally {
                if (foreground != null) {
                    foreground.release();
                }
            }
        } finally {
            board.release();
        }
    }

    /** Borrows both images and the cutouts in input; their owner releases them after the result is consumed. */
    public static PreparedPuzzle prepare(Input input, Mat board, Mat foreground) throws IOException {
        var trace = input.boardTrace();
        var progress = trace == null ? null : trace.progress();
        PreparedPuzzle.Grid grid = progress == null || trace.boardWidth() != board.cols()
                || trace.boardHeight() != board.rows() ? null
                : new PreparedPuzzle.Grid(progress.columns(), progress.rows(),
                        progress.totalPieces(), progress.placedPieces());
        var size = trace == null ? null : trace.estimatedPieceSize();
        if (size == null && grid != null && grid.columns() > 0 && grid.rows() > 0) {
            size = new AnnotationData.EstimatedPieceSize(board.cols() / grid.columns(), board.rows() / grid.rows());
        }
        var workspace = input.workspacePieceSize();
        List<PreparedPuzzle.Piece> pieces = new ArrayList<>();
        for (PieceCandidate candidate : input.pieces()) {
            String id = candidate.piece().id();
            Mat cutout = input.canonicalPieces().get(id);
            double scale = input.synthetic() ? 1 : Double.NaN;
            String scaleProblem = null;
            if (!input.synthetic() && size != null && size.width() > 0 && size.height() > 0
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
            pieces.add(new PreparedPuzzle.Piece(id, cutout, scale, scaleProblem));
        }
        return PreparedPuzzle.prepare(board, foreground, grid, pieces, input.algorithm(), input.artworkAvailable());
    }

    public record Input(Path artifacts, AnnotationData.BoardPieceTraceReport boardTrace,
            Path referencePath, List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces, AnnotationData.EstimatedPieceSize workspacePieceSize,
            JigsawImageService.SolveAlgorithm algorithm, boolean synthetic, boolean artworkAvailable) {
    }

    public record Result(BoardSlotReport report, BoardTraceStage.Result traces,
            List<BoardSlotMatch> suggestions) {
        public Result(BoardSlotReport report, BoardTraceStage.Result traces) {
            this(report, traces, report.matches().stream()
                    .filter(BoardSlotMatch::globallyAssigned).toList());
        }
    }
}
