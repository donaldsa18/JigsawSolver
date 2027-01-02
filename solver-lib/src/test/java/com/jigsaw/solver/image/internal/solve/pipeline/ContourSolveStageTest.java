package com.jigsaw.solver.image.internal.solve.pipeline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdge;
import com.jigsaw.solver.image.internal.solve.contour.ContourExtractor;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.*;

class ContourSolveStageTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void assemblySummaryPreservesLegacyJsonAndCountsMissingPieces() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var legacy = new AssemblySummary(false, 2, 1, 2, List.of("piece"));
        String oldFormat = json.writeValueAsString(legacy);
        assertFalse(oldFormat.contains("missingPieces"));
        assertEquals(legacy, json.readValue(oldFormat, AssemblySummary.class));
        var partial = new AssemblySummary(false, 2, 1, 3, List.of("piece"), 1);
        assertEquals(partial, json.readValue(json.writeValueAsString(partial), AssemblySummary.class));
    }

    @ParameterizedTest
    @CsvSource({"BEST_BUDDY,0", "BEST_BUDDY,50", "BEST_BUDDY_ELASTIC,0", "BEST_BUDDY_ELASTIC,50", "LOOP_CONSTRAINTS,0",
            "LOOP_CONSTRAINTS,50",
            "GENETIC,0", "GENETIC,50"})
    void experimentalAssemblersUseSavedInputsAndKeepFixedCells(
            JigsawImageService.SolveAlgorithm algorithm, int completion, @TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        var truth = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, completion));
        var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
        var result = new JigsawImageService(message -> {
        }).solveWithoutPublishing(root, options);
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

    @Test
    void elasticBestBuddyUsesArtworkWithFixedPieces(@TempDir Path directory) throws Exception {
        Mat artwork = new Mat(128, 128, CvType.CV_8UC3, new Scalar(20, 40, 200));
        Path image = directory.resolve("art.png");
        try {
            Imgproc.rectangle(artwork, new Rect(64, 0, 64, 128),
                    new Scalar(200, 30, 20), -1);
            assertTrue(Imgcodecs.imwrite(image.toString(), artwork));
        } finally {
            artwork.release();
        }
        Path root = directory.resolve("partial");
        var puzzle = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, image, 50));
        var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY_ELASTIC);
        var result = new JigsawImageService().solveWithoutPublishing(root, options);
        assertTrue(result.colorAvailable());
        assertEquals(4, result.assembly().totalPieces());
        assertEquals(puzzle.placements().size(),
                result.suggestions().size() + result.assembly().unresolvedPieceIds().size());
        assertTrue(result.note().contains("best-buddy-elastic"));
    }

    @Test
    void elasticBestBuddyWithoutArtworkMatchesShapeOnlyPartialBoard(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("partial");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 3, 42, null, 50));
        var service = new JigsawImageService();
        var baseline = service.solveWithoutPublishing(root, new JigsawImageService.SolveOptions(
                null, false, false, 0.55, 0.01, JigsawImageService.SolveAlgorithm.BEST_BUDDY));
        var elastic = service.solveWithoutPublishing(root, new JigsawImageService.SolveOptions(
                null, false, false, 0.55, 0.01, JigsawImageService.SolveAlgorithm.BEST_BUDDY_ELASTIC));
        assertFalse(elastic.colorAvailable());
        assertEquals(baseline.assembly(), elastic.assembly());
        assertEquals(baseline.suggestions(), elastic.suggestions());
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
            var result = new JigsawImageService(message -> {
            }).solveWithoutPublishing(root, options);
            assertEquals(4, result.assembly().totalPieces());
            assertEquals(4, result.assembly().assembledPieces() + result.assembly().unresolvedPieceIds().size());
            assertEquals(2, result.suggestions().size() + result.assembly().unresolvedPieceIds().size());
            assertEquals(result.suggestions().size(), result.suggestions().stream().map(
                    JigsawImageService.SlotMatch::slotId).distinct().count());
        }
    }

    @ParameterizedTest
    @CsvSource({"0,3", "50,1", "50,3", "50,0"})
    void incompleteOrExcessInventoryProducesPartialResults(
            int completion, int detected, @TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, completion));
        Path annotationsPath = root.resolve("annotations.json");
        ObjectMapper json = new ObjectMapper();
        ObjectNode annotations = (ObjectNode) json.readTree(annotationsPath.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        while (candidates.size() > detected) {
            candidates.remove(candidates.size() - 1);
        }
        if (candidates.size() < detected) {
            ObjectNode extra = ((ObjectNode) candidates.get(0)).deepCopy();
            extra.put("id", "extra-detection");
            candidates.add(extra);
        }
        json.writeValue(annotationsPath.toFile(), annotations);
        int fixed = completion == 0 ? 0 : 2;
        int missing = Math.max(0, 4 - fixed - detected);
        var service = new JigsawImageService(message -> {
        });
        for (var algorithm : List.of(JigsawImageService.SolveAlgorithm.PUZZLESOLVER,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, JigsawImageService.SolveAlgorithm.LOOP_CONSTRAINTS,
                JigsawImageService.SolveAlgorithm.GENETIC)) {
            var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
            var readiness = service.inspectReadiness(root, options);
            assertTrue(readiness.ready(), readiness.issues().toString());
            assertTrue(readiness.issues().stream().anyMatch(
                    issue -> issue.code() == com.jigsaw.solver.image.PuzzleReadiness.IssueCode.INVENTORY_MISMATCH));
            var result = service.solveWithoutPublishing(root, options);
            assertTrue(result.note().contains("Inventory mismatch"));
            assertTrue(result.note().contains("PARTIAL"));
            assertEquals(missing, result.assembly().missingPieces());
            assertEquals(Math.max(4, fixed + detected), result.assembly().totalPieces());
            assertEquals(detected, result.suggestions().size() + result.assembly().unresolvedPieceIds().size());
            assertEquals(result.suggestions().size(), result.suggestions().stream()
                    .map(JigsawImageService.SlotMatch::slotId).distinct().count());
            assertFalse(result.assembly().complete());
        }
        var zolver = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01,
                JigsawImageService.SolveAlgorithm.ZOLVER);
        assertFalse(service.inspectReadiness(root, zolver).ready());
    }

    @Test
    void unusableDetectedContourIsReportedAndLeftUnresolved(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        ObjectMapper json = new ObjectMapper();
        var annotations = json.readTree(root.resolve("annotations.json").toFile());
        var candidate = annotations.path("pieceCandidates").get(0);
        String id = candidate.path("id").asText();
        Path cutout = root.resolve(annotations.path("artifactDirectory").asText())
                .resolve(candidate.path("imageFile").asText());
        Mat tiny = Imgcodecs.imread(cutout.toString(), Imgcodecs.IMREAD_UNCHANGED);
        try {
            tiny.setTo(new Scalar(0, 0, 0, 0));
            Imgproc.rectangle(tiny, new Point(2, 2), new Point(9, 9), new Scalar(0, 0, 0, 255), -1);
            assertTrue(Imgcodecs.imwrite(cutout.toString(), tiny));
        } finally {
            tiny.release();
        }
        var service = new JigsawImageService(message -> {
        });
        for (var algorithm : List.of(JigsawImageService.SolveAlgorithm.PUZZLESOLVER,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, JigsawImageService.SolveAlgorithm.LOOP_CONSTRAINTS,
                JigsawImageService.SolveAlgorithm.GENETIC)) {
            var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
            var result = service.solveWithoutPublishing(root, options);
            assertTrue(result.note().contains(id + ": PuzzleSolver piece mask is too small"));
            assertTrue(result.assembly().unresolvedPieceIds().contains(id));
            assertFalse(result.assembly().complete());
            assertEquals(0, result.assembly().missingPieces());
        }
    }

    @ParameterizedTest
    @CsvSource({"0", "50"})
    void allUnusableContoursRequireFixedPlacements(int completion, @TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, completion));
        ObjectMapper json = new ObjectMapper();
        Path annotationsPath = root.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) json.readTree(annotationsPath.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        while (candidates.size() > 1) {
            candidates.remove(candidates.size() - 1);
        }
        var candidate = candidates.get(0);
        String id = candidate.path("id").asText();
        Path cutout = root.resolve(annotations.path("artifactDirectory").asText())
                .resolve(candidate.path("imageFile").asText());
        Mat tiny = Imgcodecs.imread(cutout.toString(), Imgcodecs.IMREAD_UNCHANGED);
        try {
            tiny.setTo(new Scalar(0, 0, 0, 0));
            Imgproc.rectangle(tiny, new Point(2, 2), new Point(9, 9), new Scalar(0, 0, 0, 255), -1);
            assertTrue(Imgcodecs.imwrite(cutout.toString(), tiny));
        } finally {
            tiny.release();
        }
        json.writeValue(annotationsPath.toFile(), annotations);
        var service = new JigsawImageService(message -> {
        });
        for (var algorithm : List.of(JigsawImageService.SolveAlgorithm.PUZZLESOLVER,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, JigsawImageService.SolveAlgorithm.LOOP_CONSTRAINTS,
                JigsawImageService.SolveAlgorithm.GENETIC)) {
            var options = new JigsawImageService.SolveOptions(null, false, false, 0.55, 0.01, algorithm);
            if (completion == 0) {
                var exception = assertThrows(IOException.class, () -> service.solveWithoutPublishing(root, options));
                assertTrue(exception.getMessage().contains("No usable detected pieces or fixed placements"));
            } else {
                var result = service.solveWithoutPublishing(root, options);
                assertTrue(result.assembly().unresolvedPieceIds().contains(id));
                assertEquals(2, result.assembly().assembledPieces());
                assertEquals(1, result.assembly().missingPieces());
                assertTrue(result.suggestions().isEmpty());
            }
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
            var input = input(artifacts, annotations.boardTrace(), annotations.estimatedPieceSize(), candidates,
                    cutouts);
            var result = ContourSolveStage.process(input, board, message -> {
            });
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
                assertTrue(
                        Math.abs(Math.IEEEremainder(match.rotationDegrees() + expected.rotationDegrees(), 360)) < 10);
            }
            var invalid = input(artifacts, annotations.boardTrace(), null, candidates, cutouts);
            assertThrows(IOException.class, () -> ContourSolveStage.process(invalid, board, message -> {
            }));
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
        var result = new JigsawImageService(message -> {
        }).solveWithoutPublishing(root, options);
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
            for (int next : new int[]{cell % 3 < 2 ? cell + 1 : -1, cell < 6 ? cell + 3 : -1}) {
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
            AnnotationData.EstimatedPieceSize workspaceSize, List<PieceCandidate> candidates,
            Map<String, Mat> cutouts) {
        return new BoardMatchingStage.Input(artifacts, trace, null, candidates, cutouts, workspaceSize,
                JigsawImageService.SolveAlgorithm.PUZZLESOLVER, false, false);
    }
}
