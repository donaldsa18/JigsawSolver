package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.AcceptanceThresholds;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PuzzleSolverSolveStageTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void scalesPhotoCutoutsToFixedBoardEdgesAndRequiresSizeEstimates(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        var truth = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 3, 42, null, 25));
        var annotations = new ObjectMapper().readValue(root.resolve("annotations.json").toFile(),
                AnnotationData.Annotations.class);
        Path artifacts = root.resolve(annotations.artifactDirectory());
        List<PieceCandidate> candidates = new ArrayList<>();
        Map<String, Mat> cutouts = new HashMap<>();
        Mat board = Imgcodecs.imread(artifacts.resolve("board-region.jpg").toString());
        try {
            for (var piece : annotations.pieceCandidates()) {
                var bounds = piece.rectifiedBounds();
                MatOfPoint contour = new MatOfPoint(piece.rectifiedPolygon().stream()
                        .map(point -> new Point(point.x(), point.y())).toArray(Point[]::new));
                candidates.add(new PieceCandidate(new PuzzlePiece(piece.id(),
                        new NormalizedBounds(0, 0, 1, 1), (int) contour.total(), 1), contour,
                        new Rect(bounds.x(), bounds.y(), bounds.width(), bounds.height())));
                Mat original = Imgcodecs.imread(artifacts.resolve(piece.imageFile()).toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                Mat enlarged = new Mat();
                try {
                    Imgproc.resize(original, enlarged, new Size(original.cols() * 2, original.rows() * 2),
                            0, 0, Imgproc.INTER_NEAREST);
                    cutouts.put(piece.id(), enlarged);
                } finally {
                    original.release();
                }
            }
            var input = input(artifacts, annotations.boardTrace(), annotations.estimatedPieceSize(), candidates, cutouts);
            var result = PuzzleSolverSolveStage.process(input, board, message -> {});
            assertEquals(truth.placements().size(), result.suggestions().size());
            for (var match : result.suggestions()) {
                var expected = truth.placements().stream().filter(piece -> piece.pieceId().equals(match.pieceId()))
                        .findFirst().orElseThrow();
                int minX = expected.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
                int maxX = expected.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
                int minY = expected.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
                int maxY = expected.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
                int index = (minY + maxY) / 128 * 3 + (minX + maxX) / 128;
                assertEquals(String.format("slot-%04d", index + 1), match.slotId());
                assertTrue(Math.abs(Math.IEEEremainder(match.rotationDegrees() + expected.rotationDegrees(), 360)) < 10);
            }
            var invalid = input(artifacts, annotations.boardTrace(), null, candidates, cutouts);
            assertThrows(IOException.class, () -> PuzzleSolverSolveStage.process(invalid, board, message -> {}));
        } finally {
            board.release();
            candidates.forEach(PieceCandidate::close);
            cutouts.values().forEach(Mat::release);
        }
    }

    @Test
    void extractsConsistentPhysicalEdgesFromARectangularGeneratedPuzzle(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("rectangle");
        var truth = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 4, 42, null, 0));
        var annotations = new ObjectMapper().readValue(root.resolve("annotations.json").toFile(),
                AnnotationData.Annotations.class);
        Path artifacts = root.resolve(annotations.artifactDirectory());
        Map<Integer, List<ContourEdge>> cells = new HashMap<>();
        for (var piece : truth.placements()) {
            Mat image = Imgcodecs.imread(artifacts.resolve("pieces").resolve(piece.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat alpha = new Mat();
            try {
                org.opencv.core.Core.extractChannel(image, alpha, 3);
                var extracted = PuzzleSolverExtractor.extract(piece.pieceId(), alpha, true);
                double angle = piece.rotationDegrees() + extracted.alignmentDegrees();
                assertTrue(Math.abs(Math.IEEEremainder(angle, 90)) < 5, piece.pieceId());
                int rotation = Math.floorMod(-(int) Math.round(angle / 90), 4);
                List<ContourEdge> physical = new ArrayList<>();
                for (int side = 0; side < 4; side++) {
                    physical.add(extracted.edges().get(Math.floorMod(side - rotation, 4)));
                }
                int minX = piece.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
                int maxX = piece.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
                int minY = piece.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
                int maxY = piece.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
                cells.put((minY + maxY) / 128 * 4 + (minX + maxX) / 128, physical);
            } finally {
                image.release();
                alpha.release();
            }
        }
        assertEquals(12, cells.size());
        for (int cell = 0; cell < 12; cell++) {
            var edges = cells.get(cell);
            assertEquals(cell % 4 == 0, edges.get(0).type() == ContourEdge.Type.FLAT);
            assertEquals(cell / 4 == 2, edges.get(1).type() == ContourEdge.Type.FLAT);
            assertEquals(cell % 4 == 3, edges.get(2).type() == ContourEdge.Type.FLAT);
            assertEquals(cell / 4 == 0, edges.get(3).type() == ContourEdge.Type.FLAT);
            if (cell % 4 < 3) {
                assertTrue(edges.get(2).compatible(cells.get(cell + 1).get(0)));
            }
            if (cell / 4 < 2) {
                assertTrue(edges.get(1).compatible(cells.get(cell + 4).get(3)));
            }
        }
    }

    @Test
    void rejectsEmptyAndDisconnectedPieceMasks() {
        Mat mask = Mat.zeros(100, 100, CvType.CV_8UC1);
        try {
            assertThrows(IOException.class, () -> PuzzleSolverExtractor.extract("empty", mask, true));
            Imgproc.rectangle(mask, new Point(5, 5), new Point(35, 35), new Scalar(255), -1);
            Imgproc.rectangle(mask, new Point(65, 65), new Point(95, 95), new Scalar(255), -1);
            assertThrows(IOException.class, () -> PuzzleSolverExtractor.extract("disconnected", mask, true));
        } finally {
            mask.release();
        }
    }

    private static BoardMatchingStage.Input input(Path artifacts, AnnotationData.BoardPieceTraceReport trace,
            AnnotationData.EstimatedPieceSize workspaceSize, List<PieceCandidate> candidates, Map<String, Mat> cutouts) {
        return new BoardMatchingStage.Input(artifacts, trace, null, null, false, null, null, candidates, cutouts,
                workspaceSize, false, AcceptanceThresholds.PROVISIONAL_DEFAULTS,
                JigsawImageService.SolveAlgorithm.PUZZLESOLVER, false, false);
    }
}
