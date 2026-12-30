package com.jigsaw.solver.cli.render;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.cli.render.DesktopSolveRenderer;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SolveRenderer;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.Videoio;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SolveAnimationTest {
    private enum Format { GIF, MP4 }

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void labelsPartialGifAndVideoEvenWithoutNewPlacements(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 320, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Path workspacePath = directory.resolve("workspace.png");
        try {
            OpenCvImages.writeImage(workspacePath, workspace);
            var summary = new AssemblySummary(false, 3, 1, 4, List.of("b", "c", "d"));
            var data = new JigsawImageService.SolveData(directory, workspacePath, null, 320, 80, 0, 0,
                    List.of(), 4, false, "PARTIAL PuzzleSolver assembly", List.of(), List.of(), summary);
            var geometry = new SolveRenderer.Geometry(directory, java.util.Optional.empty(),
                    List.of(), java.util.Optional.empty());
            for (Format format : Format.values()) {
                Path output = directory.resolve(format == Format.GIF ? "partial.gif" : "partial.mp4");
                new DesktopSolveRenderer().render(new SolveRenderer.Request(output, data,
                        JigsawImageService.SolveAlgorithm.PUZZLESOLVER, format == Format.GIF, geometry, message -> {}));
                if (format == Format.GIF) {
                    BufferedImage first = ImageIO.read(output.toFile());
                    assertPartialTitle(first, 1);
                    assertGifLabel(first, "1/4 assembled; 3 unresolved");
                } else {
                    VideoCapture capture = new VideoCapture(output.toString());
                    Mat first = new Mat();
                    try {
                        assertTrue(capture.read(first));
                        BufferedImage image = new BufferedImage(first.cols(), first.rows(), BufferedImage.TYPE_3BYTE_BGR);
                        first.get(0, 0, ((DataBufferByte) image.getRaster().getDataBuffer()).getData());
                        assertPartialTitle(image, 2);
                        assertVideoLabel(first, first.cols(),
                                "Algorithm: puzzlesolver  |  1/4 assembled; 3 unresolved",
                                "Algorithm: puzzlesolver");
                    } finally {
                        first.release();
                        capture.release();
                    }
                }
            }
        } finally {
            workspace.release();
        }
    }

    private static void assertPartialTitle(BufferedImage actual, int uiScale) {
        BufferedImage expected = new BufferedImage(actual.getWidth(), 42 * uiScale, BufferedImage.TYPE_INT_RGB);
        var graphics = expected.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13 * uiScale));
            graphics.drawString("PARTIAL assembly", 12 * uiScale, 19 * uiScale);
        } finally {
            graphics.dispose();
        }
        int pixels = 0;
        int matching = 0;
        for (int y = 0; y < 22 * uiScale; y++) {
            for (int x = 0; x < actual.getWidth(); x++) {
                if ((expected.getRGB(x, y) & 0xff) > 220) {
                    pixels++;
                    if ((actual.getRGB(x, y) & 0xff) > 160) {
                        matching++;
                    }
                }
            }
        }
        assertTrue(pixels > 0 && matching >= pixels * 0.9, "Encoded animation must visibly say PARTIAL assembly.");
    }

    @Test
    void generatedAndLegacyPiecesStartInTheirWorkspaceOrientation(@TempDir Path tempDir) throws Exception {
        BufferedImage artwork = new BufferedImage(192, 192, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < artwork.getHeight(); y++) {
            for (int x = 0; x < artwork.getWidth(); x++) {
                artwork.setRGB(x, y, (x % 64 < 32 ? Color.RED : Color.BLUE).getRGB());
            }
        }
        Path image = tempDir.resolve("art.png");
        ImageIO.write(artwork, "png", image.toFile());
        Path puzzle = tempDir.resolve("puzzle");
        var dataset = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 8, image, 89));
        assertEquals(1, dataset.placements().size());
        var placement = dataset.placements().get(0);
        assertTrue(Math.abs(placement.rotationDegrees()) > 1, "The fixture must exercise a rotated piece.");

        ObjectMapper json = new ObjectMapper();
        Path annotationsFile = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) json.readTree(annotationsFile.toFile());
        ObjectNode candidate = (ObjectNode) annotations.withArray("pieceCandidates").get(0);
        Path artifacts = puzzle.resolve(annotations.path("artifactDirectory").asText());
        BufferedImage workspace = ImageIO.read(artifacts.resolve("loose-pieces-rectified.jpg").toFile());
        BufferedImage cutout = ImageIO.read(artifacts.resolve(candidate.path("imageFile").asText()).toFile());

        BufferedImage sourceSprite = new BufferedImage(workspace.getWidth(), workspace.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = sourceSprite.createGraphics();
        try {
            graphics.translate(placement.workspaceX() + cutout.getWidth() / 2.0,
                    placement.workspaceY() + cutout.getHeight() / 2.0);
            graphics.rotate(Math.toRadians(candidate.path("canonicalRotationDegrees").asDouble()));
            graphics.drawImage(cutout, -cutout.getWidth() / 2, -cutout.getHeight() / 2, null);
        } finally {
            graphics.dispose();
        }
        assertWorkspaceColorsMatch(workspace, sourceSprite, placement, 0, 0);

        var service = new JigsawImageService(message -> { }, stage -> { }, request -> {
            assertEquals(0, request.geometry().pieces().get(0).canonicalRotationDegrees());
            assertTrue(request.geometry().synthetic());
            // Use ground truth so this renderer test does not depend on heuristic solver accuracy.
            var data = request.result();
            var original = data.suggestions().get(0);
            int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
            int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
            int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
            int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
            int left = cutout.getWidth(), right = -1, top = cutout.getHeight(), bottom = -1;
            for (int y = 0; y < cutout.getHeight(); y++) {
                for (int x = 0; x < cutout.getWidth(); x++) {
                    if ((cutout.getRGB(x, y) >>> 24) > 8) {
                        left = Math.min(left, x);
                        right = Math.max(right, x);
                        top = Math.min(top, y);
                        bottom = Math.max(bottom, y);
                    }
                }
            }
            double dx = (left + right + 1 - cutout.getWidth()) / 2.0;
            double dy = (top + bottom + 1 - cutout.getHeight()) / 2.0;
            double angle = -Math.toRadians(Math.floorMod(-placement.rotationDegrees(), 360));
            double targetX = (minX + maxX + 1) / 2.0 + Math.cos(angle) * dx - Math.sin(angle) * dy;
            double targetY = (minY + maxY + 1) / 2.0 + Math.sin(angle) * dx + Math.cos(angle) * dy;
            var exact = new JigsawImageService.SlotMatch(original.slotId(), original.pieceId(),
                    Math.floorMod(-placement.rotationDegrees(), 360), original.shapeOverlap(),
                    original.outsideSlotFraction(), original.colorSimilarity(), original.score(), original.rank(),
                    original.slotMargin(), original.globallyAssigned(), targetX, targetY, false, original.eligible());
            var expected = new JigsawImageService.SolveData(data.annotationDirectory(), data.workspaceImage(),
                    data.referenceImage(), data.workspaceWidth(), data.workspaceHeight(), data.referenceWidth(),
                    data.referenceHeight(), data.detectedPieces(), data.slotCount(), data.colorAvailable(), data.note(),
                    List.of(exact), List.of(exact), data.assembly());
            new DesktopSolveRenderer().render(new SolveRenderer.Request(request.output(), expected,
                    request.algorithm(), request.gif(), request.geometry(), request.progress()));
        });
        var options = new JigsawImageService.SolveOptions(null, true, false, 0, 0);
        var freshSolve = service.solve(puzzle, options, true);
        assertEquals(1, freshSolve.suggestionCount());
        assertWorkspaceColorsMatch(workspace, ImageIO.read(freshSolve.animation().toFile()), placement, 12, 42);
        assertGeneratedGapFilled(artifacts, freshSolve.animation());

        candidate.put("canonicalRotationDegrees", placement.rotationDegrees());
        json.writeValue(annotationsFile.toFile(), annotations);
        var legacySolve = service.solve(puzzle, options, true);
        assertEquals(1, legacySolve.suggestionCount());
        assertWorkspaceColorsMatch(workspace, ImageIO.read(legacySolve.animation().toFile()), placement, 12, 42);
        assertGeneratedGapFilled(artifacts, legacySolve.animation());
        assertEquals(placement.rotationDegrees(),
                json.readTree(annotationsFile.toFile()).path("pieceCandidates").get(0)
                        .path("canonicalRotationDegrees").asDouble());
    }

    private static void assertGeneratedGapFilled(Path artifacts, Path animation) throws Exception {
        BufferedImage board = ImageIO.read(artifacts.resolve("board-region-background-removed.png").toFile());
        BufferedImage finalFrame;
        try (var stream = ImageIO.createImageInputStream(animation.toFile())) {
            var reader = ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream);
                finalFrame = reader.read(reader.getNumImages(true) - 1);
            } finally {
                reader.dispose();
            }
        }
        int gapPixels = 0;
        int filledPixels = 0;
        for (int y = 0; y < board.getHeight(); y++) {
            for (int x = 0; x < board.getWidth(); x++) {
                if ((board.getRGB(x, y) >>> 24) != 0) {
                    continue;
                }
                gapPixels++;
                Color pixel = new Color(finalFrame.getRGB(x + 24, y + 54));
                if (Math.abs(pixel.getRed() - pixel.getBlue()) > 150) {
                    filledPixels++;
                }
            }
        }
        assertTrue(gapPixels > 300);
        assertTrue(filledPixels >= gapPixels * 0.9,
                "The full-size piece should fill its generated gap: " + filledPixels + "/" + gapPixels);
    }

    private static void assertWorkspaceColorsMatch(BufferedImage workspace, BufferedImage rendered,
            SyntheticPuzzle.Placement placement, int offsetX, int offsetY) {
        int samples = 0;
        int matches = 0;
        for (int y = placement.workspaceY(); y < placement.workspaceY() + 160; y++) {
            for (int x = placement.workspaceX(); x < placement.workspaceX() + 160; x++) {
                Color expected = new Color(workspace.getRGB(x, y));
                if (Math.abs(expected.getRed() - expected.getBlue()) < 150) {
                    continue;
                }
                Color actual = new Color(rendered.getRGB(x + offsetX, y + offsetY));
                samples++;
                if ((expected.getRed() > expected.getBlue()) == (actual.getRed() > actual.getBlue())
                        && Math.abs(actual.getRed() - actual.getBlue()) > 80) {
                    matches++;
                }
            }
        }
        assertTrue(samples > 300, "The generated piece must contain enough colored pixels.");
        assertTrue(matches >= samples * 0.9,
                "The source sprite must match the workspace orientation: " + matches + "/" + samples);
    }

    @Test
    void showsTheCurrentMatchScoreInGifAndVideo(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(100, 400, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(100, 200, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = new Mat(20, 20, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        Mat originalSlot = workspace.submat(new Rect(160, 10, 20, 20));
        Mat originalPiece = workspace.submat(new Rect(70, 10, 20, 20));
        originalSlot.setTo(new Scalar(0, 220, 0));
        originalPiece.setTo(new Scalar(220, 40, 20));
        originalSlot.release();
        originalPiece.release();
        Point[] firstPoints = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        Point[] secondPoints = {new Point(70, 10), new Point(89, 10), new Point(89, 29), new Point(70, 29)};
        Point[] secondGap = {new Point(40, 10), new Point(59, 10), new Point(59, 29), new Point(40, 29)};
        PieceCandidate first = new PieceCandidate(
                new PuzzlePiece("first", new NormalizedBounds(0.025, 0.1, 0.05, 0.2), 4, 1),
                new MatOfPoint(firstPoints), new Rect(10, 10, 20, 20));
        PieceCandidate second = new PieceCandidate(
                new PuzzlePiece("second", new NormalizedBounds(0.175, 0.1, 0.05, 0.2), 4, 1),
                new MatOfPoint(secondPoints), new Rect(70, 10, 20, 20));
        var firstBounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var secondBounds = new AnnotationData.PixelBounds(70, 10, 20, 20);
        var annotations = List.of(
                new AnnotationData.PieceCandidateAnnotation(
                        "first", firstBounds, List.of(), firstBounds, List.of(), 1, 4, "first.png", 0),
                new AnnotationData.PieceCandidateAnnotation(
                        "second", secondBounds, List.of(), secondBounds, List.of(), 1, 4, "second.png", 0));
        var gaps = List.of(
                new BoardPieceTracer.BoundaryTrace(secondGap, new Rect(40, 10, 20, 20), 1),
                new BoardPieceTracer.BoundaryTrace(firstPoints, new Rect(10, 10, 20, 20), 1));
        var matches = List.of(
                new BoardSlotMatch("slot-0002", "first", 0, 1, 0, 1.0, 0.27, 1, 1, true),
                new BoardSlotMatch("slot-0001", "second", 0, 1, 0, 1.0, 0.83, 1, 1, true));
        var mapping = new PerspectiveCropper.WorkspaceMapping(150, 0, 1);
        var size = new AnnotationData.EstimatedPieceSize(20, 20);
        try {
            Path gif = directory.resolve("scores.gif");
            writeAnimation(gif, workspace, board, gaps, mapping, size, size,
                    List.of(first, second), annotations, Map.of("first", canonical, "second", canonical), matches);
            try (var stream = ImageIO.createImageInputStream(gif.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    assertGifLabel(reader.read(0), "Match score: 0.27");
                    assertGifLabel(reader.read(1), "Match score: 0.27");
                    assertGifLabel(reader.read(2), "Match score: 0.83");
                } finally {
                    reader.dispose();
                }
            }
            Path video = directory.resolve("scores.mp4");
            writeAnimation(video, workspace, board, gaps, mapping, size, size,
                    List.of(first, second), annotations, Map.of("first", canonical, "second", canonical),
                    matches, Format.MP4, JigsawImageService.SolveAlgorithm.BEST_BUDDY);
            VideoCapture capture = new VideoCapture(video.toString());
            Mat frame = new Mat();
            Mat firstLabel = null;
            try {
                assertTrue(capture.isOpened());
                for (int index = 0; index <= 2; index++) {
                    assertTrue(capture.read(frame), "Missing video frame " + index);
                    if (index == 0) {
                        Mat region = frame.submat(new Rect(0, 46, 448, 32));
                        firstLabel = region.clone();
                        region.release();
                        assertVideoLabel(frame, 448, "Algorithm: best-buddy  |  Match score: 0.27",
                                "Algorithm: genetic  |  Match score: 0.27");
                        Mat closeup = frame.colRange(448, 896);
                        try {
                            assertVideoLabel(closeup, 448, "Algorithm: best-buddy  |  Match score: 0.27",
                                    "Algorithm: genetic  |  Match score: 0.27");
                        } finally {
                            closeup.release();
                        }
                    }
                    if (index == 2) {
                        assertVideoLabel(frame, 448, "Algorithm: best-buddy  |  Match score: 0.83",
                                "Algorithm: genetic  |  Match score: 0.83");
                        double[] previousSlot = frame.get(134, 448 + 182);
                        assertTrue(previousSlot[1] > 160 && previousSlot[2] < 100,
                                "The next close-up must show the original slot, not the previous suggestion");
                        double[] sourceAfterMoving = frame.get(134, 448 + 54);
                        assertTrue(sourceAfterMoving[0] < 130 && sourceAfterMoving[2] < 130,
                                "The source should be cleared as the piece moves");
                    }
                }
                Mat secondLabel = frame.submat(new Rect(0, 46, 448, 32));
                try {
                    assertTrue(Core.norm(firstLabel, secondLabel, Core.NORM_L1) > 1000,
                            "The video score should change for the second piece");
                } finally {
                    secondLabel.release();
                }
            } finally {
                if (firstLabel != null) {
                    firstLabel.release();
                }
                frame.release();
                capture.release();
            }
        } finally {
            first.close();
            second.close();
            canonical.release();
            board.release();
            workspace.release();
        }
    }

    private static void assertVideoLabel(Mat frame, int panelWidth, String expectedText, String otherText) {
        Mat actual = frame.submat(new Rect(0, 46, panelWidth, 32));
        Mat expected = videoLabel(panelWidth, expectedText);
        Mat other = videoLabel(panelWidth, otherText);
        try {
            double expectedError = Core.norm(actual, expected, Core.NORM_L1);
            assertTrue(expectedError < Core.norm(actual, other, Core.NORM_L1),
                    "The encoded frame should show " + expectedText);
        } finally {
            actual.release();
            expected.release();
            other.release();
        }
    }

    private static Mat videoLabel(int width, String text) {
        BufferedImage image = new BufferedImage(width, 32, BufferedImage.TYPE_3BYTE_BGR);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(32, 32, 32));
            graphics.fillRect(0, 0, width, 32);
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
            int textWidth = graphics.getFontMetrics().stringWidth(text);
            if (textWidth > width - 48) {
                graphics.setFont(graphics.getFont().deriveFont(22f * (width - 48) / textWidth));
            }
            graphics.drawString(text, 24, 24);
        } finally {
            graphics.dispose();
        }
        Mat result = new Mat(32, width, CvType.CV_8UC3);
        result.put(0, 0, ((DataBufferByte) image.getRaster().getDataBuffer()).getData());
        return result;
    }

    private static void assertGifLabel(BufferedImage actual, String label) {
        BufferedImage expected = new BufferedImage(actual.getWidth(), 42, BufferedImage.TYPE_INT_RGB);
        var graphics = expected.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            graphics.drawString(label, 12, 35);
        } finally {
            graphics.dispose();
        }
        for (int y = 24; y < 40; y++) {
            for (int x = 12; x < 160; x++) {
                boolean expectedText = (expected.getRGB(x, y) & 0xff) > 200;
                boolean actualText = (actual.getRGB(x, y) & 0xff) > 200;
                assertEquals(expectedText, actualText, "Score label pixel at " + x + "," + y);
            }
        }
    }

    @Test
    void movesSuggestedPieceFromWorkspaceToBoard(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat slotMarker = workspace.submat(new Rect(129, 17, 7, 7));
        slotMarker.setTo(new Scalar(0, 220, 0));
        slotMarker.release();
        Mat board = new Mat(80, 60, CvType.CV_8UC3, new Scalar(20, 100, 20));
        Mat canonical = new Mat(20, 20, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        Point[] points = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.125, 0.2, 0.25), 4, 1),
                new MatOfPoint(points), new Rect(10, 10, 20, 20));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 0);
        var gap = new BoardPieceTracer.BoundaryTrace(points, new Rect(10, 10, 20, 20), 1);
        var match = new BoardSlotMatch("slot-0001", "piece-1", 0, 1, 0, 1.0, 1, 1, 1, true);
        Path output = directory.resolve("animation.gif");
        try {
            writeAnimation(output, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1),
                    new AnnotationData.EstimatedPieceSize(20, 20),
                    new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                    List.of(annotation), Map.of("piece-1", canonical), List.of(match));
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    assertEquals(2, reader.getNumImages(true));
                    var first = reader.read(0);
                    var last = reader.read(1);
                    assertEquals(254, first.getWidth());
                    assertTrue(new Color(first.getRGB(32, 62)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(144, 62)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(32, 65)).getRed() < 150);
                    assertTrue(new Color(last.getRGB(88, 68)).getRed() < 150);
                } finally {
                    reader.dispose();
                }
            }
            Path video = directory.resolve("animation.mp4");
            writeAnimation(video, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1),
                    new AnnotationData.EstimatedPieceSize(20, 20),
                    new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                    List.of(annotation), Map.of("piece-1", canonical), List.of(match), Format.MP4);
            VideoCapture capture = new VideoCapture(video.toString());
            Mat decoded = new Mat();
            try {
                assertTrue(capture.isOpened());
                assertEquals(560, (int) capture.get(Videoio.CAP_PROP_FRAME_WIDTH));
                assertEquals(188, (int) capture.get(Videoio.CAP_PROP_FRAME_HEIGHT));
                assertEquals(15, capture.get(Videoio.CAP_PROP_FPS), 0.01);
                assertEquals(2, (int) capture.get(Videoio.CAP_PROP_FRAME_COUNT));
                for (int index = 0; index < 2; index++) {
                    assertTrue(capture.read(decoded), "Missing video frame " + index);
                    {
                        int x = index == 0 ? 44 : 156;
                        double[] color = decoded.get(107, x);
                        assertTrue(color[2] > 170 && color[1] < 100,
                                "Piece is not at the expected position in frame " + index
                                        + ": " + java.util.Arrays.toString(color));
                    }
                    if (index == 1) {
                        double[] trail = decoded.get(104, 100);
                        assertTrue(trail[2] > trail[1] + 60, "Missing placement trail in frame " + index);
                    }
                    if (index == 1) {
                        double[] closeupBackground = decoded.get(124, 280 + 98);
                        assertTrue(Math.abs(closeupBackground[2] - closeupBackground[1]) < 30,
                                "The placement close-up must not show the overview's connecting line");
                    }
                    {
                        double[] center = decoded.get(124, 280 + 139);
                        assertTrue(index == 0 ? center[1] > 160 && center[2] < 100
                                        : center[2] > 170 && center[1] < 100,
                                "Close-up should stay beside the overview at frame " + index);
                    }
                    if (index == 1) {
                        boolean lightOutline = false;
                        for (int y = 110; y <= 138; y++) {
                            for (int x = 280 + 125; x <= 280 + 153; x++) {
                                double[] color = decoded.get(y, x);
                                lightOutline |= color[0] > 130 && color[1] > 130 && color[2] > 130;
                            }
                        }
                        assertTrue(lightOutline, "The placed piece should have a light outline");
                    }
                }
                assertTrue(decoded.get(107, 44)[2] < 150);
            } finally {
                decoded.release();
                capture.release();
            }
            Path legacyOutput = directory.resolve("legacy.gif");
            writeAnimation(legacyOutput, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1),
                    new AnnotationData.EstimatedPieceSize(20, 20), null, List.of(candidate),
                    List.of(annotation), Map.of(), List.of(match));
            try (var stream = ImageIO.createImageInputStream(legacyOutput.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    assertTrue(new Color(reader.read(1).getRGB(144, 62)).getRed() > 60);
                } finally {
                    reader.dispose();
                }
            }
            var error = assertThrows(java.io.IOException.class, () -> writeAnimation(
                    directory.resolve("outside.gif"), workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(220, 10, 1),
                    new AnnotationData.EstimatedPieceSize(40, 40),
                    new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                    List.of(annotation), Map.of("piece-1", canonical), List.of(match)));
            assertTrue(error.getMessage().contains("outside the saved workspace"));
        } finally {
            workspace.release();
            board.release();
            canonical.release();
            candidate.close();
        }
    }

    @Test
    void flipsTheDisplayedBackWhileMovingToTheSuggestedPosition(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(80, 60, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = new Mat(20, 20, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        Mat right = canonical.submat(new Rect(10, 0, 10, 20));
        right.setTo(new Scalar(0, 220, 0, 255));
        right.release();
        Point[] points = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.125, 0.2, 0.25), 4, 1),
                new MatOfPoint(points), new Rect(10, 10, 20, 20));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 0);
        var gap = new BoardPieceTracer.BoundaryTrace(points, new Rect(10, 10, 20, 20), 1);
        var match = new BoardSlotMatch(
                "slot-0001", "piece-1", 0, 1, 0, null, 1, 1, 1, true, true);
        try {
            Path output = directory.resolve("flip.gif");
            var size = new AnnotationData.EstimatedPieceSize(20, 20);
            writeAnimation(output, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1), size, size,
                    List.of(candidate), List.of(annotation), Map.of("piece-1", canonical), List.of(match));
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    var first = reader.read(0);
                    var last = reader.read(reader.getNumImages(true) - 1);
                    assertTrue(new Color(first.getRGB(27, 62)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(149, 62)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(139, 62)).getGreen() > 150);
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            candidate.close();
            canonical.release();
            workspace.release();
            board.release();
        }
    }

    @Test
    void noSuggestionsVideoKeepsHighResolutionWithin1080p(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(1800, 3000, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Path output = directory.resolve("empty.mp4");
        try {
            writeAnimation(output, workspace, null, List.of(), null, null, null,
                    List.of(), List.of(), Map.of(), List.of(), Format.MP4);
            VideoCapture capture = new VideoCapture(output.toString());
            Mat decoded = new Mat();
            try {
                assertTrue(capture.isOpened());
                assertTrue(capture.read(decoded));
                assertVideoLabel(decoded, 1668, "Algorithm: genetic", "Algorithm: best-buddy");
                assertEquals(1668, decoded.cols());
                assertEquals(1080, decoded.rows());
                assertEquals(15, capture.get(Videoio.CAP_PROP_FPS), 0.01);
                assertEquals(1, (int) capture.get(Videoio.CAP_PROP_FRAME_COUNT));
            } finally {
                decoded.release();
                capture.release();
            }
        } finally {
            workspace.release();
        }
    }

    @Test
    void sideBySideVideoStaysWithin1080p(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(1000, 2000, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(1000, 1000, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Point[] points = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece", new NormalizedBounds(0.005, 0.01, 0.01, 0.02), 4, 1),
                new MatOfPoint(points), new Rect(10, 10, 20, 20));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 0);
        var gap = new BoardPieceTracer.BoundaryTrace(points, new Rect(10, 10, 20, 20), 1);
        var match = new BoardSlotMatch("slot-0001", "piece", 0, 1, 0, 1.0, 1, 1, 1, true);
        try {
            Path video = directory.resolve("large.mp4");
            var size = new AnnotationData.EstimatedPieceSize(20, 20);
            writeAnimation(video, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(1000, 0, 1), size, size,
                    List.of(candidate), List.of(annotation), Map.of(), List.of(match), Format.MP4);
            VideoCapture capture = new VideoCapture(video.toString());
            try {
                assertTrue(capture.isOpened());
                assertEquals(1920, (int) capture.get(Videoio.CAP_PROP_FRAME_WIDTH));
                assertEquals(522, (int) capture.get(Videoio.CAP_PROP_FRAME_HEIGHT));
            } finally {
                capture.release();
            }
        } finally {
            candidate.close();
            board.release();
            workspace.release();
        }
    }

    @Test
    void failedVideoReplacementKeepsExistingOutput(@TempDir Path directory) throws Exception {
        Path output = java.nio.file.Files.createDirectory(directory.resolve("existing.mp4"));
        Path existing = java.nio.file.Files.writeString(output.resolve("keep.txt"), "keep");
        Mat workspace = new Mat(60, 100, CvType.CV_8UC3, new Scalar(80, 80, 80));
        try {
            assertThrows(java.io.IOException.class, () -> writeAnimation(
                    output, workspace, null, List.of(), null, null, null,
                    List.of(), List.of(), Map.of(), List.of(), Format.MP4));
            assertEquals("keep", java.nio.file.Files.readString(existing));
            try (var files = java.nio.file.Files.list(directory)) {
                assertEquals(List.of(output), files.toList());
            }
        } finally {
            workspace.release();
        }
    }

    @Test
    void mapsScaledBoardAndNativeResolutionCutoutIntoWorkspace(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(100, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(120, 160, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = new Mat(40, 40, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        Point[] source = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        Point[] target = {new Point(20, 20), new Point(59, 20), new Point(59, 59), new Point(20, 59)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.1, 0.2, 0.2), 4, 1),
                new MatOfPoint(source), new Rect(10, 10, 20, 20));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 0);
        var gap = new BoardPieceTracer.BoundaryTrace(target, new Rect(20, 20, 40, 40), 1);
        var match = new BoardSlotMatch("slot-0001", "piece-1", 0, 1, 0, 1.0, 1, 1, 1, true);
        Path output = directory.resolve("scaled.gif");
        try {
            writeAnimation(output, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(90, 10, 0.5),
                    new AnnotationData.EstimatedPieceSize(40, 40),
                    new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                    List.of(annotation), Map.of("piece-1", canonical), List.of(match));
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    var first = reader.read(0);
                    var last = reader.read(1);
                    assertEquals(254, first.getWidth());
                    assertTrue(new Color(first.getRGB(39, 64)).getRed() > 200);
                    assertTrue(new Color(first.getRGB(45, 64)).getRed() < 150);
                    assertTrue(new Color(last.getRGB(126, 75)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(138, 76)).getRed() < 150);
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            candidate.close();
            canonical.release();
            board.release();
            workspace.release();
        }
    }

    @Test
    void preservesSourceSizeForRotatedCanonicalCutout(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(80, 60, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = Mat.zeros(28, 28, CvType.CV_8UC4);
        MatOfPoint diamond = new MatOfPoint(new Point(14, 0), new Point(27, 14),
                new Point(14, 27), new Point(0, 14));
        org.opencv.imgproc.Imgproc.fillPoly(canonical, List.of(diamond), new Scalar(0, 0, 240, 255));
        Point[] points = {new Point(10, 10), new Point(29, 10), new Point(29, 29), new Point(10, 29)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.125, 0.2, 0.25), 4, 1),
                new MatOfPoint(points), new Rect(10, 10, 20, 20));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 45);
        var gap = new BoardPieceTracer.BoundaryTrace(points, new Rect(10, 10, 20, 20), 1);
        var match = new BoardSlotMatch("slot-0001", "piece-1", 0, 1, 0, 1.0, 1, 1, 1, true);
        try {
            Path output = directory.resolve("rotated-source.gif");
            var size = new AnnotationData.EstimatedPieceSize(20, 20);
            writeAnimation(output, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1), size, size,
                    List.of(candidate), List.of(annotation), Map.of("piece-1", canonical), List.of(match));
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    assertTrue(new Color(reader.read(0).getRGB(39, 62)).getRed() > 200);
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            candidate.close();
            diamond.release();
            canonical.release();
            board.release();
            workspace.release();
        }
    }

    @Test
    void restoresSourceRotationAndAppliesSuggestedRotation(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(80, 60, CvType.CV_8UC3, new Scalar(20, 100, 20));
        Mat canonical = new Mat(20, 10, CvType.CV_8UC4, new Scalar(240, 0, 0, 255));
        Mat upper = canonical.submat(new Rect(0, 0, 10, 10));
        upper.setTo(new Scalar(0, 0, 240, 255));
        upper.release();
        Point[] points = {new Point(10, 10), new Point(29, 10), new Point(29, 19), new Point(10, 19)};
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.125, 0.2, 0.125), 4, 1),
                new MatOfPoint(points), new Rect(10, 10, 20, 10));
        var bounds = new AnnotationData.PixelBounds(10, 10, 20, 10);
        var annotation = new AnnotationData.PieceCandidateAnnotation(
                "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 90);
        var gap = new BoardPieceTracer.BoundaryTrace(points, new Rect(10, 10, 20, 10), 1);
        var match = new BoardSlotMatch("slot-0001", "piece-1", 90, 1, 0, 1.0, 1, 1, 1, true);
        Path output = directory.resolve("rotation.gif");
        try {
            writeAnimation(output, workspace, board, List.of(gap),
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1),
                    new AnnotationData.EstimatedPieceSize(20, 20),
                    new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                    List.of(annotation), Map.of("piece-1", canonical), List.of(match));
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    var first = reader.read(0);
                    var last = reader.read(1);
                    assertTrue(new Color(first.getRGB(37, 57)).getRed() > 200);
                    assertTrue(new Color(first.getRGB(27, 57)).getBlue() > 200);
                    assertTrue(new Color(last.getRGB(139, 57)).getRed() > 200);
                    assertTrue(new Color(last.getRGB(149, 57)).getBlue() > 200);
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            workspace.release();
            board.release();
            canonical.release();
            candidate.close();
        }
    }

    @Test
    void oversizedGapsDoNotEnlargePiecesBeyondBoardSize(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(100, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(100, 100, CvType.CV_8UC3, new Scalar(20, 100, 20));
        Point[] gapPoints = {new Point(10, 10), new Point(89, 10), new Point(89, 89), new Point(10, 89)};
        var gap = new BoardPieceTracer.BoundaryTrace(gapPoints, new Rect(10, 10, 80, 80), 1);
        try {
            for (int size : List.of(10, 20, 40)) {
                Mat canonical = new Mat(size, size, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
                Point[] sourcePoints = {new Point(10, 10), new Point(10 + size - 1, 10),
                        new Point(10 + size - 1, 10 + size - 1), new Point(10, 10 + size - 1)};
                PieceCandidate candidate = new PieceCandidate(
                        new PuzzlePiece("piece-1", new NormalizedBounds(0.1, 0.1, size / 100.0, size / 100.0),
                                4, 1), new MatOfPoint(sourcePoints), new Rect(10, 10, size, size));
                var bounds = new AnnotationData.PixelBounds(10, 10, size, size);
                var annotation = new AnnotationData.PieceCandidateAnnotation(
                        "piece-1", bounds, List.of(), bounds, List.of(), 1, 4, "piece.png", 0);
                var match = new BoardSlotMatch(
                        "slot-0001", "piece-1", size == 40 ? 45 : 0, 1, 0, 1.0, 1, 1, 1, true);
                Path output = directory.resolve("oversized-" + size + ".gif");
                try {
                    writeAnimation(output, workspace, board, List.of(gap),
                            new PerspectiveCropper.WorkspaceMapping(112, 0, 1),
                            new AnnotationData.EstimatedPieceSize(20, 20),
                            new AnnotationData.EstimatedPieceSize(size == 10 ? 10 : 20,
                                    size == 10 ? 10 : 20), List.of(candidate),
                            List.of(annotation), Map.of("piece-1", canonical), List.of(match));
                    try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                        var reader = ImageIO.getImageReaders(stream).next();
                        try {
                            reader.setInput(stream);
                            var last = reader.read(1);
                            assertTrue(new Color(last.getRGB(182, 92)).getRed() > 200);
                            assertTrue(new Color(last.getRGB(188, 92)).getRed() < 150);
                            if (size <= 20) {
                                assertTrue(new Color(last.getRGB(185, 92)).getRed() < 150);
                            }
                        } finally {
                            reader.dispose();
                        }
                    }
                } finally {
                    canonical.release();
                    candidate.close();
                }
            }
        } finally {
            workspace.release();
            board.release();
        }
    }

    @Test
    void connectsAndOutlinesEachMatchInDistinctColors(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(100, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(100, 100, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = new Mat(20, 20, CvType.CV_8UC4, new Scalar(80, 80, 80, 255));
        List<PieceCandidate> candidates = new java.util.ArrayList<>();
        List<AnnotationData.PieceCandidateAnnotation> annotations = new java.util.ArrayList<>();
        List<BoardPieceTracer.BoundaryTrace> gaps = new java.util.ArrayList<>();
        List<BoardSlotMatch> matches = new java.util.ArrayList<>();
        try {
            for (int index = 0; index < 2; index++) {
                int x = 10 + index * 50;
                String id = "piece-" + index;
                Point[] source = {new Point(x, 10), new Point(x + 19, 10),
                        new Point(x + 19, 29), new Point(x, 29)};
                Point[] target = {new Point(x, 55), new Point(x + 19, 55),
                        new Point(x + 19, 74), new Point(x, 74)};
                candidates.add(new PieceCandidate(
                        new PuzzlePiece(id, new NormalizedBounds(x / 100.0, 0.1, 0.2, 0.2), 4, 1),
                        new MatOfPoint(source), new Rect(x, 10, 20, 20)));
                var bounds = new AnnotationData.PixelBounds(x, 10, 20, 20);
                annotations.add(new AnnotationData.PieceCandidateAnnotation(
                        id, bounds, List.of(), bounds, List.of(), 1, 4, id + ".png", 0));
                gaps.add(new BoardPieceTracer.BoundaryTrace(target, new Rect(x, 55, 20, 20), 1));
                matches.add(new BoardSlotMatch(String.format("slot-%04d", index + 1),
                        id, 0, 1, 0, 1.0, 1, 1, 1, true));
            }
            Path output = directory.resolve("outlines.gif");
            var size = new AnnotationData.EstimatedPieceSize(20, 20);
            writeAnimation(output, workspace, board, gaps,
                    new PerspectiveCropper.WorkspaceMapping(112, 0, 1), size, size, candidates, annotations,
                    Map.of("piece-0", canonical, "piece-1", canonical), matches);
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    var completed = reader.read(2);
                    int firstColor = completed.getRGB(31, 52);
                    int secondColor = completed.getRGB(81, 52);
                    assertTrue(firstColor != secondColor);
                    for (int frameIndex : List.of(0, 1, 2)) {
                        var frame = reader.read(frameIndex);
                        int first = frame.getRGB(31, 52);
                        int second = frame.getRGB(81, 52);
                        assertEquals(frameIndex == 0 ? new Color(80, 80, 80).getRGB() : firstColor, first);
                        assertEquals(frameIndex < 2 ? new Color(80, 80, 80).getRGB() : secondColor, second);
                        if (frameIndex > 0) {
                            assertEquals(first, frame.getRGB(143, 97));
                        }
                        if (frameIndex >= 2) {
                            assertEquals(second, frame.getRGB(193, 97));
                        } else {
                            assertEquals(new Color(80, 80, 80).getRGB(), frame.getRGB(193, 97));
                        }
                        if (frameIndex == 0) {
                            assertTrue(firstColor != frame.getRGB(88, 84) && firstColor != frame.getRGB(88, 85));
                            assertTrue(secondColor != frame.getRGB(138, 84) && secondColor != frame.getRGB(138, 85));
                        } else {
                            assertTrue(first == frame.getRGB(88, 84) || first == frame.getRGB(88, 85));
                            if (frameIndex == 1) {
                                assertTrue(secondColor != frame.getRGB(138, 84)
                                        && secondColor != frame.getRGB(138, 85));
                            } else {
                                assertTrue(second == frame.getRGB(138, 84) || second == frame.getRGB(138, 85));
                            }
                        }
                    }
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            canonical.release();
            workspace.release();
            board.release();
        }
    }

    @Test
    void keepsOutlineColorsDistinctForMultipleMatches(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(105, 400, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat board = new Mat(105, 190, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat canonical = new Mat(12, 12, CvType.CV_8UC4, new Scalar(80, 80, 80, 255));
        List<PieceCandidate> candidates = new java.util.ArrayList<>();
        List<AnnotationData.PieceCandidateAnnotation> annotations = new java.util.ArrayList<>();
        List<BoardPieceTracer.BoundaryTrace> gaps = new java.util.ArrayList<>();
        List<BoardSlotMatch> matches = new java.util.ArrayList<>();
        Map<String, Mat> canonicalPieces = new java.util.HashMap<>();
        try {
            for (int index = 0; index < 26; index++) {
                int x = 5 + (index % 8) * 23;
                int y = 5 + (index / 8) * 23;
                String id = "piece-" + index;
                Point[] polygon = {new Point(x, y), new Point(x + 11, y),
                        new Point(x + 11, y + 11), new Point(x, y + 11)};
                candidates.add(new PieceCandidate(
                        new PuzzlePiece(id, new NormalizedBounds(x / 190.0, y / 105.0,
                                12 / 190.0, 12 / 105.0), 4, 1),
                        new MatOfPoint(polygon), new Rect(x, y, 12, 12)));
                var bounds = new AnnotationData.PixelBounds(x, y, 12, 12);
                annotations.add(new AnnotationData.PieceCandidateAnnotation(
                        id, bounds, List.of(), bounds, List.of(), 1, 4, id + ".png", 0));
                gaps.add(new BoardPieceTracer.BoundaryTrace(polygon, new Rect(x, y, 12, 12), 1));
                matches.add(new BoardSlotMatch(String.format("slot-%04d", index + 1),
                        id, 0, 1, 0, 1.0, 1, 1, 1, true));
                canonicalPieces.put(id, canonical);
            }
            Path output = directory.resolve("many-outlines.gif");
            var size = new AnnotationData.EstimatedPieceSize(12, 12);
            writeAnimation(output, workspace, board, gaps,
                    new PerspectiveCropper.WorkspaceMapping(202, 0, 1), size, size, candidates, annotations,
                    canonicalPieces, matches);
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    var frame = reader.read(26);
                    var colors = new java.util.HashSet<Integer>();
                    for (int index = 0; index < 26; index++) {
                        int x = 5 + (index % 8) * 23;
                        int y = 5 + (index / 8) * 23;
                        int color = frame.getRGB(12 + x + 5, 42 + y);
                        assertEquals(color, frame.getRGB(24 + 190 + x + 5, 42 + y));
                        colors.add(color);
                    }
                    assertEquals(26, colors.size());
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            canonical.release();
            workspace.release();
            board.release();
        }
    }

    @Test
    void writesStillGifWhenNoSuggestionsOrBoardExist(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(40, 50, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Path output = directory.resolve("animation.gif");
        try {
            writeAnimation(output, workspace, null, List.of(), null, null, null,
                    List.of(), List.of(), Map.of(), List.of());
            try (var stream = ImageIO.createImageInputStream(output.toFile())) {
                var reader = ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream);
                    assertEquals(1, reader.getNumImages(true));
                } finally {
                    reader.dispose();
                }
            }
        } finally {
            workspace.release();
        }
    }
    private static void writeAnimation(Path output, Mat workspace, Mat board,
            List<BoardPieceTracer.BoundaryTrace> gaps, PerspectiveCropper.WorkspaceMapping mapping,
            AnnotationData.EstimatedPieceSize boardSize, AnnotationData.EstimatedPieceSize workspaceSize,
            List<PieceCandidate> candidates, List<AnnotationData.PieceCandidateAnnotation> annotations,
            Map<String, Mat> canonical, List<BoardSlotMatch> matches) throws Exception {
        writeAnimation(output, workspace, board, gaps, mapping, boardSize, workspaceSize, candidates, annotations,
                canonical, matches, Format.GIF);
    }

    private static void writeAnimation(Path output, Mat workspace, Mat board,
            List<BoardPieceTracer.BoundaryTrace> gaps, PerspectiveCropper.WorkspaceMapping mapping,
            AnnotationData.EstimatedPieceSize boardSize, AnnotationData.EstimatedPieceSize workspaceSize,
            List<PieceCandidate> candidates, List<AnnotationData.PieceCandidateAnnotation> annotations,
            Map<String, Mat> canonical, List<BoardSlotMatch> matches,
            Format format) throws Exception {
        writeAnimation(output, workspace, board, gaps, mapping, boardSize, workspaceSize, candidates, annotations,
                canonical, matches, format, JigsawImageService.SolveAlgorithm.GENETIC);
    }

    private static void writeAnimation(Path output, Mat workspace, Mat board,
            List<BoardPieceTracer.BoundaryTrace> gaps, PerspectiveCropper.WorkspaceMapping mapping,
            AnnotationData.EstimatedPieceSize boardSize, AnnotationData.EstimatedPieceSize workspaceSize,
            List<PieceCandidate> candidates, List<AnnotationData.PieceCandidateAnnotation> annotations,
            Map<String, Mat> canonical, List<BoardSlotMatch> matches,
            Format format, JigsawImageService.SolveAlgorithm algorithm) throws Exception {
        Path workspacePath = output.resolveSibling(output.getFileName() + "-workspace.png");
        Map<String, Path> canonicalPaths = new java.util.HashMap<>();
        try {
            OpenCvImages.writeImage(workspacePath, workspace);
            for (var entry : canonical.entrySet()) {
                Path path = output.resolveSibling(output.getFileName() + "-" + entry.getKey() + ".png");
                canonicalPaths.put(entry.getKey(), path);
                OpenCvImages.writeImage(path, entry.getValue());
            }
            var pieces = candidates.stream().map(candidate -> {
                var bounds = candidate.pixelBounds();
                double rotation = annotations.stream().filter(a -> a.id().equals(candidate.piece().id()))
                        .findFirst().orElseThrow().canonicalRotationDegrees();
                return new SolveRenderer.PieceGeometry(candidate.piece().id(),
                        new SolveRenderer.Bounds(bounds.x, bounds.y, bounds.width, bounds.height),
                        renderPoints(candidate.contour().toArray()), List.of(),
                        java.util.Optional.ofNullable(canonicalPaths.get(candidate.piece().id())), rotation);
            }).toList();
            var slots = new java.util.ArrayList<SolveRenderer.SlotGeometry>();
            for (int i = 0; i < gaps.size(); i++) {
                var gap = gaps.get(i);
                var b = gap.bounds();
                slots.add(new SolveRenderer.SlotGeometry(String.format("slot-%04d", i + 1),
                        new SolveRenderer.Bounds(b.x, b.y, b.width, b.height), renderPoints(gap.polygon()),
                        gap.confidence()));
            }
            var boardGeometry = board == null ? java.util.Optional.<SolveRenderer.BoardGeometry>empty()
                    : java.util.Optional.of(new SolveRenderer.BoardGeometry(output, board.cols(), board.rows(),
                            size(boardSize), mapping == null ? java.util.Optional.empty() : java.util.Optional.of(
                                    new SolveRenderer.BoardToWorkspace(mapping.x(), mapping.y(), mapping.scale())),
                            slots));
            var geometry = new SolveRenderer.Geometry(output.getParent(), size(workspaceSize), pieces, boardGeometry);
            var suggestions = matches.stream().map(m -> new JigsawImageService.SlotMatch(
                    m.slotId(), m.pieceId(), m.rotationDegrees(), m.shapeOverlap(), m.outsideSlotFraction(),
                    m.colorSimilarity(), m.score(), m.rank(), m.slotMargin(), m.globallyAssigned(),
                    m.targetX(), m.targetY(), m.flipped(), m.eligible())).toList();
            var data = new JigsawImageService.SolveData(output, workspacePath, output,
                    workspace.cols(), workspace.rows(), 0, 0, List.of(), slots.size(), false, "",
                    suggestions, suggestions);
            new DesktopSolveRenderer().render(new SolveRenderer.Request(output, data, algorithm, format == Format.GIF,
                    geometry, message -> { }));
        } finally {
            java.nio.file.Files.deleteIfExists(workspacePath);
            for (Path path : canonicalPaths.values()) {
                java.nio.file.Files.deleteIfExists(path);
            }
        }
    }

    private static java.util.Optional<JigsawImageService.PieceSize> size(
            AnnotationData.EstimatedPieceSize value) {
        return value == null ? java.util.Optional.empty()
                : java.util.Optional.of(new JigsawImageService.PieceSize(value.width(), value.height()));
    }

    private static List<SolveRenderer.Point> renderPoints(Point[] points) {
        return java.util.Arrays.stream(points).map(p -> new SolveRenderer.Point(p.x, p.y)).toList();
    }

}
