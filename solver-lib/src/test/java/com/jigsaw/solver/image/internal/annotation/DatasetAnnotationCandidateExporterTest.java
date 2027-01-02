package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.detection.PieceCandidateSplitter;
import com.jigsaw.solver.image.internal.detection.PieceImageExporter;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetAnnotationCandidateExporterTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void selectedMethodControlsSizeAssistedSplittingAfterFallback(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(360, 500, CvType.CV_8UC3, new Scalar(80, 90, 100));
        Scalar color = new Scalar(240, 240, 240);
        for (Point center : List.of(new Point(60, 70), new Point(420, 70), new Point(60, 290),
                new Point(420, 290))) {
            Imgproc.rectangle(photo, new Rect((int) center.x - 20, (int) center.y - 20, 40, 40),
                    color, Imgproc.FILLED);
        }
        MatOfPoint touching = rectangle(300, 160, 80, 40);
        Point[] board = {new Point(180, 130), new Point(280, 130), new Point(280, 230), new Point(180, 230)};
        Point[] region = {new Point(10, 10), new Point(490, 10), new Point(490, 350), new Point(10, 350)};
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region);
                var loose = new LoosePieceDetectionPipeline().detect(
                        rectified.image(), rectified.excludedPolygon(), rectified.includedPolygon(), null, null)) {
            assertTrue(loose.pieceSize() != null);
            var exporter = new DatasetAnnotationCandidateExporter(message -> {
            });
            for (var method : AnnotationStrategy.Method.values()) {
                var attempts = new ArrayList<AnnotationStrategy.NamedAttempt>();
                if (method != AnnotationStrategy.Method.GRABCUT) {
                    attempts.add(new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.GRABCUT,
                            () -> new AnnotationStrategy.Unavailable("no seeds")));
                }
                attempts.add(new AnnotationStrategy.NamedAttempt(method,
                        () -> new AnnotationStrategy.Candidates(List.of())));
                try (var selected = AnnotationStrategy.ranked(attempts);
                        var exported = exporter.export(photo, rectified, loose, Optional.of(List.of(touching)),
                                selected.method(), JigsawImageService.BoardAnnotationAlgorithm.NONE, List.of(),
                                null, outputDirectory)) {
                    if (method == AnnotationStrategy.Method.GRABCUT) {
                        assertTrue(exported.annotations().size() > 1);
                    } else {
                        assertEquals("grabcut: no seeds", selected.fallbackReason());
                        assertEquals(1, exported.annotations().size());
                    }
                }
            }
        } finally {
            touching.release();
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
                DatasetAnnotationCandidateExporter.outsideSplitSize(new PieceSizeEstimate(40, 37), outlines));
        assertEquals(new PieceSizeEstimate(70, 60),
                DatasetAnnotationCandidateExporter.outsideSplitSize(new PieceSizeEstimate(70, 60), outlines));
        assertEquals(new PieceSizeEstimate(40, 37),
                DatasetAnnotationCandidateExporter.outsideSplitSize(
                        new PieceSizeEstimate(40, 37), outlines.subList(0, 3)));
        assertNull(DatasetAnnotationCandidateExporter.outsideSplitSize(null, outlines));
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
        var corrected = splitter.split(workspace, source,
                DatasetAnnotationCandidateExporter.outsideSplitSize(small, typical),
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
            IOException error = assertThrows(IOException.class,
                    () -> DatasetAnnotationCandidateExporter.writeNativeCutout(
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
        var skipped = new DatasetAnnotationCandidateExporter.SkippedPieces(messages::add);
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region)) {
            var pieces = DatasetAnnotationCandidateExporter.exportSlicedPieces(
                    photo, rectified, List.of(oversized, valid), null, candidates, outputDirectory, skipped);

            assertEquals(List.of("piece-0002"), pieces.stream().map(piece -> piece.id()).toList());
            assertEquals(1, candidates.size());
            assertEquals(1, skipped.count());
            assertTrue(messages.get(0).contains("piece-0001"));
            assertTrue(messages.get(0).contains("source cutout (2316x1156)"), messages.get(0));
            assertTrue(messages.get(0).contains("2000000"));
            assertTrue(Files.exists(outputDirectory.resolve("pieces").resolve("piece-0002.png")));
            assertFalse(Files.exists(outputDirectory.resolve("pieces").resolve("piece-0001.png")));
            Mat traceMask = PieceImageExporter.tracePiecesMask(rectified.image(), candidates);
            traceMask.release();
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
        var skipped = new DatasetAnnotationCandidateExporter.SkippedPieces(message -> {
        });
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, region)) {
            int width = rectified.image().cols();
            int height = rectified.image().rows();
            assertTrue((long) (width - 10) * (height - 10) > 2_000_000);
            try (PieceCandidate oversized = candidate(rectangle(5, 5, width - 10, height - 10), width, height);
                    PieceCandidate valid = candidate(rectangle(10, 10, 60, 60), width, height)) {
                var pieces = DatasetAnnotationCandidateExporter.exportWorkspaceCandidates(photo, rectified,
                        List.of(oversized, valid), null, candidates, outputDirectory, skipped);
                var later = DatasetAnnotationCandidateExporter.exportWorkspaceCandidates(photo, rectified,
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

    @Test
    void exportsCandidatesAndHoldsNativeOwnershipUntilTheResultIsClosed(@TempDir Path outputDirectory)
            throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(photo, new Point(70, 80), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Point[] board = {
                new Point(140, 80), new Point(250, 80), new Point(250, 190), new Point(140, 190)
        };
        Point[] looseRegion = {
                new Point(10, 10), new Point(390, 10), new Point(390, 290), new Point(10, 290)
        };
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, looseRegion);
                var looseDetection = new LoosePieceDetectionPipeline().detect(
                        rectified.image(), rectified.excludedPolygon(), rectified.includedPolygon(), null, null)) {
            DatasetAnnotationCandidateExporter exporter = new DatasetAnnotationCandidateExporter(message -> {
            });
            var exported = exporter.export(
                    photo,
                    rectified,
                    looseDetection,
                    Optional.empty(),
                    AnnotationStrategy.Method.THRESHOLD,
                    JigsawImageService.BoardAnnotationAlgorithm.NONE,
                    List.of(),
                    null,
                    outputDirectory);
            try {
                assertFalse(exported.annotations().isEmpty());
                assertEquals(0, exported.confirmedLooseIds().size());
                assertTrue(exported.annotations().stream().anyMatch(candidate -> candidate.bounds().x() <= 70
                        && candidate.bounds().x() + candidate.bounds().width() > 70
                        && candidate.bounds().y() <= 80
                        && candidate.bounds().y() + candidate.bounds().height() > 80));
                assertTrue(
                        exported.annotations().stream().allMatch(candidate -> candidate.canonicalToWorkspace() != null
                                && Files.isRegularFile(outputDirectory.resolve(candidate.imageFile()))));

                Mat traceMask = exported.tracePiecesMask(rectified.image());
                try {
                    assertTrue(Core.countNonZero(traceMask) > 0);
                } finally {
                    traceMask.release();
                }
            } finally {
                exported.close();
            }
            assertThrows(IllegalStateException.class, () -> exported.tracePiecesMask(rectified.image()));
        } finally {
            photo.release();
        }
    }

    @Test
    void tableExportConfirmsBoardOutlinesWithoutTakingOwnershipOfBorrowedOutlines(@TempDir Path outputDirectory)
            throws Exception {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Point[] board = {
                new Point(140, 80), new Point(250, 80), new Point(250, 190), new Point(140, 190)
        };
        Point[] looseRegion = {
                new Point(10, 10), new Point(390, 10), new Point(390, 290), new Point(10, 290)
        };
        MatOfPoint outsideOutline = new MatOfPoint(
                new Point(50, 60), new Point(80, 60), new Point(80, 90), new Point(50, 90));
        MatOfPoint boardOutline = new MatOfPoint(
                new Point(185, 135), new Point(215, 135), new Point(215, 165), new Point(185, 165));
        Point[] expectedOutside = outsideOutline.toArray();
        Point[] expectedBoard = boardOutline.toArray();
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, board, looseRegion);
                var looseDetection = new LoosePieceDetectionPipeline().detect(
                        rectified.image(), rectified.excludedPolygon(), rectified.includedPolygon(), null, null)) {
            var exported = new DatasetAnnotationCandidateExporter(message -> {
            }).export(
                    photo,
                    rectified,
                    looseDetection,
                    Optional.of(List.of(outsideOutline)),
                    AnnotationStrategy.Method.THRESHOLD,
                    JigsawImageService.BoardAnnotationAlgorithm.TABLE,
                    List.of(boardOutline),
                    null,
                    outputDirectory);
            try {
                assertEquals(2, exported.annotations().size());
                var boardPiece = exported.annotations().stream()
                        .filter(candidate -> candidate.bounds().x() <= 200
                                && candidate.bounds().x() + candidate.bounds().width() > 200
                                && candidate.bounds().y() <= 150
                                && candidate.bounds().y() + candidate.bounds().height() > 150)
                        .findFirst()
                        .orElseThrow();
                var outsidePiece = exported.annotations().stream()
                        .filter(candidate -> candidate.bounds().x() <= 65
                                && candidate.bounds().x() + candidate.bounds().width() > 65
                                && candidate.bounds().y() <= 75
                                && candidate.bounds().y() + candidate.bounds().height() > 75)
                        .findFirst()
                        .orElseThrow();
                assertEquals(Set.of(boardPiece.id()), exported.confirmedLooseIds());
                assertFalse(exported.confirmedLooseIds().contains(outsidePiece.id()));
                Mat traceMask = exported.tracePiecesMask(rectified.image());
                try {
                    assertTrue(Core.countNonZero(traceMask) > 0);
                } finally {
                    traceMask.release();
                }
            } finally {
                exported.close();
            }
            assertEquals(expectedOutside.length, outsideOutline.toArray().length);
            assertEquals(expectedOutside[0].x, outsideOutline.toArray()[0].x);
            assertEquals(expectedOutside[0].y, outsideOutline.toArray()[0].y);
            assertEquals(expectedBoard.length, boardOutline.toArray().length);
            assertEquals(expectedBoard[0].x, boardOutline.toArray()[0].x);
            assertEquals(expectedBoard[0].y, boardOutline.toArray()[0].y);
        } finally {
            outsideOutline.release();
            boardOutline.release();
            photo.release();
        }
    }

    @Test
    void candidateOwnerReleasesCandidatesWhenExportScopeFails() {
        MatOfPoint firstContour = new MatOfPoint(new Point(1, 1), new Point(5, 1), new Point(5, 5));
        MatOfPoint secondContour = new MatOfPoint(new Point(2, 2), new Point(6, 2), new Point(6, 6));
        PieceCandidate first = new PieceCandidate(
                new PuzzlePiece("first", new NormalizedBounds(0, 0, 0.1, 0.1), 3, 1),
                firstContour, new Rect(1, 1, 4, 4));
        PieceCandidate second = new PieceCandidate(
                new PuzzlePiece("second", new NormalizedBounds(0.1, 0.1, 0.1, 0.1), 3, 1),
                secondContour, new Rect(2, 2, 4, 4));

        IOException failure = assertThrows(IOException.class, () -> {
            try (var owner = new DatasetAnnotationCandidateExporter.CandidateOwner()) {
                owner.borrowedCandidates().add(first);
                owner.borrowedCandidates().add(second);
                throw new IOException("cutout export failed");
            }
        });

        assertEquals("cutout export failed", failure.getMessage());
        assertTrue(firstContour.empty());
        assertTrue(secondContour.empty());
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
}
