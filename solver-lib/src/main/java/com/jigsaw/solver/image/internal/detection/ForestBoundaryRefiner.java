package com.jigsaw.solver.image.internal.detection;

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

/** Conservative, image-only local refinement of existing forest candidates. */
final class ForestBoundaryRefiner {
    private static final int MAX_ROI_SIDE = 512;
    private static final int MAX_ROI_PIXELS = 262_144;
    private static final Scalar ON = new Scalar(255);
    private static final Scalar OFF = new Scalar(0);

    private ForestBoundaryRefiner() {
    }

    static void refine(Mat photo, List<MatOfPoint> candidates,
            Point[] region, Point[] board, Point[] reference) {
        for (int i = 0; i < candidates.size(); i++) {
            MatOfPoint replacement = refineOne(photo, candidates, i, region, board, reference);
            if (replacement != null) {
                candidates.set(i, replacement).release();
            }
        }
    }

    /** Returns a new contour only when the image-only safety and edge checks accept it. */
    static MatOfPoint refineOne(Mat photo, List<MatOfPoint> candidates, int index,
            Point[] region, Point[] board, Point[] reference) {
        MatOfPoint original = candidates.get(index);
        Rect bounds = Imgproc.boundingRect(original);
        int shortSide = Math.min(bounds.width, bounds.height);
        if (shortSide < 12) {
            return null;
        }
        int band = Math.max(2, Math.min(20, (int) Math.round(shortSide * 0.18)));
        int margin = band + 4;
        int x = Math.max(0, bounds.x - margin);
        int y = Math.max(0, bounds.y - margin);
        int right = Math.min(photo.cols(), bounds.x + bounds.width + margin);
        int bottom = Math.min(photo.rows(), bounds.y + bounds.height + margin);
        Rect roi = new Rect(x, y, right - x, bottom - y);
        if (roi.width > MAX_ROI_SIDE || roi.height > MAX_ROI_SIDE
                || (long) roi.width * roi.height > MAX_ROI_PIXELS) {
            return null;
        }
        List<Mat> mats = new ArrayList<>();
        List<MatOfPoint> found = new ArrayList<>();
        MatOfPoint localOriginal = shifted(original.toArray(), roi);
        try {
            Mat image = track(mats, photo.submat(roi));
            Mat initial = track(mats, Mat.zeros(roi.size(), CvType.CV_8UC1));
            Imgproc.fillPoly(initial, List.of(localOriginal), ON);
            Mat allowed = track(mats, new Mat(roi.size(), CvType.CV_8UC1, region == null ? ON : OFF));
            if (region != null) {
                fill(allowed, region, roi, ON);
            }
            if (board != null) {
                fill(allowed, board, roi, OFF);
            }
            if (reference != null) {
                fill(allowed, reference, roi, OFF);
            }
            Mat others = track(mats, Mat.zeros(roi.size(), CvType.CV_8UC1));
            for (int other = 0; other < candidates.size(); other++) {
                if (other != index && overlaps(roi, Imgproc.boundingRect(candidates.get(other)))) {
                    MatOfPoint local = shifted(candidates.get(other).toArray(), roi);
                    try {
                        Imgproc.fillPoly(others, List.of(local), ON);
                    } finally {
                        local.release();
                    }
                }
            }
            Mat neighborKernel = track(mats, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3)));
            Imgproc.dilate(others, others, neighborKernel);
            allowed.setTo(OFF, others).release();
            Mat blocked = track(mats, new Mat());
            Core.bitwise_not(allowed, blocked);
            Mat invalid = track(mats, new Mat());
            Core.bitwise_and(initial, blocked, invalid);
            if (Core.countNonZero(invalid) != 0) {
                return null;
            }
            Mat bandKernel = track(mats, Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(2 * band + 1, 2 * band + 1)));
            Mat expanded = track(mats, new Mat());
            Imgproc.dilate(initial, expanded, bandKernel);
            int coreRadius = Math.max(1, Math.min(8, shortSide / 10));
            Mat coreKernel = track(mats, Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(2 * coreRadius + 1, 2 * coreRadius + 1)));
            Mat core = track(mats, new Mat());
            Imgproc.erode(initial, core, coreKernel);
            if (Core.countNonZero(core) < 10 || Core.countNonZero(expanded) >= roi.area() - 10) {
                return null;
            }
            Mat labels = track(mats, new Mat(roi.size(), CvType.CV_8UC1, new Scalar(Imgproc.GC_BGD)));
            labels.setTo(new Scalar(Imgproc.GC_PR_BGD), expanded).release();
            labels.setTo(new Scalar(Imgproc.GC_PR_FGD), initial).release();
            labels.setTo(new Scalar(Imgproc.GC_FGD), core).release();
            labels.setTo(new Scalar(Imgproc.GC_BGD), blocked).release();
            Mat bgModel = track(mats, new Mat());
            Mat fgModel = track(mats, new Mat());
            Core.setRNGSeed(712367);
            Imgproc.grabCut(image, labels, new Rect(), bgModel, fgModel, 3, Imgproc.GC_INIT_WITH_MASK);
            Mat candidate = track(mats, new Mat());
            Mat probable = track(mats, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_FGD), candidate, Core.CMP_EQ);
            Core.compare(labels, new Scalar(Imgproc.GC_PR_FGD), probable, Core.CMP_EQ);
            Core.bitwise_or(candidate, probable, candidate);
            Core.bitwise_and(candidate, allowed, candidate);
            Mat hierarchy = track(mats, new Mat());
            Imgproc.findContours(candidate, found, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            Mat bestMask = track(mats, Mat.zeros(roi.size(), CvType.CV_8UC1));
            Mat scratch = track(mats, Mat.zeros(roi.size(), CvType.CV_8UC1));
            Mat intersection = track(mats, new Mat());
            int bestOverlap = 0;
            for (MatOfPoint contour : found) {
                scratch.setTo(OFF).release();
                Imgproc.fillPoly(scratch, List.of(contour), ON);
                Core.bitwise_and(scratch, initial, intersection);
                int overlap = Core.countNonZero(intersection);
                if (overlap > bestOverlap) {
                    bestOverlap = overlap;
                    scratch.copyTo(bestMask);
                }
            }
            if (bestOverlap == 0) {
                return null;
            }
            Core.bitwise_and(bestMask, blocked, invalid);
            if (Core.countNonZero(invalid) != 0 || !safeShape(initial, bestMask, bestOverlap)) {
                return null;
            }
            Mat gray = track(mats, new Mat());
            Mat blur = track(mats, new Mat());
            Mat gx = track(mats, new Mat());
            Mat gy = track(mats, new Mat());
            Mat gradient = track(mats, new Mat());
            Imgproc.cvtColor(image, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.GaussianBlur(gray, blur, new Size(3, 3), 0);
            Imgproc.Sobel(blur, gx, CvType.CV_32F, 1, 0);
            Imgproc.Sobel(blur, gy, CvType.CV_32F, 0, 1);
            Core.magnitude(gx, gy, gradient);
            double oldEdge = edgeScore(gradient, initial);
            double newEdge = edgeScore(gradient, bestMask);
            if (!Double.isFinite(oldEdge) || !Double.isFinite(newEdge)
                    || newEdge < 8 || newEdge < oldEdge * 1.05 + 1) {
                return null;
            }
            List<MatOfPoint> accepted = new ArrayList<>();
            try {
                Imgproc.findContours(bestMask, accepted, hierarchy,
                        Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                if (accepted.size() != 1) {
                    return null;
                }
                Point[] points = accepted.get(0).toArray();
                for (Point point : points) {
                    point.x += roi.x;
                    point.y += roi.y;
                }
                return new MatOfPoint(points);
            } finally {
                accepted.forEach(MatOfPoint::release);
            }
        } finally {
            localOriginal.release();
            found.forEach(MatOfPoint::release);
            mats.forEach(Mat::release);
        }
    }

    private static boolean safeShape(Mat initial, Mat candidate, int overlap) {
        int oldArea = Core.countNonZero(initial);
        int newArea = Core.countNonZero(candidate);
        return oldArea > 0 && newArea >= 0.85 * oldArea && newArea <= 1.35 * oldArea
                && overlap >= 0.90 * oldArea && overlap >= 0.72 * (oldArea + newArea - overlap);
    }

    private static double edgeScore(Mat gradient, Mat mask) {
        Mat eroded = new Mat();
        Mat boundary = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
        try {
            Imgproc.erode(mask, eroded, kernel);
            Core.subtract(mask, eroded, boundary);
            return Core.mean(gradient, boundary).val[0];
        } finally {
            eroded.release();
            boundary.release();
            kernel.release();
        }
    }

    private static void fill(Mat mask, Point[] points, Rect roi, Scalar value) {
        MatOfPoint contour = shifted(points, roi);
        try {
            Imgproc.fillPoly(mask, List.of(contour), value);
        } finally {
            contour.release();
        }
    }

    private static MatOfPoint shifted(Point[] points, Rect roi) {
        Point[] result = new Point[points.length];
        for (int i = 0; i < points.length; i++) {
            result[i] = new Point(points[i].x - roi.x, points[i].y - roi.y);
        }
        return new MatOfPoint(result);
    }

    private static boolean overlaps(Rect a, Rect b) {
        return a.x < b.x + b.width && b.x < a.x + a.width
                && a.y < b.y + b.height && b.y < a.y + a.height;
    }

    private static Mat track(List<Mat> mats, Mat mat) {
        mats.add(mat);
        return mat;
    }
}
