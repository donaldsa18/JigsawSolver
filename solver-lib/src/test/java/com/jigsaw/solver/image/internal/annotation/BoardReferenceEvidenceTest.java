package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class BoardReferenceEvidenceTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void reusedCutoutFilesMatchDirectEncodingWithAndWithoutRefinedMask() throws Exception {
        Path directory = Path.of("target", "board-cutout-reuse-test");
        Files.createDirectories(directory);
        Mat original = new Mat(31, 47, CvType.CV_8UC4);
        Mat reference = new Mat(31, 47, CvType.CV_8UC3);
        Mat mask = new Mat(31, 47, CvType.CV_8U);
        Core.randu(original, 0, 256);
        Core.randu(reference, 0, 256);
        Core.randu(mask, 0, 256);
        try {
            // A refined mask first, so the unrefined case must overwrite its stale files.
            for (Mat refinedMask : new Mat[]{mask, null}) {
                Mat cutout = original.clone();
                try {
                    DatasetAnnotationImageStages.writeRefinementEvidence(cutout,
                            new BoardForegroundRefiner.Result(refinedMask, reference, "note", Map.of()), directory);
                    if (refinedMask != null) {
                        Core.insertChannel(refinedMask, cutout, 3);
                    }
                    DatasetAnnotationImageStages.writeBoardCutout(cutout, true, directory);
                    assertEncodes(original, directory.resolve("board-reference-original.png"));
                    assertEncodes(cutout, directory.resolve("board-reference-refined.png"));
                    assertEncodes(cutout, directory.resolve("board-region-background-removed.png"));
                } finally {
                    cutout.release();
                }
            }
            // Without a reference there is no evidence to reuse, even if stale files exist.
            DatasetAnnotationImageStages.writeBoardCutout(reference, false, directory);
            assertEncodes(reference, directory.resolve("board-region-background-removed.png"));
        } finally {
            original.release();
            reference.release();
            mask.release();
            deleteDirectory(directory);
        }
    }

    private static void assertEncodes(Mat expected, Path file) throws IOException {
        MatOfByte encoded = new MatOfByte();
        try {
            Imgcodecs.imencode(".png", expected, encoded);
            assertArrayEquals(encoded.toArray(), Files.readAllBytes(file), file.toString());
        } finally {
            encoded.release();
        }
    }

    private static void deleteDirectory(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(directory);
    }

    @Test
    void persistsOriginalRefinedChangesUncertaintyAndRejection() throws Exception {
        Path directory = Path.of("target", "board-reference-evidence-test");
        Files.createDirectories(directory);
        Mat original = new Mat(8, 8, CvType.CV_8UC4, new Scalar(50, 60, 70, 255));
        Mat reference = new Mat(8, 8, CvType.CV_8UC3, new Scalar(50, 60, 70));
        Mat mask = new Mat(8, 8, CvType.CV_8U, new Scalar(255));
        mask.put(1, 1, new byte[]{0});
        original.put(2, 2, new byte[]{50, 60, 70, 100});
        mask.put(2, 2, new byte[]{100});
        reference.put(3, 3, new byte[]{0, 0, 0});
        try {
            DatasetAnnotationImageStages.writeRefinementEvidence(original,
                    new BoardForegroundRefiner.Result(mask, reference, "accepted", Map.of("outcome", "refined-mask")),
                    directory);
            Mat raw = Imgcodecs.imread(directory.resolve("board-reference-original.png").toString(), -1);
            Mat refined = Imgcodecs.imread(directory.resolve("board-reference-refined.png").toString(), -1);
            Mat changes = Imgcodecs.imread(directory.resolve("board-reference-changes.png").toString(), 0);
            Mat uncertain = Imgcodecs.imread(directory.resolve("board-reference-uncertainty.png").toString(), 0);
            try {
                assertEquals(255, raw.get(1, 1)[3]);
                assertEquals(0, refined.get(1, 1)[3]);
                assertEquals(255, changes.get(1, 1)[0]);
                assertEquals(255, uncertain.get(1, 1)[0]);
                assertEquals(255, uncertain.get(2, 2)[0]);
                assertEquals(255, uncertain.get(3, 3)[0]);
                assertEquals(0, uncertain.get(4, 4)[0]);
            } finally {
                raw.release();
                refined.release();
                changes.release();
                uncertain.release();
            }
            JsonNode report = new ObjectMapper().readTree(directory.resolve("board-reference-quality.json").toFile());
            assertEquals(1, report.get("changedPixels").asInt());
            DatasetAnnotationImageStages.writeRefinementEvidence(original,
                    new BoardForegroundRefiner.Result(null, null, "rejected", Map.of("outcome", "rejected"), mask),
                    directory);
            report = new ObjectMapper().readTree(directory.resolve("board-reference-quality.json").toFile());
            assertEquals("rejected", report.get("reason").asText());
            assertEquals(0, report.get("changedPixels").asInt());
            assertEquals(64, report.get("uncertainPixels").asInt());
            Mat proposal = Imgcodecs.imread(directory.resolve("board-reference-rejected-proposal.png").toString(), -1);
            try {
                assertEquals(0, proposal.get(1, 1)[3]);
            } finally {
                proposal.release();
            }
        } finally {
            mask.release();
            reference.release();
            original.release();
            deleteDirectory(directory);
        }
    }
}
