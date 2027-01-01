package com.jigsaw.solver.image.internal.annotation;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.internal.detection.BoardReferenceLoosePieceDetector;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper.RectifiedRegion;
import com.jigsaw.solver.image.internal.reference.ReferenceRegistration;

/** Adapts reference-based board detection to annotation inputs and photo coordinates. */
public final class BoardReferenceLoosePieceAdapter {
    private BoardReferenceLoosePieceAdapter() {
    }

    /**
     * The workspace and piece size must come from the same photo and board selection. The reference
     * quadrilateral selects artwork in the photo, not an already registered board image. Missing
     * reference or size and rejected registration return an unavailable result, not an empty
     * successful detection. Invalid inputs throw. Inputs remain owned by the caller.
     *
     * <p>Close the returned result to release its photo-space contours, including an empty result.
     * Registration may fail on low-texture artwork. Uncovered reference areas cannot be evaluated,
     * and contours overlapping them are discarded. The detector's other documented limitations apply.
     */
    public static Result detect(Mat photo, Point[] boardCorners, Point[] referenceCorners,
            RectifiedRegion workspace, PieceSizeEstimate workspaceSize) {
        if (photo == null || photo.empty() || photo.type() != CvType.CV_8UC3) {
            throw new IllegalArgumentException("Board detection requires an 8-bit BGR photo.");
        }
        validateCorners(boardCorners, photo, "Board");
        if (referenceCorners == null) {
            return Result.unavailable("Reference artwork selection is required.");
        }
        validateCorners(referenceCorners, photo, "Reference");
        if (workspace == null || workspaceSize == null) {
            return Result.unavailable("A rectified workspace and image-derived piece size are required.");
        }
        validateWorkspace(photo, boardCorners, workspace);
        if (workspaceSize.width() <= 0 || workspaceSize.height() <= 0) {
            throw new IllegalArgumentException("Piece dimensions must be positive.");
        }
        int boardWidth = PerspectiveCropper.rectifiedWidth(boardCorners);
        int boardHeight = PerspectiveCropper.rectifiedHeight(boardCorners);
        int referenceWidth = PerspectiveCropper.rectifiedWidth(referenceCorners);
        int referenceHeight = PerspectiveCropper.rectifiedHeight(referenceCorners);
        if (Math.min(Math.min(boardWidth, boardHeight), Math.min(referenceWidth, referenceHeight)) < 20
                || Math.max(Math.max(boardWidth, boardHeight),
                        Math.max(referenceWidth, referenceHeight)) > PerspectiveCropper.MAXIMUM_RECTIFIED_DIMENSION) {
            return Result.unavailable("Board or reference crop dimensions are outside the supported range.");
        }
        double widthAtBoard = workspaceSize.width() / workspace.scale();
        double heightAtBoard = workspaceSize.height() / workspace.scale();
        if (!Double.isFinite(widthAtBoard) || !Double.isFinite(heightAtBoard)
                || widthAtBoard > boardWidth || heightAtBoard > boardHeight) {
            return Result.unavailable("Image-derived piece size is unusable at board resolution.");
        }
        PieceSizeEstimate boardSize = new PieceSizeEstimate((int) Math.round(widthAtBoard),
                (int) Math.round(heightAtBoard));
        double detectorScale = Math.min(1.0, 1600.0 / Math.max(boardWidth, boardHeight));
        double detectorWidth = (double) boardSize.width() * Math.round(boardWidth * detectorScale) / boardWidth;
        double detectorHeight = (double) boardSize.height() * Math.round(boardHeight * detectorScale) / boardHeight;
        if (Math.min(detectorWidth, detectorHeight) < 12) {
            return Result.unavailable("Image-derived piece size is unusable at board resolution.");
        }

        Mat board = null;
        Mat reference = null;
        Mat aligned = null;
        Mat coverage = null;
        List<MatOfPoint> boardContours = null;
        List<MatOfPoint> photoContours = new ArrayList<>();
        boolean transferred = false;
        try {
            board = PerspectiveCropper.rectify(photo, boardCorners);
            reference = PerspectiveCropper.rectify(photo, referenceCorners);
            ReferenceRegistration.Registration registration = ReferenceRegistration.registerReference(board, reference);
            aligned = registration.alignedReference();
            if (!registration.colorAvailable()) {
                return Result.unavailable(registration.note());
            }
            coverage = registrationCoverage(reference, board, registration);
            if (Core.countNonZero(coverage) < board.total() / 2) {
                return Result.unavailable("Registered reference covers less than half of the board.");
            }
            boardContours = BoardReferenceLoosePieceDetector.detect(board, aligned, boardSize);
            CoordinateTransform boardToPhoto = PerspectiveCropper.photoToBoard(
                    boardCorners, photo.cols(), photo.rows(), board.cols(), board.rows()).inverse();
            int uncovered = 0;
            for (MatOfPoint contour : boardContours) {
                Mat localCoverage = coverage.submat(Imgproc.boundingRect(contour));
                try {
                    if (Core.countNonZero(localCoverage) != localCoverage.total()) {
                        uncovered++;
                        continue;
                    }
                } finally {
                    localCoverage.release();
                }
                Point[] points = contour.toArray();
                for (int i = 0; i < points.length; i++) {
                    var point = boardToPhoto.map(points[i].x, points[i].y);
                    points[i] = new Point(Math.max(0, Math.min(photo.cols() - 1, Math.round(point.x()))),
                            Math.max(0, Math.min(photo.rows() - 1, Math.round(point.y()))));
                }
                photoContours.add(new MatOfPoint(points));
            }
            Result result = new Result(true, registration.note()
                    + " Discarded " + uncovered + " contours crossing unavailable reference coverage.", photoContours);
            transferred = true;
            return result;
        } finally {
            if (!transferred) {
                photoContours.forEach(MatOfPoint::release);
            }
            if (boardContours != null) {
                boardContours.forEach(MatOfPoint::release);
            }
            if (coverage != null) {
                coverage.release();
            }
            if (aligned != null) {
                aligned.release();
            }
            if (reference != null) {
                reference.release();
            }
            if (board != null) {
                board.release();
            }
        }
    }

