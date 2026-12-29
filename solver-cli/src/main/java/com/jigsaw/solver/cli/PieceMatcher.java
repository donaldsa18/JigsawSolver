package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.PieceMatch;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.core.SuggestionRanker;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.DMatch;
import org.opencv.core.KeyPoint;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDMatch;
import org.opencv.core.MatOfKeyPoint;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.opencv.features2d.BFMatcher;
import org.opencv.features2d.ORB;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class PieceMatcher {
    private static final float RATIO_TEST = 0.75f;
    private static final int MINIMUM_INLIERS = 8;
    private static final double MINIMUM_INLIER_RATIO = 0.6;
    private static final double MINIMUM_CONFIDENCE = 0.65;
    private final SuggestionRanker ranker = new SuggestionRanker();

    List<PieceMatch> match(Mat photo, Mat reference, List<PieceCandidate> pieces) {
        return match(photo, reference, pieces, Map.of());
    }

    List<PieceMatch> match(
            Mat photo, Mat reference, List<PieceCandidate> pieces, Map<String, Mat> canonicalPieces) {
        Mat grayReference = new Mat();
        Mat referenceMask = new Mat();
        MatOfKeyPoint referenceKeypoints = new MatOfKeyPoint();
        Mat referenceDescriptors = new Mat();
        ORB orb = ORB.create(6000);
        BFMatcher matcher = BFMatcher.create(Core.NORM_HAMMING, false);
        try {
            Imgproc.cvtColor(reference, grayReference, Imgproc.COLOR_BGR2GRAY);
            orb.detectAndCompute(grayReference, referenceMask, referenceKeypoints, referenceDescriptors);
            if (referenceDescriptors.empty()) {
                return List.of();
            }

            List<PieceMatch> matches = new ArrayList<>();
            for (PieceCandidate candidate : pieces) {
                PieceMatch match = matchPiece(candidate, reference, referenceDescriptors, referenceKeypoints,
                        matcher, orb, photo, canonicalPieces.get(candidate.piece().id()));
                if (match != null) {
                    matches.add(match);
                }
            }
            return ranker.rank(matches);
        } finally {
            grayReference.release();
            referenceMask.release();
            referenceKeypoints.release();
            referenceDescriptors.release();
        }
    }

    private static PieceMatch matchPiece(
            PieceCandidate candidate,
            Mat reference,
            Mat referenceDescriptors,
            MatOfKeyPoint referenceKeypoints,
            BFMatcher matcher,
            ORB orb,
            Mat photo,
            Mat canonicalPiece) {
        org.opencv.core.Rect bounds = candidate.pixelBounds();
        Mat pieceImage = new Mat();
        Mat pieceMask = canonicalPiece == null
                ? Mat.zeros(bounds.height, bounds.width, org.opencv.core.CvType.CV_8UC1)
                : new Mat();
        MatOfPoint shiftedContour = new MatOfPoint();
        MatOfKeyPoint pieceKeypoints = new MatOfKeyPoint();
        Mat pieceDescriptors = new Mat();
        List<MatOfDMatch> knnMatches = new ArrayList<>();
        try {
            if (canonicalPiece == null) {
                Point[] shifted = candidate.contour().toArray();
                for (Point point : shifted) {
                    point.x -= bounds.x;
                    point.y -= bounds.y;
                }
                shiftedContour.fromArray(shifted);
                Imgproc.drawContours(pieceMask, List.of(shiftedContour), 0, new Scalar(255), Imgproc.FILLED);
                Mat photoRegion = photo.submat(bounds);
                try {
                    photoRegion.copyTo(pieceImage);
                } finally {
                    photoRegion.release();
                }
            } else {
                Imgproc.cvtColor(canonicalPiece, pieceImage, Imgproc.COLOR_BGRA2BGR);
                Core.extractChannel(canonicalPiece, pieceMask, 3);
            }
            Mat grayPiece = new Mat();
            try {
                Imgproc.cvtColor(pieceImage, grayPiece, Imgproc.COLOR_BGR2GRAY);
                orb.detectAndCompute(grayPiece, pieceMask, pieceKeypoints, pieceDescriptors);
            } finally {
                grayPiece.release();
            }
            if (pieceDescriptors.empty()) {
                return null;
            }

            matcher.knnMatch(pieceDescriptors, referenceDescriptors, knnMatches, 2);
            KeyPoint[] piecePoints = pieceKeypoints.toArray();
            KeyPoint[] referencePoints = referenceKeypoints.toArray();
            List<Point> sourceMatches = new ArrayList<>();
            List<Point> referenceMatches = new ArrayList<>();
            List<Double> distances = new ArrayList<>();
            for (MatOfDMatch pair : knnMatches) {
                DMatch[] options = pair.toArray();
                if (options.length < 2 || options[0].distance >= RATIO_TEST * options[1].distance) {
                    continue;
                }
                DMatch best = options[0];
                sourceMatches.add(new Point(piecePoints[best.queryIdx].pt.x, piecePoints[best.queryIdx].pt.y));
                referenceMatches.add(new Point(referencePoints[best.trainIdx].pt.x, referencePoints[best.trainIdx].pt.y));
                distances.add((double) best.distance);
            }
            if (sourceMatches.size() < 4) {
                return null;
            }

            MatOfPoint2f sourcePoints = new MatOfPoint2f();
            MatOfPoint2f targetPoints = new MatOfPoint2f();
            sourcePoints.fromList(sourceMatches);
            targetPoints.fromList(referenceMatches);
            Mat inlierMask = new Mat();
            Mat homography = null;
            try {
                homography = Calib3d.findHomography(sourcePoints, targetPoints, Calib3d.RANSAC, 4.0, inlierMask);
                if (homography.empty()) {
                    return null;
                }

                int inlierCount = Core.countNonZero(inlierMask);
                double inlierRatio = (double) inlierCount / sourceMatches.size();
                if (inlierCount < MINIMUM_INLIERS || inlierRatio < MINIMUM_INLIER_RATIO) {
                    return null;
                }
                MatOfPoint2f pieceCenter = new MatOfPoint2f(
                        new Point(pieceImage.cols() / 2.0, pieceImage.rows() / 2.0));
                MatOfPoint2f targetCenter = new MatOfPoint2f();
                try {
                    Core.perspectiveTransform(pieceCenter, targetCenter, homography);
                    Point target = targetCenter.toArray()[0];
                    double targetX = target.x / reference.cols();
                    double targetY = target.y / reference.rows();
                    if (!Double.isFinite(targetX) || !Double.isFinite(targetY)
                            || targetX < 0 || targetX > 1 || targetY < 0 || targetY > 1) {
                        return null;
                    }

                    double supportScore = Math.min(1, inlierCount / 12.0);
                    double meanDistance = distances.stream().mapToDouble(Double::doubleValue).average().orElse(64);
                    double descriptorScore = Math.max(0, 1 - meanDistance / 96);
                    double confidence = Math.min(1, 0.45 * inlierRatio + 0.4 * supportScore
                            + 0.1 * descriptorScore + 0.05 * candidate.piece().shapeConfidence());
                    if (confidence < MINIMUM_CONFIDENCE) {
                        return null;
                    }
                    return new PieceMatch(candidate.piece(), targetX, targetY, confidence, inlierCount);
                } finally {
                    pieceCenter.release();
                    targetCenter.release();
                }
            } finally {
                sourcePoints.release();
                targetPoints.release();
                inlierMask.release();
                if (homography != null) {
                    homography.release();
                }
            }
        } finally {
            pieceImage.release();
            pieceMask.release();
            shiftedContour.release();
            pieceKeypoints.release();
            pieceDescriptors.release();
            knnMatches.forEach(Mat::release);
        }
    }

}
