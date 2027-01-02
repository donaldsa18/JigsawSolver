package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.opencv.ParallelBlur;

/**
 * Traces the seams between placed pieces on a board cropped to the puzzle's outer edges. The piece grid is
 * counted first; each interior grid edge is then either the cheapest path along the seam groove or, where
 * the image is weak, a standard tab shape snapped to the groove.
 */
public final class PlacedPieceOutliner {
    /** Working piece pitch in pixels; the filter sizes below are chosen for it. */
    private static final double WORK_PITCH = 100;
    /** Long side of the image the grid is counted on; resolves puzzles of up to about 2000 pieces. */
    private static final double COUNTING_SIZE = 2000;
    /** Bound counting enlargement while allowing small board crops to retain more candidate pitches. */
    private static final double MAX_COUNTING_UPSCALE = 6;
    /** Bound tracing enlargement without shrinking images that already exceed this size. */
    private static final double MAX_ENLARGED_TRACING_SIZE = 2000;
    private static final double SMALLEST_COUNTING_PITCH = 35;
    private static final int SMALLEST_COUNT = 4;
    private static final double MINIMUM_GRID_EVIDENCE = 0.02;
    /** Minimum prominence over neighboring counts on each axis. */
    private static final double MINIMUM_GRID_PROMINENCE = 0.02;
    private static final int NOMINAL_COUNT_TOLERANCE_DENOMINATOR = 10;
    private static final double NOMINAL_COUNT_PENALTY = 0.3;
    private static final int STRIPS = 12;

    private PlacedPieceOutliner() {
    }

    /**
     * Seams are polylines in board pixels. Columns, rows and placed pieces are zero when no grid was found.
     */
    public record Result(int columns, int rows, int placedPieces, List<Point[]> seams, int uncertainPieces) {
        public Result {
            seams = copySeams(seams);
        }

        public Result(int columns, int rows, int placedPieces, List<Point[]> seams) {
            this(columns, rows, placedPieces, seams, 0);
        }

        @Override
        public List<Point[]> seams() {
            return copySeams(seams);
        }

        private static List<Point[]> copySeams(List<Point[]> seams) {
            return seams.stream()
                    .map(seam -> Arrays.stream(seam)
                            .map(point -> new Point(point.x, point.y))
                            .toArray(Point[]::new))
                    .toList();
        }

        public int totalPieces() {
            return columns * rows;
        }
    }

    private record Grid(int columns, int rows) {
    }

    public static Result outline(Mat board, Mat foregroundMask) {
        return outline(board, foregroundMask, null);
    }

    public static Result outline(Mat board, Mat foregroundMask, Mat occlusionMask) {
        return outline(board, foregroundMask, occlusionMask, null);
    }

    public static Result outline(Mat board, Mat foregroundMask, Mat occlusionMask, Integer knownCount) {
        return outline(board, foregroundMask, occlusionMask, knownCount, null);
    }

    public static Result outline(Mat board, Mat foregroundMask, Mat occlusionMask, Integer knownCount,
            Integer nominalCount) {
        return outline(board, foregroundMask, occlusionMask, knownCount, nominalCount, null);
    }

