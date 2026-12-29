package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class BoardPieceTracer {
    private static final int MAXIMUM_ANALYSIS_DIMENSION = 1800;
    private static final int MAXIMUM_TRACES = 1500;
    private static final int ADAPTIVE_THRESHOLD_BLOCK_SIZE = 71;

    TraceResult trace(
            Mat board, Mat foregroundMask, LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize) {
        if (board.empty() || board.channels() != 3
                || foregroundMask.empty() || foregroundMask.channels() != 1
                || foregroundMask.rows() != board.rows() || foregroundMask.cols() != board.cols()) {
            throw new IllegalArgumentException("Board piece tracing requires a color image and matching foreground mask.");
        }
        if (pieceSize == null) {
            return new TraceResult(
                    List.of(), List.of(), "Could not estimate piece size; no board traces were produced.");
        }

        double scale = Math.min(1, (double) MAXIMUM_ANALYSIS_DIMENSION
                / Math.max(board.cols(), board.rows()));
        Mat work = new Mat();
        Mat gray = new Mat();
        Mat blackHat = new Mat();
        Mat seams = new Mat();
        Mat workForeground = new Mat();
        Mat candidateMask = new Mat();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat markers = new Mat();
        Mat background = new Mat();
        Mat seedMask = new Mat();
        Mat watershedImage = new Mat();
        Mat regionMask = new Mat();
        Mat contourInput = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.resize(board, work, new Size(
                    Math.max(1, Math.round(board.cols() * scale)),
                    Math.max(1, Math.round(board.rows() * scale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(foregroundMask, workForeground, work.size(), 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.cvtColor(work, gray, Imgproc.COLOR_BGR2GRAY);
            int expectedWidth = Math.max(1, (int) Math.round(pieceSize.width() * scale));
            int expectedHeight = Math.max(1, (int) Math.round(pieceSize.height() * scale));
            int minimumPieceDimension = Math.min(expectedWidth, expectedHeight);
            int kernelSize = Math.max(5, Math.min(15, (int) Math.round(minimumPieceDimension * 0.1) | 1));
            int thresholdBlockSize = Math.min(
                    ADAPTIVE_THRESHOLD_BLOCK_SIZE, Math.min(work.rows(), work.cols()));
            if (thresholdBlockSize % 2 == 0) {
                thresholdBlockSize--;
            }
            thresholdBlockSize = Math.max(3, thresholdBlockSize);
            Mat seamKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(kernelSize, kernelSize));
            Mat barrierKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(3, 3));
            Mat openKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(3, 3));
            try {
                Imgproc.morphologyEx(gray, blackHat, Imgproc.MORPH_BLACKHAT, seamKernel);
                Imgproc.adaptiveThreshold(
                        blackHat, seams, 255, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                        Imgproc.THRESH_BINARY, thresholdBlockSize, -2);
                Imgproc.dilate(seams, seams, barrierKernel);
                Core.bitwise_not(seams, candidateMask);
                Core.bitwise_and(candidateMask, workForeground, candidateMask);
                Imgproc.morphologyEx(candidateMask, candidateMask, Imgproc.MORPH_OPEN, openKernel);

                int componentCount = Imgproc.connectedComponentsWithStats(
                        candidateMask, labels, stats, centroids, 8, CvType.CV_32S);
                markers.create(work.rows(), work.cols(), CvType.CV_32SC1);
                markers.setTo(new Scalar(0));
                Core.compare(workForeground, new Scalar(0), background, Core.CMP_EQ);
                markers.setTo(new Scalar(1), background);

                double expectedArea = expectedWidth * (double) expectedHeight;
                List<BoundaryTrace> gaps = findInternalGaps(
                        workForeground, expectedWidth, expectedHeight, expectedArea, scale);
                int markerCount = 0;
                for (int component = 1; component < componentCount; component++) {
                    int x = (int) stats.get(component, Imgproc.CC_STAT_LEFT)[0];
                    int y = (int) stats.get(component, Imgproc.CC_STAT_TOP)[0];
                    int width = (int) stats.get(component, Imgproc.CC_STAT_WIDTH)[0];
                    int height = (int) stats.get(component, Imgproc.CC_STAT_HEIGHT)[0];
                    int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                    if (area < expectedArea * 0.35 || area > expectedArea * 2.2
                            || width < expectedWidth * 0.4 || width > expectedWidth * 2.1
                            || height < expectedHeight * 0.4 || height > expectedHeight * 2.1) {
                        continue;
                    }
                    Core.compare(labels, new Scalar(component), seedMask, Core.CMP_EQ);
                    markers.setTo(new Scalar(component + 1), seedMask);
                    markerCount++;
                }
                if (markerCount == 0) {
                    return new TraceResult(List.of(), gaps, "No piece-sized closed seams were detected.");
                }

                Imgproc.cvtColor(blackHat, watershedImage, Imgproc.COLOR_GRAY2BGR);
                Imgproc.watershed(watershedImage, markers);

                List<TraceCandidate> candidates = new ArrayList<>();
                for (int component = 1; component < componentCount; component++) {
                    double seedLabel = component + 1;
                    Core.compare(markers, new Scalar(seedLabel), regionMask, Core.CMP_EQ);
                    Core.bitwise_and(regionMask, workForeground, regionMask);
                    if (Core.countNonZero(regionMask) == 0) {
                        continue;
                    }
                    regionMask.copyTo(contourInput);
                    Imgproc.findContours(
                            contourInput, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                    for (MatOfPoint contour : contours) {
                        double area = Math.abs(Imgproc.contourArea(contour));
                        org.opencv.core.Rect bounds = Imgproc.boundingRect(contour);
                        if (area < expectedArea * 0.35 || area > expectedArea * 2.2
                                || bounds.width < expectedWidth * 0.4 || bounds.width > expectedWidth * 2.1
                                || bounds.height < expectedHeight * 0.4 || bounds.height > expectedHeight * 2.1) {
                            continue;
                        }
                        MatOfPoint2f contourPoints = new MatOfPoint2f(contour.toArray());
                        MatOfPoint2f simplified = new MatOfPoint2f();
                        try {
                            double perimeter = Imgproc.arcLength(contourPoints, true);
                            Imgproc.approxPolyDP(contourPoints, simplified, Math.max(1, perimeter * 0.008), true);
                            Point[] points = simplified.toArray();
                            if (points.length < 4) {
                                continue;
                            }
                            for (Point point : points) {
                                point.x /= scale;
                                point.y /= scale;
                            }
                            double areaScore = 1 - Math.min(1,
                                    Math.abs(Math.log(Math.max(1, area) / expectedArea)) / Math.log(2.2));
                            candidates.add(new TraceCandidate(
                                    points, new org.opencv.core.Rect(
                                            (int) Math.round(bounds.x / scale),
                                            (int) Math.round(bounds.y / scale),
                                            (int) Math.round(bounds.width / scale),
                                            (int) Math.round(bounds.height / scale)),
                                    Math.max(0, areaScore)));
                        } finally {
                            contourPoints.release();
                            simplified.release();
                        }
                    }
                    contours.forEach(MatOfPoint::release);
                    contours.clear();
                }

                candidates.sort(Comparator.comparingInt((TraceCandidate candidate) -> candidate.bounds().y)
                        .thenComparingInt(candidate -> candidate.bounds().x));
                List<TraceCandidate> unique = new ArrayList<>();
                for (TraceCandidate candidate : candidates) {
                    if (unique.stream().noneMatch(existing -> intersectionOverUnion(
                            candidate.bounds(), existing.bounds()) > 0.65)) {
                        unique.add(candidate);
                    }
                }
                List<BoundaryTrace> traces = unique.stream()
                        .limit(MAXIMUM_TRACES)
                        .map(candidate -> new BoundaryTrace(
                                candidate.points(), candidate.bounds(), candidate.confidence()))
                        .toList();
                return new TraceResult(traces, gaps, traces.isEmpty()
                        ? "No piece-sized closed seams were detected."
                        : null);
            } finally {
                seamKernel.release();
                barrierKernel.release();
                openKernel.release();
            }

        } finally {
            work.release();
            gray.release();
            blackHat.release();
            seams.release();
            workForeground.release();
            candidateMask.release();
            labels.release();
            stats.release();
            centroids.release();
            markers.release();
            background.release();
            seedMask.release();
            watershedImage.release();
            regionMask.release();
            contourInput.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static List<BoundaryTrace> findInternalGaps(
            Mat foreground, int expectedWidth, int expectedHeight, double expectedArea, double scale) {
        Mat background = new Mat();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat componentMask = new Mat();
        Mat contourInput = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Core.bitwise_not(foreground, background);
            int componentCount = Imgproc.connectedComponentsWithStats(
                    background, labels, stats, centroids, 8, CvType.CV_32S);
            List<TraceCandidate> candidates = new ArrayList<>();
            for (int component = 1; component < componentCount; component++) {
                int x = (int) stats.get(component, Imgproc.CC_STAT_LEFT)[0];
                int y = (int) stats.get(component, Imgproc.CC_STAT_TOP)[0];
                int width = (int) stats.get(component, Imgproc.CC_STAT_WIDTH)[0];
                int height = (int) stats.get(component, Imgproc.CC_STAT_HEIGHT)[0];
                int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                boolean touchesBorder = x == 0 || y == 0
                        || x + width >= foreground.cols() || y + height >= foreground.rows();
                if (touchesBorder || area < expectedArea * 0.35 || area > expectedArea * 2.2
                        || width < expectedWidth * 0.4 || width > expectedWidth * 2.1
                        || height < expectedHeight * 0.4 || height > expectedHeight * 2.1) {
                    continue;
                }

                Core.compare(labels, new Scalar(component), componentMask, Core.CMP_EQ);
                componentMask.copyTo(contourInput);
                Imgproc.findContours(
                        contourInput, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                for (MatOfPoint contour : contours) {
                    double areaInPixels = Math.abs(Imgproc.contourArea(contour));
                    org.opencv.core.Rect bounds = Imgproc.boundingRect(contour);
                    if (areaInPixels < expectedArea * 0.25 || bounds.width < expectedWidth * 0.35
                            || bounds.height < expectedHeight * 0.35) {
                        continue;
                    }
                    MatOfPoint2f contourPoints = new MatOfPoint2f(contour.toArray());
                    MatOfPoint2f simplified = new MatOfPoint2f();
                    try {
                        double perimeter = Imgproc.arcLength(contourPoints, true);
                        Imgproc.approxPolyDP(contourPoints, simplified, Math.max(1, perimeter * 0.008), true);
                        Point[] points = simplified.toArray();
                        if (points.length < 4) {
                            continue;
                        }
                        for (Point point : points) {
                            point.x /= scale;
                            point.y /= scale;
                        }
                        double areaScore = 1 - Math.min(1,
                                Math.abs(Math.log(Math.max(1, areaInPixels) / expectedArea)) / Math.log(2.2));
                        candidates.add(new TraceCandidate(
                                points,
                                new org.opencv.core.Rect(
                                        (int) Math.round(bounds.x / scale),
                                        (int) Math.round(bounds.y / scale),
                                        Math.max(1, (int) Math.round(bounds.width / scale)),
                                        Math.max(1, (int) Math.round(bounds.height / scale))),
                                Math.max(0, areaScore)));
                    } finally {
                        contourPoints.release();
                        simplified.release();
                    }
                }
                contours.forEach(MatOfPoint::release);
                contours.clear();
            }

            candidates.sort(Comparator.comparingInt((TraceCandidate candidate) -> candidate.bounds().y)
                    .thenComparingInt(candidate -> candidate.bounds().x));
            List<TraceCandidate> unique = new ArrayList<>();
            for (TraceCandidate candidate : candidates) {
                if (unique.stream().noneMatch(existing -> intersectionOverUnion(
                        candidate.bounds(), existing.bounds()) > 0.65)) {
                    unique.add(candidate);
                }
            }
            return unique.stream()
                    .limit(MAXIMUM_TRACES)
                    .map(candidate -> new BoundaryTrace(
                            candidate.points(), candidate.bounds(), candidate.confidence()))
                    .toList();
        } finally {
            background.release();
            labels.release();
            stats.release();
            centroids.release();
            componentMask.release();
            contourInput.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static double intersectionOverUnion(org.opencv.core.Rect first, org.opencv.core.Rect second) {
        int left = Math.max(first.x, second.x);
        int top = Math.max(first.y, second.y);
        int right = Math.min(first.x + first.width, second.x + second.width);
        int bottom = Math.min(first.y + first.height, second.y + second.height);
        double intersection = (double) Math.max(0, right - left) * Math.max(0, bottom - top);
        double union = (double) first.width * first.height + (double) second.width * second.height - intersection;
        return union > 0 ? intersection / union : 0;
    }

    record TraceResult(List<BoundaryTrace> traces, List<BoundaryTrace> gaps, String note) {
        TraceResult {
            traces = List.copyOf(traces);
            gaps = List.copyOf(gaps);
        }
    }

    record BoundaryTrace(Point[] polygon, org.opencv.core.Rect bounds, double confidence) {
        BoundaryTrace {
            polygon = copyPoints(polygon);
        }

        @Override
        public Point[] polygon() {
            return copyPoints(polygon);
        }

        private static Point[] copyPoints(Point[] points) {
            Point[] copy = new Point[points.length];
            for (int index = 0; index < points.length; index++) {
                copy[index] = new Point(points[index].x, points[index].y);
            }
            return copy;
        }
    }

    private record TraceCandidate(Point[] points, org.opencv.core.Rect bounds, double confidence) {
    }
}
