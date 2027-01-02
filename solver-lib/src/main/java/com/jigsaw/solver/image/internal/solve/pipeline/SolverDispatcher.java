package com.jigsaw.solver.image.internal.solve.pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

import org.opencv.core.Mat;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.solve.PreparedPuzzle;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;

/** Loads the saved board and routes a prepared puzzle to the selected solver. */
public final class SolverDispatcher {
    private SolverDispatcher() {
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Consumer<String> progress)
            throws IOException {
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
            return process(input, board, progress);
        } finally {
            board.release();
        }
    }

    /** Assembles a prepared puzzle while its borrowed images remain alive. */
    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, PreparedPuzzle prepared,
            Consumer<String> progress) throws IOException {
        prepared.readiness().requireReady();
        if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
            return ZolverSolveStage.process(input, prepared, progress);
        }
        return ContourSolveStage.process(input, prepared, progress);
    }

    /** Borrows the board while loading and releasing the associated foreground mask. */
    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Mat board,
            Consumer<String> progress) throws IOException {
        Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
        Mat occlusion = null;
        try {
            occlusion = BoardTraceStage.readOcclusion(input.artifacts(), board);
            return process(input, BoardMatchingStage.prepare(input, board, foreground,
                    null, null, occlusion), progress);
        } finally {
            if (foreground != null) {
                foreground.release();
            }
            if (occlusion != null) {
                occlusion.release();
            }
        }
    }
}
