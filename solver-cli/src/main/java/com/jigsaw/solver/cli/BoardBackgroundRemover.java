package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

final class BoardBackgroundRemover {
    private static final int MAXIMUM_GRABCUT_DIMENSION = 1600;

    Mat remove(Mat image) {
        if (image.empty() || image.channels() != 3 || image.cols() < 20 || image.rows() < 20) {
            throw new IllegalArgumentException("Board background removal requires a color image at least 20x20.");
        }

        double scale = Math.min(1, (double) MAXIMUM_GRABCUT_DIMENSION
                / Math.max(image.cols(), image.rows()));
        Mat workImage = new Mat();
        Imgproc.resize(image, workImage, new Size(
                Math.max(1, Math.round(image.cols() * scale)),
                Math.max(1, Math.round(image.rows() * scale))), 0, 0, Imgproc.INTER_AREA);
        Mat mask = new Mat(workImage.rows(), workImage.cols(), CvType.CV_8UC1,
                new Scalar(Imgproc.GC_PR_FGD));
        Mat backgroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        Mat foregroundModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        Mat foreground = new Mat();
        Mat probableForeground = new Mat();
        Mat alpha = new Mat();
        Mat outputAlpha = new Mat();
        Mat backgroundSeeds = backgroundSeedMask(workImage.rows(), workImage.cols(),
                Math.max(2, workImage.cols() / 16), Math.max(2, workImage.rows() / 16));
        List<Mat> channels = new ArrayList<>();
        Mat rgba = new Mat();
        try {
            mask.setTo(new Scalar(Imgproc.GC_BGD), backgroundSeeds);
            Imgproc.grabCut(workImage, mask, new Rect(), backgroundModel, foregroundModel,
                    5, Imgproc.GC_INIT_WITH_MASK);
            Core.compare(mask, new Scalar(Imgproc.GC_FGD), foreground, Core.CMP_EQ);
            Core.compare(mask, new Scalar(Imgproc.GC_PR_FGD), probableForeground, Core.CMP_EQ);
            Core.bitwise_or(foreground, probableForeground, alpha);
            if (workImage.cols() == image.cols() && workImage.rows() == image.rows()) {
                alpha.copyTo(outputAlpha);
            } else {
                Imgproc.resize(alpha, outputAlpha, image.size(), 0, 0, Imgproc.INTER_NEAREST);
            }
            Core.split(image, channels);
            channels.add(outputAlpha);
            Core.merge(channels, rgba);
            return rgba;
        } catch (RuntimeException | Error exception) {
            rgba.release();
            throw exception;
        } finally {
            workImage.release();
            mask.release();
            backgroundModel.release();
            foregroundModel.release();
            foreground.release();
            probableForeground.release();
            alpha.release();
            outputAlpha.release();
            backgroundSeeds.release();
            channels.forEach(Mat::release);
        }
    }

    private static Mat backgroundSeedMask(int rows, int columns, int seedWidth, int seedHeight) {
        Mat seeds = Mat.zeros(rows, columns, CvType.CV_8UC1);
        Imgproc.rectangle(seeds, new Rect(0, 0, seedWidth, seedHeight), new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(columns - seedWidth, 0, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(0, rows - seedHeight, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(seeds, new Rect(columns - seedWidth, rows - seedHeight, seedWidth, seedHeight),
                new Scalar(255), Imgproc.FILLED);
        return seeds;
    }
}
