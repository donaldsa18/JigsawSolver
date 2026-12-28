package com.jigsaw.solver.cli;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class GroundTruthEvaluator {
    Metrics evaluate(
            GroundTruthAnnotationTool.Review review,
            List<DatasetAnnotationTool.PieceCandidateAnnotation> candidates) throws IOException {
        if (review == null || review.outlines() == null || candidates == null || candidates.isEmpty()
                || review.image() == null || review.imageWidth() <= 0 || review.imageHeight() <= 0) {
            throw new IOException("Ground-truth review or automatic candidate list is empty.");
        }
        Set<String> expectedIds = new HashSet<>();
        for (DatasetAnnotationTool.PieceCandidateAnnotation candidate : candidates) {
            if (candidate == null || candidate.id() == null || !expectedIds.add(candidate.id())) {
                throw new IOException("Automatic candidate list contains an invalid or duplicate ID.");
            }
        }
        Set<String> reviewedIds = new HashSet<>();
        Set<String> allOutlineIds = new HashSet<>();
        int truePositives = 0;
        int falsePositives = 0;
        int falseNegatives = 0;
        int pending = 0;
        for (GroundTruthAnnotationTool.Outline outline : review.outlines()) {
            if (outline == null || outline.source() == null || outline.status() == null || outline.id() == null) {
                throw new IOException("Ground-truth review contains an invalid outline.");
            }
            if (!allOutlineIds.add(outline.id())) {
                throw new IOException("Ground-truth review contains duplicate outline IDs.");
            }
            if (outline.status() == GroundTruthAnnotationTool.Status.PENDING) {
                pending++;
            }
            if (outline.source() == GroundTruthAnnotationTool.Source.OPENCV) {
                if (!reviewedIds.add(outline.id())) {
                    throw new IOException("Duplicate OpenCV candidate review: " + outline.id());
                }
                if (outline.status() == GroundTruthAnnotationTool.Status.CONFIRMED) {
                    truePositives++;
                } else if (outline.status() == GroundTruthAnnotationTool.Status.REJECTED) {
                    falsePositives++;
                }
            } else if (outline.source() == GroundTruthAnnotationTool.Source.MANUAL
                    && outline.status() == GroundTruthAnnotationTool.Status.CONFIRMED) {
                falseNegatives++;
            }
        }
        if (pending > 0) {
            throw new IOException("Resolve all " + pending + " yellow pending outlines before evaluating.");
        }
        if (!reviewedIds.equals(expectedIds)) {
            throw new IOException("Ground-truth review does not contain every current OpenCV candidate.");
        }

        int predicted = truePositives + falsePositives;
        int groundTruthPieces = truePositives + falseNegatives;
        if (predicted == 0 || groundTruthPieces == 0) {
            throw new IOException("Evaluation needs at least one reviewed prediction and one confirmed piece.");
        }
        double precision = (double) truePositives / predicted;
        double recall = (double) truePositives / groundTruthPieces;
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        return new Metrics(
                "OpenCV",
                candidates.size(),
                truePositives,
                falsePositives,
                falseNegatives,
                groundTruthPieces,
                precision,
                recall,
                f1,
                "Object-level counts come from manual review. Recall is valid only if every missed visible piece was added.");
    }

    record Metrics(
            String detector,
            int predictionCount,
            int truePositives,
            int falsePositives,
            int falseNegatives,
            int groundTruthPieceCount,
            double precision,
            double recall,
            double f1,
            String note) {
    }
}
