package com.jigsaw.solver.image.internal.geometry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata;
import com.jigsaw.solver.image.internal.model.AnnotationData.PieceCandidateAnnotation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

public final class PerspectiveCropper {
    public static final int MAXIMUM_RECTIFIED_DIMENSION = 3200;
    private static final int REGION_PADDING = 2;

    private PerspectiveCropper() {
    }

    public static Mat rectify(Mat source, Point[] corners) {
        double width = Math.max(distance(corners[0], corners[1]), distance(corners[3], corners[2]));
        double height = Math.max(distance(corners[0], corners[3]), distance(corners[1], corners[2]));
        Size outputSize = new Size(Math.max(1, Math.round(width)), Math.max(1, Math.round(height)));
        return rectify(source, corners, outputSize);
    }

    public static Mat rectify(Mat source, Point[] corners, Size outputSize) {
        MatOfPoint2f inputPoints = new MatOfPoint2f(corners);
        MatOfPoint2f outputPoints = new MatOfPoint2f(
                new Point(0, 0),
                new Point(outputSize.width - 1, 0),
                new Point(outputSize.width - 1, outputSize.height - 1),
                new Point(0, outputSize.height - 1));
        Mat transform = Imgproc.getPerspectiveTransform(inputPoints, outputPoints);
        Mat rectified = new Mat();
        try {
            Imgproc.warpPerspective(source, rectified, transform, outputSize);
            return rectified;
        } finally {
            inputPoints.release();
            outputPoints.release();
            transform.release();
        }
    }

    public static RectifiedRegion rectifyRegion(Mat source, Point[] boardCorners, Point[] regionCorners) {
        double boardWidth = Math.max(
                distance(boardCorners[0], boardCorners[1]),
                distance(boardCorners[3], boardCorners[2]));
        double boardHeight = Math.max(
                distance(boardCorners[0], boardCorners[3]),
                distance(boardCorners[1], boardCorners[2]));
        Size boardSize = new Size(Math.max(1, Math.round(boardWidth)), Math.max(1, Math.round(boardHeight)));

        MatOfPoint2f boardInput = new MatOfPoint2f(boardCorners);
        MatOfPoint2f boardOutput = new MatOfPoint2f(
                new Point(0, 0),
                new Point(boardSize.width - 1, 0),
                new Point(boardSize.width - 1, boardSize.height - 1),
                new Point(0, boardSize.height - 1));
        MatOfPoint2f regionInput = new MatOfPoint2f(regionCorners);
        MatOfPoint2f transformedRegion = new MatOfPoint2f();
        Mat boardTransform = Imgproc.getPerspectiveTransform(boardInput, boardOutput);
        Mat regionTransform = null;
        Mat inverseTransform = null;
        Mat image = null;
        List<Double> boardToWorkspaceValues = null;
        try {
            Core.perspectiveTransform(regionInput, transformedRegion, boardTransform);
            Point[] transformedRegionPoints = transformedRegion.toArray();
            RegionGeometry geometry = regionGeometry(transformedRegionPoints, boardOutput.toArray());
            double left = geometry.left();
            double top = geometry.top();
            double scale = geometry.scale();

            Mat outputTransform = Mat.eye(3, 3, CvType.CV_64F);
            Mat empty = Mat.zeros(3, 3, CvType.CV_64F);
            regionTransform = new Mat();
            try {
                outputTransform.put(0, 0, scale);
                outputTransform.put(1, 1, scale);
                outputTransform.put(0, 2, -left * scale);
                outputTransform.put(1, 2, -top * scale);
                boardToWorkspaceValues = matrixValues(outputTransform);
                Core.gemm(outputTransform, boardTransform, 1, empty, 0, regionTransform);
            } finally {
                outputTransform.release();
                empty.release();
            }

            image = new Mat();
            Imgproc.warpPerspective(
                    source, image, regionTransform, new Size(geometry.width(), geometry.height()),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new org.opencv.core.Scalar(0, 0, 0));
            inverseTransform = new Mat();
            if (Core.invert(regionTransform, inverseTransform) == 0) {
                throw new IllegalArgumentException("Board corners do not define a usable perspective transform.");
            }

            Point[] outputRegion = transformToCrop(transformedRegionPoints, left, top, scale);
            MatOfPoint2f transformedBoard = new MatOfPoint2f();
            try {
                Core.perspectiveTransform(boardInput, transformedBoard, boardTransform);
                Point[] outputBoard = transformToCrop(transformedBoard.toArray(), left, top, scale);
                RectifiedRegion result = new RectifiedRegion(image, outputRegion, outputBoard,
                        inverseTransform, matrixValues(regionTransform), boardToWorkspaceValues,
                        source.cols(), source.rows(), (int) boardSize.width, (int) boardSize.height, scale);
                image = null;
                inverseTransform = null;
                return result;
            } finally {
                transformedBoard.release();
            }
        } finally {
            boardInput.release();
            boardOutput.release();
            regionInput.release();
            transformedRegion.release();
            boardTransform.release();
            if (regionTransform != null) {
                regionTransform.release();
            }
            if (image != null) {
                image.release();
            }
            if (inverseTransform != null) {
                inverseTransform.release();
            }
        }
    }

