package com.jigsaw.solver.image.internal.board;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

/** Marks which pixels of a rectified region come from the photo rather than warp border fill. */
final class PhotoCoverage {
    private static final int MAXIMUM_MASK_DIMENSION = 2000;

    private PhotoCoverage() {
    }

    static Mat mask(Mat source, Point[] corners, Size size) {
        double scale = Math.min(1, (double) MAXIMUM_MASK_DIMENSION / Math.max(source.cols(), source.rows()));
        Point[] scaled = new Point[corners.length];
        for (int i = 0; i < corners.length; i++) {
            scaled[i] = new Point(corners[i].x * scale, corners[i].y * scale);
        }
        Mat photo = new Mat(Math.max(1, (int) Math.round(source.rows() * scale)),
                Math.max(1, (int) Math.round(source.cols() * scale)), CvType.CV_8UC1, new Scalar(255));
        Mat coverage = null;
        // Resizing and interpolation blend border fill into neighbouring pixels.
        Mat kernel = Mat.ones(5, 5, CvType.CV_8UC1);
        try {
            coverage = PerspectiveCropper.rectify(photo, scaled, size);
            Imgproc.threshold(coverage, coverage, 254, 255, Imgproc.THRESH_BINARY);
            Imgproc.erode(coverage, coverage, kernel);
            Mat result = coverage;
            coverage = null;
            return result;
        } finally {
            photo.release();
            kernel.release();
            if (coverage != null) {
                coverage.release();
            }
        }
    }
}
