package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.puzzlesolver.PuzzleSolverSolveStage;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;
import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                return ZolverSolveStage.process(input, board, progress);
            }
            return PuzzleSolverSolveStage.process(input, board, progress);
        } finally {
            board.release();
        }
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
