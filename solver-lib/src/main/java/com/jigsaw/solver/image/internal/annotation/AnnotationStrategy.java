package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;

import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.internal.detection.GrabCutPieceSlicer;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

/**
 * Selects photo-space outlines; an empty result requests the shared threshold pipeline.
 * Returned contours belong to the caller, which must release them.
 */
@FunctionalInterface
interface AnnotationStrategy {
    Result detect(Mat photo, Point[] loose, Point[] board,
            LoosePieceDetectionPipeline.PieceSizeEstimate size, Point[] reference) throws IOException;

    record Result(String method, Optional<List<MatOfPoint>> outlines, String fallbackReason) {
        Result(String method, Optional<List<MatOfPoint>> outlines) {
            this(method, outlines, null);
        }

        public Result {
            if (method == null || method.isBlank()) {
                throw new IllegalArgumentException("Annotation method must be named.");
            }
            Objects.requireNonNull(outlines, "outlines");
        }
    }

    static AnnotationStrategy forAlgorithm(AnnotationAlgorithm algorithm) {
        return switch (algorithm) {
            case GRABCUT -> (photo, loose, board, size, reference) -> {
                try {
                    return new Result("grabcut",
                            Optional.of(RegionSeededGrabCut.slice(photo, loose, board, reference)));
                } catch (RegionSeededGrabCut.UnsuitableException failure) {
                    var outlines = GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference);
                    return new Result(outlines.isPresent() ? "warm-table" : "threshold", outlines,
                            failure.getMessage());
                }
            };
            case AUTO -> (photo, loose, board, size, reference) -> {
                var outlines = GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference);
                return new Result(outlines.isPresent() ? "warm-table" : "threshold", outlines);
            };
            case THRESHOLD -> (photo, loose, board, size, reference) -> new Result("threshold", Optional.empty());
        };
    }
}
