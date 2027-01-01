package com.jigsaw.solver.cli;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** Identifies strong rectangular borders in downloaded artwork without altering the image. */
final class MetArtworkFrameDetector {
    private static final int SIZE = 240;
    private static final double MINIMUM_EDGE_CONTRAST = 26;

    private MetArtworkFrameDetector() {
    }

    static boolean hasLikelyFrame(BufferedImage image) {
        return cropBounds(image) != null;
    }

    static Rectangle cropBounds(BufferedImage image) {
        BufferedImage scaled = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, SIZE, SIZE, null);
        } finally {
            graphics.dispose();
        }
        int top = edge(scaled, true, false);
        int bottom = edge(scaled, true, true);
        int left = edge(scaled, false, false);
        int right = edge(scaled, false, true);
        if (top == 0 || bottom == 0 || left == 0 || right == 0) {
            return null;
        }
        int x = (int) Math.ceil((double) left * image.getWidth() / SIZE);
        int y = (int) Math.ceil((double) top * image.getHeight() / SIZE);
        int endX = image.getWidth() - (int) Math.ceil((double) right * image.getWidth() / SIZE);
        int endY = image.getHeight() - (int) Math.ceil((double) bottom * image.getHeight() / SIZE);
        return new Rectangle(x, y, endX - x, endY - y);
    }

    private static int edge(BufferedImage image, boolean horizontal, boolean reverse) {
        double[] scores = new double[37];
        int first = 0;
        for (int depth = 1; depth <= 36; depth++) {
            int before = reverse ? SIZE - depth : depth - 1;
            int after = reverse ? SIZE - depth - 2 : depth + 1;
            long contrast = 0;
            for (int position = 24; position < SIZE - 24; position++) {
                int outside = horizontal ? image.getRGB(position, before) : image.getRGB(before, position);
                int inside = horizontal ? image.getRGB(position, after) : image.getRGB(after, position);
                for (int shift = 0; shift <= 16; shift += 8) {
                    contrast += Math.abs(((outside >> shift) & 255) - ((inside >> shift) & 255));
                }
            }
            scores[depth] = (double) contrast / (3 * (SIZE - 48));
            if (first == 0 && scores[depth] >= MINIMUM_EDGE_CONTRAST) {
                first = depth;
            }
        }
        if (first == 0) {
            return 0;
        }
        int limit = Math.min(36, first + 12);
        double strongest = scores[first];
        for (int depth = first + 1; depth <= limit; depth++) {
            strongest = Math.max(strongest, scores[depth]);
        }
        int inner = first;
        for (int depth = first + 1; depth <= limit; depth++) {
            if (scores[depth] >= MINIMUM_EDGE_CONTRAST && scores[depth] >= strongest * 0.4) {
                inner = depth;
            }
        }
        return inner + 1;
    }
}
