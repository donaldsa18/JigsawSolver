package com.jigsaw.solver.image.internal.solve.zolver;

import java.io.IOException;

import org.opencv.core.Mat;

/** Exposes the same pose pivot used by Zolver's assembly validation. */
public final class ZolverColorCenter {
    private ZolverColorCenter() {
    }

    public static double[] extract(String id, Mat image, boolean artworkAvailable) throws IOException {
        var result = ZolverPieceExtractor.extract(id, image, artworkAvailable);
        return new double[]{result.centerX(), result.centerY()};
    }
}
