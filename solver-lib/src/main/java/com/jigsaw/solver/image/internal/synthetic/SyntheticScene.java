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
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Renders a separate photograph-like scene without changing the oracle solve artifacts. */
final class SyntheticScene {
    private static final int MINIMUM_MARGIN = 48;
    private static final int BOARD_GAP = 12;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private SyntheticScene() {
    }

    static void write(Path output, Mat reference, Mat labels, Set<Integer> missing,
            List<Placement> placements, int workspaceWidth, int workspaceHeight, long seed) throws IOException {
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
        Rect board = new Rect(workspaceX + BOARD_GAP, workspaceY + BOARD_GAP,
                reference.cols(), reference.rows());
        Rect paper = new Rect(margin, margin, reference.cols(), reference.rows());
        Rect workspace = new Rect(workspaceX, workspaceY, workspaceWidth, workspaceHeight);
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
            for (Placement placement : placements) {
                Mat piece = readPiece(output, placement);
                Mat alpha = new Mat();
                Point offset = pieceOffset(placement, seed);
                Mat destination = silhouettes.submat(new Rect(workspaceX + placement.workspaceX() + (int) offset.x,
                        workspaceY + placement.workspaceY() + (int) offset.y, piece.cols(), piece.rows()));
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
            Mat paperArea = scene.submat(paper);
            try {
                reference.copyTo(paperArea);
                Imgproc.rectangle(scene, paper, new Scalar(225, 228, 230), 2);
            } finally {
                paperArea.release();
            }
            List<PieceOutline> placed = drawBoard(scene, reference, labels, missing, board);
            List<PieceOutline> loose = drawLoosePieces(scene, output, placements, workspaceX, workspaceY, seed);

            MatOfPoint2f source = corners(new Rect(0, 0, width - 1, height - 1));
            MatOfPoint2f destination = new MatOfPoint2f(
                    new Point(-width * 0.025, -height * 0.02),
                    new Point(width * 1.025, -height * 0.04),
                    new Point(width * 1.18, height * 1.16),
                    new Point(-width * 0.18, height * 1.14));
            try {
                transform = Imgproc.getPerspectiveTransform(source, destination);
            } finally {
                source.release();
                destination.release();
            }
            Imgproc.warpPerspective(scene, photo, transform, new Size(width, height),
                    Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE, Scalar.all(0));
            Path photoPath = output.resolve("scene.png");
            OpenCvImages.writeImage(photoPath, photo);
            SceneTruth truth = new SceneTruth(1, width, height, RunCache.fileFingerprint(photoPath),
                    project(rectangle(board), transform),
                    project(rectangle(paper), transform), project(rectangle(workspace), transform),
                    projectOutlines(loose, transform), projectOutlines(placed, transform),
                    rectangle(board), rectangle(paper), rectangle(workspace), matrix(transform));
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
            destination.convertTo(darkened, -1, 0.65);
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

    private static List<PieceOutline> drawLoosePieces(Mat scene, Path output, List<Placement> placements,
            int workspaceX, int workspaceY, long seed) throws IOException {
        List<PieceOutline> outlines = new ArrayList<>();
        for (Placement placement : placements) {
            Mat piece = readPiece(output, placement);
            Mat alpha = new Mat();
            Mat color = new Mat();
            Mat darkened = new Mat();
            Mat edgeMask = Mat.zeros(piece.rows(), piece.cols(), CvType.CV_8UC1);
            Point offset = pieceOffset(placement, seed);
            int x = workspaceX + placement.workspaceX() + (int) offset.x;
            int y = workspaceY + placement.workspaceY() + (int) offset.y;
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
                outlines.add(new PieceOutline(placement.pieceId(), translated(points, x, y), null));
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

    private static Point pieceOffset(Placement placement, long seed) {
        Random random = new Random(seed ^ placement.pieceId().hashCode());
        return new Point(random.nextInt(25) - 12, random.nextInt(25) - 12);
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
            List<List<Double>> planeToPhoto) {
    }
}
