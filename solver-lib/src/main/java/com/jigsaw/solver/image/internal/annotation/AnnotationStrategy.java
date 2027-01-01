package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;

import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.internal.detection.GrabCutPieceSlicer;
import com.jigsaw.solver.image.internal.detection.LocalTablePieceDetector;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.detection.RefinedForestDetector;

/**
 * Selects photo-space outlines; an empty result requests the shared threshold pipeline.
 * Returned contours belong to the caller, which must release them.
 */
@FunctionalInterface
public interface AnnotationStrategy {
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

    @FunctionalInterface
    interface Attempt {
        Optional<List<MatOfPoint>> detect() throws IOException;
    }

    record NamedAttempt(String method, Attempt attempt) {
    }

    final class UnavailableException extends IOException {
        private static final long serialVersionUID = 1L;

        UnavailableException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    static AnnotationStrategy forAlgorithm(AnnotationAlgorithm algorithm) {
        return switch (algorithm) {
            case GRABCUT -> (photo, loose, board, size, reference) -> ranked(List.of(
                    new NamedAttempt("grabcut", () -> {
                        try {
                            return Optional.of(RegionSeededGrabCut.slice(photo, loose, board, reference));
                        } catch (RegionSeededGrabCut.UnsuitableException failure) {
                            throw new UnavailableException(failure);
                        }
                    }),
                    new NamedAttempt("forest-refined", () -> forest(photo, loose, board, reference, true)),
                    new NamedAttempt("forest", () -> forest(photo, loose, board, reference, false)),
                    new NamedAttempt("warm-table",
                            () -> GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference)),
                    new NamedAttempt("local-table",
                            () -> LocalTablePieceDetector.detectOutside(photo, loose, board, size, reference))));
            case AUTO -> (photo, loose, board, size, reference) -> {
                var outlines = GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference);
                return new Result(outlines.isPresent() ? "warm-table" : "threshold", outlines);
            };
            case THRESHOLD -> (photo, loose, board, size, reference) -> new Result("threshold", Optional.empty());
        };
    }

    private static Optional<List<MatOfPoint>> forest(
            Mat photo, Point[] loose, Point[] board, Point[] reference, boolean refined) throws UnavailableException {
        try {
            return Optional.of(refined
                    ? RefinedForestDetector.detectRefined(photo, loose, board, reference)
                    : RefinedForestDetector.detectUnrefined(photo, loose, board, reference));
        } catch (IOException failure) {
            throw new UnavailableException(failure);
        }
    }

    static Result ranked(List<NamedAttempt> attempts) throws IOException {
        List<String> reasons = new ArrayList<>();
        for (NamedAttempt named : attempts) {
            try {
                var outlines = named.attempt().detect();
                if (outlines.isPresent()) {
                    return new Result(named.method(), outlines,
                            reasons.isEmpty() ? null : String.join("; ", reasons));
                }
                reasons.add(named.method() + " was unsuitable");
            } catch (UnavailableException failure) {
                reasons.add(named.method() + ": " + failure.getMessage());
            }
        }
        return new Result("threshold", Optional.empty(), String.join("; ", reasons));
    }
}
