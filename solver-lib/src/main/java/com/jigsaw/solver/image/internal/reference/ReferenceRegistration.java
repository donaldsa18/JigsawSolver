package com.jigsaw.solver.image.internal.reference;

import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.DMatch;
import org.opencv.core.KeyPoint;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDMatch;
import org.opencv.core.MatOfKeyPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.features2d.BFMatcher;
import org.opencv.features2d.ORB;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/** Feature-based alignment shared by annotation and slot matching. */
public final class ReferenceRegistration {
    private static final double FEATURE_RATIO_TEST = 0.75;
    private static final int MINIMUM_REGISTRATION_INLIERS = 8;
    private static final double MINIMUM_REGISTRATION_INLIER_RATIO = 0.35;

    private ReferenceRegistration() {
    }

    public static Registration registerReference(Mat board, Mat reference) {
        if (board.cols() == reference.cols() && board.rows() == reference.rows()
                && Core.norm(board, reference, Core.NORM_L1) == 0) {
            return new Registration(reference.clone(), true, "Reference and board dimensions match; using aligned pixels.");
        }

        double boardScale = Math.min(1, 1600.0 / Math.max(board.cols(), board.rows()));
        double referenceScale = Math.min(1, 1600.0 / Math.max(reference.cols(), reference.rows()));
        Mat boardSmall = new Mat();
        Mat referenceSmall = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        MatOfKeyPoint boardKeypoints = new MatOfKeyPoint();
        MatOfKeyPoint referenceKeypoints = new MatOfKeyPoint();
        Mat boardDescriptors = new Mat();
        Mat referenceDescriptors = new Mat();
        Mat emptyMask = new Mat();
        List<MatOfDMatch> pairs = new ArrayList<>();
        MatOfPoint2f boardPoints = new MatOfPoint2f();
        MatOfPoint2f referencePoints = new MatOfPoint2f();
        Mat inlierMask = new Mat();
        Mat homography = null;
        Mat inverse = new Mat();
        Mat alignedReference = new Mat();
        boolean transferredReference = false;
        ORB orb = ORB.create(5000);
        BFMatcher matcher = BFMatcher.create(Core.NORM_HAMMING, false);
        try {
            Imgproc.resize(board, boardSmall, new Size(
                    Math.max(1, Math.round(board.cols() * boardScale)),
                    Math.max(1, Math.round(board.rows() * boardScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(reference, referenceSmall, new Size(
                    Math.max(1, Math.round(reference.cols() * referenceScale)),
                    Math.max(1, Math.round(reference.rows() * referenceScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.cvtColor(boardSmall, boardGray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.cvtColor(referenceSmall, referenceGray, Imgproc.COLOR_BGR2GRAY);
            orb.detectAndCompute(boardGray, emptyMask, boardKeypoints, boardDescriptors);
            orb.detectAndCompute(referenceGray, emptyMask, referenceKeypoints, referenceDescriptors);
            if (boardDescriptors.empty() || referenceDescriptors.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Could not register the board to the reference image.");
            }

            matcher.knnMatch(boardDescriptors, referenceDescriptors, pairs, 2);
            KeyPoint[] boardPointsArray = boardKeypoints.toArray();
            KeyPoint[] referencePointsArray = referenceKeypoints.toArray();
            List<Point> source = new ArrayList<>();
            List<Point> target = new ArrayList<>();
            for (MatOfDMatch pair : pairs) {
                DMatch[] options = pair.toArray();
                if (options.length >= 2 && options[0].distance < FEATURE_RATIO_TEST * options[1].distance) {
                    Point boardPoint = boardPointsArray[options[0].queryIdx].pt;
                    Point referencePoint = referencePointsArray[options[0].trainIdx].pt;
                    source.add(new Point(boardPoint.x / boardScale, boardPoint.y / boardScale));
                    target.add(new Point(referencePoint.x / referenceScale, referencePoint.y / referenceScale));
                }
            }
            if (source.size() < MINIMUM_REGISTRATION_INLIERS) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Too few board/reference features for color alignment.");
            }
            boardPoints.fromList(source);
            referencePoints.fromList(target);
            homography = Calib3d.findHomography(
                    boardPoints, referencePoints, Calib3d.RANSAC, 4.0 / referenceScale, inlierMask);
            if (homography.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Board/reference color alignment was not found.");
            }
            int inliers = Core.countNonZero(inlierMask);
            double inlierRatio = (double) inliers / source.size();
            if (inliers < MINIMUM_REGISTRATION_INLIERS || inlierRatio < MINIMUM_REGISTRATION_INLIER_RATIO
                    || Core.invert(homography, inverse, Core.DECOMP_LU) == 0) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Board/reference color alignment was not reliable.");
            }
            Imgproc.warpPerspective(
                    reference, alignedReference, inverse, board.size(),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(0, 0, 0));
            transferredReference = true;
            return new Registration(alignedReference, true,
                    "Reference color aligned to the board using " + inliers + " image-feature inliers.");
        } finally {
            boardSmall.release();
            referenceSmall.release();
            boardGray.release();
            referenceGray.release();
            boardKeypoints.release();
            referenceKeypoints.release();
            boardDescriptors.release();
            referenceDescriptors.release();
            emptyMask.release();
            pairs.forEach(Mat::release);
            boardPoints.release();
            referencePoints.release();
            inlierMask.release();
            if (homography != null) {
                homography.release();
            }
            inverse.release();
            if (!transferredReference) {
                alignedReference.release();
            }
        }
    }

    private static Registration noColorRegistration(Mat alignedReference, String note) {
        return new Registration(alignedReference, false, note);
    }

    public record Registration(Mat alignedReference, boolean colorAvailable, String note) {
    }
}
