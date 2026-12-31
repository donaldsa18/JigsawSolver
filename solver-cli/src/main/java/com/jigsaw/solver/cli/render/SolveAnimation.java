package com.jigsaw.solver.cli.render;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.photo.Photo;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.VideoWriter;

import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.PieceGeometry;
import com.jigsaw.solver.image.SolveRenderer;

final class SolveAnimation {
    private static final int PANEL_WIDTH = 960;
    private static final int PANEL_HEIGHT = 600;
    private static final int MARGIN = 12;
    private static final int TOP = 42;
    private static final int VIDEO_FPS = 15;

    enum Format {
        GIF, MP4
    }

    private SolveAnimation() {
    }

    static void write(SolveRenderer.Request request, Mat workspace, Map<String, Mat> canonicalPieces)
            throws IOException {
        Path output = request.output();
        Format format = request.gif() ? Format.GIF : Format.MP4;
        JigsawImageService.SolveAlgorithm algorithm = request.algorithm();
        SolveRenderer.Geometry geometry = request.geometry();
        SolveRenderer.BoardGeometry board = geometry.board().orElse(null);
        SolveRenderer.BoardToWorkspace boardMapping = board == null ? null : board.toWorkspace().orElse(null);
        JigsawImageService.PieceSize boardPieceSize = board == null ? null : board.pieceSize().orElse(null);
        JigsawImageService.PieceSize workspacePieceSize = geometry.workspacePieceSize().orElse(null);
        List<SolveRenderer.PieceGeometry> candidates = geometry.pieces();
        List<JigsawImageService.SlotMatch> matches = request.result().suggestions();
        request.progress().accept("Preparing animation for " + matches.size() + " placements.");
        boolean synthetic = geometry.synthetic();
        java.util.Objects.requireNonNull(algorithm, "algorithm");
        if ((boardPieceSize != null && (boardPieceSize.width() <= 0 || boardPieceSize.height() <= 0))
                || (workspacePieceSize != null
                        && (workspacePieceSize.width() <= 0 || workspacePieceSize.height() <= 0))) {
            throw new IOException("Cannot animate with an invalid estimated piece size.");
        }
        int uiScale = format == Format.MP4 ? 2 : 1;
        int margin = MARGIN * uiScale;
        int top = TOP * uiScale;
        double workspaceScale = scale(workspace, format, margin, top);
        double typicalWorkspaceSize = workspacePieceSize != null
                ? Math.max(workspacePieceSize.width(), workspacePieceSize.height())
                : candidates.stream()
                        .mapToInt(candidate -> Math.max(candidate.workspaceBounds().width(),
                                candidate.workspaceBounds().height()))
                        .sorted().skip(candidates.size() / 2).findFirst().orElse(0);
        Map<String, SolveRenderer.PieceGeometry> candidatesById = new HashMap<>();
        candidates.forEach(candidate -> candidatesById.put(candidate.pieceId(), candidate));
        Map<String, SolveRenderer.SlotGeometry> slotsById = new HashMap<>();
        if (board != null) {
            board.slots().forEach(slot -> slotsById.put(slot.slotId(), slot));
        }
        List<MovingPiece> pieces = new ArrayList<>();
        Mat mask = Mat.zeros(workspace.rows(), workspace.cols(), CvType.CV_8UC1);
        Mat resizedWorkspace = new Mat();
        Mat resizedMask = new Mat();
        Mat cleanedWorkspace = new Mat();
        try {
            prepareMovingPieces(matches, candidatesById, slotsById, boardMapping, workspace, canonicalPieces,
                    mask, pieces, margin, top, workspaceScale, boardPieceSize, typicalWorkspaceSize,
                    synthetic, format);

            Size workspaceSize = new Size(scaledWidth(workspace, workspaceScale),
                    scaledHeight(workspace, workspaceScale));
            Imgproc.resize(workspace, resizedWorkspace, workspaceSize);
            Imgproc.resize(mask, resizedMask, workspaceSize, 0, 0, Imgproc.INTER_NEAREST);
            int width = margin * 2 + resizedWorkspace.cols();
            int height = top + resizedWorkspace.rows() + margin;
            Supplier<BufferedImage> cleaned = () -> {
                if (pieces.isEmpty()) {
                    resizedWorkspace.copyTo(cleanedWorkspace);
                } else {
                    Photo.inpaint(resizedWorkspace, resizedMask, cleanedWorkspace, 3, Photo.INPAINT_TELEA);
                }
                return image(cleanedWorkspace);
            };
            if (format == Format.MP4) {
                // Inpainting overlaps with opening the video encoder.
                CompletableFuture<BufferedImage> background = CompletableFuture.supplyAsync(cleaned);
                try {
                    BufferedImage original = pieces.isEmpty() ? null : image(resizedWorkspace);
                    writeVideo(output, (width + 1) & ~1, (height + 1) & ~1, background, original, pieces, uiScale,
                            algorithm, request.result().assembly(), request.progress());
                } finally {
                    // The Mats must outlive inpainting even when encoding fails.
                    background.exceptionally(failure -> null).join();
                }
            } else {
                writeFrames(output, width, height, cleaned.get(), pieces, request.result().assembly(),
                        request.progress());
            }
        } finally {
            mask.release();
            resizedWorkspace.release();
            resizedMask.release();
            cleanedWorkspace.release();
        }
    }

