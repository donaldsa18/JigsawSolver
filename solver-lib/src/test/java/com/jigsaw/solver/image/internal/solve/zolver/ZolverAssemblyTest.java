package com.jigsaw.solver.image.internal.solve.zolver;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.*;

class ZolverAssemblyTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void extractsAndAssemblesAnUnstartedPuzzle(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        var puzzle = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 3, 42, null, 0));
        var annotations = new ObjectMapper().readTree(root.resolve("annotations.json").toFile());
        Path piecesDirectory = root.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
        List<ZolverAssembly.Piece> pieces = new ArrayList<>();
        Map<String, Double> edgeAngles = new HashMap<>();
        for (var placement : puzzle.placements()) {
            Mat image = Imgcodecs.imread(piecesDirectory.resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            try {
                var extracted = ZolverPieceExtractor.extract(placement.pieceId(), image, false);
                pieces.add(extracted.piece());
                edgeAngles.put(placement.pieceId(), extracted.firstEdgeAngle());
            } finally {
                image.release();
            }
        }
        long flatEdges = pieces.stream().flatMap(piece -> piece.edges().stream())
                .filter(edge -> edge.type() == ZolverAssembly.EdgeType.FLAT).count();
        assertEquals(12, flatEdges);
        var placements = ZolverAssembly.solve(pieces, 3, 3);
        assertEquals(9, placements.size());
        assertEquals(9, placements.stream().map(ZolverAssembly.Placement::pieceId).distinct().count());
        int correctNeighbors = 0;
        int neighborCount = 0;
        for (var a : placements) {
            for (var b : placements) {
                if (Math.abs(a.row() - b.row()) + Math.abs(a.column() - b.column()) != 1
                        || a.pieceId().compareTo(b.pieceId()) >= 0) {
                    continue;
                }
                neighborCount++;
                var originalA = puzzle.placements().stream().filter(p -> p.pieceId().equals(a.pieceId()))
                        .findFirst().orElseThrow();
                var originalB = puzzle.placements().stream().filter(p -> p.pieceId().equals(b.pieceId()))
                        .findFirst().orElseThrow();
                int[] cellA = originalCell(originalA);
                int[] cellB = originalCell(originalB);
                if (Math.abs(cellA[0] - cellB[0]) + Math.abs(cellA[1] - cellB[1]) == 1) {
                    correctNeighbors++;
                }
            }
        }
        assertTrue(correctNeighbors >= 8, "Correct neighbors: " + correctNeighbors + "/" + neighborCount);
        Double globalOrientation = null;
        int correctlyOriented = 0;
        for (var placement : placements) {
            var original = puzzle.placements().stream().filter(p -> p.pieceId().equals(placement.pieceId()))
                    .findFirst().orElseThrow();
            double orientation = original.rotationDegrees() + edgeAngles.get(placement.pieceId())
                    - placement.rotation() * 90;
            if (globalOrientation == null) {
                globalOrientation = orientation;
            }
            double difference = Math.abs(Math.IEEEremainder(orientation - globalOrientation, 360));
            if (difference < 10) {
                correctlyOriented++;
            }
        }
        assertTrue(correctlyOriented >= 7, "Correctly oriented pieces: " + correctlyOriented);
    }

    private static int[] originalCell(SyntheticPuzzle.Placement placement) {
        int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
        int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
        int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
        int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
        return new int[]{(minY + maxY) / 2 / 64, (minX + maxX) / 2 / 64};
    }

    @Test
    void rejectsIncompletePuzzleAndIncompatibleEdges() {
        var exception = assertThrows(NullPointerException.class, () -> ZolverAssembly.solve(null, 2, 2));
        assertEquals("pieces", exception.getMessage());
        var flat = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.FLAT, 10, new double[]{0, 0}, null);
        var piece = new ZolverAssembly.Piece("one", List.of(flat, flat, flat, flat));
        assertThrows(java.io.IOException.class, () -> ZolverAssembly.solve(List.of(piece), 2, 2));
        var tab = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.TAB, 10, new double[]{0, -0.2, 0}, null);
        var blank = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.BLANK, 10, new double[]{0, 0.2, 0}, null);
        assertEquals(0, ZolverAssembly.edgeDistance(tab, blank), 1e-9);
        assertTrue(Double.isInfinite(ZolverAssembly.edgeDistance(tab, tab)));
    }

    @Test
    void minimizesWholeAssemblyCostInsteadOfAcceptingTheFirstCompatibleLayout(@TempDir Path directory)
            throws Exception {
        for (int[] fixture : new int[][]{{2, 42, 0}, {3, 137, 0}, {4, 137, 1}}) {
            int size = fixture[0];
            var style = fixture[2] == 0 ? SyntheticPuzzle.CutStyle.CLASSIC : SyntheticPuzzle.CutStyle.ROUNDED;
            Path root = directory.resolve(size + "-" + fixture[1]);
            var puzzle = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(
                    size, size, fixture[1], null, 0, false, style));
            var annotations = new ObjectMapper().readTree(root.resolve("annotations.json").toFile());
            Path piecesDirectory = root.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
            List<ZolverAssembly.Piece> pieces = new ArrayList<>();
            Map<String, Double> angles = new HashMap<>();
            for (var placement : puzzle.placements()) {
                Mat image = Imgcodecs.imread(piecesDirectory.resolve(placement.pieceId() + ".png").toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                try {
                    var extracted = ZolverPieceExtractor.extract(placement.pieceId(), image, false);
                    pieces.add(extracted.piece());
                    angles.put(placement.pieceId(), extracted.firstEdgeAngle());
                } finally {
                    image.release();
                }
            }
            var assembled = ZolverAssembly.solve(pieces, size, size);
            List<ZolverAssembly.Piece> reversed = new ArrayList<>(pieces);
            java.util.Collections.reverse(reversed);
            assertEquals(assembled, ZolverAssembly.solve(reversed, size, size));
            boolean solved = false;
            for (int turn = 0; turn < 4; turn++) {
                boolean matches = true;
                for (var placement : assembled) {
                    var expected = puzzle.placements().stream()
                            .filter(piece -> piece.pieceId().equals(placement.pieceId())).findFirst().orElseThrow();
                    int row = placement.row();
                    int column = placement.column();
                    for (int rotation = 0; rotation < turn; rotation++) {
                        int previousRow = row;
                        row = column;
                        column = size - 1 - previousRow;
                    }
                    int[] target = originalCell(expected);
                    double poseError = Math.abs(Math.IEEEremainder(expected.rotationDegrees()
                            + angles.get(placement.pieceId()) - placement.rotation() * 90 - turn * 90, 360));
                    matches &= row == target[0] && column == target[1] && poseError <= 10;
                }
                solved |= matches;
            }
            assertTrue(solved, size + "x" + size + " seed " + fixture[1] + " " + style);
        }
    }

    @Test
    void usesEdgeArtworkToDistinguishSimilarShapes() {
        double[][] red = {{100, 160, 180}, {100, 160, 180}, {100, 160, 180}};
        double[][] blue = {{100, 80, 60}, {100, 80, 60}, {100, 80, 60}};
        var tab = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.TAB, 10, new double[]{0, -0.2, 0}, red);
        var matching = new ZolverAssembly.Edge(
                ZolverAssembly.EdgeType.BLANK, 10, new double[]{0, 0.2, 0}, red);
        var different = new ZolverAssembly.Edge(
                ZolverAssembly.EdgeType.BLANK, 10, new double[]{0, 0.2, 0}, blue);
        assertTrue(ZolverAssembly.edgeDistance(tab, matching) < ZolverAssembly.edgeDistance(tab, different));
    }

    @Test
    void elasticColorAlignsShiftedSamplesAndPreservesShapeRules() {
        double[][] left = {{100, 0, 0}, {100, 0, 0}, {100, 100, 0}, {100, 100, 0}};
        double[][] right = {{100, 100, 0}, {100, 100, 0}, {100, 100, 0}, {100, 0, 0}};
        var tab = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.TAB, 10, new double[]{0, 0, 0, 0}, left);
        var blank = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.BLANK, 10, new double[]{0, 0, 0, 0}, right);
        assertTrue(ZolverAssembly.elasticEdgeDistance(tab, blank) < ZolverAssembly.edgeDistance(tab, blank));
        assertTrue(Double.isInfinite(ZolverAssembly.elasticEdgeDistance(tab, tab)));
        var noColor = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.BLANK, 10, new double[]{0, 0, 0, 0}, null);
        assertEquals(ZolverAssembly.edgeDistance(tab, noColor), ZolverAssembly.elasticEdgeDistance(tab, noColor));
    }

    @Test
    void beamSearchUsesRequestedScorer(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("puzzle");
        var puzzle = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var annotations = new ObjectMapper().readTree(root.resolve("annotations.json").toFile());
        Path piecesDirectory = root.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
        List<ZolverAssembly.Piece> pieces = new ArrayList<>();
        for (var placement : puzzle.placements()) {
            Mat image = Imgcodecs.imread(piecesDirectory.resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            try {
                pieces.add(ZolverPieceExtractor.extract(placement.pieceId(), image, false).piece());
            } finally {
                image.release();
            }
        }
        assertThrows(java.io.IOException.class,
                () -> ZolverAssembly.solve(pieces, 2, 2, (first, second) -> Double.POSITIVE_INFINITY));
    }

    @Test
    void comparesEdgeArtworkWithoutAReferenceImage(@TempDir Path directory) throws Exception {
        Mat artwork = new Mat(192, 192, CvType.CV_8UC3, new Scalar(20, 40, 200));
        Path source = directory.resolve("art.png");
        try {
            Imgproc.rectangle(artwork, new Rect(96, 0, 96, 192), new Scalar(200, 30, 20), -1);
            assertTrue(Imgcodecs.imwrite(source.toString(), artwork));
        } finally {
            artwork.release();
        }
        Path root = directory.resolve("puzzle");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 3, 42, source, 0));
        ObjectMapper json = new ObjectMapper();
        Path path = root.resolve("annotations.json");
        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(path.toFile());
        annotations.put("referenceAvailable", false);
        json.writeValue(path.toFile(), annotations);
        for (var algorithm : List.of(JigsawImageService.SolveAlgorithm.ZOLVER,
                JigsawImageService.SolveAlgorithm.ZOLVER_ELASTIC)) {
            var options = new JigsawImageService.SolveOptions(null, false, false, 0, 0, algorithm);
            var result = new JigsawImageService().solveWithoutPublishing(root, options);
            assertEquals(9, result.suggestions().size());
            assertNull(result.referenceImage());
            assertTrue(result.colorAvailable());
        }
    }

    @Test
    void extractsAndAssemblesSeveralGeneratedLayouts(@TempDir Path directory) throws Exception {
        for (long seed : new long[]{1, 7, 100}) {
            Path root = directory.resolve("puzzle-" + seed);
            var puzzle = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(3, 3, seed, null, 0));
            var annotations = new ObjectMapper().readTree(root.resolve("annotations.json").toFile());
            Path piecesDirectory = root.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
            List<ZolverAssembly.Piece> pieces = new ArrayList<>();
            for (var placement : puzzle.placements()) {
                Mat image = Imgcodecs.imread(piecesDirectory.resolve(placement.pieceId() + ".png").toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                try {
                    pieces.add(ZolverPieceExtractor.extract(placement.pieceId(), image, false).piece());
                } finally {
                    image.release();
                }
            }
            assertEquals(12, pieces.stream().flatMap(piece -> piece.edges().stream())
                    .filter(edge -> edge.type() == ZolverAssembly.EdgeType.FLAT).count(), "seed " + seed);
            var assembled = ZolverAssembly.solve(pieces, 3, 3);
            assertEquals(9, assembled.size(), "seed " + seed);
            int correct = 0;
            for (var first : assembled) {
                for (var second : assembled) {
                    if (Math.abs(first.row() - second.row()) + Math.abs(first.column() - second.column()) != 1
                            || first.pieceId().compareTo(second.pieceId()) >= 0) {
                        continue;
                    }
                    var a = puzzle.placements().stream().filter(p -> p.pieceId().equals(first.pieceId()))
                            .findFirst().orElseThrow();
                    var b = puzzle.placements().stream().filter(p -> p.pieceId().equals(second.pieceId()))
                            .findFirst().orElseThrow();
                    int[] firstCell = originalCell(a);
                    int[] secondCell = originalCell(b);
                    if (Math.abs(firstCell[0] - secondCell[0]) + Math.abs(firstCell[1] - secondCell[1]) == 1) {
                        correct++;
                    }
                }
            }
            assertTrue(correct >= 8, "seed " + seed + ": " + correct + "/12 correct neighbors");
        }
    }

    @Test
    void assemblesRectangularAndLargerPuzzles(@TempDir Path directory) throws Exception {
        for (int[] size : new int[][]{{3, 4}, {4, 4}}) {
            Path root = directory.resolve(size[0] + "x" + size[1]);
            var puzzle = SyntheticPuzzle.generate(root,
                    new SyntheticPuzzle.Options(size[0], size[1], 42, null, 0));
            var annotations = new ObjectMapper().readTree(root.resolve("annotations.json").toFile());
            Path piecesDirectory = root.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
            List<ZolverAssembly.Piece> pieces = new ArrayList<>();
            for (var placement : puzzle.placements()) {
                Mat image = Imgcodecs.imread(piecesDirectory.resolve(placement.pieceId() + ".png").toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                try {
                    pieces.add(ZolverPieceExtractor.extract(placement.pieceId(), image, false).piece());
                } finally {
                    image.release();
                }
            }
            assertEquals(size[0] * size[1], ZolverAssembly.solve(pieces, size[0], size[1]).size());
        }
    }

    @Test
    void avoidsLeavingAnIncompatibleCorner() throws Exception {
        List<ZolverAssembly.Piece> pieces = List.of(
                piece("a", "FBBF", 10, 11, 12, 10),
                piece("b", "FBTF", 10, 16, 16, 10),
                piece("c", "FBTF", 10, 14, 10, 10),
                piece("d", "FTTF", 10, 10, 14, 10));
        assertCompatibleAssembly(pieces, 2, 2);
    }

    @Test
    void backtracksWhenAGreedyPlacementBlocksThePuzzle() throws Exception {
        List<ZolverAssembly.Piece> pieces = List.of(
                piece("a", "TBFF", 10, 11, 10, 10),
                piece("b", "BFTT", 11, 10, 11, 12),
                piece("c", "BTBF", 12, 14, 10, 10),
                piece("d", "FFTB", 10, 10, 11, 16),
                piece("e", "FTTT", 10, 16, 10, 11),
                piece("f", "BBTB", 10, 12, 10, 14),
                piece("g", "BBFT", 10, 16, 10, 11),
                piece("h", "BFFT", 11, 10, 10, 16),
                piece("i", "FBTF", 10, 11, 12, 10));
        assertCompatibleAssembly(pieces, 3, 3);
    }

    private static ZolverAssembly.Piece piece(String id, String types, int... lengths) {
        List<ZolverAssembly.Edge> edges = new ArrayList<>();
        for (int i = 0; i < types.length(); i++) {
            var type = switch (types.charAt(i)) {
                case 'F' -> ZolverAssembly.EdgeType.FLAT;
                case 'T' -> ZolverAssembly.EdgeType.TAB;
                case 'B' -> ZolverAssembly.EdgeType.BLANK;
                default -> throw new IllegalArgumentException("Invalid test edge type");
            };
            double offset = type == ZolverAssembly.EdgeType.TAB
                    ? -0.2
                    : type == ZolverAssembly.EdgeType.BLANK ? 0.2 : 0;
            edges.add(new ZolverAssembly.Edge(type, lengths[i], new double[]{0, offset, 0}, null));
        }
        return new ZolverAssembly.Piece(id, edges);
    }

    private static void assertCompatibleAssembly(List<ZolverAssembly.Piece> pieces, int rows, int columns)
            throws Exception {
        var placements = ZolverAssembly.solve(pieces, rows, columns);
        assertEquals(pieces.size(), placements.size());
        assertEquals(pieces.size(), placements.stream().map(ZolverAssembly.Placement::pieceId).distinct().count());
        Map<String, ZolverAssembly.Piece> byId = new HashMap<>();
        pieces.forEach(piece -> byId.put(piece.id(), piece));
        for (var first : placements) {
            for (var second : placements) {
                int dr = second.row() - first.row();
                int dc = second.column() - first.column();
                if (Math.abs(dr) + Math.abs(dc) != 1) {
                    continue;
                }
                int direction = dr == -1 ? 0 : dc == 1 ? 1 : dr == 1 ? 2 : 3;
                var edge = byId.get(first.pieceId()).edge(direction, first.rotation());
                var neighbor = byId.get(second.pieceId()).edge((direction + 2) % 4, second.rotation());
                assertTrue(Double.isFinite(ZolverAssembly.edgeDistance(edge, neighbor)));
            }
        }
    }
}
