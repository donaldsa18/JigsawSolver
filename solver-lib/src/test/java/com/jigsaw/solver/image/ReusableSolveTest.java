package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReusableSolveTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void solvesWithoutDesktopRendererOrPublishedFiles(@TempDir Path directory) throws Exception {
        Path artifacts = Files.createDirectories(directory.resolve("runs").resolve("annotation-test"));
        Mat image = new Mat(30, 40, CvType.CV_8UC3, new Scalar(80, 80, 80));
        try {
            OpenCvImages.writeImage(artifacts.resolve("loose-pieces-rectified.jpg"), image);
            OpenCvImages.writeImage(artifacts.resolve("reference-image.jpg"), image);
        } finally {
            image.release();
        }
        ObjectMapper json = new ObjectMapper();
        ObjectNode annotations = json.valueToTree(new AnnotationData.Annotations(
                "photo.jpg", 40, 30, List.of(), List.of(), null, null, null, List.of(),
                1, "runs/annotation-test", null));
        annotations.set("boardTrace", json.valueToTree(Map.of("boardWidth", 40, "boardHeight", 30)));
        json.writeValue(directory.resolve("annotations.json").toFile(), annotations);

        JigsawImageService service = new JigsawImageService();
        var result = service.solveWithoutPublishing(directory, JigsawImageService.SolveOptions.defaults());
        assertEquals(40, result.workspaceWidth());
        assertTrue(result.detectedPieces().isEmpty());
        assertTrue(result.suggestions().isEmpty());
        assertTrue(result.note().contains("required annotation output is missing"));
        assertFalse(Files.exists(directory.resolve("matches.json")));

        IOException error = assertThrows(IOException.class,
                () -> service.solve(directory, JigsawImageService.SolveOptions.defaults()));
        assertTrue(error.getMessage().contains("No solve renderer"));
    }

    @Test
    void retainsMatcherOrderWhenPlacementFittingIsUnavailable() {
        var first = new BoardSlotMatch(
                "slot-0002", "first", 0, 1, 0, null, 0.9, 1, 0.4, true);
        var rejected = new BoardSlotMatch(
                "slot-0001", "rejected", 0, 1, 0, null, 0.8, 1, 0.2, false);
        var second = new BoardSlotMatch(
                "slot-0001", "second", 0, 1, 0, null, 0.7, 2, 0.2, true);
        var report = new BoardSlotReport(
                null, null, 2, false, "", List.of(first, rejected, second));
        var result = new BoardMatchingStage.Result(report, null);
        assertEquals(List.of(first, second), result.suggestions());
    }
}
