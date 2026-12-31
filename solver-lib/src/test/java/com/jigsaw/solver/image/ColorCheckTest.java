package com.jigsaw.solver.image;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.ColorCheckReport.Status;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.ColorChecker;
import com.jigsaw.solver.image.internal.solve.PreparedPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ColorCheckTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void everyAlgorithmUsesPostSolveCheckWithoutChangingAssembly(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("white");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var service = new JigsawImageService();
        for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
            var off = new SolveOptions(null, false, true, 0.55, 0.01, algorithm);
            var on = new SolveOptions(null, false, true, 0.55, 0.01, algorithm, true);
            var baseline = service.solveWithoutPublishing(puzzle, off);
            var checked = service.solveWithoutPublishing(puzzle, on);
            assertNull(baseline.colorCheck());
            assertEquals(baseline.suggestions(), checked.suggestions(), algorithm.toString());
            assertEquals(baseline.assembly(), checked.assembly(), algorithm.toString());
            assertEquals(baseline.validation(), checked.validation(), algorithm.toString());
            assertEquals(Status.UNAVAILABLE, checked.colorCheck().status());
            assertTrue(checked.colorCheck().reason().contains("artwork"));
            assertEquals(checked.suggestions().size(), checked.colorCheck().pieces().size());
        }
    }

    @Test
    void missingReferenceAndCacheKeyAreExplicit(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("missing");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path annotations = puzzle.resolve("annotations.json");
        ObjectNode document = (ObjectNode) JSON.readTree(annotations.toFile());
        document.put("artworkAvailable", true);
        document.put("referenceAvailable", false);
        document.putNull("referenceImage");
        document.putNull("referenceCorners");
        JSON.writeValue(annotations.toFile(), document);
        AtomicInteger renders = new AtomicInteger();
        var service = new JigsawImageService(ignored -> {
        }, ignored -> {
        }, request -> {
            renders.incrementAndGet();
            Files.writeString(request.output(), "animation");
        });
        var off = SolveOptions.defaults();
        var on = new SolveOptions(null, false, true, 0.55, 0.01, off.algorithm(), true);
        service.solve(puzzle, off);
        assertFalse(JSON.readTree(puzzle.resolve("matches.json").toFile()).has("colorCheck"));
        service.solve(puzzle, on);
        var first = JSON.readTree(puzzle.resolve("matches.json").toFile()).path("colorCheck");
        assertEquals("UNAVAILABLE", first.path("status").asText());
        assertTrue(first.path("reason").asText().contains("reference"));
        service.solve(puzzle, on);
        assertEquals(2, renders.get());
        assertEquals(first, JSON.readTree(puzzle.resolve("matches.json").toFile()).path("colorCheck"));
        service.solve(puzzle, off);
        assertEquals(3, renders.get());

        Mat blank = new Mat(200, 200, CvType.CV_8UC3, new Scalar(50, 50, 50));
        Path reference = directory.resolve("unregistrable.png");
        try {
            assertTrue(Imgcodecs.imwrite(reference.toString(), blank));
        } finally {
            blank.release();
        }
        var unregistrable = new SolveOptions(reference, false, true, 0.55, 0.01, off.algorithm(), true);
        var report = service.solveWithoutPublishing(puzzle, unregistrable).colorCheck();
        assertEquals(Status.UNAVAILABLE, report.status());
        assertTrue(report.reason().contains("registration"));
    }

    @Test
    void maskCoveredColorDistinguishesWrongPositionAndRejectsClippedPose() {
        Mat board = new Mat(200, 200, CvType.CV_8UC3, new Scalar(220, 30, 30));
        Mat foreground = Mat.zeros(200, 200, CvType.CV_8UC1);
        Mat image = new Mat(80, 80, CvType.CV_8UC4, new Scalar(20, 40, 220, 255));
        Mat reference = board.clone();
        Mat red = reference.submat(new Rect(60, 60, 80, 80));
        red.setTo(new Scalar(20, 40, 220));
        red.release();
        Mat validity = new Mat(200, 200, CvType.CV_8UC1, new Scalar(255));
        try {
            var piece = new PreparedPuzzle.Piece("p", image, 1);
            var puzzle = PreparedPuzzle.prepare(board, foreground, new PreparedPuzzle.Grid(2, 2, 4, 0),
                    List.of(piece), SolveAlgorithm.BEST_BUDDY, true);
            var right = ColorChecker.measure(puzzle, List.of(match(100, 100)), reference, validity);
            var wrong = ColorChecker.measure(puzzle, List.of(match(50, 50)), reference, validity);
            var clipped = ColorChecker.measure(puzzle, List.of(match(-30, -30)), reference, validity);
            assertEquals(Status.AVAILABLE, right.status());
            assertEquals(Status.AVAILABLE, wrong.status());
            assertTrue(right.meanAbsoluteBgrError() < wrong.meanAbsoluteBgrError());
            assertEquals(Status.UNAVAILABLE, clipped.status());
            assertTrue(clipped.pieces().get(0).reason().contains("Insufficient"));
        } finally {
            board.release();
            foreground.release();
            image.release();
            reference.release();
            validity.release();
        }
    }

    @Test
    void verifiedCorrectedReferenceIsUsedButStaleCopyIsNotTrusted(@TempDir Path directory) throws Exception {
        Mat art = new Mat(256, 256, CvType.CV_8UC3, new Scalar(80, 120, 200));
        Path artPath = directory.resolve("art.png");
        try {
            assertTrue(Imgcodecs.imwrite(artPath.toString(), art));
        } finally {
            art.release();
        }
        Path puzzle = directory.resolve("art");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, artPath, 0));
        var options = new SolveOptions(null, false, true, 0.55, 0.01, SolveAlgorithm.BEST_BUDDY, true);
        var service = new JigsawImageService();
        var original = service.solveWithoutPublishing(puzzle, options).colorCheck();
        assertEquals(Status.AVAILABLE, original.status(), original.reason());

        var annotations = JSON.readTree(puzzle.resolve("annotations.json").toFile());
        Path corrected = puzzle.resolve(annotations.path("artifactDirectory").asText())
                .resolve("reference-image-board-corrected.jpg");
        Mat blank = new Mat(256, 256, CvType.CV_8UC3, new Scalar(25, 25, 25));
        try {
            assertTrue(Imgcodecs.imwrite(corrected.toString(), blank));
        } finally {
            blank.release();
        }
        var stale = service.solveWithoutPublishing(puzzle, options).colorCheck();
        assertEquals(Status.UNAVAILABLE, stale.status());
        assertTrue(stale.reason().contains("registration"));
    }

    private static BoardSlotMatch match(double x, double y) {
        return new BoardSlotMatch("slot-0001", "p", 0, Double.NaN, Double.NaN, null,
                Double.NaN, 1, Double.NaN, true, x, y, false);
    }
}
