package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;

public final class LoosePieceDetectionPipeline {
    private static final int MAXIMUM_PIECES = 1500;
    private static final int MINIMUM_DIMENSION = 12;
    private static final int MINIMUM_TABLE_CONTRAST = 12;
    private static final int TABLE_BLUR_SIZE = 5;

    public DetectionResult detect(Mat image, Point[] excludedPolygon, Point[] includedPolygon) {
        return detect(image, excludedPolygon, includedPolygon, null);
    }

    public DetectionResult detect(
            Mat image,
            Point[] excludedPolygon,
            Point[] includedPolygon,
            PieceSizeEstimate knownPieceSize) {
        return detect(image, excludedPolygon, includedPolygon, knownPieceSize, null);
    }

    public DetectionResult detect(
            Mat image, Point[] excludedPolygon, Point[] includedPolygon,
            PieceSizeEstimate knownPieceSize, Point[] referenceExclusion) {
        Mat allowedMask = new Mat(image.rows(), image.cols(), CvType.CV_8UC1, new Scalar(0));
        Mat hsv = new Mat();
        Mat borderMask = Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1);
        Mat colorMask = new Mat();
        Mat foreground = new Mat();
        Mat firstPassMask = new Mat();
        Mat finalMask = null;
        MatOfPoint included = new MatOfPoint(includedPolygon);
        MatOfPoint excluded = excludedPolygon == null ? null : new MatOfPoint(excludedPolygon);
        MatOfPoint reference = referenceExclusion == null ? null : new MatOfPoint(referenceExclusion);
        MatOfPoint2f included2f = new MatOfPoint2f(includedPolygon);
        MatOfPoint2f excluded2f = excludedPolygon == null ? null : new MatOfPoint2f(excludedPolygon);
        List<MatOfPoint> firstPassContours = new ArrayList<>();
        List<MatOfPoint> finalContours = new ArrayList<>();
        List<PieceCandidate> accepted = new ArrayList<>();
        try {
            Imgproc.fillPoly(allowedMask, List.of(included), new Scalar(255));
            if (excluded != null) {
                Imgproc.fillPoly(allowedMask, List.of(excluded), new Scalar(0));
            }

            if (reference != null) {
                Imgproc.fillPoly(allowedMask, List.of(reference), new Scalar(0));
            }

            Imgproc.cvtColor(image, hsv, Imgproc.COLOR_BGR2HSV);
            int borderWidth = Math.max(2, Math.min(image.cols(), image.rows()) / 20);
            Imgproc.rectangle(borderMask, new Rect(0, 0, image.cols(), image.rows()),
                    new Scalar(255), borderWidth);
            Core.bitwise_and(borderMask, allowedMask, borderMask);
            if (Core.countNonZero(borderMask) == 0) {
                allowedMask.copyTo(borderMask);
            }
            double backgroundSaturation = Core.mean(hsv, borderMask).val[1];
            double saturationThreshold = Math.max(55, Math.min(115, backgroundSaturation * 0.78));
            Core.inRange(
                    hsv,
                    new Scalar(0, 0, 45),
                    new Scalar(180, saturationThreshold, 255),
                    colorMask);
            Core.bitwise_and(colorMask, allowedMask, foreground);
            if (isNeutralTable(foreground, borderMask)) {
                segmentByTableContrast(image, borderMask, allowedMask, foreground);
            }

            Mat cleanupKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
            try {
                Imgproc.morphologyEx(foreground, firstPassMask, Imgproc.MORPH_OPEN, cleanupKernel);
                Imgproc.morphologyEx(firstPassMask, foreground, Imgproc.MORPH_CLOSE, cleanupKernel);
                Core.bitwise_and(foreground, allowedMask, firstPassMask);
                if (reference != null) {
                    Imgproc.fillPoly(firstPassMask, List.of(reference), new Scalar(0));
                }
            } finally {
                cleanupKernel.release();
            }

            firstPassContours = findContours(firstPassMask);
            PieceSizeEstimate pieceSize = knownPieceSize == null
                    ? estimatePieceSize(firstPassContours, image.size())
                    : knownPieceSize;
            finalMask = pieceSize == null || !hasMergedComponents(firstPassContours, pieceSize)
                    ? firstPassMask.clone()
                    : splitTouchingPieces(image, firstPassMask, pieceSize);
            Core.bitwise_and(finalMask, allowedMask, finalMask);
            if (reference != null) {
                Imgproc.fillPoly(finalMask, List.of(reference), new Scalar(0));
            }
            finalContours = findContours(finalMask);

            List<ContourCandidate> candidates = finalContours.stream()
                    .map(contour -> new ContourCandidate(contour, Imgproc.boundingRect(contour),
                            Math.abs(Imgproc.contourArea(contour))))
                    .filter(candidate -> isPieceCandidate(
                            candidate, pieceSize, image, included2f, excluded2f))
                    .sorted(Comparator.comparingInt((ContourCandidate candidate) -> candidate.bounds().y)
                            .thenComparingInt(candidate -> candidate.bounds().x))
                    .toList();

            for (int index = 0; index < Math.min(candidates.size(), MAXIMUM_PIECES); index++) {
                ContourCandidate candidate = candidates.get(index);
                Rect bounds = candidate.bounds();
                double aspect = (double) bounds.width / bounds.height;
                double rectangularity = candidate.area() / ((double) bounds.width * bounds.height);
                double aspectScore = 1 - Math.min(1, Math.abs(Math.log(aspect)) / Math.log(2.5));
                double shapeConfidence = Math.max(0, Math.min(1,
                        0.65 * (1 - rectangularity) + 0.35 * aspectScore));
                PuzzlePiece piece = new PuzzlePiece(
                        String.format("piece-%04d", index + 1),
                        new NormalizedBounds(
                                (double) bounds.x / image.cols(),
                                (double) bounds.y / image.rows(),
                                (double) bounds.width / image.cols(),
                                (double) bounds.height / image.rows()),
                        candidate.contour().toArray().length,
                        shapeConfidence);
                accepted.add(new PieceCandidate(piece, candidate.contour(), bounds));
            }

            DetectionResult result = new DetectionResult(
                    accepted, finalMask, pieceSize, Math.max(0, candidates.size() - MAXIMUM_PIECES));
            finalMask = null;
            return result;
        } catch (RuntimeException | Error exception) {
            accepted.forEach(PieceCandidate::close);
            throw exception;
        } finally {
            allowedMask.release();
            hsv.release();
            borderMask.release();
            colorMask.release();
            foreground.release();
            firstPassMask.release();
            if (finalMask != null) {
                finalMask.release();
            }
            if (reference != null) {
                reference.release();
            }
            included.release();
            included2f.release();
            if (excluded != null) {
                excluded.release();
            }
            if (excluded2f != null) {
                excluded2f.release();
            }
            releaseUnretainedContours(firstPassContours, List.of());
            releaseUnretainedContours(finalContours, accepted);
        }
    }

    // The saturation rule cannot work when it also selects most of the table itself.
    private static boolean isNeutralTable(Mat foreground, Mat borderMask) {
        Mat selectedBorder = new Mat();
        try {
            Core.bitwise_and(foreground, borderMask, selectedBorder);
            return Core.countNonZero(selectedBorder) > Core.countNonZero(borderMask) / 2;
        } finally {
            selectedBorder.release();
        }
    }

    private static void segmentByTableContrast(Mat image, Mat borderMask, Mat allowedMask, Mat foreground) {
        Mat lab = new Mat();
        Mat difference = new Mat();
        Mat squared = new Mat();
        Mat summed = new Mat();
        Mat distance = new Mat();
        Mat channelSum = new Mat(1, 3, CvType.CV_32FC1, new Scalar(1));
        try {
            // Median blur removes thin wood grain that would otherwise join the pieces together.
            Imgproc.medianBlur(image, lab, TABLE_BLUR_SIZE);
            Imgproc.cvtColor(lab, lab, Imgproc.COLOR_BGR2Lab);
            Core.absdiff(lab, medianColor(lab, borderMask), difference);
            difference.convertTo(difference, CvType.CV_32F);
            Core.multiply(difference, difference, squared);
            Core.transform(squared, summed, channelSum);
            Core.sqrt(summed, summed);
            summed.convertTo(distance, CvType.CV_8U);
            Core.bitwise_and(distance, allowedMask, distance);
            Imgproc.threshold(distance, foreground, MINIMUM_TABLE_CONTRAST, 255, Imgproc.THRESH_BINARY);
        } finally {
            lab.release();
            difference.release();
            squared.release();
            summed.release();
            distance.release();
            channelSum.release();
        }
    }

    private static Scalar medianColor(Mat image, Mat mask) {
        List<Mat> channels = new ArrayList<>();
        Mat histogram = new Mat();
        try {
            Core.split(image, channels);
            double half = Core.countNonZero(mask) / 2.0;
            double[] median = new double[3];
            for (int channel = 0; channel < median.length; channel++) {
                Imgproc.calcHist(List.of(channels.get(channel)), new MatOfInt(0), mask, histogram,
                        new MatOfInt(256), new MatOfFloat(0, 256));
                double count = 0;
                int value = 0;
                while (value < 255 && (count += histogram.get(value, 0)[0]) < half) {
                    value++;
                }
                median[channel] = value;
            }
            return new Scalar(median);
        } finally {
            channels.forEach(Mat::release);
            histogram.release();
        }
    }

    private static List<MatOfPoint> findContours(Mat mask) {
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            return contours;
        } catch (RuntimeException | Error exception) {
            contours.forEach(MatOfPoint::release);
            throw exception;
        } finally {
            hierarchy.release();
        }
    }

    private static PieceSizeEstimate estimatePieceSize(List<MatOfPoint> contours, Size imageSize) {
        double imageArea = imageSize.width * imageSize.height;
        List<Rect> plausible = contours.stream()
                .map(Imgproc::boundingRect)
                .filter(bounds -> bounds.width >= MINIMUM_DIMENSION && bounds.height >= MINIMUM_DIMENSION)
                .filter(bounds -> {
                    double aspect = (double) bounds.width / bounds.height;
                    return aspect >= 0.4 && aspect <= 2.5;
                })
                .filter(bounds -> (double) bounds.width * bounds.height <= imageArea * 0.02)
                .toList();
        if (plausible.isEmpty()) {
            return null;
        }
        return new PieceSizeEstimate(
                median(plausible.stream().map(bounds -> bounds.width).toList()),
                median(plausible.stream().map(bounds -> bounds.height).toList()));
    }

    private static Mat splitTouchingPieces(Mat image, Mat foregroundMask, PieceSizeEstimate pieceSize) {
        Mat distance = new Mat();
        Mat peaks = new Mat();
        Mat seeds = new Mat();
        Mat labels = new Mat();
        Mat markers = Mat.zeros(image.rows(), image.cols(), CvType.CV_32SC1);
        Mat background = new Mat();
        Mat seedMask = new Mat();
        Mat watershedMask = new Mat();
        try {
            Imgproc.distanceTransform(foregroundMask, distance, Imgproc.DIST_L2, 5);
            double seedDistance = Math.max(3, Math.min(pieceSize.width(), pieceSize.height()) * 0.27);
            Imgproc.threshold(distance, peaks, seedDistance, 255, Imgproc.THRESH_BINARY);
            peaks.convertTo(seeds, CvType.CV_8UC1);
            int seedKernelSize = Math.max(3, Math.min(9,
                    (int) Math.round(Math.min(pieceSize.width(), pieceSize.height()) * 0.05)) | 1);
            Mat seedKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(seedKernelSize, seedKernelSize));
            try {
                Imgproc.morphologyEx(seeds, seeds, Imgproc.MORPH_OPEN, seedKernel);
            } finally {
                seedKernel.release();
            }
            int seedCount = Imgproc.connectedComponents(seeds, labels, 8, CvType.CV_32S);
            if (seedCount <= 2) {
                return foregroundMask.clone();
            }

            Core.compare(foregroundMask, new Scalar(0), background, Core.CMP_EQ);
            markers.setTo(new Scalar(1), background);
            for (int label = 1; label < seedCount; label++) {
                Core.compare(labels, new Scalar(label), seedMask, Core.CMP_EQ);
                markers.setTo(new Scalar(label + 1), seedMask);
            }
            Imgproc.watershed(image, markers);
            Core.compare(markers, new Scalar(1), watershedMask, Core.CMP_GT);
            Core.bitwise_and(watershedMask, foregroundMask, watershedMask);
            return watershedMask.clone();
        } finally {
            distance.release();
            peaks.release();
            seeds.release();
            labels.release();
            markers.release();
            background.release();
            seedMask.release();
            watershedMask.release();
        }
    }

    private static boolean hasMergedComponents(
            List<MatOfPoint> contours, PieceSizeEstimate pieceSize) {
        double expectedArea = pieceSize.width() * (double) pieceSize.height();
        for (MatOfPoint contour : contours) {
            Rect bounds = Imgproc.boundingRect(contour);
            double area = Math.abs(Imgproc.contourArea(contour));
            if (area > expectedArea * 1.35
                    && (bounds.width > pieceSize.width() * 1.3
                            || bounds.height > pieceSize.height() * 1.3)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPieceCandidate(
            ContourCandidate candidate,
            PieceSizeEstimate pieceSize,
            Mat image,
            MatOfPoint2f included,
            MatOfPoint2f excluded) {
        Rect bounds = candidate.bounds();
        if (bounds.width < MINIMUM_DIMENSION || bounds.height < MINIMUM_DIMENSION
                || candidate.area() < 40
                || (included != null && !isFullyWithin(candidate.contour(), included))
                || (excluded != null && intersects(candidate.contour(), excluded))) {
            return false;
        }
        double aspect = (double) bounds.width / bounds.height;
        if (aspect < 0.35 || aspect > 2.8) {
            return false;
        }
        if (pieceSize == null) {
            return candidate.area() <= (double) image.cols() * image.rows() * 0.02;
        }
        return bounds.width >= pieceSize.width() * 0.4
                && bounds.width <= pieceSize.width() * 2.2
                && bounds.height >= pieceSize.height() * 0.4
                && bounds.height <= pieceSize.height() * 2.2
                && candidate.area() <= pieceSize.width() * (double) pieceSize.height() * 3.5;
    }

    private static boolean isFullyWithin(MatOfPoint contour, MatOfPoint2f region) {
        for (Point point : contour.toArray()) {
            if (Imgproc.pointPolygonTest(region, point, false) <= 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean intersects(MatOfPoint contour, MatOfPoint2f region) {
        for (Point point : contour.toArray()) {
            if (Imgproc.pointPolygonTest(region, point, false) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static int median(List<Integer> values) {
        List<Integer> sorted = values.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals") // Identity decides which native contour to release.
    private static void releaseUnretainedContours(
            List<MatOfPoint> contours, List<PieceCandidate> retained) {
        for (MatOfPoint contour : contours) {
            if (retained.stream().noneMatch(piece -> piece.contour() == contour)) {
                contour.release();
            }
        }
    }

    private record ContourCandidate(MatOfPoint contour, Rect bounds, double area) {
    }

    public record PieceSizeEstimate(int width, int height) {
    }

    public static final class DetectionResult implements AutoCloseable {
        private final List<PieceCandidate> candidates;
        private final Mat foregroundMask;
        private final PieceSizeEstimate pieceSize;
        private final int discardedCandidates;

        private DetectionResult(
                List<PieceCandidate> candidates, Mat foregroundMask, PieceSizeEstimate pieceSize,
                int discardedCandidates) {
            this.candidates = List.copyOf(candidates);
            this.foregroundMask = foregroundMask;
            this.pieceSize = pieceSize;
            this.discardedCandidates = discardedCandidates;
        }

        public List<PieceCandidate> candidates() {
            return candidates;
        }

        Mat foregroundMask() {
            return foregroundMask;
        }

        public PieceSizeEstimate pieceSize() {
            return pieceSize;
        }

        public int discardedCandidates() {
            return discardedCandidates;
        }

        @Override
        public void close() {
            candidates.forEach(PieceCandidate::close);
            foregroundMask.release();
        }
    }
}