    private static void prepareMovingPieces(List<JigsawImageService.SlotMatch> matches,
            Map<String, SolveRenderer.PieceGeometry> candidatesById,
            Map<String, SolveRenderer.SlotGeometry> slotsById, SolveRenderer.BoardToWorkspace boardMapping,
            Mat workspace, Map<String, Mat> canonicalPieces, Mat mask, List<MovingPiece> pieces,
            int margin, int top, double workspaceScale,
            JigsawImageService.PieceSize boardPieceSize, double typicalWorkspaceSize, boolean synthetic, Format format)
            throws IOException {
        for (JigsawImageService.SlotMatch match : matches) {
            SolveRenderer.PieceGeometry candidate = candidatesById.get(match.pieceId());
            SolveRenderer.SlotGeometry slot = slotsById.get(match.slotId());
            if (candidate == null || slot == null || boardMapping == null) {
                throw new IOException("Animation cannot locate a suggested piece or board slot: "
                        + match.pieceId() + ", " + match.slotId());
            }
            Point[] sourceContour = points(candidate.workspaceContour());
            Point[] targetContour = points(slot.contour());
            if (sourceContour.length < 3 || targetContour.length < 3) {
                throw new IOException("Animation requires piece and slot contours: "
                        + match.pieceId() + ", " + match.slotId());
            }
            MatOfPoint contour = new MatOfPoint(sourceContour);
            try {
                Imgproc.fillPoly(mask, List.of(contour), new Scalar(255));
            } finally {
                contour.release();
            }
            Mat canonical = canonicalPieces.get(match.pieceId());
            Sprite sprite = canonical == null
                    ? spriteFromWorkspace(workspace, candidate, sourceContour)
                    : spriteFromCanonical(canonical, candidate.canonicalRotationDegrees());
            SolveRenderer.Bounds source = candidate.workspaceBounds();
            SolveRenderer.Bounds target = slot.bounds();
            double sourceFactor = canonical == null ? 1 : PieceGeometry.sourceScale(candidate, sprite.area());
            // Generated cutouts are padded workspace images, not rotations of the tight source bounds.
            double sourceX = margin + (source.x() + source.width() / 2.0
                    + (synthetic ? 0 : sprite.sourceOffsetX()) * sourceFactor) * workspaceScale;
            double sourceY = top + (source.y() + source.height() / 2.0
                    + (synthetic ? 0 : sprite.sourceOffsetY()) * sourceFactor) * workspaceScale;
            double targetBoardX = match.targetX() == null ? target.x() + target.width() / 2.0 : match.targetX();
            double targetBoardY = match.targetY() == null ? target.y() + target.height() / 2.0 : match.targetY();
            var targetWorkspace = boardMapping.map(targetBoardX, targetBoardY);
            double targetWorkspaceX = targetWorkspace.x();
            double targetWorkspaceY = targetWorkspace.y();
            double boardScale = boardMapping.scaleAt(targetBoardX, targetBoardY) * workspaceScale;
            if (targetWorkspaceX < 0 || targetWorkspaceX >= workspace.cols()
                    || targetWorkspaceY < 0 || targetWorkspaceY >= workspace.rows()) {
                throw new IOException("Suggested slot " + match.slotId()
                        + " is outside the saved workspace; select a loose-piece region covering the board.");
            }
            double targetX = margin + targetWorkspaceX * workspaceScale;
            double targetY = top + targetWorkspaceY * workspaceScale;
            double destinationScale = workspaceScale * sourceFactor;
            if (boardPieceSize != null && typicalWorkspaceSize > 0) {
                destinationScale = boardScale * (synthetic && canonical != null
                        ? 1
                        : PieceGeometry.destinationScale(
                                sprite.silhouette(), sourceFactor,
                                Math.max(boardPieceSize.width(), boardPieceSize.height()), typicalWorkspaceSize,
                                match.rotationDegrees(), match.flipped()));
            }
            pieces.add(new MovingPiece(sprite.image(), sourceX, sourceY, targetX, targetY,
                    workspaceScale * sourceFactor, destinationScale, sprite.sourceAngle(),
                    -Math.toRadians(match.rotationDegrees()),
                    outline(sourceContour, workspaceScale, margin, top),
                    outlineMapped(targetContour, boardMapping, workspaceScale, margin, top),
                    format == Format.MP4 ? spriteOutline(sprite.image()) : null,
                    Color.getHSBColor((float) ((pieces.size() * 0.61803398875) % 1), 0.9f, 1),
                    match.flipped(), match.score()));
        }
    }

