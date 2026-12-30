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
    private static final int PIECE_CANVAS = 160;
    private static final double PIECE_HEIGHT = 2.5;
    private static final int CELL_PIXELS = 64;
    // A person standing in front of the desk, holding a phone at about 165 cm.
    private static final double CAMERA_ABOVE_DESK_CM = 90;
    private static final double CAMERA_FROM_CENTRE_CM = 105;
    private static final int SUPERSAMPLE = 2;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private SyntheticScene() {
    }

    static void write(Path output, Mat reference, Mat labels, Set<Integer> missing,
            List<Placement> placements, long seed) throws IOException {
        Desk desk = arrangeDesk(output, reference.cols(), reference.rows(), placements, seed);
        Rect table = desk.table();
        Rect board = desk.board();
        Rect image = desk.image();
        Rect paper = desk.paper();
        Rect workspace = desk.workspace();
        List<ScenePlacement> scenePlacements = desk.pieces();
        double ppc = desk.pixelsPerCm();
        int boxHeight = Math.max(4, (int) Math.round(desk.boxHeightCm() * ppc));
        int width = table.width + 2 * PIECE_CANVAS;
        int height = table.height + 2 * PIECE_CANVAS;
        int photoWidth = (int) Math.min(4032, Math.max(640, Math.round(table.width * 1.9)));
        int photoHeight = (int) Math.round(photoWidth * 3 / 4.0);
        Mat scene = new Mat(height, width, CvType.CV_8UC3);
        Mat silhouettes = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat transform = null;
        Mat topTransform = null;
        Mat render = new Mat();
        Mat renderTransform = null;
        Mat renderTop = null;
        Mat photo = new Mat();
        try {
            PointLight light = pointLight(width, height, seed);
            drawTable(scene, table, ppc);
            drawBoxShadow(scene, paper, boxHeight, light);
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
            drawPieceShadow(scene, silhouettes, light, SceneDimensions.PIECE_THICKNESS * ppc);
            drawCardboardEdges(scene, silhouettes);
            List<PieceOutline> placed = drawBoard(scene, reference, labels, missing, board);
            List<PieceOutline> loose = drawLoosePieces(scene, output, scenePlacements);
            applyIllumination(scene, light, 0, 0, 0);

            List<Point> outline = deskOutline(table, ppc);
            double thickness = SceneDimensions.DESK_THICKNESS * ppc;
            List<Rect> legs = legs(table, ppc);
            Camera camera = camera(width, height, photoWidth, photoHeight, ppc, outline, legs, paper, boxHeight);
            transform = camera.transform(0);
            topTransform = camera.transform(boxHeight);
            Camera large = camera.scaled(SUPERSAMPLE);
            renderTransform = large.transform(0);
            renderTop = large.transform(boxHeight);
            render.create(photoHeight * SUPERSAMPLE, photoWidth * SUPERSAMPLE, CvType.CV_8UC3);
            drawFloor(render, large, outline, legs, ppc, light, seed);
            drawLegs(render, large, legs, ppc);
            drawDeskEdge(render, scene, large, outline, thickness, light);
            drawDeskTop(render, scene, outline, ppc, light, renderTransform);
            drawBox(render, reference, image, paper, scene.size(), renderTransform, renderTop, boxHeight, light,
                    labels.rows() / 64 * (labels.cols() / 64));
            Imgproc.resize(render, photo, new Size(photoWidth, photoHeight), 0, 0, Imgproc.INTER_AREA);
            Path photoPath = output.resolve("scene.png");
            OpenCvImages.writeImage(photoPath, photo);
            SceneTruth truth = new SceneTruth(2, photoWidth, photoHeight, RunCache.fileFingerprint(photoPath),
                    project(rectangle(board), transform),
                    project(rectangle(image), topTransform), project(rectangle(workspace), transform),
                    projectOutlines(loose, transform), projectOutlines(placed, transform),
                    rectangle(board), rectangle(image), rectangle(workspace), matrix(transform),
                    project(rectangle(paper), topTransform), rectangle(paper),
                    project(rectangle(table), transform), rectangle(table), matrix(topTransform), boxHeight,
                    project(rectangle(paper), transform));
            JSON.writeValue(output.resolve("scene-ground-truth.json").toFile(), truth);
        } finally {
            scene.release();
            silhouettes.release();
            photo.release();
            render.release();
            for (Mat matrix : new Mat[] {transform, topTransform, renderTransform, renderTop}) {
                if (matrix != null) {
                    matrix.release();
                }
            }
        }
    }

    private static Desk arrangeDesk(Path output, int columns, int rows, List<Placement> placements, long seed)
            throws IOException {
        List<Rect> bounds = new ArrayList<>(placements.size());
        for (Placement placement : placements) {
            bounds.add(pieceBounds(output, placement));
        }
        int total = columns / CELL_PIXELS * (rows / CELL_PIXELS);
        double ppc = CELL_PIXELS / SceneDimensions.piecePitch(total);
        SceneDimensions.Box box = SceneDimensions.box(total);
        boolean portrait = rows > columns;
        int lidWidth = (int) Math.round((portrait ? box.width() : box.length()) * ppc);
        int lidHeight = (int) Math.round((portrait ? box.length() : box.width()) * ppc);
        int margin = (int) Math.max(4, Math.round(ppc));
        // The printed picture fits the lid and is always clearly smaller than the finished puzzle.
        double scale = Math.min(0.65, Math.min((lidWidth - 2.0 * margin) / columns,
                (lidHeight - 2.0 * margin) / rows));
        int imageWidth = Math.max(1, (int) Math.round(columns * scale));
        int imageHeight = Math.max(1, (int) Math.round(rows * scale));
        // Puzzles under 100 pieces have no retail box of this size, so their lid hugs the picture.
        if (total < 100) {
            lidWidth = imageWidth + 2 * margin;
            lidHeight = imageHeight + 2 * margin;
        }
        for (SceneDimensions.Desk size : SceneDimensions.DESKS) {
            int depth = (int) Math.round(size.depth() * ppc);
            Rect table = new Rect(PIECE_CANVAS, PIECE_CANVAS,
                    (int) Math.round(depth * size.width() / size.depth()), depth);
            int inset = (int) Math.max(4, Math.round(1.5 * ppc));
            int boxInset = (int) Math.round(5 * ppc);
            Rect paper = new Rect(table.x + table.width - boxInset - lidWidth, table.y + boxInset,
                    lidWidth, lidHeight);
            Rect image = new Rect(paper.x + (lidWidth - imageWidth) / 2, paper.y + (lidHeight - imageHeight) / 2,
                    imageWidth, imageHeight);
            Rect workspace = new Rect(table.x + inset, table.y + inset,
                    paper.x - inset - table.x - inset, table.height - 2 * inset);
            if (workspace.width < columns || workspace.height < rows
                    || paper.y + paper.height > table.y + table.height) {
                continue;
            }
            // Centre the puzzle on the desk unless that would push it into the box.
            Rect board = new Rect(Math.max(workspace.x, Math.min(table.x + (table.width - columns) / 2,
                    workspace.x + workspace.width - columns)), table.y + (table.height - rows) / 2, columns, rows);
            // Scatter loosely; pack tightly before resorting to a bigger desk.
            List<ScenePlacement> pieces = layoutPieces(placements, bounds, workspace, board, seed, 0.4);
            if (pieces == null) {
                pieces = layoutPieces(placements, bounds, workspace, board, seed, 0.02);
            }
            if (pieces != null) {
                return new Desk(ppc, table, board, image, paper, workspace, pieces, box.height());
            }
        }
        throw new IOException("The " + total + "-piece puzzle and its loose pieces do not fit at real size on a "
                + "160 x 80 cm desk; use fewer pieces or a higher completion.");
    }

    private record Desk(double pixelsPerCm, Rect table, Rect board, Rect image, Rect paper, Rect workspace,
            List<ScenePlacement> pieces, double boxHeightCm) {
    }

    /** Desktop outline, clockwise: straight sides joined by rounded corners. */
    private static List<Point> deskOutline(Rect table, double ppc) {
        double radius = SceneDimensions.DESK_CORNER_RADIUS * ppc;
        double[][] corners = {
            {table.x + table.width - radius, table.y + radius, -90},
            {table.x + table.width - radius, table.y + table.height - radius, 0},
            {table.x + radius, table.y + table.height - radius, 90},
            {table.x + radius, table.y + radius, 180}};
        List<Point> points = new ArrayList<>();
        for (int corner = 0; corner < 4; corner++) {
            double[] current = corners[corner];
            for (int step = 0; step <= 12; step++) {
                double angle = Math.toRadians(current[2] + step * 7.5);
                points.add(new Point(current[0] + radius * Math.cos(angle), current[1] + radius * Math.sin(angle)));
            }
            double[] next = corners[(corner + 1) % 4];
            double angle = Math.toRadians(current[2] + 90);
            double nx = Math.cos(angle), ny = Math.sin(angle);
            // Short segments let the side faces be shaded and coloured along the edge.
            for (int step = 1; step < 64; step++) {
                double t = step / 64.0;
                points.add(new Point(current[0] + (next[0] - current[0]) * t + nx * radius,
                        current[1] + (next[1] - current[1]) * t + ny * radius));
            }
        }
        return points;
    }

    private static Point[] projectPoints(List<Point> points, Mat transform) {
        MatOfPoint2f source = new MatOfPoint2f(points.toArray(Point[]::new));
        MatOfPoint2f destination = new MatOfPoint2f();
        try {
            Core.perspectiveTransform(source, destination, transform);
            return destination.toArray();
        } finally {
            source.release();
            destination.release();
        }
    }

    /** Leg footprints in plane pixels, far pair first so that nearer legs are drawn over them. */
    private static List<Rect> legs(Rect table, double ppc) {
        int size = (int) Math.round(SceneDimensions.LEG_SIZE * ppc);
        int inset = (int) Math.round(SceneDimensions.LEG_INSET * ppc);
        int left = table.x + inset, right = table.x + table.width - inset - size;
        int far = table.y + inset, near = table.y + table.height - inset - size;
        return List.of(new Rect(left, far, size, size), new Rect(right, far, size, size),
                new Rect(left, near, size, size), new Rect(right, near, size, size));
    }

    private static void drawLegs(Mat photo, Camera camera, List<Rect> legs, double ppc) {
        Mat upper = camera.transform(-SceneDimensions.DESK_THICKNESS * ppc);
        Mat lower = camera.transform(-SceneDimensions.DESK_HEIGHT * ppc);
        try {
            for (Rect leg : legs) {
                List<Pixel> top = project(rectangle(leg), upper), foot = project(rectangle(leg), lower);
                // The viewer sees the side facing the middle of the desk, then the front.
                int side = leg.x + leg.width / 2 < camera.width() / 2 ? 1 : 3;
                fillFace(photo, List.of(top.get(side), top.get((side + 1) % 4),
                        foot.get((side + 1) % 4), foot.get(side)), new Scalar(30, 31, 33));
                fillFace(photo, List.of(top.get(3), top.get(2), foot.get(2), foot.get(3)),
                        new Scalar(46, 47, 50));
            }
        } finally {
            upper.release();
            lower.release();
        }
    }

    private static void drawFloor(Mat photo, Camera camera, List<Point> outline, List<Rect> legs, double ppc,
            PointLight light, long seed) {
        Random random = new Random(seed ^ 0x464c4f4f52L);
        Mat noise = new Mat(photo.rows() / 4 + 1, photo.cols() / 4 + 1, CvType.CV_8UC3);
        byte[] row = new byte[noise.cols() * 3];
        for (int y = 0; y < noise.rows(); y++) {
            for (int x = 0; x < noise.cols(); x++) {
                int grain = (int) Math.round(random.nextGaussian() * 2);
                row[3 * x] = (byte) (150 + grain);
                row[3 * x + 1] = (byte) (160 + grain);
                row[3 * x + 2] = (byte) (170 + grain);
            }
            noise.put(y, 0, row);
        }
        Mat mask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Mat floor = camera.transform(-SceneDimensions.DESK_HEIGHT * ppc);
        try {
            Imgproc.resize(noise, photo, photo.size(), 0, 0, Imgproc.INTER_LINEAR);
            double drop = SceneDimensions.DESK_HEIGHT * ppc;
            double factor = (light.height() + drop) / light.height();
            List<Point> shadow = outline.stream().map(p -> new Point(light.x() + (p.x - light.x()) * factor,
                    light.y() + (p.y - light.y()) * factor)).toList();
            MatOfPoint polygon = new MatOfPoint(projectPoints(shadow, floor));
            try {
                Imgproc.fillPoly(mask, List.of(polygon), new Scalar(255));
            } finally {
                polygon.release();
            }
            darkenShadow(photo, mask, photo.cols() * 0.012, 0.13);
            mask.setTo(Scalar.all(0));
            for (Rect leg : legs) {
                List<Pixel> contact = project(rectangle(new Rect(leg.x - leg.width / 4, leg.y - leg.height / 4,
                        leg.width * 3 / 2, leg.height * 3 / 2)), floor);
                fillFace(mask, contact, new Scalar(255));
            }
            darkenShadow(photo, mask, photo.cols() * 0.003, 0.2);
        } finally {
            noise.release();
            mask.release();
            floor.release();
        }
    }

    /** The visible rounded side of the desktop, coloured from the wood at each point of the rim. */
    private static void drawDeskEdge(Mat photo, Mat scene, Camera camera, List<Point> outline, double thickness,
            PointLight light) {
        double[] levels = {0, 0.18, 0.72, 1};
        double[] tones = {0.92, 0.74, 0.46};
        Point[][] rings = new Point[levels.length][];
        for (int i = 0; i < levels.length; i++) {
            Mat transform = camera.transform(-thickness * levels[i]);
            try {
                rings[i] = projectPoints(outline, transform);
            } finally {
                transform.release();
            }
        }
        double cameraX = camera.width() / 2.0;
        double cameraY = camera.height() / 2.0 + camera.distance();
        // One average wood colour: sampling per segment left visible bands along the edge.
        Mat top = scene.submat(boundingBox(outline));
        Scalar wood = Core.mean(top);
        top.release();
        for (int i = 0; i < outline.size(); i++) {
            int j = (i + 1) % outline.size();
            Point a = outline.get(i), b = outline.get(j);
            double length = Math.hypot(b.x - a.x, b.y - a.y);
            if (length == 0) {
                continue;
            }
            double nx = (b.y - a.y) / length, ny = -(b.x - a.x) / length;
            double midX = (a.x + b.x) / 2, midY = (a.y + b.y) / 2;
            if (nx * (cameraX - midX) + ny * (cameraY - midY) <= 0) {
                continue;
            }
            double shade = light.sideBrightness(midX, midY, 0, nx, ny);
            for (int level = 0; level < tones.length; level++) {
                double tone = tones[level] * shade;
                MatOfPoint face = new MatOfPoint(rings[level][i], rings[level][j],
                        rings[level + 1][j], rings[level + 1][i]);
                try {
                    Imgproc.fillConvexPoly(photo, face,
                            new Scalar(wood.val[0] * tone, wood.val[1] * tone, wood.val[2] * tone));
                } finally {
                    face.release();
                }
            }
        }
    }

    private static Rect boundingBox(List<Point> points) {
        MatOfPoint polygon = new MatOfPoint(points.toArray(Point[]::new));
        try {
            return Imgproc.boundingRect(polygon);
        } finally {
            polygon.release();
        }
    }

    private static void drawDeskTop(Mat photo, Mat scene, List<Point> outline, double ppc, PointLight light,
            Mat transform) {
        Mat mask = Mat.zeros(scene.size(), CvType.CV_8UC1);
        Mat warped = new Mat();
        Mat alpha = Mat.zeros(photo.size(), CvType.CV_8UC1);
        MatOfPoint polygon = new MatOfPoint(outline.toArray(Point[]::new));
        MatOfPoint projected = new MatOfPoint(projectPoints(outline, transform));
        try {
            Imgproc.fillPoly(mask, List.of(polygon), new Scalar(255));
            roundOverEdge(scene, mask, Math.max(2, 0.9 * ppc), light);
            Imgproc.warpPerspective(scene, warped, transform, photo.size(), Imgproc.INTER_LINEAR,
                    Core.BORDER_REPLICATE, Scalar.all(0));
            Imgproc.fillPoly(alpha, List.of(projected), new Scalar(255), Imgproc.LINE_AA);
            blend(photo, warped, alpha);
        } finally {
            mask.release();
            warped.release();
            alpha.release();
            polygon.release();
            projected.release();
        }
    }

    private static void blend(Mat destination, Mat source, Mat alpha) {
        byte[] below = new byte[destination.cols() * 3], above = new byte[destination.cols() * 3];
        byte[] weight = new byte[destination.cols()];
        for (int y = 0; y < destination.rows(); y++) {
            destination.get(y, 0, below);
            source.get(y, 0, above);
            alpha.get(y, 0, weight);
            for (int i = 0; i < below.length; i++) {
                int a = weight[i / 3] & 0xff;
                below[i] = (byte) (((above[i] & 0xff) * a + (below[i] & 0xff) * (255 - a) + 127) / 255);
            }
            destination.put(y, 0, below);
        }
    }

    private static void roundOverEdge(Mat scene, Mat mask, double radius, PointLight light) {
        Mat distance = new Mat();
        try {
            Imgproc.distanceTransform(mask, distance, Imgproc.DIST_L2, 5);
            float[] above = new float[scene.cols()], row = new float[scene.cols()], below = new float[scene.cols()];
            byte[] pixels = new byte[scene.cols() * 3];
            for (int y = 1; y < scene.rows() - 1; y++) {
                distance.get(y - 1, 0, above);
                distance.get(y, 0, row);
                distance.get(y + 1, 0, below);
                scene.get(y, 0, pixels);
                for (int x = 1; x < scene.cols() - 1; x++) {
                    if (row[x] <= 0 || row[x] >= radius) {
                        continue;
                    }
                    double gx = row[x + 1] - row[x - 1], gy = below[x] - above[x];
                    double length = Math.max(1e-6, Math.hypot(gx, gy));
                    double lx = light.x() - x, ly = light.y() - y;
                    double lit = -(gx * lx + gy * ly) / (length * Math.max(1e-6, Math.hypot(lx, ly)));
                    double curve = 1 - row[x] / radius;
                    double factor = 1 + curve * (0.22 * lit - 0.08);
                    for (int c = 3 * x; c < 3 * x + 3; c++) {
                        pixels[c] = (byte) Math.min(255, Math.round((pixels[c] & 0xff) * factor));
                    }
                }
                scene.put(y, 0, pixels);
            }
        } finally {
            distance.release();
        }
    }

    static void drawBoxShadow(Mat scene, Rect box, int height, PointLight light) {
        Mat mask = Mat.zeros(scene.size(), CvType.CV_8UC1);
        try {
            List<Pixel> base = rectangle(box);
            Point[] foot = new Point[4], projected = new Point[4];
            for (int i = 0; i < 4; i++) {
                foot[i] = new Point(base.get(i).x(), base.get(i).y());
                projected[i] = light.shadow(foot[i].x, foot[i].y, height);
            }
            fillMask(mask, foot);
            fillMask(mask, projected);
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                fillMask(mask, new Point[] {foot[i], foot[j], projected[j], projected[i]});
            }
            darkenShadow(scene, mask, Math.max(2, height * 0.15), 0.20);
        } finally {
            mask.release();
        }
    }

    private static void fillMask(Mat mask, Point[] points) {
        MatOfPoint polygon = new MatOfPoint(points);
        try {
            Imgproc.fillConvexPoly(mask, polygon, new Scalar(255));
        } finally {
            polygon.release();
        }
    }

    /**
     * A level camera framed downward like a shift lens: the horizon stays above the frame, so vertical edges
     * of the box and legs remain exactly vertical in the photo.
     */
    private static Camera camera(int width, int height, int photoWidth, int photoHeight, double ppc,
            List<Point> outline, List<Rect> legs, Rect box, int boxHeight) {
        double distance = CAMERA_FROM_CENTRE_CM * ppc, above = CAMERA_ABOVE_DESK_CM * ppc;
        List<double[]> extremes = new ArrayList<>();
        for (Point point : outline) {
            extremes.add(new double[] {point.x, point.y, 0});
        }
        for (Rect leg : legs) {
            for (Pixel corner : rectangle(leg)) {
                extremes.add(new double[] {corner.x(), corner.y(), -SceneDimensions.DESK_HEIGHT * ppc});
            }
        }
        for (Pixel corner : rectangle(box)) {
            extremes.add(new double[] {corner.x(), corner.y(), boxHeight});
        }
        double maxX = 0, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (double[] point : extremes) {
            double depth = distance + height / 2.0 - point[1];
            maxX = Math.max(maxX, Math.abs(point[0] - width / 2.0) / depth);
            minY = Math.min(minY, (above - point[2]) / depth);
            maxY = Math.max(maxY, (above - point[2]) / depth);
        }
        double focal = Math.min(photoWidth * 0.48 / maxX, photoHeight * 0.94 / (maxY - minY));
        double horizon = photoHeight / 2.0 - focal * (maxY + minY) / 2;
        return new Camera(width, height, photoWidth, photoHeight, focal, horizon, distance, above);
    }

    private record Camera(int width, int height, int photoWidth, int photoHeight, double focal, double horizon,
            double distance, double above) {
        Camera scaled(int factor) {
            return new Camera(width, height, photoWidth * factor, photoHeight * factor, focal * factor,
                    horizon * factor, distance, above);
        }

        Mat transform(double elevation) {
            double cx = photoWidth / 2.0;
            double depth = distance + height / 2.0;
            Mat matrix = new Mat(3, 3, CvType.CV_64F);
            matrix.put(0, 0, focal / depth, -cx / depth, (cx * depth - focal * width / 2.0) / depth,
                    0, -horizon / depth, (focal * (above - elevation) + horizon * depth) / depth,
                    0, -1 / depth, 1);
            return matrix;
        }
    }

    private static void drawBox(Mat photo, Mat reference, Rect image, Rect box, Size planeSize, Mat plane, Mat top,
            int height, PointLight light, int pieces) {
        List<Pixel> bottomCorners = project(rectangle(box), plane);
        List<Pixel> topCorners = project(rectangle(box), top);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            Pixel a = topCorners.get(i), b = topCorners.get(j), base = bottomCorners.get(i);
            long cross = (long) (b.x() - a.x()) * (base.y() - a.y())
                    - (long) (b.y() - a.y()) * (base.x() - a.x());
            if (cross < 0) {
                double faceX = box.x + (i == 1 ? box.width : i == 3 ? 0 : box.width / 2.0);
                double faceY = box.y + (i == 2 ? box.height : i == 0 ? 0 : box.height / 2.0);
                double nx = i == 1 ? 1 : i == 3 ? -1 : 0;
                double ny = i == 2 ? 1 : i == 0 ? -1 : 0;
                double shade = light.sideBrightness(faceX, faceY, height / 2.0, nx, ny);
                fillFace(photo, List.of(a, b, bottomCorners.get(j), base),
                        new Scalar(225 * shade, 232 * shade, 236 * shade));
            }
        }
        Mat face = new Mat(planeSize, CvType.CV_8UC3, Scalar.all(0));
        Mat mask = Mat.zeros(planeSize, CvType.CV_8UC1);
        Mat warped = new Mat();
        Mat warpedMask = new Mat();
        Mat resized = new Mat();
        try {
            Imgproc.rectangle(face, box, new Scalar(225, 232, 236), Imgproc.FILLED);
            Imgproc.rectangle(mask, box, new Scalar(255), Imgproc.FILLED);
            Imgproc.resize(reference, resized, new Size(image.width, image.height), 0, 0, Imgproc.INTER_AREA);
            Mat area = face.submat(image);
            try {
                resized.copyTo(area);
            } finally {
                area.release();
            }
            int sideMargin = box.x + box.width - image.x - image.width;
            if (pieces >= 100) {
                String label = Integer.toString(pieces);
                double fontScale = sideMargin * 0.7
                        / Imgproc.getTextSize(label, Imgproc.FONT_HERSHEY_DUPLEX, 1, 1, null).width;
                Imgproc.putText(face, label,
                        new Point(image.x + image.width + sideMargin * 0.15, image.y + image.height),
                        Imgproc.FONT_HERSHEY_DUPLEX, fontScale, new Scalar(90, 60, 40),
                        Math.max(1, (int) fontScale), Imgproc.LINE_AA);
            }
            Mat topArea = face.submat(box);
            try {
                applyIllumination(topArea, light, height, box.x, box.y);
            } finally {
                topArea.release();
            }
            Imgproc.warpPerspective(face, warped, top, photo.size(), Imgproc.INTER_LINEAR);
            Imgproc.warpPerspective(mask, warpedMask, top, photo.size(), Imgproc.INTER_NEAREST);
            warped.copyTo(photo, warpedMask);
        } finally {
            face.release();
            mask.release();
            warped.release();
            warpedMask.release();
            resized.release();
        }
    }

    private static void fillFace(Mat photo, List<Pixel> points, Scalar color) {
        MatOfPoint polygon = new MatOfPoint(points.stream().map(p -> new Point(p.x(), p.y())).toArray(Point[]::new));
        try {
            Imgproc.fillConvexPoly(photo, polygon, color, Imgproc.LINE_AA, 0);
        } finally {
            polygon.release();
        }
    }

    static PointLight pointLight(int width, int height, long seed) {
        Random random = new Random(seed ^ 0x4c49474854494e47L);
        return new PointLight(width * (0.18 + 0.08 * random.nextDouble()),
                height * (0.08 + 0.08 * random.nextDouble()), Math.max(width, height) * 0.8);
    }

    record PointLight(double x, double y, double height) {
        double shadowScale(double objectHeight) {
            return height / (height - objectHeight);
        }

        Point shadow(double px, double py, double objectHeight) {
            double factor = shadowScale(objectHeight);
            return new Point(x + (px - x) * factor, y + (py - y) * factor);
        }

        double irradiance(double px, double py, double z, double nx, double ny, double nz) {
            double dx = x - px, dy = y - py, dz = height - z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            return Math.max(0, nx * dx + ny * dy + nz * dz) * height * height
                    / (distance * distance * distance);
        }

        double sideBrightness(double px, double py, double z, double nx, double ny) {
            return 0.68 + 0.42 * irradiance(px, py, z, nx, ny, 0);
        }
    }

    static void applyIllumination(Mat photo, PointLight light, double elevation, int originX, int originY) {
        byte[] row = new byte[photo.cols() * 3];
        for (int y = 0; y < photo.rows(); y++) {
            photo.get(y, 0, row);
            for (int x = 0; x < photo.cols(); x++) {
                double direct = light.irradiance(x + originX + 0.5, y + originY + 0.5,
                        elevation, 0, 0, 1);
                double exposure = 1.04 + 0.22 * direct;
                double warmth = 0.016;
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

    private static void drawTable(Mat image, Rect table, double ppc) throws IOException {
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
                // The scan covers 120 cm, so it is scaled to true plank size and mirrored on wider desks.
                int side = (int) Math.round(120 * ppc);
                Imgproc.resize(texture, resized, new Size(side, side), 0, 0, Imgproc.INTER_AREA);
                int cropWidth = Math.min(side, table.width), cropHeight = Math.min(side, table.height);
                Mat crop = resized.submat(new Rect(0, (side - cropHeight) / 2, cropWidth, cropHeight));
                try {
                    Core.copyMakeBorder(crop, image, table.y, image.rows() - table.y - cropHeight,
                            table.x, image.cols() - table.x - cropWidth, Core.BORDER_REFLECT);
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

    static void drawPieceShadow(Mat scene, Mat silhouette, PointLight light) {
        drawPieceShadow(scene, silhouette, light, PIECE_HEIGHT);
    }

    static void drawPieceShadow(Mat scene, Mat silhouette, PointLight light, double thickness) {
        Mat shifted = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            double scale = light.shadowScale(thickness);
            offset.put(0, 0, scale);
            offset.put(1, 1, scale);
            offset.put(0, 2, (1 - scale) * light.x());
            offset.put(1, 2, (1 - scale) * light.y());
            Imgproc.warpAffine(silhouette, shifted, offset, scene.size(), Imgproc.INTER_LINEAR,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Core.bitwise_or(shifted, silhouette, shifted);
            darkenShadow(scene, shifted, 2.2, 0.16);
        } finally {
            shifted.release();
            offset.release();
        }
    }

    private static void darkenShadow(Mat scene, Mat mask, double sigma, double strength) {
        Mat blurred = new Mat();
        Mat shadow = new Mat();
        try {
            Imgproc.GaussianBlur(mask, blurred, new Size(0, 0), sigma);
            blurred.convertTo(blurred, CvType.CV_8U, strength);
            Core.merge(List.of(blurred, blurred, blurred), shadow);
            Core.subtract(scene, shadow, scene);
        } finally {
            blurred.release();
            shadow.release();
        }
    }

    private static void drawCardboardEdges(Mat scene, Mat silhouette) {
        Mat shifted = new Mat();
        Mat edge = new Mat();
        Mat tint = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            offset.put(1, 2, 1);
            Imgproc.warpAffine(silhouette, shifted, offset, scene.size(), Imgproc.INTER_NEAREST,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Core.subtract(shifted, silhouette, edge);
            scene.convertTo(tint, -1, 0.74, 8);
            tint.copyTo(scene, edge);
        } finally {
            shifted.release();
            edge.release();
            tint.release();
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
            int x = placement.x();
            int y = placement.y();
            Mat destination = scene.submat(new Rect(x, y, piece.cols(), piece.rows()));
            try {
                Core.extractChannel(piece, alpha, 3);
                Imgproc.cvtColor(piece, color, Imgproc.COLOR_BGRA2BGR);
                color.copyTo(destination, alpha);
                Point[] points = contour(alpha);
                outlines.add(new PieceOutline(placement.source().pieceId(), translated(points, x, y), null));
            } finally {
                piece.release();
                alpha.release();
                color.release();
                destination.release();
            }
        }
        return outlines;
    }

    private static Rect pieceBounds(Path output, Placement placement) throws IOException {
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
            return Imgproc.boundingRect(nonzero);
        } finally {
            piece.release();
            alpha.release();
            nonzero.release();
        }
    }

    /** Scatters pieces near the puzzle; returns null when they do not all fit. */
    private static List<ScenePlacement> layoutPieces(List<Placement> placements, List<Rect> bounds,
            Rect workspace, Rect board, long seed, double spread) {
        Random random = new Random(seed ^ 0x7343656e654c6179L);
        List<ScenePlacement> result = new ArrayList<>();
        for (int i = 0; i < placements.size(); i++) {
            Rect face = bounds.get(i);
            int freeX = workspace.width - face.width, freeY = workspace.height - face.height;
            if (freeX < 0 || freeY < 0) {
                return null;
            }
            ScenePlacement best = null;
            double bestScore = Double.MAX_VALUE;
            for (int attempt = 0; attempt < 1500; attempt++) {
                int faceX = workspace.x + random.nextInt(freeX + 1);
                int faceY = workspace.y + random.nextInt(freeY + 1);
                ScenePlacement candidate = new ScenePlacement(placements.get(i), faceX - face.x, faceY - face.y,
                        PIECE_CANVAS, PIECE_CANVAS, face);
                if (intersects(candidate.face(), board, 10)
                        || result.stream().anyMatch(other -> intersects(candidate.face(), other.face(), 6))) {
                    continue;
                }
                double dx = Math.max(0, Math.max(board.x - faceX - face.width, faceX - board.x - board.width));
                double dy = Math.max(0, Math.max(board.y - faceY - face.height, faceY - board.y - board.height));
                double score = Math.hypot(dx, dy) + random.nextDouble() * spread * workspace.width;
                // Tight packing also prefers one corner side so that gaps do not fragment.
                if (spread < 0.1) {
                    score += 0.05 * (faceX - workspace.x + faceY - workspace.y);
                }
                if (score < bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
            if (best == null) {
                return null;
            }
            result.add(best);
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
            List<Pixel> table, List<Pixel> tablePlane, List<List<Double>> boxTopToPhoto, int boxHeight,
            List<Pixel> boxBase) {
    }
}
