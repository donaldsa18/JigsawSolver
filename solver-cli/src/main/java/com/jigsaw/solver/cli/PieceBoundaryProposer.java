package com.jigsaw.solver.cli;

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

import java.util.ArrayList;
import java.util.List;

final class PieceBoundaryProposer {
    List<Point> propose(Mat image, Mat foregroundMask, Point seed, int pieceWidth, int pieceHeight) {
        if (image.empty() || foregroundMask.empty()
                || image.cols() != foregroundMask.cols() || image.rows() != foregroundMask.rows()
                || pieceWidth <= 0 || pieceHeight <= 0
                || seed.x < 0 || seed.x >= image.cols() || seed.y < 0 || seed.y >= image.rows()) {
            return List.of();
        }

        Mat component = componentNear(foregroundMask, seed, Math.max(pieceWidth, pieceHeight) / 2);
        if (component != null) {
            try {
                List<Point> outline = outlineOf(component, pieceWidth, pieceHeight);
                if (!outline.isEmpty()) {
                    return outline;
                }
            } finally {
                component.release();
            }
        }

        Mat grabCutMask = grabCutMask(image, seed, pieceWidth, pieceHeight);
        try {
            Mat foreground = new Mat();
            Mat probableForeground = new Mat();
            Mat combined = new Mat();
            try {
                Core.compare(grabCutMask, new Scalar(Imgproc.GC_FGD), foreground, Core.CMP_EQ);
                Core.compare(grabCutMask, new Scalar(Imgproc.GC_PR_FGD), probableForeground, Core.CMP_EQ);
                Core.bitwise_or(foreground, probableForeground, combined);
                component = componentNear(combined, seed, Math.max(pieceWidth, pieceHeight) / 3);
                return component == null ? List.of() : outlineOf(component, pieceWidth, pieceHeight);
            } finally {
                foreground.release();
                probableForeground.release();
                combined.release();
            }
        } finally {
            grabCutMask.release();
            if (component != null) {
                component.release();
            }
        }
    }

    private static Mat componentNear(Mat mask, Point seed, int searchRadius) {
        Mat labels = new Mat();
        try {
            Imgproc.connectedComponents(mask, labels, 8, CvType.CV_32S);
            int label = (int) labels.get((int) Math.round(seed.y), (int) Math.round(seed.x))[0];
            if (label == 0) {
                label = nearestLabel(labels, seed, Math.max(1, searchRadius));
            }
            if (label == 0) {
                return null;
            }
            Mat component = new Mat();
            boolean succeeded = false;
            try {
                Core.compare(labels, new Scalar(label), component, Core.CMP_EQ);
                succeeded = true;
                return component;
            } finally {
                if (!succeeded) {
                    component.release();
                }
            }
        } finally {
            labels.release();
        }
    }

    static int nearestLabel(Mat labels, Point seed, int radius) {
        int centerX = (int) Math.round(seed.x);
        int centerY = (int) Math.round(seed.y);
        int left = Math.max(0, centerX - radius);
        int top = Math.max(0, centerY - radius);
        int right = Math.min(labels.cols() - 1, centerX + radius);
        int bottom = Math.min(labels.rows() - 1, centerY + radius);
        Mat region = labels.submat(new Rect(left, top, right - left + 1, bottom - top + 1));
        Mat positive = new Mat();
        MatOfPoint points = new MatOfPoint();
        try {
            Core.compare(region, new Scalar(0), positive, Core.CMP_GT);
            Core.findNonZero(positive, points);
            Point best = null;
            double bestDistance = Double.POSITIVE_INFINITY;
            for (Point point : points.toArray()) {
                double distance = Math.hypot(seed.x - (point.x + left), seed.y - (point.y + top));
                if (distance < bestDistance || (distance == bestDistance && best != null
                        && (point.y < best.y || (point.y == best.y && point.x < best.x)))) {
                    bestDistance = distance;
                    best = point;
                }
            }
            return best == null ? 0 : (int) labels.get((int) best.y + top, (int) best.x + left)[0];
        } finally {
            points.release();
            positive.release();
            region.release();
        }
    }

    private static Mat grabCutMask(Mat image, Point seed, int pieceWidth, int pieceHeight) {
        int roiWidth = Math.min(image.cols(), Math.max(32, pieceWidth * 3));
        int roiHeight = Math.min(image.rows(), Math.max(32, pieceHeight * 3));
        int left = Math.max(0, Math.min(image.cols() - roiWidth,
                (int) Math.round(seed.x - roiWidth / 2.0)));
        int top = Math.max(0, Math.min(image.rows() - roiHeight,
                (int) Math.round(seed.y - roiHeight / 2.0)));
        Rect roi = new Rect(left, top, roiWidth, roiHeight);
        Mat imageRegion = image.submat(roi);
        Mat mask = new Mat(roiHeight, roiWidth, CvType.CV_8UC1, new Scalar(Imgproc.GC_PR_BGD));
        Mat backgroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        Mat foregroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        boolean succeeded = false;
        try {
            Point localSeed = new Point(seed.x - left, seed.y - top);
            Imgproc.ellipse(mask, localSeed,
                    new Size(Math.max(4, pieceWidth * 0.48), Math.max(4, pieceHeight * 0.48)),
                    0, 0, 360, new Scalar(Imgproc.GC_PR_FGD), Imgproc.FILLED);
            Imgproc.circle(mask, localSeed,
                    Math.max(2, Math.min(pieceWidth, pieceHeight) / 8),
                    new Scalar(Imgproc.GC_FGD), Imgproc.FILLED);
            Imgproc.grabCut(imageRegion, mask, new Rect(), backgroundModel, foregroundModel,
                    3, Imgproc.GC_INIT_WITH_MASK);
            succeeded = true;
            return mask;
        } finally {
            imageRegion.release();
            backgroundModel.release();
            foregroundModel.release();
            if (!succeeded) {
                mask.release();
            }
        }
    }

    private static List<Point> outlineOf(Mat component, int pieceWidth, int pieceHeight) {
        Mat working = component.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        MatOfPoint2f contour2f = null;
        MatOfPoint2f simplified = null;
        try {
            Imgproc.findContours(working, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            MatOfPoint contour = contours.stream()
                    .max(java.util.Comparator.comparingDouble(value -> Math.abs(Imgproc.contourArea(value))))
                    .orElse(null);
            if (contour == null || Math.abs(Imgproc.contourArea(contour))
                    < Math.max(40, pieceWidth * (double) pieceHeight * 0.15)) {
                return List.of();
            }
            Rect bounds = Imgproc.boundingRect(contour);
            int maximumDimension = (int) Math.ceil(Math.max(pieceWidth, pieceHeight) * 2.2);
            if (bounds.width < Math.min(pieceWidth, pieceHeight) * 0.25
                    || bounds.height < Math.min(pieceWidth, pieceHeight) * 0.25
                    || bounds.width > maximumDimension || bounds.height > maximumDimension
                    || Math.abs(Imgproc.contourArea(contour)) > pieceWidth * (double) pieceHeight * 3.5) {
                return List.of();
            }

            contour2f = new MatOfPoint2f(contour.toArray());
            simplified = new MatOfPoint2f();
            double perimeter = Imgproc.arcLength(contour2f, true);
            Imgproc.approxPolyDP(contour2f, simplified, Math.max(1, perimeter * 0.008), true);
            return List.of(simplified.toArray());
        } finally {
            working.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
            if (contour2f != null) {
                contour2f.release();
            }
            if (simplified != null) {
                simplified.release();
            }
        }
    }
}
