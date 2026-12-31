package com.jigsaw.solver.client;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.jigsaw.solver.cli.render.DesktopSolveRenderer;
import com.jigsaw.solver.image.CoordinatePoint;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.PieceGeometry;
import com.jigsaw.solver.image.SolveRenderer;

import nu.pattern.OpenCV;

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
    void publicTransformBackedGeometryMapsAndInvertsPixelCoordinates() {
        var transform = CoordinateTransform.affine("rectified-board", "rectified-workspace",
                120, 160, 230, 80, 0, -0.5, 100, 0.5, 0, 10);
        var mapping = new SolveRenderer.BoardToWorkspace(100, 10, 0.5, transform);
        CoordinatePoint mapped = mapping.map(20, 40);
        assertEquals(80, mapped.x(), 1e-9);
        assertEquals(20, mapped.y(), 1e-9);
        CoordinatePoint restored = mapping.transform().inverse().map(mapped.x(), mapped.y());
        assertEquals(20, restored.x(), 1e-9);
        assertEquals(40, restored.y(), 1e-9);
        assertEquals(0.5, mapping.scaleAt(20, 40), 1e-9);
        assertThrows(UnsupportedOperationException.class, () -> transform.matrix().set(0, 7.0));
        assertThrows(IllegalArgumentException.class, () -> new CoordinateTransform(
                "a", "b", "millimeter", 2, 2, 2, 2, List.of(1.0, 0.0, 0.0,
                        0.0, 1.0, 0.0, 0.0, 0.0, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> new CoordinateTransform(
                "a", "b", "pixel", 2, 2, 2, 2, List.of(1.0, 2.0, 3.0,
                        2.0, 4.0, 6.0, 0.0, 0.0, 1.0)));
        var projective = new CoordinateTransform("a", "b", "pixel", 2, 2, 2, 2,
                List.of(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0));
        assertThrows(IllegalArgumentException.class, () -> projective.map(-1, 0));
        var equivalentIdentity = new CoordinateTransform("a", "b", "pixel", 2, 2, 2, 2,
                List.of(1e-10, 0.0, 0.0, 0.0, 1e-10, 0.0, 0.0, 0.0, 1e-10));
        assertEquals(1, equivalentIdentity.map(1, 0).x(), 1e-9);
        assertEquals(1, equivalentIdentity.similarityScale(), 1e-9);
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
        var pieceTransform = CoordinateTransform.affine("canonical-cutout", "rectified-workspace",
                20, 20, 230, 80, 1, 0, 10, 0, 1, 10);
        var piece = new SolveRenderer.PieceGeometry("p", new SolveRenderer.Bounds(10, 10, 20, 20),
                contour, List.of(), Optional.of(cutoutPath), 0, pieceTransform);
        var slot = new SolveRenderer.SlotGeometry("custom-slot", new SolveRenderer.Bounds(10, 10, 20, 20),
                contour, 1);
        var boardTransform = CoordinateTransform.affine("rectified-board", "rectified-workspace",
                120, 160, 230, 80, 0.5, 0, 100, 0, 0.5, 0);
        var board = new SolveRenderer.BoardGeometry(directory.resolve("unused-board.jpg"), 120, 160,
                Optional.empty(), Optional.of(new SolveRenderer.BoardToWorkspace(100, 0, 0.5, boardTransform)),
                List.of(slot));
        var geometry = new SolveRenderer.Geometry(directory, Optional.empty(), List.of(piece), Optional.of(board));
        var match = new JigsawImageService.SlotMatch("custom-slot", "p", 0, 1, 0, null,
                0.9, 1, 1, true, 60.0, 60.0, true, true);
        var data = new JigsawImageService.SolveData(directory, workspacePath, workspacePath, 230, 80, 230, 80,
                List.of(), 1, false, "", List.of(match), List.of(match));
        Path output = directory.resolve("result.gif");
        List<String> progress = new ArrayList<>();
        new DesktopSolveRenderer().render(new SolveRenderer.Request(output, data,
                JigsawImageService.SolveAlgorithm.GENETIC, true, geometry, progress::add));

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
