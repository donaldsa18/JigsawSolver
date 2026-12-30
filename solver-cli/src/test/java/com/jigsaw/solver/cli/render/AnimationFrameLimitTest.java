package com.jigsaw.solver.cli.render;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.PieceGeometry;
import com.jigsaw.solver.image.SolveRenderer;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.Videoio;

import java.awt.Color;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.metadata.IIOMetadataNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimationFrameLimitTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void videoAndGifPlaceThePieceInTheNextFrame(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(80, 230, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat cutout = new Mat(20, 20, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        List<SolveRenderer.Point> contour = List.of(new SolveRenderer.Point(10, 10),
                new SolveRenderer.Point(29, 10), new SolveRenderer.Point(29, 29),
                new SolveRenderer.Point(10, 29));
        var bounds = new SolveRenderer.Bounds(10, 10, 20, 20);
        var piece = new SolveRenderer.PieceGeometry("p", bounds, contour, List.of(), Optional.empty(), 0);
        var slot = new SolveRenderer.SlotGeometry("s", bounds, contour, 1);
        var board = new SolveRenderer.BoardGeometry(directory.resolve("board.png"), 60, 80,
                Optional.empty(), Optional.of(new SolveRenderer.BoardToWorkspace(100, 0, 1)), List.of(slot));
        var geometry = new SolveRenderer.Geometry(directory, Optional.empty(), List.of(piece), Optional.of(board));
        var match = new JigsawImageService.SlotMatch("s", "p", 0, 1, 0, null,
                0.9, 1, 1, true, 20.0, 20.0, false, true);
        Path workspacePath = directory.resolve("workspace.png");
        var data = new JigsawImageService.SolveData(directory, workspacePath, null, 230, 80, 0, 0,
                List.of(), 1, false, "", List.of(match), List.of(match));
        try {
            for (boolean gif : new boolean[] {false, true}) {
                Path output = directory.resolve("placements" + (gif ? ".gif" : ".mp4"));
                List<String> messages = new ArrayList<>();
                var request = new SolveRenderer.Request(output, data,
                        JigsawImageService.SolveAlgorithm.BASELINE, gif, geometry, messages::add);
                SolveAnimation.write(request, workspace, Map.of("p", cutout));
                assertTrue(messages.stream().anyMatch(
                        message -> message.contains("0/2 frames (0.0%)")));
                assertTrue(messages.stream().anyMatch(
                        message -> message.contains("2/2 frames (100.0%)")));
                if (gif) {
                    assertGif(output, 2);
                } else {
                    assertVideo(output, 2);
                }
            }
        } finally {
            cutout.release();
            workspace.release();
        }
    }

    private static void assertVideo(Path output, int limit) {
        VideoCapture capture = new VideoCapture(output.toString());
        Mat frame = new Mat();
        try {
            assertTrue(capture.isOpened());
            assertEquals(limit, (int) capture.get(Videoio.CAP_PROP_FRAME_COUNT));
            double fps = capture.get(Videoio.CAP_PROP_FPS);
            assertEquals(15, fps, 0.002);
            for (int i = 0; i < limit; i++) {
                assertTrue(capture.read(frame));
            }
            double[] target = frame.get(104, 144);
            assertTrue(target[2] > 170 && target[1] < 100);
        } finally {
            frame.release();
            capture.release();
        }
    }

    private static void assertGif(Path output, int limit) throws Exception {
        try (var stream = ImageIO.createImageInputStream(output.toFile())) {
            var reader = ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream);
                assertEquals(limit, reader.getNumImages(true));
                int duration = 0;
                for (int i = 0; i < limit; i++) {
                    var metadata = reader.getImageMetadata(i);
                    var root = (IIOMetadataNode) metadata.getAsTree(metadata.getNativeMetadataFormatName());
                    var control = (IIOMetadataNode) root.getElementsByTagName("GraphicControlExtension").item(0);
                    duration += Integer.parseInt(control.getAttribute("delayTime"));
                }
                assertEquals(13, duration);
                assertTrue(new Color(reader.read(limit - 1).getRGB(132, 62)).getRed() > 200);
            } finally {
                reader.dispose();
            }
        }
    }

    @Test
    void includesEveryPlacementBeyondTheFormerFrameLimit(@TempDir Path directory) throws Exception {
        Mat workspace = new Mat(40, 100, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat cutout = new Mat(10, 10, CvType.CV_8UC4, new Scalar(0, 0, 240, 255));
        var bounds = new SolveRenderer.Bounds(5, 5, 10, 10);
        var contour = List.of(new SolveRenderer.Point(5, 5), new SolveRenderer.Point(14, 5),
                new SolveRenderer.Point(14, 14), new SolveRenderer.Point(5, 14));
        List<SolveRenderer.PieceGeometry> pieces = new ArrayList<>();
        List<SolveRenderer.SlotGeometry> slots = new ArrayList<>();
        List<JigsawImageService.SlotMatch> matches = new ArrayList<>();
        Map<String, Mat> cutouts = new HashMap<>();
        for (int i = 0; i < 1023; i++) {
            String pieceId = "p" + i;
            String slotId = "s" + i;
            pieces.add(new SolveRenderer.PieceGeometry(pieceId, bounds, contour, List.of(), Optional.empty(), 0));
            slots.add(new SolveRenderer.SlotGeometry(slotId, bounds, contour, 1));
            matches.add(new JigsawImageService.SlotMatch(slotId, pieceId, 0, 1, 0, null,
                    0.9, 1, 1, true, 10.0, 10.0, false, true));
            cutouts.put(pieceId, cutout);
        }
        var board = new SolveRenderer.BoardGeometry(directory.resolve("board.png"), 40, 40,
                Optional.empty(), Optional.of(new SolveRenderer.BoardToWorkspace(50, 0, 1)), slots);
        var geometry = new SolveRenderer.Geometry(directory, Optional.empty(), pieces, Optional.of(board));
        var data = new JigsawImageService.SolveData(directory, directory.resolve("workspace.png"), null,
                100, 40, 0, 0, List.of(), 1023, false, "", matches, matches);
        Path output = directory.resolve("default-limit.mp4");
        try {
            SolveAnimation.write(new SolveRenderer.Request(output, data,
                    JigsawImageService.SolveAlgorithm.BASELINE, false, geometry, message -> { }),
                    workspace, cutouts);
            VideoCapture capture = new VideoCapture(output.toString());
            try {
                assertTrue(capture.isOpened());
                assertEquals(1024, (int) capture.get(Videoio.CAP_PROP_FRAME_COUNT));
                assertEquals(15, capture.get(Videoio.CAP_PROP_FPS), 0.01);
            } finally {
                capture.release();
            }
        } finally {
            cutout.release();
            workspace.release();
        }
    }
}