    private static Sprite spriteFromCanonical(Mat canonical, double rotationDegrees) throws IOException {
        Mat alpha = new Mat();
        Mat binary = new Mat();
        MatOfPoint nonzero = new MatOfPoint();
        try {
            Core.extractChannel(canonical, alpha, 3);
            Imgproc.threshold(alpha, binary, 8, 255, Imgproc.THRESH_BINARY);
            Core.findNonZero(binary, nonzero);
            if (nonzero.empty()) {
                throw new IOException("Cannot animate a piece with an empty cutout.");
            }
            Rect bounds = Imgproc.boundingRect(nonzero);
            BufferedImage full = image(canonical);
            BufferedImage cropped = full.getSubimage(bounds.x, bounds.y, bounds.width, bounds.height);
            double dx = bounds.x + bounds.width / 2.0 - canonical.cols() / 2.0;
            double dy = bounds.y + bounds.height / 2.0 - canonical.rows() / 2.0;
            double angle = Math.toRadians(rotationDegrees);
            return new Sprite(cropped, Math.cos(angle) * dx - Math.sin(angle) * dy,
                    Math.sin(angle) * dx + Math.cos(angle) * dy, angle, Core.countNonZero(binary),
                    silhouette(binary));
        } finally {
            alpha.release();
            binary.release();
            nonzero.release();
        }
    }

    private static Sprite spriteFromWorkspace(Mat workspace, SolveRenderer.PieceGeometry candidate, Point[] contour) {
        SolveRenderer.Bounds sourceBounds = candidate.workspaceBounds();
        Rect bounds = new Rect(sourceBounds.x(), sourceBounds.y(), sourceBounds.width(), sourceBounds.height());
        Mat crop = workspace.submat(bounds);
        BufferedImage source;
        try {
            source = image(crop);
        } finally {
            crop.release();
        }
        BufferedImage sprite = new BufferedImage(bounds.width, bounds.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = sprite.createGraphics();
        try {
            java.awt.Polygon polygon = new java.awt.Polygon();
            for (Point point : contour) {
                polygon.addPoint((int) Math.round(point.x - bounds.x), (int) Math.round(point.y - bounds.y));
            }
            graphics.setClip(polygon);
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return new Sprite(sprite, 0, 0, 0, 0, renderPoints(contour));
    }

    private static Point[] points(List<SolveRenderer.Point> points) {
        return points.stream().map(point -> new Point(point.x(), point.y())).toArray(Point[]::new);
    }

    private static List<SolveRenderer.Point> silhouette(Mat mask) throws IOException {
        Mat copy = mask.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(copy, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            List<SolveRenderer.Point> points = contours.stream()
                    .flatMap(contour -> java.util.Arrays.stream(contour.toArray()))
                    .map(point -> new SolveRenderer.Point(point.x, point.y)).toList();
            if (points.isEmpty()) {
                throw new IOException("Cannot scale a piece with an empty silhouette.");
            }
            return points;
        } finally {
            contours.forEach(Mat::release);
            hierarchy.release();
            copy.release();
        }
    }

    private static List<SolveRenderer.Point> renderPoints(Point[] points) {
        return java.util.Arrays.stream(points).map(point -> new SolveRenderer.Point(point.x, point.y)).toList();
    }

    private static void writeFrames(Path output, int width, int height, BufferedImage workspace,
            List<MovingPiece> pieces, AssemblySummary assembly, Consumer<String> progress) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
        if (!writers.hasNext()) {
            throw new IOException("No GIF image writer is available.");
        }
        ImageWriter writer = writers.next();
        // Palette selection dominates GIF encoding, so it runs ahead on other threads; the window bounds memory.
        int workers = Math.min(8, Runtime.getRuntime().availableProcessors());
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(output.toFile())) {
            if (stream == null) {
                throw new IOException("Could not open GIF output: " + output);
            }
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
            int total = pieces.size() + 1;
            FrameProgress frames = new FrameProgress(progress, total, System::nanoTime);
            Deque<Future<BufferedImage>> pending = new ArrayDeque<>();
            int next = 0;
            for (int number = 0; number < total; number++) {
                while (next < total && pending.size() < 2 * workers) {
                    int movingIndex = Math.max(0, next - 1);
                    double position = next == 0 ? 0 : 1;
                    pending.add(executor.submit(() -> indexed(ImageIO.getImageWritersByFormatName("gif").next(),
                            frame(width, height, workspace, pieces, movingIndex, position, assembly))));
                    next++;
                }
                int delay = number == 0
                        ? 100 / VIDEO_FPS
                        : (number + 1) * 100 / VIDEO_FPS - number * 100 / VIDEO_FPS;
                writeFrame(writer, await(pending.remove()), delay, number == 0);
                frames.written();
            }
            writer.endWriteSequence();
        } finally {
            executor.shutdownNow();
            writer.dispose();
        }
    }