    public static WorkspaceMapping boardToWorkspace(
            Point[] boardCorners, Point[] regionCorners, int boardWidth, int boardHeight,
            int workspaceWidth, int workspaceHeight) {
        return boardToWorkspace(boardCorners, regionCorners, boardWidth, boardHeight,
                workspaceWidth, workspaceHeight, true);
    }

    private static WorkspaceMapping boardToWorkspace(
            Point[] boardCorners, Point[] regionCorners, int boardWidth, int boardHeight,
            int workspaceWidth, int workspaceHeight, boolean includeBoard) {
        int expectedWidth = Math.max(1, (int) Math.round(Math.max(
                distance(boardCorners[0], boardCorners[1]), distance(boardCorners[3], boardCorners[2]))));
        int expectedHeight = Math.max(1, (int) Math.round(Math.max(
                distance(boardCorners[0], boardCorners[3]), distance(boardCorners[1], boardCorners[2]))));
        if (boardWidth != expectedWidth || boardHeight != expectedHeight) {
            throw new IllegalArgumentException("Board image dimensions do not match the saved board corners.");
        }

        MatOfPoint2f boardInput = new MatOfPoint2f(boardCorners);
        MatOfPoint2f boardOutput = new MatOfPoint2f(
                new Point(0, 0), new Point(boardWidth - 1, 0),
                new Point(boardWidth - 1, boardHeight - 1), new Point(0, boardHeight - 1));
        MatOfPoint2f regionInput = new MatOfPoint2f(regionCorners);
        MatOfPoint2f transformedRegion = new MatOfPoint2f();
        Mat transform = Imgproc.getPerspectiveTransform(boardInput, boardOutput);
        try {
            Core.perspectiveTransform(regionInput, transformedRegion, transform);
            RegionGeometry geometry = includeBoard
                    ? regionGeometry(transformedRegion.toArray(), boardOutput.toArray())
                    : regionGeometry(transformedRegion.toArray());
            if (workspaceWidth != geometry.width() || workspaceHeight != geometry.height()) {
                throw new IllegalArgumentException(
                        "Workspace image dimensions do not match the saved board and loose-piece regions: expected "
                                + geometry.width() + "x" + geometry.height() + ", found "
                                + workspaceWidth + "x" + workspaceHeight + ".");
            }
            return new WorkspaceMapping(-geometry.left() * geometry.scale(),
                    -geometry.top() * geometry.scale(), geometry.scale());
        } finally {
            boardInput.release();
            boardOutput.release();
            regionInput.release();
            transformedRegion.release();
            transform.release();
        }
    }

