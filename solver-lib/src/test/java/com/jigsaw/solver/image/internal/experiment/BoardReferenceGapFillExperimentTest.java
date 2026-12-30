package com.jigsaw.solver.image.internal.experiment;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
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

@EnabledIfSystemProperty(named = "runBoardGapFillExperiment", matches = "true")
class BoardReferenceGapFillExperimentTest {
    private static final double FEATHER_RADIUS = 4;
    private static final double RESIDUAL_BLUR_SIGMA = 18;
    private static final double MAXIMUM_LOCAL_RESIDUAL = 24;
    private static final int COMPARISON_COLUMNS = 2;
    private static final int CELL_WIDTH = 720;
    private static final int CELL_HEIGHT = 480;
    private static final int IMAGE_WIDTH = 690;
    private static final int IMAGE_HEIGHT = 410;

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void fillsBackgroundRemovalGapsFromTheCorrectedReference() throws IOException {
        Path sampleDirectory = configuredPath(
                "boardGapFillSampleDirectory", "target/reference-dewarp-sample");
        Path outputDirectory = configuredPath(
                "boardGapFillOutputDirectory", "target/reference-gap-fill-experiments");
        Files.createDirectories(outputDirectory);

        Mat board = Imgcodecs.imread(sampleDirectory.resolve("board-region.jpg").toString(),
                Imgcodecs.IMREAD_COLOR);
        Mat foreground = Imgcodecs.imread(
                sampleDirectory.resolve("board-region-background-removed.png").toString(),
                Imgcodecs.IMREAD_UNCHANGED);
        Mat correctedReference = Imgcodecs.imread(
                sampleDirectory.resolve("reference-image-board-corrected.jpg").toString(),
                Imgcodecs.IMREAD_COLOR);
        try {
            assertTrue(!board.empty(), "Could not read the rectified board image.");
            assertTrue(!foreground.empty(), "Could not read the background-removed board.");
            assertTrue(!correctedReference.empty(), "Could not read the corrected reference image.");
            assertEquals(3, board.channels(), "Board image must be BGR.");
            assertEquals(4, foreground.channels(), "Foreground image must preserve alpha.");
            assertEquals(board.size(), foreground.size(), "Foreground and board dimensions differ.");
            assertEquals(board.size(), correctedReference.size(), "Reference and board dimensions differ.");

            int rows = board.rows();
            int columns = board.cols();
            int pixels = Math.toIntExact(board.total());
            byte[] boardBytes = new byte[pixels * 3];
            byte[] foregroundBytes = new byte[pixels * 4];
            byte[] referenceBytes = new byte[pixels * 3];
            byte[] alpha = new byte[pixels];
            board.get(0, 0, boardBytes);
            foreground.get(0, 0, foregroundBytes);
            correctedReference.get(0, 0, referenceBytes);
            for (int pixel = 0; pixel < pixels; pixel++) {
                alpha[pixel] = foregroundBytes[pixel * 4 + 3];
            }

            float[] boardLab = toLab(boardBytes, rows, columns);
            float[] referenceLab = toLab(referenceBytes, rows, columns);
            ComponentFilter filter = rejectDetachedInconsistentComponents(
                    alpha, boardLab, referenceLab, rows, columns);
            float[] unfilteredResidual = estimateLocalResidualField(
                    filter.mask(), boardLab, referenceLab, rows, columns);
            MismatchFilter mismatchFilter = rejectLocalInconsistencies(
                    filter.mask(), boardLab, referenceLab, unfilteredResidual, rows, columns);
            float[] filteredResidual = estimateLocalResidualField(
                    mismatchFilter.mask(), boardLab, referenceLab, rows, columns);
            float[] noResidual = new float[pixels * 3];

            List<Variant> variants = new ArrayList<>();
            variants.add(new Variant(
                    "Reference fill (hard alpha)",
                    compose(boardLab, referenceLab, alpha, noResidual, rows, columns, 0),
                    edgeMismatch(alpha, boardLab, referenceLab, noResidual, rows, columns, 0)));
            variants.add(new Variant(
                    "Reference fill (feathered edge)",
                    compose(boardLab, referenceLab, alpha, noResidual, rows, columns,
                            FEATHER_RADIUS),
                    edgeMismatch(alpha, boardLab, referenceLab, noResidual, rows, columns,
                            FEATHER_RADIUS)));
            variants.add(new Variant(
                    "Local Lab edge match",
                    compose(boardLab, referenceLab, alpha, unfilteredResidual, rows, columns,
                            FEATHER_RADIUS),
                    edgeMismatch(alpha, boardLab, referenceLab, unfilteredResidual, rows, columns,
                            FEATHER_RADIUS)));
            variants.add(new Variant(
                    "Reject detached mismatches + edge match",
                    compose(boardLab, referenceLab, filter.mask(), unfilteredResidual, rows, columns,
                            FEATHER_RADIUS),
                    edgeMismatch(filter.mask(), boardLab, referenceLab, unfilteredResidual, rows, columns,
                            FEATHER_RADIUS)));
            variants.add(new Variant(
                    "Reject local mismatch regions + edge match",
                    compose(boardLab, referenceLab, mismatchFilter.mask(), filteredResidual,
                            rows, columns, FEATHER_RADIUS),
                    edgeMismatch(mismatchFilter.mask(), boardLab, referenceLab, filteredResidual,
                            rows, columns, FEATHER_RADIUS)));

            for (Variant variant : variants) {
                writeImage(outputDirectory.resolve(variant.fileName()), variant.image(), rows, columns);
            }
            writeComparison(
                    variants,
                    outputDirectory.resolve("reference-gap-fill-comparison.jpg"),
                    rows,
                    columns);
            writeMetrics(
                    variants,
                    filter,
                    mismatchFilter,
                    outputDirectory.resolve("gap-fill-metrics.csv"));
            System.out.printf(
                    Locale.ROOT,
                    "Rejected %d detached components (%d pixels); consistency threshold %.2f Lab units.%n",
                    filter.removedComponents(),
                    filter.removedPixels(),
                    filter.threshold());
            System.out.printf(
                    Locale.ROOT,
                    "Rejected %d local mismatch regions (%d pixels); residual threshold %.2f Lab units.%n",
                    mismatchFilter.removedComponents(),
                    mismatchFilter.removedPixels(),
                    mismatchFilter.threshold());
            for (Variant variant : variants) {
                System.out.printf(
                        Locale.ROOT,
                        "%s: mean boundary residual %.4f Lab units%n",
                        variant.name(),
                        variant.boundaryMismatch());
            }
            System.out.println("Gap-fill comparison: "
                    + outputDirectory.resolve("reference-gap-fill-comparison.jpg"));
            System.out.println("Gap-fill metrics: "
                    + outputDirectory.resolve("gap-fill-metrics.csv"));
            filter.release();
            mismatchFilter.release();
        } finally {
            correctedReference.release();
            foreground.release();
            board.release();
        }
    }

