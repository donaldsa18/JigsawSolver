package com.jigsaw.solver.image.internal.annotation;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Experimental region-wide segmentation; returned contours belong to the caller. */
final class RegionSeededGrabCut {
    private static final double MAX_PIXELS = 1_000_000;
    private static final int MAX_CONTOURS = 1500;

    private RegionSeededGrabCut() { }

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
        Mat allowed = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat lab = new Mat();
        Mat eroded = new Mat();
        Mat boundary = new Mat();
        Mat foregroundSeeds = new Mat();
        Mat backgroundSeeds = new Mat();
        Mat labels = new Mat(height, width, CvType.CV_8UC1);
        Mat foreground = new Mat();
        Mat hierarchy = new Mat();
        Mat backgroundModel = new Mat();
        Mat foregroundModel = new Mat();
        MatOfDouble mean = new MatOfDouble();
        MatOfDouble deviation = new MatOfDouble();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        List<MatOfPoint> contours = new ArrayList<>();
        List<MatOfPoint> result = new ArrayList<>();
        try {
            Imgproc.resize(crop, image, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
            fill(allowed, region, bounds, sx, sy, 255);
            fill(allowed, board, bounds, sx, sy, 0);
            if (reference != null) {
                fill(allowed, reference, bounds, sx, sy, 0);
            }
            int allowedCount = Core.countNonZero(allowed);
            if (allowedCount < 400) {
                throw new IOException("Region GrabCut has too little area outside board and reference.");
            }
            Imgproc.erode(allowed, eroded, kernel, new Point(-1, -1), 2, Core.BORDER_CONSTANT, new Scalar(0));
            Core.subtract(allowed, eroded, boundary);
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            Core.meanStdDev(lab, mean, deviation, boundary);
            double[] avg = mean.toArray();
            double[] std = deviation.toArray();
            if (Core.countNonZero(boundary) < 40
                    || Math.max(std[0], Math.max(std[1], std[2])) > 14) {
                throw new IOException("Region GrabCut background boundary is not sufficiently uniform.");
            }
            byte[] pixels = new byte[width * height * 3];
            byte[] usable = new byte[width * height];
            byte[] fg = new byte[usable.length];
            byte[] bg = new byte[usable.length];
            lab.get(0, 0, pixels);
            allowed.get(0, 0, usable);
            for (int i = 0; i < usable.length; i++) {
                if (usable[i] == 0) {
                    continue;
                }
                double distanceSquared = 0;
                for (int c = 0; c < 3; c++) {
                    double delta = (pixels[3 * i + c] & 255) - avg[c];
                    distanceSquared += delta * delta;
                }
                if (distanceSquared >= 36 * 36) {
                    fg[i] = (byte) 255;
                } else if (distanceSquared <= 12 * 12) {
                    bg[i] = (byte) 255;
                }
            }
            foregroundSeeds.create(height, width, CvType.CV_8UC1);
            backgroundSeeds.create(height, width, CvType.CV_8UC1);
            foregroundSeeds.put(0, 0, fg);
            backgroundSeeds.put(0, 0, bg);
            Imgproc.erode(foregroundSeeds, foregroundSeeds, kernel);
            Imgproc.erode(backgroundSeeds, backgroundSeeds, kernel);
            int fgCount = Core.countNonZero(foregroundSeeds);
            int bgCount = Core.countNonZero(backgroundSeeds);
            if (fgCount < 64 || fgCount > allowedCount / 2 || bgCount < Math.max(64, allowedCount / 10)) {
                throw new IOException("Region GrabCut has inadequate foreground/background seeds (foreground="
                        + fgCount + ", background=" + bgCount + ", allowed=" + allowedCount + ").");
            }
            labels.setTo(new Scalar(Imgproc.GC_BGD));
            labels.setTo(new Scalar(Imgproc.GC_PR_BGD), allowed);
            labels.setTo(new Scalar(Imgproc.GC_FGD), foregroundSeeds);
            labels.setTo(new Scalar(Imgproc.GC_BGD), backgroundSeeds);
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
                throw new IOException("Region GrabCut exceeded the contour limit.");
            }
            Mat filled = Mat.zeros(height, width, CvType.CV_8UC1);
            Mat forbidden = new Mat();
            try {
                Core.bitwise_not(allowed, forbidden);
                for (MatOfPoint contour : contours) {
                    if (Math.abs(Imgproc.contourArea(contour)) < 25) {
                        continue;
                    }
                    filled.setTo(new Scalar(0));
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
                throw new IOException("Region GrabCut produced no usable contours.");
            }
            return result;
        } catch (IOException | RuntimeException | Error failure) {
            result.forEach(MatOfPoint::release);
            throw failure;
        } finally {
            contours.forEach(MatOfPoint::release);
            crop.release();
            image.release();
            allowed.release();
            lab.release();
            eroded.release();
            boundary.release();
            foregroundSeeds.release();
            backgroundSeeds.release();
            labels.release();
            foreground.release();
            hierarchy.release();
            backgroundModel.release();
            foregroundModel.release();
            mean.release();
            deviation.release();
            kernel.release();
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
