package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.CoordinatePoint;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

public final class BoardBackgroundRemover {
    private static final int MAXIMUM_GRABCUT_DIMENSION = 1600;
    private static final int MINIMUM_GRABCUT_SHORT_DIMENSION = 100;
    private static final int TARGET_GRABCUT_SHORT_DIMENSION = 240;
    private static final double MAXIMUM_GRABCUT_UPSCALE = 3;
    private static final double CONTEXT_EXPANSION = 1.12;
    private static final double TABLE_COLOR_SIGMA = 1.5;
    private static final double MINIMUM_TABLE_COLOR_RANGE = 10;
    private static final double MINIMUM_REMAINING_FOREGROUND_FRACTION = 0.01;
    private static final int MINIMUM_USABLE_SAMPLES = 3;
    // A disconnected artwork fragment can be much smaller than a whole puzzle cell.
    private static final double MINIMUM_COMPONENT_PIECE_AREA_FRACTION = 1.0 / 16;

    public Mat remove(Mat image, Mat source, Point[] boardCorners) {
        return remove(image, source, boardCorners, null);
    }

    public Mat remove(
            Mat image,
            Mat source,
            Point[] boardCorners,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize) {
        return remove(image, source, boardCorners, pieceSize, null);
    }

    public Mat remove(
            Mat image,
            Mat source,
            Point[] boardCorners,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            Point[] objectCorners) {
        if (image.empty() || image.channels() != 3 || image.cols() < 20 || image.rows() < 20) {
            throw new IllegalArgumentException("Board background removal requires a color image at least 20x20.");
        }
        if (source.empty() || source.channels() != 3 || boardCorners == null || boardCorners.length != 4) {
            throw new IllegalArgumentException(
                    "Board background removal requires a color source and four board corners.");
        }

        Point[] expandedCorners = expand(boardCorners);
        Mat context = null;
        Mat workImage = new Mat();
        Mat mask = null;
        Mat backgroundModel = null;
        Mat foregroundModel = null;
        Mat foreground = new Mat();
        Mat probableForeground = new Mat();
        Mat boardOcclusion = null;
        Mat alpha = new Mat();
        Mat outputAlpha = new Mat();
        Mat backgroundSeeds = null;
        List<Mat> channels = new ArrayList<>();
        Mat rgba = null;
        MatOfPoint2f sourceCorners = null;
        MatOfPoint2f contextCorners = null;
        MatOfPoint2f boardPoints = null;
        MatOfPoint2f contextBoardPoints = null;
        Mat sourceToContext = null;
        MatOfPoint2f scaledContextBoard = null;
        MatOfPoint2f outputCorners = null;
        Mat contextToOutput = null;
        try {
            if (objectCorners != null) {
                boardOcclusion = BoardOcclusionMask.project(
                        boardCorners, objectCorners, image.cols(), image.rows());
            }
            context = PerspectiveCropper.rectify(source, expandedCorners);
            sourceCorners = new MatOfPoint2f(expandedCorners);
            contextCorners = new MatOfPoint2f(
                    new Point(0, 0),
                    new Point(context.cols() - 1, 0),
                    new Point(context.cols() - 1, context.rows() - 1),
                    new Point(0, context.rows() - 1));
            boardPoints = new MatOfPoint2f(boardCorners);
            contextBoardPoints = new MatOfPoint2f();
            sourceToContext = Imgproc.getPerspectiveTransform(sourceCorners, contextCorners);
            Core.perspectiveTransform(boardPoints, contextBoardPoints, sourceToContext);

            double scale = workScale(context);
            Imgproc.resize(context, workImage, new Size(
                    Math.max(1, Math.round(context.cols() * scale)),
                    Math.max(1, Math.round(context.rows() * scale))), 0, 0,
                    scale > 1 ? Imgproc.INTER_LINEAR : Imgproc.INTER_AREA);
            mask = new Mat(workImage.rows(), workImage.cols(), CvType.CV_8UC1,
                    new Scalar(Imgproc.GC_PR_FGD));
            backgroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
            foregroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
            backgroundSeeds = backgroundSeedMask(workImage.rows(), workImage.cols(),
                    Math.max(2, workImage.cols() / 40), Math.max(2, workImage.rows() / 40));
            if (outsidePhoto(expandedCorners, source.cols(), source.rows())) {
                excludeOutsidePhoto(source, expandedCorners, workImage, backgroundSeeds);
            }
            seedLikelyTablePixels(workImage, mask, backgroundSeeds);
            Imgproc.grabCut(workImage, mask, new Rect(), backgroundModel, foregroundModel,
                    5, Imgproc.GC_INIT_WITH_MASK);
            Core.compare(mask, new Scalar(Imgproc.GC_FGD), foreground, Core.CMP_EQ);
            Core.compare(mask, new Scalar(Imgproc.GC_PR_FGD), probableForeground, Core.CMP_EQ);
            Core.bitwise_or(foreground, probableForeground, alpha);
            if (pieceSize != null && pieceSize.width() > 0 && pieceSize.height() > 0) {
                double areaScale = Imgproc.contourArea(contextBoardPoints)
                        * workImage.cols() / context.cols() * workImage.rows() / context.rows()
                        / ((double) image.cols() * image.rows());
                double minimumComponentArea = (double) pieceSize.width() * pieceSize.height() * areaScale
                        * MINIMUM_COMPONENT_PIECE_AREA_FRACTION;
                retainComponentsAtLeast(alpha, minimumComponentArea);
            }

            double scaleX = (double) workImage.cols() / context.cols();
            double scaleY = (double) workImage.rows() / context.rows();
            Point[] boardInContext = contextBoardPoints.toArray();
            for (Point point : boardInContext) {
                point.x *= scaleX;
                point.y *= scaleY;
            }
            scaledContextBoard = new MatOfPoint2f(boardInContext);
            outputCorners = new MatOfPoint2f(
                    new Point(0, 0),
                    new Point(image.cols() - 1, 0),
                    new Point(image.cols() - 1, image.rows() - 1),
                    new Point(0, image.rows() - 1));
            contextToOutput = Imgproc.getPerspectiveTransform(scaledContextBoard, outputCorners);
            Imgproc.warpPerspective(alpha, outputAlpha, contextToOutput, image.size(),
                    Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
            BoardBorderRetention.recover(source, boardCorners, outputAlpha, pieceSize);
            if (boardOcclusion != null) {
                outputAlpha.setTo(new Scalar(0), boardOcclusion);
            }

            Core.split(image, channels);
            channels.add(outputAlpha);
            rgba = new Mat();
            Core.merge(channels, rgba);
            Mat result = rgba;
            rgba = null;
            return result;
        } finally {
            if (context != null) {
                context.release();
            }
            workImage.release();
            if (mask != null) {
                mask.release();
            }
            if (backgroundModel != null) {
                backgroundModel.release();
            }
            if (foregroundModel != null) {
                foregroundModel.release();
            }
            foreground.release();
            probableForeground.release();
            if (boardOcclusion != null) {
                boardOcclusion.release();
            }
            alpha.release();
            outputAlpha.release();
            if (backgroundSeeds != null) {
                backgroundSeeds.release();
            }
            channels.forEach(Mat::release);
            if (rgba != null) {
                rgba.release();
            }
            if (sourceCorners != null) {
                sourceCorners.release();
            }
            if (contextCorners != null) {
                contextCorners.release();
            }
            if (boardPoints != null) {
                boardPoints.release();
            }
            if (contextBoardPoints != null) {
                contextBoardPoints.release();
            }
            if (sourceToContext != null) {
                sourceToContext.release();
            }
            if (scaledContextBoard != null) {
                scaledContextBoard.release();
            }
            if (outputCorners != null) {
                outputCorners.release();
            }
            if (contextToOutput != null) {
                contextToOutput.release();
            }
        }
    }

    /** Checks the same expanded context and corner seeds used by background removal. */
    public static SampleInspection inspectSamples(Mat source, Point[] boardCorners) {
        if (source.empty() || source.channels() != 3 || boardCorners == null || boardCorners.length != 4) {
            throw new IllegalArgumentException("Sample inspection requires a color image and four board corners.");
        }
        Point[] expanded = expand(boardCorners);
        Mat context = PerspectiveCropper.rectify(source, expanded);
        Mat work = new Mat();
        Mat lab = new Mat();
        Mat coverage = null;
        try {
            double scale = workScale(context);
            Imgproc.resize(context, work, new Size(
                    Math.max(1, Math.round(context.cols() * scale)),
                    Math.max(1, Math.round(context.rows() * scale))), 0, 0,
                    scale > 1 ? Imgproc.INTER_LINEAR : Imgproc.INTER_AREA);
            Imgproc.cvtColor(work, lab, Imgproc.COLOR_BGR2Lab);
            int width = Math.max(2, work.cols() / 40);
            int height = Math.max(2, work.rows() / 40);
            if (outsidePhoto(expanded, source.cols(), source.rows())) {
                coverage = PhotoCoverage.mask(source, expanded, work.size());
            }
            double[][] means = new double[4][];
            boolean[] varied = new boolean[4];
            int[] disagreements = new int[4];
            List<List<CoordinatePoint>> outlines = sampleOutlines(expanded, context, work, width, height);
            boolean inconsistent = false;
            for (int i = 0; i < 4; i++) {
                int x = (i == 0 || i == 3) ? 0 : work.cols() - width;
                int y = (i < 2) ? 0 : work.rows() - height;
                Rect patch = new Rect(x, y, width, height);
                Mat sample = lab.submat(patch);
                Mat covered = coverage == null ? new Mat() : coverage.submat(patch);
                MatOfDouble mean = new MatOfDouble();
                MatOfDouble deviation = new MatOfDouble();
                try {
                    if (coverage != null && Core.countNonZero(covered) * 2 < width * height) {
                        continue;
                    }
                    Core.meanStdDev(sample, mean, deviation, covered);
                    means[i] = mean.toArray();
                    double[] spread = deviation.toArray();
                    varied[i] = spread[0] > 45 || spread[1] > 30 || spread[2] > 30;
                    inconsistent |= varied[i];
                } finally {
                    sample.release();
                    covered.release();
                    mean.release();
                    deviation.release();
                }
            }
            for (int i = 0; i < means.length; i++) {
                for (int j = 0; j < i; j++) {
                    if (means[i] == null || means[j] == null) {
                        continue;
                    }
                    boolean different = Math.abs(means[i][0] - means[j][0]) > 55
                            || Math.hypot(means[i][1] - means[j][1], means[i][2] - means[j][2]) > 30;
                    if (different) {
                        disagreements[i]++;
                        disagreements[j]++;
                        inconsistent = true;
                    }
                }
            }
            int maximum = java.util.Arrays.stream(disagreements).max().orElse(0);
            List<Sample> samples = new ArrayList<>();
            int usable = 0;
            for (int i = 0; i < 4; i++) {
                boolean checked = means[i] != null;
                usable += checked ? 1 : 0;
                samples.add(new Sample(outlines.get(i), checked, varied[i],
                        maximum > 0 && disagreements[i] == maximum));
            }
            return new SampleInspection(usable < MINIMUM_USABLE_SAMPLES, inconsistent, points(expanded), samples);
        } finally {
            context.release();
            work.release();
            lab.release();
            if (coverage != null) {
                coverage.release();
            }
        }
    }

    /**
     * One corner sample.
     *
     * @param checked false when too little of the patch lies inside the photo to judge it
     */
    public record Sample(List<CoordinatePoint> outline, boolean checked, boolean tooVaried, boolean differentColor) {
        public Sample {
            outline = List.copyOf(outline);
        }
    }

    /**
     * Result of checking the four corner samples.
     *
     * @param outsidePhoto too few corner samples lie inside the photo to judge the table
     */
    public record SampleInspection(boolean outsidePhoto, boolean inconsistentSamples,
            List<CoordinatePoint> expandedOutline, List<Sample> samples) {
        public SampleInspection {
            expandedOutline = List.copyOf(expandedOutline);
            samples = List.copyOf(samples);
        }
    }

    private static List<CoordinatePoint> points(Point[] points) {
        return java.util.Arrays.stream(points).map(point -> new CoordinatePoint(point.x, point.y)).toList();
    }

    private static List<List<CoordinatePoint>> sampleOutlines(
            Point[] expanded, Mat context, Mat work, int width, int height) {
        MatOfPoint2f contextCorners = new MatOfPoint2f(
                new Point(0, 0), new Point(context.cols() - 1, 0),
                new Point(context.cols() - 1, context.rows() - 1), new Point(0, context.rows() - 1));
        MatOfPoint2f photoCorners = new MatOfPoint2f(expanded);
        Mat transform = Imgproc.getPerspectiveTransform(contextCorners, photoCorners);
        List<List<CoordinatePoint>> result = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int x = (i == 0 || i == 3) ? 0 : work.cols() - width;
                int y = i < 2 ? 0 : work.rows() - height;
                double sx = (double) (context.cols() - 1) / Math.max(1, work.cols() - 1);
                double sy = (double) (context.rows() - 1) / Math.max(1, work.rows() - 1);
                MatOfPoint2f input = new MatOfPoint2f(
                        new Point(x * sx, y * sy), new Point((x + width - 1) * sx, y * sy),
                        new Point((x + width - 1) * sx, (y + height - 1) * sy),
                        new Point(x * sx, (y + height - 1) * sy));
                MatOfPoint2f output = new MatOfPoint2f();
                try {
                    Core.perspectiveTransform(input, output, transform);
                    result.add(points(output.toArray()));
                } finally {
                    input.release();
                    output.release();
                }
            }
            return result;
        } finally {
            contextCorners.release();
            photoCorners.release();
            transform.release();
        }
    }

    /** Keeps warp border fill out of the table seeds, and stops GrabCut learning it as table. */
    private static void excludeOutsidePhoto(Mat source, Point[] expanded, Mat workImage, Mat seeds) {
        Mat coverage = PhotoCoverage.mask(source, expanded, workImage.size());
        Mat coveredSeeds = new Mat();
        Mat outside = new Mat();
        try {
            Core.bitwise_and(seeds, coverage, coveredSeeds);
            if (Core.countNonZero(coveredSeeds) > 0) {
                Core.bitwise_not(coverage, outside);
                workImage.setTo(Core.mean(workImage, coveredSeeds), outside);
                coveredSeeds.copyTo(seeds);
            }
        } finally {
            coverage.release();
            coveredSeeds.release();
            outside.release();
        }
    }

    private static boolean outsidePhoto(Point[] corners, int width, int height) {
        for (Point point : corners) {
            if (point.x < 0 || point.y < 0 || point.x > width - 1 || point.y > height - 1) {
                return true;
            }
        }
        return false;
    }

    private static double workScale(Mat context) {
        double scale = Math.min(1, (double) MAXIMUM_GRABCUT_DIMENSION
                / Math.max(context.cols(), context.rows()));
        if (Math.min(context.cols(), context.rows()) < MINIMUM_GRABCUT_SHORT_DIMENSION) {
            scale = Math.max(scale, Math.min(MAXIMUM_GRABCUT_UPSCALE,
                    Math.min((double) TARGET_GRABCUT_SHORT_DIMENSION / Math.min(context.cols(), context.rows()),
                            (double) MAXIMUM_GRABCUT_DIMENSION / Math.max(context.cols(), context.rows()))));
        }
        return scale;
    }

    private static void retainComponentsAtLeast(Mat mask, double minimumArea) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat componentMask = new Mat();
        Mat retained = Mat.zeros(mask.rows(), mask.cols(), CvType.CV_8UC1);
        try {
            int componentCount = Imgproc.connectedComponentsWithStats(
                    mask, labels, stats, centroids, 8, CvType.CV_32S);
            for (int component = 1; component < componentCount; component++) {
                int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                if (area < minimumArea) {
                    continue;
                }
                Core.compare(labels, new Scalar(component), componentMask, Core.CMP_EQ);
                retained.setTo(new Scalar(255), componentMask);
            }
            retained.copyTo(mask);
        } finally {
            labels.release();
            stats.release();
            centroids.release();
            componentMask.release();
            retained.release();
        }
    }

    private static Point[] expand(Point[] corners) {
        double centerX = 0;
        double centerY = 0;
        for (Point corner : corners) {
            if (corner == null || !Double.isFinite(corner.x) || !Double.isFinite(corner.y)) {
                throw new IllegalArgumentException("Board corners must contain finite coordinates.");
            }
            centerX += corner.x / corners.length;
            centerY += corner.y / corners.length;
        }
        Point[] expanded = new Point[corners.length];
        for (int index = 0; index < corners.length; index++) {
            Point corner = corners[index];
            expanded[index] = new Point(
                    centerX + (corner.x - centerX) * CONTEXT_EXPANSION,
                    centerY + (corner.y - centerY) * CONTEXT_EXPANSION);
        }
        return expanded;
    }

    private static Mat backgroundSeedMask(int rows, int columns, int seedWidth, int seedHeight) {
        Mat seeds = Mat.zeros(rows, columns, CvType.CV_8UC1);
        Imgproc.rectangle(seeds, new Rect(0, 0, seedWidth, seedHeight), new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(columns - seedWidth, 0, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(0, rows - seedHeight, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(columns - seedWidth, rows - seedHeight, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        return seeds;
    }

    private static void seedLikelyTablePixels(Mat image, Mat mask, Mat backgroundSeeds) {
        Mat lab = new Mat();
        Mat likelyBackground = new Mat();
        MatOfDouble mean = new MatOfDouble();
        MatOfDouble deviation = new MatOfDouble();
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            Core.meanStdDev(lab, mean, deviation, backgroundSeeds);
            double[] centers = mean.toArray();
            double[] spreads = deviation.toArray();
            double[] lower = new double[3];
            double[] upper = new double[3];
            for (int channel = 0; channel < 3; channel++) {
                double range = Math.max(MINIMUM_TABLE_COLOR_RANGE, TABLE_COLOR_SIGMA * spreads[channel]);
                lower[channel] = Math.max(0, centers[channel] - range);
                upper[channel] = Math.min(255, centers[channel] + range);
            }
            Core.inRange(lab,
                    new Scalar(lower[0], lower[1], lower[2]),
                    new Scalar(upper[0], upper[1], upper[2]),
                    likelyBackground);
            long remainingForeground = image.total() - Core.countNonZero(likelyBackground);
            if (remainingForeground >= Math.ceil(image.total() * MINIMUM_REMAINING_FOREGROUND_FRACTION)) {
                mask.setTo(new Scalar(Imgproc.GC_PR_BGD), likelyBackground);
            }
            mask.setTo(new Scalar(Imgproc.GC_BGD), backgroundSeeds);
        } finally {
            lab.release();
            likelyBackground.release();
            mean.release();
            deviation.release();
        }
    }
}
