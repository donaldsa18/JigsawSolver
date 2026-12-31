package com.jigsaw.solver.image.internal.opencv;

import java.util.stream.IntStream;

import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Gaussian blur over horizontal stripes. OpenCV filters floating-point images on a single thread; each stripe reads
 * its neighboring rows from the full image, so the result is bit-identical to blurring the whole image at once.
 */
public final class ParallelBlur {
    private static final int MINIMUM_STRIPE_ROWS = 32;

    private ParallelBlur() {
    }

    /** Same result as {@code Imgproc.GaussianBlur(source, destination, new Size(), sigma)}; may be in place. */
    public static void gaussian(Mat source, Mat destination, double sigma) {
        int stripes = Math.min(Runtime.getRuntime().availableProcessors(), source.rows() / MINIMUM_STRIPE_ROWS);
        if (stripes < 2) {
            Imgproc.GaussianBlur(source, destination, new Size(), sigma);
            return;
        }
        // Stripes must not overwrite rows that their neighbors still have to read.
        Mat result = new Mat(source.size(), source.type());
        try {
            IntStream.range(0, stripes).parallel().forEach(stripe -> {
                int from = (int) ((long) stripe * source.rows() / stripes);
                int to = (int) ((stripe + 1L) * source.rows() / stripes);
                Mat input = source.rowRange(from, to);
                Mat output = result.rowRange(from, to);
                try {
                    Imgproc.GaussianBlur(input, output, new Size(), sigma);
                } finally {
                    input.release();
                    output.release();
                }
            });
            result.copyTo(destination);
        } finally {
            result.release();
        }
    }
}
