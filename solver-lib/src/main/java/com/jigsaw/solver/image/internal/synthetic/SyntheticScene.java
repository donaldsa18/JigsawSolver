package com.jigsaw.solver.image.internal.synthetic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.SyntheticPuzzle.Pixel;
import com.jigsaw.solver.image.SyntheticPuzzle.Placement;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Renders a separate photograph-like scene without changing the oracle solve artifacts. */
final class SyntheticScene {
    private static final int MINIMUM_MARGIN = 48;
    private static final int BOARD_GAP = 12;
    private static final int PIECE_CANVAS = 160;
    private static final int SLOT_STEP = PIECE_CANVAS + BOARD_GAP;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private SyntheticScene() {
    }

    static void write(Path output, Mat reference, Mat labels, Set<Integer> missing,
            List<Placement> placements, long seed) throws IOException {
        int boardColumns = (int) (((long) reference.cols() + SLOT_STEP - 1) / SLOT_STEP);
        int boardRows = (int) (((long) reference.rows() + SLOT_STEP - 1) / SLOT_STEP);
        int rings = 0;
        while (((long) boardColumns + 2L * rings) * ((long) boardRows + 2L * rings)
                - (long) boardColumns * boardRows < placements.size()) {
            rings++;
        }
        long workspaceWidthLong = ((long) boardColumns + 2L * rings) * SLOT_STEP + 3L * BOARD_GAP;
        long workspaceHeightLong = ((long) boardRows + 2L * rings) * SLOT_STEP + 3L * BOARD_GAP;
        if (workspaceWidthLong > Integer.MAX_VALUE || workspaceHeightLong > Integer.MAX_VALUE) {
            throw new IOException("Synthetic scene workspace dimensions exceed the supported integer range.");
        }
        int workspaceWidth = (int) workspaceWidthLong;
        int workspaceHeight = (int) workspaceHeightLong;
        int margin = (int) Math.max(MINIMUM_MARGIN,
                Math.ceil(Math.max((long) workspaceWidth, (long) workspaceHeight + reference.rows()) * 0.20));
        long widthLong = (long) workspaceWidth + 2L * margin;
        long heightLong = (long) workspaceHeight + reference.rows() + 3L * margin;
        if (widthLong > Integer.MAX_VALUE || heightLong > Integer.MAX_VALUE) {
            throw new IOException("Synthetic scene dimensions exceed the supported integer range.");
        }
        int width = (int) widthLong;
        int height = (int) heightLong;
        int workspaceX = margin;
        int workspaceY = reference.rows() + 2 * margin;
        Rect board = new Rect(workspaceX + BOARD_GAP + rings * SLOT_STEP,
                workspaceY + BOARD_GAP + rings * SLOT_STEP,
                reference.cols(), reference.rows());
        int border = Math.max(2, (int) Math.round(Math.min(reference.cols(), reference.rows()) * 0.03));
        Rect image = new Rect(board.x, margin, reference.cols(), reference.rows());
        Rect paper = new Rect(image.x - border, image.y - border,
                image.width + 2 * border, image.height + 2 * border);
        Rect workspace = new Rect(workspaceX, workspaceY, workspaceWidth, workspaceHeight);
        List<ScenePlacement> scenePlacements = layoutPieces(output, placements, workspace, board,
                boardColumns, boardRows, rings, seed);
        Mat scene = new Mat(height, width, CvType.CV_8UC3, new Scalar(80, 120, 155));
        Mat silhouettes = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat transform = null;
        Mat photo = new Mat();
        try {
            drawTable(scene);
            Imgproc.rectangle(silhouettes, paper, new Scalar(255), Imgproc.FILLED);
            Mat boardSilhouettes = silhouettes.submat(board);
            Mat mask = new Mat();
            try {
                for (int id = 1; id <= labels.rows() / 64 * (labels.cols() / 64); id++) {
                    if (!missing.contains(id)) {
                        Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                        Core.bitwise_or(boardSilhouettes, mask, boardSilhouettes);
                    }
                }
            } finally {
                boardSilhouettes.release();
                mask.release();
            }
            for (ScenePlacement placement : scenePlacements) {
                Mat piece = readPiece(output, placement.source());
                Mat alpha = new Mat();
                Mat destination = silhouettes.submat(new Rect(placement.x(), placement.y(), piece.cols(), piece.rows()));
                try {
                    Core.extractChannel(piece, alpha, 3);
                    Core.bitwise_or(destination, alpha, destination);
                } finally {
                    piece.release();
                    alpha.release();
                    destination.release();
                }
            }
            drawShadow(scene, silhouettes);
            drawCardboardEdges(scene, silhouettes);
            Imgproc.rectangle(scene, paper, new Scalar(238, 241, 243), Imgproc.FILLED);
            Mat paperArea = scene.submat(image);
            try {
                reference.copyTo(paperArea);
            } finally {
                paperArea.release();
            }
            List<PieceOutline> placed = drawBoard(scene, reference, labels, missing, board);
            List<PieceOutline> loose = drawLoosePieces(scene, output, scenePlacements);

            Rect table = new Rect(0, 0, width - 1, height - 1);
            MatOfPoint2f source = corners(table);
            MatOfPoint2f destination = new MatOfPoint2f(
                    new Point(width * 0.20, height * 0.08),
                    new Point(width * 0.78, height * 0.11),
                    new Point(width * 0.94, height * 0.92),
                    new Point(width * 0.07, height * 0.89));
            try {
                transform = Imgproc.getPerspectiveTransform(source, destination);
            } finally {
                source.release();
                destination.release();
            }
            Imgproc.warpPerspective(scene, photo, transform, new Size(width, height),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(48, 48, 48));
            applyIllumination(photo, seed);
            Path photoPath = output.resolve("scene.png");
            OpenCvImages.writeImage(photoPath, photo);
            SceneTruth truth = new SceneTruth(1, width, height, RunCache.fileFingerprint(photoPath),
                    project(rectangle(board), transform),
                    project(rectangle(image), transform), project(rectangle(workspace), transform),
                    projectOutlines(loose, transform), projectOutlines(placed, transform),
                    rectangle(board), rectangle(image), rectangle(workspace), matrix(transform),
                    project(rectangle(paper), transform), rectangle(paper),
                    project(rectangle(table), transform), rectangle(table));
            JSON.writeValue(output.resolve("scene-ground-truth.json").toFile(), truth);
        } finally {
            scene.release();
            silhouettes.release();
            photo.release();
            if (transform != null) {
                transform.release();
            }
        }
    }

