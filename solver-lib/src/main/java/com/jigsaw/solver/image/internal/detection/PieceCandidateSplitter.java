package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

public final class PieceCandidateSplitter {
    public enum Algorithm {
        NONE, COLOR_WATERSHED, DISTANCE_PARTITION
    }

    private static final int MAXIMUM_PARTS = 6;
    private static final double EXPECTED_PIECE_AREA_RATIO = 0.5;
    private static final double DISTANCE_EXPECTED_PIECE_AREA_RATIO = 0.6;
    private static final double SEED_DISTANCE_RATIO = 0.12;
    private static final double SEED_SPACING_RATIO = 0.5;
    private static final double SEED_RADIUS_RATIO = 0.08;
    private static final double MINIMUM_MASK_COVERAGE = 0.7;

    public List<PieceCandidate> split(
            Mat workspace,
            PieceCandidate candidate,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            String baseId) {
        return split(workspace, candidate, pieceSize, baseId, Algorithm.COLOR_WATERSHED);
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    public List<PieceCandidate> split(Mat workspace, PieceCandidate candidate,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, String baseId, Algorithm algorithm) {
        java.util.Objects.requireNonNull(algorithm, "algorithm");
        Rect bounds = candidate.pixelBounds();
        if (bounds.x < 0 || bounds.y < 0 || bounds.width <= 0 || bounds.height <= 0
                || bounds.x + bounds.width > workspace.cols()
                || bounds.y + bounds.height > workspace.rows()) {
            throw new IllegalArgumentException("Piece candidate bounds are outside the workspace: " + baseId);
        }
        if (algorithm == Algorithm.NONE || pieceSize == null || pieceSize.width() <= 0 || pieceSize.height() <= 0) {
            return List.of(copyCandidate(workspace, candidate, baseId));
        }

        Mat mask = Mat.zeros(bounds.height, bounds.width, CvType.CV_8UC1);
        MatOfPoint localContour = shiftedContour(candidate.contour(), bounds);
        Mat distance = new Mat();
        Mat markers = new Mat();
        Mat background = new Mat();
        Mat seedMask = new Mat();
        Mat crop = workspace.submat(bounds);
        Mat watershedImage = new Mat();
        List<PieceCandidate> parts = new ArrayList<>();
        try {
            Imgproc.drawContours(mask, List.of(localContour), 0, new Scalar(255), Imgproc.FILLED);
            int foregroundArea = Core.countNonZero(mask);
            double areaRatio = algorithm == Algorithm.DISTANCE_PARTITION
                    ? DISTANCE_EXPECTED_PIECE_AREA_RATIO
                    : EXPECTED_PIECE_AREA_RATIO;
            double expectedPieceArea = areaRatio * pieceSize.width() * (double) pieceSize.height();
            double angle = Math.toRadians(PieceImageExporter.canonicalRotation(candidate.contour()));
            double canonicalWidth = projectedWidth(candidate.contour(), angle);
            int areaSeeds = (int) Math.round(foregroundArea / expectedPieceArea);
            int widthSeeds = (int) Math.round(canonicalWidth / pieceSize.width());
            int targetParts = Math.max(1, Math.min(MAXIMUM_PARTS, Math.max(areaSeeds, widthSeeds)));
            if (targetParts < 2) {
                return List.of(copyCandidate(workspace, candidate, baseId));
            }

            Imgproc.distanceTransform(mask, distance, Imgproc.DIST_L2, 5);
            List<Peak> peaks = findPeaks(distance, pieceSize);
            List<Peak> seeds = separatedPeaks(peaks, pieceSize, targetParts);
            if (seeds.size() != targetParts) {
                return List.of(copyCandidate(workspace, candidate, baseId));
            }
            seeds.sort(Comparator.comparingInt(Peak::y).thenComparingInt(Peak::x));

            markers.create(bounds.height, bounds.width, CvType.CV_32SC1);
            markers.setTo(new Scalar(0));
            int seedRadius = Math.max(2,
                    (int) Math.round(Math.min(pieceSize.width(), pieceSize.height()) * SEED_RADIUS_RATIO));
            for (int index = 0; index < seeds.size(); index++) {
                Peak seed = seeds.get(index);
                Imgproc.circle(markers, new Point(seed.x(), seed.y()), seedRadius,
                        new Scalar(index + 2), Imgproc.FILLED);
            }
            Core.compare(mask, new Scalar(0), background, Core.CMP_EQ);
            markers.setTo(new Scalar(1), background);
            if (algorithm == Algorithm.DISTANCE_PARTITION) {
                partition(mask, markers, seeds);
            } else {
                crop.copyTo(watershedImage);
                watershedImage.setTo(new Scalar(0, 0, 0), background);
                Imgproc.watershed(watershedImage, markers);
            }

            int minimumRegionArea = Math.max(100, (int) Math.round(expectedPieceArea * 0.12));
            int assignedArea = 0;
            for (int index = 0; index < targetParts; index++) {
                Core.compare(markers, new Scalar(index + 2), seedMask, Core.CMP_EQ);
                Core.bitwise_and(seedMask, mask, seedMask);
                int regionArea = Core.countNonZero(seedMask);
                if (regionArea < minimumRegionArea) {
                    return unchangedCandidate(workspace, candidate, baseId, parts);
                }
                assignedArea += regionArea;
                PieceCandidate part = candidateFromMask(
                        workspace, candidate, seedMask, baseId + "-part-" + String.format("%02d", index + 1));
                if (part == null) {
                    return unchangedCandidate(workspace, candidate, baseId, parts);
                }
                parts.add(part);
            }
            if (assignedArea < foregroundArea * MINIMUM_MASK_COVERAGE) {
                return unchangedCandidate(workspace, candidate, baseId, parts);
            }
            return List.copyOf(parts);
        } catch (RuntimeException | Error exception) {
            parts.forEach(PieceCandidate::close);
            throw exception;
        } finally {
            mask.release();
            localContour.release();
            distance.release();
            markers.release();
            background.release();
            seedMask.release();
            crop.release();
            watershedImage.release();
        }
    }

    private static void partition(Mat mask, Mat markers, List<Peak> seeds) {
        byte[] row = new byte[mask.cols()];
        int[] labels = new int[mask.cols()];
        for (int y = 0; y < mask.rows(); y++) {
            mask.get(y, 0, row);
            for (int x = 0; x < mask.cols(); x++) {
                labels[x] = 1;
                if (row[x] == 0) {
                    continue;
                }
                double closest = Double.POSITIVE_INFINITY;
                for (int index = 0; index < seeds.size(); index++) {
                    Peak seed = seeds.get(index);
                    double dx = x - seed.x();
                    double dy = y - seed.y();
                    double distance = dx * dx + dy * dy;
                    if (distance < closest) {
                        closest = distance;
                        labels[x] = index + 2;
                    }
                }
            }
            markers.put(y, 0, labels);
        }
    }

    private static double projectedWidth(MatOfPoint contour, double angle) {
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        double minimum = Double.POSITIVE_INFINITY;
        double maximum = Double.NEGATIVE_INFINITY;
        for (Point point : contour.toArray()) {
            double position = point.x * cos - point.y * sin;
            minimum = Math.min(minimum, position);
            maximum = Math.max(maximum, position);
        }
        return maximum - minimum + 1;
    }

    private static List<Peak> findPeaks(Mat distance, LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize) {
        double minimumDistance = Math.max(2, Math.min(pieceSize.width(), pieceSize.height()) * SEED_DISTANCE_RATIO);
        List<Peak> peaks = new ArrayList<>();
        for (int y = 0; y < distance.rows(); y++) {
            for (int x = 0; x < distance.cols(); x++) {
                double value = distance.get(y, x)[0];
                if (value >= minimumDistance) {
                    peaks.add(new Peak(x, y, value));
                }
            }
        }
        peaks.sort(Comparator.comparingDouble(Peak::distance).reversed());
        return peaks;
    }

    private static List<Peak> separatedPeaks(
            List<Peak> peaks,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            int targetParts) {
        double minimumSpacing = Math.max(1, Math.min(pieceSize.width(), pieceSize.height()) * SEED_SPACING_RATIO);
        List<Peak> seeds = new ArrayList<>();
        for (Peak peak : peaks) {
            boolean tooClose = seeds.stream().anyMatch(
                    existing -> Math.hypot(existing.x() - peak.x(), existing.y() - peak.y()) < minimumSpacing);
            if (!tooClose) {
                seeds.add(peak);
                if (seeds.size() == targetParts) {
                    break;
                }
            }
        }
        return seeds;
    }

    private static PieceCandidate candidateFromMask(
            Mat workspace, PieceCandidate source, Mat mask, String id) {
        Mat contourInput = mask.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        MatOfPoint globalContour = null;
        boolean transferred = false;
        try {
            Imgproc.findContours(
                    contourInput, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            MatOfPoint contour = contours.stream()
                    .max(Comparator.comparingDouble(value -> Math.abs(Imgproc.contourArea(value))))
                    .orElse(null);
            if (contour == null || contour.rows() < 3) {
                return null;
            }
            Point[] globalPoints = contour.toArray();
            Rect sourceBounds = source.pixelBounds();
            for (Point point : globalPoints) {
                point.x += sourceBounds.x;
                point.y += sourceBounds.y;
            }
            globalContour = new MatOfPoint(globalPoints);
            Rect bounds = Imgproc.boundingRect(globalContour);
            double area = Math.abs(Imgproc.contourArea(globalContour));
            double aspect = (double) bounds.width / bounds.height;
            double rectangularity = area / ((double) bounds.width * bounds.height);
            double aspectScore = 1 - Math.min(1, Math.abs(Math.log(aspect)) / Math.log(2.2));
            double confidence = Math.max(0, Math.min(1,
                    0.65 * (1 - rectangularity) + 0.35 * aspectScore));
            PuzzlePiece piece = new PuzzlePiece(
                    id,
                    new NormalizedBounds(
                            (double) bounds.x / workspace.cols(),
                            (double) bounds.y / workspace.rows(),
                            (double) bounds.width / workspace.cols(),
                            (double) bounds.height / workspace.rows()),
                    globalContour.rows(),
                    confidence);
            PieceCandidate candidate = new PieceCandidate(piece, globalContour, bounds);
            transferred = true;
            return candidate;
        } finally {
            contourInput.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
            if (!transferred && globalContour != null) {
                globalContour.release();
            }
        }
    }

    private static List<PieceCandidate> unchangedCandidate(
            Mat workspace, PieceCandidate candidate, String baseId, List<PieceCandidate> partialParts) {
        partialParts.forEach(PieceCandidate::close);
        partialParts.clear();
        return List.of(copyCandidate(workspace, candidate, baseId));
    }

    private static PieceCandidate copyCandidate(Mat workspace, PieceCandidate candidate, String id) {
        MatOfPoint contour = new MatOfPoint(candidate.contour().toArray());
        Rect bounds = candidate.pixelBounds();
        PuzzlePiece sourcePiece = candidate.piece();
        PuzzlePiece piece = new PuzzlePiece(
                id,
                new NormalizedBounds(
                        (double) bounds.x / workspace.cols(),
                        (double) bounds.y / workspace.rows(),
                        (double) bounds.width / workspace.cols(),
                        (double) bounds.height / workspace.rows()),
                sourcePiece.contourPointCount(),
                sourcePiece.shapeConfidence());
        return new PieceCandidate(piece, contour, new Rect(bounds.x, bounds.y, bounds.width, bounds.height));
    }

    private static MatOfPoint shiftedContour(MatOfPoint contour, Rect bounds) {
        Point[] points = contour.toArray();
        for (Point point : points) {
            point.x -= bounds.x;
            point.y -= bounds.y;
        }
        return new MatOfPoint(points);
    }

    private record Peak(int x, int y, double distance) {
    }
}