    public static Result outline(Mat board, Mat foregroundMask, Mat occlusionMask, Integer knownCount,
            Integer nominalCount, JigsawImageService.GridHint correctedGrid) {
        if (knownCount != null && nominalCount != null) {
            throw new IllegalArgumentException("A puzzle count cannot be both exact and nominal.");
        }
        if (correctedGrid != null && correctedGrid.rows() == null) {
            throw new IllegalArgumentException("Corrected grid dimensions must be supplied.");
        }
        if (board.empty() || board.channels() != 3 || foregroundMask.empty() || foregroundMask.channels() != 1
                || board.rows() != foregroundMask.rows() || board.cols() != foregroundMask.cols()) {
            throw new IllegalArgumentException("Seam tracing requires a color board and matching foreground mask.");
        }
        if (occlusionMask != null && (occlusionMask.empty() || occlusionMask.type() != CvType.CV_8UC1
                || occlusionMask.cols() != board.cols() || occlusionMask.rows() != board.rows())) {
            throw new IllegalArgumentException("Seam tracing requires a board-sized 8-bit occlusion mask.");
        }
        Mat knownForeground = foregroundMask.clone();
        try {
            if (occlusionMask != null) {
                knownForeground.setTo(new Scalar(0), occlusionMask);
            }
            Grid grid;
            if (correctedGrid != null) {
                int columns = correctedGrid.columns();
                int rows = correctedGrid.rows();
                int maxDimension = (int) (COUNTING_SIZE / SMALLEST_COUNTING_PITCH);
                if (columns > Math.min(board.cols(), maxDimension) || rows > Math.min(board.rows(), maxDimension)) {
                    throw new IllegalArgumentException("Grid dimensions exceed the supported board tracing size.");
                }
                grid = new Grid(columns, rows);
            } else if (knownCount != null) {
                grid = gridFromCount(board.cols(), board.rows(), knownCount);
            } else if (nominalCount != null) {
                Grid observed = countGrid(board, knownForeground, nominalCount);
                grid = observed != null ? observed : gridFromNominalCount(board.cols(), board.rows(), nominalCount);
            } else {
                grid = countGrid(board, knownForeground);
            }
            if (grid == null) {
                return new Result(0, 0, 0, List.of());
            }
            double pitch = Math.sqrt((double) board.cols() * board.rows() / (grid.columns() * grid.rows()));
            Mat work = new Mat();
            Mat mask = new Mat();
            try {
                double maximumScale = Math.min(2,
                        Math.max(1, MAX_ENLARGED_TRACING_SIZE / Math.max(board.cols(), board.rows())));
                resize(board, knownForeground, Math.min(maximumScale, WORK_PITCH / pitch), work, mask);
                List<Point[]> seams = new Tracer(Grooves.measure(work, mask), grid.columns(), grid.rows()).trace();
                double scaleX = (double) board.cols() / work.cols();
                double scaleY = (double) board.rows() / work.rows();
                for (Point[] seam : seams) {
                    for (int i = 0; i < seam.length; i++) {
                        seam[i] = new Point(seam[i].x * scaleX, seam[i].y * scaleY);
                    }
                }
                var cells = GridOccupancy.classify(foregroundMask, occlusionMask, grid.columns(), grid.rows());
                int placed = (int) cells.stream().filter(cell -> cell.state() == GridOccupancy.State.OCCUPIED).count();
                int uncertain = (int) cells.stream().filter(cell -> cell.state() == GridOccupancy.State.UNCERTAIN)
                        .count();
                return new Result(grid.columns(), grid.rows(), placed, seams, uncertain);
            } finally {
                work.release();
                mask.release();
            }
        } finally {
            knownForeground.release();
        }
    }

    private static boolean nearNominal(int actual, int nominal) {
        return nominal >= 4
                && Math.abs((long) actual - nominal) * NOMINAL_COUNT_TOLERANCE_DENOMINATOR <= nominal;
    }

    private static Grid gridFromNominalCount(int width, int height, int count) {
        if (count < 4) {
            return null;
        }
        Grid best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        int maxDimension = (int) (COUNTING_SIZE / SMALLEST_COUNTING_PITCH);
        for (int columns = 2; columns <= Math.min(width, maxDimension); columns++) {
            for (int rows = 2; rows <= Math.min(height, maxDimension); rows++) {
                int total = columns * rows;
                if (!nearNominal(total, count)) {
                    continue;
                }
                double shape = Math.abs(Math.log((double) width * rows / ((double) height * columns)));
                double difference = Math.abs(Math.log((double) total / count));
                double score = shape + NOMINAL_COUNT_PENALTY * difference;
                if (score < bestScore) {
                    best = new Grid(columns, rows);
                    bestScore = score;
                }
            }
        }
        return best;
    }

    private static Grid gridFromCount(int width, int height, int count) {
        if (count < 4 || (long) width * height < count) {
            return null;
        }
        Grid best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        int maxDimension = (int) (COUNTING_SIZE / SMALLEST_COUNTING_PITCH);
        int maxColumns = Math.min(width, maxDimension);
        int maxRows = Math.min(height, maxDimension);
        for (int factor = 2; factor <= count / factor; factor++) {
            if (count % factor != 0) {
                continue;
            }
            int other = count / factor;
            for (int[] dimensions : new int[][]{{factor, other}, {other, factor}}) {
                int columns = dimensions[0];
                int rows = dimensions[1];
                if (columns > maxColumns || rows > maxRows) {
                    continue;
                }
                double score = Math.abs(Math.log((double) width * rows / ((double) height * columns)));
                if (score < bestScore) {
                    best = new Grid(columns, rows);
                    bestScore = score;
                }
            }
        }
        return best;
    }