    static void applyIllumination(Mat photo, long seed) {
        Random light = new Random(seed ^ 0x4c49474854494e47L);
        double directionX = light.nextDouble() * 2 - 1;
        double directionY = light.nextDouble() * 2 - 1;
        double temperature = 0.012 + light.nextDouble() * 0.012;
        byte[] row = new byte[photo.cols() * 3];
        for (int y = 0; y < photo.rows(); y++) {
            double ny = (y + 0.5) / photo.rows() - 0.5;
            photo.get(y, 0, row);
            for (int x = 0; x < photo.cols(); x++) {
                double nx = (x + 0.5) / photo.cols() - 0.5;
                double exposure = 1.16 + 0.20 * (directionX * nx + directionY * ny)
                        - 0.10 * (nx * nx + ny * ny);
                double warmth = temperature + 0.012 * (directionX * nx + directionY * ny);
                int offset = x * 3;
                row[offset] = scaleChannel(row[offset], exposure * (1 - warmth));
                row[offset + 1] = scaleChannel(row[offset + 1], exposure);
                row[offset + 2] = scaleChannel(row[offset + 2], exposure * (1 + warmth));
            }
            photo.put(y, 0, row);
        }
    }

    private static byte scaleChannel(byte value, double factor) {
        double input = value & 0xff;
        double headroom = 1 - input / 255.0;
        return (byte) Math.round(input + input * headroom * (factor - 1 + 0.14 * headroom));
    }

    private static void drawTable(Mat image) throws IOException {
        try (var stream = SyntheticScene.class.getResourceAsStream("/wood-table-cc0.jpg")) {
            if (stream == null) {
                throw new IOException("Bundled scene table texture is missing.");
            }
            MatOfByte bytes = new MatOfByte(stream.readAllBytes());
            Mat texture = Imgcodecs.imdecode(bytes, Imgcodecs.IMREAD_COLOR);
            Mat resized = new Mat();
            try {
                if (texture.empty()) {
                    throw new IOException("Bundled scene table texture could not be decoded.");
                }
                double scale = Math.max((double) image.cols() / texture.cols(),
                        (double) image.rows() / texture.rows());
                int width = Math.max(image.cols(), (int) Math.ceil(texture.cols() * scale));
                int height = Math.max(image.rows(), (int) Math.ceil(texture.rows() * scale));
                Imgproc.resize(texture, resized, new Size(width, height), 0, 0, Imgproc.INTER_LINEAR);
                Mat crop = resized.submat(new Rect((width - image.cols()) / 2, (height - image.rows()) / 2,
                        image.cols(), image.rows()));
                try {
                    crop.copyTo(image);
                } finally {
                    crop.release();
                }
            } finally {
                bytes.release();
                texture.release();
                resized.release();
            }
        }
    }

