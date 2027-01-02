package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

public final class PieceImageExporter {
    private static final int MASK_SCALE = 3;
    private static final long MAX_CUTOUT_PIXELS = 2_000_000;
    private static final int MAX_CUTOUT_SIDE = 32_766;

    private PieceImageExporter() {
    }

    public static Metadata write(Mat workspace, PieceCandidate candidate, String id, Path outputDirectory)
            throws IOException {
        Rect bounds = candidate.pixelBounds();
        if (bounds.x < 0 || bounds.y < 0 || bounds.width <= 0 || bounds.height <= 0
                || bounds.x + bounds.width > workspace.cols()
                || bounds.y + bounds.height > workspace.rows()) {
            throw new IOException("Detected piece has invalid bounds: " + id);
        }
        validateCutoutSize(candidate.contour(), bounds, id);

        Mat alpha = smoothMask(candidate.contour(), bounds);
        Mat piece = new Mat();
        Rotation rotation = null;
        Mat canonical = null;
        Mat crop = workspace.submat(bounds);
        try {
            mergeChannels(crop, alpha, piece);

            double angle = canonicalRotation(candidate.contour());
            rotation = expandedRotation(piece.cols(), piece.rows(), angle);
            canonical = rotatePremultiplied(piece, rotation);

            String filename = id + ".png";
            Path file = outputDirectory.resolve(filename);
            OpenCvImages.writeImage(file, canonical);
            Mat canonicalToLocal = new Mat();
            try {
                Imgproc.invertAffineTransform(rotation.transform(), canonicalToLocal);
                double a = canonicalToLocal.get(0, 0)[0];
                double b = canonicalToLocal.get(0, 1)[0];
                double c = canonicalToLocal.get(0, 2)[0] + bounds.x;
                double d = canonicalToLocal.get(1, 0)[0];
                double e = canonicalToLocal.get(1, 1)[0];
                double f = canonicalToLocal.get(1, 2)[0] + bounds.y;
                CoordinateTransform canonicalToSource = CoordinateTransform.affine(
                        "canonical-cutout", "input-image", canonical.cols(), canonical.rows(),
                        workspace.cols(), workspace.rows(), a, b, c, d, e, f);
                return new Metadata("pieces/" + filename, angle, canonicalToSource);
            } finally {
                canonicalToLocal.release();
            }
        } finally {
            alpha.release();
            piece.release();
            crop.release();
            if (rotation != null) {
                rotation.transform().release();
            }
            if (canonical != null) {
                canonical.release();
            }
        }
    }

    /** Checks native and canonical output sizes before allocating the cutout or its intermediate images. */
    public static void validateCutoutSize(MatOfPoint contour, Rect bounds, String id) throws IOException {
        checkCutoutDimensions(bounds.width, bounds.height, id, "source");
        Rotation rotation = expandedRotation(bounds.width, bounds.height, canonicalRotation(contour));
        try {
            checkCutoutDimensions(rotation.width(), rotation.height(), id, "rotated");
        } finally {
            rotation.transform().release();
        }
    }

    private static void checkCutoutDimensions(int width, int height, String id, String stage) throws IOException {
        if (width <= 0 || height <= 0 || width > MAX_CUTOUT_SIDE || height > MAX_CUTOUT_SIDE
                || (long) width * height > MAX_CUTOUT_PIXELS) {
            throw new OversizedCutoutException("Detected piece " + id + " has an oversized " + stage + " cutout ("
                    + width + "x" + height + "); review the outline or use a smaller loose-piece region. "
                    + "Cutout limit: " + MAX_CUTOUT_PIXELS + " pixels and " + MAX_CUTOUT_SIDE + " pixels per side.");
        }
    }

    /** A candidate rejected by the cutout work limit, before anything was allocated or written for it. */
    public static final class OversizedCutoutException extends IOException {
        private static final long serialVersionUID = 1L;

        private OversizedCutoutException(String message) {
            super(message);
        }
    }

    static void mergeChannels(Mat crop, Mat alpha, Mat piece) {
        List<Mat> channels = new ArrayList<>(3);
        Core.split(crop, channels);
        channels.add(alpha);
        try {
            Core.merge(channels, piece);
        } finally {
            channels.subList(0, 3).forEach(Mat::release);
        }
    }

    public static Mat tracePiecesMask(Mat workspace, List<PieceCandidate> candidates) throws IOException {
        for (PieceCandidate candidate : candidates) {
            Rect bounds = candidate.pixelBounds();
            checkCutoutDimensions(bounds.width, bounds.height, candidate.piece().id(), "workspace mask");
        }
        Mat traced = Mat.zeros(workspace.rows(), workspace.cols(), CvType.CV_8UC1);
        try {
            for (PieceCandidate candidate : candidates) {
                Rect bounds = candidate.pixelBounds();
                Mat alpha = smoothMask(candidate.contour(), bounds);
                Mat region = traced.submat(bounds);
                try {
                    Core.max(region, alpha, region);
                } finally {
                    region.release();
                    alpha.release();
                }
            }
            return traced;
        } catch (RuntimeException | Error exception) {
            traced.release();
            throw exception;
        }
    }