    // Round-trips one frame through a single-image GIF to get the palette the JDK would choose for it.
    private static BufferedImage indexed(ImageWriter writer, BufferedImage frame) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            writer.write(frame);
        } finally {
            writer.dispose();
        }
        try (ImageInputStream stream = new MemoryCacheImageInputStream(
                new ByteArrayInputStream(bytes.toByteArray()))) {
            ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
            try {
                reader.setInput(stream);
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    private static BufferedImage await(Future<BufferedImage> frame) throws IOException {
        try {
            return frame.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while encoding the GIF.", exception);
        } catch (ExecutionException exception) {
            throw new IOException("Could not encode a GIF frame.", exception);
        }
    }

    private static void writeVideo(Path output, int requestedWidth, int requestedHeight,
            CompletableFuture<BufferedImage> workspace, BufferedImage original, List<MovingPiece> pieces, int uiScale,
            JigsawImageService.SolveAlgorithm algorithm, AssemblySummary assembly, Consumer<String> progress)
            throws IOException {
        int panelWidth = Math.max(requestedWidth, 280);
        int panelHeight = requestedHeight;
        double fit = Math.min(1, Math.min(1920.0 / (2 * panelWidth), 1080.0 / panelHeight));
        int width = pieces.isEmpty() ? panelWidth : Math.max(2, (int) Math.floor(2 * panelWidth * fit) & ~1);
        int height = pieces.isEmpty() ? panelHeight : Math.max(2, (int) Math.floor(panelHeight * fit) & ~1);
        Path absoluteOutput = output.toAbsolutePath();
        Path outputDirectory = absoluteOutput.getParent();
        if (outputDirectory == null) {
            throw new IOException("Video output must be inside a directory: " + output);
        }
        Path temporary = Files.createTempFile(outputDirectory, ".solve-suggestions-", ".mp4");
        try {
            VideoWriter writer = new VideoWriter();
            Mat pixels = new Mat(height, width, CvType.CV_8UC3);
            // Frames render ahead while the encoder opens; all encoder calls stay on this thread.
            try (FramePipeline<VideoBuffers> rendered = new FramePipeline<>(pieces.size() + 1,
                    () -> new VideoBuffers(new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR),
                            new BufferedImage(panelWidth, panelHeight, BufferedImage.TYPE_INT_RGB),
                            pieces.isEmpty()
                                    ? null
                                    : new BufferedImage(panelWidth, panelHeight, BufferedImage.TYPE_INT_RGB)),
                    (buffers, frame) -> renderVideoFrame(buffers.frame(), buffers.overview(), buffers.closeup(),
                            workspace.join(), original, pieces, Math.max(0, frame - 1), frame == 0 ? 0 : 1,
                            uiScale, algorithm, assembly))) {
                if (!writer.open(temporary.toString(), VideoWriter.fourcc('m', 'p', '4', 'v'),
                        VIDEO_FPS, new Size(width, height), true)) {
                    throw new IOException("OpenCV could not open the MP4 video encoder (mp4v). "
                            + "Install an OpenCV video backend with MP4 encoding support or use -gif.");
                }
                FrameProgress frames = new FrameProgress(progress, pieces.size() + 1, System::nanoTime);
                rendered.forEach(buffers -> writeVideoFrame(writer, pixels, buffers.frame(), frames));
            } finally {
                writer.release();
                pixels.release();
            }
            VideoCapture capture = new VideoCapture(temporary.toString());
            Mat decoded = new Mat();
            try {
                if (!capture.isOpened() || !capture.read(decoded) || decoded.cols() != width
                        || decoded.rows() != height) {
                    throw new IOException("OpenCV could not verify the encoded MP4: " + output);
                }
            } finally {
                capture.release();
                decoded.release();
            }
            Files.move(temporary, absoluteOutput, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeVideoFrame(VideoWriter writer, Mat pixels, BufferedImage frame,
            FrameProgress progress) {
        pixels.put(0, 0, ((DataBufferByte) frame.getRaster().getDataBuffer()).getData());
        writer.write(pixels);
        progress.written();
    }

    private record VideoBuffers(BufferedImage frame, BufferedImage overview, BufferedImage closeup) {
    }

    static final class FrameProgress {
        private final Consumer<String> progress;
        private final int total;
        private final LongSupplier clock;
        private final long start;
        private long last;
        private int completed;

        FrameProgress(Consumer<String> progress, int total, LongSupplier clock) {
            if (total < 1) {
                throw new IllegalArgumentException("Animation must have at least one frame.");
            }
            this.progress = progress;
            this.total = total;
            this.clock = clock;
            start = clock.getAsLong();
            last = start;
            report(start);
        }

        void written() {
            if (++completed > total) {
                throw new IllegalStateException("Animation exceeded its planned frame count.");
            }
            long now = clock.getAsLong();
            if (completed == total || now - last >= 1_000_000_000L) {
                report(now);
                last = now;
            }
        }

        private void report(long now) {
            long elapsed = now - start;
            double rate = elapsed > 0 ? completed * 1_000_000_000.0 / elapsed : 0;
            progress.accept(String.format(Locale.ROOT,
                    "Rendering animation: %d/%d frames (%.1f%%), %.1f fps rendered.",
                    completed, total, completed * 100.0 / total, rate));
        }
    }

    private static void renderVideoFrame(BufferedImage frame, BufferedImage overview, BufferedImage closeup,
            BufferedImage workspace, BufferedImage original, List<MovingPiece> pieces,
            int movingIndex, double progress, int uiScale, JigsawImageService.SolveAlgorithm algorithm,
            AssemblySummary assembly) {
        renderFrame(overview, workspace, pieces, movingIndex, progress, uiScale, algorithm, assembly);
        Graphics2D graphics = frame.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (pieces.isEmpty()) {
                graphics.drawImage(overview, 0, 0, frame.getWidth(), frame.getHeight(), null);
            } else {
                int current = Math.min(movingIndex, pieces.size() - 1);
                double position = current < movingIndex ? 1 : progress;
                renderCloseup(closeup, overview, original, workspace, pieces.get(current), position, uiScale);
                int halfWidth = frame.getWidth() / 2;
                graphics.drawImage(overview, 0, 0, halfWidth, frame.getHeight(), null);
                graphics.drawImage(closeup, halfWidth, 0, frame.getWidth() - halfWidth, frame.getHeight(), null);
            }
        } finally {
            graphics.dispose();
        }
    }

    private static BufferedImage frame(int width, int height, BufferedImage workspace,
            List<MovingPiece> pieces, int movingIndex, double progress, AssemblySummary assembly) {
        BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        renderFrame(frame, workspace, pieces, movingIndex, progress, 1, null, assembly);
        return frame;
    }

    private static void renderFrame(BufferedImage frame, BufferedImage workspace,
            List<MovingPiece> pieces, int movingIndex, double progress, int uiScale,
            JigsawImageService.SolveAlgorithm algorithm, AssemblySummary assembly) {
        Graphics2D graphics = frame.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setColor(new Color(32, 32, 32));
            graphics.fillRect(0, 0, frame.getWidth(), frame.getHeight());
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13 * uiScale));
            drawFrameLabels(graphics, frame, pieces, movingIndex, uiScale, algorithm, assembly);
            graphics.drawImage(workspace, MARGIN * uiScale, TOP * uiScale, null);
            for (int index = 0; index < pieces.size(); index++) {
                double position = index < movingIndex ? 1 : index == movingIndex ? progress : 0;
                if (position > 0) {
                    drawConnection(graphics, pieces.get(index), position, uiScale);
                }
            }
            for (int index = 0; index < pieces.size(); index++) {
                double position = index < movingIndex ? 1 : index == movingIndex ? progress : 0;
                drawPiece(graphics, pieces.get(index), position);
            }
            for (int index = 0; index < pieces.size(); index++) {
                if (index < movingIndex || (index == movingIndex && progress > 0)) {
                    drawOutlines(graphics, pieces.get(index), uiScale);
                }
            }
        } finally {
            graphics.dispose();
        }
    }

    private static void drawFrameLabels(Graphics2D graphics, BufferedImage frame, List<MovingPiece> pieces,
            int movingIndex, int uiScale, JigsawImageService.SolveAlgorithm algorithm, AssemblySummary assembly) {
        boolean partial = assembly != null && !assembly.complete();
        graphics.drawString(partial
                ? "PARTIAL assembly"
                : pieces.isEmpty()
                        ? "No board-slot suggestions available"
                        : pieces.stream().anyMatch(MovingPiece::flipped)
                                ? "Suggested placements - FLIP pieces have unknown artwork"
                                : "Suggested placements - not confirmed",
                MARGIN * uiScale, 19 * uiScale);
        if (!pieces.isEmpty() || algorithm != null || partial) {
            String label = algorithm == null ? "" : "Algorithm: " + algorithm.cliName();
            if (partial) {
                label += (label.isEmpty() ? "" : "  |  ") + assembly.assembledPieces() + "/"
                        + assembly.totalPieces() + " assembled; " + assembly.unresolvedPieceIds().size()
                        + " unresolved" + (assembly.missingPieces() > 0
                                ? "; " + assembly.missingPieces() + " missing by count"
                                : "");
            } else if (!pieces.isEmpty()) {
                MovingPiece current = pieces.get(Math.min(movingIndex, pieces.size() - 1));
                label += (label.isEmpty() ? "" : "  |  ")
                        + (Double.isNaN(current.score())
                                ? "Match score: n/a"
                                : String.format(Locale.ROOT, "Match score: %.2f", current.score()));
            }
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11 * uiScale));
            int textWidth = graphics.getFontMetrics().stringWidth(label);
            int available = frame.getWidth() - 2 * MARGIN * uiScale;
            if ((algorithm != null || partial) && textWidth > available) {
                graphics.setFont(graphics.getFont().deriveFont(
                        graphics.getFont().getSize2D() * available / textWidth));
            }
            graphics.drawString(label, MARGIN * uiScale, 35 * uiScale);
        }
    }

    private static void renderCloseup(BufferedImage frame, BufferedImage overview, BufferedImage workspace,
            BufferedImage cleanedWorkspace, MovingPiece piece, double progress, int uiScale) {
        var bounds = piece.targetOutline().getBounds2D();
        double radius = Math.hypot(piece.image().getWidth(), piece.image().getHeight()) * piece.targetScale() / 2;
        double left = Math.min(bounds.getMinX(), piece.targetX() - radius);
        double right = Math.max(bounds.getMaxX(), piece.targetX() + radius);
        double top = Math.min(bounds.getMinY(), piece.targetY() - radius);
        double bottom = Math.max(bounds.getMaxY(), piece.targetY() + radius);
        int margin = MARGIN * uiScale;
        int workspaceTop = TOP * uiScale;
        double zoom = Math.max(1, Math.min(6, Math.min(
                workspace.getWidth() / (2.5 * (right - left)),
                workspace.getHeight() / (2.5 * (bottom - top)))));
        Graphics2D graphics = frame.createGraphics();
        try {
            graphics.drawImage(overview, 0, 0, null);
            graphics.clipRect(margin, workspaceTop, workspace.getWidth(), workspace.getHeight());
            graphics.setColor(new Color(32, 32, 32));
            graphics.fillRect(margin, workspaceTop, workspace.getWidth(), workspace.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.translate(margin + workspace.getWidth() / 2.0, workspaceTop + workspace.getHeight() / 2.0);
            graphics.scale(zoom, zoom);
            graphics.translate(-(left + right) / 2, -(top + bottom) / 2);
            graphics.drawImage(workspace, margin, workspaceTop, null);
            if (progress > 0) {
                Graphics2D source = (Graphics2D) graphics.create();
                try {
                    source.clip(piece.sourceOutline());
                    source.drawImage(cleanedWorkspace, margin, workspaceTop, null);
                } finally {
                    source.dispose();
                }
                drawPiece(graphics, piece, progress);
            }
            if (progress >= 1) {
                graphics.setStroke(new BasicStroke((float) (1.5 * uiScale / zoom),
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                graphics.setColor(new Color(255, 255, 255, 200));
                graphics.draw(pieceTransform(piece, progress).createTransformedShape(piece.spriteOutline()));
            }
        } finally {
            graphics.dispose();
        }
    }

    private static void drawConnection(Graphics2D graphics, MovingPiece piece, double progress, int uiScale) {
        Line2D line = new Line2D.Double(piece.sourceX(), piece.sourceY(),
                interpolate(piece.sourceX(), piece.targetX(), progress),
                interpolate(piece.sourceY(), piece.targetY(), progress));
        graphics.setStroke(new BasicStroke(3 * uiScale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(Color.BLACK);
        graphics.draw(line);
        graphics.setStroke(new BasicStroke(1.5f * uiScale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(piece.outlineColor());
        graphics.draw(line);
    }

    private static Path2D outline(Point[] points, double scale, double offsetX, double offsetY) {
        Path2D path = new Path2D.Double();
        path.moveTo(offsetX + points[0].x * scale, offsetY + points[0].y * scale);
        for (int index = 1; index < points.length; index++) {
            path.lineTo(offsetX + points[index].x * scale, offsetY + points[index].y * scale);
        }
        path.closePath();
        return path;
    }

    private static Path2D outlineMapped(Point[] points, SolveRenderer.BoardToWorkspace mapping,
            double workspaceScale, double offsetX, double offsetY) {
        Path2D path = new Path2D.Double();
        var first = mapping.map(points[0].x, points[0].y);
        path.moveTo(offsetX + first.x() * workspaceScale, offsetY + first.y() * workspaceScale);
        for (int index = 1; index < points.length; index++) {
            var point = mapping.map(points[index].x, points[index].y);
            path.lineTo(offsetX + point.x() * workspaceScale, offsetY + point.y() * workspaceScale);
        }
        path.closePath();
        return path;
    }

    private static Path2D spriteOutline(BufferedImage image) throws IOException {
        Mat alpha = new Mat(image.getHeight(), image.getWidth(), CvType.CV_8UC1);
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            byte[] row = new byte[image.getWidth()];
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    row[x] = (byte) ((image.getRGB(x, y) >>> 24) > 8 ? 255 : 0);
                }
                alpha.put(y, 0, row);
            }
            Imgproc.findContours(alpha, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            if (contours.isEmpty()) {
                throw new IOException("Cannot outline a piece with an empty silhouette.");
            }
            Path2D path = new Path2D.Double();
            for (MatOfPoint contour : contours) {
                Point[] points = contour.toArray();
                if (points.length > 0) {
                    path.moveTo(points[0].x, points[0].y);
                    for (int index = 1; index < points.length; index++) {
                        path.lineTo(points[index].x, points[index].y);
                    }
                    path.closePath();
                }
            }
            return path;
        } finally {
            contours.forEach(Mat::release);
            hierarchy.release();
            alpha.release();
        }
    }

    private static void drawOutlines(Graphics2D graphics, MovingPiece piece, int uiScale) {
        graphics.setStroke(new BasicStroke(3 * uiScale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(Color.BLACK);
        graphics.draw(piece.sourceOutline());
        graphics.draw(piece.targetOutline());
        graphics.setStroke(new BasicStroke(1.5f * uiScale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(piece.outlineColor());
        graphics.draw(piece.sourceOutline());
        graphics.draw(piece.targetOutline());
        if (piece.flipped()) {
            var bounds = piece.sourceOutline().getBounds2D();
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11 * uiScale));
            int x = (int) Math.round(bounds.getX());
            int y = Math.max(12 * uiScale, (int) Math.round(bounds.getY()) - 3 * uiScale);
            graphics.setColor(Color.BLACK);
            graphics.drawString("FLIP", x + uiScale, y + uiScale);
            graphics.setColor(Color.WHITE);
            graphics.drawString("FLIP", x, y);
        }
    }

    private static void drawPiece(Graphics2D graphics, MovingPiece piece, double progress) {
        graphics.drawImage(piece.image(), pieceTransform(piece, progress), null);
    }

    private static java.awt.geom.AffineTransform pieceTransform(MovingPiece piece, double progress) {
        double x = interpolate(piece.sourceX(), piece.targetX(), progress);
        double y = interpolate(piece.sourceY(), piece.targetY(), progress);
        double size = interpolate(piece.sourceScale(), piece.targetScale(), progress);
        double delta = Math.atan2(Math.sin(piece.targetAngle() - piece.sourceAngle()),
                Math.cos(piece.targetAngle() - piece.sourceAngle()));
        java.awt.geom.AffineTransform transform = new java.awt.geom.AffineTransform();
        transform.translate(x, y);
        transform.rotate(piece.sourceAngle() + progress * delta);
        transform.scale(piece.flipped() ? size * (1 - 2 * progress) : size, size);
        transform.translate(-piece.image().getWidth() / 2.0, -piece.image().getHeight() / 2.0);
        return transform;
    }

    private static void writeFrame(ImageWriter writer, BufferedImage frame, int delay, boolean first)
            throws IOException {
        // Metadata must describe the RGB frame: describing the indexed image would change the color tables.
        IIOMetadata metadata = writer.getDefaultImageMetadata(
                ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_RGB),
                writer.getDefaultWriteParam());
        String format = metadata.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);
        IIOMetadataNode control = child(root, "GraphicControlExtension");
        control.setAttribute("disposalMethod", "none");
        control.setAttribute("delayTime", Integer.toString(delay));
        if (first) {
            IIOMetadataNode extensions = child(root, "ApplicationExtensions");
            IIOMetadataNode loop = new IIOMetadataNode("ApplicationExtension");
            loop.setAttribute("applicationID", "NETSCAPE");
            loop.setAttribute("authenticationCode", "2.0");
            loop.setUserObject(new byte[]{1, 0, 0});
            extensions.appendChild(loop);
        }
        metadata.setFromTree(format, root);
        writer.writeToSequence(new IIOImage(frame, null, metadata), writer.getDefaultWriteParam());
    }

    private static IIOMetadataNode child(IIOMetadataNode root, String name) {
        for (int index = 0; index < root.getLength(); index++) {
            if (root.item(index).getNodeName().equals(name)) {
                return (IIOMetadataNode) root.item(index);
            }
        }
        IIOMetadataNode node = new IIOMetadataNode(name);
        root.appendChild(node);
        return node;
    }

    private static double scale(Mat image, Format format, int margin, int top) {
        int width = format == Format.MP4 ? 1920 - margin * 2 : PANEL_WIDTH;
        int height = format == Format.MP4 ? 1080 - top - margin : PANEL_HEIGHT;
        return Math.min(1, Math.min((double) width / image.cols(), (double) height / image.rows()));
    }

    private static int scaledWidth(Mat image, double scale) {
        return Math.max(1, (int) Math.round(image.cols() * scale));
    }

    private static int scaledHeight(Mat image, double scale) {
        return Math.max(1, (int) Math.round(image.rows() * scale));
    }

    private static BufferedImage image(Mat source) {
        int channels = source.channels();
        BufferedImage image = new BufferedImage(source.cols(), source.rows(),
                channels == 4 ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        byte[] row = new byte[source.cols() * channels];
        for (int y = 0; y < source.rows(); y++) {
            source.get(y, 0, row);
            for (int x = 0; x < source.cols(); x++) {
                int offset = x * channels;
                int alpha = channels == 4 ? row[offset + 3] & 255 : 255;
                image.setRGB(x, y, (alpha << 24) | ((row[offset + 2] & 255) << 16)
                        | ((row[offset + 1] & 255) << 8) | (row[offset] & 255));
            }
        }
        return image;
    }

    private static double interpolate(double from, double to, double progress) {
        return from + (to - from) * progress;
    }

    private record Sprite(
            BufferedImage image, double sourceOffsetX, double sourceOffsetY, double sourceAngle, int area,
            List<SolveRenderer.Point> silhouette) {
    }

    private record MovingPiece(BufferedImage image, double sourceX, double sourceY, double targetX, double targetY,
            double sourceScale, double targetScale, double sourceAngle, double targetAngle,
            Path2D sourceOutline, Path2D targetOutline, Path2D spriteOutline,
            Color outlineColor, boolean flipped, double score) {
    }
}
