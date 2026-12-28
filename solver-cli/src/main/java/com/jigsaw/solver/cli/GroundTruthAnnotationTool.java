package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.imgcodecs.Imgcodecs;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GroundTruthAnnotationTool {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    Review annotate(Path annotationDirectory, Path reviewPath) throws IOException {
        Path detectionsPath = annotationDirectory.resolve("annotations.json");
        Path imagePath = annotationDirectory.resolve("loose-pieces-rectified.jpg");
        Path foregroundPath = annotationDirectory.resolve("loose-pieces-background-removed.png");
        Path absoluteReviewPath = reviewPath.toAbsolutePath().normalize();
        if (List.of(detectionsPath, imagePath, foregroundPath).stream()
                .map(path -> path.toAbsolutePath().normalize())
                .anyMatch(absoluteReviewPath::equals)) {
            throw new IOException("Ground-truth output must not overwrite an annotation input.");
        }
        DatasetAnnotationTool.Annotations detections =
                JSON.readValue(detectionsPath.toFile(), DatasetAnnotationTool.Annotations.class);
        if (detections == null || detections.pieceCandidates() == null) {
            throw new IOException("Machine annotation file contains no piece candidate list: " + detectionsPath);
        }
        Mat image = OpenCvImages.readColor(imagePath);
        Mat rgba = Imgcodecs.imread(foregroundPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat foregroundMask = new Mat();
        try {
            if (rgba.empty() || rgba.channels() != 4) {
                throw new IOException("Expected a four-channel background-removed image at " + foregroundPath);
            }
            if (rgba.cols() != image.cols() || rgba.rows() != image.rows()) {
                throw new IOException("The rectified image and foreground mask dimensions do not match.");
            }
            if (detections.estimatedPieceSize() == null) {
                throw new IOException("No piece-size estimate is available; run annotate before labeling pieces.");
            }
            Core.extractChannel(rgba, foregroundMask, 3);
            BufferedImage preview = ManualRegionAnnotator.createPreview(image);
            double scaleX = (double) preview.getWidth() / image.cols();
            double scaleY = (double) preview.getHeight() / image.rows();
            List<Outline> outlines = loadInitialOutlines(
                    detections, reviewPath, imagePath, image.cols(), image.rows(), scaleX, scaleY);
            PieceBoundaryProposer boundaryProposer = new PieceBoundaryProposer();
            List<Outline> reviewed = ImageAnnotationDialog.reviewPieceOutlines(
                    preview,
                    outlines,
                    click -> proposeOutline(
                            click, image, foregroundMask, detections.estimatedPieceSize(), scaleX, scaleY,
                            boundaryProposer),
                    selection -> proposeOutline(
                            selection, image, foregroundMask, scaleX, scaleY, boundaryProposer));
            Review review = new Review(
                    imagePath.toAbsolutePath().toString(),
                    image.cols(),
                    image.rows(),
                    reviewed.stream().map(outline -> toSourceCoordinates(outline, scaleX, scaleY)).toList());
            Files.createDirectories(absoluteReviewPath.getParent());
            JSON.writeValue(absoluteReviewPath.toFile(), review);
            return review;
        } finally {
            image.release();
            rgba.release();
            foregroundMask.release();
        }
    }

    private static List<Outline> loadInitialOutlines(
            DatasetAnnotationTool.Annotations detections,
            Path reviewPath,
            Path imagePath,
            int imageWidth,
            int imageHeight,
            double scaleX,
            double scaleY) throws IOException {
        Map<String, Outline> previous = new HashMap<>();
        List<Outline> manual = new ArrayList<>();
        Set<String> savedIds = new HashSet<>();
        if (Files.isRegularFile(reviewPath)) {
            Review saved = JSON.readValue(reviewPath.toFile(), Review.class);
            if (saved == null || saved.image() == null || saved.outlines() == null
                    || !saved.image().equals(imagePath.toAbsolutePath().toString())
                    || saved.imageWidth() != imageWidth || saved.imageHeight() != imageHeight) {
                throw new IOException("Existing ground-truth labels belong to a different image.");
            }
            for (Outline outline : saved.outlines()) {
                if (outline.id() == null || outline.source() == null || outline.status() == null
                        || outline.polygon() == null || outline.polygon().size() < 3
                        || outline.polygon().stream().anyMatch(point -> point == null
                                || point.x() < 0 || point.x() >= imageWidth
                                || point.y() < 0 || point.y() >= imageHeight)) {
                    throw new IOException("Existing ground-truth review contains an invalid outline.");
                }
                if (!savedIds.add(outline.id())) {
                    throw new IOException("Existing ground-truth review contains duplicate outline IDs.");
                }
                if (outline.source() == Source.OPENCV) {
                    previous.put(outline.id(), outline);
                } else {
                    manual.add(outline);
                }
            }
        }

        List<Outline> result = new ArrayList<>();
        Set<String> currentIds = new HashSet<>();
        for (DatasetAnnotationTool.PieceCandidateAnnotation candidate : detections.pieceCandidates()) {
            if (!currentIds.add(candidate.id())) {
                throw new IOException("Machine annotation contains duplicate candidate IDs.");
            }
            Outline saved = previous.get(candidate.id());
            List<PixelPoint> polygon = saved == null
                    ? candidate.rectifiedPolygon().stream()
                            .map(point -> new PixelPoint(
                                    (int) Math.round(point.x() * scaleX),
                                    (int) Math.round(point.y() * scaleY)))
                            .toList()
                    : toPreviewCoordinates(saved, scaleX, scaleY).polygon();
            result.add(new Outline(
                    candidate.id(),
                    Source.OPENCV,
                    saved == null ? Status.PENDING : saved.status(),
                    polygon));
        }
        if (!currentIds.containsAll(previous.keySet())) {
            throw new IOException("Existing ground-truth review contains candidates absent from annotations.json.");
        }
        result.addAll(manual.stream().map(outline -> toPreviewCoordinates(outline, scaleX, scaleY)).toList());
        return List.copyOf(result);
    }

    private static List<java.awt.Point> proposeOutline(
            java.awt.Point previewClick,
            Mat image,
            Mat foregroundMask,
            DatasetAnnotationTool.EstimatedPieceSize size,
            double scaleX,
            double scaleY,
            PieceBoundaryProposer boundaryProposer) {
        Point sourceClick = new Point(
                Math.max(0, Math.min(image.cols() - 1, previewClick.x / scaleX)),
                Math.max(0, Math.min(image.rows() - 1, previewClick.y / scaleY)));
        List<Point> proposed = boundaryProposer.propose(
                image, foregroundMask, sourceClick, size.width(), size.height());
        return proposed.stream()
                .map(point -> new java.awt.Point(
                        (int) Math.round(point.x * scaleX),
                        (int) Math.round(point.y * scaleY)))
                .toList();
    }

    private static List<java.awt.Point> proposeOutline(
            java.awt.Rectangle previewSelection,
            Mat image,
            Mat foregroundMask,
            double scaleX,
            double scaleY,
            PieceBoundaryProposer boundaryProposer) {
        int x = Math.max(0, Math.min(image.cols() - 1, (int) Math.floor(previewSelection.x / scaleX)));
        int y = Math.max(0, Math.min(image.rows() - 1, (int) Math.floor(previewSelection.y / scaleY)));
        int width = Math.max(1, Math.min(image.cols() - x,
                (int) Math.ceil(previewSelection.width / scaleX)));
        int height = Math.max(1, Math.min(image.rows() - y,
                (int) Math.ceil(previewSelection.height / scaleY)));
        Point sourceClick = new Point(x + width / 2.0, y + height / 2.0);
        List<Point> proposed = boundaryProposer.propose(
                image, foregroundMask, sourceClick, width, height);
        return proposed.stream()
                .map(point -> new java.awt.Point(
                        (int) Math.round(point.x * scaleX),
                        (int) Math.round(point.y * scaleY)))
                .toList();
    }

    private static Outline toPreviewCoordinates(Outline outline, double scaleX, double scaleY) {
        return new Outline(
                outline.id(),
                outline.source(),
                outline.status(),
                outline.polygon().stream()
                        .map(point -> new PixelPoint(
                                (int) Math.round(point.x() * scaleX),
                                (int) Math.round(point.y() * scaleY)))
                        .toList());
    }

    private static Outline toSourceCoordinates(Outline outline, double scaleX, double scaleY) {
        return new Outline(
                outline.id(),
                outline.source(),
                outline.status(),
                outline.polygon().stream()
                        .map(point -> new PixelPoint(
                                (int) Math.round(point.x() / scaleX),
                                (int) Math.round(point.y() / scaleY)))
                        .toList());
    }

    record Review(String image, int imageWidth, int imageHeight, List<Outline> outlines) {
    }

    record Outline(String id, Source source, Status status, List<PixelPoint> polygon) {
    }

    record PixelPoint(int x, int y) {
    }

    enum Source {
        OPENCV,
        MANUAL
    }

    enum Status {
        PENDING,
        CONFIRMED,
        REJECTED
    }
}
