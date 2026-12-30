package com.jigsaw.solver.image.internal.geometry;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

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
        try {
            Core.perspectiveTransform(regionInput, transformedRegion, boardTransform);
            Point[] transformedRegionPoints = transformedRegion.toArray();
            RegionGeometry geometry = regionGeometry(transformedRegionPoints);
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
                RectifiedRegion result =
                        new RectifiedRegion(image, outputRegion, outputBoard, inverseTransform, scale);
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
            RegionGeometry geometry = regionGeometry(transformedRegion.toArray());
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

    private static RegionGeometry regionGeometry(Point[] transformedRegion) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Point point : transformedRegion) {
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

        private final double scale;

        private RectifiedRegion(
                Mat image, Point[] includedPolygon, Point[] excludedPolygon, Mat inverseTransform, double scale) {
            this.image = image;
            this.includedPolygon = includedPolygon;
            this.excludedPolygon = excludedPolygon;
            this.inverseTransform = inverseTransform;
            this.scale = scale;
        }

        /** How much the workspace was shrunk from the board's native resolution. */
        public double scale() {
            return scale;
        }

        public Mat image() {
            return image;
        }

        public Point[] includedPolygon() {
            return includedPolygon.clone();
        }

        public Point[] excludedPolygon() {
            return excludedPolygon.clone();
        }

        public Mat inverseTransform() {
            return inverseTransform;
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
