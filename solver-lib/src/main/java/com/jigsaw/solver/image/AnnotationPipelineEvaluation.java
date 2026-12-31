package com.jigsaw.solver.image;

import java.util.List;
import java.util.Map;

/** Synthetic evaluation only; oracle inputs are never substituted into a production solve. */
public record AnnotationPipelineEvaluation(List<StageResult> stages, List<String> limitations) {
    public AnnotationPipelineEvaluation {
        stages = List.copyOf(stages);
        limitations = List.copyOf(limitations);
    }

    public enum Stage {
        RECTIFICATION, LOOSE_DETECTION, TOUCHING_SPLIT, CUTOUT_EXPORT, BOARD_SEGMENTATION, REFERENCE_REFINEMENT, GRID_INFERENCE, OCCUPANCY, BOARD_TRACING, END_TO_END_MASKS
    }

    public enum Inputs {
        ORACLE, CUMULATIVE
    }

    public enum Status {
        MEASURED, UNAVAILABLE, FAILED
    }

    /** Missing measurements are omitted, never replaced by zero or a success-shaped fallback. */
    public record StageResult(Stage stage, Inputs inputs, Status status, Map<String, Double> metrics,
            double seconds, List<String> notes, String error) {
        public StageResult {
            metrics = Map.copyOf(metrics);
            notes = List.copyOf(notes);
        }
    }
}
