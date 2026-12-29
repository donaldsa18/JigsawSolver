package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "runReferenceCorrectionExperiment", matches = "true")
class ReferenceCorrectionExperimentTest {
    private static final int TILE_COUNT = 8;
    private static final int MINIMUM_ALPHA = 200;
    private static final int EMPTY_REFERENCE_THRESHOLD = 3;
    private static final int HUE_BIN_COUNT = 12;
    private static final double MINIMUM_CHROMA_FOR_GAIN = 5;
    private static final int COMPARISON_COLUMNS = 3;
    private static final int CELL_WIDTH = 600;
    private static final int CELL_HEIGHT = 500;
    private static final int IMAGE_WIDTH = 570;
    private static final int IMAGE_HEIGHT = 420;

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void comparesResidualCorrectionsOnHeldOutPixels() throws IOException {
        Path rawPath = configuredPath(
                "referenceRawImage", "target/reference-approaches/raw-aligned.png");
        Path affinePath = configuredPath(
                "referenceAffineImage", "target/reference-approaches/affine.png");
        Path boardPath = configuredPath(
                "referenceBoardImage", "target/reference-dewarp-sample/board-region-background-removed.png");
        Path outputDirectory = configuredPath(
                "referenceOutputDirectory", "target/reference-sequential-experiments");

        assertEquals(
                2.0425,
                deltaE00(50.0, 2.6772, -79.7751, 50.0, 0.0, -82.7485),
                0.0001,
                "CIEDE2000 implementation does not match the published reference vector.");
        assertTrue(Files.isRegularFile(rawPath), "Raw aligned reference not found: " + rawPath);
        assertTrue(Files.isRegularFile(affinePath), "Affine reference not found: " + affinePath);
        assertTrue(Files.isRegularFile(boardPath), "Background-removed board not found: " + boardPath);
        Files.createDirectories(outputDirectory);

        Mat raw = Imgcodecs.imread(rawPath.toString(), Imgcodecs.IMREAD_COLOR);
        Mat affine = Imgcodecs.imread(affinePath.toString(), Imgcodecs.IMREAD_COLOR);
        Mat boardRgba = Imgcodecs.imread(boardPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat boardBgr = new Mat();
        Mat boardAlpha = new Mat();
        Mat alignedBoardBgr = new Mat();
        Mat alignedBoardAlpha = new Mat();
        try {
            assertTrue(!raw.empty(), "Could not read raw aligned reference: " + rawPath);
            assertTrue(!affine.empty(), "Could not read affine reference: " + affinePath);
            assertTrue(!boardRgba.empty(), "Could not read background-removed board: " + boardPath);
            assertEquals(4, boardRgba.channels(), "Board image must preserve its foreground alpha mask.");
            assertEquals(raw.rows(), affine.rows(), "Raw and affine reference heights differ.");
            assertEquals(raw.cols(), affine.cols(), "Raw and affine reference widths differ.");
            double referenceAspect = (double) raw.cols() / raw.rows();
            double boardAspect = (double) boardRgba.cols() / boardRgba.rows();
            assertTrue(
                    Math.abs(referenceAspect - boardAspect) < 0.01,
                    "Board/reference aspect ratios differ; refusing to resize misaligned inputs.");
            Imgproc.cvtColor(boardRgba, boardBgr, Imgproc.COLOR_BGRA2BGR);
            Core.extractChannel(boardRgba, boardAlpha, 3);
            Imgproc.resize(boardBgr, alignedBoardBgr, raw.size(), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(boardAlpha, alignedBoardAlpha, raw.size(), 0, 0, Imgproc.INTER_NEAREST);

            int rows = raw.rows();
            int columns = raw.cols();
            int pixelCount = rows * columns;
            byte[] rawBytes = new byte[pixelCount * 3];
            byte[] affineBytes = new byte[pixelCount * 3];
            byte[] boardBytes = new byte[pixelCount * 3];
            byte[] boardAlphaBytes = new byte[pixelCount];
            raw.get(0, 0, rawBytes);
            affine.get(0, 0, affineBytes);
            alignedBoardBgr.get(0, 0, boardBytes);
            alignedBoardAlpha.get(0, 0, boardAlphaBytes);

            PixelSplit split = splitPixels(
                    rawBytes, boardAlphaBytes, rows, columns, pixelCount);
            assertTrue(split.training().length >= 100, "Too few training pixels for comparison.");
            assertTrue(split.evaluation().length >= 100, "Too few held-out pixels for comparison.");
            float[] boardLab = toLab(boardBytes, rows, columns);

            List<Candidate> candidates = new ArrayList<>();
            candidates.add(candidate("Raw aligned", "raw-aligned.png", rawBytes, boardLab,
                    split.evaluation(), rows, columns));
            candidates.add(candidate("Robust affine baseline", "affine-baseline.png", affineBytes, boardLab,
                    split.evaluation(), rows, columns));

            byte[] medianResidual = applyMedianResidual(
                    affineBytes, boardBytes, split.training(), pixelCount);
            candidates.add(candidate("Affine + median BGR residual", "affine-median-bgr.png",
                    medianResidual, boardLab, split.evaluation(), rows, columns));

            float[] affineLab = toLab(affineBytes, rows, columns);
            byte[] reinhard = applyReinhardLab(
                    affineLab, boardLab, split.training(), rows, columns);
            candidates.add(candidate("Affine + Reinhard Lab", "affine-reinhard-lab.png",
                    reinhard, boardLab, split.evaluation(), rows, columns));

            byte[] histogram = applyLabHistogramMatching(
                    affineLab, boardLab, split.training(), rows, columns);
            candidates.add(candidate("Affine + Lab histogram", "affine-histogram-lab.png",
                    histogram, boardLab, split.evaluation(), rows, columns));

            byte[] spatial = applySmoothSpatialResidual(
                    affineLab, boardLab, split.training(), rows, columns);
            candidates.add(candidate("Affine + smooth spatial residual", "affine-spatial-lab.png",
                    spatial, boardLab, split.evaluation(), rows, columns));

            double affineScore = candidates.get(1).meanDeltaE();
            writeCandidates(candidates, outputDirectory);
            writeMetrics(
                    candidates,
                    affineScore,
                    split.evaluation().length,
                    outputDirectory.resolve("metrics.csv"),
                    "improvement_vs_affine_percent");
            writeComparison(
                    candidates,
                    affineScore,
                    rows,
                    columns,
                    outputDirectory.resolve("reference-sequential-comparison.jpg"),
                    "affine");

            System.out.printf(Locale.ROOT, "Held-out pixels: %d%n", split.evaluation().length);
            printScores(candidates, affineScore, "affine");
            System.out.println("Comparison: " + outputDirectory.resolve("reference-sequential-comparison.jpg"));
            System.out.println("Metrics: " + outputDirectory.resolve("metrics.csv"));

            float[] spatialLab = toLab(spatial, rows, columns);
            List<Candidate> stackedCandidates = new ArrayList<>();
            stackedCandidates.add(candidates.get(1));
            Candidate spatialBaseline = candidates.get(candidates.size() - 1);
            stackedCandidates.add(spatialBaseline);

            byte[] stackedMedian = applyMedianResidual(
                    spatial, boardBytes, split.training(), pixelCount);
            stackedCandidates.add(candidate(
                    "Affine + spatial + median BGR",
                    "spatial-median-bgr.png",
                    stackedMedian,
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));

            byte[] stackedReinhard = applyReinhardLab(
                    spatialLab, boardLab, split.training(), rows, columns);
            stackedCandidates.add(candidate(
                    "Affine + spatial + Reinhard Lab",
                    "spatial-reinhard-lab.png",
                    stackedReinhard,
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));

            byte[] stackedHistogram = applyLabHistogramMatching(
                    spatialLab, boardLab, split.training(), rows, columns);
            stackedCandidates.add(candidate(
                    "Affine + spatial + Lab histogram",
                    "spatial-histogram-lab.png",
                    stackedHistogram,
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));

            double spatialScore = spatialBaseline.meanDeltaE();
            writeCandidates(stackedCandidates, outputDirectory);
            writeMetrics(
                    stackedCandidates,
                    spatialScore,
                    split.evaluation().length,
                    outputDirectory.resolve("stacked-metrics.csv"),
                    "improvement_vs_spatial_percent");
            writeComparison(
                    stackedCandidates,
                    spatialScore,
                    rows,
                    columns,
                    outputDirectory.resolve("reference-stacked-comparison.jpg"),
                    "spatial");
            printScores(stackedCandidates, spatialScore, "spatial");
            System.out.println("Stacked comparison: "
                    + outputDirectory.resolve("reference-stacked-comparison.jpg"));
            System.out.println("Stacked metrics: " + outputDirectory.resolve("stacked-metrics.csv"));

            ChromaCorrection globalChroma = applyLabChromaGain(
                    spatialLab, boardLab, split.training(), rows, columns);
            ChromaCorrection hueChroma = applyHueBinnedLabChromaGain(
                    spatialLab, boardLab, split.training(), rows, columns);
            LinearRgbCorrection linearRgb = applyLinearRgbCorrectionMatrix(
                    spatial, boardBytes, split.training(), pixelCount);
            Candidate linearRgbCandidate = candidate(
                    "Affine + spatial + linear RGB matrix",
                    "spatial-linear-rgb-matrix.png",
                    linearRgb.image(),
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns);
            List<Candidate> chromaCandidates = new ArrayList<>();
            chromaCandidates.add(candidates.get(1));
            chromaCandidates.add(spatialBaseline);
            chromaCandidates.add(stackedCandidates.get(2));
            chromaCandidates.add(candidate(
                    "Affine + spatial + global LCh chroma",
                    "spatial-global-lch-chroma.png",
                    globalChroma.image(),
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));
            chromaCandidates.add(candidate(
                    "Affine + spatial + hue-binned LCh",
                    "spatial-hue-binned-lch.png",
                    hueChroma.image(),
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));
            chromaCandidates.add(linearRgbCandidate);
            writeCandidates(chromaCandidates, outputDirectory);
            writeMetrics(
                    chromaCandidates,
                    spatialScore,
                    split.evaluation().length,
                    outputDirectory.resolve("chroma-metrics.csv"),
                    "improvement_vs_spatial_percent");
            writeComparison(
                    chromaCandidates,
                    spatialScore,
                    rows,
                    columns,
                    outputDirectory.resolve("reference-chroma-comparison.jpg"),
                    "spatial");
            printScores(chromaCandidates, spatialScore, "spatial");
            System.out.printf(
                    Locale.ROOT,
                    "Global chroma gain %.4f; hue-binned gains %s; linear RGB matrix %s%n",
                    globalChroma.globalGain(),
                    Arrays.toString(hueChroma.hueGains()),
                    Arrays.deepToString(linearRgb.coefficients()));
            System.out.println("Chroma comparison: "
                    + outputDirectory.resolve("reference-chroma-comparison.jpg"));
            System.out.println("Chroma metrics: " + outputDirectory.resolve("chroma-metrics.csv"));

            RootPolynomialCorrection rootPolynomial2 = applyRootPolynomialCorrection(
                    spatial, boardBytes, split.training(), pixelCount, 2);
            RootPolynomialCorrection rootPolynomial3 = applyRootPolynomialCorrection(
                    spatial, boardBytes, split.training(), pixelCount, 3);
            List<Candidate> polynomialCandidates = new ArrayList<>();
            polynomialCandidates.add(spatialBaseline);
            polynomialCandidates.add(linearRgbCandidate);
            polynomialCandidates.add(candidate(
                    "Root-polynomial degree 2",
                    "spatial-root-polynomial-degree-2.png",
                    rootPolynomial2.image(),
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));
            polynomialCandidates.add(candidate(
                    "Root-polynomial degree 3",
                    "spatial-root-polynomial-degree-3.png",
                    rootPolynomial3.image(),
                    boardLab,
                    split.evaluation(),
                    rows,
                    columns));
            writeCandidates(polynomialCandidates, outputDirectory);
            writeMetrics(
                    polynomialCandidates,
                    spatialScore,
                    split.evaluation().length,
                    outputDirectory.resolve("root-polynomial-metrics.csv"),
                    "improvement_vs_spatial_percent");
            writeComparison(
                    polynomialCandidates,
                    spatialScore,
                    rows,
                    columns,
                    outputDirectory.resolve("reference-root-polynomial-comparison.jpg"),
                    "spatial");
            printScores(polynomialCandidates, spatialScore, "spatial");
            System.out.printf(
                    Locale.ROOT,
                    "Root-polynomial degree 2 coefficients %s; degree 3 coefficients %s%n",
                    Arrays.deepToString(rootPolynomial2.coefficients()),
                    Arrays.deepToString(rootPolynomial3.coefficients()));
            System.out.println("Root-polynomial comparison: "
                    + outputDirectory.resolve("reference-root-polynomial-comparison.jpg"));
            System.out.println("Root-polynomial metrics: "
                    + outputDirectory.resolve("root-polynomial-metrics.csv"));
        } finally {
            alignedBoardAlpha.release();
            alignedBoardBgr.release();
            boardAlpha.release();
            boardBgr.release();
            boardRgba.release();
            affine.release();
            raw.release();
        }
    }

    private static void printScores(List<Candidate> candidates, double baselineScore, String baselineName) {
        for (Candidate result : candidates) {
            System.out.printf(
                    Locale.ROOT,
                    "%s: mean DeltaE00 %.6f, change vs %s %+.2f%%%n",
                    result.name(),
                    result.meanDeltaE(),
                    baselineName,
                    improvementPercent(baselineScore, result.meanDeltaE()));
        }
    }

    private static Path configuredPath(String property, String defaultValue) {
        return Path.of(System.getProperty(property, defaultValue)).toAbsolutePath().normalize();
    }

    private static PixelSplit splitPixels(
            byte[] raw,
            byte[] boardAlpha,
            int rows,
            int columns,
            int pixelCount) {
        int[] training = new int[pixelCount];
        int[] evaluation = new int[pixelCount];
        int trainingCount = 0;
        int evaluationCount = 0;
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            int bgrOffset = pixel * 3;
            if ((boardAlpha[pixel] & 0xff) < MINIMUM_ALPHA
                    || isEmptyReference(raw, bgrOffset)) {
                continue;
            }
            int x = pixel % columns;
            int y = pixel / columns;
            int tileX = Math.min(TILE_COUNT - 1, x * TILE_COUNT / columns);
            int tileY = Math.min(TILE_COUNT - 1, y * TILE_COUNT / rows);
            if ((tileX + tileY) % 2 == 0) {
                training[trainingCount++] = pixel;
            } else {
                evaluation[evaluationCount++] = pixel;
            }
        }
        return new PixelSplit(
                Arrays.copyOf(training, trainingCount),
                Arrays.copyOf(evaluation, evaluationCount));
    }

    private static boolean isEmptyReference(byte[] image, int offset) {
        return (image[offset] & 0xff) <= EMPTY_REFERENCE_THRESHOLD
                && (image[offset + 1] & 0xff) <= EMPTY_REFERENCE_THRESHOLD
                && (image[offset + 2] & 0xff) <= EMPTY_REFERENCE_THRESHOLD;
    }

    private static Candidate candidate(
            String name,
            String fileName,
            byte[] image,
            float[] boardLab,
            int[] evaluationPixels,
            int rows,
            int columns) {
        float[] candidateLab = toLab(image, rows, columns);
        double error = 0;
        for (int pixel : evaluationPixels) {
            int offset = pixel * 3;
            error += deltaE00(
                    boardLab[offset], boardLab[offset + 1], boardLab[offset + 2],
                    candidateLab[offset], candidateLab[offset + 1], candidateLab[offset + 2]);
        }
        return new Candidate(name, fileName, image, error / evaluationPixels.length, rows, columns);
    }

    private static float[] toLab(byte[] bgrBytes, int rows, int columns) {
        Mat bgr = new Mat(rows, columns, CvType.CV_8UC3);
        Mat bgrFloat = new Mat();
        Mat lab = new Mat();
        try {
            bgr.put(0, 0, bgrBytes);
            bgr.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
            Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
            float[] result = new float[rows * columns * 3];
            lab.get(0, 0, result);
            return result;
        } finally {
            lab.release();
            bgrFloat.release();
            bgr.release();
        }
    }

    private static byte[] fromLab(float[] labValues, int rows, int columns) {
        Mat lab = new Mat(rows, columns, CvType.CV_32FC3);
        Mat bgrFloat = new Mat();
        Mat bgr = new Mat();
        try {
            lab.put(0, 0, labValues);
            Imgproc.cvtColor(lab, bgrFloat, Imgproc.COLOR_Lab2BGR);
            bgrFloat.convertTo(bgr, CvType.CV_8UC3, 255);
            byte[] result = new byte[rows * columns * 3];
            bgr.get(0, 0, result);
            return result;
        } finally {
            bgr.release();
            bgrFloat.release();
            lab.release();
        }
    }

    private static byte[] applyMedianResidual(
            byte[] source,
            byte[] target,
            int[] trainingPixels,
            int pixelCount) {
        int[][] differences = new int[3][trainingPixels.length];
        for (int sample = 0; sample < trainingPixels.length; sample++) {
            int offset = trainingPixels[sample] * 3;
            for (int channel = 0; channel < 3; channel++) {
                differences[channel][sample] =
                        (target[offset + channel] & 0xff) - (source[offset + channel] & 0xff);
            }
        }
        int[] shifts = new int[3];
        for (int channel = 0; channel < 3; channel++) {
            Arrays.sort(differences[channel]);
            shifts[channel] = medianSorted(differences[channel]);
        }
        byte[] result = new byte[pixelCount * 3];
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                result[offset + channel] = (byte) clamp(
                        (source[offset + channel] & 0xff) + shifts[channel]);
            }
        }
        return result;
    }

    private static byte[] applyReinhardLab(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels,
            int rows,
            int columns) {
        double[] sourceMeans = new double[3];
        double[] targetMeans = new double[3];
        for (int pixel : trainingPixels) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                sourceMeans[channel] += sourceLab[offset + channel];
                targetMeans[channel] += targetLab[offset + channel];
            }
        }
        for (int channel = 0; channel < 3; channel++) {
            sourceMeans[channel] /= trainingPixels.length;
            targetMeans[channel] /= trainingPixels.length;
        }

        double[] sourceVariances = new double[3];
        double[] targetVariances = new double[3];
        for (int pixel : trainingPixels) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                double sourceDifference = sourceLab[offset + channel] - sourceMeans[channel];
                double targetDifference = targetLab[offset + channel] - targetMeans[channel];
                sourceVariances[channel] += sourceDifference * sourceDifference;
                targetVariances[channel] += targetDifference * targetDifference;
            }
        }
        double[] gains = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            double sourceDeviation = Math.sqrt(sourceVariances[channel] / trainingPixels.length);
            double targetDeviation = Math.sqrt(targetVariances[channel] / trainingPixels.length);
            gains[channel] = sourceDeviation > 1e-9 ? targetDeviation / sourceDeviation : 1;
        }

        float[] correctedLab = sourceLab.clone();
        for (int offset = 0; offset < correctedLab.length; offset += 3) {
            for (int channel = 0; channel < 3; channel++) {
                correctedLab[offset + channel] = (float) (
                        (sourceLab[offset + channel] - sourceMeans[channel]) * gains[channel]
                                + targetMeans[channel]);
            }
        }
        return fromLab(correctedLab, rows, columns);
    }

    private static byte[] applyLabHistogramMatching(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels,
            int rows,
            int columns) {
        float[][] sortedSource = new float[3][trainingPixels.length];
        float[][] sortedTarget = new float[3][trainingPixels.length];
        for (int sample = 0; sample < trainingPixels.length; sample++) {
            int offset = trainingPixels[sample] * 3;
            for (int channel = 0; channel < 3; channel++) {
                sortedSource[channel][sample] = sourceLab[offset + channel];
                sortedTarget[channel][sample] = targetLab[offset + channel];
            }
        }
        for (int channel = 0; channel < 3; channel++) {
            Arrays.sort(sortedSource[channel]);
            Arrays.sort(sortedTarget[channel]);
        }

        float[] correctedLab = sourceLab.clone();
        int denominator = trainingPixels.length - 1;
        for (int offset = 0; offset < correctedLab.length; offset += 3) {
            for (int channel = 0; channel < 3; channel++) {
                float[] sourceValues = sortedSource[channel];
                int lower = lowerBound(sourceValues, sourceLab[offset + channel]);
                int upper = upperBound(sourceValues, sourceLab[offset + channel]);
                double rank = (lower + upper - 1) / (2.0 * denominator);
                int targetIndex = (int) Math.round(rank * denominator);
                correctedLab[offset + channel] = sortedTarget[channel][
                        Math.max(0, Math.min(denominator, targetIndex))];
            }
        }
        return fromLab(correctedLab, rows, columns);
    }

    private static ChromaCorrection applyLabChromaGain(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels,
            int rows,
            int columns) {
        double gain = estimateChromaGain(sourceLab, targetLab, trainingPixels);
        float[] correctedLab = sourceLab.clone();
        for (int offset = 0; offset < correctedLab.length; offset += 3) {
            correctedLab[offset + 1] = (float) (sourceLab[offset + 1] * gain);
            correctedLab[offset + 2] = (float) (sourceLab[offset + 2] * gain);
        }
        return new ChromaCorrection(fromLab(correctedLab, rows, columns), gain, new double[0]);
    }

    private static LinearRgbCorrection applyLinearRgbCorrectionMatrix(
            byte[] sourceBgr,
            byte[] targetBgr,
            int[] trainingPixels,
            int pixelCount) {
        int[] activePixels = trainingPixels.clone();
        double[][] coefficients = null;
        for (int iteration = 0; iteration < 5; iteration++) {
            coefficients = fitLinearRgbMatrix(sourceBgr, targetBgr, activePixels);
            if (iteration == 4) {
                break;
            }
            double[] residuals = new double[activePixels.length];
            double[] basis = new double[4];
            for (int sample = 0; sample < activePixels.length; sample++) {
                int pixel = activePixels[sample];
                fillLinearRgbBasis(sourceBgr, pixel, basis);
                int offset = pixel * 3;
                double squaredError = 0;
                for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                    double predicted = dot(coefficients[outputChannel], basis);
                    double actual = srgbToLinear(targetBgr[offset + 2 - outputChannel] & 0xff);
                    double difference = actual - predicted;
                    squaredError += difference * difference;
                }
                residuals[sample] = Math.sqrt(squaredError);
            }
            double[] sortedResiduals = residuals.clone();
            Arrays.sort(sortedResiduals);
            double cutoff = sortedResiduals[Math.min(
                    sortedResiduals.length - 1,
                    (int) (0.8 * sortedResiduals.length))];
            int retained = 0;
            for (double residual : residuals) {
                if (residual <= cutoff) {
                    retained++;
                }
            }
            int[] trimmedPixels = new int[retained];
            int output = 0;
            for (int sample = 0; sample < activePixels.length; sample++) {
                if (residuals[sample] <= cutoff) {
                    trimmedPixels[output++] = activePixels[sample];
                }
            }
            activePixels = trimmedPixels;
        }

        byte[] corrected = new byte[pixelCount * 3];
        double[] basis = new double[4];
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            fillLinearRgbBasis(sourceBgr, pixel, basis);
            int offset = pixel * 3;
            for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                corrected[offset + 2 - outputChannel] = (byte) linearToSrgb(
                        dot(coefficients[outputChannel], basis));
            }
        }
        return new LinearRgbCorrection(corrected, coefficients);
    }

    private static double[][] fitLinearRgbMatrix(
            byte[] sourceBgr,
            byte[] targetBgr,
            int[] pixels) {
        double[][] normal = new double[4][4];
        double[][] right = new double[3][4];
        double[] basis = new double[4];
        for (int pixel : pixels) {
            fillLinearRgbBasis(sourceBgr, pixel, basis);
            int offset = pixel * 3;
            for (int row = 0; row < basis.length; row++) {
                for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                    right[outputChannel][row] += basis[row]
                            * srgbToLinear(targetBgr[offset + 2 - outputChannel] & 0xff);
                }
                for (int column = 0; column < basis.length; column++) {
                    normal[row][column] += basis[row] * basis[column];
                }
            }
        }
        double[][] coefficients = new double[3][4];
        for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
            coefficients[outputChannel] = solveLinearSystem(normal, right[outputChannel]);
        }
        return coefficients;
    }

    private static void fillLinearRgbBasis(byte[] bgr, int pixel, double[] basis) {
        int offset = pixel * 3;
        basis[0] = srgbToLinear(bgr[offset + 2] & 0xff);
        basis[1] = srgbToLinear(bgr[offset + 1] & 0xff);
        basis[2] = srgbToLinear(bgr[offset] & 0xff);
        basis[3] = 1;
    }

    private static RootPolynomialCorrection applyRootPolynomialCorrection(
            byte[] sourceBgr,
            byte[] targetBgr,
            int[] trainingPixels,
            int pixelCount,
            int degree) {
        if (degree != 2 && degree != 3) {
            throw new IllegalArgumentException("Root-polynomial degree must be 2 or 3.");
        }
        int featureCount = degree == 2 ? 6 : 13;
        int[] activePixels = trainingPixels.clone();
        double[][] coefficients = null;
        for (int iteration = 0; iteration < 5; iteration++) {
            coefficients = fitRootPolynomial(
                    sourceBgr, targetBgr, activePixels, featureCount);
            if (iteration == 4) {
                break;
            }
            double[] residuals = new double[activePixels.length];
            double[] basis = new double[featureCount];
            for (int sample = 0; sample < activePixels.length; sample++) {
                int pixel = activePixels[sample];
                fillRootPolynomialBasis(sourceBgr, pixel, basis);
                int offset = pixel * 3;
                double squaredError = 0;
                for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                    double predicted = dot(coefficients[outputChannel], basis);
                    double actual = srgbToLinear(targetBgr[offset + 2 - outputChannel] & 0xff);
                    double difference = actual - predicted;
                    squaredError += difference * difference;
                }
                residuals[sample] = Math.sqrt(squaredError);
            }
            double[] sortedResiduals = residuals.clone();
            Arrays.sort(sortedResiduals);
            double cutoff = sortedResiduals[Math.min(
                    sortedResiduals.length - 1,
                    (int) (0.8 * sortedResiduals.length))];
            int retained = 0;
            for (double residual : residuals) {
                if (residual <= cutoff) {
                    retained++;
                }
            }
            int[] trimmedPixels = new int[retained];
            int output = 0;
            for (int sample = 0; sample < activePixels.length; sample++) {
                if (residuals[sample] <= cutoff) {
                    trimmedPixels[output++] = activePixels[sample];
                }
            }
            activePixels = trimmedPixels;
        }

        byte[] corrected = new byte[pixelCount * 3];
        double[] basis = new double[featureCount];
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            fillRootPolynomialBasis(sourceBgr, pixel, basis);
            int offset = pixel * 3;
            for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                corrected[offset + 2 - outputChannel] = (byte) linearToSrgb(
                        dot(coefficients[outputChannel], basis));
            }
        }
        return new RootPolynomialCorrection(corrected, coefficients);
    }

    private static double[][] fitRootPolynomial(
            byte[] sourceBgr,
            byte[] targetBgr,
            int[] pixels,
            int featureCount) {
        double[][] normal = new double[featureCount][featureCount];
        double[][] right = new double[3][featureCount];
        double[] basis = new double[featureCount];
        for (int pixel : pixels) {
            fillRootPolynomialBasis(sourceBgr, pixel, basis);
            int offset = pixel * 3;
            for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
                right[outputChannel][0] += basis[0]
                        * srgbToLinear(targetBgr[offset + 2 - outputChannel] & 0xff);
                for (int row = 1; row < featureCount; row++) {
                    right[outputChannel][row] += basis[row]
                            * srgbToLinear(targetBgr[offset + 2 - outputChannel] & 0xff);
                }
            }
            for (int row = 0; row < featureCount; row++) {
                for (int column = row; column < featureCount; column++) {
                    normal[row][column] += basis[row] * basis[column];
                }
            }
        }
        double trace = 0;
        for (int row = 0; row < featureCount; row++) {
            trace += normal[row][row];
            for (int column = row + 1; column < featureCount; column++) {
                normal[column][row] = normal[row][column];
            }
        }
        double regularization = Math.max(1e-12, trace * 1e-8 / featureCount);
        double[][] coefficients = new double[3][featureCount];
        for (int outputChannel = 0; outputChannel < 3; outputChannel++) {
            double[][] regularized = new double[featureCount][featureCount];
            for (int row = 0; row < featureCount; row++) {
                regularized[row] = normal[row].clone();
                regularized[row][row] += regularization;
            }
            coefficients[outputChannel] = solveLinearSystem(
                    regularized, right[outputChannel]);
        }
        return coefficients;
    }

    private static void fillRootPolynomialBasis(byte[] bgr, int pixel, double[] basis) {
        int offset = pixel * 3;
        double red = srgbToLinear(bgr[offset + 2] & 0xff);
        double green = srgbToLinear(bgr[offset + 1] & 0xff);
        double blue = srgbToLinear(bgr[offset] & 0xff);
        basis[0] = red;
        basis[1] = green;
        basis[2] = blue;
        basis[3] = Math.sqrt(red * green);
        basis[4] = Math.sqrt(red * blue);
        basis[5] = Math.sqrt(green * blue);
        if (basis.length == 13) {
            basis[6] = Math.cbrt(red * red * green);
            basis[7] = Math.cbrt(red * red * blue);
            basis[8] = Math.cbrt(red * green * green);
            basis[9] = Math.cbrt(red * blue * blue);
            basis[10] = Math.cbrt(green * green * blue);
            basis[11] = Math.cbrt(green * blue * blue);
            basis[12] = Math.cbrt(red * green * blue);
        }
    }

    private static double srgbToLinear(int value) {
        double normalized = value / 255.0;
        return normalized <= 0.04045
                ? normalized / 12.92
                : Math.pow((normalized + 0.055) / 1.055, 2.4);
    }

    private static int linearToSrgb(double value) {
        double clamped = Math.max(0, Math.min(1, value));
        double encoded = clamped <= 0.0031308
                ? 12.92 * clamped
                : 1.055 * Math.pow(clamped, 1 / 2.4) - 0.055;
        return Math.max(0, Math.min(255, (int) Math.round(encoded * 255)));
    }

    private static ChromaCorrection applyHueBinnedLabChromaGain(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels,
            int rows,
            int columns) {
        double globalGain = estimateChromaGain(sourceLab, targetLab, trainingPixels);
        List<List<Integer>> pixelsByHue = new ArrayList<>(HUE_BIN_COUNT);
        for (int bin = 0; bin < HUE_BIN_COUNT; bin++) {
            pixelsByHue.add(new ArrayList<>());
        }
        for (int pixel : trainingPixels) {
            int offset = pixel * 3;
            if (Math.hypot(sourceLab[offset + 1], sourceLab[offset + 2]) < MINIMUM_CHROMA_FOR_GAIN) {
                continue;
            }
            int bin = hueBin(sourceLab[offset + 1], sourceLab[offset + 2]);
            pixelsByHue.get(bin).add(pixel);
        }

        double[] hueGains = new double[HUE_BIN_COUNT];
        for (int bin = 0; bin < HUE_BIN_COUNT; bin++) {
            List<Integer> pixels = pixelsByHue.get(bin);
            if (pixels.size() < 100) {
                hueGains[bin] = globalGain;
                continue;
            }
            int[] samples = pixels.stream().mapToInt(Integer::intValue).toArray();
            hueGains[bin] = estimateChromaGain(sourceLab, targetLab, samples);
        }

        double[] smoothedGains = hueGains.clone();
        for (int bin = 0; bin < HUE_BIN_COUNT; bin++) {
            double neighborAverage = (
                    hueGains[(bin + HUE_BIN_COUNT - 1) % HUE_BIN_COUNT]
                            + 2 * hueGains[bin]
                            + hueGains[(bin + 1) % HUE_BIN_COUNT]) / 4;
            smoothedGains[bin] = 0.5 * globalGain + 0.5 * neighborAverage;
        }

        float[] correctedLab = sourceLab.clone();
        for (int offset = 0; offset < correctedLab.length; offset += 3) {
            double a = sourceLab[offset + 1];
            double b = sourceLab[offset + 2];
            double huePosition = hueDegrees(a, b) * HUE_BIN_COUNT / 360.0;
            int firstBin = (int) Math.floor(huePosition) % HUE_BIN_COUNT;
            int secondBin = (firstBin + 1) % HUE_BIN_COUNT;
            double fraction = huePosition - Math.floor(huePosition);
            double gain = smoothedGains[firstBin] * (1 - fraction)
                    + smoothedGains[secondBin] * fraction;
            correctedLab[offset + 1] = (float) (a * gain);
            correctedLab[offset + 2] = (float) (b * gain);
        }
        return new ChromaCorrection(fromLab(correctedLab, rows, columns), globalGain, smoothedGains);
    }

    private static double estimateChromaGain(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels) {
        int[] activePixels = Arrays.stream(trainingPixels)
                .filter(pixel -> Math.hypot(sourceLab[pixel * 3 + 1], sourceLab[pixel * 3 + 2])
                        >= MINIMUM_CHROMA_FOR_GAIN)
                .toArray();
        if (activePixels.length < 100) {
            throw new IllegalStateException("Too few colored training pixels for LCh chroma correction.");
        }

        double gain = 1;
        for (int iteration = 0; iteration < 5; iteration++) {
            double sourceTargetProduct = 0;
            double sourceSquared = 0;
            for (int pixel : activePixels) {
                int offset = pixel * 3;
                double sourceChroma = Math.hypot(sourceLab[offset + 1], sourceLab[offset + 2]);
                double targetChroma = Math.hypot(targetLab[offset + 1], targetLab[offset + 2]);
                sourceTargetProduct += sourceChroma * targetChroma;
                sourceSquared += sourceChroma * sourceChroma;
            }
            if (sourceSquared <= 1e-9) {
                throw new IllegalStateException("Could not estimate an LCh chroma gain.");
            }
            gain = sourceTargetProduct / sourceSquared;
            if (iteration == 4) {
                break;
            }

            double[] residuals = new double[activePixels.length];
            for (int sample = 0; sample < activePixels.length; sample++) {
                int offset = activePixels[sample] * 3;
                double sourceChroma = Math.hypot(sourceLab[offset + 1], sourceLab[offset + 2]);
                double targetChroma = Math.hypot(targetLab[offset + 1], targetLab[offset + 2]);
                residuals[sample] = Math.abs(targetChroma - gain * sourceChroma);
            }
            double[] sortedResiduals = residuals.clone();
            Arrays.sort(sortedResiduals);
            double cutoff = sortedResiduals[Math.min(
                    sortedResiduals.length - 1,
                    (int) (0.8 * sortedResiduals.length))];
            int retained = 0;
            for (double residual : residuals) {
                if (residual <= cutoff) {
                    retained++;
                }
            }
            int[] trimmedPixels = new int[retained];
            int output = 0;
            for (int sample = 0; sample < activePixels.length; sample++) {
                if (residuals[sample] <= cutoff) {
                    trimmedPixels[output++] = activePixels[sample];
                }
            }
            activePixels = trimmedPixels;
        }
        if (!Double.isFinite(gain) || gain <= 0) {
            throw new IllegalStateException("Estimated LCh chroma gain is invalid.");
        }
        return gain;
    }

    private static int hueBin(double a, double b) {
        return Math.min(HUE_BIN_COUNT - 1, (int) (hueDegrees(a, b) * HUE_BIN_COUNT / 360.0));
    }

    private static int lowerBound(float[] values, float target) {
        int low = 0;
        int high = values.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values[middle] < target) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static int upperBound(float[] values, float target) {
        int low = 0;
        int high = values.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values[middle] <= target) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static byte[] applySmoothSpatialResidual(
            float[] sourceLab,
            float[] targetLab,
            int[] trainingPixels,
            int rows,
            int columns) {
        int[] activePixels = trainingPixels.clone();
        double[][] coefficients = null;
        for (int iteration = 0; iteration < 5; iteration++) {
            coefficients = fitSpatialResidual(sourceLab, targetLab, activePixels, rows, columns);
            if (iteration == 4) {
                break;
            }
            double[] residualMagnitudes = new double[activePixels.length];
            for (int sample = 0; sample < activePixels.length; sample++) {
                int pixel = activePixels[sample];
                double[] basis = spatialBasis(pixel, rows, columns);
                double squaredError = 0;
                int offset = pixel * 3;
                for (int channel = 0; channel < 3; channel++) {
                    double predicted = dot(coefficients[channel], basis);
                    double observed = targetLab[offset + channel] - sourceLab[offset + channel];
                    double difference = predicted - observed;
                    squaredError += difference * difference;
                }
                residualMagnitudes[sample] = Math.sqrt(squaredError);
            }
            double[] sortedResiduals = residualMagnitudes.clone();
            Arrays.sort(sortedResiduals);
            double cutoff = sortedResiduals[(int) (sortedResiduals.length * 0.8)];
            int retained = 0;
            for (double residual : residualMagnitudes) {
                if (residual <= cutoff) {
                    retained++;
                }
            }
            int[] trimmedPixels = new int[retained];
            int output = 0;
            for (int sample = 0; sample < activePixels.length; sample++) {
                if (residualMagnitudes[sample] <= cutoff) {
                    trimmedPixels[output++] = activePixels[sample];
                }
            }
            activePixels = trimmedPixels;
        }

        float[] correctedLab = sourceLab.clone();
        for (int pixel = 0; pixel < rows * columns; pixel++) {
            double[] basis = spatialBasis(pixel, rows, columns);
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                correctedLab[offset + channel] += (float) dot(coefficients[channel], basis);
            }
        }
        return fromLab(correctedLab, rows, columns);
    }

    private static double[][] fitSpatialResidual(
            float[] sourceLab,
            float[] targetLab,
            int[] pixels,
            int rows,
            int columns) {
        double[][] coefficients = new double[3][6];
        for (int channel = 0; channel < 3; channel++) {
            double[][] normal = new double[6][6];
            double[] right = new double[6];
            for (int pixel : pixels) {
                double[] basis = spatialBasis(pixel, rows, columns);
                double residual = targetLab[pixel * 3 + channel] - sourceLab[pixel * 3 + channel];
                for (int row = 0; row < basis.length; row++) {
                    right[row] += basis[row] * residual;
                    for (int column = 0; column < basis.length; column++) {
                        normal[row][column] += basis[row] * basis[column];
                    }
                }
            }
            coefficients[channel] = solveLinearSystem(normal, right);
        }
        return coefficients;
    }

    private static double[] spatialBasis(int pixel, int rows, int columns) {
        double x = 2.0 * (pixel % columns) / Math.max(1, columns - 1) - 1;
        double y = 2.0 * (pixel / columns) / Math.max(1, rows - 1) - 1;
        return new double[] {1, x, y, x * x, x * y, y * y};
    }

    private static double[] solveLinearSystem(double[][] matrix, double[] vector) {
        int size = vector.length;
        double[][] augmented = new double[size][size + 1];
        for (int row = 0; row < size; row++) {
            System.arraycopy(matrix[row], 0, augmented[row], 0, size);
            augmented[row][size] = vector[row];
        }
        for (int column = 0; column < size; column++) {
            int pivot = column;
            for (int row = column + 1; row < size; row++) {
                if (Math.abs(augmented[row][column]) > Math.abs(augmented[pivot][column])) {
                    pivot = row;
                }
            }
            if (Math.abs(augmented[pivot][column]) < 1e-10) {
                throw new IllegalStateException("Spatial correction regression is singular.");
            }
            double[] swap = augmented[column];
            augmented[column] = augmented[pivot];
            augmented[pivot] = swap;
            double divisor = augmented[column][column];
            for (int index = column; index <= size; index++) {
                augmented[column][index] /= divisor;
            }
            for (int row = 0; row < size; row++) {
                if (row == column) {
                    continue;
                }
                double factor = augmented[row][column];
                for (int index = column; index <= size; index++) {
                    augmented[row][index] -= factor * augmented[column][index];
                }
            }
        }
        double[] result = new double[size];
        for (int row = 0; row < size; row++) {
            result[row] = augmented[row][size];
        }
        return result;
    }

    private static double dot(double[] left, double[] right) {
        double result = 0;
        for (int index = 0; index < left.length; index++) {
            result += left[index] * right[index];
        }
        return result;
    }

    private static int medianSorted(int[] values) {
        int middle = values.length / 2;
        return values.length % 2 == 0
                ? (values[middle - 1] + values[middle]) / 2
                : values[middle];
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static double deltaE00(
            double lightness1,
            double a1,
            double b1,
            double lightness2,
            double a2,
            double b2) {
        double chroma1 = Math.hypot(a1, b1);
        double chroma2 = Math.hypot(a2, b2);
        double meanChroma = (chroma1 + chroma2) / 2;
        double meanChroma7 = Math.pow(meanChroma, 7);
        double twentyFive7 = Math.pow(25, 7);
        double g = 0.5 * (1 - Math.sqrt(meanChroma7 / (meanChroma7 + twentyFive7)));
        double adjustedA1 = (1 + g) * a1;
        double adjustedA2 = (1 + g) * a2;
        double adjustedChroma1 = Math.hypot(adjustedA1, b1);
        double adjustedChroma2 = Math.hypot(adjustedA2, b2);
        double hue1 = hueDegrees(adjustedA1, b1);
        double hue2 = hueDegrees(adjustedA2, b2);
        double deltaLightness = lightness2 - lightness1;
        double deltaChroma = adjustedChroma2 - adjustedChroma1;
        double hueDifference;
        if (adjustedChroma1 * adjustedChroma2 == 0) {
            hueDifference = 0;
        } else {
            hueDifference = hue2 - hue1;
            if (hueDifference > 180) {
                hueDifference -= 360;
            } else if (hueDifference < -180) {
                hueDifference += 360;
            }
        }
        double deltaHue = 2 * Math.sqrt(adjustedChroma1 * adjustedChroma2)
                * Math.sin(Math.toRadians(hueDifference / 2));
        double meanLightness = (lightness1 + lightness2) / 2;
        double meanAdjustedChroma = (adjustedChroma1 + adjustedChroma2) / 2;
        double meanHue;
        if (adjustedChroma1 * adjustedChroma2 == 0) {
            meanHue = hue1 + hue2;
        } else if (Math.abs(hue1 - hue2) <= 180) {
            meanHue = (hue1 + hue2) / 2;
        } else if (hue1 + hue2 < 360) {
            meanHue = (hue1 + hue2 + 360) / 2;
        } else {
            meanHue = (hue1 + hue2 - 360) / 2;
        }
        double t = 1
                - 0.17 * Math.cos(Math.toRadians(meanHue - 30))
                + 0.24 * Math.cos(Math.toRadians(2 * meanHue))
                + 0.32 * Math.cos(Math.toRadians(3 * meanHue + 6))
                - 0.20 * Math.cos(Math.toRadians(4 * meanHue - 63));
        double deltaTheta = 30 * Math.exp(-Math.pow((meanHue - 275) / 25, 2));
        double meanChroma7Adjusted = Math.pow(meanAdjustedChroma, 7);
        double rotation = -2 * Math.sqrt(
                meanChroma7Adjusted / (meanChroma7Adjusted + twentyFive7))
                * Math.sin(Math.toRadians(2 * deltaTheta));
        double lightnessScale = 1 + 0.015 * Math.pow(meanLightness - 50, 2)
                / Math.sqrt(20 + Math.pow(meanLightness - 50, 2));
        double chromaScale = 1 + 0.045 * meanAdjustedChroma;
        double hueScale = 1 + 0.015 * meanAdjustedChroma * t;
        double normalizedLightness = deltaLightness / lightnessScale;
        double normalizedChroma = deltaChroma / chromaScale;
        double normalizedHue = deltaHue / hueScale;
        return Math.sqrt(
                normalizedLightness * normalizedLightness
                        + normalizedChroma * normalizedChroma
                        + normalizedHue * normalizedHue
                        + rotation * normalizedChroma * normalizedHue);
    }

    private static double hueDegrees(double a, double b) {
        if (a == 0 && b == 0) {
            return 0;
        }
        double hue = Math.toDegrees(Math.atan2(b, a));
        return hue < 0 ? hue + 360 : hue;
    }

    private static void writeCandidates(List<Candidate> candidates, Path outputDirectory) {
        for (Candidate candidate : candidates) {
            Mat image = new Mat(candidate.rows(), candidate.columns(), CvType.CV_8UC3);
            try {
                image.put(0, 0, candidate.image());
                if (!Imgcodecs.imwrite(outputDirectory.resolve(candidate.fileName()).toString(), image)) {
                    throw new IllegalStateException("Could not write " + candidate.fileName());
                }
            } finally {
                image.release();
            }
        }
    }

    private static void writeMetrics(
            List<Candidate> candidates,
            double baselineScore,
            int evaluationPixels,
            Path outputFile,
            String improvementColumn) throws IOException {
        StringBuilder csv = new StringBuilder(
                "method,mean_delta_e00," + improvementColumn + ",held_out_pixels\n");
        for (Candidate candidate : candidates) {
            csv.append('"').append(candidate.name()).append("\",")
                    .append(String.format(Locale.ROOT, "%.6f", candidate.meanDeltaE())).append(',')
                    .append(String.format(
                            Locale.ROOT,
                            "%.4f",
                            improvementPercent(baselineScore, candidate.meanDeltaE())))
                    .append(',').append(evaluationPixels).append('\n');
        }
        Files.writeString(outputFile, csv);
    }

    private static void writeComparison(
            List<Candidate> candidates,
            double baselineScore,
            int rows,
            int columns,
            Path outputFile,
            String baselineName) {
        int comparisonRows = (candidates.size() + COMPARISON_COLUMNS - 1) / COMPARISON_COLUMNS;
        Mat comparison = new Mat(
                comparisonRows * CELL_HEIGHT,
                COMPARISON_COLUMNS * CELL_WIDTH,
                CvType.CV_8UC3,
                new Scalar(255, 255, 255));
        try {
            for (int index = 0; index < candidates.size(); index++) {
                Candidate candidate = candidates.get(index);
                int cellX = (index % COMPARISON_COLUMNS) * CELL_WIDTH;
                int cellY = (index / COMPARISON_COLUMNS) * CELL_HEIGHT;
                String scoreLine = String.format(
                        Locale.ROOT,
                        "dE00 %.3f | vs %s %+.2f%%",
                        candidate.meanDeltaE(),
                        baselineName,
                        improvementPercent(baselineScore, candidate.meanDeltaE()));
                Imgproc.putText(
                        comparison,
                        candidate.name(),
                        new org.opencv.core.Point(cellX + 14, cellY + 27),
                        Imgproc.FONT_HERSHEY_SIMPLEX,
                        0.62,
                        new Scalar(20, 20, 20),
                        1,
                        Imgproc.LINE_AA);
                Imgproc.putText(
                        comparison,
                        scoreLine,
                        new org.opencv.core.Point(cellX + 14, cellY + 51),
                        Imgproc.FONT_HERSHEY_SIMPLEX,
                        0.54,
                        new Scalar(20, 20, 20),
                        1,
                        Imgproc.LINE_AA);

                Mat image = new Mat(rows, columns, CvType.CV_8UC3);
                Mat resized = new Mat();
                Mat destination = null;
                try {
                    image.put(0, 0, candidate.image());
                    double scale = Math.min(
                            (double) IMAGE_WIDTH / columns,
                            (double) IMAGE_HEIGHT / rows);
                    int resizedWidth = Math.max(1, (int) Math.round(columns * scale));
                    int resizedHeight = Math.max(1, (int) Math.round(rows * scale));
                    Imgproc.resize(
                            image,
                            resized,
                            new Size(resizedWidth, resizedHeight),
                            0,
                            0,
                            Imgproc.INTER_AREA);
                    int imageX = cellX + (CELL_WIDTH - resizedWidth) / 2;
                    int imageY = cellY + 64 + (IMAGE_HEIGHT - resizedHeight) / 2;
                    destination = comparison.submat(
                            new Rect(imageX, imageY, resizedWidth, resizedHeight));
                    resized.copyTo(destination);
                } finally {
                    if (destination != null) {
                        destination.release();
                    }
                    resized.release();
                    image.release();
                }
            }
            if (!Imgcodecs.imwrite(outputFile.toString(), comparison)) {
                throw new IllegalStateException("Could not write comparison image.");
            }
        } finally {
            comparison.release();
        }
    }

    private static double improvementPercent(double baseline, double value) {
        return 100 * (baseline - value) / baseline;
    }

    private record PixelSplit(int[] training, int[] evaluation) {
    }

    private record Candidate(
            String name,
            String fileName,
            byte[] image,
            double meanDeltaE,
            int rows,
            int columns) {
    }

    private record ChromaCorrection(byte[] image, double globalGain, double[] hueGains) {
    }

    private record LinearRgbCorrection(byte[] image, double[][] coefficients) {
    }

    private record RootPolynomialCorrection(byte[] image, double[][] coefficients) {
    }
}
