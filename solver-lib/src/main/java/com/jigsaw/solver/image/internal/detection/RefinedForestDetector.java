package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvException;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.ml.RTrees;

import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

/** Opt-in packaged forest and selective photo-space boundary refinement. */
public final class RefinedForestDetector {
    private static final int MAX_PIXELS = 1_000_000;
    private static final int FEATURES = 6;
    private static final int MAX_CANDIDATES = 1500;

    private RefinedForestDetector() {
    }

    /** Inference cannot return a complete result because too many eligible components were found. */
    public static final class CandidateLimitExceededException extends IOException {
        private static final long serialVersionUID = 1L;

        private CandidateLimitExceededException() {
            super("Forest detection exceeded the limit of " + MAX_CANDIDATES + " eligible candidates.");
        }
    }

    /**
     * Detects outlines in original-photo coordinates, without choosing regions or applying a fallback.
     * The image must be an 8-bit BGR image. Optional polygons denote the included area, board exclusion,
     * and reference exclusion; {@code null} means the whole image for inclusion or no exclusion.
     * Neither the image nor polygons are modified. The caller owns and must release every returned contour.
     * Model loading or native inference failures are reported as {@link IOException}. More than 1,500
     * eligible candidates cause a {@link CandidateLimitExceededException}, rather than a partial result.
     */
    public static List<MatOfPoint> detectRefined(Mat photo, Point[] region, Point[] board, Point[] reference)
            throws IOException {
        return detect(photo, region, board, reference, true);
    }

    /**
     * Runs the same packaged forest without boundary refinement. Ownership, coordinates and exclusions
     * are identical to {@link #detectRefined(Mat, Point[], Point[], Point[])}.
     */
    public static List<MatOfPoint> detectUnrefined(Mat photo, Point[] region, Point[] board, Point[] reference)
            throws IOException {
        return detect(photo, region, board, reference, false);
    }

    private static List<MatOfPoint> detect(Mat photo, Point[] region, Point[] board, Point[] reference, boolean refine)
            throws IOException {
        if (photo == null || photo.empty() || photo.type() != CvType.CV_8UC3) {
            throw new IllegalArgumentException("Expected a non-empty 8-bit BGR photo.");
        }
        validatePolygon(region);
        validatePolygon(board);
        validatePolygon(reference);
        try {
            OpenCvImages.loadRuntime();
        } catch (IllegalStateException | UnsatisfiedLinkError exception) {
            throw new IOException("Unable to initialize OpenCV for refined forest detection.", exception);
        }
        RTrees trees = PackagedForestModel.load();
        try {
            return infer(photo, region, board, reference, trees, refine);
        } finally {
            trees.clear();
        }
    }

    static List<MatOfPoint> infer(Mat photo, Point[] region, Point[] board, Point[] reference, RTrees trees,
            boolean refine) throws IOException {
        try {
            return detectWithModel(photo, region, board, reference, trees, refine);
        } catch (CvException exception) {
            throw new IOException("Refined forest inference failed.", exception);
        }
    }