    private static Mat registrationCoverage(Mat reference, Mat board,
            ReferenceRegistration.Registration registration) {
        Object value = registration.metrics().get("referenceToBoardHomography");
        if (!(value instanceof List<?> coefficients) || coefficients.size() != 9) {
            throw new IllegalStateException("Successful reference registration did not return its homography.");
        }
        double[] matrix = new double[9];
        for (int i = 0; i < matrix.length; i++) {
            if (!(coefficients.get(i) instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                throw new IllegalStateException("Reference registration returned an invalid homography.");
            }
            matrix[i] = number.doubleValue();
        }
        Mat transform = new Mat(3, 3, CvType.CV_64FC1);
        Mat referenceCoverage = new Mat(reference.rows(), reference.cols(), CvType.CV_8UC1, new Scalar(255));
        Mat coverage = new Mat();
        boolean transferred = false;
        try {
            transform.put(0, 0, matrix);
            Imgproc.warpPerspective(referenceCoverage, coverage, transform, board.size(),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(0));
            Imgproc.threshold(coverage, coverage, 254, 255, Imgproc.THRESH_BINARY);
            transferred = true;
            return coverage;
        } finally {
            transform.release();
            referenceCoverage.release();
            if (!transferred) {
                coverage.release();
            }
        }
    }

    private static void validateWorkspace(Mat photo, Point[] board, RectifiedRegion workspace) {
        CoordinateTransform transform = workspace.photoToWorkspace();
        Point[] excluded = workspace.excludedPolygon();
        if (workspace.image().empty() || transform.sourceWidth() != photo.cols()
                || transform.sourceHeight() != photo.rows() || excluded.length != 4
                || !Double.isFinite(workspace.scale()) || workspace.scale() <= 0) {
            throw new IllegalArgumentException("Workspace does not match the photo.");
        }
        for (int i = 0; i < board.length; i++) {
            var mapped = transform.map(board[i].x, board[i].y);
            if (Math.hypot(mapped.x() - excluded[i].x, mapped.y() - excluded[i].y) > 0.01) {
                throw new IllegalArgumentException("Workspace does not match the selected board.");
            }
        }
    }

    private static void validateCorners(Point[] corners, Mat photo, String name) {
        if (corners == null || corners.length != 4) {
            throw new IllegalArgumentException(name + " selection requires four corners.");
        }
        for (Point point : corners) {
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y)
                    || point.x < 0 || point.x >= photo.cols() || point.y < 0 || point.y >= photo.rows()) {
                throw new IllegalArgumentException(name + " corners must lie within the photo.");
            }
        }
        double direction = 0;
        for (int i = 0; i < corners.length; i++) {
            Point a = corners[i];
            Point b = corners[(i + 1) % 4];
            Point c = corners[(i + 2) % 4];
            double cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x);
            if (Math.abs(cross) < 1e-6 || (direction != 0 && Math.signum(cross) != direction)) {
                throw new IllegalArgumentException(name + " corners must form an ordered convex quadrilateral.");
            }
            direction = Math.signum(cross);
        }
    }

    /** Owns its contours; close exactly as for other native detection results. */
    public static final class Result implements AutoCloseable {
        private final boolean available;
        private final String note;
        private final List<MatOfPoint> contours;

        private Result(boolean available, String note, List<MatOfPoint> contours) {
            this.available = available;
            this.note = note;
            this.contours = List.copyOf(contours);
        }

        private static Result unavailable(String note) {
            return new Result(false, note, List.of());
        }

        public boolean available() {
            return available;
        }

        public String note() {
            return note;
        }

        public List<MatOfPoint> contours() {
            return contours;
        }

        @Override
        public void close() {
            contours.forEach(MatOfPoint::release);
        }
    }
}
