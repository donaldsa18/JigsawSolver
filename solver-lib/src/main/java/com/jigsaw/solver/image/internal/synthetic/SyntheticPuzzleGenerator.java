package com.jigsaw.solver.image.internal.synthetic;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.OpenCvRuntime;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;
import com.jigsaw.solver.image.SyntheticPuzzle.Dataset;
import com.jigsaw.solver.image.SyntheticPuzzle.Options;
import com.jigsaw.solver.image.SyntheticPuzzle.Pixel;
import com.jigsaw.solver.image.SyntheticPuzzle.Placement;
import com.jigsaw.solver.image.SyntheticPuzzle.Result;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.run.RunPublication;
import com.jigsaw.solver.image.internal.solve.AcceptanceThresholds;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.slot.BoardSlotMatcher;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/** Reproducible, oracle-contour benchmarks for piece-to-slot matching. */
public final class SyntheticPuzzleGenerator {
    private static final int TILE = 64;
    private static final int PIECE_CANVAS = 160;
    private static final int GAP = 12;
    private static final int SOLVE_REGION_PADDING = 2;
    private static final byte FRONTIER = 1;
    private static final byte PLACED = 2;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private SyntheticPuzzleGenerator() {
    }

    /** Creates a puzzle or publishes another run in an existing synthetic puzzle directory. */
    public static Dataset generate(Path output, Options options) throws IOException {
        return generate(output, options, null);
    }

