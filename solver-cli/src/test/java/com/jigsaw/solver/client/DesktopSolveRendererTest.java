package com.jigsaw.solver.client;

import com.jigsaw.solver.cli.render.DesktopSolveRenderer;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.PieceGeometry;
import com.jigsaw.solver.image.SolveRenderer;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopSolveRendererTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void publicScalingRulesRejectInvalidInputs() throws Exception {
        var points = List.of(new SolveRenderer.Point(0, 0), new SolveRenderer.Point(9, 0),
                new SolveRenderer.Point(9, 9), new SolveRenderer.Point(0, 9));
        var piece = new SolveRenderer.PieceGeometry("p", new SolveRenderer.Bounds(0, 0, 10, 10),
                points, List.of(), Optional.empty(), 0);
        assertEquals(1, PieceGeometry.sourceScale(piece, 100), 0.00001);
        assertEquals(1, PieceGeometry.destinationScale(points, 1, 10, 10, 0, false), 0.00001);
        assertThrows(IllegalArgumentException.class, () -> PieceGeometry.sourceScale(piece, 0));
        assertThrows(IllegalArgumentException.class,
                () -> PieceGeometry.destinationScale(List.of(), 1, 10, 10, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> PieceGeometry.destinationScale(points, 1, 0, 10, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> PieceGeometry.destinationScale(points, 1, 10, Double.NaN, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> PieceGeometry.destinationScale(List.of(new SolveRenderer.Point(Double.NaN, 0)),
                        1, 10, 10, 0, false));
    }

    @Test
    void rendersPublicRequestUsingSuppliedGeometryAndMatch(@TempDir Path directory) throws Exception {
        BufferedImage workspace = new BufferedImage(230, 80, BufferedImage.TYPE_INT_RGB);
        var graphics = workspace.createGraphics();
        graphics.setColor(Color.GRAY);
        graphics.fillRect(0, 0, 230, 80);
        graphics.dispose();
        Path workspacePath = directory.resolve("workspace.png");
        ImageIO.write(workspace, "png", workspacePath.toFile());
        BufferedImage cutout = new BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 20; y++) {
            for (int x = 0; x < 20; x++) {
                cutout.setRGB(x, y, (x < 10 ? Color.RED : Color.GREEN).getRGB());
            }
        }
        Path cutoutPath = directory.resolve("piece.png");
        ImageIO.write(cutout, "png", cutoutPath.toFile());
        List<SolveRenderer.Point> contour = List.of(new SolveRenderer.Point(10, 10),
                new SolveRenderer.Point(29, 10), new SolveRenderer.Point(29, 29),
                new SolveRenderer.Point(10, 29));
        var piece = new SolveRenderer.PieceGeometry("p", new SolveRenderer.Bounds(10, 10, 20, 20),
                contour, List.of(), Optional.of(cutoutPath), 0);
        var slot = new SolveRenderer.SlotGeometry("custom-slot", new SolveRenderer.Bounds(10, 10, 20, 20),
                contour, 1);
        var board = new SolveRenderer.BoardGeometry(directory.resolve("unused-board.jpg"), 60, 80,
                Optional.empty(), Optional.of(new SolveRenderer.BoardToWorkspace(100, 0, 1)), List.of(slot));
        var geometry = new SolveRenderer.Geometry(directory, Optional.empty(), List.of(piece), Optional.of(board));
        var match = new JigsawImageService.SlotMatch("custom-slot", "p", 0, 1, 0, null,
                0.9, 1, 1, true, 30.0, 30.0, true, true);
        var data = new JigsawImageService.SolveData(directory, workspacePath, workspacePath, 230, 80, 230, 80,
                List.of(), 1, false, "", List.of(match), List.of(match));
        Path output = directory.resolve("result.gif");
        List<String> progress = new ArrayList<>();
        new DesktopSolveRenderer().render(new SolveRenderer.Request(output, data,
                JigsawImageService.SolveAlgorithm.BASELINE, true, geometry, progress::add));

        assertTrue(progress.get(0).contains("Board piece size is unavailable"));
        assertTrue(progress.stream().anyMatch(message -> message.contains("0/2 frames (0.0%)")));
        assertTrue(progress.stream().anyMatch(message -> message.contains("2/2 frames (100.0%)")));
        try (var stream = ImageIO.createImageInputStream(output.toFile())) {
            var reader = ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream);
                var last = reader.read(reader.getNumImages(true) - 1);
                assertTrue(new Color(last.getRGB(137, 76)).getGreen() > 150);
                assertTrue(new Color(last.getRGB(147, 76)).getRed() > 200);
            } finally {
                reader.dispose();
            }
        }
    }
}
