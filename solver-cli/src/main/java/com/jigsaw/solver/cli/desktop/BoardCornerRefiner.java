package com.jigsaw.solver.cli.desktop;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

final class BoardCornerRefiner {
    private static final double SEARCH_RANGE_FRACTION = 0.06;
    private static final double REFERENCE_SEARCH_RANGE_FRACTION = 0.18;
    private static final int LOCAL_SEARCH_RADIUS = 2;
    private static final int TEXTURE_OFFSET = 8;
    private static final int REFERENCE_TEXTURE_OFFSET = 4;
    private static final double TRANSLATION_MINIMUM_IMPROVEMENT = 1.30;
    private static final double TRANSLATION_MINIMUM_EDGE_SUPPORT = 0.75;

    List<Point> refine(BufferedImage image, List<Point> corners) {
        return refine(image, corners, SEARCH_RANGE_FRACTION, TEXTURE_OFFSET, false);
    }

    List<Point> refineReference(BufferedImage image, List<Point> corners) {
        return refine(image, corners, REFERENCE_SEARCH_RANGE_FRACTION, REFERENCE_TEXTURE_OFFSET, true);
    }

    private static List<Point> translateReference(
            BufferedImage image, List<Point> corners, List<Line> lines, byte[] gray, double shortestSide) {
        int range = Math.min(20, Math.max(8, (int) Math.round(shortestSide * REFERENCE_SEARCH_RANGE_FRACTION)));
        double[][] scores = new double[4][range * 2 + 1];
        double[] maxima = new double[4];
        double originalScore = 0;
        for (int index = 0; index < lines.size(); index++) {
            Line line = lines.get(index);
            int sampleCount = Math.max(24, Math.min(320, (int) Math.round(line.length() * 0.65)));
            for (int offset = -range; offset <= range; offset++) {
                scores[index][offset + range] = score(
                        line, offset, gray, image.getWidth(), image.getHeight(), sampleCount, 0);
                maxima[index] = Math.max(maxima[index], scores[index][offset + range]);
            }
            originalScore += scores[index][range];
        }
        double bestScore = originalScore;
        int bestX = 0;
        int bestY = 0;
        // Approximate translation scores using each edge's normal displacement.
        for (int dx = -range; dx <= range; dx++) {
            for (int dy = -range; dy <= range; dy++) {
                if (!translationInside(image, corners, dx, dy)) {
                    continue;
                }
                boolean inside = true;
                double candidate = 0;
                int supportedEdges = 0;
                for (int index = 0; index < lines.size(); index++) {
                    Line line = lines.get(index);
                    int offset = (int) Math.round(line.normalX() * dx + line.normalY() * dy);
                    if (Math.abs(offset) > range) {
                        inside = false;
                        break;
                    }
                    double edgeScore = scores[index][offset + range];
                    if (edgeScore < maxima[index] * 0.5) {
                        inside = false;
                        break;
                    }
                    if (edgeScore >= maxima[index] * TRANSLATION_MINIMUM_EDGE_SUPPORT) {
                        supportedEdges++;
                    }
                    candidate += edgeScore;
                }
                int comparison = Double.compare(candidate, bestScore);
                if (inside && supportedEdges >= 3 && (comparison > 0 || (comparison == 0
                        && dx * dx + dy * dy < bestX * bestX + bestY * bestY))) {
                    bestScore = candidate;
                    bestX = dx;
                    bestY = dy;
                }
            }
        }
        if (bestScore <= originalScore * TRANSLATION_MINIMUM_IMPROVEMENT + 2.0) {
            return copy(corners);
        }
        List<Point> translated = new ArrayList<>(4);
        for (Point corner : corners) {
            translated.add(new Point(corner.x + bestX, corner.y + bestY));
        }
        return List.copyOf(translated);
    }

    private static boolean translationInside(BufferedImage image, List<Point> corners, int dx, int dy) {
        for (Point corner : corners) {
            if (corner.x + dx < 0 || corner.x + dx >= image.getWidth()
                    || corner.y + dy < 0 || corner.y + dy >= image.getHeight()) {
                return false;
            }
        }
        return true;
    }

