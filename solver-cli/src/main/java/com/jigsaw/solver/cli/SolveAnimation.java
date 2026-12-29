package com.jigsaw.solver.cli;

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

import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.IIOImage;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

final class SolveAnimation {
    private static final int PANEL_WIDTH = 960;
    private static final int PANEL_HEIGHT = 600;
    private static final int MARGIN = 12;
    private static final int TOP = 42;
    private static final int STEPS = 8;
    private static final double MAXIMUM_PIECE_SIZE_FACTOR = 1.25;

    private SolveAnimation() {
    }

    static void write(
            Path output, Mat workspace, Mat board, List<BoardPieceTracer.BoundaryTrace> gaps,
            PerspectiveCropper.WorkspaceMapping boardMapping,
            DatasetAnnotationTool.EstimatedPieceSize boardPieceSize,
            DatasetAnnotationTool.EstimatedPieceSize workspacePieceSize,
            List<PieceCandidate> candidates, List<DatasetAnnotationTool.PieceCandidateAnnotation> annotations,
            Map<String, Mat> canonicalPieces, List<BoardSlotMatcher.BoardSlotMatch> matches) throws IOException {
        if ((boardPieceSize != null && (boardPieceSize.width() <= 0 || boardPieceSize.height() <= 0))
                || (workspacePieceSize != null
                        && (workspacePieceSize.width() <= 0 || workspacePieceSize.height() <= 0))) {
            throw new IOException("Cannot animate with an invalid estimated piece size.");
        }
        double workspaceScale = scale(workspace);
        double boardScale = boardMapping == null ? 0 : boardMapping.scale() * workspaceScale;
        double typicalWorkspaceSize = workspacePieceSize != null
                ? Math.max(workspacePieceSize.width(), workspacePieceSize.height())
                : candidates.stream().mapToInt(candidate ->
                        Math.max(candidate.pixelBounds().width, candidate.pixelBounds().height))
                        .sorted().skip(candidates.size() / 2).findFirst().orElse(0);
        Map<String, PieceCandidate> candidatesById = new HashMap<>();
        candidates.forEach(candidate -> candidatesById.put(candidate.piece().id(), candidate));
        Map<String, DatasetAnnotationTool.PieceCandidateAnnotation> annotationsById = new HashMap<>();
        annotations.forEach(annotation -> annotationsById.put(annotation.id(), annotation));
        List<MovingPiece> pieces = new ArrayList<>();
        Mat mask = Mat.zeros(workspace.rows(), workspace.cols(), CvType.CV_8UC1);
        Mat resizedWorkspace = new Mat();
        Mat resizedMask = new Mat();
        Mat cleanedWorkspace = new Mat();
        try {
            for (BoardSlotMatcher.BoardSlotMatch match : matches) {
                PieceCandidate candidate = candidatesById.get(match.pieceId());
                DatasetAnnotationTool.PieceCandidateAnnotation annotation = annotationsById.get(match.pieceId());
                int slotIndex;
                try {
                    if (!match.slotId().startsWith("slot-")) {
                        throw new NumberFormatException();
                    }
                    slotIndex = Integer.parseInt(match.slotId().substring(5)) - 1;
                } catch (NumberFormatException exception) {
                    throw new IOException("Invalid animation slot ID: " + match.slotId(), exception);
                }
                if (candidate == null || annotation == null || board == null || boardMapping == null
                        || slotIndex < 0 || slotIndex >= gaps.size()) {
                    throw new IOException("Animation cannot locate a suggested piece or board slot: "
                            + match.pieceId() + ", " + match.slotId());
                }
                Imgproc.fillPoly(mask, List.of(candidate.contour()), new Scalar(255));
                Mat canonical = canonicalPieces.get(match.pieceId());
                Sprite sprite = canonical == null
                        ? spriteFromWorkspace(workspace, candidate)
                        : spriteFromCanonical(canonical, annotation.canonicalRotationDegrees());
                Rect source = candidate.pixelBounds();
                Rect target = gaps.get(slotIndex).bounds();
                double sourceFactor = canonical == null ? 1 : sourceScale(sprite, candidate);
                double sourceX = MARGIN + (source.x + source.width / 2.0
                        + sprite.sourceOffsetX() * sourceFactor) * workspaceScale;
                double sourceY = TOP + (source.y + source.height / 2.0
                        + sprite.sourceOffsetY() * sourceFactor) * workspaceScale;
                double targetWorkspaceX = boardMapping.x() + (target.x + target.width / 2.0) * boardMapping.scale();
                double targetWorkspaceY = boardMapping.y() + (target.y + target.height / 2.0) * boardMapping.scale();
                if (targetWorkspaceX < 0 || targetWorkspaceX >= workspace.cols()
                        || targetWorkspaceY < 0 || targetWorkspaceY >= workspace.rows()) {
                    throw new IOException("Suggested slot " + match.slotId()
                            + " is outside the saved workspace; select a loose-piece region covering the board.");
                }
                double targetX = MARGIN + targetWorkspaceX * workspaceScale;
                double targetY = TOP + targetWorkspaceY * workspaceScale;
                double destinationScale = workspaceScale * sourceFactor;
                if (boardPieceSize != null && typicalWorkspaceSize > 0) {
                    double typicalBoardSize = Math.max(boardPieceSize.width(), boardPieceSize.height());
                    double angle = Math.toRadians(match.rotationDegrees());
                    double rotatedWidth = Math.abs(sprite.image().getWidth() * Math.cos(angle))
                            + Math.abs(sprite.image().getHeight() * Math.sin(angle));
                    double rotatedHeight = Math.abs(sprite.image().getWidth() * Math.sin(angle))
                            + Math.abs(sprite.image().getHeight() * Math.cos(angle));
                    destinationScale = boardScale * Math.min(typicalBoardSize / typicalWorkspaceSize * sourceFactor,
                            MAXIMUM_PIECE_SIZE_FACTOR * typicalBoardSize / Math.max(rotatedWidth, rotatedHeight));
                }
                pieces.add(new MovingPiece(sprite.image(), sourceX, sourceY, targetX, targetY,
                        workspaceScale * sourceFactor, destinationScale, sprite.sourceAngle(),
                        -Math.toRadians(match.rotationDegrees()),
                        outline(candidate.contour().toArray(), workspaceScale, MARGIN, TOP),
                        outline(gaps.get(slotIndex).polygon(), boardScale,
                                MARGIN + boardMapping.x() * workspaceScale,
                                TOP + boardMapping.y() * workspaceScale),
                        Color.getHSBColor((float) ((pieces.size() * 0.61803398875) % 1), 0.9f, 1)));
            }

            Size workspaceSize = new Size(scaledWidth(workspace, workspaceScale),
                    scaledHeight(workspace, workspaceScale));
            Imgproc.resize(workspace, resizedWorkspace, workspaceSize);
            Imgproc.resize(mask, resizedMask, workspaceSize, 0, 0, Imgproc.INTER_NEAREST);
            if (pieces.isEmpty()) {
                resizedWorkspace.copyTo(cleanedWorkspace);
            } else {
                Photo.inpaint(resizedWorkspace, resizedMask, cleanedWorkspace, 3, Photo.INPAINT_TELEA);
            }
            BufferedImage background = image(cleanedWorkspace);
            int width = MARGIN * 2 + background.getWidth();
            int height = TOP + background.getHeight() + MARGIN;
            writeFrames(output, width, height, background, pieces);
        } finally {
            mask.release();
            resizedWorkspace.release();
            resizedMask.release();
            cleanedWorkspace.release();
        }
    }

