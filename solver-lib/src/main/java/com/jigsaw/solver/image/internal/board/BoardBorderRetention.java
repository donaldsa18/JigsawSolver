package com.jigsaw.solver.image.internal.board;

import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;

/**
 * An initial-mask alternative for distributed missing border artwork. The screen
 * detects uncertainty; it does not certify that the accepted pixels are puzzle.
 */
final class BoardBorderRetention {
    private static final long MAX_CONTEXT_PIXELS = 3_000_000;

    private BoardBorderRetention() {
    }

    static void recover(Mat source, Point[] corners, Mat alpha, PieceSizeEstimate size) {
        if (size == null || !valid(alpha.cols(), alpha.rows(), size.width(), size.height())
                || contextTooLarge(alpha.cols(), alpha.rows())
                || !distributedPoor(patches(bytes(alpha), alpha.cols(), alpha.rows(),
                        Math.sqrt((double) size.width() * size.height())))) {
            return;
        }
        FutureTask<Void> task = new FutureTask<>(() -> {
            recoverOnWorker(source, corners, alpha, size);
            return null;
        });
        Thread worker = new Thread(task, "board-border-recovery");
        worker.start();
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    task.get();
                    return;
                } catch (InterruptedException exception) {
                    interrupted = true;
                } catch (ExecutionException exception) {
                    throw new IllegalStateException("Border recovery failed", exception);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean contextTooLarge(int w, int h) {
        long px = Math.max(6, (long) Math.rint(w * .06));
        long py = Math.max(6, (long) Math.rint(h * .06));
        return (w + 2 * px) * (h + 2 * py) > MAX_CONTEXT_PIXELS;
    }

    private static void recoverOnWorker(Mat source, Point[] corners, Mat alpha, PieceSizeEstimate size) {
        int w = alpha.cols();
        int h = alpha.rows();
        int px = Math.max(6, (int) Math.rint(w * .06));
        int py = Math.max(6, (int) Math.rint(h * .06));
        Rect board = new Rect(px, py, w, h);
        Mat context = new Mat();
        MatOfPoint2f sourcePoints = new MatOfPoint2f(corners);
        MatOfPoint2f targetPoints = new MatOfPoint2f(new Point(px, py), new Point(px + w - 1, py),
                new Point(px + w - 1, py + h - 1), new Point(px, py + h - 1));
        Mat transform = null;
        Mat inverse = null;
        MatOfPoint2f contextEdges = null;
        MatOfPoint2f sourceEdges = null;
        Mat alternate = null;
        try {
            int contextWidth = w + 2 * px;
            int contextHeight = h + 2 * py;
            inverse = Imgproc.getPerspectiveTransform(targetPoints, sourcePoints);
            contextEdges = new MatOfPoint2f(new Point(0, 0), new Point(contextWidth - 1, 0),
                    new Point(contextWidth - 1, contextHeight - 1), new Point(0, contextHeight - 1));
            sourceEdges = new MatOfPoint2f();
            Core.perspectiveTransform(contextEdges, sourceEdges, inverse);
            for (Point point : sourceEdges.toArray()) {
                if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || point.x < 0 || point.y < 0
                        || point.x > source.cols() - 1 || point.y > source.rows() - 1) {
                    return;
                }
            }
            transform = Imgproc.getPerspectiveTransform(sourcePoints, targetPoints);
            Imgproc.warpPerspective(source, context, transform, new Size(contextWidth, contextHeight));
            Table table = Table.observe(context, board);
            if (table == null) {
                return;
            }
            alternate = propose(context, board, size.width(), size.height(), alpha, table);
            if (alternate != null && selectCandidate(context, board, size.width(), size.height(), alpha,
                    alternate, table)) {
                alternate.copyTo(alpha);
            }
        } finally {
            context.release();
            sourcePoints.release();
            targetPoints.release();
            if (transform != null) {
                transform.release();
            }
            if (inverse != null) {
                inverse.release();
            }
            if (contextEdges != null) {
                contextEdges.release();
            }
            if (sourceEdges != null) {
                sourceEdges.release();
            }
            if (alternate != null) {
                alternate.release();
            }
        }
    }

    static boolean selectCandidate(Mat context, Rect board, double pieceWidth, double pieceHeight,
            Mat baseline, Mat candidate) {
        if (!validInput(context, board, pieceWidth, pieceHeight, baseline, candidate)) {
            return false;
        }
        Table table = Table.observe(context, board);
        return table != null && selectCandidate(context, board, pieceWidth, pieceHeight, baseline, candidate, table);
    }