    public static Dataset generate(Path output, Options options, ArtworkSource source) throws IOException {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(options, "options");
        if (source != null && options.image() == null) {
            throw new IllegalArgumentException("Artwork provenance requires a source image.");
        }
        OpenCvImages.loadRuntime();
        Path target = output.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException("Synthetic puzzle output parent directory does not exist: " + parent);
        }
        if (Files.exists(target)) {
            validateExistingOutput(target);
            try (RunPublication run = new RunPublication(target, "annotation")) {
                return generateInto(run.temporaryDirectory(), options, source, run);
            }
        }
        Path temporary = Files.createTempDirectory(parent, ".synthetic-puzzle-");
        try {
            Dataset dataset;
            try (RunPublication run = new RunPublication(temporary, "annotation")) {
                dataset = generateInto(run.temporaryDirectory(), options, source, run);
            }
            Files.move(temporary, target);
            return dataset;
        } finally {
            if (Files.exists(temporary)) {
                try (var paths = Files.walk(temporary)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }

    private static void validateExistingOutput(Path target) throws IOException {
        Path annotationsPath = target.resolve("annotations.json");
        if (!Files.isDirectory(target) || !Files.isRegularFile(annotationsPath)) {
            throw new IOException("Existing output is not a generated puzzle directory: " + target);
        }
        var annotations = JSON.readTree(annotationsPath.toFile());
        if (annotations == null || !"synthetic".equals(annotations.path("photo").asText())
                || annotations.path("formatVersion").asInt() != 1
                || !annotations.path("artifactDirectory").isTextual()) {
            throw new IOException("Existing output is not a generated puzzle directory: " + target);
        }
        Path datasetDirectory = resolveDatasetDirectory(target, annotations.path("artifactDirectory").asText());
        if (!Files.isRegularFile(datasetDirectory.resolve("ground-truth.json"))) {
            throw new IOException("Existing generated puzzle has no ground truth: " + target);
        }
    }

    private static Dataset generateInto(
            Path output, Options options, ArtworkSource source, RunPublication run) throws IOException {
        int width = options.columns() * TILE;
        int height = options.rows() * TILE;
        Mat reference = createReference(options.image(), width, height);
        Random random = new Random(options.seed());
        CutStyle cutStyle = options.cutStyle().resolve(options.seed());
        Mat labels = null;
        Mat board = null;
        try {
            labels = SyntheticPieceCuts.labels(options.rows(), options.columns(), cutStyle, random);
            board = reference.clone();
            int total = options.rows() * options.columns();
            int placedCount;
            if (options.completionPercentage() == null) {
                int missingParity = random.nextInt(2);
                int missingCount = total / 2 + (missingParity == 0 ? total % 2 : 0);
                placedCount = total - missingCount;
            } else {
                placedCount = (int) Math.round(total * options.completionPercentage() / 100.0);
            }
            List<Integer> missing = selectMissingPieces(options.rows(), options.columns(), placedCount, random);
            List<Integer> pieceIds = new ArrayList<>(missing);
            Collections.shuffle(pieceIds, random);
            List<Integer> positions = new ArrayList<>();
            for (int index = 0; index < missing.size(); index++) {
                positions.add(index);
            }
            Collections.shuffle(positions, random);
            int pieceColumns = missing.size() <= 36 ? 2 : (int) Math.ceil(Math.sqrt(missing.size()));
            long pieceRows = ((long) missing.size() + pieceColumns - 1) / pieceColumns;
            long requiredWidth = (long) width + 2L * GAP + (long) pieceColumns * (PIECE_CANVAS + GAP) - GAP;
            long requiredHeight = Math.max((long) height + 2L * GAP,
                    2L * GAP + pieceRows * (PIECE_CANVAS + GAP));
            if (requiredWidth > Integer.MAX_VALUE || requiredHeight > Integer.MAX_VALUE) {
                throw new IOException("Synthetic puzzle workspace dimensions exceed the supported integer range.");
            }
            int workspaceWidth = (int) requiredWidth;
            int workspaceHeight = (int) requiredHeight;
            Mat workspace = new Mat(workspaceHeight, workspaceWidth, CvType.CV_8UC3, new Scalar(65, 65, 65));
            List<Placement> placements = new ArrayList<>();
            try {
                for (int index = 0; index < missing.size(); index++) {
                    int id = missing.get(index);
                    int pieceId = pieceIds.get(index);
                    int angle = random.nextInt(360);
                    int position = positions.get(index);
                    int x = width + 2 * GAP + (position % pieceColumns) * (PIECE_CANVAS + GAP);
                    int y = GAP + (position / pieceColumns) * (PIECE_CANVAS + GAP);
                    Mat mask = new Mat();
                    Mat piece = null;
                    Mat hierarchy = new Mat();
                    List<MatOfPoint> contours = new ArrayList<>();
                    try {
                        Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                        if (contours.size() != 1) {
                            throw new IOException("Generated piece has an invalid silhouette: " + id);
                        }
                        MatOfPoint contour = contours.get(0);
                        Rect bounds = Imgproc.boundingRect(contour);
                        piece = makePiece(reference, mask, bounds, angle);
                        String name = String.format("piece-%04d", pieceId);
                        OpenCvImages.writeImage(output.resolve("pieces").resolve(name + ".png"), piece);
                        drawPiece(workspace, piece, x, y);
                        board.setTo(new Scalar(65, 65, 65), mask);
                        placements.add(new Placement(String.format("slot-%04d", index + 1), name, angle, x, y,
                                java.util.Arrays.stream(contour.toArray())
                                        .map(point -> new Pixel((int) point.x, (int) point.y)).toList()));
                    } finally {
                        mask.release();
                        hierarchy.release();
                        contours.forEach(MatOfPoint::release);
                        if (piece != null) {
                            piece.release();
                        }
                    }
                }
                Set<Integer> missingIds = new HashSet<>(missing);
                for (int index = 0; index < options.rows() * options.columns(); index++) {
                    int id = index + 1;
                    if (!missingIds.contains(id)) {
                        Mat mask = new Mat();
                        Mat hierarchy = new Mat();
                        List<MatOfPoint> contours = new ArrayList<>();
                        try {
                            Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                            Imgproc.findContours(mask, contours, hierarchy,
                                    Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                            Imgproc.drawContours(board, contours, -1, new Scalar(170, 170, 170), 1);
                        } finally {
                            mask.release();
                            hierarchy.release();
                            contours.forEach(MatOfPoint::release);
                        }
                    }
                }
                Mat boardRegion = workspace.submat(new Rect(GAP, GAP, width, height));
                try {
                    board.copyTo(boardRegion);
                } finally {
                    boardRegion.release();
                }
                Dataset dataset = new Dataset(1, options.seed(), options.rows(), options.columns(),
                        options.image() == null ? "white" : "image", placements, options.completionPercentage(),
                        cutStyle);
                OpenCvImages.writeImage(output.resolve("reference.png"), reference);
                OpenCvImages.writeImage(output.resolve("board.png"), board);
                OpenCvImages.writeImage(output.resolve("workspace.png"), workspace);
                JSON.writeValue(output.resolve("ground-truth.json").toFile(), dataset);
                if (options.scene()) {
                    SyntheticScene.write(output, reference, labels, missingIds, placements,
                            workspace.cols(), workspace.rows(), options.seed());
                }
                if (source != null) {
                    Files.copy(options.image(), output.resolve("source-artwork.jpg"));
                    JSON.writeValue(output.resolve("artwork-source.json").toFile(), source);
                }
                SolveAnnotations annotations = writeSolveInputs(output, run.relativeDirectory(), board, reference,
                        workspace, labels, missingIds, placements, options.rows(), options.columns(),
                        options.image() != null, cutStyle);
                var report = run.withHistory("annotations.json", annotations, JSON);
                run.publish("annotations.json", report, JSON);
                return dataset;
            } finally {
                workspace.release();
            }
        } finally {
            reference.release();
            if (labels != null) {
                labels.release();
            }
            if (board != null) {
                board.release();
            }
        }
    }

    private static List<Integer> selectMissingPieces(int rows, int columns, int placedCount, Random random) {
        byte[] state = new byte[rows * columns];
        List<Integer> border = new ArrayList<>();
        for (int column = 0; column < columns; column++) {
            border.add(column);
        }
        for (int row = 1; row < rows; row++) {
            border.add(row * columns + columns - 1);
        }
        for (int column = columns - 2; column >= 0; column--) {
            border.add((rows - 1) * columns + column);
        }
        for (int row = rows - 2; row > 0; row--) {
            border.add(row * columns);
        }

        int placedBorder = Math.min(placedCount, border.size());
        if (placedBorder > 0) {
            int start = random.nextInt(border.size());
            int direction = random.nextBoolean() ? 1 : -1;
            for (int index = 0; index < placedBorder; index++) {
                state[border.get(Math.floorMod(start + direction * index, border.size()))] = PLACED;
            }
        }
        List<Integer> frontier = new ArrayList<>();
        if (placedCount > placedBorder) {
            for (int index : border) {
                addNeighbors(index, rows, columns, state, frontier);
            }
        }
        for (int count = placedBorder; count < placedCount; count++) {
            int selection = random.nextInt(frontier.size());
            int index = frontier.get(selection);
            frontier.set(selection, frontier.get(frontier.size() - 1));
            frontier.remove(frontier.size() - 1);
            state[index] = PLACED;
            addNeighbors(index, rows, columns, state, frontier);
        }
        List<Integer> missing = new ArrayList<>();
        for (int index = 0; index < state.length; index++) {
            if (state[index] != PLACED) {
                missing.add(index + 1);
            }
        }
        return missing;
    }

    private static void addNeighbors(int index, int rows, int columns, byte[] state, List<Integer> frontier) {
        int row = index / columns;
        int column = index % columns;
        if (row > 0) {
            addFrontier(index - columns, state, frontier);
        }
        if (row + 1 < rows) {
            addFrontier(index + columns, state, frontier);
        }
        if (column > 0) {
            addFrontier(index - 1, state, frontier);
        }
        if (column + 1 < columns) {
            addFrontier(index + 1, state, frontier);
        }
    }

    private static void addFrontier(int index, byte[] state, List<Integer> frontier) {
        if (state[index] == 0) {
            state[index] = FRONTIER;
            frontier.add(index);
        }
    }

    private static SolveAnnotations writeSolveInputs(
            Path artifacts, String artifactDirectory, Mat board, Mat reference, Mat workspace, Mat labels, Set<Integer> missing,
            List<Placement> placements, int rows, int columns, boolean artworkAvailable, CutStyle cutStyle) throws IOException {
        Path artifactPieces = artifacts.resolve("pieces");
        Files.createDirectories(artifactPieces);

        int looseRegionRight = solveRegionMaxCoordinate(workspace.cols(), board.cols());
        int looseRegionBottom = solveRegionMaxCoordinate(workspace.rows(), board.rows());
        int imageWidth = looseRegionRight + 1;
        int imageHeight = looseRegionBottom + 1;
        List<Pixel> boardCorners = List.of(
                new Pixel(GAP, GAP),
                new Pixel(GAP + board.cols(), GAP),
                new Pixel(GAP + board.cols(), GAP + board.rows()),
                new Pixel(GAP, GAP + board.rows()));
        List<Pixel> loosePieceRegion = List.of(
                new Pixel(SOLVE_REGION_PADDING, SOLVE_REGION_PADDING),
                new Pixel(looseRegionRight, SOLVE_REGION_PADDING),
                new Pixel(looseRegionRight, looseRegionBottom),
                new Pixel(SOLVE_REGION_PADDING, looseRegionBottom));
        double workspaceScale = Math.min(1.0,
                (double) PerspectiveCropper.MAXIMUM_RECTIFIED_DIMENSION / Math.max(workspace.cols(), workspace.rows()));
        int solveWidth = (int) Math.ceil(workspace.cols() * workspaceScale);
        int solveHeight = (int) Math.ceil(workspace.rows() * workspaceScale);
        PerspectiveCropper.WorkspaceMapping mapping = PerspectiveCropper.boardToWorkspace(
                points(boardCorners), points(loosePieceRegion), board.cols(), board.rows(), solveWidth, solveHeight);
        workspaceScale = mapping.scale();

        Path boardPath = artifacts.resolve("board-region.jpg");
        Path alignedReferencePath = artifacts.resolve("reference-image-board-corrected.jpg");
        OpenCvImages.writeImage(boardPath, board);
        if (workspaceScale == 1) {
            OpenCvImages.writeImage(artifacts.resolve("loose-pieces-rectified.jpg"), workspace);
        } else {
            Mat resized = new Mat();
            try {
                Imgproc.resize(workspace, resized, new Size(solveWidth, solveHeight), 0, 0, Imgproc.INTER_AREA);
                OpenCvImages.writeImage(artifacts.resolve("loose-pieces-rectified.jpg"), resized);
            } finally {
                resized.release();
            }
        }
        OpenCvImages.writeImage(artifacts.resolve("reference-image.jpg"), reference);
        OpenCvImages.writeImage(alignedReferencePath, reference);

        Mat foreground = Mat.zeros(board.rows(), board.cols(), CvType.CV_8UC1);
        Mat pieceMask = new Mat();
        Mat outline = new Mat();
        List<SolveTrace> gaps = new ArrayList<>();
        List<SolveCandidate> candidates = new ArrayList<>();
        try {
            int totalPieces = rows * columns;
            for (int index = 0; index < totalPieces; index++) {
                int id = index + 1;
                if (!missing.contains(id)) {
                    Core.compare(labels, new Scalar(id), pieceMask, Core.CMP_EQ);
                    Core.bitwise_or(foreground, pieceMask, foreground);
                }
            }
            Imgproc.cvtColor(board, outline, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(foreground, outline, 3);
            OpenCvImages.writeImage(artifacts.resolve("board-region-background-removed.png"), outline);
            OpenCvImages.writeImage(artifacts.resolve("board-gap-outline.png"), outline);

            for (int index = 0; index < placements.size(); index++) {
                Placement placement = placements.get(index);
                MatOfPoint contour = contour(placement.slotContour());
                try {
                    Rect bounds = Imgproc.boundingRect(contour);
                    gaps.add(new SolveTrace("gap-" + String.format("%04d", index + 1),
                            new SolveBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                            placement.slotContour(), 1));
                } finally {
                    contour.release();
                }

                Path sourcePiece = artifactPieces.resolve(placement.pieceId() + ".png");
                candidates.add(readSolveCandidate(sourcePiece, placement, workspaceScale));
            }
        } finally {
            foreground.release();
            pieceMask.release();
            outline.release();
        }

        SolvePieceSize pieceSize = new SolvePieceSize(TILE, TILE);
        int scaledPieceSize = Math.max(1, (int) Math.round(TILE * workspaceScale));
        SolvePieceSize workspacePieceSize = new SolvePieceSize(scaledPieceSize, scaledPieceSize);
        return new SolveAnnotations(
                "synthetic", imageWidth, imageHeight, boardCorners, loosePieceRegion, null, null,
                workspacePieceSize, candidates, 1, artifactDirectory,
                new SolveBoardTrace(board.cols(), board.rows(), pieceSize,
                        "Generated synthetic board with known slots.", new SolveProgress(
                                columns, rows, rows * columns, rows * columns - placements.size()),
                        List.of(), gaps),
                new SolveAlignment(RunCache.fileFingerprint(boardPath),
                        RunCache.fileFingerprint(alignedReferencePath)),
                artworkAvailable, true, cutStyle);
    }

    private static int solveRegionMaxCoordinate(int workspaceExtent, int boardExtent) {
        double scale = (double) (boardExtent - 1) / boardExtent;
        // Match the solve pipeline's padded perspective crop and integer boundary projection.
        int left = (int) Math.floor((SOLVE_REGION_PADDING - GAP) * scale) - SOLVE_REGION_PADDING;
        int projectedRight = workspaceExtent + left - SOLVE_REGION_PADDING;
        return GAP + (int) Math.floor(projectedRight / scale);
    }

    private static SolveCandidate readSolveCandidate(
            Path sourcePiece, Placement placement, double workspaceScale) throws IOException {
        Mat image = Imgcodecs.imread(sourcePiece.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat alpha = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            if (image.empty() || image.type() != CvType.CV_8UC4) {
                throw new IOException("Could not read generated transparent piece: " + sourcePiece);
            }
            Core.extractChannel(image, alpha, 3);
            Imgproc.findContours(alpha, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            MatOfPoint largest = contours.stream().max(Comparator.comparingDouble(Imgproc::contourArea))
                    .orElseThrow(() -> new IOException("Generated piece has no silhouette: " + sourcePiece));
            Rect content = Imgproc.boundingRect(largest);
            Point[] points = largest.toArray();
            List<Pixel> polygon = new ArrayList<>(points.length);
            for (Point point : points) {
                polygon.add(new Pixel((int) point.x + placement.workspaceX(),
                        (int) point.y + placement.workspaceY()));
            }
            SolveBounds bounds = new SolveBounds(
                    placement.workspaceX() + content.x, placement.workspaceY() + content.y,
                    content.width, content.height);
            List<Pixel> rectifiedPolygon = polygon.stream()
                    .map(point -> new Pixel((int) Math.round(point.x() * workspaceScale),
                            (int) Math.round(point.y() * workspaceScale)))
                    .toList();
            MatOfPoint rectifiedContour = contour(rectifiedPolygon);
            Rect rectifiedBounds;
            try {
                rectifiedBounds = Imgproc.boundingRect(rectifiedContour);
            } finally {
                rectifiedContour.release();
            }
            return new SolveCandidate(placement.pieceId(), bounds, polygon,
                    new SolveBounds(rectifiedBounds.x, rectifiedBounds.y,
                            rectifiedBounds.width, rectifiedBounds.height), rectifiedPolygon,
                    1, points.length, "pieces/" + placement.pieceId() + ".png", 0);
        } finally {
            image.release();
            alpha.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static MatOfPoint contour(List<Pixel> pixels) {
        return new MatOfPoint(points(pixels));
    }

    private static Point[] points(List<Pixel> pixels) {
        return pixels.stream().map(point -> new Point(point.x(), point.y())).toArray(Point[]::new);
    }

    private static Mat createReference(Path image, int width, int height) throws IOException {
        if (image == null) {
            return new Mat(height, width, CvType.CV_8UC3, new Scalar(255, 255, 255));
        }
        Mat source = OpenCvImages.readColor(image);
        Mat result = new Mat();
        try {
            double aspect = (double) width / height;
            int cropWidth = source.cols();
            int cropHeight = source.rows();
            if ((double) cropWidth / cropHeight > aspect) {
                cropWidth = (int) Math.floor(cropHeight * aspect);
            } else {
                cropHeight = (int) Math.floor(cropWidth / aspect);
            }
            if (cropWidth < width || cropHeight < height) {
                throw new IOException("Source image must be large enough for a " + width + "x" + height
                        + " center crop: " + image);
            }
            Mat crop = source.submat(new Rect((source.cols() - cropWidth) / 2,
                    (source.rows() - cropHeight) / 2, cropWidth, cropHeight));
            try {
                Imgproc.resize(crop, result, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
            } finally {
                crop.release();
            }
            return result;
        } catch (IOException | RuntimeException | Error exception) {
            result.release();
            throw exception;
        } finally {
            source.release();
        }
    }

    private static Mat makePiece(Mat reference, Mat mask, Rect bounds, int angle) {
        Mat canvas = Mat.zeros(PIECE_CANVAS, PIECE_CANVAS, CvType.CV_8UC4);
        Mat rotated = new Mat();
        Mat transform = Imgproc.getRotationMatrix2D(
                new Point(PIECE_CANVAS / 2.0, PIECE_CANVAS / 2.0), angle, 1);
        Mat crop = reference.submat(bounds);
        Mat cropMask = mask.submat(bounds);
        Mat color = new Mat();
        Mat destination = canvas.submat(new Rect((PIECE_CANVAS - bounds.width) / 2,
                (PIECE_CANVAS - bounds.height) / 2, bounds.width, bounds.height));
        try {
            Imgproc.cvtColor(crop, color, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(cropMask, color, 3);
            color.copyTo(destination);
            Imgproc.warpAffine(canvas, rotated, transform, new Size(PIECE_CANVAS, PIECE_CANVAS),
                    Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, Scalar.all(0));
            return rotated;
        } catch (RuntimeException | Error exception) {
            rotated.release();
            throw exception;
        } finally {
            canvas.release();
            transform.release();
            crop.release();
            cropMask.release();
            color.release();
            destination.release();
        }
    }

    private static void drawPiece(Mat workspace, Mat piece, int x, int y) {
        Mat destination = workspace.submat(new Rect(x, y, PIECE_CANVAS, PIECE_CANVAS));
        Mat color = new Mat();
        Mat alpha = new Mat();
        try {
            Imgproc.cvtColor(piece, color, Imgproc.COLOR_BGRA2BGR);
            Core.extractChannel(piece, alpha, 3);
            color.copyTo(destination, alpha);
        } finally {
            destination.release();
            color.release();
            alpha.release();
        }
    }

    /**
     * Evaluates known slot outlines and transparent cutouts, not image detection or full assembly.
     * The caller must initialize OpenCV or supply an OpenCvRuntime.
     */
    public static Result evaluate(Path directory, JigsawImageService.SolveAlgorithm algorithm) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(algorithm, "algorithm");
        if (algorithm.isAssembly()) {
            throw new IOException(algorithm.cliName() + " assembles puzzles and cannot use the oracle slot benchmark.");
        }
        if (Files.exists(directory.resolve("annotations.json"))) {
            var annotations = JSON.readTree(directory.resolve("annotations.json").toFile());
            if (annotations == null || !annotations.path("artifactDirectory").isTextual()) {
                throw new IOException("Synthetic puzzle annotations have no artifact directory: " + directory);
            }
            directory = resolveDatasetDirectory(directory, annotations.path("artifactDirectory").asText());
        }
        Dataset dataset = JSON.readValue(directory.resolve("ground-truth.json").toFile(), Dataset.class);
        validateDataset(dataset);
        if (dataset.placements().isEmpty()) {
            throw new IOException("Cannot evaluate a synthetic puzzle with no loose pieces.");
        }
        OpenCvImages.loadRuntime();
        Mat board = OpenCvImages.readColor(directory.resolve("board.png"));
        Mat reference = null;
        Mat workspace = null;
        List<PieceCandidate> candidates = new ArrayList<>();
        Map<String, Mat> canonical = new HashMap<>();
        List<BoardPieceTracer.BoundaryTrace> slots = new ArrayList<>();
        try {
            reference = OpenCvImages.readColor(directory.resolve("reference.png"));
            workspace = OpenCvImages.readColor(directory.resolve("workspace.png"));
            if (board.cols() != dataset.columns() * TILE || board.rows() != dataset.rows() * TILE
                    || reference.cols() != board.cols() || reference.rows() != board.rows()) {
                throw new IOException("Synthetic puzzle board or reference dimensions do not match ground truth.");
            }
            for (Placement placement : dataset.placements()) {
                Point[] points = placement.slotContour().stream()
                        .map(pixel -> new Point(pixel.x(), pixel.y())).toArray(Point[]::new);
                MatOfPoint slotContour = new MatOfPoint(points);
                try {
                    if (Imgproc.contourArea(slotContour) <= 0) {
                        throw new IOException("Empty synthetic slot: " + placement.slotId());
                    }
                    slots.add(new BoardPieceTracer.BoundaryTrace(points, Imgproc.boundingRect(slotContour), 1));
                } finally {
                    slotContour.release();
                }
                if ((long) placement.workspaceX() + PIECE_CANVAS > workspace.cols()
                        || (long) placement.workspaceY() + PIECE_CANVAS > workspace.rows()) {
                    throw new IOException("Piece lies outside the synthetic workspace: " + placement.pieceId());
                }
                Path piecePath = directory.resolve("pieces").resolve(placement.pieceId() + ".png");
                Mat piece = Imgcodecs.imread(piecePath.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
                if (piece.empty() || piece.type() != CvType.CV_8UC4
                        || piece.cols() != PIECE_CANVAS || piece.rows() != PIECE_CANVAS) {
                    piece.release();
                    throw new IOException("Expected a transparent synthetic piece image: " + piecePath);
                }
                canonical.put(placement.pieceId(), piece);
                Mat alpha = new Mat();
                Mat hierarchy = new Mat();
                List<MatOfPoint> contours = new ArrayList<>();
                try {
                    Core.extractChannel(piece, alpha, 3);
                    Imgproc.findContours(alpha, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                    MatOfPoint largest = contours.stream().max(Comparator.comparingDouble(Imgproc::contourArea))
                            .orElseThrow(() -> new IOException("Piece image has no silhouette: " + piecePath));
                    if (Imgproc.contourArea(largest) <= 0) {
                        throw new IOException("Piece image has an empty silhouette: " + piecePath);
                    }
                    Point[] shifted = largest.toArray();
                    for (Point point : shifted) {
                        point.x += placement.workspaceX();
                        point.y += placement.workspaceY();
                    }
                    Rect bounds = new Rect(placement.workspaceX(), placement.workspaceY(), PIECE_CANVAS, PIECE_CANVAS);
                    candidates.add(new PieceCandidate(new PuzzlePiece(placement.pieceId(),
                            new NormalizedBounds((double) bounds.x / workspace.cols(),
                                    (double) bounds.y / workspace.rows(),
                                    (double) bounds.width / workspace.cols(),
                                    (double) bounds.height / workspace.rows()),
                            shifted.length, 1), new MatOfPoint(shifted), bounds));
                } finally {
                    alpha.release();
                    hierarchy.release();
                    contours.forEach(MatOfPoint::release);
                }
            }
            long start = System.nanoTime();
            BoardSlotMatcher.Result matched = new BoardSlotMatcher(algorithm).match(
                    board, workspace, reference, slots, candidates, canonical, false,
                    AcceptanceThresholds.PROVISIONAL_DEFAULTS, true, dataset.mode().equals("white"));
            long elapsed = System.nanoTime() - start;
            int top1 = 0;
            int top3 = 0;
            int assigned = 0;
            int correctAssigned = 0;
            double rotationError = 0;
            Set<String> found = new HashSet<>();
            for (BoardSlotMatch match : matched.matches()) {
                int index = Integer.parseInt(match.slotId().substring("slot-".length())) - 1;
                Placement expected = dataset.placements().get(index);
                if (match.pieceId().equals(expected.pieceId())) {
                    found.add(match.slotId());
                    if (match.rank() == 1) {
                        top1++;
                        double difference = Math.abs(match.rotationDegrees()
                                - ((360 - expected.rotationDegrees()) % 360));
                        rotationError += Math.min(difference, 360 - difference);
                    }
                    if (match.rank() <= 3) {
                        top3++;
                    }
                    if (match.globallyAssigned()) {
                        correctAssigned++;
                    }
                }
                if (match.globallyAssigned()) {
                    assigned++;
                }
            }
            if (found.size() != dataset.placements().size()) {
                throw new IOException("Matcher omitted a synthetic ground-truth piece from its rankings.");
            }
            return new Result(algorithm, slots.size(), top1, top3, correctAssigned, assigned,
                    top1 == 0 ? null : rotationError / top1, matched.colorAvailable(), elapsed);
        } finally {
            board.release();
            if (reference != null) {
                reference.release();
            }
            if (workspace != null) {
                workspace.release();
            }
            candidates.forEach(PieceCandidate::close);
            canonical.values().forEach(Mat::release);
        }
    }

    private static Path resolveDatasetDirectory(Path root, String relative) throws IOException {
        Path artifacts = RunPublication.resolveArtifactDirectory(root, relative);
        if (artifacts.equals(root.toAbsolutePath().normalize().resolve("runs").resolve("synthetic"))
                && !Files.isRegularFile(artifacts.resolve("ground-truth.json"))
                && Files.isRegularFile(root.resolve("ground-truth.json"))) {
            return root;
        }
        return artifacts;
    }

    public static SyntheticPuzzle.Generated readGenerated(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Path annotationsPath = directory.resolve("annotations.json");
        String fingerprint = RunCache.fileFingerprint(annotationsPath);
        var annotations = JSON.readTree(annotationsPath.toFile());
        if (annotations == null || annotations.path("formatVersion").asInt() != 1
                || !"synthetic".equals(annotations.path("photo").asText())
                || !annotations.path("artifactDirectory").isTextual()) {
            throw new IOException("Expected generated puzzle annotations: " + annotationsPath);
        }
        String artifacts = annotations.path("artifactDirectory").asText();
        Path datasetPath = resolveDatasetDirectory(directory, artifacts).resolve("ground-truth.json");
        String datasetFingerprint = RunCache.fileFingerprint(datasetPath);
        Dataset dataset = JSON.readValue(datasetPath.toFile(), Dataset.class);
        validateDataset(dataset);
        var trace = annotations.path("boardTrace");
        var progress = trace.path("progress");
        int width = trace.path("boardWidth").asInt();
        int height = trace.path("boardHeight").asInt();
        String cutStyle = annotations.path("cutStyle").asText("rounded");
        if (!cutStyle.equals(dataset.cutStyle().cliName())
                || width != dataset.columns() * TILE || height != dataset.rows() * TILE
                || progress.path("rows").asInt() != dataset.rows()
                || progress.path("columns").asInt() != dataset.columns()
                || progress.path("totalPieces").asInt() != dataset.rows() * dataset.columns()
                || progress.path("placedPieces").asInt(-1)
                        != dataset.rows() * dataset.columns() - dataset.placements().size()
                || annotations.path("artworkAvailable").isBoolean()
                        && annotations.path("artworkAvailable").asBoolean() != "image".equals(dataset.mode())
                || !trace.path("gaps").isArray() || trace.path("gaps").size() != dataset.placements().size()
                || !annotations.path("pieceCandidates").isArray()) {
            throw new IOException("Generated annotations and ground truth disagree: " + annotationsPath);
        }
        for (int index = 0; index < dataset.placements().size(); index++) {
            var polygon = trace.path("gaps").get(index).path("polygon");
            var contour = dataset.placements().get(index).slotContour();
            if (!polygon.isArray() || polygon.size() != contour.size()) {
                throw new IOException("Generated gap contours disagree with ground truth: " + annotationsPath);
            }
            for (int point = 0; point < contour.size(); point++) {
                var saved = polygon.get(point);
                var truth = contour.get(point);
                if (!saved.path("x").isIntegralNumber() || !saved.path("y").isIntegralNumber()
                        || saved.path("x").asLong() != truth.x() || saved.path("y").asLong() != truth.y()) {
                    throw new IOException("Generated gap contours disagree with ground truth: " + annotationsPath);
                }
            }
        }
        Set<String> candidateIds = new HashSet<>();
        for (var candidate : annotations.path("pieceCandidates")) {
            if (!candidate.path("id").isTextual() || !candidateIds.add(candidate.path("id").asText())) {
                throw new IOException("Generated annotations contain invalid or duplicate piece IDs.");
            }
        }
        Set<String> truthIds = new HashSet<>();
        dataset.placements().forEach(placement -> truthIds.add(placement.pieceId()));
        if (!candidateIds.equals(truthIds)) {
            throw new IOException("Generated annotations and ground truth have different loose pieces.");
        }
        RunCache.verifyFileUnchanged(annotationsPath, fingerprint);
        RunCache.verifyFileUnchanged(datasetPath, datasetFingerprint);
        return new SyntheticPuzzle.Generated(dataset, artifacts, width, height);
    }

    private static void validateDataset(Dataset dataset) throws IOException {
        if (dataset == null || dataset.formatVersion() != 1
                || dataset.rows() < 2 || dataset.columns() < 2
                || (long) dataset.rows() * dataset.columns() > Integer.MAX_VALUE
                || (long) dataset.rows() * TILE > Integer.MAX_VALUE
                || (long) dataset.columns() * TILE > Integer.MAX_VALUE
                || !("white".equals(dataset.mode()) || "image".equals(dataset.mode()))
                || (dataset.completionPercentage() != null
                        && (dataset.completionPercentage() < 0 || dataset.completionPercentage() > 100
                                || dataset.placements().size() != dataset.rows() * dataset.columns()
                                - (int) Math.round(dataset.rows() * dataset.columns()
                                        * dataset.completionPercentage() / 100.0)))
                || dataset.placements().size() > dataset.rows() * dataset.columns()) {
            throw new IOException("Invalid synthetic puzzle ground truth.");
        }
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < dataset.placements().size(); index++) {
            Placement placement = dataset.placements().get(index);
            if (placement == null || !String.format("slot-%04d", index + 1).equals(placement.slotId())
                    || placement.pieceId() == null || !placement.pieceId().matches("piece-[0-9]{4,}")
                    || !ids.add(placement.pieceId()) || placement.rotationDegrees() < 0
                    || placement.rotationDegrees() >= 360 || placement.workspaceX() < 0 || placement.workspaceY() < 0
                    || placement.slotContour().size() < 3 || placement.slotContour().stream()
                            .anyMatch(pixel -> pixel == null || pixel.x() < 0 || pixel.y() < 0
                                    || pixel.x() >= dataset.columns() * TILE || pixel.y() >= dataset.rows() * TILE)) {
                throw new IOException("Invalid or duplicate synthetic puzzle placement.");
            }
        }
    }

    private record SolveAnnotations(
            String photo,
            int imageWidth,
            int imageHeight,
            List<Pixel> board,
            List<Pixel> loosePieceRegion,
            SolveBounds referenceImage,
            List<Pixel> referenceCorners,
            SolvePieceSize estimatedPieceSize,
            List<SolveCandidate> pieceCandidates,
            int formatVersion,
            String artifactDirectory,
            SolveBoardTrace boardTrace,
            SolveAlignment referenceAlignment,
            boolean artworkAvailable,
            boolean referenceAvailable,
            CutStyle cutStyle) {
    }

    private record SolveCandidate(
            String id,
            SolveBounds bounds,
            List<Pixel> polygon,
            SolveBounds rectifiedBounds,
            List<Pixel> rectifiedPolygon,
            double confidence,
            int contourPointCount,
            String imageFile,
            double canonicalRotationDegrees) {
    }

    private record SolveBounds(int x, int y, int width, int height) {
    }

    private record SolvePieceSize(int width, int height) {
    }

    private record SolveBoardTrace(
            int boardWidth,
            int boardHeight,
            SolvePieceSize estimatedPieceSize,
            String note,
            SolveProgress progress,
            List<SolveTrace> traces,
            List<SolveTrace> gaps) {
    }

    private record SolveProgress(int columns, int rows, int totalPieces, int placedPieces) {
    }

    private record SolveTrace(String id, SolveBounds bounds, List<Pixel> polygon, double confidence) {
    }

    private record SolveAlignment(String boardFingerprint, String referenceFingerprint) {
    }
}