    private static List<MatOfPoint> detectWithModel(Mat photo, Point[] region, Point[] board, Point[] reference,
            RTrees trees, boolean refine) throws CandidateLimitExceededException {
        Mat image = scaled(photo);
        Mat mask = Mat.zeros(image.size(), CvType.CV_8UC1);
        Mat allowed = new Mat(image.size(), CvType.CV_8UC1, new Scalar(region == null ? 255 : 0));
        Mat data = new Mat();
        Mat predictions = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        List<MatOfPoint> result = new ArrayList<>();
        try {
            classify(image, trees, mask, data, predictions);
            if (region != null) {
                fill(allowed, region, photo, 255);
            }
            if (board != null) {
                fill(allowed, board, photo, 0);
            }
            if (reference != null) {
                fill(allowed, reference, photo, 0);
            }
            Core.bitwise_and(mask, allowed, mask);
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, kernel);
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel);
            Core.bitwise_and(mask, allowed, mask);
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            appendCandidates(contours, photo, image, result);
            if (refine) {
                ForestBoundaryRefiner.refine(photo, result, region, board, reference);
            }
            return List.copyOf(result);
        } catch (CandidateLimitExceededException | RuntimeException | Error exception) {
            result.forEach(MatOfPoint::release);
            throw exception;
        } finally {
            image.release();
            mask.release();
            allowed.release();
            data.release();
            predictions.release();
            kernel.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    static void appendCandidates(List<MatOfPoint> contours, Mat photo, Mat image, List<MatOfPoint> result)
            throws CandidateLimitExceededException {
        for (MatOfPoint contour : contours) {
            Rect bounds = Imgproc.boundingRect(contour);
            double area = Imgproc.contourArea(contour);
            double aspect = (double) bounds.width / Math.max(1, bounds.height);
            if (bounds.width < 8 || bounds.height < 8 || aspect < 0.35 || aspect > 2.85
                    || area < 40 || area > image.total() * 0.02) {
                continue;
            }
            if (result.size() >= MAX_CANDIDATES) {
                throw new CandidateLimitExceededException();
            }
            Point[] points = contour.toArray();
            for (Point point : points) {
                point.x = Math.min(photo.cols() - 1, Math.round(point.x * photo.cols() / image.cols()));
                point.y = Math.min(photo.rows() - 1, Math.round(point.y * photo.rows() / image.rows()));
            }
            result.add(new MatOfPoint(points));
        }
    }

    private static void classify(Mat image, RTrees trees, Mat mask, Mat data, Mat predictions) {
        byte[] featureBytes = features(image);
        byte[] output = new byte[(int) image.total()];
        final int batch = 8192;
        for (int start = 0; start < output.length; start += batch) {
            int count = Math.min(batch, output.length - start);
            float[] rows = new float[count * FEATURES];
            for (int i = 0; i < rows.length; i++) {
                rows[i] = featureBytes[start * FEATURES + i] & 255;
            }
            data.create(count, FEATURES, CvType.CV_32F);
            data.put(0, 0, rows);
            trees.predict(data, predictions, 0);
            float[] predicted = new float[count];
            predictions.get(0, 0, predicted);
            for (int i = 0; i < count; i++) {
                output[start + i] = predicted[i] == 1 ? (byte) 255 : 0;
            }
        }
        mask.put(0, 0, output);
    }

    static Mat scaled(Mat photo) {
        double scale = Math.min(1, Math.sqrt(MAX_PIXELS / (double) photo.total()));
        Mat image = new Mat();
        Imgproc.resize(photo, image, new Size(Math.max(1, Math.floor(photo.cols() * scale)),
                Math.max(1, Math.floor(photo.rows() * scale))), 0, 0, Imgproc.INTER_AREA);
        return image;
    }

    static byte[] features(Mat image) {
        Mat mean = new Mat();
        try {
            Imgproc.GaussianBlur(image, mean, new Size(5, 5), 0);
            byte[] colors = new byte[(int) image.total() * 3];
            byte[] averages = new byte[colors.length];
            image.get(0, 0, colors);
            mean.get(0, 0, averages);
            byte[] rows = new byte[(int) image.total() * FEATURES];
            for (int i = 0; i < image.total(); i++) {
                System.arraycopy(colors, i * 3, rows, i * FEATURES, 3);
                System.arraycopy(averages, i * 3, rows, i * FEATURES + 3, 3);
            }
            return rows;
        } finally {
            mean.release();
        }
    }

    private static void fill(Mat mask, Point[] points, Mat original, int value) {
        Point[] scaled = new Point[points.length];
        for (int i = 0; i < points.length; i++) {
            scaled[i] = new Point(points[i].x * mask.cols() / original.cols(),
                    points[i].y * mask.rows() / original.rows());
        }
        MatOfPoint polygon = new MatOfPoint(scaled);
        try {
            Imgproc.fillPoly(mask, List.of(polygon), new Scalar(value));
        } finally {
            polygon.release();
        }
    }

    private static void validatePolygon(Point[] polygon) {
        if (polygon == null) {
            return;
        }
        if (polygon.length < 3) {
            throw new IllegalArgumentException("A detection polygon needs at least three points.");
        }
        for (Point point : polygon) {
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y)) {
                throw new IllegalArgumentException("A detection polygon contains invalid coordinates.");
            }
        }
    }
}
