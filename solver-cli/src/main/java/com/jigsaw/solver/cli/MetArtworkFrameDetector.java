package com.jigsaw.solver.cli;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** Identifies strong rectangular borders in downloaded artwork without altering the image. */
final class MetArtworkFrameDetector {
    private static final int SIZE = 240;
    private static final double MINIMUM_EDGE_CONTRAST = 26;

    private MetArtworkFrameDetector() {
    }

    static boolean hasLikelyFrame(BufferedImage image) {
        BufferedImage scaled = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, SIZE, SIZE, null);
        } finally {
            graphics.dispose();
        }
        return hasEdge(scaled, true, false) && hasEdge(scaled, true, true)
                && hasEdge(scaled, false, false) && hasEdge(scaled, false, true);
    }

    private static boolean hasEdge(BufferedImage image, boolean horizontal, boolean reverse) {
        for (int depth = 1; depth <= 36; depth++) {
            int before = reverse ? SIZE - depth : depth - 1;
            int after = reverse ? SIZE - depth - 2 : depth + 1;
            long contrast = 0;
            for (int position = 24; position < SIZE - 24; position++) {
                int first = horizontal ? image.getRGB(position, before) : image.getRGB(before, position);
                int second = horizontal ? image.getRGB(position, after) : image.getRGB(after, position);
                for (int shift = 0; shift <= 16; shift += 8) {
                    contrast += Math.abs(((first >> shift) & 255) - ((second >> shift) & 255));
                }
            }
            if (contrast >= MINIMUM_EDGE_CONTRAST * 3 * (SIZE - 48)) {
                return true;
            }
        }
        return false;
    }
}
