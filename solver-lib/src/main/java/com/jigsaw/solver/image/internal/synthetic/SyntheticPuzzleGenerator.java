package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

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

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.PuzzleReadiness.GridProvenance;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;
import com.jigsaw.solver.image.SyntheticPuzzle.Dataset;
import com.jigsaw.solver.image.SyntheticPuzzle.Options;
import com.jigsaw.solver.image.SyntheticPuzzle.Pixel;
import com.jigsaw.solver.image.SyntheticPuzzle.Placement;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.run.RunPublication;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Reproducible synthetic puzzle generation. */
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
        return generate(output, options, source, options.image());
    }

    public static Dataset generate(Path output, Options options, ArtworkSource source, Path originalArtwork)
            throws IOException {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(options, "options");
        if (source != null && (options.image() == null || originalArtwork == null)) {
            throw new IllegalArgumentException("Artwork provenance requires a source image.");
        }
        if (source != null && !options.image().equals(originalArtwork)) {
            try (var input = Files.newInputStream(options.image())) {
                byte[] signature = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
                if (!java.util.Arrays.equals(signature, input.readNBytes(signature.length))) {
                    throw new IOException("Prepared artwork must be a PNG image: " + options.image());
                }
            }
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
                return generateInto(run.temporaryDirectory(), options, source, originalArtwork, run);
            }
        }
        Path temporary = Files.createTempDirectory(parent, ".synthetic-puzzle-");
        try {
            Dataset dataset;
            try (RunPublication run = new RunPublication(temporary, "annotation")) {
                dataset = generateInto(run.temporaryDirectory(), options, source, originalArtwork, run);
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

    public static int sceneArtworkScale(Options options) {
        int pieces = options.rows() * options.columns();
        double ppc = (double) TILE / SceneDimensions.piecePitch(pieces);
        int tableWidth = SceneTable.candidates(options.seed()).stream()
                .mapToInt(model -> model.pixelWidth(ppc)).min().orElseThrow();
        int photoWidth = SceneDimensions.photoWidth(options.sceneMegapixels());
        return Math.max(1, (int) Math.ceil((double) photoWidth / tableWidth));
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "The seeded generator is deliberately shared with helpers to keep generated output reproducible.")
    private static Dataset generateInto(
            Path output, Options options, ArtworkSource source, Path originalArtwork, RunPublication run)
            throws IOException {
        int width = options.columns() * TILE;
        int height = options.rows() * TILE;
        boolean preparedArtwork = source != null && source.provenance() != null;
        Mat reference = createReference(options.image(), width, height, options.scene() && !preparedArtwork);
        Random random = new Random(options.seed());
        CutStyle cutStyle = options.resolvedCutStyle();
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
                    int x = (int) (width + 2L * GAP
                            + (long) (position % pieceColumns) * (PIECE_CANVAS + GAP));
                    int y = (int) (GAP + (long) (position / pieceColumns) * (PIECE_CANVAS + GAP));
                    Mat mask = new Mat();
                    Mat piece = null;
                    Mat hierarchy = new Mat();
                    List<MatOfPoint> contours = new ArrayList<>();
                    try {
                        Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL,
                                Imgproc.CHAIN_APPROX_SIMPLE);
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
                    SyntheticScene.write(output, reference, labels, missingIds, placements, options.seed(),
                            options.image(), options.sceneMegapixels(), options.sceneArrangement(),
                            options.boardPieces(), options.resolvedReference(), options.resolvedManufacturer(),
                            preparedArtwork);
                }
                if (source != null) {
                    Files.copy(originalArtwork, output.resolve("source-artwork.jpg"));
                    if (!options.image().equals(originalArtwork)) {
                        Files.copy(options.image(), output.resolve("cropped-artwork.png"));
                    }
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
            Path artifacts, String artifactDirectory, Mat board, Mat reference, Mat workspace, Mat labels,
            Set<Integer> missing,
            List<Placement> placements, int rows, int columns, boolean artworkAvailable, CutStyle cutStyle)
            throws IOException {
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

        Mat foreground = placedForeground(labels, missing, rows * columns);
        Mat outline = new Mat();
        List<SolveTrace> gaps = new ArrayList<>();
        List<SolveCandidate> candidates = new ArrayList<>();
        try {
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
                candidates.add(readSolveCandidate(
                        sourcePiece, placement, workspaceScale, solveWidth, solveHeight));
            }
        } finally {
            foreground.release();
            outline.release();
        }

        SolvePieceSize pieceSize = new SolvePieceSize(TILE, TILE);
        int scaledPieceSize = Math.max(1, (int) Math.round(TILE * workspaceScale));
        SolvePieceSize workspacePieceSize = new SolvePieceSize(scaledPieceSize, scaledPieceSize);
        CoordinateTransform photoToWorkspace = CoordinateTransform.affine(
                "photo", "rectified-workspace", imageWidth, imageHeight, solveWidth, solveHeight,
                workspaceScale, 0, 0, 0, workspaceScale, 0);
        CoordinateTransform photoToBoard = PerspectiveCropper.photoToBoard(
                points(boardCorners), imageWidth, imageHeight, board.cols(), board.rows());
        CoordinateTransform boardToWorkspace = CoordinateTransform.affine(
                "rectified-board", "rectified-workspace", board.cols(), board.rows(),
                solveWidth, solveHeight, mapping.scale(), 0, mapping.x(), 0, mapping.scale(), mapping.y());
        return new SolveAnnotations(
                "synthetic", imageWidth, imageHeight, boardCorners, loosePieceRegion, null, null,
                workspacePieceSize, candidates, 1, artifactDirectory,
                new SolveBoardTrace(board.cols(), board.rows(), pieceSize,
                        "Generated synthetic board with known slots.", new SolveProgress(
                                columns, rows, rows * columns, rows * columns - placements.size()),
                        List.of(), gaps, GridProvenance.EXACT),
                new SolveAlignment(RunCache.fileFingerprint(boardPath),
                        RunCache.fileFingerprint(alignedReferencePath)),
                artworkAvailable, true, cutStyle,
                new CoordinateMetadata(photoToWorkspace, photoToBoard, boardToWorkspace, workspaceScale));
    }

    static Mat placedForeground(Mat labels, java.util.Collection<Integer> missing, int totalPieces) {
        boolean[] placed = new boolean[totalPieces + 1];
        java.util.Arrays.fill(placed, true);
        placed[0] = false;
        int remaining = totalPieces;
        for (int id : missing) {
            if (id > 0 && id <= totalPieces && placed[id]) {
                placed[id] = false;
                remaining--;
            }
        }
        if (remaining == 0) {
            return Mat.zeros(labels.size(), CvType.CV_8UC1);
        }
        Mat foreground = new Mat(labels.rows(), labels.cols(), CvType.CV_8UC1);
        boolean complete = false;
        try {
            int[] input = new int[labels.cols()];
            byte[] output = new byte[labels.cols()];
            for (int row = 0; row < labels.rows(); row++) {
                labels.get(row, 0, input);
                for (int column = 0; column < input.length; column++) {
                    int id = input[column];
                    output[column] = (byte) (id > 0 && id <= totalPieces && placed[id] ? 255 : 0);
                }
                foreground.put(row, 0, output);
            }
            complete = true;
            return foreground;
        } finally {
            if (!complete) {
                foreground.release();
            }
        }
    }

    private static int solveRegionMaxCoordinate(int workspaceExtent, int boardExtent) {
        double scale = (double) (boardExtent - 1) / boardExtent;
        // Match the solve pipeline's padded perspective crop and integer boundary projection.
        int left = (int) Math.floor((SOLVE_REGION_PADDING - GAP) * scale) - SOLVE_REGION_PADDING;
        int projectedRight = workspaceExtent + left - SOLVE_REGION_PADDING;
        return GAP + (int) Math.floor(projectedRight / scale);
    }

    private static SolveCandidate readSolveCandidate(
            Path sourcePiece, Placement placement, double workspaceScale, int workspaceWidth, int workspaceHeight)
            throws IOException {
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
                            rectifiedBounds.width, rectifiedBounds.height),
                    rectifiedPolygon,
                    1, points.length, "pieces/" + placement.pieceId() + ".png", 0,
                    CoordinateTransform.affine("canonical-cutout", "rectified-workspace",
                            image.cols(), image.rows(), workspaceWidth, workspaceHeight,
                            workspaceScale, 0, placement.workspaceX() * workspaceScale,
                            0, workspaceScale, placement.workspaceY() * workspaceScale));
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

    private static Mat createReference(Path image, int width, int height, boolean allowUpscale) throws IOException {
        if (image == null) {
            return new Mat(height, width, CvType.CV_8UC3, new Scalar(255, 255, 255));
        }
        Mat source = OpenCvImages.readColor(image);
        Mat result = new Mat();
        Mat trimmed = null;
        try {
            trimmed = allowUpscale ? SceneArtworkMargins.crop(source) : source;
            Rect bounds = centerCrop(trimmed.cols(), trimmed.rows(), width, height);
            if (!allowUpscale && (bounds.width < width || bounds.height < height)) {
                throw new IOException("Source image must be large enough for a " + width + "x" + height
                        + " center crop: " + image);
            }
            Mat crop = trimmed.submat(bounds);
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
            if (trimmed != null && allowUpscale) {
                trimmed.release();
            }
        }
    }

    static Rect centerCrop(int sourceWidth, int sourceHeight, int width, int height) {
        double aspect = (double) width / height;
        int cropWidth = sourceWidth;
        int cropHeight = sourceHeight;
        if ((double) cropWidth / cropHeight > aspect) {
            cropWidth = Math.max(1, (int) Math.floor(cropHeight * aspect));
        } else {
            cropHeight = Math.max(1, (int) Math.floor(cropWidth / aspect));
        }
        return new Rect((sourceWidth - cropWidth) / 2, (sourceHeight - cropHeight) / 2, cropWidth, cropHeight);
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
            keepLargestPart(rotated);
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

    /** Nearest-neighbour rotation can cut stray pixels off a thin tip. */
    private static void keepLargestPart(Mat piece) {
        Mat alpha = new Mat();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat part = new Mat();
        try {
            Core.extractChannel(piece, alpha, 3);
            int count = Imgproc.connectedComponentsWithStats(alpha, labels, stats, centroids, 8, CvType.CV_32S);
            int largest = 1;
            for (int label = 2; label < count; label++) {
                if (stats.get(label, Imgproc.CC_STAT_AREA)[0] > stats.get(largest, Imgproc.CC_STAT_AREA)[0]) {
                    largest = label;
                }
            }
            for (int label = 1; label < count; label++) {
                if (label != largest) {
                    Core.compare(labels, new Scalar(label), part, Core.CMP_EQ);
                    piece.setTo(Scalar.all(0), part);
                }
            }
        } finally {
            alpha.release();
            labels.release();
            stats.release();
            centroids.release();
            part.release();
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
                || progress.path("placedPieces").asInt(-1) != dataset.rows() * dataset.columns()
                        - dataset.placements().size()
                || (annotations.path("artworkAvailable").isBoolean()
                        && annotations.path("artworkAvailable").asBoolean() != "image".equals(dataset.mode()))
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
            CutStyle cutStyle,
            CoordinateMetadata coordinateMetadata) {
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
            double canonicalRotationDegrees,
            CoordinateTransform canonicalToWorkspace) {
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
            List<SolveTrace> gaps,
            GridProvenance gridProvenance) {
    }

    private record SolveProgress(int columns, int rows, int totalPieces, int placedPieces) {
    }

    private record SolveTrace(String id, SolveBounds bounds, List<Pixel> polygon, double confidence) {
    }

    private record SolveAlignment(String boardFingerprint, String referenceFingerprint) {
    }
}