    private static boolean selectCandidate(Mat context, Rect board, double pieceWidth, double pieceHeight,
            Mat baseline, Mat candidate, Table table) {
        if (!validInput(context, board, pieceWidth, pieceHeight, baseline, candidate)) {
            return false;
        }
        byte[] before = bytes(baseline);
        byte[] after = bytes(candidate);
        double p = Math.sqrt(pieceWidth * pieceHeight);
        double[][][] base = patches(before, board.width, board.height, p);
        if (!distributedPoor(base)) {
            return false;
        }
        double[][][] alt = patches(after, board.width, board.height, p);
        int improvements = 0;
        for (int side = 0; side < 4; side++) {
            double[] values = new double[8];
            for (int patch = 0; patch < 8; patch++) {
                if (base[side][patch][1] > .1) {
                    return false;
                }
                values[patch] = alt[side][patch][0];
                if (base[side][patch][0] < .70 && values[patch] - base[side][patch][0] >= .20) {
                    improvements++;
                }
            }
            Arrays.sort(values);
            if ((values[3] + values[4]) / 2 < .80) {
                return false;
            }
        }
        if (improvements < 6) {
            return false;
        }
        int added = 0;
        int conflict = 0;
        for (int y = 0; y < board.height; y++) {
            for (int x = 0; x < board.width; x++) {
                int i = y * board.width + x;
                int old = before[i] & 255;
                int next = after[i] & 255;
                if (old != 0 && old != next) {
                    return false;
                }
                if (old == 0 && next == 255) {
                    added++;
                    if (table.distance[(y + board.y) * context.cols() + x + board.x] <= .5 * table.threshold) {
                        conflict++;
                    }
                }
            }
        }
        return added > 0 && added <= .35 * before.length && conflict <= .05 * added;
    }

    private static boolean validInput(Mat context, Rect b, double pw, double ph, Mat baseline, Mat candidate) {
        return context.type() == CvType.CV_8UC3 && baseline.type() == CvType.CV_8UC1
                && candidate.type() == CvType.CV_8UC1 && candidate.size().equals(baseline.size())
                && b.width == baseline.cols() && b.height == baseline.rows()
                && b.x >= 5 && b.y >= 5 && b.x + b.width <= context.cols() - 5
                && b.y + b.height <= context.rows() - 5 && valid(b.width, b.height, pw, ph);
    }

    private static boolean valid(int w, int h, double pw, double ph) {
        if (!Double.isFinite(pw) || !Double.isFinite(ph) || Math.min(pw, ph) < 12) {
            return false;
        }
        double p = Math.sqrt(pw * ph);
        if (!Double.isFinite(p) || p > Math.min(w, h) / 4.0) {
            return false;
        }
        int margin = (int) Math.rint(p);
        return w - 2 * margin >= 32 && h - 2 * margin >= 32;
    }

    private static double[][][] patches(byte[] alpha, int w, int h, double p) {
        int lo = Math.max(2, (int) Math.rint(.20 * p));
        int hi = Math.max(lo + 1, (int) Math.rint(.45 * p));
        int margin = (int) Math.rint(p);
        double[][][] result = new double[4][8][2];
        for (int side = 0; side < 4; side++) {
            boolean horizontal = side < 2;
            int length = horizontal ? w : h;
            for (int patch = 0; patch < 8; patch++) {
                int a = (int) Math.rint(margin + (length - 2.0 * margin) * patch / 8);
                int b = (int) Math.rint(margin + (length - 2.0 * margin) * (patch + 1) / 8);
                result[side][patch] = patchCoverage(alpha, w, h, side, a, b, lo, hi);
            }
        }
        return result;
    }

    private static double[] patchCoverage(byte[] alpha, int w, int h, int side, int a, int b, int lo, int hi) {
        int opaque = 0;
        int partial = 0;
        boolean horizontal = side < 2;
        for (int t = a; t < b; t++) {
            for (int d = lo; d < hi; d++) {
                int x = horizontal ? t : side == 2 ? d : w - hi + d - lo;
                int y = horizontal ? side == 0 ? d : h - hi + d - lo : t;
                int value = alpha[y * w + x] & 255;
                opaque += value == 255 ? 1 : 0;
                partial += value > 0 && value < 255 ? 1 : 0;
            }
        }
        double count = (b - a) * (hi - lo);
        return new double[]{opaque / count, partial / count};
    }

    private static boolean distributedPoor(double[][][] patches) {
        int sides = 0;
        for (double[][] side : patches) {
            int poor = 0;
            for (double[] patch : side) {
                if (patch[1] > .1) {
                    return false;
                }
                poor += patch[0] < .70 ? 1 : 0;
            }
            sides += poor >= 3 ? 1 : 0;
        }
        return sides >= 2;
    }

    private static byte[] bytes(Mat mat) {
        byte[] result = new byte[(int) mat.total() * mat.channels()];
        mat.get(0, 0, result);
        return result;
    }