    private static ComponentFilter rejectDetachedInconsistentComponents(
            byte[] alpha,
            float[] boardLab,
            float[] referenceLab,
            int rows,
            int columns) {
        Mat mask = binaryMask(alpha, rows, columns);
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            int componentCount = Imgproc.connectedComponentsWithStats(
                    mask, labels, stats, centroids, 8, CvType.CV_32S);
            int mainComponent = 0;
            int mainArea = 0;
            for (int component = 1; component < componentCount; component++) {
                int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                if (area > mainArea) {
                    mainArea = area;
                    mainComponent = component;
                }
            }
            if (mainArea == 0) {
                return new ComponentFilter(alpha.clone(), 0, 0, 0);
            }

            int[] labelsByPixel = new int[alpha.length];
            labels.get(0, 0, labelsByPixel);
            double[] mainErrors = new double[mainArea];
            int mainErrorCount = 0;
            double[] errorSums = new double[componentCount];
            int[] errorCounts = new int[componentCount];
            for (int pixel = 0; pixel < alpha.length; pixel++) {
                int component = labelsByPixel[pixel];
                if (component == 0 || (alpha[pixel] & 0xff) < 200) {
                    continue;
                }
                double error = labDistance(boardLab, referenceLab, pixel);
                errorSums[component] += error;
                errorCounts[component]++;
                if (component == mainComponent) {
                    mainErrors[mainErrorCount++] = error;
                }
            }
            double[] sortedMain = Arrays.copyOf(mainErrors, mainErrorCount);
            Arrays.sort(sortedMain);
            double median = median(sortedMain);
            double[] deviations = new double[sortedMain.length];
            for (int index = 0; index < sortedMain.length; index++) {
                deviations[index] = Math.abs(sortedMain[index] - median);
            }
            Arrays.sort(deviations);
            double threshold = Math.min(42, Math.max(18, median + 4 * 1.4826 * median(deviations)));

            byte[] cleaned = alpha.clone();
            int removedComponents = 0;
            int removedPixels = 0;
            for (int component = 1; component < componentCount; component++) {
                if (component == mainComponent || errorCounts[component] == 0
                        || errorSums[component] / errorCounts[component] <= threshold) {
                    continue;
                }
                Core.compare(labels, new Scalar(component), mask, Core.CMP_EQ);
                byte[] componentPixels = new byte[alpha.length];
                mask.get(0, 0, componentPixels);
                for (int pixel = 0; pixel < componentPixels.length; pixel++) {
                    if ((componentPixels[pixel] & 0xff) != 0) {
                        cleaned[pixel] = 0;
                        removedPixels++;
                    }
                }
                removedComponents++;
            }
            return new ComponentFilter(cleaned, removedComponents, removedPixels, threshold);
        } finally {
            centroids.release();
            stats.release();
            labels.release();
            mask.release();
        }
    }

    private static float[] estimateLocalResidualField(
            byte[] mask,
            float[] boardLab,
            float[] referenceLab,
            int rows,
            int columns) {
        int pixels = rows * columns;
        float[] residuals = new float[pixels * 3];
        float[] weights = new float[pixels];
        double[][] channelSamples = {new double[pixels], new double[pixels], new double[pixels]};
        int sampleCount = 0;
        for (int pixel = 0; pixel < pixels; pixel++) {
            if ((mask[pixel] & 0xff) < 200) {
                continue;
            }

            double magnitude = labDistance(boardLab, referenceLab, pixel);
            if (magnitude > MAXIMUM_LOCAL_RESIDUAL * 2) {
                continue;
            }
            weights[pixel] = 1;
            for (int channel = 0; channel < 3; channel++) {
                double residual = boardLab[pixel * 3 + channel] - referenceLab[pixel * 3 + channel];
                residuals[pixel * 3 + channel] = (float) Math.max(
                        -MAXIMUM_LOCAL_RESIDUAL, Math.min(MAXIMUM_LOCAL_RESIDUAL, residual));
                channelSamples[channel][sampleCount] = residual;
            }
            sampleCount++;
        }
        double[] fallback = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            double[] values = Arrays.copyOf(channelSamples[channel], sampleCount);
            Arrays.sort(values);
            fallback[channel] = median(values);
        }

        Mat residualMat = new Mat(rows, columns, CvType.CV_32FC3);
        Mat weightMat = new Mat(rows, columns, CvType.CV_32FC1);
        Mat blurredResidual = new Mat();
        Mat blurredWeights = new Mat();
        try {
            residualMat.put(0, 0, residuals);
            weightMat.put(0, 0, weights);
            Imgproc.GaussianBlur(
                    residualMat, blurredResidual, new Size(0, 0), RESIDUAL_BLUR_SIGMA);
            Imgproc.GaussianBlur(
                    weightMat, blurredWeights, new Size(0, 0), RESIDUAL_BLUR_SIGMA);
            float[] smoothedResiduals = new float[pixels * 3];
            float[] smoothedWeights = new float[pixels];
            blurredResidual.get(0, 0, smoothedResiduals);
            blurredWeights.get(0, 0, smoothedWeights);
            for (int pixel = 0; pixel < pixels; pixel++) {
                float weight = smoothedWeights[pixel];
                for (int channel = 0; channel < 3; channel++) {
                    int offset = pixel * 3 + channel;
                    smoothedResiduals[offset] = weight > 0.02
                            ? smoothedResiduals[offset] / weight
                            : (float) fallback[channel];
                }
            }
            return smoothedResiduals;
        } finally {
            blurredWeights.release();
            blurredResidual.release();
            weightMat.release();
            residualMat.release();
        }
    }

    private static MismatchFilter rejectLocalInconsistencies(
            byte[] alpha,
            float[] boardLab,
            float[] referenceLab,
            float[] residualField,
            int rows,
            int columns) {
        double[] errors = new double[alpha.length];
        int errorCount = 0;
        for (int pixel = 0; pixel < alpha.length; pixel++) {
            if ((alpha[pixel] & 0xff) < 200) {
                continue;
            }
            double squared = 0;
            for (int channel = 0; channel < 3; channel++) {
                int offset = pixel * 3 + channel;
                double residual = boardLab[offset] - referenceLab[offset] - residualField[offset];
                squared += residual * residual;
            }
            errors[errorCount++] = Math.sqrt(squared);
        }
        double[] sortedErrors = Arrays.copyOf(errors, errorCount);
        Arrays.sort(sortedErrors);
        double errorMedian = median(sortedErrors);
        double[] deviations = new double[sortedErrors.length];
        for (int index = 0; index < sortedErrors.length; index++) {
            deviations[index] = Math.abs(sortedErrors[index] - errorMedian);
        }
        Arrays.sort(deviations);
        double threshold = Math.max(8, errorMedian + 3 * 1.4826 * median(deviations));

        Mat anomalyMask = new Mat(rows, columns, CvType.CV_8UC1);
        Mat closedMask = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            byte[] anomalyBytes = new byte[alpha.length];
            int errorIndex = 0;
            for (int pixel = 0; pixel < alpha.length; pixel++) {
                if ((alpha[pixel] & 0xff) >= 200) {
                    anomalyBytes[pixel] = (byte) (errors[errorIndex++] > threshold ? 255 : 0);
                }
            }
            anomalyMask.put(0, 0, anomalyBytes);
            Imgproc.morphologyEx(anomalyMask, closedMask, Imgproc.MORPH_CLOSE, kernel);
            int componentCount = Imgproc.connectedComponentsWithStats(
                    closedMask, labels, stats, centroids, 8, CvType.CV_32S);
            int[] labelsByPixel = new int[alpha.length];
            labels.get(0, 0, labelsByPixel);
            byte[] cleaned = alpha.clone();
            int minimumArea = Math.max(32, alpha.length / 5000);
            int removedComponents = 0;
            int removedPixels = 0;
            for (int component = 1; component < componentCount; component++) {
                int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
                if (area < minimumArea) {
                    continue;
                }
                removedComponents++;
                for (int pixel = 0; pixel < labelsByPixel.length; pixel++) {
                    if (labelsByPixel[pixel] == component && (cleaned[pixel] & 0xff) >= 200) {
                        cleaned[pixel] = 0;
                        removedPixels++;
                    }
                }
            }
            return new MismatchFilter(cleaned, removedComponents, removedPixels, threshold);
        } finally {
            centroids.release();
            stats.release();
            labels.release();
            kernel.release();
            closedMask.release();
            anomalyMask.release();
        }
    }

    private static byte[] compose(
            float[] boardLab,
            float[] referenceLab,
            byte[] alpha,
            float[] residualField,
            int rows,
            int columns,
            double featherRadius) {
        float[] blend = featherRadius <= 0
                ? binaryBlend(alpha)
                : featheredBlend(alpha, rows, columns, featherRadius);
        float[] outputLab = new float[boardLab.length];
        for (int pixel = 0; pixel < alpha.length; pixel++) {
            int offset = pixel * 3;
            float boardWeight = blend[pixel];
            for (int channel = 0; channel < 3; channel++) {
                float filledReference = referenceLab[offset + channel] + residualField[offset + channel];
                outputLab[offset + channel] = boardWeight * boardLab[offset + channel]
                        + (1 - boardWeight) * filledReference;
            }
        }
        return fromLab(outputLab, rows, columns);
    }

    private static float[] binaryBlend(byte[] alpha) {
        float[] blend = new float[alpha.length];
        for (int pixel = 0; pixel < alpha.length; pixel++) {
            blend[pixel] = (alpha[pixel] & 0xff) >= 200 ? 1 : 0;
        }
        return blend;
    }

    private static float[] featheredBlend(
            byte[] alpha, int rows, int columns, double radius) {
        Mat foreground = binaryMask(alpha, rows, columns);
        Mat background = new Mat();
        Mat insideDistance = new Mat();
        Mat outsideDistance = new Mat();
        try {
            Core.bitwise_not(foreground, background);
            Imgproc.distanceTransform(foreground, insideDistance, Imgproc.DIST_L2, 3);
            Imgproc.distanceTransform(background, outsideDistance, Imgproc.DIST_L2, 3);
            float[] inside = new float[alpha.length];
            float[] outside = new float[alpha.length];
            insideDistance.get(0, 0, inside);
            outsideDistance.get(0, 0, outside);
            float[] blend = new float[alpha.length];
            for (int pixel = 0; pixel < alpha.length; pixel++) {
                double signedDistance = (alpha[pixel] & 0xff) >= 200
                        ? inside[pixel]
                        : -outside[pixel];
                blend[pixel] = (float) Math.max(0, Math.min(1, 0.5 + signedDistance / (2 * radius)));
            }
            return blend;
        } finally {
            outsideDistance.release();
            insideDistance.release();
            background.release();
            foreground.release();
        }
    }

    private static double edgeMismatch(
            byte[] alpha,
            float[] boardLab,
            float[] referenceLab,
            float[] residualField,
            int rows,
            int columns,
            double featherRadius) {
        float[] blend = featherRadius <= 0
                ? binaryBlend(alpha)
                : featheredBlend(alpha, rows, columns, featherRadius);
        double sum = 0;
        int count = 0;
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < columns; x++) {
                int pixel = y * columns + x;
                if ((alpha[pixel] & 0xff) < 200) {
                    continue;
                }
                int[] neighbors = {
                    x > 0 ? pixel - 1 : -1,
                    x + 1 < columns ? pixel + 1 : -1,
                    y > 0 ? pixel - columns : -1,
                    y + 1 < rows ? pixel + columns : -1
                };
                for (int neighbor : neighbors) {
                    if (neighbor < 0 || (alpha[neighbor] & 0xff) >= 200) {
                        continue;
                    }
                    double squared = 0;
                    for (int channel = 0; channel < 3; channel++) {
                        int insideOffset = pixel * 3 + channel;
                        int outsideOffset = neighbor * 3 + channel;
                        double insideOutput = blend[pixel] * boardLab[insideOffset]
                                + (1 - blend[pixel])
                                * (referenceLab[insideOffset] + residualField[insideOffset]);
                        double outsideOutput = blend[neighbor] * boardLab[outsideOffset]
                                + (1 - blend[neighbor])
                                * (referenceLab[outsideOffset] + residualField[outsideOffset]);
                        double expectedReferenceEdge =
                                referenceLab[insideOffset] - referenceLab[outsideOffset];
                        double difference = insideOutput - outsideOutput - expectedReferenceEdge;
                        squared += difference * difference;
                    }
                    sum += Math.sqrt(squared);
                    count++;
                }
            }
        }
        return count == 0 ? 0 : sum / count;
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

    private static Mat binaryMask(byte[] alpha, int rows, int columns) {
        byte[] binary = new byte[alpha.length];
        for (int pixel = 0; pixel < alpha.length; pixel++) {
            binary[pixel] = (byte) ((alpha[pixel] & 0xff) >= 200 ? 255 : 0);
        }
        Mat mask = new Mat(rows, columns, CvType.CV_8UC1);
        mask.put(0, 0, binary);
        return mask;
    }

    private static double labDistance(float[] left, float[] right, int pixel) {
        int offset = pixel * 3;
        double deltaL = left[offset] - right[offset];
        double deltaA = left[offset + 1] - right[offset + 1];
        double deltaB = left[offset + 2] - right[offset + 2];
        return Math.sqrt(deltaL * deltaL + deltaA * deltaA + deltaB * deltaB);
    }

    private static double median(double[] sortedValues) {
        if (sortedValues.length == 0) {
            return 0;
        }
        int middle = sortedValues.length / 2;
        return sortedValues.length % 2 == 0
                ? (sortedValues[middle - 1] + sortedValues[middle]) / 2
                : sortedValues[middle];
    }

    private static void writeImage(Path path, byte[] bytes, int rows, int columns) {
        Mat image = new Mat(rows, columns, CvType.CV_8UC3);
        try {
            image.put(0, 0, bytes);
            if (!Imgcodecs.imwrite(path.toString(), image)) {
                throw new IllegalStateException("Could not write " + path);
            }
        } finally {
            image.release();
        }
    }

    private static void writeComparison(
            List<Variant> variants, Path path, int rows, int columns) {
        int comparisonRows = (variants.size() + COMPARISON_COLUMNS - 1) / COMPARISON_COLUMNS;
        Mat comparison = new Mat(
                comparisonRows * CELL_HEIGHT,
                COMPARISON_COLUMNS * CELL_WIDTH,
                CvType.CV_8UC3,
                new Scalar(255, 255, 255));
        try {
            for (int index = 0; index < variants.size(); index++) {
                Variant variant = variants.get(index);
                int cellX = (index % COMPARISON_COLUMNS) * CELL_WIDTH;
                int cellY = (index / COMPARISON_COLUMNS) * CELL_HEIGHT;
                Imgproc.putText(
                        comparison,
                        variant.name(),
                        new org.opencv.core.Point(cellX + 14, cellY + 27),
                        Imgproc.FONT_HERSHEY_SIMPLEX,
                        0.55,
                        new Scalar(20, 20, 20),
                        1,
                        Imgproc.LINE_AA);
                Imgproc.putText(
                        comparison,
                        String.format(Locale.ROOT, "Boundary residual %.2f Lab", variant.boundaryMismatch()),
                        new org.opencv.core.Point(cellX + 14, cellY + 50),
                        Imgproc.FONT_HERSHEY_SIMPLEX,
                        0.52,
                        new Scalar(20, 20, 20),
                        1,
                        Imgproc.LINE_AA);
                Mat image = new Mat(rows, columns, CvType.CV_8UC3);
                Mat resized = new Mat();
                Mat destination = null;
                try {
                    image.put(0, 0, variant.image());
                    double scale = Math.min(
                            (double) IMAGE_WIDTH / columns,
                            (double) IMAGE_HEIGHT / rows);
                    int width = Math.max(1, (int) Math.round(columns * scale));
                    int height = Math.max(1, (int) Math.round(rows * scale));
                    Imgproc.resize(image, resized, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
                    int x = cellX + (CELL_WIDTH - width) / 2;
                    int y = cellY + 60 + (IMAGE_HEIGHT - height) / 2;
                    destination = comparison.submat(new org.opencv.core.Rect(x, y, width, height));
                    resized.copyTo(destination);
                } finally {
                    if (destination != null) {
                        destination.release();
                    }
                    resized.release();
                    image.release();
                }
            }
            if (!Imgcodecs.imwrite(path.toString(), comparison)) {
                throw new IllegalStateException("Could not write comparison image " + path);
            }
        } finally {
            comparison.release();
        }
    }

    private static void writeMetrics(
            List<Variant> variants,
            ComponentFilter filter,
            MismatchFilter mismatchFilter,
            Path path) throws IOException {
        StringBuilder csv = new StringBuilder(
                "variant,mean_boundary_residual_lab,detached_components_rejected,detached_pixels_rejected,consistency_threshold_lab,local_mismatch_regions_rejected,local_mismatch_pixels_rejected,local_mismatch_threshold_lab\n");
        for (Variant variant : variants) {
            csv.append('"')
                    .append(variant.name().replace("\"", "\"\""))
                    .append("\",")
                    .append(String.format(Locale.ROOT, "%.6f", variant.boundaryMismatch()))
                    .append(',')
                    .append(filter.removedComponents())
                    .append(',')
                    .append(filter.removedPixels())
                    .append(',')
                    .append(String.format(Locale.ROOT, "%.6f", filter.threshold()))
                    .append(',')
                    .append(mismatchFilter.removedComponents())
                    .append(',')
                    .append(mismatchFilter.removedPixels())
                    .append(',')
                    .append(String.format(Locale.ROOT, "%.6f", mismatchFilter.threshold()))
                    .append('\n');
        }
        Files.writeString(path, csv);
    }

    private static Path configuredPath(String property, String defaultValue) {
        return Path.of(System.getProperty(property, defaultValue)).toAbsolutePath().normalize();
    }

    private record ComponentFilter(
            byte[] mask,
            int removedComponents,
            int removedPixels,
            double threshold) {
        void release() {
            Arrays.fill(mask, (byte) 0);
        }
    }

    private record MismatchFilter(
            byte[] mask,
            int removedComponents,
            int removedPixels,
            double threshold) {
        void release() {
            Arrays.fill(mask, (byte) 0);
        }
    }

    private record Variant(String name, byte[] image, double boundaryMismatch) {
        String fileName() {
            return name.toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]+", "-")
                    .replaceAll("(^-|-$)", "") + ".png";
        }
    }
}
