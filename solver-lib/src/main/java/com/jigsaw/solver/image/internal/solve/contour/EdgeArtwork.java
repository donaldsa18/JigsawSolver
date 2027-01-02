package com.jigsaw.solver.image.internal.solve.contour;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.opencv.core.Mat;
import org.opencv.core.Point;

/** Interior Lab edge samples and bounded alignment shared by contour assemblers. */
public final class EdgeArtwork {
    private EdgeArtwork() {
    }

    public static double[] sample(Mat lab, Mat alpha, Point point) throws IOException {
        List<List<Double>> channels = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (int y = Math.max(0, (int) point.y - 3); y <= Math.min(lab.rows() - 1, (int) point.y + 3); y++) {
            for (int x = Math.max(0, (int) point.x - 3); x <= Math.min(lab.cols() - 1, (int) point.x + 3); x++) {
                if (alpha.get(y, x)[0] >= 128) {
                    double[] pixel = lab.get(y, x);
                    for (int channel = 0; channel < 3; channel++) {
                        channels.get(channel).add(pixel[channel]);
                    }
                }
            }
        }
        if (channels.get(0).isEmpty()) {
            throw new IOException("Piece edge has no opaque artwork pixels.");
        }
        double[] result = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            channels.get(channel).sort(Double::compare);
            result[channel] = channels.get(channel).get(channels.get(channel).size() / 2);
        }
        return result;
    }

    public static double distance(double[][] first, double[][] second) {
        int samples = Math.max(first.length, second.length);
        double[] previous = new double[samples + 1];
        double[] current = new double[samples + 1];
        int[] previousCount = new int[samples + 1];
        int[] currentCount = new int[samples + 1];
        Arrays.fill(previous, Double.POSITIVE_INFINITY);
        previous[0] = 0;
        for (int i = 1; i <= samples; i++) {
            Arrays.fill(current, Double.POSITIVE_INFINITY);
            for (int j = Math.max(1, i - 2); j <= Math.min(samples, i + 2); j++) {
                double cost = previous[j - 1];
                int count = previousCount[j - 1];
                if (previous[j] < cost) {
                    cost = previous[j];
                    count = previousCount[j];
                }
                if (current[j - 1] < cost) {
                    cost = current[j - 1];
                    count = currentCount[j - 1];
                }
                int a = (i - 1) * (first.length - 1) / (samples - 1);
                int b = (samples - j) * (second.length - 1) / (samples - 1);
                current[j] = cost + colorDistance(first[a], second[b]);
                currentCount[j] = count + 1;
            }
            double[] swap = previous;
            previous = current;
            current = swap;
            int[] countSwap = previousCount;
            previousCount = currentCount;
            currentCount = countSwap;
        }
        return previous[samples] / previousCount[samples];
    }

    public static double colorDistance(double[] first, double[] second) {
        return Math.hypot(first[1] - second[1], first[2] - second[2]) / 255;
    }
}
