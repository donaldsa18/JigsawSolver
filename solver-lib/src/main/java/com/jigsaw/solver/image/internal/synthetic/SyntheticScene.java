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
    private static final double DESK_WIDTH_CM = 120;
    private static final double DESK_DEPTH_CM = 60;
    private static final double DESK_THICKNESS_CM = 3;
    private static final double FLOOR_DROP_CM = 75;
    private static final double PUZZLE_MAX_WIDTH_CM = 62;
    private static final double PUZZLE_MAX_DEPTH_CM = 42;
    // A standing person holding a phone, aimed at the middle of the desktop.
    private static final double CAMERA_ABOVE_DESK_CM = 85;
    private static final double CAMERA_FROM_CENTRE_CM = 55;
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
        int boxHeight = Math.max(4, (int) Math.round(4 * ppc));
        int width = table.width + 2 * PIECE_CANVAS;
        int height = table.height + 2 * PIECE_CANVAS;
        int photoWidth = (int) Math.max(640, Math.round(table.width * 1.6));
        int photoHeight = (int) Math.round(photoWidth * 9 / 16.0);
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
            drawTable(scene, table);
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
            drawPieceShadow(scene, silhouettes, light);
            drawCardboardEdges(scene, silhouettes);
            List<PieceOutline> placed = drawBoard(scene, reference, labels, missing, board);
            List<PieceOutline> loose = drawLoosePieces(scene, output, scenePlacements);
            applyIllumination(scene, light, 0, 0, 0);

            List<Point> outline = deskOutline(table, ppc);
            double thickness = DESK_THICKNESS_CM * ppc;
            Camera camera = camera(width, height, photoWidth, photoHeight, ppc, outline, thickness);
            transform = camera.transform(0);
            topTransform = camera.transform(boxHeight);
            Camera large = camera.scaled(SUPERSAMPLE);
            renderTransform = large.transform(0);
            renderTop = large.transform(boxHeight);
            render.create(photoHeight * SUPERSAMPLE, photoWidth * SUPERSAMPLE, CvType.CV_8UC3);
            drawFloor(render, large, outline, ppc, light, seed);
            drawDeskEdge(render, scene, large, outline, thickness, light);
            drawDeskTop(render, scene, outline, ppc, light, renderTransform);
            drawBox(render, reference, image, paper, scene.size(), renderTransform, renderTop, boxHeight, light);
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
        double ppc = Math.max(columns / PUZZLE_MAX_WIDTH_CM, rows / PUZZLE_MAX_DEPTH_CM);
        // Start with the largest puzzle; enlarge the desk in plane units only while pieces do not fit.
        for (int attempt = 0; attempt < 32; attempt++, ppc *= 1.08) {
            int depth = (int) Math.round(DESK_DEPTH_CM * ppc);
            Rect table = new Rect(PIECE_CANVAS, PIECE_CANVAS, 2 * depth, depth);
            int imageWidth = Math.max(1, (int) Math.round(columns * 0.36));
            int imageHeight = Math.max(1, (int) Math.round(rows * 0.36));
            int border = Math.max(4, (int) Math.round(Math.min(imageWidth, imageHeight) * 0.06));
            int inset = (int) Math.max(4, Math.round(1.5 * ppc));
            int boxInset = (int) Math.round(5 * ppc);
            Rect paper = new Rect(table.x + table.width - boxInset - imageWidth - 2 * border, table.y + boxInset,
                    imageWidth + 2 * border, imageHeight + 2 * border);
            Rect image = new Rect(paper.x + border, paper.y + border, imageWidth, imageHeight);
            Rect workspace = new Rect(table.x + inset, table.y + inset,
                    paper.x - inset - table.x - inset, table.height - 2 * inset);
            if (workspace.width < columns || workspace.height < rows || paper.y + paper.height > table.y + depth) {
                continue;
            }
            Rect board = new Rect(workspace.x + (workspace.width - columns) / 2,
                    table.y + (table.height - rows) / 2, columns, rows);
            List<ScenePlacement> pieces = layoutPieces(placements, bounds, workspace, board, seed);
            if (pieces != null) {
                return new Desk(ppc, table, board, image, paper, workspace, pieces);
            }
        }
        throw new IOException("Could not fit every loose piece on the synthetic scene desk.");
    }

    private record Desk(double pixelsPerCm, Rect table, Rect board, Rect image, Rect paper, Rect workspace,
            List<ScenePlacement> pieces) {
    }

    /** Desktop outline, clockwise, with softly rounded corners and slightly bowed sides. */
    private static List<Point> deskOutline(Rect table, double ppc) {
        double radius = 5 * ppc;
        double[][] corners = {
            {table.x + table.width - radius, table.y + radius, -90},
            {table.x + table.width - radius, table.y + table.height - radius, 0},
            {table.x + radius, table.y + table.height - radius, 90},
            {table.x + radius, table.y + radius, 180}};
        double[] bows = {1.0 * ppc, 1.6 * ppc, 1.0 * ppc, 0.8 * ppc};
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
            double bow = bows[(corner + 1) % 4];
            for (int step = 1; step < 64; step++) {
                double t = step / 64.0;
                double offset = radius + bow * Math.sin(Math.PI * t);
                points.add(new Point(current[0] + (next[0] - current[0]) * t + nx * offset,
                        current[1] + (next[1] - current[1]) * t + ny * offset));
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

    private static void drawFloor(Mat photo, Camera camera, List<Point> outline, double ppc, PointLight light,
            long seed) {
        Random random = new Random(seed ^ 0x464c4f4f52L);
        Mat noise = new Mat(photo.rows() / 4 + 1, photo.cols() / 4 + 1, CvType.CV_8UC3);
        byte[] row = new byte[noise.cols() * 3];
        for (int y = 0; y < noise.rows(); y++) {
            for (int x = 0; x < noise.cols(); x++) {
                int grain = (int) Math.round(random.nextGaussian() * 2);
                row[3 * x] = (byte) (82 + grain);
                row[3 * x + 1] = (byte) (86 + grain);
                row[3 * x + 2] = (byte) (92 + grain);
            }
            noise.put(y, 0, row);
        }
        Mat mask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Mat floor = camera.transform(-FLOOR_DROP_CM * ppc);
        try {
            Imgproc.resize(noise, photo, photo.size(), 0, 0, Imgproc.INTER_LINEAR);
            double drop = FLOOR_DROP_CM * ppc;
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
        double cameraY = camera.height() / 2.0 + camera.sinTilt() * camera.distance();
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
            int sampleX = (int) Math.max(0, Math.min(scene.cols() - 6, midX - nx * 8 - 3));
            int sampleY = (int) Math.max(0, Math.min(scene.rows() - 6, midY - ny * 8 - 3));
            Mat sample = scene.submat(new Rect(sampleX, sampleY, 6, 6));
            Scalar wood = Core.mean(sample);
            sample.release();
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

    private static Camera camera(int width, int height, int photoWidth, int photoHeight, double ppc,
            List<Point> outline, double thickness) {
        double tilt = Math.atan2(CAMERA_FROM_CENTRE_CM, CAMERA_ABOVE_DESK_CM), roll = Math.toRadians(1);
        double sinTilt = Math.sin(tilt), cosTilt = Math.cos(tilt);
        double sinRoll = Math.sin(roll), cosRoll = Math.cos(roll);
        double distance = Math.hypot(CAMERA_FROM_CENTRE_CM, CAMERA_ABOVE_DESK_CM) * ppc;
        double maxX = 0, maxY = 0;
        for (Point point : outline) {
            double x = point.x - width / 2.0, y = point.y - height / 2.0;
            for (double z : new double[] {0, -thickness}) {
                double depth = distance - sinTilt * y - cosTilt * z;
                double down = cosTilt * y - sinTilt * z;
                maxX = Math.max(maxX, Math.abs((cosRoll * x - sinRoll * down) / depth));
                maxY = Math.max(maxY, Math.abs((sinRoll * x + cosRoll * down) / depth));
            }
        }
        double focal = Math.min(photoWidth * 0.47 / maxX, photoHeight * 0.46 / maxY);
        return new Camera(width, height, photoWidth, photoHeight, focal, distance,
                sinTilt, cosTilt, sinRoll, cosRoll);
    }

    private record Camera(int width, int height, int photoWidth, int photoHeight, double focal, double distance,
            double sinTilt, double cosTilt, double sinRoll, double cosRoll) {
        Camera scaled(int factor) {
            return new Camera(width, height, photoWidth * factor, photoHeight * factor, focal * factor, distance,
                    sinTilt, cosTilt, sinRoll, cosRoll);
        }

        Mat transform(double elevation) {
            double cx = photoWidth / 2.0, cy = photoHeight / 2.0;
            double depth = distance + sinTilt * height / 2.0;
            double tx = -cosRoll * width / 2.0 + cosTilt * sinRoll * height / 2.0
                    + elevation * sinRoll * sinTilt;
            double ty = -sinRoll * width / 2.0 - cosTilt * cosRoll * height / 2.0
                    - elevation * cosRoll * sinTilt;
            double tz = depth - elevation * cosTilt;
            Mat matrix = new Mat(3, 3, CvType.CV_64F);
            matrix.put(0, 0, focal * cosRoll / depth,
                    (-focal * cosTilt * sinRoll - cx * sinTilt) / depth, (focal * tx + cx * tz) / depth,
                    focal * sinRoll / depth,
                    (focal * cosTilt * cosRoll - cy * sinTilt) / depth, (focal * ty + cy * tz) / depth,
                    0, -sinTilt / depth, tz / depth);
            return matrix;
        }
    }

    private static void drawBox(Mat photo, Mat reference, Rect image, Rect box, Size planeSize, Mat plane, Mat top,
            int height, PointLight light) {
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

    private static void drawTable(Mat image, Rect table) throws IOException {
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
                // The scan covers 120 cm, so it spans the desk width at true plank scale.
                Imgproc.resize(texture, resized, new Size(table.width, table.width), 0, 0, Imgproc.INTER_AREA);
                Mat crop = resized.submat(new Rect(0, (table.width - table.height) / 2, table.width, table.height));
                try {
                    Core.copyMakeBorder(crop, image, table.y, image.rows() - table.y - table.height,
                            table.x, image.cols() - table.x - table.width, Core.BORDER_REFLECT);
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
        Mat shifted = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            double scale = light.shadowScale(PIECE_HEIGHT);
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
            Rect workspace, Rect board, long seed) {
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
                double score = Math.hypot(dx, dy) + random.nextDouble() * 1.5 * Math.max(face.width, face.height);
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