    private static double sourceScale(Sprite sprite, PieceCandidate candidate) throws IOException {
        Rect bounds = candidate.pixelBounds();
        Point[] points = candidate.contour().toArray();
        for (Point point : points) {
            point.x -= bounds.x;
            point.y -= bounds.y;
        }
        MatOfPoint contour = new MatOfPoint(points);
        Mat mask = Mat.zeros(bounds.height, bounds.width, CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, List.of(contour), new Scalar(255));
            int area = Core.countNonZero(mask);
            if (area == 0) {
                throw new IOException("Cannot animate a piece with an empty source silhouette: "
                        + candidate.piece().id());
            }
            return Math.sqrt((double) area / sprite.area());
        } finally {
            contour.release();
            mask.release();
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
                    Math.sin(angle) * dx + Math.cos(angle) * dy, angle, Core.countNonZero(binary));
        } finally {
            alpha.release();
            binary.release();
            nonzero.release();
        }
    }

    private static Sprite spriteFromWorkspace(Mat workspace, PieceCandidate candidate) {
        Rect bounds = candidate.pixelBounds();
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
            for (Point point : candidate.contour().toArray()) {
                polygon.addPoint((int) Math.round(point.x - bounds.x), (int) Math.round(point.y - bounds.y));
            }
            graphics.setClip(polygon);
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return new Sprite(sprite, 0, 0, 0, 0);
    }

    private static void writeFrames(Path output, int width, int height, BufferedImage workspace,
            List<MovingPiece> pieces) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
        if (!writers.hasNext()) {
            throw new IOException("No GIF image writer is available.");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(output.toFile())) {
            if (stream == null) {
                throw new IOException("Could not open GIF output: " + output);
            }
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
            writeFrame(writer, frame(width, height, workspace, pieces, 0, 0), 100, true);
            for (int index = 0; index < pieces.size(); index++) {
                for (int step = 1; step <= STEPS; step++) {
                    writeFrame(writer, frame(width, height, workspace, pieces, index,
                            (double) step / STEPS), 10, false);
                }
            }
            if (!pieces.isEmpty()) {
                writeFrame(writer, frame(width, height, workspace, pieces, pieces.size(), 0), 200, false);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
    }

    private static BufferedImage frame(int width, int height, BufferedImage workspace,
            List<MovingPiece> pieces, int movingIndex, double progress) {
        BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = frame.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setColor(new Color(32, 32, 32));
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
            graphics.drawString(pieces.isEmpty() ? "No board-slot suggestions available"
                    : "Suggested placements - not confirmed", MARGIN, 19);
            graphics.drawImage(workspace, MARGIN, TOP, null);
            for (int index = 0; index < pieces.size(); index++) {
                double position = index < movingIndex ? 1 : index == movingIndex ? progress : 0;
                if (position > 0) {
                    drawConnection(graphics, pieces.get(index), position);
                }
            }
            for (int index = 0; index < pieces.size(); index++) {
                double position = index < movingIndex ? 1 : index == movingIndex ? progress : 0;
                drawPiece(graphics, pieces.get(index), position);
            }
            for (MovingPiece piece : pieces) {
                drawOutlines(graphics, piece);
            }
        } finally {
            graphics.dispose();
        }
        return frame;
    }

    private static void drawConnection(Graphics2D graphics, MovingPiece piece, double progress) {
        Line2D line = new Line2D.Double(piece.sourceX(), piece.sourceY(),
                interpolate(piece.sourceX(), piece.targetX(), progress),
                interpolate(piece.sourceY(), piece.targetY(), progress));
        graphics.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(Color.BLACK);
        graphics.draw(line);
        graphics.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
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

    private static void drawOutlines(Graphics2D graphics, MovingPiece piece) {
        graphics.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(Color.BLACK);
        graphics.draw(piece.sourceOutline());
        graphics.draw(piece.targetOutline());
        graphics.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(piece.outlineColor());
        graphics.draw(piece.sourceOutline());
        graphics.draw(piece.targetOutline());
    }

    private static void drawPiece(Graphics2D graphics, MovingPiece piece, double progress) {
        double x = interpolate(piece.sourceX(), piece.targetX(), progress);
        double y = interpolate(piece.sourceY(), piece.targetY(), progress);
        double size = interpolate(piece.sourceScale(), piece.targetScale(), progress);
        double delta = Math.atan2(Math.sin(piece.targetAngle() - piece.sourceAngle()),
                Math.cos(piece.targetAngle() - piece.sourceAngle()));
        java.awt.geom.AffineTransform transform = new java.awt.geom.AffineTransform();
        transform.translate(x, y);
        transform.rotate(piece.sourceAngle() + progress * delta);
        transform.scale(size, size);
        transform.translate(-piece.image().getWidth() / 2.0, -piece.image().getHeight() / 2.0);
        graphics.drawImage(piece.image(), transform, null);
    }

    private static void writeFrame(ImageWriter writer, BufferedImage frame, int delay, boolean first)
            throws IOException {
        IIOMetadata metadata = writer.getDefaultImageMetadata(
                ImageTypeSpecifier.createFromRenderedImage(frame), writer.getDefaultWriteParam());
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
            loop.setUserObject(new byte[] {1, 0, 0});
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

    private static double scale(Mat image) {
        return Math.min(1, Math.min((double) PANEL_WIDTH / image.cols(), (double) PANEL_HEIGHT / image.rows()));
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
            BufferedImage image, double sourceOffsetX, double sourceOffsetY, double sourceAngle, int area) {
    }

    private record MovingPiece(BufferedImage image, double sourceX, double sourceY, double targetX, double targetY,
            double sourceScale, double targetScale, double sourceAngle, double targetAngle,
            Path2D sourceOutline, Path2D targetOutline, Color outlineColor) {
    }
}
