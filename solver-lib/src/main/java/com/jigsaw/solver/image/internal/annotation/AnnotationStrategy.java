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

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Selects photo-space outlines. Inputs are borrowed; the returned result must be closed. */
@FunctionalInterface
public interface AnnotationStrategy {
    Result detect(Mat photo, Point[] loose, Point[] board,
            LoosePieceDetectionPipeline.PieceSizeEstimate size, Point[] reference) throws IOException;

    enum Method {
        GRABCUT("grabcut", true), FOREST_REFINED("forest-refined", false), FOREST("forest", false), WARM_TABLE(
                "warm-table", false), LOCAL_TABLE("local-table", false), THRESHOLD("threshold", false);

        private final String reportName;
        private final boolean sizeAssistedSplitting;

        Method(String reportName, boolean sizeAssistedSplitting) {
            this.reportName = reportName;
            this.sizeAssistedSplitting = sizeAssistedSplitting;
        }

        public String reportName() {
            return reportName;
        }

        boolean sizeAssistedSplitting() {
            return sizeAssistedSplitting;
        }
    }

    sealed interface Outcome permits Candidates, Unavailable, Failed {
    }

    /**
     * Owns the produced contours, including an empty successful list. Borrowed contours remain valid until
     * close or transfer. After transfer, the recipient must release every contour.
     */
    final class Candidates implements Outcome, AutoCloseable {
        private List<MatOfPoint> contours;
        private boolean closed;

        Candidates(List<MatOfPoint> contours) {
            this.contours = List.copyOf(contours);
        }

        public List<MatOfPoint> contours() {
            ensureOpen();
            return contours;
        }

        public List<MatOfPoint> takeContours() {
            ensureOpen();
            List<MatOfPoint> transferred = contours;
            contours = List.of();
            return transferred;
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("Detector candidates are closed.");
            }
        }

        @Override
        public void close() {
            if (!closed) {
                contours.forEach(MatOfPoint::release);
                contours = List.of();
                closed = true;
            }
        }
    }

    record Unavailable(String reason, boolean genericUnsuitable) implements Outcome {
        Unavailable(String reason) {
            this(reason, false);
        }

        public Unavailable {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record Failed(IOException failure) implements Outcome {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The original exception is propagated unchanged.")
        public Failed {
            Objects.requireNonNull(failure, "failure");
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The original exception is propagated unchanged.")
        public IOException failure() {
            return failure;
        }
    }

    /** Owns any candidate contours until closed or transferred. */
    record Result(Method method, Outcome outcome, String fallbackReason) implements AutoCloseable {
        public Result {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(outcome, "outcome");
        }

        @Override
        public void close() {
            if (outcome instanceof Candidates candidates) {
                candidates.close();
            }
        }
    }

    @FunctionalInterface
    interface Attempt {
        Outcome detect() throws IOException;
    }

    record NamedAttempt(Method method, Attempt attempt) {
    }

    static AnnotationStrategy forAlgorithm(AnnotationAlgorithm algorithm) {
        return switch (algorithm) {
            case GRABCUT -> (photo, loose, board, size, reference) -> ranked(List.of(
                    new NamedAttempt(Method.GRABCUT, () -> {
                        try {
                            return new Candidates(RegionSeededGrabCut.slice(photo, loose, board, reference));
                        } catch (RegionSeededGrabCut.UnsuitableException failure) {
                            return new Unavailable(String.valueOf(failure.getMessage()));
                        }
                    }),
                    new NamedAttempt(Method.FOREST_REFINED, () -> forest(photo, loose, board, reference, true)),
                    new NamedAttempt(Method.FOREST, () -> forest(photo, loose, board, reference, false)),
                    new NamedAttempt(Method.WARM_TABLE,
                            () -> fromOptional(
                                    GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference))),
                    new NamedAttempt(Method.LOCAL_TABLE,
                            () -> fromOptional(
                                    LocalTablePieceDetector.detectOutside(photo, loose, board, size, reference)))));
            case AUTO -> (photo, loose, board, size, reference) -> {
                Outcome outcome = fromOptional(
                        GrabCutPieceSlicer.sliceOutsideBoard(photo, loose, board, size, reference));
                return new Result(outcome instanceof Candidates ? Method.WARM_TABLE : Method.THRESHOLD, outcome, null);
            };
            case THRESHOLD -> (photo, loose, board, size, reference) -> new Result(Method.THRESHOLD,
                    new Unavailable("threshold selected"), null);
        };
    }

    private static Outcome fromOptional(Optional<List<MatOfPoint>> outlines) {
        return outlines.<Outcome>map(Candidates::new).orElseGet(() -> new Unavailable("was unsuitable", true));
    }

    private static Outcome forest(Mat photo, Point[] loose, Point[] board, Point[] reference, boolean refined) {
        try {
            return new Candidates(refined
                    ? RefinedForestDetector.detectRefined(photo, loose, board, reference)
                    : RefinedForestDetector.detectUnrefined(photo, loose, board, reference));
        } catch (IOException failure) {
            return new Unavailable(String.valueOf(failure.getMessage()));
        }
    }

    static Result ranked(List<NamedAttempt> attempts) {
        List<String> reasons = new ArrayList<>();
        for (NamedAttempt named : attempts) {
            Outcome outcome;
            try {
                outcome = named.attempt().detect();
            } catch (IOException failure) {
                outcome = new Failed(failure);
            }
            if (outcome instanceof Unavailable unavailable) {
                reasons.add(named.method().reportName() + (unavailable.genericUnsuitable() ? " " : ": ")
                        + unavailable.reason());
            } else {
                return new Result(named.method(), outcome, reasons.isEmpty() ? null : String.join("; ", reasons));
            }
        }
        String reason = String.join("; ", reasons);
        return new Result(Method.THRESHOLD, new Unavailable(reason), reason);
    }
}