    private List<Point> refine(
            BufferedImage image, List<Point> corners, double searchRangeFraction, int textureOffset,
            boolean searchTranslation) {
        if (corners == null || corners.size() != 4 || !isValidQuad(corners)) {
            throw new IllegalArgumentException("A valid four-corner selection is required.");
        }

        byte[] gray = toGrayscale(image);
        List<Line> lines = new ArrayList<>(4);
        double shortestSide = Double.POSITIVE_INFINITY;
        for (int index = 0; index < 4; index++) {
            Point start = corners.get(index);
            Point end = corners.get((index + 1) % 4);
            double dx = end.x - start.x;
            double dy = end.y - start.y;
            double length = Math.hypot(dx, dy);
            shortestSide = Math.min(shortestSide, length);
            lines.add(new Line(start, end, -dy / length, dx / length));
        }

        if (searchTranslation) {
            List<Point> translated = translateReference(image, corners, lines, gray, shortestSide);
            if (!translated.equals(corners)) {
                return translated;
            }
        }

        int searchRange = Math.max(2, (int) Math.round(shortestSide * searchRangeFraction));
        List<Line> adjustedLines = new ArrayList<>(4);
        boolean adjusted = false;
        for (Line line : lines) {
            int offset = bestOffset(line, gray, image.getWidth(), image.getHeight(), searchRange, textureOffset);
            adjusted |= offset != 0;
            adjustedLines.add(line.shifted(offset));
        }
        if (!adjusted) {
            return copy(corners);
        }

        List<Point> refined = new ArrayList<>(4);
        for (int index = 0; index < 4; index++) {
            Point intersection = intersection(
                    adjustedLines.get((index + 3) % 4),
                    adjustedLines.get(index));
            if (intersection == null
                    || intersection.distance(corners.get(index)) > searchRange * 2.5
                    || intersection.x < 0 || intersection.x >= image.getWidth()
                    || intersection.y < 0 || intersection.y >= image.getHeight()) {
                return copy(corners);
            }
            refined.add(intersection);
        }

        if (!isValidQuad(refined) || !hasSimilarArea(corners, refined)) {
            return copy(corners);
        }
        return List.copyOf(refined);
    }

    private static int bestOffset(
            Line line, byte[] gray, int width, int height, int searchRange, int textureOffset) {
        int sampleCount = Math.max(24, Math.min(320, (int) Math.round(line.length() * 0.65)));
        double bestScore = score(line, 0, gray, width, height, sampleCount, textureOffset);
        int bestOffset = 0;
        for (int offset = -searchRange; offset <= searchRange; offset++) {
            double candidateScore = score(line, offset, gray, width, height, sampleCount, textureOffset);
            if (candidateScore > bestScore * 1.08 + 0.5) {
                bestScore = candidateScore;
                bestOffset = offset;
            }
        }
        return bestOffset;
    }

    private static double score(
            Line line, int offset, byte[] gray, int width, int height, int sampleCount, int textureOffset) {
        double total = 0;
        int samples = 0;
        for (int index = 0; index < sampleCount; index++) {
            double ratio = 0.12 + 0.76 * index / (sampleCount - 1);
            double x = line.start().x + (line.end().x - line.start().x) * ratio
                    + line.normalX() * offset;
            double y = line.start().y + (line.end().y - line.start().y) * ratio
                    + line.normalY() * offset;
            double strongestGradient = 0;
            for (int localOffset = -LOCAL_SEARCH_RADIUS; localOffset <= LOCAL_SEARCH_RADIUS; localOffset++) {
                int sampleX = (int) Math.round(x + line.normalX() * localOffset);
                int sampleY = (int) Math.round(y + line.normalY() * localOffset);
                if (sampleX < 1 || sampleX >= width - 1 || sampleY < 1 || sampleY >= height - 1) {
                    continue;
                }
                double gradientX = grayAt(gray, width, sampleX + 1, sampleY)
                        - grayAt(gray, width, sampleX - 1, sampleY);
                double gradientY = grayAt(gray, width, sampleX, sampleY + 1)
                        - grayAt(gray, width, sampleX, sampleY - 1);
                strongestGradient = Math.max(strongestGradient,
                        Math.abs(gradientX * line.normalX() + gradientY * line.normalY()));
            }
            double insideTexture = textureOffset == 0
                    ? 0
                    : textureAt(
                            gray, width, height,
                            x + line.normalX() * (offset + textureOffset),
                            y + line.normalY() * (offset + textureOffset));
            double outsideTexture = textureOffset == 0
                    ? 0
                    : textureAt(
                            gray, width, height,
                            x + line.normalX() * (offset - textureOffset),
                            y + line.normalY() * (offset - textureOffset));
            total += strongestGradient + 0.8 * Math.max(0, insideTexture - outsideTexture);
            samples++;
        }
        return samples == 0 ? 0 : total / samples;
    }

