package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle.DetectionEvaluation;
import com.jigsaw.solver.image.SyntheticPuzzle.DetectionMatch;
import com.jigsaw.solver.image.SyntheticPuzzle.SceneEvaluation;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;

/** Evaluates source-photo polygons without treating selected regions as automatic detections. */
public final class SceneAnnotationEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final double MATCH_IOU = 0.5;
    private static final int BOUNDARY_TOLERANCE_PIXELS = 2;

    private SceneAnnotationEvaluation() {
    }

    public static JigsawImageService.AnnotationResult annotate(Path groundTruth, Path output) throws IOException {
        return annotate(groundTruth, output, JigsawImageService.AnnotationAlgorithm.GRABCUT);
    }

    public static JigsawImageService.AnnotationResult annotate(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm) throws IOException {
        return annotate(groundTruth, output, algorithm, JigsawImageService.BoardAnnotationAlgorithm.DEFAULT);
    }

    public static JigsawImageService.AnnotationResult annotate(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return annotate(groundTruth, output, algorithm, boardAlgorithm,
                JigsawImageService.BoardOutlineAlgorithm.STANDARD);
    }

    public static JigsawImageService.AnnotationResult annotate(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm,
            JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm) throws IOException {
        JsonNode truth = JSON.readTree(groundTruth.toFile());
        if (truth == null || !supportedVersion(truth)
                || !truth.path("photoFingerprint").isTextual()) {
            throw new IOException("Invalid scene ground truth.");
        }
        Path directory = groundTruth.toAbsolutePath().normalize().getParent();
        if (directory == null) {
            throw new IOException("Scene ground truth must be inside a directory.");
        }
        Path photo = directory.resolve("scene.png");
        if (!truth.path("photoFingerprint").asText().equals(RunCache.fileFingerprint(photo))) {
            throw new IOException("Scene image does not match the ground truth.");
        }
        int width = truth.path("width").asInt();
        int height = truth.path("height").asInt();
        var regions = new JigsawImageService.AnnotationRegions(
                annotationPoints(polygon(truth.path("board"), width, height)),
                annotationPoints(polygon(truth.path("loosePieceRegion"), width, height)),
                annotationPoints(polygon(truth.path("reference"), width, height)),
                truth.path("referenceObject").isArray()
                        ? annotationPoints(polygon(truth.path("referenceObject"), width, height))
                        : null);
        return new JigsawImageService().annotateFresh(photo, output, (preview, previous) -> regions, false, algorithm,
                boardAlgorithm, outlineAlgorithm);
    }

    private static List<JigsawImageService.AnnotationPoint> annotationPoints(List<Point> points) {
        return points.stream().map(point -> new JigsawImageService.AnnotationPoint((int) point.x, (int) point.y))
                .toList();
    }

    private static boolean supportedVersion(JsonNode truth) {
        int version = truth.path("formatVersion").asInt();
        return version == 1 || version == 2;
    }

    public static SceneEvaluation evaluate(Path groundTruth, Path annotations) throws IOException {
        return detailedEvaluate(groundTruth, annotations).metrics();
    }

    /** Scores ordinary annotation polygons and maps detected candidate IDs to truth IDs for evaluation only. */
    public static DetectionEvaluation detailedEvaluate(Path groundTruth, Path annotations) throws IOException {
        JsonNode truth = JSON.readTree(groundTruth.toFile());
        JsonNode actual = JSON.readTree(annotations.toFile());
        if (truth == null || actual == null || !supportedVersion(truth)
                || !truth.path("photoFingerprint").isTextual() || !actual.path("photo").isTextual()) {
            throw new IOException("Invalid scene ground truth or annotations.");
        }

        int width = truth.path("width").asInt();
        int height = truth.path("height").asInt();
        if (width <= 0 || height <= 0 || actual.path("imageWidth").asInt() != width
                || actual.path("imageHeight").asInt() != height
                || !truth.path("photoFingerprint").asText()
                        .equals(RunCache.fileFingerprint(Path.of(actual.path("photo").asText())))) {
            throw new IOException("Annotations do not refer to the generated scene image.");
        }
        OpenCvImages.loadRuntime();
        Mat photo = OpenCvImages.readColor(Path.of(actual.path("photo").asText()));
        try {
            if (photo.cols() != width || photo.rows() != height) {
                throw new IOException("Scene dimensions do not match the photo.");
            }
        } finally {
            photo.release();
        }
        List<Point> expectedBoard = polygon(truth.path("board"), width, height);
        List<Point> actualBoard = polygon(actual.path("board"), width, height);
        if (expectedBoard.size() != 4 || actualBoard.size() != 4) {
            throw new IOException("Scene evaluation requires four board corners.");
        }
        double boardError = 0;
        for (int i = 0; i < 4; i++) {
            boardError += Math.hypot(expectedBoard.get(i).x - actualBoard.get(i).x,
                    expectedBoard.get(i).y - actualBoard.get(i).y);
        }
        List<Shape> expected = shapes(truth.path("loosePieces"), width, height);
        List<Shape> detected = shapes(actual.path("pieceCandidates"), width, height);
        return compare(expected, detected, boardError / 4);
    }

    static DetectionEvaluation compare(List<Shape> expected, List<Shape> detected, double boardError) {
        List<Match> matches = matchingCandidates(expected, detected);
        boolean[] usedExpected = new boolean[expected.size()];
        boolean[] usedDetected = new boolean[detected.size()];
        int count = 0;
        double totalIou = 0;
        Map<String, String> detectedToExpected = new HashMap<>();
        List<String> missedPieceIds = new ArrayList<>();
        List<String> extraDetectionIds = new ArrayList<>();
        List<DetectionMatch> matchDetails = new ArrayList<>();
        long expectedBoundaryPixels = 0;
        long detectedBoundaryPixels = 0;
        long expectedBoundaryMatched = 0;
        long detectedBoundaryMatched = 0;
        for (Match match : matches) {
            if (!usedExpected[match.expected()] && !usedDetected[match.detected()]) {
                usedExpected[match.expected()] = true;
                usedDetected[match.detected()] = true;
                count++;
                totalIou += match.iou();
                Shape expectedShape = expected.get(match.expected());
                Shape detectedShape = detected.get(match.detected());
                if (expectedShape.id() != null && detectedShape.id() != null) {
                    detectedToExpected.put(detectedShape.id(), expectedShape.id());
                }

                BoundaryCounts boundaries = boundaryCounts(expectedShape, detectedShape);
                expectedBoundaryPixels += boundaries.expectedPixels();
                detectedBoundaryPixels += boundaries.detectedPixels();
                expectedBoundaryMatched += boundaries.expectedMatched();
                detectedBoundaryMatched += boundaries.detectedMatched();
                Double piecePrecision = boundaries.detectedPixels() == 0
                        ? null
                        : (double) boundaries.detectedMatched() / boundaries.detectedPixels();
                Double pieceRecall = boundaries.expectedPixels() == 0
                        ? null
                        : (double) boundaries.expectedMatched() / boundaries.expectedPixels();
                matchDetails.add(new DetectionMatch(detectedShape.id(), expectedShape.id(), match.iou(),
                        piecePrecision, pieceRecall, boundaryF1(piecePrecision, pieceRecall)));
            }
        }
        for (int index = 0; index < expected.size(); index++) {
            if (!usedExpected[index] && expected.get(index).id() != null) {
                missedPieceIds.add(expected.get(index).id());
            }
        }
        for (int index = 0; index < detected.size(); index++) {
            if (!usedDetected[index] && detected.get(index).id() != null) {
                extraDetectionIds.add(detected.get(index).id());
            }
        }
        SceneEvaluation metrics = new SceneEvaluation(expected.size(), detected.size(), count,
                detected.isEmpty() ? null : (double) count / detected.size(),
                expected.isEmpty() ? null : (double) count / expected.size(),
                count == 0 ? null : totalIou / count, boardError);
        Double boundaryPrecision = detectedBoundaryPixels == 0
                ? null
                : (double) detectedBoundaryMatched / detectedBoundaryPixels;
        Double boundaryRecall = expectedBoundaryPixels == 0
                ? null
                : (double) expectedBoundaryMatched / expectedBoundaryPixels;
        Double boundaryF1 = boundaryF1(boundaryPrecision, boundaryRecall);
        matchDetails.sort(Comparator.comparingDouble(DetectionMatch::intersectionOverUnion)
                .thenComparing(match -> match.detectedId() == null ? "" : match.detectedId()));
        return new DetectionEvaluation(metrics, detectedToExpected, missedPieceIds, extraDetectionIds,
                MATCH_IOU, BOUNDARY_TOLERANCE_PIXELS, boundaryPrecision, boundaryRecall, boundaryF1, matchDetails);
    }

    private static Double boundaryF1(Double precision, Double recall) {
        if (precision == null || recall == null) {
            return null;
        }
        return precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
    }

    private static List<Match> matchingCandidates(List<Shape> expected, List<Shape> detected) {
        List<Match> matches = new ArrayList<>();
        for (int i = 0; i < expected.size(); i++) {
            for (int j = 0; j < detected.size(); j++) {
                if (overlaps(expected.get(i).bounds(), detected.get(j).bounds())) {
                    double iou = intersectionOverUnion(expected.get(i), detected.get(j));
                    if (iou >= MATCH_IOU) {
                        matches.add(new Match(i, j, iou));
                    }
                }
            }
        }
        matches.sort(Comparator.comparingDouble(Match::iou).reversed()
                .thenComparingInt(Match::expected).thenComparingInt(Match::detected));
        return matches;
    }

    static List<Shape> shapes(JsonNode array, int width, int height) throws IOException {
        if (!array.isArray()) {
            throw new IOException("Scene piece polygons must be an array.");
        }
        List<Shape> shapes = new ArrayList<>();
        for (JsonNode item : array) {
            List<Point> points = polygon(item.path("polygon"), width, height);
            MatOfPoint contour = new MatOfPoint(points.toArray(Point[]::new));
            try {
                shapes.add(new Shape(item.path("id").isTextual() ? item.path("id").asText() : null,
                        points, Imgproc.boundingRect(contour)));
            } finally {
                contour.release();
            }
        }
        return shapes;
    }

    static List<Point> polygon(JsonNode array, int width, int height) throws IOException {
        if (!array.isArray() || array.size() < 3) {
            throw new IOException("Scene polygon must contain at least three points.");
        }
        List<Point> points = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.path("x").canConvertToInt() || !item.path("y").canConvertToInt()
                    || !item.path("x").isIntegralNumber() || !item.path("y").isIntegralNumber()) {
                throw new IOException("Scene polygon contains invalid coordinates.");
            }
            int x = item.path("x").asInt();
            int y = item.path("y").asInt();
            if (x < 0 || y < 0 || x >= width || y >= height) {
                throw new IOException("Scene polygon is outside the photo.");
            }
            points.add(new Point(x, y));
        }
        return points;
    }

    private static boolean overlaps(Rect a, Rect b) {
        return a.x < (long) b.x + b.width && b.x < (long) a.x + a.width
                && a.y < (long) b.y + b.height && b.y < (long) a.y + a.height;
    }

    private static double intersectionOverUnion(Shape first, Shape second) {
        Rect a = first.bounds();
        Rect b = second.bounds();
        int x = Math.min(a.x, b.x);
        int y = Math.min(a.y, b.y);
        int width = Math.max(a.x + a.width, b.x + b.width) - x;
        int height = Math.max(a.y + a.height, b.y + b.height) - y;
        Mat firstMask = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat secondMask = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat overlap = new Mat();
        MatOfPoint firstContour = shifted(first.points(), x, y);
        MatOfPoint secondContour = shifted(second.points(), x, y);
        try {
            Imgproc.fillPoly(firstMask, List.of(firstContour), new Scalar(255));
            Imgproc.fillPoly(secondMask, List.of(secondContour), new Scalar(255));
            Core.bitwise_and(firstMask, secondMask, overlap);
            int intersection = Core.countNonZero(overlap);
            long union = (long) Core.countNonZero(firstMask) + Core.countNonZero(secondMask) - intersection;
            return union == 0 ? 0 : (double) intersection / union;
        } finally {
            firstMask.release();
            secondMask.release();
            overlap.release();
            firstContour.release();
            secondContour.release();
        }
    }

    private static MatOfPoint shifted(List<Point> points, int x, int y) {
        return new MatOfPoint(points.stream().map(point -> new Point(point.x - x, point.y - y))
                .toArray(Point[]::new));
    }

    private static BoundaryCounts boundaryCounts(Shape expected, Shape detected) {
        int padding = BOUNDARY_TOLERANCE_PIXELS;
        Rect a = expected.bounds();
        Rect b = detected.bounds();
        int x = Math.max(0, Math.min(a.x, b.x) - padding);
        int y = Math.max(0, Math.min(a.y, b.y) - padding);
        int right = Math.max(a.x + a.width, b.x + b.width) + padding;
        int bottom = Math.max(a.y + a.height, b.y + b.height) + padding;
        int width = right - x;
        int height = bottom - y;
        Mat expectedBoundary = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat detectedBoundary = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat expectedNear = new Mat();
        Mat detectedNear = new Mat();
        Mat overlap = new Mat();
        MatOfPoint expectedContour = shifted(expected.points(), x, y);
        MatOfPoint detectedContour = shifted(detected.points(), x, y);
        int kernelDiameter = 2 * BOUNDARY_TOLERANCE_PIXELS + 1;
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,
                new org.opencv.core.Size(kernelDiameter, kernelDiameter));
        try {
            Imgproc.drawContours(expectedBoundary, List.of(expectedContour), -1, new Scalar(255), 1);
            Imgproc.drawContours(detectedBoundary, List.of(detectedContour), -1, new Scalar(255), 1);
            Imgproc.dilate(expectedBoundary, expectedNear, kernel);
            Imgproc.dilate(detectedBoundary, detectedNear, kernel);
            Core.bitwise_and(detectedBoundary, expectedNear, overlap);
            long detectedMatched = Core.countNonZero(overlap);
            Core.bitwise_and(expectedBoundary, detectedNear, overlap);
            long expectedMatched = Core.countNonZero(overlap);
            return new BoundaryCounts(Core.countNonZero(expectedBoundary),
                    Core.countNonZero(detectedBoundary), expectedMatched, detectedMatched);
        } finally {
            expectedBoundary.release();
            detectedBoundary.release();
            expectedNear.release();
            detectedNear.release();
            overlap.release();
            expectedContour.release();
            detectedContour.release();
            kernel.release();
        }
    }

    record Shape(String id, List<Point> points, Rect bounds) {
    }

    private record Match(int expected, int detected, double iou) {
    }

    private record BoundaryCounts(long expectedPixels, long detectedPixels,
            long expectedMatched, long detectedMatched) {
    }
}
