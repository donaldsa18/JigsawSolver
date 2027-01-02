package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.detection.PieceCandidateSplitter;
import com.jigsaw.solver.image.internal.detection.PieceImageExporter;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetAnnotationToolTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void acceptsSimpleConcaveLooseRegionAndRejectsCrossingsAndDuplicateVertices() throws Exception {
        var polygon = List.of(new AnnotationData.PixelPoint(5, 5), new AnnotationData.PixelPoint(95, 5),
                new AnnotationData.PixelPoint(95, 45), new AnnotationData.PixelPoint(55, 45),
                new AnnotationData.PixelPoint(55, 95), new AnnotationData.PixelPoint(5, 95));
        DatasetAnnotationTool.validateLoosePieceRegion(polygon, 100, 100);
        DatasetAnnotationTool.validateLoosePieceRegion(List.of(polygon.get(0), polygon.get(1),
                polygon.get(2), polygon.get(5)), 100, 100);
        assertThrows(IOException.class, () -> DatasetAnnotationTool.validateLoosePieceRegion(List.of(
                new AnnotationData.PixelPoint(5, 5), new AnnotationData.PixelPoint(90, 90),
                new AnnotationData.PixelPoint(5, 90), new AnnotationData.PixelPoint(90, 5)), 100, 100));
        assertThrows(IOException.class, () -> DatasetAnnotationTool.validateLoosePieceRegion(List.of(
                polygon.get(0), polygon.get(1), polygon.get(2), polygon.get(1), polygon.get(5)), 100, 100));
        assertThrows(IOException.class, () -> DatasetAnnotationTool.validateLoosePieceRegion(List.of(
                polygon.get(0), polygon.get(1), new AnnotationData.PixelPoint(100, 50)), 100, 100));
    }

    @Test
    void annotationDetectorsDoNotExportPiecesOutsideTheConcaveBoundary(@TempDir Path output) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(photo, new Point(70, 80), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(320, 230), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        var board = List.of(new AnnotationData.PixelPoint(140, 80), new AnnotationData.PixelPoint(250, 80),
                new AnnotationData.PixelPoint(250, 190), new AnnotationData.PixelPoint(140, 190));
        var loose = List.of(new AnnotationData.PixelPoint(10, 10), new AnnotationData.PixelPoint(390, 10),
                new AnnotationData.PixelPoint(390, 150), new AnnotationData.PixelPoint(210, 150),
                new AnnotationData.PixelPoint(210, 290), new AnnotationData.PixelPoint(10, 290));
        var selection = new AnnotationData.Annotations("photo.jpg", 400, 300, board, loose,
                null, null, null, List.of());
        try {
            for (var algorithm : JigsawImageService.AnnotationAlgorithm.values()) {
                Path run = output.resolve(algorithm.cliName());
                Files.createDirectories(run);
                var result = new DatasetAnnotationTool().process(photo, selection, run, algorithm,
                        JigsawImageService.BoardAnnotationAlgorithm.NONE);
                assertTrue(result.pieceCandidates().stream().anyMatch(candidate -> {
                    var bounds = candidate.bounds();
                    return bounds.x() <= 70 && bounds.x() + bounds.width() > 70
                            && bounds.y() <= 80 && bounds.y() + bounds.height() > 80;
                }), "Inside piece missing for " + algorithm);
                assertTrue(result.pieceCandidates().stream().noneMatch(candidate -> {
                    var bounds = candidate.bounds();
                    return bounds.x() <= 320 && bounds.x() + bounds.width() > 320
                            && bounds.y() <= 230 && bounds.y() + bounds.height() > 230;
                }), "Excluded object detected for " + algorithm);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void correctsUndersizedSplitterEstimateFromTypicalOutlines() {
        List<Rect> outlines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            outlines.add(new Rect(0, 0, 66, 51));
        }
        outlines.add(new Rect(0, 0, 300, 200));
        assertEquals(new PieceSizeEstimate(66, 51),
                DatasetAnnotationTool.outsideSplitSize(new PieceSizeEstimate(40, 37), outlines));
        assertEquals(new PieceSizeEstimate(70, 60),
                DatasetAnnotationTool.outsideSplitSize(new PieceSizeEstimate(70, 60), outlines));
        assertEquals(new PieceSizeEstimate(40, 37),
                DatasetAnnotationTool.outsideSplitSize(new PieceSizeEstimate(40, 37), outlines.subList(0, 3)));
        assertEquals(null, DatasetAnnotationTool.outsideSplitSize(null, outlines));
    }

    @Test
    void typicalOutlinesPreventSplittingAnIndividualPiece() {
        Mat workspace = new Mat(100, 100, CvType.CV_8UC3, new Scalar(0, 0, 0));
        MatOfPoint contour = new MatOfPoint(new Point(20, 20), new Point(79, 20),
                new Point(79, 79), new Point(20, 79));
        PieceCandidate source = new PieceCandidate(new PuzzlePiece("piece",
                new NormalizedBounds(0.2, 0.2, 0.6, 0.6), 4, 1), contour, new Rect(20, 20, 60, 60));
        PieceSizeEstimate small = new PieceSizeEstimate(40, 37);
        List<Rect> typical = java.util.Collections.nCopies(10, new Rect(0, 0, 66, 66));
        PieceCandidateSplitter splitter = new PieceCandidateSplitter();
        var overSplit = splitter.split(workspace, source, small, "piece",
                PieceCandidateSplitter.Algorithm.DISTANCE_PARTITION);
        var corrected = splitter.split(workspace, source, DatasetAnnotationTool.outsideSplitSize(small, typical),
                "piece", PieceCandidateSplitter.Algorithm.DISTANCE_PARTITION);
        try {
            assertTrue(overSplit.size() > 1);
            assertEquals(1, corrected.size());
        } finally {
            overSplit.forEach(PieceCandidate::close);
            corrected.forEach(PieceCandidate::close);
            source.close();
            workspace.release();
        }
    }

    @Test
    void rejectsOversizedNativeCutoutBeforeWarp(@TempDir Path outputDirectory) {
        Mat photo = new Mat(100, 100, CvType.CV_8UC3, new Scalar(0));
        Point[] board = {new Point(20, 20), new Point(70, 20), new Point(70, 70), new Point(20, 70)};
        Point[] region = {new Point(0, 0), new Point(99, 0), new Point(99, 99), new Point(0, 99)};
        MatOfPoint outline = new MatOfPoint(new Point(10, 10), new Point(50, 10),
                new Point(50, 50), new Point(10, 50));
        Mat toNative = Mat.eye(3, 3, CvType.CV_64F);
        toNative.put(0, 0, 100);
        toNative.put(1, 1, 100);
        PuzzlePiece piece = new PuzzlePiece("native-oversized", new NormalizedBounds(0.1, 0.1, 0.4, 0.4), 4, 1);
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region)) {
            IOException error = assertThrows(IOException.class, () -> DatasetAnnotationTool.writeNativeCutout(
                    photo, outline, toNative, piece, outputDirectory, rectified));
            assertTrue(error.getMessage().contains("native-oversized"));
            assertTrue(error.getMessage().contains("4001x4001"));
            assertTrue(Files.notExists(outputDirectory.resolve("pieces")));
        } finally {
            outline.release();
            toNative.release();
            photo.release();
        }
    }

    @Test
    void skipsOversizedSlicedOutlineAndKeepsTheRest(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(1500, 2800, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Point[] board = {new Point(100, 1300), new Point(400, 1300), new Point(400, 1450), new Point(100, 1450)};
        Point[] region = {new Point(0, 0), new Point(2799, 0), new Point(2799, 1499), new Point(0, 1499)};
        MatOfPoint oversized = rectangle(10, 10, 2323, 1164);
        MatOfPoint valid = rectangle(2500, 100, 60, 60);
        List<PieceCandidate> candidates = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        var skipped = new DatasetAnnotationTool.SkippedPieces(messages::add);
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region)) {
            var pieces = DatasetAnnotationTool.exportSlicedPieces(photo, rectified, List.of(oversized, valid),
                    null, candidates, outputDirectory, skipped);

            assertEquals(List.of("piece-0002"), pieces.stream().map(piece -> piece.id()).toList());
            assertEquals(1, candidates.size());
            assertEquals(1, skipped.count());
            assertTrue(messages.get(0).contains("piece-0001"));
            // Board rectification maps a 300-pixel side onto 299 steps, so native cutouts shrink slightly.
            assertTrue(messages.get(0).contains("source cutout (2316x1156)"), messages.get(0));
            assertTrue(messages.get(0).contains("2000000"));
            assertTrue(Files.exists(outputDirectory.resolve("pieces").resolve("piece-0002.png")));
            assertFalse(Files.exists(outputDirectory.resolve("pieces").resolve("piece-0001.png")));
            PieceImageExporter.tracePiecesMask(rectified.image(), candidates).release();
        } finally {
            candidates.forEach(PieceCandidate::close);
            oversized.release();
            valid.release();
            photo.release();
        }
    }

    @Test
    void skipsOversizedWorkspaceCandidateAndDoesNotReuseItsId(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(1500, 2000, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Point[] board = {new Point(100, 1300), new Point(400, 1300), new Point(400, 1450), new Point(100, 1450)};
        Point[] region = {new Point(0, 0), new Point(1999, 0), new Point(1999, 1499), new Point(0, 1499)};
        List<PieceCandidate> candidates = new ArrayList<>();
        var skipped = new DatasetAnnotationTool.SkippedPieces(message -> {
        });
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region)) {
            int width = rectified.image().cols();
            int height = rectified.image().rows();
            // Inset so the candidate stays inside the selected region and passes containment filtering.
            assertTrue((long) (width - 10) * (height - 10) > 2_000_000);
            try (PieceCandidate oversized = candidate(rectangle(5, 5, width - 10, height - 10), width, height);
                    PieceCandidate valid = candidate(rectangle(10, 10, 60, 60), width, height)) {
                var pieces = DatasetAnnotationTool.exportWorkspaceCandidates(photo, rectified,
                        List.of(oversized, valid), null, candidates, outputDirectory, skipped);
                var later = DatasetAnnotationTool.exportWorkspaceCandidates(photo, rectified,
                        List.of(valid), null, candidates, outputDirectory, skipped);

                assertEquals(List.of("piece-0002"), pieces.stream().map(piece -> piece.id()).toList());
                assertEquals(List.of("piece-0003"), later.stream().map(piece -> piece.id()).toList());
                assertEquals(2, candidates.size());
                assertEquals(1, skipped.count());
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            photo.release();
        }
    }

    private static MatOfPoint rectangle(int x, int y, int width, int height) {
        return new MatOfPoint(new Point(x, y), new Point(x + width - 1, y),
                new Point(x + width - 1, y + height - 1), new Point(x, y + height - 1));
    }

    private static PieceCandidate candidate(MatOfPoint contour, int imageWidth, int imageHeight) {
        Rect bounds = Imgproc.boundingRect(contour);
        return new PieceCandidate(new PuzzlePiece("detected",
                new NormalizedBounds((double) bounds.x / imageWidth, (double) bounds.y / imageHeight,
                        (double) bounds.width / imageWidth, (double) bounds.height / imageHeight),
                4, 1), contour, bounds);
    }

    @Test
    void writesBoardAndPieceAnnotationPreview(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Imgproc.circle(photo, new Point(75, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(320, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations(
                "photo.jpg",
                400,
                300,
                List.of(
                        new AnnotationData.PixelPoint(150, 100),
                        new AnnotationData.PixelPoint(250, 100),
                        new AnnotationData.PixelPoint(250, 180),
                        new AnnotationData.PixelPoint(150, 180)),
                List.of(
                        new AnnotationData.PixelPoint(20, 20),
                        new AnnotationData.PixelPoint(380, 20),
                        new AnnotationData.PixelPoint(380, 280),
                        new AnnotationData.PixelPoint(20, 280)),
                new AnnotationData.PixelBounds(50, 60, 50, 50),
                List.of(
                        new AnnotationData.PixelPoint(50, 60),
                        new AnnotationData.PixelPoint(100, 60),
                        new AnnotationData.PixelPoint(95, 110),
                        new AnnotationData.PixelPoint(50, 110)),
                null,
                List.of());
        List<JigsawImageService.ProcessingStage> stages = new ArrayList<>();
        try {
            AnnotationData.Annotations annotations = new DatasetAnnotationTool(
                    message -> {
                    }, stages::add)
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
                assertEquals(1, annotations.pieceCandidates().size());
                assertTrue(annotations.pieceCandidates().get(0).bounds().x() > 250);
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
    void regionGrabCutExportsAndReportsFallback(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Imgproc.circle(photo, new Point(320, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations(
                "photo.jpg", 400, 300,
                List.of(new AnnotationData.PixelPoint(150, 100), new AnnotationData.PixelPoint(250, 100),
                        new AnnotationData.PixelPoint(250, 180), new AnnotationData.PixelPoint(150, 180)),
                List.of(new AnnotationData.PixelPoint(20, 20), new AnnotationData.PixelPoint(380, 20),
                        new AnnotationData.PixelPoint(380, 280), new AnnotationData.PixelPoint(20, 280)),
                null, null, null, List.of());
        List<String> messages = new ArrayList<>();
        DatasetAnnotationTool tool = new DatasetAnnotationTool(messages::add);
        try {
            AnnotationData.Annotations result = tool.process(photo, selection, outputDirectory);
            assertEquals(1, result.pieceCandidates().size());
            assertTrue(Files.isRegularFile(outputDirectory.resolve(result.pieceCandidates().get(0).imageFile())));
            assertTrue(messages.stream().anyMatch(message -> message.contains("region-seeded GrabCut")));
            photo.setTo(new Scalar(20, 30, 40));
            Path marker = outputDirectory.resolve("pieces").resolve("keep.txt");
            Files.writeString(marker, "keep");
            AnnotationData.Annotations fallback = tool.process(photo, selection, outputDirectory);
            assertTrue(messages.stream().anyMatch(message -> message.contains("Falling back")));
            assertEquals("forest-refined", fallback.annotationMethod());
            assertTrue(Files.exists(marker));
        } finally {
            photo.release();
        }
    }

    @Test
    void grabCutSplitsTouchingPiecesUsingTheEstimatedPieceSize(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(360, 500, CvType.CV_8UC3, new Scalar(80, 90, 100));
        Scalar pieceColor = new Scalar(240, 240, 240);
        drawPlus(photo, 60, 70, pieceColor);
        drawPlus(photo, 420, 70, pieceColor);
        drawPlus(photo, 60, 290, pieceColor);
        drawPlus(photo, 420, 290, pieceColor);
        drawPlus(photo, 330, 180, pieceColor);
        drawPlus(photo, 390, 180, pieceColor);
        AnnotationData.Annotations selection = new AnnotationData.Annotations(
                "photo.jpg", photo.cols(), photo.rows(),
                List.of(new AnnotationData.PixelPoint(180, 130), new AnnotationData.PixelPoint(280, 130),
                        new AnnotationData.PixelPoint(280, 230), new AnnotationData.PixelPoint(180, 230)),
                List.of(new AnnotationData.PixelPoint(10, 10), new AnnotationData.PixelPoint(490, 10),
                        new AnnotationData.PixelPoint(490, 350), new AnnotationData.PixelPoint(10, 350)),
                null, null, null, List.of());
        try {
            AnnotationData.Annotations result = new DatasetAnnotationTool().process(
                    photo, selection, outputDirectory, JigsawImageService.AnnotationAlgorithm.GRABCUT);

            assertEquals("grabcut", result.annotationMethod());
            assertNotNull(result.estimatedPieceSize());
            assertEquals(6, result.pieceCandidates().size(),
                    "method=" + result.annotationMethod() + ", size=" + result.estimatedPieceSize());
            assertEquals(2, result.pieceCandidates().stream()
                    .filter(candidate -> candidate.bounds().x() > 300 && candidate.bounds().x() < 420
                            && candidate.bounds().y() > 150 && candidate.bounds().y() < 210)
                    .count());
        } finally {
            photo.release();
        }
    }

    private static void drawPlus(Mat image, int centerX, int centerY, Scalar color) {
        Imgproc.rectangle(image, new Rect(centerX - 7, centerY - 25, 14, 50), color, Imgproc.FILLED);
        Imgproc.rectangle(image, new Rect(centerX - 25, centerY - 7, 50, 14), color, Imgproc.FILLED);
    }

    @Test
    void rankedFallbackStopsOnSuccessfulEmptyResultAndPropagatesUnexpectedErrors() throws Exception {
        List<String> visited = new ArrayList<>();
        var result = AnnotationStrategy.ranked(List.of(
                new AnnotationStrategy.NamedAttempt("grabcut", () -> {
                    visited.add("grabcut");
                    return new AnnotationStrategy.Unavailable("insufficient seeds");
                }),
                new AnnotationStrategy.NamedAttempt("forest-refined", () -> {
                    visited.add("forest-refined");
                    return new AnnotationStrategy.Unavailable("model unavailable");
                }),
                new AnnotationStrategy.NamedAttempt("forest", () -> {
                    visited.add("forest");
                    return new AnnotationStrategy.Candidates(List.of());
                }),
                new AnnotationStrategy.NamedAttempt("warm-table", () -> {
                    visited.add("warm-table");
                    return new AnnotationStrategy.Unavailable("was unsuitable", true);
                })));
        assertEquals(List.of("grabcut", "forest-refined", "forest"), visited);
        assertEquals("forest", result.method());
        assertTrue(((AnnotationStrategy.Candidates) result.outcome()).contours().isEmpty());
        assertTrue(result.fallbackReason().contains("insufficient seeds"));
        assertTrue(result.fallbackReason().contains("model unavailable"));
        var terminal = AnnotationStrategy.ranked(List.of(
                new AnnotationStrategy.NamedAttempt("warm-table",
                        () -> new AnnotationStrategy.Unavailable("was unsuitable", true)),
                new AnnotationStrategy.NamedAttempt("local-table",
                        () -> new AnnotationStrategy.Unavailable("was unsuitable", true))));
        assertEquals("threshold", terminal.method());
        assertTrue(terminal.outcome() instanceof AnnotationStrategy.Unavailable);
        assertTrue(terminal.fallbackReason().contains("local-table was unsuitable"));
        var failed = AnnotationStrategy.ranked(List.of(
                new AnnotationStrategy.NamedAttempt("grabcut", () -> {
                    throw new IOException("invalid input");
                })));
        IOException failure = ((AnnotationStrategy.Failed) failed.outcome()).failure();
        assertEquals("invalid input", failure.getMessage());
    }

    @Test
    void everyAlgorithmCanIncludeOrDisableBoardDetection(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Imgproc.circle(photo, new Point(320, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(200, 140), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations("photo.jpg", 400, 300,
                List.of(new AnnotationData.PixelPoint(150, 100), new AnnotationData.PixelPoint(250, 100),
                        new AnnotationData.PixelPoint(250, 180), new AnnotationData.PixelPoint(150, 180)),
                List.of(new AnnotationData.PixelPoint(20, 20), new AnnotationData.PixelPoint(380, 20),
                        new AnnotationData.PixelPoint(380, 280), new AnnotationData.PixelPoint(20, 280)),
                null, null, null, List.of());
        DatasetAnnotationTool tool = new DatasetAnnotationTool();
        try {
            for (var algorithm : JigsawImageService.AnnotationAlgorithm.values()) {
                Path algorithmDirectory = outputDirectory.resolve(algorithm.name());
                var withoutBoard = tool.process(photo, selection, algorithmDirectory.resolve("none"),
                        algorithm, JigsawImageService.BoardAnnotationAlgorithm.NONE);
                var byDefault = tool.process(photo, selection, algorithmDirectory.resolve("default"), algorithm);
                var withBoard = tool.process(photo, selection, algorithmDirectory.resolve("threshold"),
                        algorithm, JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD);
                assertEquals("table", byDefault.boardAnnotationAlgorithm(), algorithm.name());
                assertTrue(byDefault.pieceCandidates().stream()
                        .noneMatch(candidate -> candidate.bounds().x() >= 170 && candidate.bounds().x() < 220),
                        algorithm.name());
                assertTrue(
                        withoutBoard.pieceCandidates().stream()
                                .noneMatch(candidate -> candidate.bounds().x() >= 170 && candidate.bounds().x() < 220),
                        algorithm.name());
                assertTrue(
                        withBoard.pieceCandidates().stream()
                                .anyMatch(candidate -> candidate.bounds().x() >= 170 && candidate.bounds().x() < 220),
                        algorithm.name());
                assertEquals(1, withBoard.pieceCandidates().stream()
                        .filter(candidate -> candidate.bounds().x() >= 170 && candidate.bounds().x() < 220).count(),
                        algorithm.name());
                assertEquals("threshold", withBoard.boardAnnotationAlgorithm());
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void findsPiecesInTheMiddleOfThePuzzleByDefault(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(600, 600, CvType.CV_8UC3, new Scalar(20, 30, 40));
        for (Point outside : new Point[]{new Point(80, 80), new Point(520, 80), new Point(80, 520),
                new Point(520, 520), new Point(300, 80)}) {
            Imgproc.circle(photo, outside, 15, new Scalar(255, 255, 255), Imgproc.FILLED);
        }
        Imgproc.circle(photo, new Point(300, 300), 15, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations("photo.jpg", 600, 600,
                List.of(new AnnotationData.PixelPoint(200, 200), new AnnotationData.PixelPoint(400, 200),
                        new AnnotationData.PixelPoint(400, 400), new AnnotationData.PixelPoint(200, 400)),
                List.of(new AnnotationData.PixelPoint(20, 20), new AnnotationData.PixelPoint(580, 20),
                        new AnnotationData.PixelPoint(580, 580), new AnnotationData.PixelPoint(20, 580)),
                null, null, null, List.of());
        try {
            var result = new DatasetAnnotationTool().process(photo, selection, outputDirectory,
                    JigsawImageService.AnnotationAlgorithm.THRESHOLD);

            assertEquals(1, result.pieceCandidates().stream()
                    .filter(candidate -> candidate.bounds().x() > 270 && candidate.bounds().x() < 300
                            && candidate.bounds().y() > 270 && candidate.bounds().y() < 300)
                    .count());
            Mat assembled = org.opencv.imgcodecs.Imgcodecs.imread(
                    outputDirectory.resolve("board-foreground-mask.png").toString(),
                    org.opencv.imgcodecs.Imgcodecs.IMREAD_GRAYSCALE);
            try {
                assertEquals(0, (int) assembled.get(assembled.rows() / 2, assembled.cols() / 2)[0],
                        "A loose piece inside the puzzle must not count as assembled");
            } finally {
                assembled.release();
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void excludesBoardPiecesWhenLooseRegionIsSeparate(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(600, 600, CvType.CV_8UC3, new Scalar(20, 30, 40));
        for (Point outside : new Point[]{new Point(80, 80), new Point(200, 80), new Point(80, 520),
                new Point(200, 520), new Point(150, 300)}) {
            Imgproc.circle(photo, outside, 15, new Scalar(255, 255, 255), Imgproc.FILLED);
        }
        Imgproc.circle(photo, new Point(400, 300), 15, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations("photo.jpg", 600, 600,
                List.of(new AnnotationData.PixelPoint(300, 200), new AnnotationData.PixelPoint(500, 200),
                        new AnnotationData.PixelPoint(500, 400), new AnnotationData.PixelPoint(300, 400)),
                List.of(new AnnotationData.PixelPoint(20, 20), new AnnotationData.PixelPoint(295, 20),
                        new AnnotationData.PixelPoint(295, 580), new AnnotationData.PixelPoint(20, 580)),
                null, null, null, List.of());
        try {
            var result = new DatasetAnnotationTool().process(photo, selection, outputDirectory,
                    JigsawImageService.AnnotationAlgorithm.THRESHOLD);
            assertEquals(5, result.pieceCandidates().size(), "All pieces inside the selected region are exported");
            assertEquals(0, result.pieceCandidates().stream()
                    .filter(candidate -> candidate.bounds().x() > 370 && candidate.bounds().x() < 400
                            && candidate.bounds().y() > 270 && candidate.bounds().y() < 300)
                    .count(), "The on-board piece is outside the selected region");
            var boardToWorkspace = result.coordinateMetadata().boardToWorkspace();
            for (Point corner : new Point[]{new Point(0, 0), new Point(199, 0),
                    new Point(199, 199), new Point(0, 199)}) {
                var mapped = boardToWorkspace.map(corner.x, corner.y);
                assertTrue(mapped.x() >= 0 && mapped.x() < boardToWorkspace.targetWidth()
                        && mapped.y() >= 0 && mapped.y() < boardToWorkspace.targetHeight(),
                        "The complete board must fit in the rectified workspace");
            }
            Mat board = OpenCvImages.readColor(outputDirectory.resolve("board-region.jpg"));
            try {
                assertEquals(200, board.cols());
                assertEquals(200, board.rows());
                assertTrue(board.get(100, 100)[0] > 200, "The separate board crop retains the on-board piece");
            } finally {
                board.release();
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void experimentalBoardMethodsReportSelectionAndUnavailableReference(@TempDir Path outputDirectory)
            throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Imgproc.circle(photo, new Point(320, 90), 20, new Scalar(255, 255, 255), Imgproc.FILLED);
        AnnotationData.Annotations selection = new AnnotationData.Annotations("photo.jpg", 400, 300,
                List.of(new AnnotationData.PixelPoint(150, 100), new AnnotationData.PixelPoint(250, 100),
                        new AnnotationData.PixelPoint(250, 180), new AnnotationData.PixelPoint(150, 180)),
                List.of(new AnnotationData.PixelPoint(20, 20), new AnnotationData.PixelPoint(380, 20),
                        new AnnotationData.PixelPoint(380, 280), new AnnotationData.PixelPoint(20, 280)),
                null, null, null, List.of());
        DatasetAnnotationTool tool = new DatasetAnnotationTool();
        try {
            var shadow = tool.process(photo, selection, outputDirectory.resolve("shadow"),
                    JigsawImageService.AnnotationAlgorithm.AUTO, JigsawImageService.BoardAnnotationAlgorithm.SHADOW);
            assertEquals("shadow", shadow.boardAnnotationAlgorithm());
            Path output = outputDirectory.resolve("reference");
            Files.createDirectories(output.resolve("pieces"));
            Path existing = output.resolve("pieces").resolve("piece-0001.png");
            Files.writeString(existing, "existing");
            IOException failure = assertThrows(IOException.class, () -> tool.process(photo, selection, output,
                    JigsawImageService.AnnotationAlgorithm.AUTO,
                    JigsawImageService.BoardAnnotationAlgorithm.REFERENCE));
            assertTrue(failure.getMessage().contains("Reference artwork selection is required"));
            assertEquals("existing", Files.readString(existing));
        } finally {
            photo.release();
        }
    }

    @Test
    void loadsExistingRegionCornersForTheSamePhoto(@TempDir Path outputDirectory) throws Exception {
        Path photo = outputDirectory.resolve("photo.jpg").toAbsolutePath();
        Path annotationsPath = outputDirectory.resolve("annotations.json");
        List<AnnotationData.PixelPoint> board = List.of(
                new AnnotationData.PixelPoint(10, 20),
                new AnnotationData.PixelPoint(90, 20),
                new AnnotationData.PixelPoint(90, 80),
                new AnnotationData.PixelPoint(10, 80));
        List<AnnotationData.PixelPoint> loose = List.of(
                new AnnotationData.PixelPoint(5, 5),
                new AnnotationData.PixelPoint(95, 5),
                new AnnotationData.PixelPoint(95, 95),
                new AnnotationData.PixelPoint(5, 95));
        AnnotationData.PixelBounds reference = new AnnotationData.PixelBounds(20, 30, 40, 25);
        List<AnnotationData.PixelPoint> referenceCorners = List.of(
                new AnnotationData.PixelPoint(20, 30),
                new AnnotationData.PixelPoint(59, 30),
                new AnnotationData.PixelPoint(55, 54),
                new AnnotationData.PixelPoint(20, 54));
        AnnotationData.Annotations saved = new AnnotationData.Annotations(
                photo.toString(), 100, 100, board, loose, reference, referenceCorners, null, List.of(),
                1, "runs/annotation-test", null);
        ObjectMapper json = new ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode legacyJson = json.valueToTree(saved);
        legacyJson.remove("referenceImage");
        legacyJson.remove("referenceCorners");
        json.writeValue(annotationsPath.toFile(), legacyJson);
        assertEquals(null, DatasetAnnotationTool.readAnnotations(annotationsPath).coordinateMetadata(),
                "Old annotation JSON without transform fields must remain readable.");

        DatasetAnnotationTool.InitialRegions legacy = DatasetAnnotationTool.loadExistingRegions(annotationsPath, photo,
                100, 100);
        assertEquals(new DatasetAnnotationTool.InitialRegions(board, loose, null, null), legacy);

        json.writeValue(annotationsPath.toFile(), saved);

        DatasetAnnotationTool.InitialRegions loaded = DatasetAnnotationTool.loadExistingRegions(annotationsPath, photo,
                100, 100);

        assertEquals(new DatasetAnnotationTool.InitialRegions(board, loose, reference, referenceCorners), loaded);
        assertThrows(java.io.IOException.class,
                () -> DatasetAnnotationTool.loadExistingRegions(annotationsPath, outputDirectory.resolve("other.jpg"),
                        100, 100));
    }

    @Test
    void excludesDetectedLoosePiecePolygonFromBoardTraceMask() {
        Mat foregroundMask = new Mat(60, 60, CvType.CV_8UC1, new Scalar(255));
        List<AnnotationData.PixelPoint> loosePiece = List.of(
                new AnnotationData.PixelPoint(40, 40),
                new AnnotationData.PixelPoint(50, 40),
                new AnnotationData.PixelPoint(50, 50),
                new AnnotationData.PixelPoint(40, 50));
        AnnotationData.PieceCandidateAnnotation candidate = new AnnotationData.PieceCandidateAnnotation(
                "piece-on-board",
                new AnnotationData.PixelBounds(40, 40, 11, 11),
                loosePiece,
                new AnnotationData.PixelBounds(0, 0, 11, 11),
                loosePiece,
                0.6,
                4,
                "piece.png",
                0);
        AnnotationData.PieceCandidateAnnotation outsideCandidate = new AnnotationData.PieceCandidateAnnotation(
                "piece-outside-board",
                new AnnotationData.PixelBounds(5, 5, 11, 11),
                List.of(
                        new AnnotationData.PixelPoint(5, 5),
                        new AnnotationData.PixelPoint(15, 5),
                        new AnnotationData.PixelPoint(15, 15),
                        new AnnotationData.PixelPoint(5, 15)),
                new AnnotationData.PixelBounds(0, 0, 11, 11),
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
            Mat confirmedMask = DatasetAnnotationImageStages.excludeLooseCandidatesFromBoardMask(
                    foregroundMask, List.of(candidate), Set.of(candidate.id()), boardCorners);
            try {
                assertEquals(0, (int) confirmedMask.get(25, 31)[0],
                        "The rim around a piece known to be loose must not split the empty cell");
                assertEquals(255, (int) confirmedMask.get(25, 40)[0]);
            } finally {
                confirmedMask.release();
            }
            Mat puzzleMask = DatasetAnnotationImageStages.excludeLooseCandidatesFromBoardMask(
                    foregroundMask, List.of(candidate, outsideCandidate), Set.of(), boardCorners);
            Mat board = new Mat(60, 60, CvType.CV_8UC3, new Scalar(150, 130, 110));
            try {
                assertEquals(0, (int) puzzleMask.get(25, 25)[0],
                        "The detected loose piece should be removed from the board trace mask");
                assertEquals(255, (int) puzzleMask.get(25, 31)[0]);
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
        AnnotationData.Annotations selection = new AnnotationData.Annotations(
                "photo.jpg",
                400,
                300,
                List.of(
                        new AnnotationData.PixelPoint(150, 100),
                        new AnnotationData.PixelPoint(250, 100),
                        new AnnotationData.PixelPoint(250, 180),
                        new AnnotationData.PixelPoint(150, 180)),
                List.of(
                        new AnnotationData.PixelPoint(10, 10),
                        new AnnotationData.PixelPoint(390, 10),
                        new AnnotationData.PixelPoint(390, 290),
                        new AnnotationData.PixelPoint(10, 290)),
                null,
                null,
                null,
                List.of());
        try {
            AnnotationData.Annotations annotations = new DatasetAnnotationTool()
                    .process(photo, selection, outputDirectory, JigsawImageService.AnnotationAlgorithm.GRABCUT,
                            JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD);

            assertEquals(400, annotations.coordinateMetadata().photoToWorkspace().sourceWidth());
            assertEquals(300, annotations.coordinateMetadata().photoToWorkspace().sourceHeight());
            assertTrue(annotations.coordinateMetadata().boardToWorkspaceScale() > 0);
            assertTrue(annotations.pieceCandidates().stream()
                    .allMatch(candidate -> candidate.canonicalToWorkspace() != null
                            && candidate.canonicalToWorkspace().similarityScale() > 0));
            var chosenCandidate = annotations.pieceCandidates().get(0);
            var canonicalToBoard = annotations.coordinateMetadata().cutoutToBoard(chosenCandidate);
            assertEquals(canonicalToBoard.similarityScale(),
                    annotations.coordinateMetadata().cutoutToBoardScale(chosenCandidate), 1e-9);
            var canonicalCenter = canonicalToBoard.map(
                    chosenCandidate.canonicalToWorkspace().sourceWidth() / 2.0,
                    chosenCandidate.canonicalToWorkspace().sourceHeight() / 2.0);
            var restoredCenter = canonicalToBoard.inverse().map(canonicalCenter.x(), canonicalCenter.y());
            assertEquals(chosenCandidate.canonicalToWorkspace().sourceWidth() / 2.0, restoredCenter.x(), 0.01);
            assertEquals(chosenCandidate.canonicalToWorkspace().sourceHeight() / 2.0, restoredCenter.y(), 0.01);
            var json = new ObjectMapper();
            AnnotationData.Annotations roundTrip = json.treeToValue(json.valueToTree(annotations),
                    AnnotationData.Annotations.class);
            assertEquals(annotations.coordinateMetadata(), roundTrip.coordinateMetadata());
            assertEquals(chosenCandidate.canonicalToWorkspace(),
                    roundTrip.pieceCandidates().get(0).canonicalToWorkspace());

            assertTrue(annotations.pieceCandidates().stream()
                    .anyMatch(candidate -> Math.abs(candidate.bounds().x() + candidate.bounds().width() / 2.0 - 200) < 5
                            && Math.abs(candidate.bounds().y() + candidate.bounds().height() / 2.0 - 140) < 5));
            assertTrue(annotations.pieceCandidates().stream().allMatch(candidate -> candidate.imageFile() != null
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
