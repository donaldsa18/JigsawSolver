package com.jigsaw.solver.image.internal.solve.contour;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

class ContourSolveStageTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @ParameterizedTest
    @CsvSource({"BEST_BUDDY,0", "BEST_BUDDY,50", "LOOP_CONSTRAINTS,0", "LOOP_CONSTRAINTS,50",
            "GENETIC,0", "GENETIC,50"})
    void experimentalAssemblersUseSavedInputsAndKeepFixedCells(
            JigsawImageService.SolveAlgorithm algorithm, int completion, @TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        var truth = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, completion));
        var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
        var result = new JigsawImageService(message -> {}).solveWithoutPublishing(root, options);
        assertTrue(result.note().contains("Algorithm: " + algorithm.cliName()));
        assertEquals(4, result.assembly().totalPieces());
        assertEquals(truth.placements().size(),
                result.suggestions().size() + result.assembly().unresolvedPieceIds().size());
        var looseSlots = new java.util.HashSet<String>();
        for (var placement : truth.placements()) {
            int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
            int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
            int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
            int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
            int cell = (minY + maxY) / 128 * truth.columns() + (minX + maxX) / 128;
            looseSlots.add(String.format("slot-%04d", cell + 1));
        }
        var loosePieces = truth.placements().stream().map(SyntheticPuzzle.Placement::pieceId).collect(
                java.util.stream.Collectors.toSet());
        var suggestedSlots = new java.util.HashSet<String>();
        var suggestedPieces = new java.util.HashSet<String>();
        for (var suggestion : result.suggestions()) {
            assertTrue(loosePieces.contains(suggestion.pieceId()));
            assertTrue(suggestedPieces.add(suggestion.pieceId()));
            assertTrue(suggestedSlots.add(suggestion.slotId()));
            if (completion > 0) {
                assertTrue(looseSlots.contains(suggestion.slotId()), "A fixed board cell must not be overwritten.");
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"classic", "jittered-grid"})
    void curvedCutsCanUseContourAssemblyWithoutMovingFixedPieces(String cut, @TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, 50, false,
                SyntheticPuzzle.CutStyle.fromCliName(cut)));
        for (var algorithm : List.of(JigsawImageService.SolveAlgorithm.PUZZLESOLVER,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, JigsawImageService.SolveAlgorithm.LOOP_CONSTRAINTS,
                JigsawImageService.SolveAlgorithm.GENETIC)) {
            var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
            var result = new JigsawImageService(message -> {}).solveWithoutPublishing(root, options);
            assertEquals(4, result.assembly().totalPieces());
            assertEquals(4, result.assembly().assembledPieces() + result.assembly().unresolvedPieceIds().size());
            assertEquals(2, result.suggestions().size() + result.assembly().unresolvedPieceIds().size());
            assertEquals(result.suggestions().size(), result.suggestions().stream().map(
                    JigsawImageService.SlotMatch::slotId).distinct().count());
        }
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
            var result = ContourSolveStage.process(input, board, message -> {});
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
            assertThrows(IOException.class, () -> ContourSolveStage.process(invalid, board, message -> {}));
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
                var extracted = ContourExtractor.extract(piece.pieceId(), alpha, true);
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
    void preservesRoundedEdgeMatchesAcrossRasterizedCutoutRotations(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("rounded");
        var truth = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(
                3, 3, 137, null, 0, false, SyntheticPuzzle.CutStyle.ROUNDED));
        var defaults = JigsawImageService.SolveOptions.defaults();
        var options = new JigsawImageService.SolveOptions(null, false, false,
                defaults.minimumScore(), defaults.minimumMargin(), JigsawImageService.SolveAlgorithm.PUZZLESOLVER);
        var result = new JigsawImageService(message -> {}).solveWithoutPublishing(root, options);
        assertEquals(truth.placements().size(), result.suggestions().size());
        Map<Integer, JigsawImageService.SlotMatch> byCell = new HashMap<>();
        for (var placement : truth.placements()) {
            int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
            int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
            int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
            int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
            int cell = (minY + maxY) / 128 * 3 + (minX + maxX) / 128;
            byCell.put(cell, result.suggestions().stream()
                    .filter(match -> match.pieceId().equals(placement.pieceId())).findFirst().orElseThrow());
        }
        for (int cell = 0; cell < 9; cell++) {
            for (int next : new int[] {cell % 3 < 2 ? cell + 1 : -1, cell < 6 ? cell + 3 : -1}) {
                if (next >= 0) {
                    int first = Integer.parseInt(byCell.get(cell).slotId().substring(5)) - 1;
                    int second = Integer.parseInt(byCell.get(next).slotId().substring(5)) - 1;
                    assertEquals(1, Math.abs(first / 3 - second / 3) + Math.abs(first % 3 - second % 3));
                }
            }
        }
    }

    @Test
    void reportsSnappedCornerCenterInUnpaddedMaskCoordinates() throws Exception {
        Mat mask = Mat.zeros(100, 140, CvType.CV_8UC1);
        try {
            Imgproc.rectangle(mask, new Point(15, 20), new Point(85, 80), new Scalar(255), -1);
            var extracted = ContourExtractor.extract("shifted", mask, false);
            assertEquals(50, extracted.centerX(), 2);
            assertEquals(50, extracted.centerY(), 2);
        } finally {
            mask.release();
        }
    }

    @Test
    void rejectsEmptyAndDisconnectedPieceMasks() {
        Mat mask = Mat.zeros(100, 100, CvType.CV_8UC1);
        try {
            assertThrows(IOException.class, () -> ContourExtractor.extract("empty", mask, true));
            Imgproc.rectangle(mask, new Point(5, 5), new Point(35, 35), new Scalar(255), -1);
            Imgproc.rectangle(mask, new Point(65, 65), new Point(95, 95), new Scalar(255), -1);
            assertThrows(IOException.class, () -> ContourExtractor.extract("disconnected", mask, true));
        } finally {
            mask.release();
        }
    }

    private static BoardMatchingStage.Input input(Path artifacts, AnnotationData.BoardPieceTraceReport trace,
            AnnotationData.EstimatedPieceSize workspaceSize, List<PieceCandidate> candidates, Map<String, Mat> cutouts) {
        return new BoardMatchingStage.Input(artifacts, trace, null, candidates, cutouts, workspaceSize,
                JigsawImageService.SolveAlgorithm.PUZZLESOLVER, false, false);
    }
}
