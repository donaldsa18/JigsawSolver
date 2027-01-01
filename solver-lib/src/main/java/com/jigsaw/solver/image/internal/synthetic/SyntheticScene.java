package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;
import com.jigsaw.solver.image.SyntheticPuzzle.Pixel;
import com.jigsaw.solver.image.SyntheticPuzzle.Placement;
import com.jigsaw.solver.image.SyntheticPuzzle.ReferenceStyle;
import com.jigsaw.solver.image.SyntheticPuzzle.SceneArrangement;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Renders a separate photograph-like scene without changing the oracle solve artifacts. */
final class SyntheticScene {
    private static final int PIECE_CANVAS = 160;
    private static final double PIECE_HEIGHT = 2.5;
    private static final int CELL_PIXELS = 64;
    private static final double CAMERA_ABOVE_DESK_CM = 105;
    private static final double CAMERA_BEHIND_EDGE_CM = 20;
    // Side of one cell of the grid used to pack loose pieces, in plane pixels.
    private static final int PACKING_CELL = 3;
    private static final int SUPERSAMPLE = 2;
    private static final Logger LOG = Logger.getLogger(SyntheticScene.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private SyntheticScene() {
    }

    static void write(Path output, Mat reference, Mat labels, Set<Integer> missing,
            List<Placement> placements, long seed, Path artwork, double megapixels,
            SceneArrangement arrangement, boolean boardPieces, ReferenceStyle referenceStyle,
            Manufacturer manufacturer, boolean preparedArtwork) throws IOException {
        if (arrangement != SceneArrangement.SPACED && placements.size() < 2) {
            throw new IOException(arrangement.cliName() + " scene arrangement requires at least two loose pieces.");
        }
        SceneBrand brand = SceneBrand.of(manufacturer);
        boolean referenceSheet = referenceStyle == ReferenceStyle.POSTER;
        int pieces = labels.rows() / CELL_PIXELS * (labels.cols() / CELL_PIXELS);
        Desk layout = arrangeDesk(output, labels, missing, placements, seed, boardPieces, brand, referenceSheet);
        int photoWidth = SceneDimensions.photoWidth(megapixels);
        int photoHeight = photoWidth / 4 * 3;
        int scale = Math.max(1, (int) Math.ceil((double) photoWidth / layout.table().width));
        Desk desk = scaled(layout, scale);
        Contact contact = null;
        ClusteredLayout clustered = null;
        if (arrangement == SceneArrangement.TOUCHING) {
            TouchingLayout touching = touchPieces(output, layout, desk, scale);
            desk = touching.desk();
            contact = touching.contact();
        }
        if (arrangement == SceneArrangement.CLUSTERED) {
            clustered = clusterPieces(output, layout, desk, scale, seed);
            desk = clustered.desk();
        }
        Rect table = desk.table();
        Rect board = desk.board();
        Rect image = desk.image();
        Rect paper = desk.paper();
        Rect workspace = desk.workspace();
        List<ScenePlacement> scenePlacements = desk.pieces();
        double ppc = desk.pixelsPerCm();
        int boxHeight = referenceSheet ? 0 : Math.max(4, (int) Math.round(desk.boxHeightCm() * ppc));
        int width = table.width + 2 * PIECE_CANVAS * scale;
        int height = table.height + 2 * PIECE_CANVAS * scale;
        Mat scene = new Mat(height, width, CvType.CV_8UC3);
        Mat silhouettes = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat sceneReference = null;
        Mat transform = null;
        Mat topTransform = null;
        Mat render = new Mat();
        Mat renderTransform = null;
        Mat renderTop = null;
        Mat photo = new Mat();
        try {
            sceneReference = sceneReference(artwork, reference.cols() * scale, reference.rows() * scale,
                    preparedArtwork);
            PointLight light = pointLight(width, height, seed);
            drawTable(scene, table, ppc, seed, SceneTextureCache::texture);
            if (referenceSheet) {
                drawBoxShadow(scene, paper, Math.max(1, (int) Math.round(0.05 * ppc)), light);
            } else {
                drawBoxShadow(scene, paper, boxHeight, light);
            }
            Mat boardSilhouettes = silhouettes.submat(board);
            Mat mask = new Mat();
            try {
                for (int id = 1; id <= labels.rows() / 64 * (labels.cols() / 64); id++) {
                    if (!missing.contains(id)) {
                        Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                        Mat largeMask = scaledMask(mask, scale);
                        try {
                            Core.bitwise_or(boardSilhouettes, largeMask, boardSilhouettes);
                        } finally {
                            largeMask.release();
                        }
                    }
                }
            } finally {
                boardSilhouettes.release();
                mask.release();
            }
            for (ScenePlacement placement : scenePlacements) {
                Mat piece = scenePiece(output, placement.source(), sceneReference, scale);
                Mat alpha = new Mat();
                Mat destination = silhouettes
                        .submat(new Rect(placement.x(), placement.y(), piece.cols(), piece.rows()));
                try {
                    Core.extractChannel(piece, alpha, 3);
                    Core.bitwise_or(destination, alpha, destination);
                } finally {
                    piece.release();
                    alpha.release();
                    destination.release();
                }
            }
            drawPieceShadow(scene, silhouettes, light, SceneDimensions.PIECE_THICKNESS * ppc, 2.2 * scale);
            drawCardboardEdges(scene, silhouettes, scale);
            Point3 eye = cameraPosition(table, ppc);
            List<PieceOutline> placed = drawBoard(scene, sceneReference, labels, missing, board, scale, light, eye,
                    seed);
            List<PieceOutline> loose = drawLoosePieces(scene, output, scenePlacements, sceneReference, scale,
                    light, eye, seed);
            applyIllumination(scene, light, 0, 0, 0);

            SceneTable.Model model = desk.model();
            List<Point> outline = deskOutline(table, ppc, model);
            double thickness = model.thicknessCm() * ppc;
            List<Point> legs = legs(table, ppc, model);
            Camera camera = camera(table, photoWidth, photoHeight, ppc, outline, paper, boxHeight, seed, model);
            transform = camera.transform(0);
            topTransform = camera.transform(boxHeight);
            int supersample = (long) photoWidth * photoHeight <= 1_500_000 ? SUPERSAMPLE : 1;
            Camera large = camera.scaled(supersample);
            renderTransform = large.transform(0);
            renderTop = large.transform(boxHeight);
            render.create(photoHeight * supersample, photoWidth * supersample, CvType.CV_8UC3);
            drawFloor(render, large, table, outline, legs, ppc, light, seed, model);
            if (model.style() == SceneTable.Style.DESK) {
                drawLegs(render, large, table, legs, ppc, light, model);
            } else {
                SceneTable.drawWoodFrame(render, large, table, legs, ppc, model, light);
            }
            drawDeskEdge(render, scene, large, outline, thickness, ppc, light, seed);
            drawDeskTop(render, scene, outline, ppc, light, renderTransform);
            if (referenceSheet) {
                SceneReferenceSheet.draw(render, sceneReference, image, paper, scene.size(), renderTransform, light,
                        seed, pieces, brand);
            } else {
                drawBox(render, sceneReference, image, paper, scene.size(), renderTransform, renderTop, boxHeight,
                        light, pieces, brand);
            }
            Imgproc.resize(render, photo, new Size(photoWidth, photoHeight), 0, 0, Imgproc.INTER_AREA);
            applyCameraResponse(photo, light);
            applyCameraPipeline(photo, seed);
            Path photoPath = output.resolve("scene.png");
            OpenCvImages.writeImage(photoPath, photo);
            SceneTruth truth = new SceneTruth(2, photoWidth, photoHeight, RunCache.fileFingerprint(photoPath),
                    project(rectangle(board), transform),
                    project(rectangle(image), topTransform), project(rectangle(workspace), transform),
                    projectOutlines(loose, transform), projectOutlines(placed, transform),
                    rectangle(board), rectangle(image), rectangle(workspace), matrix(transform),
                    project(rectangle(paper), topTransform), rectangle(paper),
                    project(rectangle(table), transform), rectangle(table), matrix(topTransform), boxHeight,
                    project(rectangle(paper), transform),
                    arrangement == SceneArrangement.SPACED ? null : arrangement,
                    contact == null ? null : List.of(contact),
                    clustered == null ? null : clustered.groups(),
                    clustered == null ? null : clustered.occlusions(),
                    manufacturer.cliName(), referenceStyle.cliName(), model);
            JSON.writeValue(output.resolve("scene-ground-truth.json").toFile(), truth);
        } finally {
            scene.release();
            silhouettes.release();
            if (sceneReference != null) {
                sceneReference.release();
            }
            photo.release();
            render.release();
            for (Mat matrix : new Mat[]{transform, topTransform, renderTransform, renderTop}) {
                if (matrix != null) {
                    matrix.release();
                }
            }
        }
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "The seeded generator is sampled for every color channel of every pixel.")
    static void applyCameraPipeline(Mat photo, long seed) throws IOException {
        Random random = new Random(seed ^ 0x43414d455241L);
        byte[] row = new byte[photo.cols() * 3];
        for (int y = 0; y < photo.rows(); y++) {
            double dy = photo.rows() == 1 ? 0 : 2.0 * y / (photo.rows() - 1) - 1;
            photo.get(y, 0, row);
            for (int x = 0; x < photo.cols(); x++) {
                double dx = photo.cols() == 1 ? 0 : 2.0 * x / (photo.cols() - 1) - 1;
                double exposure = 1 - 0.05 * (dx * dx + dy * dy);
                for (int channel = 0; channel < 3; channel++) {
                    int index = x * 3 + channel;
                    int value = (int) Math.round((row[index] & 0xff) * exposure) + random.nextInt(7) - 3;
                    row[index] = (byte) Math.max(0, Math.min(255, value));
                }
            }
            photo.put(y, 0, row);
        }
        MatOfByte encoded = new MatOfByte();
        MatOfInt parameters = new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 96);
        Mat decoded = null;
        try {
            if (!Imgcodecs.imencode(".jpg", photo, encoded, parameters)) {
                throw new IOException("Failed to encode simulated camera photo.");
            }
            decoded = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR);
            if (decoded.empty()) {
                throw new IOException("Failed to decode simulated camera photo.");
            }
            decoded.copyTo(photo);
        } finally {
            encoded.release();
            parameters.release();
            if (decoded != null) {
                decoded.release();
            }
        }
    }

    private static Desk arrangeDesk(Path output, Mat labels, Set<Integer> missing, List<Placement> placements,
            long seed, boolean boardPieces, SceneBrand brand, boolean poster)
            throws IOException {
        int columns = labels.cols();
        int rows = labels.rows();
        List<PieceShape> shapes = new ArrayList<>(placements.size());
        for (Placement placement : placements) {
            shapes.add(pieceShape(output, placement));
        }
        int total = columns / CELL_PIXELS * (rows / CELL_PIXELS);
        double ppc = CELL_PIXELS / SceneDimensions.piecePitch(total);
        SceneDimensions.Box box = brand.box(total);
        boolean portrait = rows > columns;
        Rect lid = new Rect(0, 0, (int) Math.round((portrait ? box.width() : box.length()) * ppc),
                (int) Math.round((portrait ? box.length() : box.width()) * ppc));
        int margin = (int) Math.max(4, Math.round(ppc));
        // Puzzles under 100 pieces have no retail box of this size, so their lid hugs the picture. Box and
        // poster share the paper size so the choice does not move anything else on the desk.
        if (total < 100) {
            Rect boxed = brand.imageBounds(lid, columns, rows, margin, false);
            lid = brand.paperAround(boxed.width, boxed.height, margin, false);
        }
        // The printed picture fits the lid and is always clearly smaller than the finished puzzle.
        Rect print = brand.imageBounds(lid, columns, rows, margin, poster);
        for (SceneTable.Model model : SceneTable.candidates(seed)) {
            int depth = (int) Math.round(model.depthCm() * ppc);
            Rect table = new Rect(PIECE_CANVAS, PIECE_CANVAS,
                    model.pixelWidth(ppc), depth);
            int inset = (int) Math.round(SceneDimensions.PIECE_EDGE_MARGIN * ppc);
            int boxInset = (int) Math.round(5 * ppc);
            int clearance = (int) Math.round(ppc);
            Rect paper = new Rect(table.x + table.width - boxInset - lid.width, table.y + boxInset,
                    lid.width, lid.height);
            Rect image = new Rect(paper.x + print.x, paper.y + print.y, print.width, print.height);
            Rect workspace = new Rect(table.x + inset, table.y + inset,
                    table.width - 2 * inset, table.height - 2 * inset);
            int beside = paper.x - clearance - workspace.x;
            if (beside < columns || workspace.height < rows
                    || paper.y + paper.height > table.y + table.height) {
                continue;
            }
            // Centre the puzzle on the desk unless that would push it into the box.
            Rect board = new Rect(Math.max(workspace.x, Math.min(table.x + (table.width - columns) / 2,
                    workspace.x + beside - columns)), table.y + (table.height - rows) / 2, columns, rows);
            PackingGrid grid = packingGrid(table, workspace, board, paper, box.height() * ppc, ppc);
            int gap = (int) Math.max(1, Math.round(SceneDimensions.PIECE_GAP * ppc / PACKING_CELL));
            BoardLayout boardLayout = boardPieces
                    ? layoutBoardPieces(board, labels, missing, placements, shapes, gap, seed)
                    : new BoardLayout(List.of(), placements, shapes);
            // Spread the pieces over all free space. Failing that, take the widest even spacing that fits
            // before resorting to a bigger desk.
            List<ScenePlacement> pieces = layoutPieces(
                    boardLayout.remaining(), boardLayout.remainingShapes(), grid, gap, seed, true);
            for (int spacing = gap + 3; pieces == null && spacing >= gap; spacing--) {
                pieces = layoutPieces(boardLayout.remaining(), boardLayout.remainingShapes(), grid, spacing, seed,
                        false);
            }
            if (pieces != null) {
                pieces.addAll(boardLayout.pieces());
                return new Desk(ppc, table, board, image, paper, workspace, pieces, box.height(), model);
            }
        }
        throw new IOException("The " + total + "-piece puzzle and its loose pieces do not fit at real size on a "
                + "200 x 80 cm desk; use fewer pieces or a higher completion.");
    }

    private record Desk(double pixelsPerCm, Rect table, Rect board, Rect image, Rect paper, Rect workspace,
            List<ScenePlacement> pieces, double boxHeightCm, SceneTable.Model model) {
    }

    private record Contact(String firstPieceId, String secondPieceId, Pixel firstPlanePixel,
            Pixel secondPlanePixel, int adjacentPixelPairs, int overlapPixels) {
    }

    private record TouchingLayout(Desk desk, Contact contact) {
    }

    private record NativeShape(Rect bounds, int[] left, int[] right, byte[] pixels) {
    }

    private record ContactOffset(int dx, int row, int adjacent) {
    }

    private record Occlusion(String pieceId, int drawOrder, int fullAreaPixels, int occludedPixels,
            int visiblePixels, List<String> occludingPieceIds) {
    }

    private record ClusteredLayout(Desk desk, List<List<String>> groups, List<Occlusion> occlusions) {
    }

    private record ClusterGeometry(List<NativeShape> shapes, List<Rect> bounds, int[] areas, int[] overlaps) {
    }

    /** Relocate small groups only; keep the safe desk, piece orientations and original draw order. */
    private static ClusteredLayout clusterPieces(Path output, Desk base, Desk desk, int scale, long seed)
            throws IOException {
        List<ScenePlacement> pieces = new ArrayList<>(desk.pieces());
        List<NativeShape> shapes = new ArrayList<>();
        List<Rect> bounds = new ArrayList<>();
        int[] areas = new int[pieces.size()];
        int[] overlaps = new int[pieces.size()];
        boolean[] grouped = new boolean[pieces.size()];
        PackingGrid blocked = packingGrid(base.table(), base.workspace(), base.board(), base.paper(),
                base.boxHeightCm() * base.pixelsPerCm(), base.pixelsPerCm());
        for (int i = 0; i < pieces.size(); i++) {
            NativeShape shape = nativeShape(output, pieces.get(i).source(), scale);
            shapes.add(shape);
            bounds.add(new Rect(pieces.get(i).x() + shape.bounds().x, pieces.get(i).y() + shape.bounds().y,
                    shape.bounds().width, shape.bounds().height));
            for (byte pixel : shape.pixels()) {
                areas[i] += pixel == 0 ? 0 : 1;
            }
        }
        Random random = new Random(seed ^ 0x434c554d5053L);
        ClusterGeometry geometry = new ClusterGeometry(shapes, bounds, areas, overlaps);
        List<List<String>> groups = new ArrayList<>();
        for (int first = 0; first < pieces.size(); first++) {
            if (grouped[first] || !clearOfBlocked(bounds.get(first), shapes.get(first), blocked, scale)) {
                continue;
            }
            List<Integer> group = new ArrayList<>();
            group.add(first);
            int target = clusterGroupTarget(random);
            // One mild overlap per group at most; most attachments have zero overlap.
            boolean overlapGroup = groups.size() % 3 == 0;
            for (int second = first + 1; second < pieces.size() && group.size() < target; second++) {
                if (grouped[second] || !clearOfBlocked(bounds.get(second), shapes.get(second), blocked, scale)) {
                    continue;
                }
                if (attachClusterPiece(pieces, geometry, group, second, blocked, scale, random, overlapGroup)) {
                    grouped[second] = true;
                    group.add(second);
                }
            }
            if (group.size() > 1) {
                grouped[first] = true;
                groups.add(group.stream().map(index -> pieces.get(index).source().pieceId()).toList());
            }
        }
        if (groups.isEmpty()) {
            throw new IOException("Could not place a cluster of loose pieces clear of the board and box.");
        }
        Desk result = new Desk(desk.pixelsPerCm(), desk.table(), desk.board(), desk.image(), desk.paper(),
                desk.workspace(), pieces, desk.boxHeightCm(), desk.model());
        return new ClusteredLayout(result, groups, clusterOcclusions(pieces, geometry));
    }

    private static int clusterGroupTarget(Random random) {
        return 3 + random.nextInt(2);
    }

    private static boolean attachClusterPiece(List<ScenePlacement> pieces, ClusterGeometry geometry,
            List<Integer> group, int second, PackingGrid blocked, int scale, Random random, boolean overlapGroup) {
        List<NativeShape> shapes = geometry.shapes();
        List<Rect> bounds = geometry.bounds();
        boolean attached = false;
        for (int memberIndex = 0; memberIndex < group.size() && !attached; memberIndex++) {
            int member = group.get(memberIndex);
            NativeShape anchor = shapes.get(member);
            NativeShape moving = shapes.get(second);
            Rect fixed = bounds.get(member);
            int centre = (fixed.height - moving.bounds().height) / 2;
            for (int attempt = 0; attempt < 24 && !attached; attempt++) {
                int dy = centre + (int) Math.round((random.nextDouble() - 0.5) * fixed.height);
                boolean right = random.nextBoolean();
                ContactOffset offset = right
                        ? contactOffset(anchor, moving, dy)
                        : contactOffset(moving, anchor, -dy);
                if (offset.row() < 0) {
                    continue;
                }
                int inset = overlapGroup && group.size() == 1 ? Math.max(scale, moving.bounds().width / 12) : 0;
                int dx = right ? offset.dx() - inset : -offset.dx() + inset;
                Rect candidate = new Rect(fixed.x + dx, fixed.y + dy,
                        moving.bounds().width, moving.bounds().height);
                if (!clearOfClusterOthers(candidate, bounds, group, second, scale)
                        || !boundedOverlap(candidate, moving, group, shapes, bounds,
                                geometry.areas(), geometry.overlaps(), second, inset > 0)
                        || !clearOfBlocked(candidate, moving, blocked, scale)) {
                    continue;
                }
                for (int other : group) {
                    int overlap = overlapPixels(candidate, moving, bounds.get(other), shapes.get(other));
                    geometry.overlaps()[other] += overlap;
                    geometry.overlaps()[second] += overlap;
                }
                ScenePlacement original = pieces.get(second);
                pieces.set(second, new ScenePlacement(original.source(),
                        candidate.x - moving.bounds().x, candidate.y - moving.bounds().y));
                bounds.set(second, candidate);
                attached = true;
            }
        }
        return attached;
    }

    private static List<Occlusion> clusterOcclusions(List<ScenePlacement> pieces, ClusterGeometry geometry) {
        List<NativeShape> shapes = geometry.shapes();
        List<Rect> bounds = geometry.bounds();
        int[] areas = geometry.areas();
        List<Occlusion> evidence = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            byte[] hidden = new byte[shapes.get(i).pixels().length];
            List<String> occluders = new ArrayList<>();
            Rect a = bounds.get(i);
            for (int j = i + 1; j < pieces.size(); j++) {
                if (overlapPixels(a, shapes.get(i), bounds.get(j), shapes.get(j)) == 0) {
                    continue;
                }
                occluders.add(pieces.get(j).source().pieceId());
                Rect b = bounds.get(j);
                for (int y = Math.max(a.y, b.y); y < Math.min(a.y + a.height, b.y + b.height); y++) {
                    for (int x = Math.max(a.x, b.x); x < Math.min(a.x + a.width, b.x + b.width); x++) {
                        int index = (y - a.y) * a.width + x - a.x;
                        if (shapes.get(i).pixels()[index] != 0
                                && shapes.get(j).pixels()[(y - b.y) * b.width + x - b.x] != 0) {
                            hidden[index] = 1;
                        }
                    }
                }
            }
            int count = 0;
            for (byte pixel : hidden) {
                count += pixel;
            }
            evidence.add(new Occlusion(pieces.get(i).source().pieceId(), i, areas[i], count, areas[i] - count,
                    occluders));
        }
        return evidence;
    }

    private static boolean clearOfClusterOthers(Rect candidate, List<Rect> bounds, List<Integer> group,
            int moving, int scale) {
        for (int i = 0; i < bounds.size(); i++) {
            Rect other = bounds.get(i);
            if (i != moving && !group.contains(i)
                    && candidate.x - scale < other.x + other.width && other.x < candidate.x + candidate.width + scale
                    && candidate.y - scale < other.y + other.height
                    && other.y < candidate.y + candidate.height + scale) {
                return false;
            }
        }
        return true;
    }

    private static boolean boundedOverlap(Rect candidate, NativeShape moving, List<Integer> group,
            List<NativeShape> shapes, List<Rect> bounds, int[] areas, int[] overlaps, int index, boolean allowOverlap) {
        int total = 0;
        for (int other : group) {
            int overlap = overlapPixels(candidate, moving, bounds.get(other), shapes.get(other));
            if ((!allowOverlap && overlap > 0) || overlaps[other] + overlap > areas[other] * 0.15) {
                return false;
            }
            total += overlap;
        }
        return total <= areas[index] * 0.15;
    }

    private static int overlapPixels(Rect a, NativeShape first, Rect b, NativeShape second) {
        int overlap = 0;
        for (int y = Math.max(a.y, b.y); y < Math.min(a.y + a.height, b.y + b.height); y++) {
            for (int x = Math.max(a.x, b.x); x < Math.min(a.x + a.width, b.x + b.width); x++) {
                if (first.pixels()[(y - a.y) * a.width + x - a.x] != 0
                        && second.pixels()[(y - b.y) * b.width + x - b.x] != 0) {
                    overlap++;
                }
            }
        }
        return overlap;
    }

    /** Move one loose piece to the right of another, preserving the existing safe layout elsewhere. */
    private static TouchingLayout touchPieces(Path output, Desk base, Desk desk, int scale) throws IOException {
        List<ScenePlacement> pieces = desk.pieces();
        List<Rect> bounds = new ArrayList<>();
        for (ScenePlacement piece : pieces) {
            Rect shape = scaled(pieceBounds(output, piece.source()), scale);
            bounds.add(new Rect(piece.x() + shape.x, piece.y() + shape.y, shape.width, shape.height));
        }
        PackingGrid blocked = packingGrid(base.table(), base.workspace(), base.board(), base.paper(),
                base.boxHeightCm() * base.pixelsPerCm(), base.pixelsPerCm());
        int limit = Math.min(pieces.size(), 12);
        NativeShape[] shapes = new NativeShape[limit];
        for (int first = 0; first < limit; first++) {
            if (shapes[first] == null) {
                shapes[first] = nativeShape(output, pieces.get(first).source(), scale);
            }
            NativeShape anchor = shapes[first];
            for (int second = 0; second < limit; second++) {
                if (first == second) {
                    continue;
                }
                if (shapes[second] == null) {
                    shapes[second] = nativeShape(output, pieces.get(second).source(), scale);
                }
                NativeShape moving = shapes[second];
                ScenePlacement anchorPlacement = pieces.get(first);
                Rect fixed = new Rect(anchorPlacement.x() + anchor.bounds().x,
                        anchorPlacement.y() + anchor.bounds().y, anchor.bounds().width, anchor.bounds().height);
                int centre = (anchor.bounds().height - moving.bounds().height) / 2;
                int range = anchor.bounds().height + moving.bounds().height;
                for (int step = 0; step <= range * 2; step++) {
                    int dy = centre + (step % 2 == 0 ? step / 2 : -(step + 1) / 2);
                    if (dy <= -moving.bounds().height || dy >= anchor.bounds().height) {
                        continue;
                    }
                    ContactOffset offset = contactOffset(anchor, moving, dy);
                    if (offset.row() < 0 || offset.adjacent() < scale) {
                        continue;
                    }
                    Rect candidate = new Rect(fixed.x + offset.dx(), fixed.y + dy,
                            moving.bounds().width, moving.bounds().height);
                    if (clearOfOtherPieces(candidate, bounds, first, second, scale)
                            && clearOfBlocked(candidate, moving, blocked, scale)) {
                        List<ScenePlacement> relocated = new ArrayList<>(pieces);
                        ScenePlacement original = pieces.get(second);
                        relocated.set(second, new ScenePlacement(original.source(),
                                candidate.x - moving.bounds().x, candidate.y - moving.bounds().y));
                        Pixel a = new Pixel(fixed.x + anchor.right()[offset.row()], fixed.y + offset.row());
                        Contact contact = new Contact(pieces.get(first).source().pieceId(), original.source().pieceId(),
                                a, new Pixel(a.x() + 1, a.y()), offset.adjacent(), 0);
                        return new TouchingLayout(new Desk(desk.pixelsPerCm(), desk.table(), desk.board(), desk.image(),
                                desk.paper(), desk.workspace(), relocated, desk.boxHeightCm(), desk.model()), contact);
                    }
                }
            }
        }
        throw new IOException("Could not place two loose pieces in silhouette contact without overlap on the desk.");
    }

    private static ContactOffset contactOffset(NativeShape anchor, NativeShape moving, int dy) {
        int dx = Integer.MIN_VALUE;
        int contactRow = -1;
        int adjacent = 0;
        for (int y = Math.max(0, dy); y < Math.min(anchor.bounds().height, dy + moving.bounds().height); y++) {
            int by = y - dy;
            if (anchor.right()[y] < 0 || moving.left()[by] < 0) {
                continue;
            }
            int distance = anchor.right()[y] - moving.left()[by] + 1;
            if (distance > dx) {
                dx = distance;
                contactRow = y;
                adjacent = 1;
            } else if (distance == dx) {
                adjacent++;
            }
        }
        return new ContactOffset(dx, contactRow, adjacent);
    }

    private static NativeShape nativeShape(Path output, Placement placement, int scale) throws IOException {
        Mat piece = readPiece(output, placement);
        Mat alpha = new Mat();
        Mat large = null;
        Mat nonzero = new Mat();
        try {
            Core.extractChannel(piece, alpha, 3);
            large = scaledMask(alpha, scale);
            Core.findNonZero(large, nonzero);
            Rect bounds = Imgproc.boundingRect(nonzero);
            Mat crop = large.submat(bounds);
            try {
                byte[] pixels = new byte[bounds.width * bounds.height];
                crop.get(0, 0, pixels);
                int[] left = new int[bounds.height];
                int[] right = new int[bounds.height];
                java.util.Arrays.fill(left, -1);
                java.util.Arrays.fill(right, -1);
                for (int y = 0; y < bounds.height; y++) {
                    for (int x = 0; x < bounds.width; x++) {
                        if (pixels[y * bounds.width + x] != 0) {
                            if (left[y] < 0) {
                                left[y] = x;
                            }
                            right[y] = x;
                        }
                    }
                }
                return new NativeShape(bounds, left, right, pixels);
            } finally {
                crop.release();
            }
        } finally {
            piece.release();
            alpha.release();
            nonzero.release();
            if (large != null) {
                large.release();
            }
        }
    }

    private static boolean clearOfOtherPieces(Rect candidate, List<Rect> bounds, int first, int second, int scale) {
        Rect expanded = new Rect(candidate.x - scale, candidate.y - scale,
                candidate.width + 2 * scale, candidate.height + 2 * scale);
        for (int i = 0; i < bounds.size(); i++) {
            if (i != first && i != second) {
                Rect other = bounds.get(i);
                if (expanded.x < other.x + other.width && other.x < expanded.x + expanded.width
                        && expanded.y < other.y + other.height && other.y < expanded.y + expanded.height) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean clearOfBlocked(Rect candidate, NativeShape shape, PackingGrid blocked, int scale) {
        int cell = PACKING_CELL * scale;
        int originX = blocked.workspace().x * scale;
        int originY = blocked.workspace().y * scale;
        for (int y = 0; y < candidate.height; y++) {
            for (int x = 0; x < candidate.width; x++) {
                if (shape.pixels()[y * candidate.width + x] == 0) {
                    continue;
                }
                int gx = Math.floorDiv(candidate.x + x - originX, cell);
                int gy = Math.floorDiv(candidate.y + y - originY, cell);
                if (gx < 0 || gy < 0 || gx >= blocked.columns() || gy >= blocked.rows()
                        || (blocked.occupied()[gy][gx >> 6] & (1L << (gx & 63))) != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Desk scaled(Desk desk, int scale) {
        return new Desk(desk.pixelsPerCm() * scale, scaled(desk.table(), scale), scaled(desk.board(), scale),
                scaled(desk.image(), scale), scaled(desk.paper(), scale), scaled(desk.workspace(), scale),
                desk.pieces().stream().map(piece -> new ScenePlacement(piece.source(), piece.x() * scale,
                        piece.y() * scale)).toList(),
                desk.boxHeightCm(), desk.model());
    }

    private static Rect scaled(Rect rect, int scale) {
        return new Rect(rect.x * scale, rect.y * scale, rect.width * scale, rect.height * scale);
    }

    /** Desktop outline, clockwise: straight sides joined by rounded corners. */
    private static List<Point> deskOutline(Rect table, double ppc, SceneTable.Model model) {
        double radius = model.cornerRadiusCm() * ppc;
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
            double nx = Math.cos(angle);
            double ny = Math.sin(angle);
            // Short segments let the side faces be shaded and coloured along the edge.
            for (int step = 1; step < 64; step++) {
                double t = step / 64.0;
                points.add(new Point(current[0] + (next[0] - current[0]) * t + nx * radius,
                        current[1] + (next[1] - current[1]) * t + ny * radius));
            }
        }
        return points;
    }

    static Point[] projectPoints(List<Point> points, Mat transform) {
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

    /** Leg centres in plane pixels, far pair first so that nearer legs are drawn over them. */
    static List<Point> legs(Rect table, double ppc, SceneTable.Model model) {
        double inset = model.legInsetCm() * ppc;
        double left = table.x + inset;
        double right = table.x + table.width - inset;
        double far = table.y + inset;
        double near = table.y + table.height - inset;
        return List.of(new Point(left, far), new Point(right, far), new Point(left, near), new Point(right, near));
    }

    /** A leg as an upright cylinder on screen: where it meets the desk, the floor, and its size there. */
    record LegShape(Point top, Point foot, double halfWidth, double capHeight) {
    }

    static LegShape legShape(Camera camera, Rect table, Point leg, double ppc, SceneTable.Model model) {
        Mat upper = camera.transform(-model.thicknessCm() * ppc);
        Mat lower = camera.transform(-model.heightCm() * ppc);
        try {
            Point side = new Point(leg.x + model.legWidthCm() * ppc / 2, leg.y);
            Point[] top = projectPoints(List.of(leg, side), upper);
            double halfWidth = Math.hypot(top[1].x - top[0].x, top[1].y - top[0].y);
            return new LegShape(top[0], projectPoints(List.of(SceneTable.foot(leg, table, ppc, model)), lower)[0],
                    halfWidth,
                    halfWidth * Math.sin(camera.pitch()));
        } finally {
            upper.release();
            lower.release();
        }
    }

    /** Round steel legs, shaded in vertical strips. */
    private static void drawLegs(Mat photo, Camera camera, Rect table, List<Point> legs, double ppc, PointLight light,
            SceneTable.Model model) {
        for (Point leg : legs) {
            LegShape shape = legShape(camera, table, leg, ppc, model);
            double toEye = Math.atan2(camera.eyeY() - leg.y, camera.eyeX() - leg.x);
            double toLight = Math.atan2(light.y() - leg.y, light.x() - leg.x);
            for (int i = 0; i < 16; i++) {
                double left = i * Math.PI / 16 - Math.PI / 2;
                double right = left + Math.PI / 16;
                double angle = toEye - (left + right) / 2;
                double sheen = Math.pow(Math.max(0, Math.cos(angle - (toEye + toLight) / 2)), 12);
                double tone = 30 + 14 * Math.max(0, Math.cos(angle - toLight)) + 55 * sheen;
                double x0 = shape.halfWidth() * Math.sin(left);
                double x1 = shape.halfWidth() * Math.sin(right);
                MatOfPoint strip = new MatOfPoint(
                        new Point(shape.top().x + x0, shape.top().y),
                        new Point(shape.top().x + x1, shape.top().y),
                        new Point(shape.foot().x + x1, shape.foot().y + shape.capHeight() * Math.cos(right)),
                        new Point(shape.foot().x + x0, shape.foot().y + shape.capHeight() * Math.cos(left)));
                try {
                    Imgproc.fillConvexPoly(photo, strip, new Scalar(tone, tone, tone + 1), Imgproc.LINE_AA, 0);
                } finally {
                    strip.release();
                }
            }
        }
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    private static void drawFloor(Mat photo, Camera camera, Rect table, List<Point> outline, List<Point> legs,
            double ppc,
            PointLight light, long seed, SceneTable.Model model) {
        Mat mask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Mat floor = camera.transform(-model.heightCm() * ppc);
        Mat baseboard = camera.transform((-model.heightCm() + 8) * ppc);
        try {
            double wallY = outline.stream().mapToDouble(p -> p.y).min().orElse(0) - 45 * ppc;
            Point wall = new Point(camera.eyeX(), wallY);
            double wallBottom = projectPoints(List.of(wall), floor)[0].y;
            double baseboardTop = projectPoints(List.of(wall), baseboard)[0].y;
            SceneRoom.render(photo, floor, ppc, seed, wallBottom, baseboardTop);
            shadeFloor(photo, floor, model.heightCm() * ppc, light);
            double drop = model.heightCm() * ppc;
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
            for (Point leg : legs) {
                LegShape shape = legShape(camera, table, leg, ppc, model);
                double footScale = model.footWidthCm() / model.legWidthCm();
                Imgproc.ellipse(mask, shape.foot(),
                        new Size(shape.halfWidth() * footScale * 1.6, shape.capHeight() * footScale * 1.6),
                        0, 0, 360, new Scalar(255), Imgproc.FILLED);
            }
            darkenShadow(photo, mask, photo.cols() * 0.003, 0.2);
        } finally {
            mask.release();
            floor.release();
            baseboard.release();
        }
    }

    /** Shade the floor in world coordinates, not screen coordinates, so it follows the room light. */
    static void shadeFloor(Mat photo, Mat floorTransform, double drop, PointLight light) {
        Mat inverse = new Mat();
        try {
            Core.invert(floorTransform, inverse);
            double[] m = new double[9];
            inverse.get(0, 0, m);
            byte[] row = new byte[photo.cols() * 3];
            for (int y = 0; y < photo.rows(); y++) {
                photo.get(y, 0, row);
                for (int x = 0; x < photo.cols(); x++) {
                    double w = m[6] * x + m[7] * y + m[8];
                    double direct = 0;
                    if (w > 1e-9) {
                        double px = (m[0] * x + m[1] * y + m[2]) / w;
                        double py = (m[3] * x + m[4] * y + m[5]) / w;
                        direct = light.irradiance(px, py, -drop, 0, 0, 1);
                    }
                    double factor = Math.min(1.03, 0.90 + 0.35 * direct);
                    for (int c = 3 * x; c < 3 * x + 3; c++) {
                        row[c] = (byte) Math.min(255, Math.round((row[c] & 0xff) * factor));
                    }
                }
                photo.put(y, 0, row);
            }
        } finally {
            inverse.release();
        }
    }

    /** The visible rounded side of the desktop, coloured from the wood at each point of the rim. */
    private static void drawDeskEdge(Mat photo, Mat scene, Camera camera, List<Point> outline, double thickness,
            double ppc, PointLight light, long seed) {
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
        double cameraX = camera.eyeX();
        double cameraY = camera.eyeY();
        // One average wood colour: sampling per segment left visible bands along the edge.
        Mat top = scene.submat(boundingBox(outline));
        Scalar wood = Core.mean(top);
        top.release();
        for (int i = 0; i < outline.size(); i++) {
            int j = (i + 1) % outline.size();
            Point a = outline.get(i);
            Point b = outline.get(j);
            double length = Math.hypot(b.x - a.x, b.y - a.y);
            if (length == 0) {
                continue;
            }
            double nx = (b.y - a.y) / length;
            double ny = -(b.x - a.x) / length;
            double midX = (a.x + b.x) / 2;
            double midY = (a.y + b.y) / 2;
            if (nx * (cameraX - midX) + ny * (cameraY - midY) <= 0) {
                continue;
            }
            double shade = light.sideBrightness(midX, midY, 0, nx, ny) * edgeFinish(midX, midY, ppc, seed);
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

    static double edgeFinish(double x, double y, double ppc, long seed) {
        double phase = (seed & 0xffff) * 0.137;
        return 1 + 0.022 * Math.sin(x / (19 * ppc) + y / (31 * ppc) + phase)
                + 0.012 * Math.sin(x / (8 * ppc) - y / (23 * ppc) + phase * 1.7);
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
        byte[] below = new byte[destination.cols() * 3];
        byte[] above = new byte[destination.cols() * 3];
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
            float[] above = new float[scene.cols()];
            float[] row = new float[scene.cols()];
            float[] below = new float[scene.cols()];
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
                    double gx = row[x + 1] - row[x - 1];
                    double gy = below[x] - above[x];
                    double length = Math.max(1e-6, Math.hypot(gx, gy));
                    double lx = light.x() - x;
                    double ly = light.y() - y;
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
        Mat footprint = Mat.zeros(scene.size(), CvType.CV_8UC1);
        try {
            List<Pixel> base = rectangle(box);
            Point[] foot = new Point[4];
            Point[] projected = new Point[4];
            for (int i = 0; i < 4; i++) {
                foot[i] = new Point(base.get(i).x(), base.get(i).y());
                projected[i] = light.shadow(foot[i].x, foot[i].y, height);
            }
            fillMask(footprint, foot);
            footprint.copyTo(mask);
            fillMask(mask, projected);
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                fillMask(mask, new Point[]{foot[i], foot[j], projected[j], projected[i]});
            }
            double sigma = Math.max(2, height * 0.15);
            darkenShadow(scene, mask, sigma, 0.20);
            darkenShadow(scene, footprint, Math.max(1, sigma / 3), 0.25, true);
        } finally {
            mask.release();
            footprint.release();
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
     * A phone held by someone standing just behind the near edge and tilted down at the desk, framed so that
     * the whole desktop is in the photo.
     */
    static Camera camera(Rect table, int photoWidth, int photoHeight, double ppc, List<Point> outline,
            Rect box, int boxHeight, long seed) {
        return camera(table, photoWidth, photoHeight, ppc, outline, box, boxHeight, seed,
                SceneDimensions.DESK_THICKNESS * ppc, List.of());
    }

    static Camera camera(Rect table, int photoWidth, int photoHeight, double ppc, List<Point> outline,
            Rect box, int boxHeight, long seed, SceneTable.Model model) {
        List<Point3> feet = legs(table, ppc, model).stream()
                .map(leg -> {
                    Point foot = SceneTable.foot(leg, table, ppc, model);
                    return new Point3(foot.x, foot.y, -model.heightCm() * ppc);
                }).toList();
        return camera(table, photoWidth, photoHeight, ppc, outline, box, boxHeight, seed,
                model.thicknessCm() * ppc, feet);
    }

    private static Camera camera(Rect table, int photoWidth, int photoHeight, double ppc, List<Point> outline,
            Rect box, int boxHeight, long seed, double thickness, List<Point3> feet) {
        Point3 eye = cameraPosition(table, ppc);
        double pitch = pitch(table, ppc);
        double roll = Math.toRadians(1.5 * Math.sin(seed * 0.754877666));
        Camera unit = new Camera(photoWidth, photoHeight, 1, 0, eye.x, eye.y, eye.z, pitch, roll);
        List<double[]> extremes = new ArrayList<>();
        for (Point point : outline) {
            extremes.add(unit.view(point.x, point.y, 0));
            extremes.add(unit.view(point.x, point.y, -thickness));
        }
        for (Pixel corner : rectangle(box)) {
            extremes.add(unit.view(corner.x(), corner.y(), boxHeight));
        }
        for (Point3 foot : feet) {
            extremes.add(unit.view(foot.x, foot.y, foot.z));
        }
        double maxX = 0;
        double minY = Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (double[] view : extremes) {
            maxX = Math.max(maxX, Math.abs(view[0] / view[2]));
            minY = Math.min(minY, view[1] / view[2]);
            maxY = Math.max(maxY, view[1] / view[2]);
        }
        double focal = Math.min(photoWidth * 0.485 / maxX, photoHeight * 0.85 / (maxY - minY));
        // Leave room above the desk, as in the repository's standing-view photographs.
        double frameCentreY = Math.min(photoHeight * 0.61,
                photoHeight * 0.985 - focal * (maxY - minY) / 2);
        double centreY = frameCentreY - focal * (maxY + minY) / 2;
        return new Camera(photoWidth, photoHeight, focal, centreY, eye.x, eye.y, eye.z, pitch, roll);
    }

    /** Halfway between the angles down to the near and far desk edges. */
    private static double pitch(Rect table, double ppc) {
        double behind = CAMERA_BEHIND_EDGE_CM * ppc;
        double height = CAMERA_ABOVE_DESK_CM * ppc;
        return (Math.atan2(height, behind) + Math.atan2(height, behind + table.height)) / 2;
    }

    private static Point3 cameraPosition(Rect table, double ppc) {
        return new Point3(table.x + table.width / 2.0, table.y + table.height + CAMERA_BEHIND_EDGE_CM * ppc,
                CAMERA_ABOVE_DESK_CM * ppc);
    }

    /** Pinhole camera looking towards decreasing plane y, pitched down by {@code pitch} radians. */
    record Camera(int photoWidth, int photoHeight, double focal, double centreY,
            double eyeX, double eyeY, double eyeZ, double pitch, double roll) {
        Camera scaled(int factor) {
            return new Camera(photoWidth * factor, photoHeight * factor, focal * factor, centreY * factor,
                    eyeX, eyeY, eyeZ, pitch, roll);
        }

        /** Right, down and forward distances in a rolled pinhole camera. */
        double[] view(double x, double y, double elevation) {
            double sin = Math.sin(pitch);
            double cos = Math.cos(pitch);
            double right = x - eyeX;
            double down = sin * (y - eyeY) + cos * (eyeZ - elevation);
            return new double[]{Math.cos(roll) * right - Math.sin(roll) * down,
                    Math.sin(roll) * right + Math.cos(roll) * down,
                    -cos * (y - eyeY) + sin * (eyeZ - elevation)};
        }

        /** The desktop point that a point at {@code elevation} covers in the photo. */
        Point hiddenPoint(double x, double y, double elevation) {
            double factor = eyeZ / (eyeZ - elevation);
            return new Point(eyeX + (x - eyeX) * factor, eyeY + (y - eyeY) * factor);
        }

        /** Homography from the horizontal plane at {@code elevation} to the photo. */
        Mat transform(double elevation) {
            double sin = Math.sin(pitch);
            double cos = Math.cos(pitch);
            double cx = photoWidth / 2.0;
            double offset = cos * eyeY + sin * (eyeZ - elevation);
            Mat matrix = new Mat(3, 3, CvType.CV_64F);
            matrix.put(0, 0,
                    focal / offset, -cx * cos / offset, (cx * offset - focal * eyeX) / offset,
                    0, (focal * sin - centreY * cos) / offset,
                    (focal * (cos * (eyeZ - elevation) - sin * eyeY) + centreY * offset) / offset,
                    0, -cos / offset, 1);
            double[] values = new double[9];
            matrix.get(0, 0, values);
            double cr = Math.cos(roll);
            double sr = Math.sin(roll);
            for (int column = 0; column < 3; column++) {
                double right = values[column] - cx * values[column + 6];
                double down = values[column + 3] - centreY * values[column + 6];
                values[column] = cr * right - sr * down + cx * values[column + 6];
                values[column + 3] = sr * right + cr * down + centreY * values[column + 6];
            }
            matrix.put(0, 0, values);
            return matrix;
        }
    }

    private static void drawBox(Mat photo, Mat reference, Rect image, Rect box, Size planeSize, Mat plane, Mat top,
            int height, PointLight light, int pieces, SceneBrand brand) {
        List<Pixel> bottomCorners = project(rectangle(box), plane);
        List<Pixel> topCorners = project(rectangle(box), top);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            Pixel a = topCorners.get(i);
            Pixel b = topCorners.get(j);
            Pixel base = bottomCorners.get(i);
            long cross = (long) (b.x() - a.x()) * (base.y() - a.y())
                    - (long) (b.y() - a.y()) * (base.x() - a.x());
            if (cross < 0) {
                double faceX = box.x + (i == 1 ? box.width : i == 3 ? 0 : box.width / 2.0);
                double faceY = box.y + (i == 2 ? box.height : i == 0 ? 0 : box.height / 2.0);
                double nx = i == 1 ? 1 : i == 3 ? -1 : 0;
                double ny = i == 2 ? 1 : i == 0 ? -1 : 0;
                double shade = light.sideBrightness(faceX, faceY, height / 2.0, nx, ny);
                Pixel end = bottomCorners.get(j);
                SceneBoxPrint.side(photo, new Point[]{new Point(a.x(), a.y()), new Point(b.x(), b.y()),
                        new Point(end.x(), end.y()), new Point(base.x(), base.y())},
                        new Size(i % 2 == 0 ? box.width : box.height, height), reference, pieces, shade, brand);
            }
        }
        Mat face = new Mat(planeSize, CvType.CV_8UC3, Scalar.all(0));
        Mat mask = Mat.zeros(planeSize, CvType.CV_8UC1);
        Mat warped = new Mat();
        Mat warpedMask = new Mat();
        try {
            Imgproc.rectangle(mask, box, new Scalar(255), Imgproc.FILLED);
            Mat area = face.submat(box);
            try {
                SceneBoxPrint.lid(area, reference,
                        new Rect(image.x - box.x, image.y - box.y, image.width, image.height), pieces, brand);
            } finally {
                area.release();
            }
            Mat topArea = face.submat(box);
            try {
                applyIllumination(topArea, light, height, box.x, box.y);
                shadeBoxLid(topArea, box, image);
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
        }
    }

    /**
     * Suggest shallow folds through shading rather than displaced geometry: the printed rectangle and its
     * saved top-plane homography therefore remain exact. The pattern is evaluated in lid coordinates before
     * projection so the paper and ink follow the same camera as the artwork.
     */
    private static void shadeBoxLid(Mat lid, Rect box, Rect image) {
        byte[] row = new byte[lid.cols() * 3];
        for (int y = 0; y < lid.rows(); y++) {
            lid.get(y, 0, row);
            double v = (y + 0.5) / lid.rows();
            for (int x = 0; x < lid.cols(); x++) {
                double u = (x + 0.5) / lid.cols();
                double fold = (v - 0.32 - 0.13 * u) / 0.055;
                double ripple = 0.024 * Math.sin(2 * Math.PI * (1.7 * u + 2.2 * v));
                double crease = 0.065 * fold * Math.exp(-fold * fold);
                boolean printed = x + box.x >= image.x && x + box.x < image.x + image.width
                        && y + box.y >= image.y && y + box.y < image.y + image.height;
                double grain = (printed ? 0.009 : 0.014) * Math.sin(x * 1.7 + y * 2.9);
                double factor = 1 + ripple + crease + grain;
                for (int c = 3 * x; c < 3 * x + 3; c++) {
                    row[c] = (byte) Math.max(0, Math.min(255, Math.round((row[c] & 0xff) * factor)));
                }
            }
            lid.put(y, 0, row);
        }
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "The seeded generator supplies deterministic light coordinates.")
    static PointLight pointLight(int width, int height, long seed) {
        Random random = new Random(seed ^ 0x4c49474854494e47L);
        return new PointLight(width * (0.18 + 0.08 * random.nextDouble()),
                height * (0.08 + 0.08 * random.nextDouble()), Math.max(width, height) * 0.8,
                Math.max(width, height) * 0.28, 0.9 + 0.2 * random.nextDouble(),
                (random.nextDouble() - 0.5) * 0.14);
    }

    record PointLight(double x, double y, double height, double radius, double exposure, double whiteBalance) {
        PointLight(double x, double y, double height) {
            this(x, y, height, 0, 1, 0);
        }

        double shadowScale(double objectHeight) {
            return height / (height - objectHeight);
        }

        Point shadow(double px, double py, double objectHeight) {
            double factor = shadowScale(objectHeight);
            return new Point(x + (px - x) * factor, y + (py - y) * factor);
        }

        double irradiance(double px, double py, double z, double nx, double ny, double nz) {
            return irradianceFrom(x, y, px, py, z, nx, ny, nz);
        }

        private double irradianceFrom(double lx, double ly, double px, double py, double z,
                double nx, double ny, double nz) {
            double dx = lx - px;
            double dy = ly - py;
            double dz = height - z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            return Math.max(0, nx * dx + ny * dy + nz * dz) * height * height
                    / (distance * distance * distance);
        }

        double softIrradiance(double px, double py, double z, double nx, double ny, double nz) {
            double direct = 0.5 * irradiance(px, py, z, nx, ny, nz);
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    direct += 0.125 * irradianceFrom(x + sx * radius, y + sy * radius, px, py, z, nx, ny, nz);
                }
            }
            return direct;
        }

        double sideBrightness(double px, double py, double z, double nx, double ny) {
            return 0.68 + 0.42 * softIrradiance(px, py, z, nx, ny, 0);
        }
    }

    static void applyIllumination(Mat photo, PointLight light, double elevation, int originX, int originY) {
        byte[] row = new byte[photo.cols() * 3];
        for (int y = 0; y < photo.rows(); y++) {
            photo.get(y, 0, row);
            for (int x = 0; x < photo.cols(); x++) {
                double direct = light.softIrradiance(x + originX + 0.5, y + originY + 0.5,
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

    static void applyCameraResponse(Mat photo, PointLight light) {
        byte[] row = new byte[photo.cols() * 3];
        for (int y = 0; y < photo.rows(); y++) {
            photo.get(y, 0, row);
            for (int x = 0; x < row.length; x += 3) {
                row[x] = adjustChannel(row[x], light.exposure() * (1 - light.whiteBalance()));
                row[x + 1] = adjustChannel(row[x + 1], light.exposure());
                row[x + 2] = adjustChannel(row[x + 2], light.exposure() * (1 + light.whiteBalance()));
            }
            photo.put(y, 0, row);
        }
    }

    private static byte adjustChannel(byte value, double factor) {
        double input = value & 0xff;
        return (byte) Math.round(input + input * (1 - input / 255.0) * (factor - 1));
    }

    private static byte scaleChannel(byte value, double factor) {
        double input = value & 0xff;
        double headroom = 1 - input / 255.0;
        return (byte) Math.round(input + input * headroom * (factor - 1 + 0.14 * headroom));
    }

    @FunctionalInterface
    interface TextureSource {
        Path resolve(SceneTextureCache.Texture texture) throws IOException;
    }

    static void drawTable(Mat image, Rect table, double ppc, long seed, TextureSource source) throws IOException {
        SceneTextureCache.Texture selected = SceneTextureCache.select(seed);
        Path texturePath = source.resolve(selected);
        Mat texture = Imgcodecs.imread(texturePath.toString(), Imgcodecs.IMREAD_COLOR);
        Mat resized = new Mat();
        try {
            if (texture.empty()) {
                throw new IOException("Cached scene table texture could not be decoded: " + texturePath);
            }
            // Scale each scan to its physical size and mirror it to fill larger desks.
            int side = (int) Math.round(selected.widthCm() * ppc);
            Imgproc.resize(texture, resized, new Size(side, side), 0, 0, Imgproc.INTER_AREA);
            int cropWidth = Math.min(side, table.width);
            int cropHeight = Math.min(side, table.height);
            Mat crop = resized.submat(new Rect(0, (side - cropHeight) / 2, cropWidth, cropHeight));
            try {
                Core.copyMakeBorder(crop, image, table.y, image.rows() - table.y - cropHeight,
                        table.x, image.cols() - table.x - cropWidth, Core.BORDER_REFLECT);
            } finally {
                crop.release();
            }
            addTableMicrodetail(image, table, ppc, seed);
        } finally {
            texture.release();
            resized.release();
        }
    }

    private static void addTableMicrodetail(Mat image, Rect table, double ppc, long seed) {
        byte[] row = new byte[table.width * 3];
        double highlightPhase = noise(seed, 1, 0) * Math.PI;
        for (int y = 0; y < table.height; y++) {
            double cy = y / ppc;
            image.get(table.y + y, table.x, row);
            for (int x = 0; x < table.width; x++) {
                double cx = x / ppc;
                double grainPosition = (cy + 0.05 * Math.sin(cx * 0.25)) / 0.32;
                int grainIndex = (int) Math.floor(grainPosition);
                double fraction = grainPosition - grainIndex;
                fraction = fraction * fraction * (3 - 2 * fraction);
                double grain = noise(seed, 0, grainIndex) * (1 - fraction)
                        + noise(seed, 0, grainIndex + 1) * fraction;
                double highlight = Math.sin(cy * 2.4 + 0.3 * Math.sin(cx * 0.18)
                        + highlightPhase);
                int cellX = (int) Math.floor(cx / 1.2);
                int cellY = (int) Math.floor(cy / 1.2);
                double feature = noise(seed, cellX, cellY);
                double centerX = 0.5 + 0.1 * noise(seed ^ 0x504f524558L, cellX, cellY);
                double centerY = 0.5 + 0.25 * noise(seed ^ 0x504f524559L, cellX, cellY);
                double dx = (cx / 1.2 - cellX - centerX) / (feature > 0.65 ? 0.34 : 0.1);
                double dy = (cy / 1.2 - cellY - centerY) / (feature > 0.65 ? 0.035 : 0.08);
                double pore = Math.max(0, 1 - dx * dx - dy * dy);
                double detail = 6 * grain + 2.5 * highlight - 8 * pore;
                for (int channel = 0; channel < 3; channel++) {
                    int offset = x * 3 + channel;
                    int value = row[offset] & 0xff;
                    double headroom = 4.0 * value * (255 - value) / (255.0 * 255);
                    row[offset] = (byte) Math.max(0, Math.min(255, Math.round(value + detail * headroom)));
                }
            }
            image.put(table.y + y, table.x, row);
        }
    }

    private static double noise(long seed, int x, int y) {
        long value = seed ^ (0x9e3779b97f4a7c15L * x) ^ (0xc2b2ae3d27d4eb4fL * y);
        value ^= value >>> 30;
        value *= 0xbf58476d1ce4e5b9L;
        value ^= value >>> 27;
        value *= 0x94d049bb133111ebL;
        value ^= value >>> 31;
        return (value >>> 11) * 0x1.0p-52 - 1;
    }

    static void drawPieceShadow(Mat scene, Mat silhouette, PointLight light) {
        drawPieceShadow(scene, silhouette, light, PIECE_HEIGHT);
    }

    static void drawPieceShadow(Mat scene, Mat silhouette, PointLight light, double thickness) {
        drawPieceShadow(scene, silhouette, light, thickness, 2.2);
    }

    private static void drawPieceShadow(Mat scene, Mat silhouette, PointLight light, double thickness, double sigma) {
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
            darkenShadow(scene, shifted, sigma, 0.16);
            darkenShadow(scene, silhouette, sigma / 3, 0.32, true);
        } finally {
            shifted.release();
            offset.release();
        }
    }

    private static void darkenShadow(Mat scene, Mat mask, double sigma, double strength) {
        darkenShadow(scene, mask, sigma, strength, false);
    }

    private static void darkenShadow(Mat scene, Mat mask, double sigma, double strength, boolean outsideOnly) {
        Mat blurred = new Mat();
        Mat shadow = new Mat();
        try {
            Imgproc.GaussianBlur(mask, blurred, new Size(0, 0), sigma);
            if (outsideOnly) {
                blurred.setTo(Scalar.all(0), mask);
            }
            blurred.convertTo(blurred, CvType.CV_8U, strength);
            Core.bitwise_not(blurred, blurred);
            Core.merge(List.of(blurred, blurred, blurred), shadow);
            Core.multiply(scene, shadow, scene, 1.0 / 255);
        } finally {
            blurred.release();
            shadow.release();
        }
    }

    private static void drawCardboardEdges(Mat scene, Mat silhouette, int scale) {
        Mat shifted = new Mat();
        Mat edge = new Mat();
        Mat offset = Mat.eye(2, 3, CvType.CV_64F);
        try {
            offset.put(1, 2, scale);
            Imgproc.warpAffine(silhouette, shifted, offset, scene.size(), Imgproc.INTER_NEAREST,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Core.subtract(shifted, silhouette, edge);
            textureCardboardEdges(scene, edge);
        } finally {
            shifted.release();
            edge.release();
            offset.release();
        }
    }

    private static void textureCardboardEdges(Mat scene, Mat edge) {
        Rect bounds = Imgproc.boundingRect(edge);
        if (bounds.empty()) {
            return;
        }
        Mat colors = scene.submat(bounds);
        Mat mask = edge.submat(bounds);
        byte[] pixels = new byte[bounds.width * 3];
        byte[] coverage = new byte[bounds.width];
        int[] cardboard = {105, 139, 174};
        try {
            for (int y = 0; y < bounds.height; y++) {
                colors.get(y, 0, pixels);
                mask.get(y, 0, coverage);
                for (int x = 0; x < bounds.width; x++) {
                    if (coverage[x] == 0) {
                        continue;
                    }
                    // Stable coordinate noise varies the exposed fibers without changing the piece mask.
                    int noise = (x + bounds.x) * 0x1f123bb5 ^ (y + bounds.y) * 0x5f356495;
                    noise ^= noise >>> 16;
                    noise *= 0x45d9f3b;
                    noise ^= noise >>> 16;
                    int grain = (noise & 15) - 7;
                    double opacity = (noise & 0x70) == 0 ? 0.34 : 0.78;
                    for (int channel = 0; channel < 3; channel++) {
                        int index = 3 * x + channel;
                        int background = Byte.toUnsignedInt(pixels[index]);
                        pixels[index] = (byte) Math.round(
                                background * (1 - opacity) + (cardboard[channel] + grain) * opacity);
                    }
                }
                colors.put(y, 0, pixels);
            }
        } finally {
            colors.release();
            mask.release();
        }
    }

    private static List<PieceOutline> drawBoard(Mat scene, Mat reference, Mat labels,
            Set<Integer> missing, Rect board, int scale, PointLight light, Point3 eye, long seed) throws IOException {
        List<PieceOutline> outlines = new ArrayList<>();
        Mat destination = scene.submat(board);
        Mat mask = new Mat();
        Mat foreground = Mat.zeros(board.height, board.width, CvType.CV_8UC1);
        Mat seams = Mat.zeros(board.height, board.width, CvType.CV_8UC1);
        try {
            int total = labels.rows() / 64 * (labels.cols() / 64);
            for (int id = 1; id <= total; id++) {
                if (missing.contains(id)) {
                    continue;
                }
                Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                Mat largeMask = scaledMask(mask, scale);
                try {
                    Core.bitwise_or(foreground, largeMask, foreground);
                    reference.copyTo(destination, largeMask);
                    SceneSurface.paint(destination, largeMask, light, eye, board.x, board.y, seed,
                            String.format("cell-%04d", id), scale, true, true);
                    Point[] points = contour(largeMask);
                    MatOfPoint edge = new MatOfPoint(points);
                    try {
                        Imgproc.drawContours(seams, List.of(edge), -1, new Scalar(255), scale,
                                Imgproc.LINE_AA);
                    } finally {
                        edge.release();
                    }
                    outlines.add(new PieceOutline(String.format("cell-%04d", id),
                            translated(points, board.x, board.y), null));
                } finally {
                    largeMask.release();
                }
            }
            restrictSeamsToInterior(foreground, seams, scale);
            SceneSurface.seams(destination, foreground, seams, scale,
                    new PointLight(light.x() - board.x, light.y() - board.y, light.height()));
            return outlines;
        } finally {
            destination.release();
            mask.release();
            foreground.release();
            seams.release();
        }
    }

    static void restrictSeamsToInterior(Mat foreground, Mat seams) {
        restrictSeamsToInterior(foreground, seams, 1);
    }

    private static void restrictSeamsToInterior(Mat foreground, Mat seams, int scale) {
        Mat interior = new Mat();
        Mat kernel = Mat.ones(2 * scale + 1, 2 * scale + 1, CvType.CV_8UC1);
        try {
            Imgproc.erode(foreground, interior, kernel, new Point(-1, -1), 1,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Core.bitwise_and(seams, interior, seams);
        } finally {
            interior.release();
            kernel.release();
        }
    }

    private static List<PieceOutline> drawLoosePieces(Mat scene, Path output, List<ScenePlacement> placements,
            Mat reference, int scale, PointLight light, Point3 eye, long seed) throws IOException {
        List<PieceOutline> outlines = new ArrayList<>();
        for (ScenePlacement placement : placements) {
            Mat piece = scenePiece(output, placement.source(), reference, scale);
            Mat alpha = new Mat();
            Mat color = new Mat();
            int x = placement.x();
            int y = placement.y();
            Mat destination = scene.submat(new Rect(x, y, piece.cols(), piece.rows()));
            try {
                Core.extractChannel(piece, alpha, 3);
                Imgproc.cvtColor(piece, color, Imgproc.COLOR_BGRA2BGR);
                color.copyTo(destination, alpha);
                SceneSurface.paint(destination, alpha, light, eye, x, y, seed, placement.source().pieceId(),
                        scale, true, true);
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

    private static Mat scaledMask(Mat mask, int scale) {
        Mat result = new Mat();
        if (scale == 1) {
            mask.copyTo(result);
        } else {
            Imgproc.resize(mask, result, new Size(mask.cols() * scale, mask.rows() * scale),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.threshold(result, result, 127, 255, Imgproc.THRESH_BINARY);
        }
        return result;
    }

    static Mat sceneReference(Path artwork, int width, int height) throws IOException {
        return sceneReference(artwork, width, height, false);
    }

    static Mat sceneReference(Path artwork, int width, int height, boolean preparedArtwork) throws IOException {
        if (artwork == null) {
            return new Mat(height, width, CvType.CV_8UC3, new Scalar(255, 255, 255));
        }
        Mat source = OpenCvImages.readColor(artwork);
        Mat result = new Mat();
        Mat trimmed = null;
        try {
            trimmed = preparedArtwork ? source : SceneArtworkMargins.crop(source);
            Rect bounds = SyntheticPuzzleGenerator.centerCrop(trimmed.cols(), trimmed.rows(), width, height);
            if (preparedArtwork && (bounds.width < width || bounds.height < height)) {
                throw new IOException("Prepared artwork is too small for the " + width + "x" + height
                        + " rendering plane; no upscaling is permitted: " + artwork);
            }
            if ((bounds.width < width || bounds.height < height) && LOG.isLoggable(Level.WARNING)) {
                LOG.warning("Scene artwork is smaller than the rendering plane; fine details may be blurred: "
                        + artwork + " (" + bounds.width + "x" + bounds.height + " for " + width + "x" + height + ").");
            }
            Mat crop = trimmed.submat(bounds);
            try {
                Imgproc.resize(crop, result, new Size(width, height), 0, 0,
                        bounds.width >= width && bounds.height >= height ? Imgproc.INTER_AREA : Imgproc.INTER_CUBIC);
            } finally {
                crop.release();
            }
            return result;
        } catch (IOException | RuntimeException | Error exception) {
            result.release();
            throw exception;
        } finally {
            source.release();
            if (trimmed != null && !preparedArtwork) {
                trimmed.release();
            }
        }
    }

    static Mat scenePiece(Path output, Placement placement, Mat reference, int scale) throws IOException {
        Mat original = readPiece(output, placement);
        if (scale == 1) {
            return original;
        }
        Mat alpha = new Mat();
        Mat largeAlpha = null;
        Mat canvas = Mat.zeros(PIECE_CANVAS * scale, PIECE_CANVAS * scale, CvType.CV_8UC3);
        Mat rotated = new Mat();
        Mat result = new Mat();
        MatOfPoint contour = new MatOfPoint(placement.slotContour().stream()
                .map(pixel -> new Point(pixel.x(), pixel.y())).toArray(Point[]::new));
        Mat transform = Imgproc.getRotationMatrix2D(
                new Point(PIECE_CANVAS * scale / 2.0, PIECE_CANVAS * scale / 2.0),
                placement.rotationDegrees(), 1);
        try {
            Core.extractChannel(original, alpha, 3);
            largeAlpha = scaledMask(alpha, scale);
            Rect bounds = Imgproc.boundingRect(contour);
            Mat crop = reference.submat(scaled(bounds, scale));
            Mat destination = canvas.submat(new Rect((PIECE_CANVAS - bounds.width) / 2 * scale,
                    (PIECE_CANVAS - bounds.height) / 2 * scale, bounds.width * scale, bounds.height * scale));
            try {
                crop.copyTo(destination);
            } finally {
                crop.release();
                destination.release();
            }
            Imgproc.warpAffine(canvas, rotated, transform, canvas.size(), Imgproc.INTER_LINEAR,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            Imgproc.cvtColor(rotated, result, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(largeAlpha, result, 3);
            return result;
        } catch (RuntimeException | Error exception) {
            result.release();
            throw exception;
        } finally {
            original.release();
            alpha.release();
            if (largeAlpha != null) {
                largeAlpha.release();
            }
            canvas.release();
            rotated.release();
            contour.release();
            transform.release();
        }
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

    /** A piece silhouette on the packing grid: its pixel bounds and the cells it covers, one long per row. */
    private record PieceShape(Rect bounds, int columns, long[] rows) {
        long[] widened(int gap) {
            long[] result = new long[rows.length + 2 * gap];
            for (int row = 0; row < rows.length; row++) {
                long spread = 0;
                for (int shift = 0; shift <= 2 * gap; shift++) {
                    spread |= rows[row] << shift;
                }
                for (int offset = 0; offset <= 2 * gap; offset++) {
                    result[row + offset] |= spread;
                }
            }
            return result;
        }
    }

    private record BoardLayout(List<ScenePlacement> pieces, List<Placement> remaining,
            List<PieceShape> remainingShapes) {
    }

    private static PieceShape pieceShape(Path output, Placement placement) throws IOException {
        Rect bounds = pieceBounds(output, placement);
        Mat piece = readPiece(output, placement);
        Mat alpha = new Mat();
        try {
            Core.extractChannel(piece, alpha, 3);
            byte[] pixels = new byte[alpha.cols() * alpha.rows()];
            alpha.get(0, 0, pixels);
            long[] rows = new long[(bounds.height + PACKING_CELL - 1) / PACKING_CELL];
            for (int y = 0; y < bounds.height; y++) {
                for (int x = 0; x < bounds.width; x++) {
                    if (pixels[(bounds.y + y) * alpha.cols() + bounds.x + x] != 0) {
                        rows[y / PACKING_CELL] |= 1L << (x / PACKING_CELL);
                    }
                }
            }
            return new PieceShape(bounds, (bounds.width + PACKING_CELL - 1) / PACKING_CELL, rows);
        } finally {
            piece.release();
            alpha.release();
        }
    }

    /** Occupancy of the free desk area in cells of {@code PACKING_CELL} pixels. */
    private record PackingGrid(Rect workspace, int columns, int rows, long[][] occupied) {
        PackingGrid copy() {
            return new PackingGrid(workspace, columns, rows,
                    java.util.Arrays.stream(occupied).map(long[]::clone).toArray(long[][]::new));
        }

        boolean fits(long[] mask, int x, int y) {
            int word = x >> 6;
            int shift = x & 63;
            for (int row = 0; row < mask.length; row++) {
                long[] line = occupied[y + row];
                if ((line[word] & mask[row] << shift) != 0
                        || (shift > 0 && (line[word + 1] & mask[row] >>> (64 - shift)) != 0)) {
                    return false;
                }
            }
            return true;
        }

        void occupy(long[] mask, int x, int y) {
            int word = x >> 6;
            int shift = x & 63;
            for (int row = 0; row < mask.length; row++) {
                occupied[y + row][word] |= mask[row] << shift;
                if (shift > 0) {
                    occupied[y + row][word + 1] |= mask[row] >>> (64 - shift);
                }
            }
        }
    }

    private static BoardLayout layoutBoardPieces(Rect board, Mat labels, Set<Integer> missing,
            List<Placement> placements, List<PieceShape> shapes, int gap, long seed) {
        if (placements.size() < 2) {
            return new BoardLayout(new ArrayList<>(), placements, shapes);
        }
        PackingGrid grid = boardPackingGrid(board, labels, missing);
        List<Integer> order = new ArrayList<>(java.util.stream.IntStream.range(0, placements.size()).boxed().toList());
        Random random = new Random(seed ^ 0x426f6172644c6179L);
        java.util.Collections.shuffle(order, random);
        int target = Math.min(8, Math.max(1, placements.size() / 10));
        boolean[] selected = new boolean[placements.size()];
        List<ScenePlacement> pieces = new ArrayList<>();
        for (int index : order) {
            if (pieces.size() == target) {
                break;
            }
            PieceShape shape = shapes.get(index);
            Point position = nearestBoardPosition(grid, shape, gap, random);
            if (position != null) {
                int x = (int) position.x + gap;
                int y = (int) position.y + gap;
                grid.occupy(shape.rows(), x, y);
                pieces.add(new ScenePlacement(placements.get(index), board.x + x * PACKING_CELL - shape.bounds().x,
                        board.y + y * PACKING_CELL - shape.bounds().y));
                selected[index] = true;
            }
        }
        List<Placement> remaining = new ArrayList<>();
        List<PieceShape> remainingShapes = new ArrayList<>();
        for (int index = 0; index < placements.size(); index++) {
            if (!selected[index]) {
                remaining.add(placements.get(index));
                remainingShapes.add(shapes.get(index));
            }
        }
        return new BoardLayout(pieces, remaining, remainingShapes);
    }

    private static PackingGrid boardPackingGrid(Rect board, Mat labels, Set<Integer> missing) {
        int columns = board.width / PACKING_CELL;
        int rows = board.height / PACKING_CELL;
        long[][] occupied = new long[rows][(columns + 63) / 64 + 1];
        boolean[] empty = new boolean[labels.rows() / CELL_PIXELS * (labels.cols() / CELL_PIXELS) + 1];
        for (int id : missing) {
            empty[id] = true;
        }
        int[] line = new int[labels.cols()];
        for (int y = 0; y < rows * PACKING_CELL; y++) {
            labels.get(y, 0, line);
            for (int x = 0; x < columns * PACKING_CELL; x++) {
                if (!empty[line[x]]) {
                    int cell = x / PACKING_CELL;
                    occupied[y / PACKING_CELL][cell >> 6] |= 1L << (cell & 63);
                }
            }
        }
        return new PackingGrid(board, columns, rows, occupied);
    }

    private static Point nearestBoardPosition(PackingGrid grid, PieceShape shape, int gap, Random random) {
        long[] mask = shape.widened(gap);
        int width = shape.columns() + 2 * gap;
        int maxX = grid.columns() - width;
        int maxY = grid.rows() - mask.length;
        double targetX = grid.columns() / 2.0 + random.nextInt(7) - 3;
        double targetY = grid.rows() / 2.0 + random.nextInt(7) - 3;
        double bestDistance = Double.POSITIVE_INFINITY;
        Point best = null;
        for (int y = 0; y <= maxY; y++) {
            double dy = y + mask.length / 2.0 - targetY;
            for (int x = 0; x <= maxX; x++) {
                double dx = x + width / 2.0 - targetX;
                double distance = dx * dx + dy * dy;
                if (distance < bestDistance && grid.fits(mask, x, y)) {
                    bestDistance = distance;
                    best = new Point(x, y);
                }
            }
        }
        return best;
    }

    /** Blocks the puzzle and the box, including the tabletop hidden behind the box, with some clearance. */
    private static PackingGrid packingGrid(Rect table, Rect workspace, Rect board, Rect box, double boxHeight,
            double ppc) {
        int columns = workspace.width / PACKING_CELL;
        int rows = workspace.height / PACKING_CELL;
        Point3 eye = cameraPosition(table, ppc);
        Camera camera = new Camera(1, 1, 1, 0, eye.x, eye.y, eye.z, pitch(table, ppc), 0);
        List<Point> boxArea = new ArrayList<>();
        for (Pixel corner : rectangle(box)) {
            boxArea.add(new Point(corner.x(), corner.y()));
            boxArea.add(camera.hiddenPoint(corner.x(), corner.y(), boxHeight));
        }
        List<Point> puzzleArea = rectangle(board).stream().map(p -> new Point(p.x(), p.y())).toList();
        Mat blocked = Mat.zeros(rows, columns, CvType.CV_8UC1);
        try {
            for (List<Point> area : List.of(puzzleArea, boxArea)) {
                Point[] cells = area.stream().map(p -> new Point((p.x - workspace.x) / PACKING_CELL,
                        (p.y - workspace.y) / PACKING_CELL)).toArray(Point[]::new);
                MatOfPoint points = new MatOfPoint(cells);
                MatOfInt indices = new MatOfInt();
                try {
                    Imgproc.convexHull(points, indices);
                    Point[] hull = java.util.Arrays.stream(indices.toArray()).mapToObj(i -> cells[i])
                            .toArray(Point[]::new);
                    fillMask(blocked, hull);
                    MatOfPoint outline = new MatOfPoint(hull);
                    try {
                        // One centimetre of clearance.
                        Imgproc.polylines(blocked, List.of(outline), true, new Scalar(255),
                                (int) Math.max(1, Math.round(2 * ppc / PACKING_CELL)));
                    } finally {
                        outline.release();
                    }
                } finally {
                    points.release();
                    indices.release();
                }
            }
            long[][] occupied = new long[rows][(columns + 63) / 64 + 1];
            byte[] line = new byte[columns];
            for (int y = 0; y < rows; y++) {
                blocked.get(y, 0, line);
                for (int x = 0; x < columns; x++) {
                    if (line[x] != 0) {
                        occupied[y][x >> 6] |= 1L << (x & 63);
                    }
                }
            }
            return new PackingGrid(workspace, columns, rows, occupied);
        } finally {
            blocked.release();
        }
    }

    /**
     * Places pieces on free tabletop without overlap, nesting their tabs; returns null when they do not all
     * fit. Spreading picks, of several random free spots, the one farthest from other pieces; otherwise each
     * piece takes the first free spot.
     */
    private static List<ScenePlacement> layoutPieces(List<Placement> placements, List<PieceShape> shapes,
            PackingGrid free, int gap, long seed, boolean spread) {
        List<ScenePlacement> irregular = layoutPieces(placements, shapes, free, gap, seed, spread, true);
        return irregular != null ? irregular : layoutPieces(placements, shapes, free, gap, seed, spread, false);
    }

    private static List<ScenePlacement> layoutPieces(List<Placement> placements, List<PieceShape> shapes,
            PackingGrid free, int gap, long seed, boolean spread, boolean jitter) {
        Random random = new Random(seed ^ 0x7343656e654c6179L);
        PackingGrid grid = free.copy();
        List<ScenePlacement> result = new ArrayList<>();
        List<Point> centres = new ArrayList<>();
        // Piece IDs follow the finished picture, so shuffle them to keep the desk from looking pre-sorted.
        List<Integer> order = new ArrayList<>(java.util.stream.IntStream.range(0, placements.size()).boxed().toList());
        java.util.Collections.shuffle(order, random);
        int filledRows = 0;
        for (int index : order) {
            PieceShape shape = shapes.get(index);
            long[] mask = shape.widened(gap);
            int maxX = grid.columns() - shape.columns() - 2 * gap;
            int maxY = grid.rows() - mask.length;
            if (maxX < 0 || maxY < 0) {
                return null;
            }
            int bestX = -1;
            int bestY = -1;
            double bestDistance = -1;
            for (int attempt = 0, found = 0; spread && attempt < 300 && found < 12; attempt++) {
                int x = random.nextInt(maxX + 1);
                int y = random.nextInt(maxY + 1);
                if (!grid.fits(mask, x, y)) {
                    continue;
                }
                found++;
                double nearest = Double.MAX_VALUE;
                for (Point centre : centres) {
                    nearest = Math.min(nearest, Math.hypot(centre.x - x - shape.columns() / 2.0,
                            centre.y - y - mask.length / 2.0));
                }
                if (nearest > bestDistance) {
                    bestDistance = nearest;
                    bestX = x;
                    bestY = y;
                }
            }
            long positions = (long) (maxX + 1) * (maxY + 1);
            // First fit resumes just above the previous piece: the rows before it are already full.
            long start = spread
                    ? Math.floorMod(random.nextLong(), positions)
                    : (long) Math.min(filledRows, maxY) * (maxX + 1);
            for (long step = 0; bestX < 0 && step < positions; step++) {
                long position = (start + step) % positions;
                int x = (int) (position % (maxX + 1));
                int y = (int) (position / (maxX + 1));
                if (grid.fits(mask, x, y)) {
                    bestX = x;
                    bestY = y;
                }
            }
            if (bestX < 0) {
                return null;
            }
            // Jitter a valid packing location only when the entire widened silhouette still fits.
            for (int attempt = 0; jitter && attempt < 8; attempt++) {
                int x = bestX + random.nextInt(5) - 2;
                int y = bestY + random.nextInt(5) - 2;
                if (x >= 0 && x <= maxX && y >= 0 && y <= maxY && grid.fits(mask, x, y)) {
                    bestX = x;
                    bestY = y;
                    break;
                }
            }
            grid.occupy(shape.rows(), bestX + gap, bestY + gap);
            filledRows = Math.max(filledRows, bestY - 2 * mask.length);
            centres.add(new Point(bestX + shape.columns() / 2.0, bestY + mask.length / 2.0));
            int faceX = grid.workspace().x + (bestX + gap) * PACKING_CELL;
            int faceY = grid.workspace().y + (bestY + gap) * PACKING_CELL;
            result.add(new ScenePlacement(placements.get(index), faceX - shape.bounds().x, faceY - shape.bounds().y));
        }
        return result;
    }

    private record ScenePlacement(Placement source, int x, int y) {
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
            List<Pixel> boxBase,
            @JsonInclude(JsonInclude.Include.NON_NULL) SceneArrangement arrangement,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Contact> contacts,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<List<String>> clusters,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Occlusion> occlusions,
            String manufacturer, String referenceStyle, SceneTable.Model tableModel) {
    }
}