    private static void drawShadow(Mat scene, Mat silhouette) {
        Mat shifted = new Mat();
        Mat blurred = new Mat();
        Mat shadow = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            offset.put(0, 2, 5);
            offset.put(1, 2, 7);
            Imgproc.warpAffine(silhouette, shifted, offset, scene.size(), Imgproc.INTER_LINEAR,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Imgproc.GaussianBlur(shifted, blurred, new Size(15, 15), 5);
            blurred.convertTo(blurred, CvType.CV_8U, 0.24);
            Core.merge(List.of(blurred, blurred, blurred), shadow);
            Core.subtract(scene, shadow, scene);
        } finally {
            shifted.release();
            blurred.release();
            shadow.release();
            offset.release();
        }
    }

    private static void drawCardboardEdges(Mat scene, Mat silhouette) {
        Mat shifted = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            offset.put(0, 2, 1);
            offset.put(1, 2, 2);
            Imgproc.warpAffine(silhouette, shifted, offset, scene.size(), Imgproc.INTER_NEAREST,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            scene.setTo(new Scalar(48, 57, 68), shifted);
        } finally {
            shifted.release();
            offset.release();
        }
    }

    private static List<PieceOutline> drawBoard(Mat scene, Mat reference, Mat labels,
            Set<Integer> missing, Rect board) throws IOException {
        List<PieceOutline> outlines = new ArrayList<>();
        Mat destination = scene.submat(board);
        Mat mask = new Mat();
        Mat foreground = Mat.zeros(board.height, board.width, CvType.CV_8UC1);
        Mat seams = Mat.zeros(board.height, board.width, CvType.CV_8UC1);
        Mat darkened = new Mat();
        try {
            int total = labels.rows() / 64 * (labels.cols() / 64);
            for (int id = 1; id <= total; id++) {
                if (missing.contains(id)) {
                    continue;
                }
                Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                Core.bitwise_or(foreground, mask, foreground);
                Point[] points = contour(mask);
                MatOfPoint edge = new MatOfPoint(points);
                try {
                    Imgproc.drawContours(seams, List.of(edge), -1, new Scalar(255), 1,
                            Imgproc.LINE_AA);
                } finally {
                    edge.release();
                }
                outlines.add(new PieceOutline(String.format("cell-%04d", id),
                        translated(points, board.x, board.y), null));
            }
            reference.copyTo(destination, foreground);
            restrictSeamsToInterior(foreground, seams);
            destination.convertTo(darkened, -1, 0.78);
            darkened.copyTo(destination, seams);
            return outlines;
        } finally {
            destination.release();
            mask.release();
            foreground.release();
            seams.release();
            darkened.release();
        }
    }

