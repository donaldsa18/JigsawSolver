package com.jigsaw.solver.cli.render;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class SolveAnimationFrameCharacterizationTest {
    @Test
    void rendersEmptyFramesWithAndWithoutAlgorithmLabel() throws Exception {
        assertFrame(null);
        assertFrame(SolveAlgorithm.GENETIC);
    }

    private static void assertFrame(SolveAlgorithm algorithm) throws Exception {
        BufferedImage workspace = new BufferedImage(80, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D source = workspace.createGraphics();
        source.setColor(Color.BLUE);
        source.fillRect(0, 0, workspace.getWidth(), workspace.getHeight());
        source.dispose();
        BufferedImage actual = new BufferedImage(320, 100, BufferedImage.TYPE_INT_RGB);
        Method render = SolveAnimation.class.getDeclaredMethod("renderFrame", BufferedImage.class,
                BufferedImage.class, List.class, int.class, double.class, int.class,
                SolveAlgorithm.class, AssemblySummary.class);
        render.setAccessible(true);
        render.invoke(null, actual, workspace, List.of(), 0, 0.0, 1, algorithm, null);

        BufferedImage expected = new BufferedImage(320, 100, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = expected.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setColor(new Color(32, 32, 32));
            graphics.fillRect(0, 0, expected.getWidth(), expected.getHeight());
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
            graphics.drawString("No board-slot suggestions available", 12, 19);
            if (algorithm != null) {
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                graphics.drawString("Algorithm: genetic", 12, 35);
            }
            graphics.drawImage(workspace, 12, 42, null);
        } finally {
            graphics.dispose();
        }
        assertArrayEquals(expected.getRGB(0, 0, 320, 100, null, 0, 320),
                actual.getRGB(0, 0, 320, 100, null, 0, 320));
    }
}