    private static Mat propose(Mat context, Rect b, double pw, double ph, Mat baseline, Table table) {
        int w = context.cols();
        int h = context.rows();
        double p = Math.sqrt(pw * ph);
        Seeds selected = seeds(w, h, b, p, table);
        if (selected == null) {
            return null;
        }
        byte[] seeds = selected.labels();
        double[] backgroundCenter = selected.backgroundCenter();
        byte[] markers = new byte[w * h];
        for (int i = 0; i < markers.length; i++) {
            markers[i] = (byte) (distance(table.lab, i, backgroundCenter) <= table.threshold
                    ? Imgproc.GC_PR_BGD
                    : Imgproc.GC_PR_FGD);
            if (seeds[i] == 1) {
                markers[i] = (byte) Imgproc.GC_BGD;
            } else if (seeds[i] == 2) {
                markers[i] = (byte) Imgproc.GC_FGD;
            }
        }
        return grabCandidate(context, b, p, baseline, markers);
    }

    private record Seeds(byte[] labels, double[] backgroundCenter) {
    }

    private static Seeds seeds(int w, int h, Rect b, double p, Table table) {
        int lo = Math.max(2, (int) Math.rint(.20 * p));
        int hi = Math.max(lo + 1, (int) Math.rint(.45 * p));
        byte[] seeds = new byte[w * h];
        int[] backgroundHistogram = new int[3 * 256];
        int backgroundCount = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (outside(x, y, b) && table.distance[i] <= table.threshold) {
                    seeds[i] = 1;
                    backgroundCount++;
                    for (int c = 0; c < 3; c++) {
                        backgroundHistogram[c * 256 + (table.lab[3 * i + c] & 255)]++;
                    }
                }
            }
        }
        if (backgroundCount < 100) {
            return null;
        }
        double[] backgroundCenter = medianChannels(backgroundHistogram, backgroundCount);
        double[] covered = new double[4];
        int[] counts = new int[4];
        for (int y = b.y; y < b.y + b.height; y++) {
            for (int x = b.x; x < b.x + b.width; x++) {
                int dx = x - b.x;
                int dy = y - b.y;
                int sides = borderBands(dx, dy, b, lo, hi);
                boolean clear = table.distance[y * w + x] > table.threshold + 6;
                for (int s = 0; s < 4; s++) {
                    if ((sides & (1 << s)) != 0) {
                        counts[s]++;
                        if (clear) {
                            covered[s]++;
                            seeds[y * w + x] = 2;
                        }
                    }
                }
            }
        }
        for (int s = 0; s < 4; s++) {
            if (counts[s] == 0 || covered[s] / counts[s] < .20) {
                return null;
            }
        }
        return new Seeds(seeds, backgroundCenter);
    }

    private static int borderBands(int x, int y, Rect b, int lo, int hi) {
        return (y >= lo && y < hi ? 1 : 0)
                | (y >= b.height - hi && y < b.height - lo ? 2 : 0)
                | (x >= lo && x < hi ? 4 : 0)
                | (x >= b.width - hi && x < b.width - lo ? 8 : 0);
    }

    private static Mat grabCandidate(Mat context, Rect b, double p, Mat baseline, byte[] markers) {
        int w = context.cols();
        int h = context.rows();
        Mat mask = new Mat(h, w, CvType.CV_8UC1);
        Mat bgModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        Mat fgModel = Mat.zeros(1, 65, CvType.CV_64FC1);
        Mat binary = new Mat(h, w, CvType.CV_8UC1);
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            mask.put(0, 0, markers);
            Core.setRNGSeed(0);
            Imgproc.grabCut(context, mask, new Rect(), bgModel, fgModel, 5, Imgproc.GC_INIT_WITH_MASK);
            mask.get(0, 0, markers);
            for (int i = 0; i < markers.length; i++) {
                markers[i] = (byte) ((markers[i] == Imgproc.GC_FGD || markers[i] == Imgproc.GC_PR_FGD) ? 255 : 0);
            }
            binary.put(0, 0, markers);
            int n = Imgproc.connectedComponentsWithStats(binary, labels, stats, centroids, 8, CvType.CV_32S);
            boolean[] keep = new boolean[n];
            for (int i = 1; i < n; i++) {
                keep[i] = stats.get(i, Imgproc.CC_STAT_AREA)[0] >= p * p / 16;
            }
            int[] components = new int[w * h];
            labels.get(0, 0, components);
            byte[] alpha = bytes(baseline);
            int added = 0;
            for (int y = 0; y < b.height; y++) {
                for (int x = 0; x < b.width; x++) {
                    int i = y * b.width + x;
                    if (alpha[i] == 0 && keep[components[(y + b.y) * w + x + b.x]]) {
                        alpha[i] = (byte) 255;
                        added++;
                    }
                }
            }
            if (added == 0 || added > .35 * alpha.length) {
                return null;
            }
            Mat result = new Mat(b.height, b.width, CvType.CV_8UC1);
            result.put(0, 0, alpha);
            return result;
        } finally {
            mask.release();
            bgModel.release();
            fgModel.release();
            binary.release();
            labels.release();
            stats.release();
            centroids.release();
        }
    }

    private static boolean outside(int x, int y, Rect b) {
        return x < b.x - 3 || y < b.y - 3 || x >= b.x + b.width + 3 || y >= b.y + b.height + 3;
    }

    private static double distance(byte[] lab, int i, double[] center) {
        double sum = 0;
        for (int c = 0; c < 3; c++) {
            double d = (lab[3 * i + c] & 255) - center[c];
            sum += d * d;
        }
        return Math.sqrt(sum);
    }

    private static double[] medianChannels(int[] hist, int count) {
        double[] result = new double[3];
        for (int c = 0; c < 3; c++) {
            int seen = 0;
            int lower = -1;
            for (int value = 0; value < 256; value++) {
                seen += hist[c * 256 + value];
                if (lower < 0 && seen > (count - 1) / 2) {
                    lower = value;
                }
                if (seen > count / 2) {
                    result[c] = (lower + value) / 2.0;
                    break;
                }
            }
        }
        return result;
    }

    private static final class Table {
        final byte[] lab;
        final double[] distance;
        final double threshold;

        private Table(byte[] lab, double[] distance, double threshold) {
            this.lab = lab;
            this.distance = distance;
            this.threshold = threshold;
        }

        static Table observe(Mat context, Rect b) {
            Mat labMat = new Mat();
            try {
                Imgproc.cvtColor(context, labMat, Imgproc.COLOR_BGR2Lab);
                byte[] lab = bytes(labMat);
                int w = context.cols();
                int h = context.rows();
                Exterior exterior = exterior(lab, w, h, b);
                if (exterior == null) {
                    return null;
                }
                double[] center = exterior.center();
                double[] distances = new double[w * h];
                double[] sample = new double[exterior.count()];
                int count = 0;
                int[] sideCounts = new int[4];
                int[] sideConsensus = new int[4];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int i = y * w + x;
                        double d = distance(lab, i, center);
                        distances[i] = d;
                        if (outside(x, y, b) && d < 25) {
                            sample[count++] = d;
                        }
                        int sides = (y < b.y - 3 && x >= b.x && x < b.x + b.width ? 1 : 0)
                                | (y >= b.y + b.height + 3 && x >= b.x && x < b.x + b.width ? 2 : 0)
                                | (x < b.x - 3 && y >= b.y && y < b.y + b.height ? 4 : 0)
                                | (x >= b.x + b.width + 3 && y >= b.y && y < b.y + b.height ? 8 : 0);
                        for (int s = 0; s < 4; s++) {
                            if ((sides & (1 << s)) != 0) {
                                sideCounts[s]++;
                                sideConsensus[s] += d < 25 ? 1 : 0;
                            }
                        }
                    }
                }
                for (int s = 0; s < 4; s++) {
                    if (sideCounts[s] == 0 || sideConsensus[s] < .20 * sideCounts[s]) {
                        return null;
                    }
                }
                if (count == 0) {
                    return null;
                }
                Arrays.sort(sample, 0, count);
                double index = .95 * (count - 1);
                int lower = (int) Math.floor(index);
                int upper = (int) Math.ceil(index);
                double q95 = sample[lower] + (sample[upper] - sample[lower]) * (index - lower);
                return new Table(lab, distances, Math.max(12, Math.min(25, q95 + 2)));
            } finally {
                labMat.release();
            }
        }

        private record Exterior(double[] center, int count) {
        }

        private static Exterior exterior(byte[] lab, int w, int h, Rect b) {
            int[] histogram = new int[4096];
            int outsideCount = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (outside(x, y, b)) {
                        int i = 3 * (y * w + x);
                        histogram[((lab[i] & 255) / 16) * 256 + ((lab[i + 1] & 255) / 16) * 16
                                + (lab[i + 2] & 255) / 16]++;
                        outsideCount++;
                    }
                }
            }
            if (outsideCount < 200) {
                return null;
            }
            int mode = 0;
            for (int i = 1; i < histogram.length; i++) {
                if (histogram[i] > histogram[mode]) {
                    mode = i;
                }
            }
            double[] modal = {(mode >>> 8) * 16 + 8, ((mode >>> 4) & 15) * 16 + 8, (mode & 15) * 16 + 8};
            int[] channels = new int[3 * 256];
            int inliers = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (outside(x, y, b) && distance(lab, i, modal) < 25) {
                        inliers++;
                        for (int c = 0; c < 3; c++) {
                            channels[c * 256 + (lab[3 * i + c] & 255)]++;
                        }
                    }
                }
            }
            if (inliers < .35 * outsideCount) {
                return null;
            }
            return new Exterior(medianChannels(channels, inliers), outsideCount);
        }
    }
}
