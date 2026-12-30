package com.jigsaw.solver.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JigsawSolverCliTest {
    @Test
    void solvePublishesOneReportAndPrintsItsAnimationPath(@TempDir Path directory) throws Exception {
        Path artifacts = Files.createDirectories(directory.resolve("runs").resolve("annotation-test"));
        BufferedImage image = new BufferedImage(40, 40, BufferedImage.TYPE_3BYTE_BGR);
        ImageIO.write(image, "jpg", artifacts.resolve("loose-pieces-rectified.jpg").toFile());
        ImageIO.write(image, "jpg", artifacts.resolve("reference-image.jpg").toFile());
        Files.writeString(directory.resolve("annotations.json"), """
                {
                  "formatVersion": 1,
                  "artifactDirectory": "runs/annotation-test",
                  "photo": "photo.jpg",
                  "imageWidth": 40,
                  "imageHeight": 40,
                  "pieceCandidates": [],
                  "boardTrace": {"boardWidth": 40, "boardHeight": 40, "gaps": []}
                }
                """);
        var console = new java.io.ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new java.io.PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[] {"solve", directory.toString(), "-gif"}));
        } finally {
            System.setOut(original);
        }
        assertTrue(Files.isRegularFile(directory.resolve("matches.json")));
        assertTrue(console.toString().contains("solve-suggestions.gif"));
        try (var files = Files.walk(directory)) {
            assertEquals(2, files.filter(path -> path.toString().endsWith(".json")).count());
        }
    }

    @Test
    void parsesCommandsAndRejectsInvalidOptionsBeforeCallingTheImageLibrary() throws Exception {
        assertEquals(2, JigsawSolverCli.run(new String[0]));
        assertEquals(0, JigsawSolverCli.run(new String[] {"help"}));
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {"unknown"}));
        assertTrue(exception.getMessage().contains("Unknown command"));
        for (String removedCommand : List.of("extract-reference", "analyze", "experiment-slots")) {
            IllegalArgumentException removed = assertThrows(
                    IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {removedCommand}));
            assertTrue(removed.getMessage().contains("Unknown command"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"annotate", "photo.png", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-gif", "-gif"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-no-flip", "-no-flip"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score", "1.1"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-margin", "NaN"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {
                        "solve", "annotations", "-min-score", "0.5", "-min-score", "0.6"
                }));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "one.png", "two.png"}));
    }
}
