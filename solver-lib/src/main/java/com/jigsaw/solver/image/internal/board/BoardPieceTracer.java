package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import static com.jigsaw.solver.image.internal.geometry.RectangleOverlap.intersectionOverUnion;

public final class BoardPieceTracer {
    private static final int MAXIMUM_ANALYSIS_DIMENSION = 1800;
    private static final int MAXIMUM_TRACES = 1500;
    private static final int ADAPTIVE_THRESHOLD_BLOCK_SIZE = 71;
    private static final int MINIMUM_OUTLINE_POINTS = 40;
    private static final int CONTOUR_FRACTION_BITS = 2;
    private static final int GRID_GUIDE_ALPHA = 120;

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    public TraceResult trace(
            Mat board, Mat foregroundMask, LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize) {
        return trace(board, foregroundMask, pieceSize, null);
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    public TraceResult trace(
            Mat board, Mat foregroundMask, LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            Mat occlusionMask) {
        if (occlusionMask != null) {
            if (occlusionMask.empty() || occlusionMask.type() != CvType.CV_8UC1
                    || occlusionMask.rows() != board.rows() || occlusionMask.cols() != board.cols()) {
                throw new IllegalArgumentException(
                        "Board piece tracing requires a board-sized 8-bit occlusion mask.");
            }
            Mat visibleForeground = foregroundMask.clone();
            try {
                visibleForeground.setTo(new Scalar(0), occlusionMask);
                TraceResult result = trace(board, visibleForeground, pieceSize);
                List<BoundaryTrace> visibleGaps = result.gaps().stream()
                        .filter(gap -> !overlaps(gap.bounds(), occlusionMask))
                        .toList();
                return new TraceResult(result.traces(), visibleGaps, result.note());
            } finally {
                visibleForeground.release();
            }
        }
        if (board.empty() || board.channels() != 3
                || foregroundMask.empty() || foregroundMask.channels() != 1
                || foregroundMask.rows() != board.rows() || foregroundMask.cols() != board.cols()) {
            throw new IllegalArgumentException(
                    "Board piece tracing requires a color image and matching foreground mask.");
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
                        workForeground, foregroundMask, expectedWidth, expectedHeight, expectedArea, scale);
                int markerCount = 0;
                for (int component = 1; component < componentCount; component++) {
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

                List<TraceCandidate> unique = uniqueCandidates(candidates);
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

    public static Mat createObservedGapOutline(
            Mat board, Mat foregroundMask, List<Point[]> seams, int columns, int rows) {
        if (board.empty() || board.channels() != 3 || foregroundMask.empty() || foregroundMask.channels() != 1
                || board.rows() != foregroundMask.rows() || board.cols() != foregroundMask.cols()
                || seams == null || columns < 0 || rows < 0 || (columns == 0) != (rows == 0)
                || columns > board.cols() || rows > board.rows()) {
            throw new IllegalArgumentException(
                    "Gap outlines require a color board, matching foreground mask, and piece seams.");
        }
        Mat outline = new Mat();
        Mat original = new Mat();
        Mat contourInput = new Mat();
        Mat seamLayer = null;
        Mat smoothingKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        List<MatOfPoint> edges = new ArrayList<>();
        try {
            Imgproc.cvtColor(board, outline, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(foregroundMask, outline, 3);
            outline.copyTo(original);

            foregroundMask.copyTo(contourInput);
            Imgproc.morphologyEx(contourInput, contourInput, Imgproc.MORPH_CLOSE, smoothingKernel);
            Imgproc.morphologyEx(contourInput, contourInput, Imgproc.MORPH_OPEN, smoothingKernel);
            Imgproc.findContours(
                    contourInput, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE);
            for (MatOfPoint contour : contours) {
                if (contour.rows() >= MINIMUM_OUTLINE_POINTS) {
                    edges.add(smoothClosedContour(contour.toArray()));
                }
            }
            // The last argument is the number of fractional bits in the sub-pixel vertices.
            Imgproc.polylines(outline, edges, true, new Scalar(0, 0, 255, 255), 3, Imgproc.LINE_AA,
                    CONTOUR_FRACTION_BITS);
            clearBorderStrokes(original, outline);
            // Seams are added last so they reach the outer edge, and only on puzzle pixels.
            seamLayer = outline.clone();
            drawSeams(seamLayer, foregroundMask, seams);
            seamLayer.copyTo(outline, foregroundMask);
            if (columns > 0) {
                drawGapGrid(outline, columns, rows);
            }
            return outline;
        } catch (RuntimeException | Error exception) {
            outline.release();
            throw exception;
        } finally {
            original.release();
            contourInput.release();
            if (seamLayer != null) {
                seamLayer.release();
            }
            smoothingKernel.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
            edges.forEach(MatOfPoint::release);
        }
    }

    private static void drawGapGrid(Mat outline, int columns, int rows) {
        double pitch = Math.min((double) outline.cols() / columns, (double) outline.rows() / rows);
        int radius = Math.max(1, (int) Math.round(pitch * 0.022));
        int spacing = Math.max(radius * 3 + 2, (int) Math.round(pitch * 0.11));
        Mat dots = Mat.zeros(outline.size(), CvType.CV_8UC1);
        Mat alpha = new Mat();
        Mat transparent = new Mat();
        try {
            for (int column = 1; column < columns; column++) {
                int x = (int) Math.round((double) column * outline.cols() / columns);
                for (int y = 0; y < outline.rows(); y += spacing) {
                    Imgproc.circle(dots, new Point(x, y), radius, new Scalar(255), Imgproc.FILLED);
                }
            }
            for (int row = 1; row < rows; row++) {
                int y = (int) Math.round((double) row * outline.rows() / rows);
                for (int x = 0; x < outline.cols(); x += spacing) {
                    Imgproc.circle(dots, new Point(x, y), radius, new Scalar(255), Imgproc.FILLED);
                }
            }
            Core.extractChannel(outline, alpha, 3);
            Core.compare(alpha, new Scalar(0), transparent, Core.CMP_EQ);
            Core.bitwise_and(dots, transparent, dots);
            // The solver treats alpha <= 127 as empty, including these visual guides.
            outline.setTo(new Scalar(0, 0, 255, GRID_GUIDE_ALPHA), dots);
        } finally {
            dots.release();
            alpha.release();
            transparent.release();
        }
    }

    /** Gaussian-smooths the pixel staircase without cutting across tabs and blanks. */
    private static MatOfPoint smoothClosedContour(Point[] contour) {
        double sigma = 3;
        int radius = (int) Math.ceil(3 * sigma);
        int fraction = 1 << CONTOUR_FRACTION_BITS;
        Point[] result = new Point[contour.length];
        for (int i = 0; i < contour.length; i++) {
            double x = 0;
            double y = 0;
            double total = 0;
            for (int k = -radius; k <= radius; k++) {
                double weight = Math.exp(-k * k / (2 * sigma * sigma));
                Point point = contour[Math.floorMod(i + k, contour.length)];
                x += weight * point.x;
                y += weight * point.y;
                total += weight;
            }
            result[i] = new Point(Math.round(x / total * fraction), Math.round(y / total * fraction));
        }
        return new MatOfPoint(result);
    }

    /**
     * Stretches of seam that shadow a gap edge would double its outline, so they are dropped and each cut end
     * is led straight to that edge.
     */
    private static void drawSeams(Mat outline, Mat foregroundMask, List<Point[]> seams) {
        if (seams.isEmpty()) {
            return;
        }
        // Seams join neighbouring grid corners, so their typical end-to-end length is the piece pitch.
        double[] spans = seams.stream()
                .mapToDouble(seam -> Math.hypot(
                        seam[seam.length - 1].x - seam[0].x, seam[seam.length - 1].y - seam[0].y))
                .sorted()
                .toArray();
        double pitch = spans[spans.length / 2];
        Mat placed = new Mat();
        Mat distance = new Mat();
        List<MatOfPoint> lines = new ArrayList<>();
        try {
            Imgproc.threshold(foregroundMask, placed, 127, 255, Imgproc.THRESH_BINARY);
            Imgproc.distanceTransform(placed, distance, Imgproc.DIST_L2, 5);
            float[] away = new float[(int) distance.total()];
            distance.get(0, 0, away);
            GapDistance gapDistance = new GapDistance(away, distance.cols(), distance.rows());
            for (Point[] seam : seams) {
                trimSeam(seam, gapDistance, 0.09 * pitch, 0.2 * pitch, lines);
            }
            Imgproc.polylines(outline, lines, false, new Scalar(0, 0, 255, 255), 3, Imgproc.LINE_AA);
        } finally {
            placed.release();
            distance.release();
            lines.forEach(MatOfPoint::release);
        }
    }

    private static void trimSeam(
            Point[] seam, GapDistance gapDistance, double near, double shortest, List<MatOfPoint> lines) {
        List<Point> dense = new ArrayList<>();
        for (int i = 1; i < seam.length; i++) {
            int steps = Math.max(1, (int) Math.ceil(
                    Math.hypot(seam[i].x - seam[i - 1].x, seam[i].y - seam[i - 1].y)));
            for (int step = 0; step < steps; step++) {
                dense.add(new Point(seam[i - 1].x + (seam[i].x - seam[i - 1].x) * step / steps,
                        seam[i - 1].y + (seam[i].y - seam[i - 1].y) * step / steps));
            }
        }
        dense.add(seam[seam.length - 1]);

        int start = 0;
        for (int end = 0; end <= dense.size(); end++) {
            if (end < dense.size() && gapDistance.at(dense.get(end)) >= near) {
                continue;
            }
            boolean cutStart = start > 0;
            boolean cutEnd = end < dense.size();
            // A short stretch cut at both ends is a sliver between two gap edges.
            if (end - start >= (cutStart && cutEnd ? shortest : 4)) {
                List<Point> line = new ArrayList<>(dense.subList(start, end));
                if (cutStart) {
                    List<Point> lead = gapDistance.pathToGap(line.get(0));
                    Collections.reverse(lead);
                    line.addAll(0, lead);
                }
                if (cutEnd) {
                    line.addAll(gapDistance.pathToGap(line.get(line.size() - 1)));
                }
                lines.add(new MatOfPoint(line.toArray(Point[]::new)));
            }
            start = end + 1;
        }
    }

    /** Distance of each board pixel from the nearest gap. */
    private record GapDistance(float[] data, int width, int height) {
        float at(Point point) {
            return at((int) point.x, (int) point.y);
        }

        private float at(int x, int y) {
            return data[Math.max(0, Math.min(height - 1, y)) * width + Math.max(0, Math.min(width - 1, x))];
        }

        List<Point> pathToGap(Point from) {
            List<Point> path = new ArrayList<>();
            int x = (int) from.x;
            int y = (int) from.y;
            float current = at(x, y);
            while (current > 0) {
                int bestX = x;
                int bestY = y;
                float best = current;
                for (int dy = -4; dy <= 4; dy++) {
                    for (int dx = -4; dx <= 4; dx++) {
                        float candidate = at(x + dx, y + dy);
                        if (candidate < best) {
                            best = candidate;
                            bestX = x + dx;
                            bestY = y + dy;
                        }
                    }
                }
                if (best >= current) {
                    break;
                }
                x = bestX;
                y = bestY;
                current = best;
                path.add(new Point(x, y));
            }
            return path;
        }
    }

    /** The puzzle's own outer edge runs along the board crop border and does not border a gap. */
    private static void clearBorderStrokes(Mat original, Mat outline) {
        int margin = Math.max(2, (int) Math.round(Math.min(outline.rows(), outline.cols()) * 0.01));
        Mat border = new Mat(outline.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            Imgproc.rectangle(border,
                    new Point(margin, margin),
                    new Point(outline.cols() - 1 - margin, outline.rows() - 1 - margin),
                    new Scalar(0), Imgproc.FILLED);
            original.copyTo(outline, border);
        } finally {
            border.release();
        }
    }

    private static boolean overlaps(org.opencv.core.Rect bounds, Mat occlusionMask) {
        Mat region = occlusionMask.submat(bounds);
        try {
            return Core.countNonZero(region) > 0;
        } finally {
            region.release();
        }
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    private static List<BoundaryTrace> findInternalGaps(
            Mat analysisForeground,
            Mat sourceForeground,
            int expectedWidth,
            int expectedHeight,
            double expectedArea,
            double scale) {
        Mat analysisBackground = new Mat();
        Mat sourceBackground = new Mat();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat componentMask = new Mat();
        Mat contourInput = new Mat();
        Mat hierarchy = new Mat();
        Mat floodMask = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Core.bitwise_not(analysisForeground, analysisBackground);
            Core.bitwise_not(sourceForeground, sourceBackground);
            int componentCount = Imgproc.connectedComponentsWithStats(
                    analysisBackground, labels, stats, centroids, 8, CvType.CV_32S);
            List<TraceCandidate> candidates = new ArrayList<>();
            double sourceExpectedArea = expectedArea / (scale * scale);
            int padding = Math.max(8, (int) Math.ceil(
                    Math.min(expectedWidth, expectedHeight) / scale * 0.25));
            for (int component = 1; component < componentCount; component++) {
                int x = (int) stats.get(component, Imgproc.CC_STAT_LEFT)[0];
                int y = (int) stats.get(component, Imgproc.CC_STAT_TOP)[0];
                int width = (int) stats.get(component, Imgproc.CC_STAT_WIDTH)[0];
                int height = (int) stats.get(component, Imgproc.CC_STAT_HEIGHT)[0];
                int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                boolean touchesBorder = x == 0 || y == 0
                        || x + width >= analysisForeground.cols()
                        || y + height >= analysisForeground.rows();
                if (touchesBorder || area < expectedArea * 0.12) {
                    continue;
                }

                Point coarseSeed = findComponentSeed(labels, component, x, y, width, height, centroids);
                int sourceX = (int) Math.round(coarseSeed.x / scale);
                int sourceY = (int) Math.round(coarseSeed.y / scale);
                int left = Math.max(0, (int) Math.floor(x / scale) - padding);
                int top = Math.max(0, (int) Math.floor(y / scale) - padding);
                int right = Math.min(sourceForeground.cols(),
                        (int) Math.ceil((x + width) / scale) + padding);
                int bottom = Math.min(sourceForeground.rows(),
                        (int) Math.ceil((y + height) / scale) + padding);
                org.opencv.core.Rect sourceBounds = new org.opencv.core.Rect(left, top, right - left, bottom - top);
                Mat sourceRegion = sourceBackground.submat(sourceBounds);
                try {
                    Point sourceSeed = findBackgroundSeed(
                            sourceRegion, sourceX - left, sourceY - top,
                            Math.max(8, (int) Math.ceil(2 / scale)));
                    if (sourceSeed == null) {
                        throw new IllegalStateException(
                                "Could not refine board-gap contour near " + sourceX + "," + sourceY + ".");
                    }
                    floodMask.create(sourceRegion.rows() + 2, sourceRegion.cols() + 2, CvType.CV_8UC1);
                    floodMask.setTo(Scalar.all(0));
                    Imgproc.floodFill(
                            sourceRegion, floodMask, sourceSeed, new Scalar(128),
                            new org.opencv.core.Rect(), Scalar.all(0), Scalar.all(0), 4);
                    Core.compare(sourceRegion, new Scalar(128), componentMask, Core.CMP_EQ);
                    componentMask.copyTo(contourInput);
                    Imgproc.findContours(
                            contourInput, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE);
                    for (MatOfPoint contour : contours) {
                        double areaInPixels = Math.abs(Imgproc.contourArea(contour));
                        org.opencv.core.Rect bounds = Imgproc.boundingRect(contour);
                        if (areaInPixels < sourceExpectedArea * 0.10) {
                            continue;
                        }
                        MatOfPoint2f contourPoints = new MatOfPoint2f(contour.toArray());
                        MatOfPoint2f simplified = new MatOfPoint2f();
                        Point[] points;
                        try {
                            Imgproc.approxPolyDP(contourPoints, simplified, 1.0, true);
                            points = simplified.toArray();
                        } finally {
                            contourPoints.release();
                            simplified.release();
                        }
                        if (points.length < 4) {
                            continue;
                        }
                        for (Point point : points) {
                            point.x += left;
                            point.y += top;
                        }
                        candidates.add(new TraceCandidate(
                                points,
                                new org.opencv.core.Rect(
                                        bounds.x + left, bounds.y + top, bounds.width, bounds.height),
                                Math.min(1, areaInPixels / sourceExpectedArea)));
                    }
                } finally {
                    sourceRegion.release();
                }
                contours.forEach(MatOfPoint::release);
                contours.clear();
            }

            List<TraceCandidate> unique = uniqueCandidates(candidates);
            return unique.stream()
                    .limit(MAXIMUM_TRACES)
                    .map(candidate -> new BoundaryTrace(
                            candidate.points(), candidate.bounds(), candidate.confidence()))
                    .toList();
        } finally {
            analysisBackground.release();
            sourceBackground.release();
            labels.release();
            stats.release();
            centroids.release();
            componentMask.release();
            contourInput.release();
            hierarchy.release();
            floodMask.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static Point findComponentSeed(
            Mat labels, int component, int x, int y, int width, int height, Mat centroids) {
        int centerX = Math.max(x, Math.min(x + width - 1,
                (int) Math.round(centroids.get(component, 0)[0])));
        int centerY = Math.max(y, Math.min(y + height - 1,
                (int) Math.round(centroids.get(component, 1)[0])));
        int maximumRadius = Math.max(width, height);
        for (int radius = 0; radius <= maximumRadius; radius++) {
            int left = Math.max(x, centerX - radius);
            int right = Math.min(x + width - 1, centerX + radius);
            int top = Math.max(y, centerY - radius);
            int bottom = Math.min(y + height - 1, centerY + radius);
            for (int searchX = left; searchX <= right; searchX++) {
                if ((int) labels.get(top, searchX)[0] == component) {
                    return new Point(searchX, top);
                }
                if (bottom != top && (int) labels.get(bottom, searchX)[0] == component) {
                    return new Point(searchX, bottom);
                }
            }
            for (int searchY = top + 1; searchY < bottom; searchY++) {
                if ((int) labels.get(searchY, left)[0] == component) {
                    return new Point(left, searchY);
                }
                if (right != left && (int) labels.get(searchY, right)[0] == component) {
                    return new Point(right, searchY);
                }
            }
        }
        throw new IllegalStateException("Could not find a seed for board-gap component " + component + ".");
    }

    private static Point findBackgroundSeed(Mat background, int centerX, int centerY, int maximumRadius) {
        for (int radius = 0; radius <= maximumRadius; radius++) {
            int left = Math.max(0, centerX - radius);
            int right = Math.min(background.cols() - 1, centerX + radius);
            int top = Math.max(0, centerY - radius);
            int bottom = Math.min(background.rows() - 1, centerY + radius);
            for (int x = left; x <= right; x++) {
                if (background.get(top, x)[0] == 255) {
                    return new Point(x, top);
                }
                if (bottom != top && background.get(bottom, x)[0] == 255) {
                    return new Point(x, bottom);
                }
            }
            for (int y = top + 1; y < bottom; y++) {
                if (background.get(y, left)[0] == 255) {
                    return new Point(left, y);
                }
                if (right != left && background.get(y, right)[0] == 255) {
                    return new Point(right, y);
                }
            }
        }
        return null;
    }

    private static List<TraceCandidate> uniqueCandidates(List<TraceCandidate> candidates) {
        candidates.sort(Comparator.comparingInt((TraceCandidate candidate) -> candidate.bounds().y)
                .thenComparingInt(candidate -> candidate.bounds().x));
        List<TraceCandidate> unique = new ArrayList<>();
        for (TraceCandidate candidate : candidates) {
            if (unique.stream().noneMatch(existing -> intersectionOverUnion(
                    candidate.bounds(), existing.bounds()) > 0.65)) {
                unique.add(candidate);
            }
        }
        return unique;
    }

    public record TraceResult(List<BoundaryTrace> traces, List<BoundaryTrace> gaps, String note) {
        public TraceResult {
            traces = List.copyOf(traces);
            gaps = List.copyOf(gaps);
        }
    }

    public record BoundaryTrace(Point[] polygon, org.opencv.core.Rect bounds, double confidence) {
        public BoundaryTrace {
            polygon = copyPoints(polygon);
            bounds = copyRect(bounds);
        }

        @Override
        public Point[] polygon() {
            return copyPoints(polygon);
        }

        @Override
        public org.opencv.core.Rect bounds() {
            return copyRect(bounds);
        }

        private static Point[] copyPoints(Point[] points) {
            Point[] copy = new Point[points.length];
            for (int index = 0; index < points.length; index++) {
                copy[index] = new Point(points[index].x, points[index].y);
            }
            return copy;
        }

        private static org.opencv.core.Rect copyRect(org.opencv.core.Rect rect) {
            return new org.opencv.core.Rect(rect.x, rect.y, rect.width, rect.height);
        }
    }

    private record TraceCandidate(Point[] points, org.opencv.core.Rect bounds, double confidence) {
    }
}