    private static void resize(Mat board, Mat foregroundMask, double scale, Mat work, Mat mask) {
        Imgproc.resize(board, work, new Size(
                Math.round(board.cols() * scale), Math.round(board.rows() * scale)), 0, 0,
                scale > 1 ? Imgproc.INTER_LINEAR : Imgproc.INTER_AREA);
        Imgproc.resize(foregroundMask, mask, work.size(), 0, 0, Imgproc.INTER_NEAREST);
    }

    /**
     * The roughly-square-pieced grid whose seam lines stand out most, or null if none do. The board is cropped
     * to the puzzle's edges, so each pitch must divide its length.
     */
    private static Grid countGrid(Mat board, Mat foregroundMask) {
        return countGrid(board, foregroundMask, null);
    }

    private static Grid countGrid(Mat board, Mat foregroundMask, Integer nominalCount) {
        Mat work = new Mat();
        Mat mask = new Mat();
        try {
            double scale = Math.min(MAX_COUNTING_UPSCALE, COUNTING_SIZE / Math.max(board.cols(), board.rows()));
            resize(board, foregroundMask, scale, work, mask);
            Grooves grooves = Grooves.measure(work, mask);
            double[] across = grooves.prominence(true);
            double[] down = grooves.prominence(false);
            Grid best = null;
            double bestScore = 0;
            for (int columns = SMALLEST_COUNT; columns < across.length; columns++) {
                for (int rows = SMALLEST_COUNT; rows < down.length; rows++) {
                    double shape = ((double) work.cols() / columns) / ((double) work.rows() / rows);
                    if ((nominalCount == null || nearNominal(columns * rows, nominalCount))
                            && shape > 0.75 && shape < 1.33
                            && across[columns] > MINIMUM_GRID_PROMINENCE
                            && down[rows] > MINIMUM_GRID_PROMINENCE
                            && across[columns] + down[rows] > bestScore) {
                        bestScore = across[columns] + down[rows];
                        best = new Grid(columns, rows);
                    }
                }
            }
            return best;
        } finally {
            work.release();
            mask.release();
        }
    }

    /**
     * Second derivatives of lightness. A seam is a thin dark groove, so its curvature across is positive.
     */
    private static final class Grooves {
        private final int width;
        private final int height;
        private final boolean[] solid;
        private final float[] dxx;
        private final float[] dyy;
        private final float[] dxy;
        /** Groove strength in any direction, from 0 to 1. */
        private final float[] ridge;

        private Grooves(int width, int height, boolean[] solid, float[] dxx, float[] dyy, float[] dxy) {
            this.width = width;
            this.height = height;
            this.solid = solid;
            this.dxx = dxx;
            this.dyy = dyy;
            this.dxy = dxy;
            this.ridge = new float[width * height];
        }

