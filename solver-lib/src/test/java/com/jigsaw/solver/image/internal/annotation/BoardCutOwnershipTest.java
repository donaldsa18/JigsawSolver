package com.jigsaw.solver.image.internal.annotation;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvException;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationImageStages.BoardCut;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationImageStages.PendingBoardCut;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardCutOwnershipTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void processingBorrowsWorkerImagesUntilClose(@TempDir Path output) throws Exception {
        exerciseProcessing(output, false, false);
    }

    @Test
    void failedProcessingStillBorrowsWorkerImagesUntilClose(@TempDir Path output) throws Exception {
        exerciseProcessing(output, true, false);
    }

    @Test
    void failedPreviewStillBorrowsInputsAndWorkerImages(@TempDir Path output) throws Exception {
        exerciseProcessing(output, false, true);
    }

    private static void exerciseProcessing(Path output, boolean fail, boolean failPreview) throws Exception {
        Mat photo = new Mat(100, 100, CvType.CV_8UC3, new Scalar(80, 90, 100));
        CountingMat board = new CountingMat(CvType.CV_8UC3);
        CountingMat foreground = new CountingMat(CvType.CV_8UC4);
        CountingMat occlusion = new CountingMat(CvType.CV_8UC1);
        var points = List.of(new AnnotationData.PixelPoint(10, 10), new AnnotationData.PixelPoint(89, 10),
                new AnnotationData.PixelPoint(89, 89), new AnnotationData.PixelPoint(10, 89));
        var selection = new AnnotationData.Annotations("photo.jpg", 100, 100, points, points,
                null, null, null, List.of());
        Point[] corners = DatasetAnnotationTool.toOpenCvPoints(points);
        FutureTask<BoardCut> task = new FutureTask<>(
                () -> new BoardCut(board, new PieceSizeEstimate(20, 20), foreground, occlusion));
        Thread worker = new Thread(task, "board-cut-test");
        worker.start();
        try (var rectified = PerspectiveCropper.rectifyRegion(photo, corners, corners);
                var pending = new PendingBoardCut(worker, task)) {
            Mat mask = new Mat(failPreview ? 1 : rectified.image().rows(), rectified.image().cols(),
                    CvType.CV_8UC1, new Scalar(0));
            try {
                var stages = new DatasetAnnotationImageStages(message -> {
                }, stage -> {
                    if (fail && stage == JigsawImageService.ProcessingStage.TRACE_BOARD) {
                        throw new IllegalStateException("test failure");
                    }
                });
                var input = new DatasetAnnotationImageStages.BoardStageInput(photo, selection, rectified, mask,
                        output, pending, Set.of(), JigsawImageService.BoardOutlineAlgorithm.STANDARD);
                if (fail) {
                    assertEquals("test failure", assertThrows(IllegalStateException.class,
                            () -> stages.process(input)).getMessage());
                } else if (failPreview) {
                    assertThrows(CvException.class, () -> stages.process(input));
                } else {
                    stages.process(input);
                }
                assertFalse(photo.empty());
                assertFalse(rectified.image().empty());
                assertFalse(mask.empty());
                assertEquals(0, board.releases);
                assertEquals(0, foreground.releases);
                assertEquals(0, occlusion.releases);
                assertFalse(board.empty());
                assertFalse(foreground.empty());
                assertFalse(occlusion.empty());
            } finally {
                mask.release();
            }
        } finally {
            photo.release();
        }
        assertEquals(1, board.releases);
        assertEquals(1, foreground.releases);
        assertEquals(1, occlusion.releases);
    }

    @Test
    void workerFailureIsPropagatedAndCloseDoesNotReplaceIt() {
        IllegalStateException failure = new IllegalStateException("worker failure");
        FutureTask<BoardCut> task = new FutureTask<>(() -> {
            throw failure;
        });
        Thread worker = new Thread(task, "board-cut-failure-test");
        worker.start();
        try (var pending = new PendingBoardCut(worker, task)) {
            assertSame(failure, assertThrows(IllegalStateException.class, pending::await));
        }
    }

    @Test
    void closeWaitsForWorkerAndRestoresInterrupt() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountingMat board = new CountingMat(CvType.CV_8UC3);
        CountingMat foreground = new CountingMat(CvType.CV_8UC4);
        FutureTask<BoardCut> task = new FutureTask<>(() -> {
            release.await();
            return new BoardCut(board, null, foreground, null);
        });
        Thread worker = new Thread(task, "board-cut-interruption-test");
        worker.start();
        Thread caller = Thread.currentThread();
        AtomicBoolean waited = new AtomicBoolean();
        Thread releaser = new Thread(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                if (caller.getState() == Thread.State.WAITING) {
                    waited.set(true);
                    break;
                }
                Thread.onSpinWait();
            }
            release.countDown();
        });
        Thread.currentThread().interrupt();
        try {
            releaser.start();
            new PendingBoardCut(worker, task).close();
            assertTrue(waited.get(), "close should wait for the worker");
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(worker.isAlive());
            assertEquals(1, board.releases);
            assertEquals(1, foreground.releases);
        } finally {
            Thread.interrupted();
            release.countDown();
            worker.join();
            releaser.join();
        }
    }

    private static final class CountingMat extends Mat {
        private int releases;

        CountingMat(int type) {
            super(80, 80, type, new Scalar(0, 0, 0, 255));
        }

        @Override
        public void release() {
            releases++;
            super.release();
        }
    }
}