    static void restrictSeamsToInterior(Mat foreground, Mat seams) {
        Mat interior = new Mat();
        Mat kernel = Mat.ones(3, 3, CvType.CV_8UC1);
        try {
            Imgproc.erode(foreground, interior, kernel, new Point(-1, -1), 1,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Core.bitwise_and(seams, interior, seams);
        } finally {
            interior.release();
            kernel.release();
        }
    }

    private static List<PieceOutline> drawLoosePieces(Mat scene, Path output, List<ScenePlacement> placements)
            throws IOException {
        List<PieceOutline> outlines = new ArrayList<>();
        for (ScenePlacement placement : placements) {
            Mat piece = readPiece(output, placement.source());
            Mat alpha = new Mat();
            Mat color = new Mat();
            Mat darkened = new Mat();
            Mat edgeMask = Mat.zeros(piece.rows(), piece.cols(), CvType.CV_8UC1);
            int x = placement.x();
            int y = placement.y();
            Mat destination = scene.submat(new Rect(x, y, piece.cols(), piece.rows()));
            try {
                Core.extractChannel(piece, alpha, 3);
                Imgproc.cvtColor(piece, color, Imgproc.COLOR_BGRA2BGR);
                color.copyTo(destination, alpha);
                Point[] points = contour(alpha);
                MatOfPoint edge = new MatOfPoint(points);
                try {
                    Imgproc.drawContours(edgeMask, List.of(edge), -1, new Scalar(255), 1,
                            Imgproc.LINE_AA);
                } finally {
                    edge.release();
                }
                destination.convertTo(darkened, -1, 0.7);
                darkened.copyTo(destination, edgeMask);
                outlines.add(new PieceOutline(placement.source().pieceId(), translated(points, x, y), null));
            } finally {
                piece.release();
                alpha.release();
                color.release();
                darkened.release();
                edgeMask.release();
                destination.release();
            }
        }
        return outlines;
    }

    private static List<ScenePlacement> layoutPieces(Path output, List<Placement> placements,
            Rect workspace, Rect board, int boardColumns, int boardRows, int rings, long seed) throws IOException {
        List<ScenePlacement> result = new ArrayList<>();
        if (placements.isEmpty()) {
            return result;
        }
        List<Point> slots = new ArrayList<>();
        for (int row = 0; row < boardRows + 2 * rings; row++) {
            for (int column = 0; column < boardColumns + 2 * rings; column++) {
                if (column >= rings && column < rings + boardColumns
                        && row >= rings && row < rings + boardRows) {
                    continue;
                }
                slots.add(new Point(workspace.x + BOARD_GAP + column * SLOT_STEP
                                + (column >= rings + boardColumns ? BOARD_GAP : 0),
                        workspace.y + BOARD_GAP + row * SLOT_STEP
                                + (row >= rings + boardRows ? BOARD_GAP : 0)));
            }
        }
        Random random = new Random(seed ^ 0x7343656e654c6179L);
        Collections.shuffle(slots, random);
        slots.sort(Comparator.comparingDouble(slot -> {
            double dx = slot.x + PIECE_CANVAS / 2.0 - (board.x + board.width / 2.0);
            double dy = slot.y + PIECE_CANVAS / 2.0 - (board.y + board.height / 2.0);
            return dx * dx + dy * dy;
        }));
        for (int i = 0; i < placements.size(); i++) {
            Placement placement = placements.get(i);
            Mat piece = readPiece(output, placement);
            Mat alpha = new Mat();
            Mat nonzero = new Mat();
            try {
                Core.extractChannel(piece, alpha, 3);
                Core.findNonZero(alpha, nonzero);
                if (nonzero.empty()) {
                    throw new IOException("Generated scene piece has an empty silhouette: " + placement.pieceId());
                }
                if (piece.cols() != PIECE_CANVAS || piece.rows() != PIECE_CANVAS) {
                    throw new IOException("Generated scene piece has unexpected dimensions: " + placement.pieceId());
                }
                Rect bounds = Imgproc.boundingRect(nonzero);
                Point slot = slots.get(i);
                result.add(new ScenePlacement(placement, (int) slot.x, (int) slot.y,
                        piece.cols(), piece.rows(), bounds));
            } finally {
                piece.release();
                alpha.release();
                nonzero.release();
            }
        }

        // Keep every unprocessed fallback slot occupied so a failed search can never drop a piece.
        for (int i = 0; i < result.size(); i++) {
            ScenePlacement original = result.get(i);
            for (int attempt = 0; attempt < 96; attempt++) {
                double anchorX;
                double anchorY;
                if (i == 0 || random.nextInt(5) == 0) {
                    switch (random.nextInt(4)) {
                        case 0 -> { anchorX = board.x; anchorY = board.y + random.nextDouble() * board.height; }
                        case 1 -> { anchorX = board.x + board.width; anchorY = board.y + random.nextDouble() * board.height; }
                        case 2 -> { anchorX = board.x + random.nextDouble() * board.width; anchorY = board.y; }
                        default -> { anchorX = board.x + random.nextDouble() * board.width; anchorY = board.y + board.height; }
                    }
                } else {
                    Rect anchor = result.get(random.nextInt(i)).face();
                    anchorX = anchor.x + anchor.width / 2.0;
                    anchorY = anchor.y + anchor.height / 2.0;
                }
                double angle = random.nextDouble() * 2 * Math.PI;
                double distance = 80 + random.nextDouble() * 80;
                int x = (int) Math.round(anchorX + Math.cos(angle) * distance
                        - original.bounds().x - original.bounds().width / 2.0);
                int y = (int) Math.round(anchorY + Math.sin(angle) * distance
                        - original.bounds().y - original.bounds().height / 2.0);
                ScenePlacement candidate = new ScenePlacement(original.source(), x, y,
                        original.width(), original.height(), original.bounds());
                if (x < workspace.x || y < workspace.y
                        || (long) x + candidate.width() > (long) workspace.x + workspace.width
                        || (long) y + candidate.height() > (long) workspace.y + workspace.height
                        || intersects(candidate.face(), board, 6)) {
                    continue;
                }
                boolean clear = true;
                for (int j = 0; j < result.size(); j++) {
                    if (j != i && intersects(candidate.face(), result.get(j).face(), 6)) {
                        clear = false;
                        break;
                    }
                }
                if (clear) {
                    result.set(i, candidate);
                    break;
                }
            }
        }
        return result;
    }

    private static boolean intersects(Rect a, Rect b, int gap) {
        return (long) a.x < (long) b.x + b.width + gap && (long) b.x < (long) a.x + a.width + gap
                && (long) a.y < (long) b.y + b.height + gap && (long) b.y < (long) a.y + a.height + gap;
    }

    private record ScenePlacement(Placement source, int x, int y, int width, int height, Rect bounds) {
        Rect face() {
            return new Rect(x + bounds.x, y + bounds.y, bounds.width, bounds.height);
        }
    }

    private static Mat readPiece(Path output, Placement placement) throws IOException {
        Path path = output.resolve("pieces").resolve(placement.pieceId() + ".png");
        Mat piece = Imgcodecs.imread(path.toString(), Imgcodecs.IMREAD_UNCHANGED);
        if (piece.empty() || piece.type() != CvType.CV_8UC4) {
            piece.release();
            throw new IOException("Could not read generated transparent piece: " + path);
        }
        return piece;
    }

    private static Point[] contour(Mat mask) throws IOException {
        Mat copy = mask.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(copy, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            if (contours.size() != 1) {
                throw new IOException("Generated scene piece has an invalid silhouette.");
            }
            return contours.get(0).toArray();
        } finally {
            copy.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static List<Pixel> translated(Point[] points, int x, int y) {
        List<Pixel> result = new ArrayList<>(points.length);
        for (Point point : points) {
            result.add(new Pixel((int) point.x + x, (int) point.y + y));
        }
        return result;
    }

    private static MatOfPoint2f corners(Rect rect) {
        return new MatOfPoint2f(new Point(rect.x, rect.y), new Point(rect.x + rect.width, rect.y),
                new Point(rect.x + rect.width, rect.y + rect.height), new Point(rect.x, rect.y + rect.height));
    }

    private static List<Pixel> rectangle(Rect rect) {
        return List.of(new Pixel(rect.x, rect.y), new Pixel(rect.x + rect.width, rect.y),
                new Pixel(rect.x + rect.width, rect.y + rect.height), new Pixel(rect.x, rect.y + rect.height));
    }

    private static List<Pixel> project(List<Pixel> points, Mat transform) {
        MatOfPoint2f source = new MatOfPoint2f(points.stream().map(p -> new Point(p.x(), p.y()))
                .toArray(Point[]::new));
        MatOfPoint2f destination = new MatOfPoint2f();
        try {
            Core.perspectiveTransform(source, destination, transform);
            return java.util.Arrays.stream(destination.toArray())
                    .map(p -> new Pixel((int) Math.round(p.x), (int) Math.round(p.y))).toList();
        } finally {
            source.release();
            destination.release();
        }
    }

    private static List<PieceOutline> projectOutlines(List<PieceOutline> outlines, Mat transform) {
        return outlines.stream().map(outline -> new PieceOutline(
                        outline.id(), project(outline.polygon(), transform), outline.polygon()))
                .toList();
    }

    private static List<List<Double>> matrix(Mat transform) {
        List<List<Double>> rows = new ArrayList<>();
        for (int row = 0; row < 3; row++) {
            double[] values = new double[3];
            transform.get(row, 0, values);
            rows.add(List.of(values[0], values[1], values[2]));
        }
        return rows;
    }

    private record PieceOutline(String id, List<Pixel> polygon, List<Pixel> planePolygon) {
    }

    private record SceneTruth(int formatVersion, int width, int height, String photoFingerprint, List<Pixel> board,
            List<Pixel> reference, List<Pixel> loosePieceRegion,
            List<PieceOutline> loosePieces, List<PieceOutline> placedPieces,
            List<Pixel> boardPlane, List<Pixel> referencePlane, List<Pixel> loosePieceRegionPlane,
            List<List<Double>> planeToPhoto, List<Pixel> paper, List<Pixel> paperPlane,
            List<Pixel> table, List<Pixel> tablePlane) {
    }
}
