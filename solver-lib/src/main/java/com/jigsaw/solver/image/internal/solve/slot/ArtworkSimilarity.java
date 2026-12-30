package com.jigsaw.solver.image.internal.solve.slot;

import com.jigsaw.solver.image.JigsawImageService;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfInt;
import org.opencv.imgproc.Imgproc;

import java.util.List;

@FunctionalInterface
interface ArtworkSimilarity {
    double compare(Mat pieceLab, Mat referenceLab, Mat mask);

    static ArtworkSimilarity forAlgorithm(JigsawImageService.SolveAlgorithm algorithm) {
        return switch (algorithm) {
            case BASELINE -> ArtworkSimilarity::pixelDifference;
            case LAB_HISTOGRAM -> ArtworkSimilarity::histogram;
            case ZOLVER -> throw new IllegalArgumentException("Zolver does not use board-slot artwork matching.");
            case PUZZLESOLVER -> throw new IllegalArgumentException("PuzzleSolver does not use board-slot artwork matching.");
        };
    }

    private static double pixelDifference(Mat pieceLab, Mat referenceLab, Mat mask) {
        Mat difference = new Mat();
        try {
            Core.absdiff(pieceLab, referenceLab, difference);
            var mean = Core.mean(difference, mask);
            return Math.max(0, Math.min(1, 1 - (mean.val[1] + mean.val[2]) / 256));
        } finally {
            difference.release();
        }
    }

    private static double histogram(Mat pieceLab, Mat referenceLab, Mat mask) {
        Mat pieceHistogram = new Mat();
        Mat referenceHistogram = new Mat();
        MatOfInt channels = new MatOfInt(0, 1, 2);
        MatOfInt bins = new MatOfInt(8, 8, 8);
        MatOfFloat ranges = new MatOfFloat(0, 256, 0, 256, 0, 256);
        try {
            Imgproc.calcHist(List.of(pieceLab), channels, mask, pieceHistogram, bins, ranges);
            Imgproc.calcHist(List.of(referenceLab), channels, mask, referenceHistogram, bins, ranges);
            double distance = Imgproc.compareHist(pieceHistogram, referenceHistogram, Imgproc.HISTCMP_BHATTACHARYYA);
            return Math.max(0, Math.min(1, 1 - distance));
        } finally {
            pieceHistogram.release();
            referenceHistogram.release();
            channels.release();
            bins.release();
            ranges.release();
        }
    }
}
