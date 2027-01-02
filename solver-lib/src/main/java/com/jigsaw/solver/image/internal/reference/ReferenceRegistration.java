package com.jigsaw.solver.image.internal.reference;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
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
import org.opencv.features2d.Feature2D;
import org.opencv.features2d.ORB;
import org.opencv.features2d.SIFT;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.ImmutableJsonValues;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Feature-based alignment shared by annotation and slot matching. */
public final class ReferenceRegistration {
    private static final double FEATURE_RATIO_TEST = 0.75;
    private static final int MINIMUM_REGISTRATION_INLIERS = 8;
    private static final double MINIMUM_REGISTRATION_INLIER_RATIO = 0.35;

    private ReferenceRegistration() {
    }

    public static Registration registerReference(Mat board, Mat reference) {
        return registerReference(board, reference, null);
    }

    public static Registration registerReference(Mat board, Mat reference, Mat occlusionMask) {
        if (occlusionMask != null && (occlusionMask.empty() || occlusionMask.type() != CvType.CV_8UC1
                || occlusionMask.rows() != board.rows() || occlusionMask.cols() != board.cols())) {
            throw new IllegalArgumentException("Reference registration requires a board-sized 8-bit occlusion mask.");
        }
        if (board.cols() == reference.cols() && board.rows() == reference.rows()
                && Core.norm(board, reference, Core.NORM_L1) == 0) {
            List<Double> identity = List.of(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0);
            return new Registration(reference.clone(), true, "Reference and board pixels are identical.",
                    Map.of("method", "identical", "boardToReferenceHomography", identity,
                            "referenceToBoardHomography", identity, "coordinateUnits", "full-resolution pixels",
                            "boardWidth", board.cols(), "boardHeight", board.rows(),
                            "referenceWidth", reference.cols(), "referenceHeight", reference.rows()));
        }

        Registration primary = registerReference(board, reference, occlusionMask, false);
        if (primary.colorAvailable()) {
            return primary;
        }
        Registration fallback = null;
        boolean transferredPrimary = false;
        boolean transferredFallback = false;
        try {
            fallback = registerReference(board, reference, occlusionMask, true);
            Map<String, Object> metrics = new LinkedHashMap<>(
                    fallback.colorAvailable() ? fallback.metrics() : primary.metrics());
            metrics.put("orbAttempt", Map.of("note", primary.note(), "metrics", primary.metrics()));
            metrics.put("siftAttempt", Map.of("note", fallback.note(), "metrics", fallback.metrics()));
            if (fallback.colorAvailable()) {
                Registration result = new Registration(fallback.alignedReference(), true,
                        "ORB registration was rejected. SIFT fallback: " + fallback.note(), metrics);
                transferredFallback = true;
                return result;
            }
            Registration result = new Registration(primary.alignedReference(), false,
                    primary.note() + " SIFT fallback was also rejected: " + fallback.note(), metrics);
            transferredPrimary = true;
            return result;
        } finally {
            if (!transferredPrimary) {
                primary.alignedReference().release();
            }
            if (fallback != null && !transferredFallback) {
                fallback.alignedReference().release();
            }
        }
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals") // Shared emptyMask must be released only once.
    private static Registration registerReference(Mat board, Mat reference, Mat occlusionMask, boolean sift) {
        String method = sift ? "sift-mutual-homography" : "orb-homography";
        double boardScale = Math.min(1, 1600.0 / Math.max(board.cols(), board.rows()));
        double referenceScale = Math.min(1, 1600.0 / Math.max(reference.cols(), reference.rows()));
        Mat boardSmall = new Mat();
        Mat referenceSmall = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        Mat boardMaskSmall = new Mat();
        Mat boardFeatureMask = null;
        MatOfKeyPoint boardKeypoints = new MatOfKeyPoint();
        MatOfKeyPoint referenceKeypoints = new MatOfKeyPoint();
        Mat boardDescriptors = new Mat();
        Mat referenceDescriptors = new Mat();
        Mat emptyMask = new Mat();
        List<MatOfDMatch> pairs = new ArrayList<>();
        List<MatOfDMatch> reversePairs = new ArrayList<>();
        MatOfPoint2f boardPoints = new MatOfPoint2f();
        MatOfPoint2f referencePoints = new MatOfPoint2f();
        Mat inlierMask = new Mat();
        Mat homography = null;
        Mat inverse = new Mat();
        Mat alignedReference = new Mat();
        boolean transferredReference = false;
        Feature2D features = sift ? SIFT.create(5000) : ORB.create(5000);
        BFMatcher matcher = BFMatcher.create(sift ? Core.NORM_L2 : Core.NORM_HAMMING, false);
        try {
            Imgproc.resize(board, boardSmall, new Size(
                    Math.max(1, Math.round(board.cols() * boardScale)),
                    Math.max(1, Math.round(board.rows() * boardScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(reference, referenceSmall, new Size(
                    Math.max(1, Math.round(reference.cols() * referenceScale)),
                    Math.max(1, Math.round(reference.rows() * referenceScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.cvtColor(boardSmall, boardGray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.cvtColor(referenceSmall, referenceGray, Imgproc.COLOR_BGR2GRAY);
            if (occlusionMask == null) {
                boardFeatureMask = emptyMask;
            } else {
                Imgproc.resize(occlusionMask, boardMaskSmall, boardSmall.size(), 0, 0, Imgproc.INTER_NEAREST);
                boardFeatureMask = new Mat();
                Core.bitwise_not(boardMaskSmall, boardFeatureMask);
            }
            features.detectAndCompute(boardGray, boardFeatureMask, boardKeypoints, boardDescriptors);
            features.detectAndCompute(referenceGray, emptyMask, referenceKeypoints, referenceDescriptors);
            if (boardDescriptors.empty() || referenceDescriptors.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Could not register the board to the reference image.",
                        method);
            }

            matcher.knnMatch(boardDescriptors, referenceDescriptors, pairs, 2);
            int[] reverseMatches = new int[referenceDescriptors.rows()];
            Arrays.fill(reverseMatches, -1);
            if (sift) {
                matcher.knnMatch(referenceDescriptors, boardDescriptors, reversePairs, 1);
                for (MatOfDMatch pair : reversePairs) {
                    DMatch[] options = pair.toArray();
                    if (options.length > 0) {
                        reverseMatches[options[0].queryIdx] = options[0].trainIdx;
                    }
                }
            }
            KeyPoint[] boardPointsArray = boardKeypoints.toArray();
            KeyPoint[] referencePointsArray = referenceKeypoints.toArray();
            List<Point> source = new ArrayList<>();
            List<Point> target = new ArrayList<>();
            for (MatOfDMatch pair : pairs) {
                DMatch[] options = pair.toArray();
                if (options.length >= 2 && options[0].distance < FEATURE_RATIO_TEST * options[1].distance
                        && (!sift || reverseMatches[options[0].trainIdx] == options[0].queryIdx)) {
                    Point boardPoint = boardPointsArray[options[0].queryIdx].pt;
                    Point referencePoint = referencePointsArray[options[0].trainIdx].pt;
                    source.add(new Point(boardPoint.x / boardScale, boardPoint.y / boardScale));
                    target.add(new Point(referencePoint.x / referenceScale, referencePoint.y / referenceScale));
                }
            }
            if (source.size() < 12) {
                transferredReference = true;
                return new Registration(alignedReference, false,
                        "Board/reference alignment rejected: found " + source.size()
                                + " feature matches; at least 12 are required for fitting and validation.",
                        Map.of("method", method, "featureMatches", source.size()));
            }
            List<Point> validationSource = new ArrayList<>();
            List<Point> validationTarget = new ArrayList<>();
            for (int i = source.size() - 1; i >= 0; i--) {
                if (i % 4 == 0) {
                    validationSource.add(source.remove(i));
                    validationTarget.add(target.remove(i));
                }
            }
            boardPoints.fromList(source);
            referencePoints.fromList(target);
            homography = Calib3d.findHomography(
                    boardPoints, referencePoints, Calib3d.RANSAC, 4.0 / referenceScale, inlierMask);
            if (homography.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Board/reference color alignment was not found.", method);
            }
            int inliers = Core.countNonZero(inlierMask);
            double inlierRatio = (double) inliers / source.size();
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("method", method);
            metrics.put("limits", Map.of("minimumInliers", MINIMUM_REGISTRATION_INLIERS,
                    "minimumInlierRatio", MINIMUM_REGISTRATION_INLIER_RATIO,
                    "minimumInlierSpanFraction", 0.2, "maximumMedianReprojectionSamplePixels", 3,
                    "minimumHeldOutMatches", 3, "minimumHeldOutMatchFraction", 0.35,
                    "heldOutReprojectionToleranceSamplePixels", 4,
                    "minimumProjectedAreaRatio", 0.1, "maximumProjectedAreaRatio", 10));
            metrics.put("matches", source.size());
            metrics.put("inliers", inliers);
            metrics.put("inlierRatio", inlierRatio);
            if (inliers < MINIMUM_REGISTRATION_INLIERS || inlierRatio < MINIMUM_REGISTRATION_INLIER_RATIO
                    || Core.invert(homography, inverse, Core.DECOMP_LU) == 0) {
                transferredReference = true;
                return new Registration(alignedReference, false,
                        "Board/reference alignment has too few inliers or a singular homography.", metrics);
            }
            String geometryFailure = geometryFailure(source, target, inlierMask, homography,
                    board.size(), reference.size(), referenceScale, metrics);
            if (geometryFailure != null) {
                transferredReference = true;
                return new Registration(alignedReference, false, geometryFailure, metrics);
            }
            double[] h = new double[9];
            homography.get(0, 0, h);
            double[] inverseValues = new double[9];
            inverse.get(0, 0, inverseValues);
            metrics.put("boardToReferenceHomography", Arrays.stream(h).boxed().toList());
            metrics.put("referenceToBoardHomography", Arrays.stream(inverseValues).boxed().toList());
            metrics.put("coordinateUnits", "full-resolution pixels");
            metrics.put("boardWidth", board.cols());
            metrics.put("boardHeight", board.rows());
            metrics.put("referenceWidth", reference.cols());
            metrics.put("referenceHeight", reference.rows());
            int validated = 0;
            for (int i = 0; i < validationSource.size(); i++) {
                Point p = project(h, validationSource.get(i));
                Point expected = validationTarget.get(i);
                if (Math.hypot(p.x - expected.x, p.y - expected.y) * referenceScale <= 4) {
                    validated++;
                }
            }
            metrics.put("heldOutFeatures", validationSource.size());
            metrics.put("heldOutReprojectionMatches", validated);
            if (validated < 3 || validated < validationSource.size() * 0.35) {
                transferredReference = true;
                return new Registration(alignedReference, false,
                        "Board/reference alignment rejected: held-out feature reprojection did not validate.", metrics);
            }
            Imgproc.warpPerspective(
                    reference, alignedReference, inverse, board.size(),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(0, 0, 0));
            transferredReference = true;
            return new Registration(alignedReference, true,
                    "Reference aligned to the board using " + inliers + " spatially checked image-feature inliers.",
                    metrics);
        } finally {
            boardSmall.release();
            referenceSmall.release();
            boardGray.release();
            referenceGray.release();
            boardMaskSmall.release();
            if (boardFeatureMask != null && boardFeatureMask != emptyMask) {
                boardFeatureMask.release();
            }
            boardKeypoints.release();
            referenceKeypoints.release();
            boardDescriptors.release();
            referenceDescriptors.release();
            emptyMask.release();
            pairs.forEach(Mat::release);
            reversePairs.forEach(Mat::release);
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

    private static Registration noColorRegistration(Mat alignedReference, String note, String method) {
        return new Registration(alignedReference, false, note, Map.of("method", method));
    }

    static String geometryFailure(List<Point> source, List<Point> target, Mat mask, Mat homography,
            Size board, Size reference, double referenceScale, Map<String, Object> metrics) {
        byte[] inlier = new byte[source.size()];
        mask.get(0, 0, inlier);
        double[] h = new double[9];
        homography.get(0, 0, h);
        double minX = board.width;
        double minY = board.height;
        double maxX = 0;
        double maxY = 0;
        double[] errors = new double[Core.countNonZero(mask)];
        int count = 0;
        for (int i = 0; i < source.size(); i++) {
            if (inlier[i] == 0) {
                continue;
            }
            Point p = source.get(i);
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
            Point projected = project(h, p);
            errors[count++] = Math.hypot(projected.x - target.get(i).x, projected.y - target.get(i).y);
        }
        Arrays.sort(errors);
        double spanX = (maxX - minX) / board.width;
        double spanY = (maxY - minY) / board.height;
        double medianError = errors[errors.length / 2] * referenceScale;
        metrics.put("inlierSpanX", spanX);
        metrics.put("inlierSpanY", spanY);
        metrics.put("medianReprojectionErrorSamplePixels", medianError);
        if (spanX < 0.2 || spanY < 0.2 || !Double.isFinite(medianError) || medianError > 3) {
            return "Board/reference alignment rejected: feature coverage or reprojection error is inadequate.";
        }
        Point[] corners = {new Point(0, 0), new Point(board.width - 1, 0),
                new Point(board.width - 1, board.height - 1), new Point(0, board.height - 1)};
        Point[] mapped = new Point[4];
        double sign = 0;
        double area = 0;
        double denominatorSign = 0;
        for (int i = 0; i < 4; i++) {
            double denominator = h[6] * corners[i].x + h[7] * corners[i].y + h[8];
            if (!Double.isFinite(denominator) || Math.abs(denominator) < 1e-9
                    || (denominatorSign != 0 && denominator * denominatorSign <= 0)) {
                return "Board/reference alignment rejected: homography crosses infinity.";
            }
            denominatorSign = denominator;
            mapped[i] = project(h, corners[i]);
            if (!Double.isFinite(mapped[i].x) || !Double.isFinite(mapped[i].y)
                    || mapped[i].x < -2 * reference.width || mapped[i].x > 3 * reference.width
                    || mapped[i].y < -2 * reference.height || mapped[i].y > 3 * reference.height) {
                return "Board/reference alignment rejected: homography projects outside safe bounds.";
            }
        }
        for (int i = 0; i < 4; i++) {
            Point a = mapped[i];
            Point b = mapped[(i + 1) % 4];
            Point c = mapped[(i + 2) % 4];
            double cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x);
            if (cross <= 0 || (sign != 0 && cross * sign <= 0)) {
                return "Board/reference alignment rejected: homography folds or reverses the board.";
            }
            sign = cross;
            area += a.x * b.y - a.y * b.x;
        }
        double areaRatio = area / (2 * reference.area());
        metrics.put("projectedAreaRatio", areaRatio);
        if (areaRatio < 0.1 || areaRatio > 10) {
            return "Board/reference alignment rejected: homography scale is unsafe.";
        }
        return null;
    }

    private static Point project(double[] h, Point p) {
        double w = h[6] * p.x + h[7] * p.y + h[8];
        return new Point((h[0] * p.x + h[1] * p.y + h[2]) / w,
                (h[3] * p.x + h[4] * p.y + h[5]) / w);
    }

    public record Registration(Mat alignedReference, boolean colorAvailable, String note, Map<String, Object> metrics) {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The aligned native Mat is transferred to the result's caller, which owns and releases it.")
        public Registration {
            metrics = ImmutableJsonValues.copyMap(metrics);
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The aligned native Mat is transferred to the result's caller, which must release it.")
        public Mat alignedReference() {
            return alignedReference;
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The constructor recursively copies metric maps and lists into immutable values.")
        public Map<String, Object> metrics() {
            return metrics;
        }
    }
}