    /** Persists the actual photo, board and rectified-workspace mappings used by annotation processing. */
    public static CoordinateMetadata coordinateMetadata(
            int photoWidth, int photoHeight, Point[] boardCorners, int boardWidth, int boardHeight,
            RectifiedRegion region) {
        CoordinateTransform photoToWorkspace = region.photoToWorkspace();
        CoordinateTransform photoToBoard = photoToBoard(
                boardCorners, photoWidth, photoHeight, boardWidth, boardHeight);
        CoordinateTransform boardToWorkspace = region.boardToWorkspace();
        return new CoordinateMetadata(photoToWorkspace, photoToBoard, boardToWorkspace, region.scale());
    }

    /** Photo-to-board projective map, using the same edge-length dimensions as {@link #rectify}. */
    public static CoordinateTransform photoToBoard(
            Point[] boardCorners, int photoWidth, int photoHeight, int boardWidth, int boardHeight) {
        if (boardCorners == null || boardCorners.length != 4
                || photoWidth <= 0 || photoHeight <= 0 || boardWidth <= 0 || boardHeight <= 0) {
            throw new IllegalArgumentException("Photo-to-board mapping requires four corners and valid dimensions.");
        }
        MatOfPoint2f input = new MatOfPoint2f(boardCorners);
        MatOfPoint2f output = new MatOfPoint2f(
                new Point(0, 0), new Point(boardWidth - 1, 0),
                new Point(boardWidth - 1, boardHeight - 1), new Point(0, boardHeight - 1));
        Mat transform = Imgproc.getPerspectiveTransform(input, output);
        try {
            return new CoordinateTransform("photo", "rectified-board", "pixel", photoWidth, photoHeight,
                    boardWidth, boardHeight, matrixValues(transform));
        } finally {
            input.release();
            output.release();
            transform.release();
        }
    }

    /** Reconstructs pre-coordinate-metadata workspaces that covered only the loose-piece region. */
    public static CoordinateTransform legacyBoardToWorkspaceTransform(
            Point[] boardCorners, Point[] regionCorners, int boardWidth, int boardHeight,
            int workspaceWidth, int workspaceHeight) {
        WorkspaceMapping mapping = boardToWorkspace(
                boardCorners, regionCorners, boardWidth, boardHeight, workspaceWidth, workspaceHeight, false);
        return CoordinateTransform.affine("rectified-board", "rectified-workspace",
                boardWidth, boardHeight, workspaceWidth, workspaceHeight,
                mapping.scale(), 0, mapping.x(), 0, mapping.scale(), mapping.y());
    }

    /** Explicit board-space cutout mapping for consumers preparing masks or comparing scales. */
    public static CoordinateTransform cutoutToBoard(
            CoordinateMetadata coordinates, PieceCandidateAnnotation candidate) {
        if (coordinates == null) {
            throw new IllegalArgumentException("Persisted coordinate metadata is required.");
        }
        return coordinates.cutoutToBoard(candidate);
    }

    /** Board pixels per canonical-cutout pixel; rejects non-similarity transforms. */
    public static double cutoutToBoardScale(
            CoordinateMetadata coordinates, PieceCandidateAnnotation candidate) {
        if (coordinates == null) {
            throw new IllegalArgumentException("Persisted coordinate metadata is required.");
        }
        return coordinates.cutoutToBoardScale(candidate);
    }

    public static int rectifiedWidth(Point[] corners) {
        return Math.max(1, (int) Math.round(Math.max(
                distance(corners[0], corners[1]), distance(corners[3], corners[2]))));
    }

    public static int rectifiedHeight(Point[] corners) {
        return Math.max(1, (int) Math.round(Math.max(
                distance(corners[0], corners[3]), distance(corners[1], corners[2]))));
    }

