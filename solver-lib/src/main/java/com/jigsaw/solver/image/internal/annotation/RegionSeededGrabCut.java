package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** Experimental region-wide segmentation; returned contours belong to the caller. */
final class RegionSeededGrabCut {
    private static final double MAX_PIXELS = 1_000_000;
    private static final int MAX_CONTOURS = 1500;

    private RegionSeededGrabCut() {
    }

    static List<MatOfPoint> slice(Mat photo, Point[] region, Point[] board, Point[] reference)
            throws IOException {
        MatOfPoint regionPoints = new MatOfPoint(region);
        Rect bounds;
        try {
            Rect raw = Imgproc.boundingRect(regionPoints);
            int x = Math.max(0, raw.x);
            int y = Math.max(0, raw.y);
            int right = Math.min(photo.cols(), raw.x + raw.width);
            int bottom = Math.min(photo.rows(), raw.y + raw.height);
            bounds = new Rect(x, y, Math.max(0, right - x), Math.max(0, bottom - y));
        } finally {
            regionPoints.release();
        }
        if (bounds.width < 10 || bounds.height < 10 || photo.type() != CvType.CV_8UC3) {
            throw new IOException("Region GrabCut requires a nonempty color region.");
        }
        double scale = Math.min(1, Math.sqrt(MAX_PIXELS / ((double) bounds.width * bounds.height)));
        int width = Math.max(1, (int) Math.floor(bounds.width * scale));
        int height = Math.max(1, (int) Math.floor(bounds.height * scale));
        double sx = (double) width / bounds.width;
        double sy = (double) height / bounds.height;
        Mat crop = photo.submat(bounds);
        Mat image = new Mat();
        Mat regionMask = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat allowed = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat lab = new Mat();
        Mat eroded = new Mat();
        Mat seedArea = new Mat();
        Mat boundary = new Mat();
        Mat foregroundSeeds = new Mat();
        Mat backgroundSeeds = new Mat();
        Mat labels = new Mat(height, width, CvType.CV_8UC1);
        Mat foreground = new Mat();
        Mat hierarchy = new Mat();
        Mat backgroundModel = new Mat();
        Mat foregroundModel = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        List<MatOfPoint> contours = new ArrayList<>();
        List<MatOfPoint> result = new ArrayList<>();
        try {
            Imgproc.resize(crop, image, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
            fill(regionMask, region, bounds, sx, sy, 255);
            regionMask.copyTo(allowed);
            fill(allowed, board, bounds, sx, sy, 0);
            if (reference != null) {
                fill(allowed, reference, bounds, sx, sy, 0);
            }
            int allowedCount = Core.countNonZero(allowed);
            if (allowedCount < 400) {
                throw new UnsuitableException("Region GrabCut has too little area outside board and reference.");
            }
            Imgproc.erode(regionMask, eroded, kernel, new Point(-1, -1), 2,
                    Core.BORDER_CONSTANT, new Scalar(0));
            Core.subtract(regionMask, eroded, boundary);
            // Hole boundaries may contain board and box pixels, not table.
            Core.bitwise_and(boundary, allowed, boundary);
            Imgproc.erode(allowed, eroded, kernel, new Point(-1, -1), 2, Core.BORDER_CONSTANT, new Scalar(0));
            Imgproc.erode(allowed, seedArea, kernel, new Point(-1, -1), 5, Core.BORDER_CONSTANT, new Scalar(0));
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            byte[] pixels = new byte[width * height * 3];
            byte[] usable = new byte[width * height];
            byte[] permitted = new byte[usable.length];
            byte[] samples = new byte[usable.length];
            byte[] fg = new byte[usable.length];
            byte[] bg = new byte[usable.length];
            lab.get(0, 0, pixels);
            seedArea.get(0, 0, usable);
            allowed.get(0, 0, permitted);
            boundary.get(0, 0, samples);
            Background background = background(pixels, samples);
            for (int i = 0; i < usable.length; i++) {
                if (permitted[i] == 0) {
                    continue;
                }
                double distanceSquared = distanceSquared(pixels, i, background.center());
                if (distanceSquared >= background.foregroundRadius() * background.foregroundRadius()) {
                    fg[i] = (byte) 255;
                } else if (usable[i] != 0
                        && distanceSquared <= background.backgroundRadius() * background.backgroundRadius()) {
                    bg[i] = (byte) 255;
                }
            }
            foregroundSeeds.create(height, width, CvType.CV_8UC1);
            backgroundSeeds.create(height, width, CvType.CV_8UC1);
            foregroundSeeds.put(0, 0, fg);
            backgroundSeeds.put(0, 0, bg);
            removeBoundaryComponents(foregroundSeeds, usable, fg);
            Imgproc.erode(foregroundSeeds, foregroundSeeds, kernel);
            Imgproc.erode(backgroundSeeds, backgroundSeeds, kernel);
            int fgCount = Core.countNonZero(foregroundSeeds);
            int bgCount = Core.countNonZero(backgroundSeeds);
            if (fgCount < 64 || fgCount > allowedCount / 2 || bgCount < Math.max(64, allowedCount / 10)) {
                throw new UnsuitableException("Region GrabCut has inadequate foreground/background seeds (foreground="
                        + fgCount + ", background=" + bgCount + ", allowed=" + allowedCount + ").");
            }
            labels.setTo(new Scalar(Imgproc.GC_BGD)).release();
            labels.setTo(new Scalar(Imgproc.GC_PR_BGD), allowed).release();
            labels.setTo(new Scalar(Imgproc.GC_FGD), foregroundSeeds).release();
            labels.setTo(new Scalar(Imgproc.GC_BGD), backgroundSeeds).release();
            Imgproc.grabCut(image, labels, new Rect(), backgroundModel, foregroundModel, 3,
                    Imgproc.GC_INIT_WITH_MASK);
            Core.compare(labels, new Scalar(Imgproc.GC_FGD), foreground, Core.CMP_EQ);
            Mat probable = new Mat();
            try {
                Core.compare(labels, new Scalar(Imgproc.GC_PR_FGD), probable, Core.CMP_EQ);
                Core.bitwise_or(foreground, probable, foreground);
            } finally {
                probable.release();
            }
            Core.bitwise_and(foreground, eroded, foreground);
            Imgproc.findContours(foreground, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            if (contours.size() > MAX_CONTOURS) {
                throw new UnsuitableException("Region GrabCut exceeded the contour limit.");
            }
            Mat filled = Mat.zeros(height, width, CvType.CV_8UC1);
            Mat forbidden = new Mat();
            try {
                Core.bitwise_not(allowed, forbidden);
                for (MatOfPoint contour : contours) {
                    if (Math.abs(Imgproc.contourArea(contour)) < 25) {
                        continue;
                    }
                    filled.setTo(new Scalar(0)).release();
                    Imgproc.drawContours(filled, List.of(contour), -1, new Scalar(255), Imgproc.FILLED);
                    Core.bitwise_and(filled, forbidden, filled);
                    if (Core.countNonZero(filled) != 0) {
                        continue;
                    }
                    Point[] points = contour.toArray();
                    for (Point point : points) {
                        point.x = point.x / sx + bounds.x;
                        point.y = point.y / sy + bounds.y;
                    }
                    result.add(new MatOfPoint(points));
                }
            } finally {
                filled.release();
                forbidden.release();
            }
            if (result.isEmpty()) {
                throw new UnsuitableException("Region GrabCut produced no usable contours.");
            }
            return result;
        } catch (IOException | RuntimeException | Error failure) {
            result.forEach(MatOfPoint::release);
            throw failure;
        } finally {
            contours.forEach(MatOfPoint::release);
            crop.release();
            image.release();
            regionMask.release();
            allowed.release();
            lab.release();
            eroded.release();
            seedArea.release();
            boundary.release();
            foregroundSeeds.release();
            backgroundSeeds.release();
            labels.release();
            foreground.release();
            hierarchy.release();
            backgroundModel.release();
            foregroundModel.release();
            kernel.release();
        }
    }

    private static Background background(byte[] pixels, byte[] boundary) throws IOException {
        int[] bins = new int[16 * 16 * 16];
        int count = 0;
        for (int i = 0; i < boundary.length; i++) {
            if (boundary[i] != 0) {
                bins[((pixels[3 * i] & 255) >> 4) * 256
                        + ((pixels[3 * i + 1] & 255) >> 4) * 16 + ((pixels[3 * i + 2] & 255) >> 4)]++;
                count++;
            }
        }
        int mode = 0;
        for (int i = 1; i < bins.length; i++) {
            if (bins[i] > bins[mode]) {
                mode = i;
            }
        }
        double[] center = {((mode >> 8) << 4) + 8, (((mode >> 4) & 15) << 4) + 8, ((mode & 15) << 4) + 8};
        double[] sum = new double[3];
        int inliers = 0;
        for (int i = 0; i < boundary.length; i++) {
            if (boundary[i] != 0 && distanceSquared(pixels, i, center) <= 24 * 24) {
                for (int c = 0; c < 3; c++) {
                    sum[c] += pixels[3 * i + c] & 255;
                }
                inliers++;
            }
        }
        if (count < 40 || inliers < 40 || inliers < 0.65 * count) {
            throw new UnsuitableException("Region GrabCut background boundary has no reliable dominant color.");
        }
        for (int c = 0; c < 3; c++) {
            sum[c] /= inliers;
        }
        int[] distances = new int[26];
        int accepted = 0;
        for (int i = 0; i < boundary.length; i++) {
            if (boundary[i] != 0 && distanceSquared(pixels, i, center) <= 24 * 24) {
                int distance = Math.min(25, (int) Math.ceil(Math.sqrt(distanceSquared(pixels, i, sum))));
                distances[distance]++;
                accepted++;
            }
        }
        int percentile = distances.length - 1;
        int cumulative = 0;
        for (int i = 0; i < distances.length; i++) {
            cumulative += distances[i];
            if (cumulative >= 0.9 * accepted) {
                percentile = i;
                break;
            }
        }
        double backgroundRadius = Math.max(12, percentile);
        return new Background(sum, backgroundRadius, Math.max(36, 2 * backgroundRadius));
    }

    private static double distanceSquared(byte[] pixels, int index, double[] center) {
        double result = 0;
        for (int c = 0; c < 3; c++) {
            double delta = (pixels[3 * index + c] & 255) - center[c];
            result += delta * delta;
        }
        return result;
    }

    private static void removeBoundaryComponents(Mat foreground, byte[] interior, byte[] pixels) {
        Mat components = new Mat();
        try {
            int count = Imgproc.connectedComponents(foreground, components, 8, CvType.CV_32S);
            int[] ids = new int[interior.length];
            boolean[] touching = new boolean[count];
            components.get(0, 0, ids);
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] != 0 && interior[i] == 0) {
                    touching[ids[i]] = true;
                }
            }
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] != 0 && touching[ids[i]]) {
                    pixels[i] = 0;
                }
            }
            foreground.put(0, 0, pixels);
        } finally {
            components.release();
        }
    }

    static final class UnsuitableException extends IOException {
        private static final long serialVersionUID = 1L;

        UnsuitableException(String message) {
            super(message);
        }
    }

    private static final class Background {
        private final double[] center;
        private final double backgroundRadius;
        private final double foregroundRadius;

        Background(double[] center, double backgroundRadius, double foregroundRadius) {
            this.center = center;
            this.backgroundRadius = backgroundRadius;
            this.foregroundRadius = foregroundRadius;
        }

        double[] center() {
            return center;
        }

        double backgroundRadius() {
            return backgroundRadius;
        }

        double foregroundRadius() {
            return foregroundRadius;
        }
    }

    private static void fill(Mat mask, Point[] points, Rect origin, double sx, double sy, int value) {
        Point[] mapped = new Point[points.length];
        for (int i = 0; i < points.length; i++) {
            mapped[i] = new Point((points[i].x - origin.x) * sx, (points[i].y - origin.y) * sy);
        }
        MatOfPoint polygon = new MatOfPoint(mapped);
        try {
            Imgproc.fillPoly(mask, List.of(polygon), new Scalar(value));
        } finally {
            polygon.release();
        }
    }
}