        static Grooves measure(Mat board, Mat mask) {
            Mat lab = new Mat();
            Mat light = new Mat();
            Mat xx = new Mat();
            Mat yy = new Mat();
            Mat xy = new Mat();
            Mat activity = new Mat();
            Mat other = new Mat();
            Mat interior = new Mat();
            Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(9, 9));
            try {
                Imgproc.cvtColor(board, lab, Imgproc.COLOR_BGR2Lab);
                Core.extractChannel(lab, light, 0);
                light.convertTo(light, CvType.CV_32F);
                Imgproc.GaussianBlur(light, light, new Size(), 1.6);
                Imgproc.Sobel(light, xx, CvType.CV_32F, 2, 0, 3);
                Imgproc.Sobel(light, yy, CvType.CV_32F, 0, 2, 3);
                Imgproc.Sobel(light, xy, CvType.CV_32F, 1, 1, 3);

                // Divide by local activity so faint seams in dark artwork count as much as those in bright sky.
                Core.absdiff(xx, Scalar.all(0), activity);
                Core.absdiff(yy, Scalar.all(0), other);
                Core.add(activity, other, activity);
                ParallelBlur.gaussian(activity, activity, 20);
                Core.add(activity, Scalar.all(4), activity);
                // Gap edges are strong grooves too; ignore them so they cannot attract interior seams.
                Imgproc.erode(mask, interior, kernel);

                int width = board.cols();
                int height = board.rows();
                byte[] placed = new byte[width * height];
                byte[] inside = new byte[width * height];
                mask.get(0, 0, placed);
                interior.get(0, 0, inside);
                boolean[] solid = new boolean[width * height];
                float[] scale = floats(activity);
                Grooves grooves = new Grooves(width, height, solid, floats(xx), floats(yy), floats(xy));
                for (int i = 0; i < solid.length; i++) {
                    solid[i] = placed[i] != 0;
                    float factor = inside[i] == 0 ? 0 : 1 / (1.5f * scale[i]);
                    grooves.dxx[i] *= factor;
                    grooves.dyy[i] *= factor;
                    grooves.dxy[i] *= factor;
                    double mean = (grooves.dxx[i] + grooves.dyy[i]) / 2;
                    double spread = Math.hypot((grooves.dxx[i] - grooves.dyy[i]) / 2, grooves.dxy[i]);
                    grooves.ridge[i] = (float) Math.max(0, Math.min(1, mean + spread));
                }
                return grooves;
            } finally {
                lab.release();
                light.release();
                xx.release();
                yy.release();
                xy.release();
                activity.release();
                other.release();
                interior.release();
                kernel.release();
            }
        }

        private static float[] floats(Mat mat) {
            float[] data = new float[(int) mat.total()];
            mat.get(0, 0, data);
            return data;
        }

        float at(float[] data, int x, int y) {
            return x < 0 || y < 0 || x >= width || y >= height ? 0 : data[y * width + x];
        }

        /**
         * For each number of pieces across (or down) the board, how far the seam evidence rises above that of
         * similar counts, weighted by the number of seam lines. Half or double the true count scores lower.
         */
        double[] prominence(boolean across) {
            int length = across ? width : height;
            double[][] profiles = stripProfiles(across);
            double[] evidence = new double[Math.max(0, (int) (length / SMALLEST_COUNTING_PITCH) + 1)];
            for (int count = SMALLEST_COUNT - 1; count < evidence.length; count++) {
                for (double[] profile : profiles) {
                    evidence[count] += bestPhase(profile, count, (double) length / count) / profiles.length;
                }
            }
            double[] prominence = new double[evidence.length];
            for (int count = SMALLEST_COUNT; count < evidence.length; count++) {
                if (evidence[count] > MINIMUM_GRID_EVIDENCE) {
                    int from = Math.max(SMALLEST_COUNT - 1, (int) (count * 0.75) - 2);
                    int to = Math.min(evidence.length - 1, (int) (count * 1.25) + 2);
                    int own = count;
                    double[] similar = IntStream.rangeClosed(from, to)
                            .filter(other -> other != own)
                            .mapToDouble(other -> evidence[other])
                            .sorted()
                            .toArray();
                    prominence[count] = (evidence[count] - similar[similar.length / 2]) * Math.sqrt(count - 1);
                }
            }
            return prominence;
        }

        private static double bestPhase(double[] profile, int count, double pitch) {
            double strongest = -1;
            for (int shift = -16; shift <= 16; shift += 2) {
                double sum = 0;
                for (int line = 1; line < count; line++) {
                    int at = (int) Math.round(line * pitch) + shift;
                    double peak = -1;
                    for (int i = at - 3; i <= at + 3; i++) {
                        peak = Math.max(peak, profile[Math.max(0, Math.min(profile.length - 1, i))]);
                    }
                    sum += peak;
                }
                strongest = Math.max(strongest, sum / (count - 1));
            }
            return strongest;
        }