    private static RegionGeometry regionGeometry(Point[] transformedRegion, Point... additionalPoints) {
        Point[] points = Arrays.copyOf(transformedRegion, transformedRegion.length + additionalPoints.length);
        System.arraycopy(additionalPoints, 0, points, transformedRegion.length, additionalPoints.length);
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Point point : points) {
            minX = Math.min(minX, point.x);
            minY = Math.min(minY, point.y);
            maxX = Math.max(maxX, point.x);
            maxY = Math.max(maxY, point.y);
        }
        double left = Math.floor(minX) - REGION_PADDING;
        double top = Math.floor(minY) - REGION_PADDING;
        int width = Math.max(1, (int) Math.ceil(maxX) - (int) left + REGION_PADDING);
        int height = Math.max(1, (int) Math.ceil(maxY) - (int) top + REGION_PADDING);
        double scale = Math.min(1, (double) MAXIMUM_RECTIFIED_DIMENSION / Math.max(width, height));
        return new RegionGeometry(left, top, scale,
                Math.max(1, (int) Math.ceil(width * scale)),
                Math.max(1, (int) Math.ceil(height * scale)));
    }

    public record WorkspaceMapping(double x, double y, double scale) {
    }

    private record RegionGeometry(double left, double top, double scale, int width, int height) {
    }

    private static List<Double> matrixValues(Mat transform) {
        List<Double> values = new ArrayList<>(9);
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                values.add(transform.get(row, column)[0]);
            }
        }
        return List.copyOf(values);
    }

    private static Point[] transformToCrop(Point[] points, double left, double top, double scale) {
        Point[] transformed = new Point[points.length];
        for (int index = 0; index < points.length; index++) {
            transformed[index] = new Point(
                    (points[index].x - left) * scale,
                    (points[index].y - top) * scale);
        }
        return transformed;
    }

    public static final class RectifiedRegion implements AutoCloseable {
        private final Mat image;
        private final Point[] includedPolygon;
        private final Point[] excludedPolygon;
        private final Mat inverseTransform;
        private final List<Double> sourceToWorkspace;
        private final List<Double> boardToWorkspace;
        private final int sourceWidth;
        private final int sourceHeight;
        private final int workspaceWidth;
        private final int workspaceHeight;
        private final int boardWidth;
        private final int boardHeight;
        private final double scale;

        private RectifiedRegion(
                Mat image, Point[] includedPolygon, Point[] excludedPolygon, Mat inverseTransform,
                List<Double> sourceToWorkspace, List<Double> boardToWorkspace, int sourceWidth, int sourceHeight,
                int boardWidth, int boardHeight, double scale) {
            this.image = image;
            this.includedPolygon = copyPoints(includedPolygon);
            this.excludedPolygon = copyPoints(excludedPolygon);
            this.inverseTransform = inverseTransform;
            this.sourceToWorkspace = List.copyOf(sourceToWorkspace);
            this.boardToWorkspace = List.copyOf(boardToWorkspace);
            this.sourceWidth = sourceWidth;
            this.sourceHeight = sourceHeight;
            this.workspaceWidth = image.cols();
            this.workspaceHeight = image.rows();
            this.boardWidth = boardWidth;
            this.boardHeight = boardHeight;
            this.scale = scale;
        }

        /** How much the workspace was shrunk from the board's native resolution. */
        public double scale() {
            return scale;
        }

        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The region owns this Mat; callers operate on it and close releases it.")
        public Mat image() {
            return image;
        }

        public Point[] includedPolygon() {
            return copyPoints(includedPolygon);
        }

        public Point[] excludedPolygon() {
            return copyPoints(excludedPolygon);
        }

        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The region owns this transform Mat and releases it on close.")
        public Mat inverseTransform() {
            return inverseTransform;
        }

        private static Point[] copyPoints(Point[] points) {
            return Arrays.stream(points).map(point -> new Point(point.x, point.y)).toArray(Point[]::new);
        }

        public CoordinateTransform photoToWorkspace() {
            return new CoordinateTransform("photo", "rectified-workspace", "pixel",
                    sourceWidth, sourceHeight, workspaceWidth, workspaceHeight, sourceToWorkspace);
        }

        public CoordinateTransform boardToWorkspace() {
            return new CoordinateTransform("rectified-board", "rectified-workspace", "pixel",
                    boardWidth, boardHeight, workspaceWidth, workspaceHeight, boardToWorkspace);
        }

        @Override
        public void close() {
            image.release();
            inverseTransform.release();
        }
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }
}
