package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.RotatedRect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PieceCandidateSplitterTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @ParameterizedTest
    @EnumSource(value = PieceCandidateSplitter.Algorithm.class, names = {"COLOR_WATERSHED", "DISTANCE_PARTITION"})
    void splitsTouchingPiecesIntoSeparateCandidates(PieceCandidateSplitter.Algorithm algorithm) {
        Mat workspace = new Mat(100, 150, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat silhouette = Mat.zeros(100, 150, CvType.CV_8UC1);
        Imgproc.circle(workspace, new Point(45, 50), 30, new Scalar(20, 90, 230), Imgproc.FILLED);
        Imgproc.circle(workspace, new Point(95, 50), 30, new Scalar(230, 90, 20), Imgproc.FILLED);
        Imgproc.circle(silhouette, new Point(45, 50), 30, new Scalar(255), Imgproc.FILLED);
        Imgproc.circle(silhouette, new Point(95, 50), 30, new Scalar(255), Imgproc.FILLED);
        List<MatOfPoint> contours = findContours(silhouette);
        PieceCandidate source = candidate(contours.get(0), workspace, "source");
        List<PieceCandidate> split = new PieceCandidateSplitter().split(
                workspace, source, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 70), "piece-0001", algorithm);

        try {
            assertEquals(2, split.size());
            assertEquals("piece-0001-part-01", split.get(0).piece().id());
            assertEquals("piece-0001-part-02", split.get(1).piece().id());
            assertTrue(split.get(0).pixelBounds().x < split.get(1).pixelBounds().x);
            assertTrue(split.stream().allMatch(piece -> piece.pixelBounds().width >= 40));
            if (algorithm == PieceCandidateSplitter.Algorithm.DISTANCE_PARTITION) {
                workspace.setTo(new Scalar(90, 90, 90));
                List<PieceCandidate> recolored = new PieceCandidateSplitter().split(workspace, source,
                        new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 70), "piece-0001", algorithm);
                try {
                    assertEquals(split.size(), recolored.size());
                    for (int index = 0; index < split.size(); index++) {
                        org.junit.jupiter.api.Assertions.assertArrayEquals(split.get(index).contour().toArray(),
                                recolored.get(index).contour().toArray());
                    }
                } finally {
                    recolored.forEach(PieceCandidate::close);
                }
            }
            Rect exposedBounds = split.get(0).pixelBounds();
            exposedBounds.x = -1;
            assertTrue(split.get(0).pixelBounds().x >= 0);
        } finally {
            split.forEach(PieceCandidate::close);
            source.close();
            contours.forEach(MatOfPoint::release);
            silhouette.release();
            workspace.release();
        }
    }

    @ParameterizedTest
    @EnumSource(PieceCandidateSplitter.Algorithm.class)
    void preservesSinglePieceCandidates(PieceCandidateSplitter.Algorithm algorithm) {
        Mat workspace = new Mat(100, 120, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat silhouette = Mat.zeros(100, 120, CvType.CV_8UC1);
        Imgproc.circle(workspace, new Point(60, 50), 30, new Scalar(20, 90, 230), Imgproc.FILLED);
        Imgproc.circle(silhouette, new Point(60, 50), 30, new Scalar(255), Imgproc.FILLED);
        List<MatOfPoint> contours = findContours(silhouette);
        PieceCandidate source = candidate(contours.get(0), workspace, "source");
        List<PieceCandidate> split = new PieceCandidateSplitter().split(
                workspace, source, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 70), "piece-0001", algorithm);

        try {
            assertEquals(1, split.size());
            assertEquals("piece-0001", split.get(0).piece().id());
            assertEquals(source.pixelBounds().x, split.get(0).pixelBounds().x);
            assertEquals(source.pixelBounds().y, split.get(0).pixelBounds().y);
        } finally {
            split.forEach(PieceCandidate::close);
            source.close();
            contours.forEach(MatOfPoint::release);
            silhouette.release();
            workspace.release();
        }
    }

    @ParameterizedTest
    @EnumSource(PieceCandidateSplitter.Algorithm.class)
    void preservesRotatedSinglePieceCandidates(PieceCandidateSplitter.Algorithm algorithm) {
        assertRotatedSinglePiecePreserved(-30, algorithm);
        assertRotatedSinglePiecePreserved(30, algorithm);
    }

    private static void assertRotatedSinglePiecePreserved(double angle, PieceCandidateSplitter.Algorithm algorithm) {
        Mat workspace = new Mat(150, 150, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat silhouette = Mat.zeros(150, 150, CvType.CV_8UC1);
        Point[] corners = new Point[4];
        new RotatedRect(new Point(75, 75), new Size(60, 48), angle).points(corners);
        MatOfPoint outline = new MatOfPoint(corners);
        Imgproc.fillConvexPoly(workspace, outline, new Scalar(20, 90, 230));
        Imgproc.fillConvexPoly(silhouette, outline, new Scalar(255));
        List<MatOfPoint> contours = findContours(silhouette);
        PieceCandidate source = candidate(contours.get(0), workspace, "source");
        List<PieceCandidate> split = new PieceCandidateSplitter().split(
                workspace, source, new LoosePieceDetectionPipeline.PieceSizeEstimate(60, 80), "piece-0001", algorithm);
        try {
            assertEquals(1, split.size());
            assertEquals("piece-0001", split.get(0).piece().id());
        } finally {
            split.forEach(PieceCandidate::close);
            source.close();
            contours.forEach(MatOfPoint::release);
            outline.release();
            silhouette.release();
            workspace.release();
        }
    }

    @ParameterizedTest
    @EnumSource(value = PieceCandidateSplitter.Algorithm.class, names = {"COLOR_WATERSHED", "DISTANCE_PARTITION"})
    void splitsDiagonallyTouchingPieces(PieceCandidateSplitter.Algorithm algorithm) {
        Mat workspace = new Mat(150, 150, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat silhouette = Mat.zeros(150, 150, CvType.CV_8UC1);
        Imgproc.circle(workspace, new Point(50, 50), 30, new Scalar(20, 90, 230), Imgproc.FILLED);
        Imgproc.circle(workspace, new Point(90, 90), 30, new Scalar(230, 90, 20), Imgproc.FILLED);
        Imgproc.circle(silhouette, new Point(50, 50), 30, new Scalar(255), Imgproc.FILLED);
        Imgproc.circle(silhouette, new Point(90, 90), 30, new Scalar(255), Imgproc.FILLED);
        List<MatOfPoint> contours = findContours(silhouette);
        PieceCandidate source = candidate(contours.get(0), workspace, "source");
        List<PieceCandidate> split = new PieceCandidateSplitter().split(
                workspace, source, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 70), "piece-0001", algorithm);
        try {
            assertEquals(2, split.size());
        } finally {
            split.forEach(PieceCandidate::close);
            source.close();
            contours.forEach(MatOfPoint::release);
            silhouette.release();
            workspace.release();
        }
    }

    private static List<MatOfPoint> findContours(Mat silhouette) {
        Mat working = silhouette.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(working, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            return contours;
        } finally {
            working.release();
            hierarchy.release();
        }
    }

    private static PieceCandidate candidate(MatOfPoint contour, Mat workspace, String id) {
        Rect bounds = Imgproc.boundingRect(contour);
        MatOfPoint ownedContour = new MatOfPoint(contour.toArray());
        PuzzlePiece piece = new PuzzlePiece(
                id,
                new NormalizedBounds(
                        (double) bounds.x / workspace.cols(),
                        (double) bounds.y / workspace.rows(),
                        (double) bounds.width / workspace.cols(),
                        (double) bounds.height / workspace.rows()),
                ownedContour.rows(),
                0.8);
        return new PieceCandidate(piece, ownedContour, bounds);
    }
}
