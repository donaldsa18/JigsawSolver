package com.jigsaw.solver.image.internal.board;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.function.Consumer;

import org.opencv.core.Mat;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

/** Computational board tracing boundary: borrows images and has no artifact or publication dependencies. */
public final class BoardAnalysis {
    private BoardAnalysis() {
    }

    public record Result(BoardPieceTracer.TraceResult traces, PlacedPieceOutliner.Result grid) {
    }

    public static Result analyze(Mat board, Mat foreground, Mat placedForeground,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Consumer<String> progress) {
        return analyze(board, foreground, placedForeground, null, pieceSize, progress);
    }

    public static Result analyze(Mat board, Mat foreground, Mat placedForeground, Mat occlusionMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Consumer<String> progress) {
        return analyze(board, foreground, placedForeground, occlusionMask, pieceSize, null, progress);
    }

    public static Result analyze(Mat board, Mat foreground, Mat placedForeground, Mat occlusionMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Integer knownCount, Consumer<String> progress) {
        return analyze(board, foreground, placedForeground, occlusionMask, pieceSize, knownCount, null, progress);
    }

    public static Result analyze(Mat board, Mat foreground, Mat placedForeground, Mat occlusionMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Integer knownCount, Integer nominalCount,
            Consumer<String> progress) {
        return analyze(board, foreground, placedForeground, occlusionMask, pieceSize, knownCount, nominalCount,
                null, progress);
    }

    public static Result analyze(Mat board, Mat foreground, Mat placedForeground, Mat occlusionMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Integer knownCount, Integer nominalCount,
            JigsawImageService.GridHint correctedGrid, Consumer<String> progress) {
        ForkJoinTask<BoardPieceTracer.TraceResult> tracing = ForkJoinPool.commonPool().submit(
                () -> new BoardPieceTracer().trace(board, foreground, pieceSize, occlusionMask));
        PlacedPieceOutliner.Result outlines;
        try {
            progress.accept("Outlining the placed pieces...");
            outlines = PlacedPieceOutliner.outline(board, placedForeground, occlusionMask, knownCount, nominalCount,
                    correctedGrid);
        } finally {
            tracing.quietlyJoin();
        }
        return new Result(tracing.join(), outlines);
    }
}
