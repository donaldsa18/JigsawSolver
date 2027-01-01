package com.jigsaw.solver.image.internal.annotation;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;

import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.internal.detection.BoardShadowPieceDetector;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper.RectifiedRegion;

/**
 * Adapts the experimental board shadow detector to annotation coordinates. All input objects are borrowed.
 * The piece size must be the image-derived estimate in rectified-workspace pixels.
 */
public final class BoardShadowAnnotationAdapter {
    public enum OutputSpace {
        PHOTO, WORKSPACE
    }

    public enum Status {
        READY, SIZE_UNAVAILABLE
    }

    /**
     * The result owns its native contours until closed or transferred with {@link #takeContours()}.
     * A READY result with no contours is different from SIZE_UNAVAILABLE.
     */
    public static final class Result implements AutoCloseable {
        private final Status status;
        private List<MatOfPoint> contours;
        private boolean closed;

        private Result(Status status, List<MatOfPoint> contours) {
            this.status = status;
            this.contours = List.copyOf(contours);
        }

        public Status status() {
            return status;
        }

        /** Borrowed contours; valid only until the result is closed or ownership is transferred. */
        public List<MatOfPoint> contours() {
            ensureOpen();
            return contours;
        }

        /** Transfers ownership; the caller must release every returned contour. */
        public List<MatOfPoint> takeContours() {
            ensureOpen();
            List<MatOfPoint> transferred = contours;
            contours = List.of();
            return transferred;
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("Board shadow result is closed.");
            }
        }

        @Override
        public void close() {
            if (!closed) {
                contours.forEach(MatOfPoint::release);
                contours = List.of();
                closed = true;
            }
        }
    }

    /**
     * Detects in the rectified board crop and returns polygons in the requested annotation space. A null size
     * returns SIZE_UNAVAILABLE, rather than silently treating detection as an empty success. No reference is
     * passed to the detector because an annotation reference region is not necessarily board-aligned.
     *
     * @throws IllegalArgumentException if the inputs or coordinate mappings are invalid
     * @throws IllegalStateException if the detector's resource budget is exceeded
     */
    public Result detect(Mat photo, Point[] boardCorners, RectifiedRegion workspace,
            PieceSizeEstimate size, OutputSpace outputSpace) {
        validate(photo, boardCorners, workspace, outputSpace);
        if (size == null) {
            return new Result(Status.SIZE_UNAVAILABLE, List.of());
        }
        if (size.width() <= 0 || size.height() <= 0) {
            throw new IllegalArgumentException("Piece size must be positive in workspace pixels.");
        }
        int width = PerspectiveCropper.rectifiedWidth(boardCorners);
        int height = PerspectiveCropper.rectifiedHeight(boardCorners);
        CoordinateTransform boardToPhoto = PerspectiveCropper.photoToBoard(
                boardCorners, photo.cols(), photo.rows(), width, height).inverse();
        CoordinateTransform outputMapping = outputSpace == OutputSpace.PHOTO
                ? boardToPhoto
                : boardToPhoto.then(workspace.photoToWorkspace());
        Mat board = PerspectiveCropper.rectify(photo, boardCorners);
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            List<BoardShadowPieceDetector.Candidate> candidates = new BoardShadowPieceDetector().detect(board, null,
                    size.width() / workspace.scale(), size.height() / workspace.scale());
            for (BoardShadowPieceDetector.Candidate candidate : candidates) {
                Point[] points = new Point[candidate.polygon().size()];
                for (int i = 0; i < points.length; i++) {
                    BoardShadowPieceDetector.Vertex vertex = candidate.polygon().get(i);
                    var mapped = outputMapping.map(vertex.x(), vertex.y());
                    points[i] = new Point(Math.round(mapped.x()), Math.round(mapped.y()));
                }
                contours.add(new MatOfPoint(points));
            }
            return new Result(Status.READY, contours);
        } catch (RuntimeException | Error exception) {
            contours.forEach(MatOfPoint::release);
            throw exception;
        } finally {
            board.release();
        }
    }

    private static void validate(Mat photo, Point[] corners, RectifiedRegion workspace, OutputSpace outputSpace) {
        if (photo == null || photo.empty() || photo.type() != CvType.CV_8UC3) {
            throw new IllegalArgumentException("Photo must be a nonempty 8-bit BGR image.");
        }
        if (workspace == null || workspace.image().empty() || outputSpace == null
                || corners == null || corners.length != 4) {
            throw new IllegalArgumentException("Workspace, output space and four board corners are required.");
        }
        CoordinateTransform photoToWorkspace = workspace.photoToWorkspace();
        if (photoToWorkspace.sourceWidth() != photo.cols() || photoToWorkspace.sourceHeight() != photo.rows()
                || workspace.image().cols() != photoToWorkspace.targetWidth()
                || workspace.image().rows() != photoToWorkspace.targetHeight()
                || !Double.isFinite(workspace.scale()) || workspace.scale() <= 0) {
            throw new IllegalArgumentException("Workspace does not match the photo.");
        }
        Point[] excluded = workspace.excludedPolygon();
        if (excluded == null || excluded.length != 4) {
            throw new IllegalArgumentException("Workspace has no matching board polygon.");
        }
        for (int i = 0; i < corners.length; i++) {
            Point point = corners[i];
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y)
                    || point.x < 0 || point.y < 0 || point.x >= photo.cols() || point.y >= photo.rows()) {
                throw new IllegalArgumentException("Board corners must be finite photo pixels.");
            }
            var mapped = photoToWorkspace.map(point.x, point.y);
            if (Math.hypot(mapped.x() - excluded[i].x, mapped.y() - excluded[i].y) > 0.1) {
                throw new IllegalArgumentException("Board corners do not match the rectified workspace.");
            }
        }
    }
}
