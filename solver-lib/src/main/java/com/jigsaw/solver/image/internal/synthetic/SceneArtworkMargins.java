package com.jigsaw.solver.image.internal.synthetic;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.opencv.core.Mat;
import org.opencv.core.Rect;

/** Conservatively removes narrow black scan bars before either artwork sampling path. */
final class SceneArtworkMargins {
    private static final Logger LOG = Logger.getLogger(SceneArtworkMargins.class.getName());

    private SceneArtworkMargins() {
    }

    static Mat crop(Mat source) {
        int top = border(source, true, false);
        int bottom = border(source, true, true);
        int left = border(source, false, false);
        int right = border(source, false, true);
        if (top + bottom + left + right == 0) {
            return source.clone();
        }
        Rect bounds = new Rect(left, top, source.cols() - left - right, source.rows() - top - bottom);
        Mat view = source.submat(bounds);
        try {
            if (LOG.isLoggable(Level.INFO)) {
                LOG.info("Trimmed narrow black artwork scan margins: " + bounds);
            }
            return view.clone();
        } finally {
            view.release();
        }
    }

    private static int border(Mat source, boolean horizontal, boolean reverse) {
        int depth = horizontal ? source.rows() : source.cols();
        int length = horizontal ? source.cols() : source.rows();
        int limit = depth / 20;
        for (int offset = 0; offset <= limit; offset++) {
            int index = reverse ? depth - offset - 1 : offset;
            int dark = 0;
            int bright = 0;
            for (int sample = 0; sample < Math.min(length, 256); sample++) {
                int position = (int) ((long) sample * length / Math.min(length, 256));
                double[] pixel = source.get(horizontal ? index : position, horizontal ? position : index);
                double maximum = Math.max(pixel[0], Math.max(pixel[1], pixel[2]));
                if (maximum <= 18) {
                    dark++;
                }
                if (maximum > 40) {
                    bright++;
                }
            }
            int samples = Math.min(length, 256);
            if (offset == 0 && dark < samples * 0.98) {
                return 0;
            }
            if (offset > 0 && bright >= samples * 0.98) {
                return offset;
            }
        }
        return 0;
    }
}
