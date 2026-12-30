package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetAnnotationToolTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void writesBoardAndPieceAnnotationPreview(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Imgproc.circle(photo, new Point(75, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        DatasetAnnotationTool.Annotations selection = new DatasetAnnotationTool.Annotations(
                "photo.jpg",
                400,
                300,
                List.of(
                        new DatasetAnnotationTool.PixelPoint(150, 100),
                        new DatasetAnnotationTool.PixelPoint(250, 100),
                        new DatasetAnnotationTool.PixelPoint(250, 180),
                        new DatasetAnnotationTool.PixelPoint(150, 180)),
                List.of(
                        new DatasetAnnotationTool.PixelPoint(20, 20),
                        new DatasetAnnotationTool.PixelPoint(380, 20),
                        new DatasetAnnotationTool.PixelPoint(380, 280),
                        new DatasetAnnotationTool.PixelPoint(20, 280)),
                new DatasetAnnotationTool.PixelBounds(50, 60, 50, 50),
                List.of(
                        new DatasetAnnotationTool.PixelPoint(50, 60),
                        new DatasetAnnotationTool.PixelPoint(100, 60),
                        new DatasetAnnotationTool.PixelPoint(95, 110),
                        new DatasetAnnotationTool.PixelPoint(50, 110)),
                null,
                List.of());
        List<JigsawImageService.ProcessingStage> stages = new ArrayList<>();
        try {
            DatasetAnnotationTool.Annotations annotations = new DatasetAnnotationTool(
                    message -> { }, stages::add)
                    .process(photo, selection, outputDirectory);

            assertEquals(List.of(
                    JigsawImageService.ProcessingStage.RECTIFY_WORKSPACE,
                    JigsawImageService.ProcessingStage.DETECT_PIECES,
                    JigsawImageService.ProcessingStage.CUT_PIECES,
                    JigsawImageService.ProcessingStage.PREPARE_BOARD,
                    JigsawImageService.ProcessingStage.REFINE_BOARD,
                    JigsawImageService.ProcessingStage.TRACE_BOARD,
                    JigsawImageService.ProcessingStage.WRITE_PREVIEWS), stages);
            Mat board = OpenCvImages.readColor(outputDirectory.resolve("board-region.jpg"));
            Mat reference = OpenCvImages.readColor(outputDirectory.resolve("reference-image.jpg"));
            Mat loosePieces = OpenCvImages.readColor(
                    outputDirectory.resolve("loose-pieces-excluding-board.jpg"));
            Mat transparent = Imgcodecs.imread(
                    outputDirectory.resolve("loose-pieces-background-removed.png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat boardWithoutBackground = Imgcodecs.imread(
                    outputDirectory.resolve("board-region-background-removed.png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat boardGapOutline = Imgcodecs.imread(
                    outputDirectory.resolve("board-gap-outline.png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            var boardTraceReport = new ObjectMapper().valueToTree(annotations.boardTrace());
            try {
                assertEquals(100, board.cols());
                assertEquals(80, board.rows());
                assertEquals(50, reference.cols());
                assertEquals(50, reference.rows());
                assertTrue(Files.isRegularFile(outputDirectory.resolve("annotations-preview.jpg")));
                assertTrue(Files.isRegularFile(outputDirectory.resolve("loose-pieces-excluding-board.jpg")));
                assertTrue(Files.isRegularFile(outputDirectory.resolve("loose-pieces-rectified.jpg")));
                assertTrue(annotations.estimatedPieceSize() != null);
                assertEquals(4, transparent.channels());
                assertTrue(Files.isRegularFile(outputDirectory.resolve("loose-pieces-background-removed.png")));
                assertTrue(Files.isRegularFile(
                        outputDirectory.resolve("board-region-background-removed.png")));
                assertEquals(4, boardWithoutBackground.channels());
                assertEquals(board.cols(), boardWithoutBackground.cols());
                assertEquals(board.rows(), boardWithoutBackground.rows());
                assertEquals(4, boardGapOutline.channels());
                assertEquals(board.cols(), boardGapOutline.cols());
                assertEquals(board.rows(), boardGapOutline.rows());
                assertTrue(Files.isRegularFile(outputDirectory.resolve("board-gap-outline.png")));
                assertFalse(Files.exists(outputDirectory.resolve("board-piece-traces.jpg")));
                assertEquals(board.cols(), boardTraceReport.path("boardWidth").asInt());
                assertEquals(board.rows(), boardTraceReport.path("boardHeight").asInt());
                assertTrue(boardTraceReport.path("traces").isArray());
                assertTrue(boardTraceReport.path("gaps").isArray());
                assertPixelNear(loosePieces.get(90, 75), 255, 255, 255);
                assertPixelNear(loosePieces.get(10, 10), 127, 127, 127);
                assertPixelNear(loosePieces.get(140, 200), 127, 127, 127);
            } finally {
                board.release();
                reference.release();
                loosePieces.release();
                transparent.release();
                boardWithoutBackground.release();
                boardGapOutline.release();
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void loadsExistingRegionCornersForTheSamePhoto(@TempDir Path outputDirectory) throws Exception {
        Path photo = outputDirectory.resolve("photo.jpg").toAbsolutePath();
        Path annotationsPath = outputDirectory.resolve("annotations.json");
        List<DatasetAnnotationTool.PixelPoint> board = List.of(
                new DatasetAnnotationTool.PixelPoint(10, 20),
                new DatasetAnnotationTool.PixelPoint(90, 20),
                new DatasetAnnotationTool.PixelPoint(90, 80),
                new DatasetAnnotationTool.PixelPoint(10, 80));
        List<DatasetAnnotationTool.PixelPoint> loose = List.of(
                new DatasetAnnotationTool.PixelPoint(5, 5),
                new DatasetAnnotationTool.PixelPoint(95, 5),
                new DatasetAnnotationTool.PixelPoint(95, 95),
                new DatasetAnnotationTool.PixelPoint(5, 95));
        DatasetAnnotationTool.PixelBounds reference = new DatasetAnnotationTool.PixelBounds(20, 30, 40, 25);
        List<DatasetAnnotationTool.PixelPoint> referenceCorners = List.of(
                new DatasetAnnotationTool.PixelPoint(20, 30),
                new DatasetAnnotationTool.PixelPoint(59, 30),
                new DatasetAnnotationTool.PixelPoint(55, 54),
                new DatasetAnnotationTool.PixelPoint(20, 54));
        DatasetAnnotationTool.Annotations saved = new DatasetAnnotationTool.Annotations(
                photo.toString(), 100, 100, board, loose, reference, referenceCorners, null, List.of(),
                1, "runs/annotation-test", null);
        ObjectMapper json = new ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode legacyJson = json.valueToTree(saved);
        legacyJson.remove("referenceImage");
        legacyJson.remove("referenceCorners");
        json.writeValue(annotationsPath.toFile(), legacyJson);

        DatasetAnnotationTool.InitialRegions legacy =
                DatasetAnnotationTool.loadExistingRegions(annotationsPath, photo, 100, 100);
        assertEquals(new DatasetAnnotationTool.InitialRegions(board, loose, null, null), legacy);

        json.writeValue(annotationsPath.toFile(), saved);

        DatasetAnnotationTool.InitialRegions loaded =
                DatasetAnnotationTool.loadExistingRegions(annotationsPath, photo, 100, 100);

        assertEquals(new DatasetAnnotationTool.InitialRegions(board, loose, reference, referenceCorners), loaded);
        assertThrows(java.io.IOException.class, () ->
                DatasetAnnotationTool.loadExistingRegions(annotationsPath, outputDirectory.resolve("other.jpg"),
                        100, 100));
    }

    @Test
    void excludesDetectedLoosePiecePolygonFromBoardTraceMask() {
        Mat foregroundMask = new Mat(60, 60, CvType.CV_8UC1, new Scalar(255));
        List<DatasetAnnotationTool.PixelPoint> loosePiece = List.of(
                new DatasetAnnotationTool.PixelPoint(40, 40),
                new DatasetAnnotationTool.PixelPoint(50, 40),
                new DatasetAnnotationTool.PixelPoint(50, 50),
                new DatasetAnnotationTool.PixelPoint(40, 50));
        DatasetAnnotationTool.PieceCandidateAnnotation candidate =
                new DatasetAnnotationTool.PieceCandidateAnnotation(
                        "piece-on-board",
                        new DatasetAnnotationTool.PixelBounds(40, 40, 11, 11),
                        loosePiece,
                        new DatasetAnnotationTool.PixelBounds(0, 0, 11, 11),
                        loosePiece,
                        0.6,
                        4,
                        "piece.png",
                        0);
        DatasetAnnotationTool.PieceCandidateAnnotation outsideCandidate =
                new DatasetAnnotationTool.PieceCandidateAnnotation(
                        "piece-outside-board",
                        new DatasetAnnotationTool.PixelBounds(5, 5, 11, 11),
                        List.of(
                                new DatasetAnnotationTool.PixelPoint(5, 5),
                                new DatasetAnnotationTool.PixelPoint(15, 5),
                                new DatasetAnnotationTool.PixelPoint(15, 15),
                                new DatasetAnnotationTool.PixelPoint(5, 15)),
                        new DatasetAnnotationTool.PixelBounds(0, 0, 11, 11),
                        loosePiece,
                        0.6,
                        4,
                        "outside-piece.png",
                        0);
        Point[] boardCorners = {
            new Point(20, 20),
            new Point(80, 20),
            new Point(80, 80),
            new Point(20, 80)
        };
        try {
            Mat puzzleMask = DatasetAnnotationImageStages.excludeLooseCandidatesFromBoardMask(
                    foregroundMask, List.of(candidate, outsideCandidate), boardCorners);
            Mat board = new Mat(60, 60, CvType.CV_8UC3, new Scalar(150, 130, 110));
            try {
                assertEquals(0, (int) puzzleMask.get(25, 25)[0],
                        "The detected loose piece should be removed from the board trace mask");
                assertEquals(255, (int) puzzleMask.get(10, 10)[0],
                        "Unrelated solved-board pixels should remain in the trace mask");
                assertEquals(255, (int) puzzleMask.get(5, 5)[0],
                        "Candidates outside the board should not be projected into it");
                Mat outline = BoardPieceTracer.createObservedGapOutline(board, puzzleMask, List.of(), 0, 0);
                try {
                    assertEquals(0, (int) outline.get(25, 25)[3],
                            "A removed loose piece should remain transparent in the gap outline");
                } finally {
                    outline.release();
                }
            } finally {
                board.release();
                puzzleMask.release();
            }
        } finally {
            foregroundMask.release();
        }
    }

    @Test
    void detectsPieceCandidatesOnTheBoardAsWellAsOutsideIt(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(255, 0, 0));
        Imgproc.circle(photo, new Point(75, 70), 18, new Scalar(255, 255, 255), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(200, 140), 18, new Scalar(255, 255, 255), Imgproc.FILLED);
        DatasetAnnotationTool.Annotations selection = new DatasetAnnotationTool.Annotations(
                "photo.jpg",
                400,
                300,
                List.of(
                        new DatasetAnnotationTool.PixelPoint(150, 100),
                        new DatasetAnnotationTool.PixelPoint(250, 100),
                        new DatasetAnnotationTool.PixelPoint(250, 180),
                        new DatasetAnnotationTool.PixelPoint(150, 180)),
                List.of(
                        new DatasetAnnotationTool.PixelPoint(10, 10),
                        new DatasetAnnotationTool.PixelPoint(390, 10),
                        new DatasetAnnotationTool.PixelPoint(390, 290),
                        new DatasetAnnotationTool.PixelPoint(10, 290)),
                null,
                null,
                null,
                List.of());
        try {
            DatasetAnnotationTool.Annotations annotations = new DatasetAnnotationTool()
                    .process(photo, selection, outputDirectory);

            assertTrue(annotations.pieceCandidates().stream().anyMatch(candidate ->
                    Math.abs(candidate.bounds().x() + candidate.bounds().width() / 2.0 - 200) < 5
                            && Math.abs(candidate.bounds().y() + candidate.bounds().height() / 2.0 - 140) < 5));
            assertTrue(annotations.pieceCandidates().stream().allMatch(candidate ->
                    candidate.imageFile() != null
                            && Files.isRegularFile(outputDirectory.resolve(candidate.imageFile()))
                            && Double.isFinite(candidate.canonicalRotationDegrees())));
        } finally {
            photo.release();
        }
    }

    private static void assertPixelNear(double[] pixel, double blue, double green, double red) {
        assertTrue(Math.abs(pixel[0] - blue) < 20);
        assertTrue(Math.abs(pixel[1] - green) < 20);
        assertTrue(Math.abs(pixel[2] - red) < 20);
    }
}