    private static Mat smoothMask(MatOfPoint contour, Rect bounds) {
        MatOfPoint2f source = new MatOfPoint2f(contour.toArray());
        MatOfPoint2f simplified = new MatOfPoint2f();
        Mat highResolution = Mat.zeros(
                bounds.height * MASK_SCALE, bounds.width * MASK_SCALE, CvType.CV_8UC1);
        MatOfPoint highResolutionContour = new MatOfPoint();
        Mat alpha = new Mat();
        try {
            double perimeter = Imgproc.arcLength(source, true);
            Imgproc.approxPolyDP(source, simplified, Math.max(0.5, Math.min(1, perimeter * 0.004)), true);
            Point[] points = simplified.toArray();
            if (points.length < 3) {
                points = contour.toArray();
            }
            Point[] local = new Point[points.length];
            // Resize samples pixel centers, not the top-left corner of each supersampled block.
            double centerOffset = (MASK_SCALE - 1) / 2.0;
            for (int index = 0; index < points.length; index++) {
                local[index] = new Point(
                        (points[index].x - bounds.x) * MASK_SCALE + centerOffset,
                        (points[index].y - bounds.y) * MASK_SCALE + centerOffset);
            }
            highResolutionContour.fromArray(local);
            Imgproc.fillPoly(highResolution, List.of(highResolutionContour), new Scalar(255));
            Imgproc.resize(
                    highResolution, alpha, new Size(bounds.width, bounds.height), 0, 0, Imgproc.INTER_AREA);
            return alpha;
        } catch (RuntimeException | Error exception) {
            alpha.release();
            throw exception;
        } finally {
            source.release();
            simplified.release();
            highResolution.release();
            highResolutionContour.release();
        }
    }

    static double canonicalRotation(MatOfPoint contour) {
        org.opencv.imgproc.Moments moments = Imgproc.moments(contour);
        return -Math.toDegrees(0.5 * Math.atan2(
                2 * moments.get_mu11(), moments.get_mu20() - moments.get_mu02()));
    }

    private static Mat rotatePremultiplied(Mat rgba, Rotation rotation) {
        Mat normalized = new Mat();
        Mat premultiplied = new Mat();
        Mat rotated = new Mat();
        Mat safeAlpha = new Mat();
        Mat unpremultiplied = new Mat();
        Mat output = new Mat();
        List<Mat> sourceChannels = new ArrayList<>();
        List<Mat> outputChannels = new ArrayList<>();
        try {
            rgba.convertTo(normalized, CvType.CV_32FC4, 1.0 / 255);
            Core.split(normalized, sourceChannels);
            for (int index = 0; index < 3; index++) {
                Mat channel = new Mat();
                Core.multiply(sourceChannels.get(index), sourceChannels.get(3), channel);
                sourceChannels.get(index).release();
                sourceChannels.set(index, channel);
            }
            Core.merge(sourceChannels, premultiplied);
            Imgproc.warpAffine(
                    premultiplied,
                    rotated,
                    rotation.transform(),
                    new Size(rotation.width(), rotation.height()),
                    Imgproc.INTER_LINEAR,
                    Core.BORDER_CONSTANT,
                    new Scalar(0, 0, 0, 0));
            Core.split(rotated, outputChannels);
            Core.max(outputChannels.get(3), new Scalar(1e-6), safeAlpha);
            for (int index = 0; index < 3; index++) {
                Mat color = new Mat();
                Core.divide(
                        outputChannels.get(index), safeAlpha, color, 1, CvType.CV_32FC1);
                outputChannels.get(index).release();
                outputChannels.set(index, color);
            }
            Core.merge(outputChannels, unpremultiplied);
            unpremultiplied.convertTo(output, CvType.CV_8UC4, 255);
            return output;
        } catch (RuntimeException | Error exception) {
            output.release();
            throw exception;
        } finally {
            normalized.release();
            premultiplied.release();
            rotated.release();
            safeAlpha.release();
            unpremultiplied.release();
            sourceChannels.forEach(Mat::release);
            outputChannels.forEach(Mat::release);
        }
    }

    private static Rotation expandedRotation(int width, int height, double angleDegrees) {
        Point center = new Point(width / 2.0, height / 2.0);
        Mat transform = Imgproc.getRotationMatrix2D(center, angleDegrees, 1);
        try {
            double cosine = Math.abs(transform.get(0, 0)[0]);
            double sine = Math.abs(transform.get(0, 1)[0]);
            int expandedWidth = (int) Math.ceil(height * sine + width * cosine);
            int expandedHeight = (int) Math.ceil(height * cosine + width * sine);
            transform.put(0, 2, transform.get(0, 2)[0] + expandedWidth / 2.0 - center.x);
            transform.put(1, 2, transform.get(1, 2)[0] + expandedHeight / 2.0 - center.y);
            return new Rotation(transform, expandedWidth, expandedHeight);
        } catch (RuntimeException | Error exception) {
            transform.release();
            throw exception;
        }
    }

    public record Metadata(
            String imageFile, double canonicalRotationDegrees, CoordinateTransform canonicalToSource) {
        public Metadata(String imageFile, double canonicalRotationDegrees) {
            this(imageFile, canonicalRotationDegrees, null);
        }

        public Metadata withCanonicalToWorkspace(CoordinateTransform transform) {
            return new Metadata(imageFile, canonicalRotationDegrees, transform);
        }
    }

    private record Rotation(Mat transform, int width, int height) {
    }
}