        /**
         * Seam strength against position, separately for strips across the other axis, because seams drift
         * slightly from one side of the board to the other.
         */
        private double[][] stripProfiles(boolean across) {
            int length = across ? width : height;
            int breadth = across ? height : width;
            float[] response = across ? dxx : dyy;
            double[][] result = new double[STRIPS][length];
            for (int strip = 0; strip < STRIPS; strip++) {
                int from = strip * breadth / STRIPS;
                int to = (strip + 1) * breadth / STRIPS;
                double[] profile = new double[length];
                for (int i = 0; i < length; i++) {
                    int count = 0;
                    for (int j = from; j < to; j++) {
                        int index = across ? j * width + i : i * width + j;
                        if (solid[index]) {
                            profile[i] += Math.max(0, Math.min(1, response[index]));
                            count++;
                        }
                    }
                    profile[i] /= Math.max(1, Math.max((to - from) / 3, count));
                }
                for (int i = 0; i < length; i++) {
                    int start = Math.max(0, i - 30);
                    int end = Math.min(length, i + 31);
                    double sum = 0;
                    for (int j = start; j < end; j++) {
                        sum += profile[j];
                    }
                    result[strip][i] = profile[i] - sum / (end - start);
                }
            }
            return result;
        }
    }

    private static final class Tracer {
        /** A tabbed edge as four cubic Beziers: (along, out) in edge-length units. */
        private static final double[][] TAB = {
                {0, 0}, {0.20, 0}, {0.42, -0.07}, {0.40, 0.05},
                {0.38, 0.13}, {0.33, 0.24}, {0.50, 0.24},
                {0.67, 0.24}, {0.62, 0.13}, {0.60, 0.05},
                {0.58, -0.07}, {0.80, 0}, {1, 0}};
        private static final int CURVE_STEPS = 24;
        private static final List<double[][]> TEMPLATES = templates();

        private final Grooves grooves;
        private final int columns;
        private final int rows;
        private final double pitch;
        private final Point[][] corners;

        Tracer(Grooves grooves, int columns, int rows) {
            this.grooves = grooves;
            this.columns = columns;
            this.rows = rows;
            this.pitch = Math.min((double) grooves.width / columns, (double) grooves.height / rows);
            this.corners = fitCorners();
        }

        List<Point[]> trace() {
            List<Point[]> edges = new ArrayList<>();
            for (int row = 0; row <= rows; row++) {
                for (int column = 0; column <= columns; column++) {
                    // An edge next to an empty cell is a gap edge, which the gap outline already draws.
                    if (column < columns && row > 0 && row < rows
                            && filled(row - 1, column) && filled(row, column)) {
                        edges.add(new Point[]{corners[row][column], corners[row][column + 1]});
                    }
                    if (row < rows && column > 0 && column < columns
                            && filled(row, column - 1) && filled(row, column)) {
                        edges.add(new Point[]{corners[row][column], corners[row + 1][column]});
                    }
                }
            }
            // Edges only read the grooves and corners, so they can be traced in any order. The collected list
            // keeps grid order, which joinAtBranches depends on.
            List<Point[]> seams = edges.parallelStream()
                    .filter(edge -> placed(edge[0], edge[1]))
                    .map(edge -> traceEdge(edge[0], edge[1]))
                    .collect(Collectors.toCollection(ArrayList::new));
            joinAtBranches(seams);
            seams.replaceAll(Tracer::smooth);
            return seams;
        }

        private boolean filled(int row, int column) {
            Point first = corners[row][column];
            Point opposite = corners[row + 1][column + 1];
            int count = 0;
            for (int j = 1; j < 4; j++) {
                for (int i = 1; i < 4; i++) {
                    int x = (int) (first.x + (opposite.x - first.x) * i / 4);
                    int y = (int) (first.y + (opposite.y - first.y) * j / 4);
                    count += grooves.solid[y * grooves.width + x] ? 1 : 0;
                }
            }
            return count >= 5;
        }

        /**
         * Paths leaving a corner often run together before splitting, which leaves hooks where the corner is off.
         * Moves the junction to the split point.
         */
        private static void joinAtBranches(List<Point[]> seams) {
            Map<Point, List<int[]>> ends = new LinkedHashMap<>();
            for (int i = 0; i < seams.size(); i++) {
                Point[] seam = seams.get(i);
                ends.computeIfAbsent(seam[0], key -> new ArrayList<>()).add(new int[]{i, 0});
                ends.computeIfAbsent(seam[seam.length - 1], key -> new ArrayList<>()).add(new int[]{i, 1});
            }
            for (List<int[]> incident : ends.values()) {
                List<Point[]> paths = new ArrayList<>();
                for (int[] end : incident) {
                    Point[] path = seams.get(end[0]).clone();
                    if (end[1] == 1) {
                        Collections.reverse(Arrays.asList(path));
                    }
                    paths.add(path);
                }
                Point junction = null;
                int longest = 2;
                for (int a = 0; a < paths.size(); a++) {
                    for (int b = a + 1; b < paths.size(); b++) {
                        for (int i = longest + 1; i < Math.min(30, paths.get(a).length / 3); i++) {
                            Point point = paths.get(a)[i];
                            Point[] other = paths.get(b);
                            if (distance(other[nearest(other, point, 45)], point) > 2.5) {
                                break;
                            }
                            longest = i;
                            junction = point;
                        }
                    }
                }
                if (junction == null) {
                    continue;
                }
                for (int k = 0; k < paths.size(); k++) {
                    Point[] path = paths.get(k);
                    int from = nearest(path, junction, Math.min(45, path.length / 2));
                    Point[] cut = Arrays.copyOfRange(path, from, path.length);
                    cut[0] = junction;
                    if (incident.get(k)[1] == 1) {
                        Collections.reverse(Arrays.asList(cut));
                    }
                    seams.set(incident.get(k)[0], cut);
                }
            }
        }

        /** Index of the point closest to the target among the first {@code limit} points. */
        private static int nearest(Point[] path, Point target, int limit) {
            int best = 0;
            for (int i = 1; i < Math.min(limit, path.length); i++) {
                if (distance(path[i], target) < distance(path[best], target)) {
                    best = i;
                }
            }
            return best;
        }

        private static double distance(Point first, Point second) {
            return Math.hypot(first.x - second.x, first.y - second.y);
        }

        /** Removes pixel-step jitter with a Gaussian that narrows toward the ends, which stay fixed. */
        private static Point[] smooth(Point[] path) {
            double sigma = 2.5;
            int radius = (int) Math.ceil(3 * sigma);
            Point[] result = new Point[path.length];
            for (int i = 0; i < path.length; i++) {
                int reach = Math.min(radius, Math.min(i, path.length - 1 - i));
                double x = 0;
                double y = 0;
                double total = 0;
                for (int k = -reach; k <= reach; k++) {
                    double weight = Math.exp(-k * k / (2 * sigma * sigma));
                    x += weight * path[i + k].x;
                    y += weight * path[i + k].y;
                    total += weight;
                }
                result[i] = new Point(x / total, y / total);
            }
            return result;
        }

        private Point[] traceEdge(Point from, Point to) {
            double margin = 0.3 * pitch;
            int left = (int) Math.max(0, Math.min(from.x, to.x) - margin);
            int top = (int) Math.max(0, Math.min(from.y, to.y) - margin);
            int right = (int) Math.min(grooves.width, Math.max(from.x, to.x) + margin + 1);
            int bottom = (int) Math.min(grooves.height, Math.max(from.y, to.y) + margin + 1);
            Rect window = new Rect(left, top, right - left, bottom - top);

            List<Point> free = cheapestPath(from, to, window, null);
            List<Point> shaped = cheapestPath(from, to, window, distanceFrom(fitShape(from, to), window));
            // A tabbed edge is about 1.5 times the corner distance; a much longer free path has wandered.
            boolean useFree = shaped.size() < 2
                    || (free.size() < 1.6 * Math.hypot(to.x - from.x, to.y - from.y)
                            && evidence(free) > evidence(shaped) + 0.05);
            List<Point> path = useFree ? free : shaped;
            return path.toArray(Point[]::new);
        }

        private boolean placed(Point from, Point to) {
            int count = 0;
            for (int i = 1; i < 6; i++) {
                int x = (int) (from.x + (to.x - from.x) * i / 6);
                int y = (int) (from.y + (to.y - from.y) * i / 6);
                count += grooves.solid[y * grooves.width + x] ? 1 : 0;
            }
            return count >= 3;
        }

        private double evidence(List<Point> path) {
            double sum = 0;
            for (Point point : path) {
                sum += grooves.at(grooves.ridge, (int) point.x, (int) point.y);
            }
            return sum / path.size();
        }

        /** Dijkstra between two corners; a distance map, when given, keeps the path near a prior shape. */
        private List<Point> cheapestPath(Point from, Point to, Rect window, float[] distance) {
            int width = window.width;
            double[] cost = new double[width * window.height];
            int[] previous = new int[cost.length];
            Arrays.fill(cost, Double.MAX_VALUE);
            int start = ((int) from.y - window.y) * width + (int) from.x - window.x;
            int goal = ((int) to.y - window.y) * width + (int) to.x - window.x;
            cost[start] = 0;
            Queue<double[]> queue = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
            queue.add(new double[]{0, start});
            while (!queue.isEmpty()) {
                double[] head = queue.poll();
                int node = (int) head[1];
                if (node == goal) {
                    break;
                }
                if (head[0] > cost[node]) {
                    continue;
                }
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int x = node % width + dx;
                        int y = node / width + dy;
                        if (x < 0 || y < 0 || x >= width || y >= window.height || (dx == 0 && dy == 0)) {
                            continue;
                        }
                        int next = y * width + x;
                        double penalty = 0;
                        if (distance != null) {
                            double off = distance[next] / 7;
                            Point point = new Point(x + window.x, y + window.y);
                            if (off > 1 && Math.hypot(point.x - from.x, point.y - from.y) > 12
                                    && Math.hypot(point.x - to.x, point.y - to.y) > 12) {
                                continue;
                            }
                            penalty = 0.35 * off * off;
                        }
                        double ridge = grooves.ridge[(y + window.y) * grooves.width + x + window.x];
                        double total = cost[node] + Math.hypot(dx, dy) * (0.03 + penalty + Math.exp(-6 * ridge));
                        if (total < cost[next]) {
                            cost[next] = total;
                            previous[next] = node;
                            queue.add(new double[]{total, next});
                        }
                    }
                }
            }
            List<Point> path = new ArrayList<>();
            for (int node = goal; node != start && cost[goal] < Double.MAX_VALUE; node = previous[node]) {
                path.add(new Point(node % width + window.x, node / width + window.y));
            }
            path.add(new Point((int) from.x, (int) from.y));
            return path;
        }

        private static float[] distanceFrom(Point[] shape, Rect window) {
            Mat away = new Mat(window.size(), CvType.CV_8UC1, Scalar.all(255));
            try {
                for (int i = 1; i < shape.length; i++) {
                    Imgproc.line(away, new Point(shape[i - 1].x - window.x, shape[i - 1].y - window.y),
                            new Point(shape[i].x - window.x, shape[i].y - window.y), Scalar.all(0), 1);
                }
                Imgproc.distanceTransform(away, away, Imgproc.DIST_L2, 3);
                float[] distance = new float[window.width * window.height];
                away.get(0, 0, distance);
                return distance;
            } finally {
                away.release();
            }
        }

        /** The tab or blank whose curve lies best along a groove running in the curve's direction. */
        private Point[] fitShape(Point from, Point to) {
            double ex = to.x - from.x;
            double ey = to.y - from.y;
            double best = -Double.MAX_VALUE;
            Point[] fitted = null;
            for (double[][] template : TEMPLATES) {
                Point[] points = new Point[template.length];
                for (int i = 0; i < template.length; i++) {
                    double along = template[i][0];
                    double out = template[i][1];
                    points[i] = new Point(from.x + along * ex - out * ey, from.y + along * ey + out * ex);
                }
                double score = 0;
                for (int i = 1; i < points.length - 1; i++) {
                    double tx = points[i + 1].x - points[i - 1].x;
                    double ty = points[i + 1].y - points[i - 1].y;
                    double norm = Math.hypot(tx, ty) + 1e-9;
                    double nx = -ty / norm;
                    double ny = tx / norm;
                    double strongest = -1;
                    for (int shift = -1; shift <= 1; shift++) {
                        int x = (int) Math.round(points[i].x + shift * nx);
                        int y = (int) Math.round(points[i].y + shift * ny);
                        strongest = Math.max(strongest, grooves.at(grooves.dxx, x, y) * nx * nx
                                + 2 * grooves.at(grooves.dxy, x, y) * nx * ny
                                + grooves.at(grooves.dyy, x, y) * ny * ny);
                    }
                    score += Math.min(1, strongest);
                }
                if (score > best) {
                    best = score;
                    fitted = points;
                }
            }
            return fitted;
        }

        private static List<double[][]> templates() {
            List<double[][]> templates = new ArrayList<>();
            for (double side : new double[]{-1, 1}) {
                for (double center : new double[]{0.42, 0.46, 0.50, 0.54, 0.58}) {
                    for (double tall : new double[]{0.20, 0.24, 0.28}) {
                        for (double wide : new double[]{0.85, 1.05, 1.25, 1.45}) {
                            templates.add(curve(center, tall, wide, side));
                        }
                    }
                }
            }
            return List.copyOf(templates);
        }

        private static double[][] curve(double center, double tall, double wide, double side) {
            double[][] control = new double[TAB.length][];
            for (int i = 0; i < TAB.length; i++) {
                double along = TAB[i][0];
                if (i > 1 && i < TAB.length - 2) {
                    along = center + (along - 0.5) * wide;
                } else if (i == 1 || i == TAB.length - 2) {
                    along += center - 0.5;
                }
                control[i] = new double[]{along, side * TAB[i][1] * tall / 0.24};
            }
            double[][] points = new double[4 * CURVE_STEPS + 1][];
            int count = 0;
            for (int segment = 0; segment < 4; segment++) {
                for (int step = 0; step < CURVE_STEPS; step++) {
                    double t = (double) step / CURVE_STEPS;
                    double u = 1 - t;
                    double[] weights = {u * u * u, 3 * u * u * t, 3 * u * t * t, t * t * t};
                    double[] point = new double[2];
                    for (int k = 0; k < 4; k++) {
                        point[0] += weights[k] * control[segment * 3 + k][0];
                        point[1] += weights[k] * control[segment * 3 + k][1];
                    }
                    points[count++] = point;
                }
            }
            points[count] = new double[]{1, 0};
            return points;
        }

        /** Moves each grid corner onto the nearby seam crossing, then smooths the offsets between neighbors. */
        private Point[][] fitCorners() {
            double pitchX = (double) grooves.width / columns;
            double pitchY = (double) grooves.height / rows;
            int reach = (int) (pitch * 0.16);
            int arm = (int) (pitch * 0.18);
            double[][][] offsets = new double[rows + 1][columns + 1][];
            for (int row = 1; row < rows; row++) {
                for (int column = 1; column < columns; column++) {
                    offsets[row][column] = seamCrossing(
                            (int) Math.round(column * pitchX), (int) Math.round(row * pitchY), reach, arm);
                }
            }
            Point[][] result = new Point[rows + 1][columns + 1];
            for (int row = 0; row <= rows; row++) {
                for (int column = 0; column <= columns; column++) {
                    List<Double> xs = new ArrayList<>();
                    List<Double> ys = new ArrayList<>();
                    for (int j = Math.max(0, row - 2); j <= Math.min(rows, row + 2); j++) {
                        for (int i = Math.max(0, column - 2); i <= Math.min(columns, column + 2); i++) {
                            if (offsets[j][i] != null) {
                                xs.add(offsets[j][i][0]);
                                ys.add(offsets[j][i][1]);
                            }
                        }
                    }
                    double dx = median(xs);
                    double dy = median(ys);
                    double[] own = offsets[row][column];
                    if (own != null && Math.hypot(own[0] - dx, own[1] - dy) < reach * 0.6) {
                        dx = own[0];
                        dy = own[1];
                    }
                    double x = column == 0 ? 0 : column == columns ? grooves.width - 1 : column * pitchX + dx;
                    double y = row == 0 ? 0 : row == rows ? grooves.height - 1 : row * pitchY + dy;
                    result[row][column] = new Point(x, y);
                }
            }
            return result;
        }

        private double[] seamCrossing(int cx, int cy, int reach, int arm) {
            double best = 0.12;
            double[] offset = null;
            for (int dy = -reach; dy <= reach; dy++) {
                for (int dx = -reach; dx <= reach; dx++) {
                    double vertical = 0;
                    double horizontal = 0;
                    for (int t = -arm; t <= arm; t++) {
                        vertical += Math.max(0, grooves.at(grooves.dxx, cx + dx, cy + dy + t));
                        horizontal += Math.max(0, grooves.at(grooves.dyy, cx + dx + t, cy + dy));
                    }
                    double score = Math.min(vertical, horizontal) / (2 * arm + 1) - 0.002 * Math.hypot(dx, dy);
                    if (score > best) {
                        best = score;
                        offset = new double[]{dx, dy};
                    }
                }
            }
            return offset;
        }

        private static double median(List<Double> values) {
            if (values.isEmpty()) {
                return 0;
            }
            values.sort(null);
            return values.get(values.size() / 2);
        }
    }
}