    private static double textureAt(byte[] gray, int width, int height, double x, double y) {
        double total = 0;
        int samples = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int sampleX = (int) Math.round(x + dx);
                int sampleY = (int) Math.round(y + dy);
                if (sampleX < 1 || sampleX >= width - 1 || sampleY < 1 || sampleY >= height - 1) {
                    continue;
                }
                double gradientX = grayAt(gray, width, sampleX + 1, sampleY)
                        - grayAt(gray, width, sampleX - 1, sampleY);
                double gradientY = grayAt(gray, width, sampleX, sampleY + 1)
                        - grayAt(gray, width, sampleX, sampleY - 1);
                total += Math.hypot(gradientX, gradientY);
                samples++;
            }
        }
        return samples == 0 ? 0 : total / samples;
    }

    private static byte[] toGrayscale(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        byte[] gray = new byte[pixels.length];
        for (int index = 0; index < pixels.length; index++) {
            int pixel = pixels[index];
            int red = (pixel >>> 16) & 0xff;
            int green = (pixel >>> 8) & 0xff;
            int blue = pixel & 0xff;
            gray[index] = (byte) ((red * 299 + green * 587 + blue * 114) / 1000);
        }
        return gray;
    }

    private static int grayAt(byte[] gray, int width, int x, int y) {
        return gray[y * width + x] & 0xff;
    }

    private static Point intersection(Line first, Line second) {
        double firstX = first.end().x - first.start().x;
        double firstY = first.end().y - first.start().y;
        double secondX = second.end().x - second.start().x;
        double secondY = second.end().y - second.start().y;
        double denominator = firstX * secondY - firstY * secondX;
        if (Math.abs(denominator) < 1e-6) {
            return null;
        }
        double offsetX = second.start().x - first.start().x;
        double offsetY = second.start().y - first.start().y;
        double ratio = (offsetX * secondY - offsetY * secondX) / denominator;
        return point(first.start().x + ratio * firstX, first.start().y + ratio * firstY);
    }

    private static boolean isValidQuad(List<Point> points) {
        double sign = 0;
        for (int index = 0; index < 4; index++) {
            Point first = points.get(index);
            Point second = points.get((index + 1) % 4);
            Point third = points.get((index + 2) % 4);
            double cross = (second.x - first.x) * (third.y - second.y)
                    - (second.y - first.y) * (third.x - second.x);
            if (Math.abs(cross) < 1e-6) {
                return false;
            }
            if (sign == 0) {
                sign = Math.signum(cross);
            } else if (Math.signum(cross) != sign) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasSimilarArea(List<Point> original, List<Point> refined) {
        double originalArea = area(original);
        double refinedArea = area(refined);
        return originalArea > 0 && refinedArea >= originalArea * 0.7 && refinedArea <= originalArea * 1.3;
    }

    private static double area(List<Point> points) {
        double area = 0;
        for (int index = 0; index < 4; index++) {
            Point current = points.get(index);
            Point next = points.get((index + 1) % 4);
            area += current.x * next.y - next.x * current.y;
        }
        return Math.abs(area / 2);
    }

    private static List<Point> copy(List<Point> points) {
        return points.stream().map(Point::new).toList();
    }

    private static Point point(double x, double y) {
        return new Point((int) Math.round(x), (int) Math.round(y));
    }

    private record Line(Point start, Point end, double normalX, double normalY) {
        private double length() {
            return start.distance(end);
        }

        private Line shifted(int offset) {
            return new Line(
                    point(start.x + normalX * offset, start.y + normalY * offset),
                    point(end.x + normalX * offset, end.y + normalY * offset),
                    normalX,
                    normalY);
        }
    }
}
