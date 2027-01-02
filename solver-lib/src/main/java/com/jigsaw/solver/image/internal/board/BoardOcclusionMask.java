package com.jigsaw.solver.image.internal.board;

import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Maps a selected photo-space object footprint into the rectified board image. */
public final class BoardOcclusionMask {
    private BoardOcclusionMask() {
    }

    public static Mat project(Point[] boardCorners, Point[] objectCorners, int boardWidth, int boardHeight) {
        if (boardCorners == null || boardCorners.length != 4 || objectCorners == null || objectCorners.length != 4
                || boardWidth <= 0 || boardHeight <= 0
                || !finite(boardCorners) || !finite(objectCorners)) {
            throw new IllegalArgumentException("Board occlusion requires finite four-corner photo regions.");
        }
        MatOfPoint2f boardSource = new MatOfPoint2f(boardCorners);
        MatOfPoint2f boardTarget = new MatOfPoint2f(
                new Point(0, 0), new Point(boardWidth - 1, 0),
                new Point(boardWidth - 1, boardHeight - 1), new Point(0, boardHeight - 1));
        MatOfPoint2f objectSource = new MatOfPoint2f(objectCorners);
        MatOfPoint2f objectTarget = new MatOfPoint2f();
        Mat transform = Imgproc.getPerspectiveTransform(boardSource, boardTarget);
        Mat mask = Mat.zeros(boardHeight, boardWidth, CvType.CV_8UC1);
        try {
            Core.perspectiveTransform(objectSource, objectTarget, transform);
            MatOfPoint polygon = new MatOfPoint(objectTarget.toArray());
            try {
                Imgproc.fillPoly(mask, List.of(polygon), new Scalar(255));
            } finally {
                polygon.release();
            }
            return mask;
        } catch (RuntimeException | Error failure) {
            mask.release();
            throw failure;
        } finally {
            boardSource.release();
            boardTarget.release();
            objectSource.release();
            objectTarget.release();
            transform.release();
        }
    }

    private static boolean finite(Point[] points) {
        for (Point point : points) {
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y)) {
                return false;
            }
        }
        return true;
    }
}
