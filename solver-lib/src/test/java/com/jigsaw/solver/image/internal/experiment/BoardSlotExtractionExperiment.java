package com.jigsaw.solver.image.internal.experiment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunPublication;

final class BoardSlotExtractionExperiment {
    private static final int MAXIMUM_ANALYSIS_DIMENSION = 1800;
    private static final int[] SEARCH_ROTATIONS = {0, 45, 90, 135, 180, 225, 270, 315};
    private static final int MAXIMUM_DISPLAYED_PLACEMENTS = 24;
    private static final double MAXIMUM_SINGLE_GAP_AREA_RATIO = 1.35;
    private static final double MINIMUM_SINGLE_GAP_IOU = 0.40;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    ExperimentReport run(Path annotationDirectory) throws IOException {
        return run(annotationDirectory, SlotAlgorithm.ALL);
    }

    ExperimentReport run(Path annotationDirectory, SlotAlgorithm algorithm) throws IOException {
        if (algorithm == null) {
            throw new IllegalArgumentException("A slot extraction algorithm must be selected.");
        }
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        requireFiles(annotationsPath);
        JsonNode annotations = JSON.readTree(annotationsPath.toFile());
        if (annotations.path("formatVersion").asInt() != 1
                || !annotations.path("artifactDirectory").isTextual()) {
            throw new IOException("Unsupported annotation format: " + annotationsPath);
        }
        Path artifacts = RunPublication.resolveArtifactDirectory(
                annotationDirectory, annotations.path("artifactDirectory").asText());
        Path boardPath = artifacts.resolve("board-region.jpg");
        Path maskPath = artifacts.resolve("board-region-background-removed.png");
        requireFiles(boardPath, maskPath);
        JsonNode traces = annotations.path("boardTrace");
        double workspacePieceWidth = requiredPositiveDouble(
                annotations.path("estimatedPieceSize"), "width", annotationsPath);
        double workspacePieceHeight = requiredPositiveDouble(
                annotations.path("estimatedPieceSize"), "height", annotationsPath);
        double boardPieceWidth = requiredPositiveDouble(
                traces.path("estimatedPieceSize"), "width", annotationsPath);
        double boardPieceHeight = requiredPositiveDouble(
                traces.path("estimatedPieceSize"), "height", annotationsPath);

        Mat board = OpenCvImages.readColor(boardPath);
        Mat rgbaMask = Imgcodecs.imread(maskPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat foregroundMask = new Mat();
        Mat voidMask = new Mat();
        Mat boardSmall = new Mat();
        Mat foregroundSmall = new Mat();
        Mat voidSmall = new Mat();
        try {
            if (rgbaMask.empty() || rgbaMask.channels() != 4
                    || rgbaMask.cols() != board.cols() || rgbaMask.rows() != board.rows()) {
                throw new IOException(
                        "Background-removed board image must be an RGBA image matching board-region.jpg.");
            }
            Core.extractChannel(rgbaMask, foregroundMask, 3);
            Imgproc.threshold(foregroundMask, foregroundMask, 127, 255, Imgproc.THRESH_BINARY);
            Core.bitwise_not(foregroundMask, voidMask);

            double scale = Math.min(1, (double) MAXIMUM_ANALYSIS_DIMENSION
                    / Math.max(board.cols(), board.rows()));
            Size analysisSize = new Size(
                    Math.max(1, Math.round(board.cols() * scale)),
                    Math.max(1, Math.round(board.rows() * scale)));
            Imgproc.resize(board, boardSmall, analysisSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(foregroundMask, foregroundSmall, analysisSize, 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.resize(voidMask, voidSmall, analysisSize, 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.threshold(voidSmall, voidSmall, 127, 1, Imgproc.THRESH_BINARY);

            double pitchX = estimatePitch(boardSmall.cols(), boardPieceWidth * scale);
            double pitchY = estimatePitch(boardSmall.rows(), boardPieceHeight * scale);
            boolean allAlgorithms = algorithm == SlotAlgorithm.ALL;
            List<SlotAlgorithm> methods = allAlgorithms
                    ? SlotAlgorithm.comparisonMethods()
                    : List.of(algorithm);
            boolean needsGrid = allAlgorithms || methods.contains(SlotAlgorithm.GRID)
                    || methods.contains(SlotAlgorithm.HYBRID);
            boolean needsPieceMasks = allAlgorithms || methods.contains(SlotAlgorithm.PIECE_MASK)
                    || methods.contains(SlotAlgorithm.HYBRID);

            GridResult emptyGrid = new GridResult(List.of(), 0, 0, 0);
            GridResult grid = needsGrid
                    ? splitWithGridCells(foregroundSmall, pitchX, pitchY)
                    : emptyGrid;

            List<Template> templates = List.of();
            DirectSearchResult directSearch = new DirectSearchResult(List.of(), List.of());
            if (needsPieceMasks) {
                templates = loadTemplates(
                        annotations.path("pieceCandidates"), artifacts,
                        boardPieceWidth / workspacePieceWidth * scale,
                        boardPieceHeight / workspacePieceHeight * scale);
                try {
                    directSearch = findDirectMaskPlacements(voidSmall, templates, pitchX, pitchY);
                } finally {
                    templates.forEach(template -> template.mask().release());
                }
            }
            HybridResult hybrid = methods.contains(SlotAlgorithm.HYBRID) || allAlgorithms
                    ? combineGridAndDirectFits(grid.slots(), directSearch.candidates())
                    : new HybridResult(List.of(), List.of(), 0, 0);
            List<Placement> placements = directSearch.displayed();

            Map<SlotAlgorithm, Mat> previews = new EnumMap<>(SlotAlgorithm.class);
            Mat comparison = null;
            try {
                for (SlotAlgorithm method : methods) {
                    Mat preview = boardSmall.clone();
                    drawPreview(preview, method, traces.path("gaps"), scale, grid, placements, hybrid);
                    previews.put(method, preview);
                }
                if (allAlgorithms) {
                    comparison = createComparison(
                            methods.stream().map(previews::get).toArray(Mat[]::new),
                            methods.stream().map(method -> method.title(
                                    traces.path("gaps").size(), grid.slots().size(),
                                    placements.size(), hybrid.refinedPlacements().size())).toArray(String[]::new));
                    for (SlotAlgorithm method : methods) {
                        OpenCvImages.writeImage(
                                annotationDirectory.resolve(method.previewFileName()), previews.get(method));
                    }
                    OpenCvImages.writeImage(annotationDirectory.resolve("slot-experiment-comparison.jpg"), comparison);
                } else {
                    Mat selectedPreview = previews.get(algorithm);
                    OpenCvImages.writeImage(
                            annotationDirectory.resolve(algorithm.previewFileName()), selectedPreview);
                    OpenCvImages.writeImage(
                            annotationDirectory.resolve("slot-experiment-selected.jpg"), selectedPreview);
                }
            } finally {
                previews.values().forEach(Mat::release);
                if (comparison != null) {
                    comparison.release();
                }
            }

            int currentGapCount = traces.path("gaps").size();
            int selectedCandidateCount = selectedCandidateCount(
                    algorithm, currentGapCount, grid.slots().size(), placements.size(), hybrid.slots().size());
            ExperimentReport report = new ExperimentReport(
                    algorithm.cliName(), methods.stream().map(SlotAlgorithm::cliName).toList(),
                    selectedCandidateCount,
                    board.cols(), board.rows(), scale, pitchX, pitchY,
                    grid.phaseX(), grid.phaseY(), grid.markerCount(),
                    currentGapCount, grid.slots().size(),
                    templates.size(), placements.size(), MAXIMUM_DISPLAYED_PLACEMENTS,
                    hybrid.refinedPlacements().size(), hybrid.replacedGridSlots(), hybrid.addedSlots(),
                    placements.stream().limit(10).map(Placement::summary).toList(),
                    hybrid.refinedPlacements().stream().map(Placement::summary).toList());
            JSON.writeValue(annotationDirectory.resolve("slot-experiment-report.json").toFile(), report);
            return report;
        } finally {
            board.release();
            rgbaMask.release();
            foregroundMask.release();
            voidMask.release();
            boardSmall.release();
            foregroundSmall.release();
            voidSmall.release();
        }
    }

    static GridResult splitWithGridCells(Mat foreground, double pitchX, double pitchY) {
        if (foreground.empty() || foreground.channels() != 1
                || !Double.isFinite(pitchX) || !Double.isFinite(pitchY) || pitchX < 4 || pitchY < 4) {
            throw new IllegalArgumentException(
                    "Grid splitting requires a one-channel mask and positive piece pitches.");
        }
        Mat voidMask = new Mat();
        Mat distance = new Mat();
        Mat foregroundMask = new Mat();
        Mat contourInput = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.threshold(foreground, foregroundMask, 127, 255, Imgproc.THRESH_BINARY);
            Core.bitwise_not(foregroundMask, voidMask);
            Imgproc.distanceTransform(voidMask, distance, Imgproc.DIST_L2, 3);
            double[] phase = bestGridPhase(distance, pitchX, pitchY);
            float[] distances = new float[(int) distance.total()];
            distance.get(0, 0, distances);
            int markerCount = 0;
            double minimumSeedDistance = Math.max(3, Math.min(pitchX, pitchY) * 0.16);
            double expectedArea = pitchX * pitchY;
            List<TraceCandidate> candidates = new ArrayList<>();
            for (double centerY = phase[1] + pitchY / 2; centerY < foreground.rows(); centerY += pitchY) {
                for (double centerX = phase[0] + pitchX / 2; centerX < foreground.cols(); centerX += pitchX) {
                    int x = (int) Math.round(centerX);
                    int y = (int) Math.round(centerY);
                    if (x < 0 || y < 0 || x >= foreground.cols() || y >= foreground.rows()
                            || distances[y * foreground.cols() + x] < minimumSeedDistance) {
                        continue;
                    }
                    markerCount++;
                    int left = Math.max(0, (int) Math.round(centerX - pitchX / 2));
                    int top = Math.max(0, (int) Math.round(centerY - pitchY / 2));
                    int right = Math.min(foreground.cols(), (int) Math.round(centerX + pitchX / 2));
                    int bottom = Math.min(foreground.rows(), (int) Math.round(centerY + pitchY / 2));
                    if (right <= left || bottom <= top) {
                        continue;
                    }
                    Mat cellVoid = voidMask.submat(new Rect(left, top, right - left, bottom - top));
                    try {
                        cellVoid.copyTo(contourInput);
                        Imgproc.findContours(
                                contourInput, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                        for (MatOfPoint contour : contours) {
                            double area = Math.abs(Imgproc.contourArea(contour));
                            Rect localBounds = Imgproc.boundingRect(contour);
                            if (area < expectedArea * 0.12
                                    || localBounds.width < pitchX * 0.18 || localBounds.height < pitchY * 0.18) {
                                continue;
                            }
                            Point[] points = contour.toArray();
                            for (Point point : points) {
                                point.x += left;
                                point.y += top;
                            }
                            candidates.add(new TraceCandidate(
                                    points,
                                    new Rect(left + localBounds.x, top + localBounds.y,
                                            localBounds.width, localBounds.height),
                                    area / expectedArea));
                        }
                    } finally {
                        cellVoid.release();
                        contours.forEach(MatOfPoint::release);
                        contours.clear();
                    }
                }
            }

            candidates.sort(Comparator.comparingInt((TraceCandidate candidate) -> candidate.bounds().y)
                    .thenComparingInt(candidate -> candidate.bounds().x));
            List<BoardPieceTracer.BoundaryTrace> slots = candidates.stream()
                    .map(candidate -> new BoardPieceTracer.BoundaryTrace(
                            candidate.points(), candidate.bounds(), Math.min(1, candidate.areaRatio())))
                    .toList();
            return new GridResult(slots, markerCount, phase[0], phase[1]);
        } finally {
            voidMask.release();
            distance.release();
            foregroundMask.release();
            contourInput.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    static TemplateFit bestTemplateFit(Mat voidMask, Mat template) {
        if (voidMask.empty() || voidMask.channels() != 1 || template.empty() || template.channels() != 1
                || template.cols() > voidMask.cols() || template.rows() > voidMask.rows()) {
            throw new IllegalArgumentException("Template fit requires compatible one-channel masks.");
        }
        Mat intersection = new Mat();
        Mat voidArea = new Mat();
        Mat ones = new Mat(template.rows(), template.cols(), CvType.CV_8UC1, new Scalar(1));
        try {
            Imgproc.matchTemplate(voidMask, template, intersection, Imgproc.TM_CCORR);
            Imgproc.matchTemplate(voidMask, ones, voidArea, Imgproc.TM_CCORR);
            float[] intersections = new float[(int) intersection.total()];
            float[] voidAreas = new float[(int) voidArea.total()];
            intersection.get(0, 0, intersections);
            voidArea.get(0, 0, voidAreas);
            int templateArea = Core.countNonZero(template);
            double bestIou = -1;
            double bestInside = 0;
            int bestX = 0;
            int bestY = 0;
            for (int y = 0; y < intersection.rows(); y++) {
                for (int x = 0; x < intersection.cols(); x++) {
                    int index = y * intersection.cols() + x;
                    double overlap = intersections[index];
                    double union = templateArea + voidAreas[index] - overlap;
                    double iou = union <= 0 ? 0 : overlap / union;
                    double inside = templateArea <= 0 ? 0 : overlap / templateArea;
                    if (iou > bestIou) {
                        bestIou = iou;
                        bestInside = inside;
                        bestX = x;
                        bestY = y;
                    }
                }
            }
            return new TemplateFit(bestX, bestY, Math.max(0, bestIou), bestInside);
        } finally {
            intersection.release();
            voidArea.release();
            ones.release();
        }
    }

    private static Region directRegion(
            Mat stats, int component, Mat voidMask, double expectedArea, double pitchX, double pitchY) {
        int x = (int) stats.get(component, Imgproc.CC_STAT_LEFT)[0];
        int y = (int) stats.get(component, Imgproc.CC_STAT_TOP)[0];
        int width = (int) stats.get(component, Imgproc.CC_STAT_WIDTH)[0];
        int height = (int) stats.get(component, Imgproc.CC_STAT_HEIGHT)[0];
        int area = (int) stats.get(component, Imgproc.CC_STAT_AREA)[0];
        if (x == 0 || y == 0 || x + width >= voidMask.cols() || y + height >= voidMask.rows()
                || area < expectedArea * 0.12
                || width < pitchX * 0.25 || height < pitchY * 0.25) {
            return null;
        }
        return new Region(component, new Rect(x, y, width, height), area / expectedArea);
    }

    private static DirectSearchResult findDirectMaskPlacements(
            Mat voidMask, List<Template> templates, double pitchX, double pitchY) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            int componentCount = Imgproc.connectedComponentsWithStats(
                    voidMask, labels, stats, centroids, 8, CvType.CV_32S);
            double expectedArea = pitchX * pitchY;
            List<Region> regions = new ArrayList<>();
            for (int component = 1; component < componentCount; component++) {
                Region region = directRegion(stats, component, voidMask, expectedArea, pitchX, pitchY);
                if (region != null) {
                    regions.add(region);
                }
            }

            List<Placement> candidates = new ArrayList<>();
            for (Template template : templates) {
                Placement bestForTemplateAndRegion;
                for (Region region : regions) {
                    bestForTemplateAndRegion = null;
                    for (int angle : SEARCH_ROTATIONS) {
                        Mat rotated = rotate(template.mask(), angle);
                        try {
                            if (rotated.cols() > region.bounds().width || rotated.rows() > region.bounds().height) {
                                continue;
                            }
                            Mat regionMask = voidMask.submat(region.bounds());
                            try {
                                TemplateFit fit = bestTemplateFit(regionMask, rotated);
                                if (fit.inside() < 0.65) {
                                    continue;
                                }
                                Placement candidate = new Placement(
                                        template.id(), region.id(),
                                        new Rect(region.bounds().x + fit.x(), region.bounds().y + fit.y(),
                                                rotated.cols(), rotated.rows()),
                                        angle, fit.iou(), fit.inside(), region.areaRatio(),
                                        contourPoints(rotated));
                                if (bestForTemplateAndRegion == null
                                        || candidate.iou() > bestForTemplateAndRegion.iou()) {
                                    bestForTemplateAndRegion = candidate;
                                }
                            } finally {
                                regionMask.release();
                            }
                        } finally {
                            rotated.release();
                        }
                    }
                    if (bestForTemplateAndRegion != null) {
                        candidates.add(bestForTemplateAndRegion);
                    }
                }
            }

            candidates.sort(Comparator.comparingDouble(Placement::iou).reversed());
            List<Placement> selected = new ArrayList<>();
            Set<String> usedPieces = new HashSet<>();
            for (Placement candidate : candidates) {
                if (candidate.iou() < 0.08 || selected.size() >= MAXIMUM_DISPLAYED_PLACEMENTS
                        || usedPieces.contains(candidate.pieceId())
                        || selected.stream().anyMatch(existing -> rectangleOverlap(
                                existing.bounds(), candidate.bounds()) > 0.20)) {
                    continue;
                }
                selected.add(candidate);
                usedPieces.add(candidate.pieceId());
            }
            return new DirectSearchResult(List.copyOf(candidates), List.copyOf(selected));
        } finally {
            labels.release();
            stats.release();
            centroids.release();
        }
    }

    private static List<Template> loadTemplates(
            JsonNode candidates,
            Path annotationDirectory,
            double scaleX,
            double scaleY) throws IOException {
        if (candidates == null || !candidates.isArray()) {
            throw new IOException("Annotation file contains no piece candidate list.");
        }
        List<Template> templates = new ArrayList<>();
        try {
            for (JsonNode candidate : candidates) {
                String id = candidate.path("id").asText(null);
                String imageFile = candidate.path("imageFile").asText(null);
                if (id == null || id.isBlank() || imageFile == null || imageFile.isBlank()) {
                    throw new IOException("Annotation file contains a piece without an ID or image file.");
                }
                Path imagePath = annotationDirectory.resolve(imageFile).normalize();
                if (!imagePath.startsWith(annotationDirectory.normalize())) {
                    throw new IOException("Piece image path escapes the annotation folder.");
                }
                Mat image = Imgcodecs.imread(imagePath.toString(), Imgcodecs.IMREAD_UNCHANGED);
                Mat alpha = new Mat();
                Mat binary = new Mat();
                Mat nonZero = new Mat();
                Mat content = null;
                Mat resized = new Mat();
                Mat template = new Mat();
                try {
                    if (image.empty() || image.channels() != 4) {
                        throw new IOException("Piece cutout must be an RGBA image: " + imagePath);
                    }
                    Core.extractChannel(image, alpha, 3);
                    Imgproc.threshold(alpha, binary, 8, 255, Imgproc.THRESH_BINARY);
                    Core.findNonZero(binary, nonZero);
                    if (nonZero.empty()) {
                        throw new IOException("Piece cutout has an empty alpha mask: " + imagePath);
                    }
                    Rect contentBounds = Imgproc.boundingRect(nonZero);
                    content = binary.submat(contentBounds);
                    int width = Math.max(1, (int) Math.round(content.cols() * scaleX));
                    int height = Math.max(1, (int) Math.round(content.rows() * scaleY));
                    Imgproc.resize(content, resized, new Size(width, height), 0, 0, Imgproc.INTER_NEAREST);
                    Imgproc.threshold(resized, template, 127, 1, Imgproc.THRESH_BINARY);
                    templates.add(new Template(id, template));
                    template = null;
                } finally {
                    image.release();
                    alpha.release();
                    binary.release();
                    nonZero.release();
                    if (content != null) {
                        content.release();
                    }
                    resized.release();
                    if (template != null) {
                        template.release();
                    }
                }
            }
            return templates;
        } catch (IOException | RuntimeException | Error exception) {
            templates.forEach(template -> template.mask().release());
            throw exception;
        }
    }

    private static Mat rotate(Mat source, int angle) {
        if (angle == 0) {
            return source.clone();
        }
        double radians = Math.toRadians(angle);
        int width = Math.max(1, (int) Math.ceil(
                Math.abs(source.cols() * Math.cos(radians)) + Math.abs(source.rows() * Math.sin(radians))));
        int height = Math.max(1, (int) Math.ceil(
                Math.abs(source.rows() * Math.cos(radians)) + Math.abs(source.cols() * Math.sin(radians))));
        Point center = new Point(source.cols() / 2.0, source.rows() / 2.0);
        Mat transform = Imgproc.getRotationMatrix2D(center, angle, 1);
        Mat rotated = new Mat();
        try {
            double[] translation = transform.get(0, 2);
            transform.put(0, 2, translation[0] + width / 2.0 - center.x);
            translation = transform.get(1, 2);
            transform.put(1, 2, translation[0] + height / 2.0 - center.y);
            Imgproc.warpAffine(source, rotated, transform, new Size(width, height),
                    Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
            return rotated;
        } catch (RuntimeException | Error exception) {
            rotated.release();
            throw exception;
        } finally {
            transform.release();
        }
    }

    private static Point[] contourPoints(Mat mask) {
        Mat input = mask.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(input, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            if (contours.isEmpty()) {
                return new Point[0];
            }
            MatOfPoint largest = contours.stream()
                    .max(Comparator.comparingDouble(Imgproc::contourArea))
                    .orElseThrow();
            return largest.toArray();
        } finally {
            input.release();
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static double[] bestGridPhase(Mat distance, double pitchX, double pitchY) {
        float[] values = new float[(int) distance.total()];
        distance.get(0, 0, values);
        int stepX = Math.max(1, (int) Math.round(pitchX / 60));
        int stepY = Math.max(1, (int) Math.round(pitchY / 60));
        double bestScore = -1;
        double bestX = 0;
        double bestY = 0;
        double cap = Math.min(pitchX, pitchY) * 0.48;
        for (int phaseY = 0; phaseY < Math.ceil(pitchY); phaseY += stepY) {
            for (int phaseX = 0; phaseX < Math.ceil(pitchX); phaseX += stepX) {
                double score = 0;
                for (double y = phaseY + pitchY / 2; y < distance.rows(); y += pitchY) {
                    for (double x = phaseX + pitchX / 2; x < distance.cols(); x += pitchX) {
                        int sampleX = Math.min(distance.cols() - 1, (int) Math.round(x));
                        int sampleY = Math.min(distance.rows() - 1, (int) Math.round(y));
                        score += Math.min(cap, values[sampleY * distance.cols() + sampleX]);
                    }
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestX = phaseX;
                    bestY = phaseY;
                }
            }
        }
        return new double[]{bestX, bestY};
    }

    private static double estimatePitch(int boardLength, double estimatedPieceLength) {
        int pieceCount = Math.max(1, (int) Math.round(boardLength / estimatedPieceLength));
        return (double) boardLength / pieceCount;
    }

    private static void drawCurrentGaps(Mat preview, JsonNode gaps, double scale) {
        if (gaps == null || !gaps.isArray()) {
            return;
        }
        int index = 0;
        for (JsonNode gap : gaps) {
            Point[] points = readScaledPoints(gap.path("polygon"), scale);
            drawPolygon(preview, points, new Scalar(0, 0, 255), "c" + (++index));
        }
    }

    private static void drawGridSlots(Mat preview, List<BoardPieceTracer.BoundaryTrace> slots) {
        drawSlots(preview, slots, new Scalar(0, 220, 0), "g");
    }

    private static void drawPreview(
            Mat preview,
            SlotAlgorithm algorithm,
            JsonNode gaps,
            double scale,
            GridResult grid,
            List<Placement> placements,
            HybridResult hybrid) {
        switch (algorithm) {
            case CONNECTED_COMPONENTS -> drawCurrentGaps(preview, gaps, scale);
            case GRID -> drawGridSlots(preview, grid.slots());
            case PIECE_MASK -> drawPlacements(preview, placements);
            case HYBRID -> drawHybridSlots(preview, hybrid.slots());
            case ALL -> throw new IllegalArgumentException("The all-method comparison is not a single preview.");
        }
    }

    private static void drawSlots(
            Mat preview, List<BoardPieceTracer.BoundaryTrace> slots, Scalar color, String prefix) {
        int index = 0;
        for (BoardPieceTracer.BoundaryTrace slot : slots) {
            drawPolygon(preview, slot.polygon(), color, prefix + (++index));
        }
    }

    private static int selectedCandidateCount(
            SlotAlgorithm algorithm,
            int current,
            int grid,
            int direct,
            int hybrid) {
        return switch (algorithm) {
            case CONNECTED_COMPONENTS -> current;
            case GRID -> grid;
            case PIECE_MASK -> direct;
            case HYBRID -> hybrid;
            case ALL -> -1;
        };
    }

    private static void drawPlacements(Mat preview, List<Placement> placements) {
        for (Placement placement : placements) {
            Point[] points = offsetPolygon(placement);
            drawPolygon(preview, points, new Scalar(255, 0, 220),
                    placement.pieceId() + " " + String.format("%.2f", placement.iou()));
        }
    }

    static HybridResult combineGridAndDirectFits(
            List<BoardPieceTracer.BoundaryTrace> gridSlots, List<Placement> candidates) {
        List<HybridSlot> slots = new ArrayList<>();
        for (BoardPieceTracer.BoundaryTrace slot : gridSlots) {
            slots.add(new HybridSlot(slot, false));
        }

        List<Placement> bestByComponent = candidates.stream()
                .filter(candidate -> candidate.areaRatio() <= MAXIMUM_SINGLE_GAP_AREA_RATIO)
                .filter(candidate -> candidate.iou() >= MINIMUM_SINGLE_GAP_IOU && candidate.inside() >= 0.65)
                .collect(java.util.stream.Collectors.toMap(
                        Placement::componentId,
                        candidate -> candidate,
                        (first, second) -> first.iou() >= second.iou() ? first : second))
                .values().stream()
                .sorted(Comparator.comparingDouble(Placement::iou).reversed())
                .toList();

        List<Placement> refined = new ArrayList<>();
        Set<Integer> usedSlots = new HashSet<>();
        for (Placement placement : bestByComponent) {
            int bestIndex = -1;
            double bestOverlap = 0.10;
            for (int index = 0; index < slots.size(); index++) {
                if (usedSlots.contains(index)) {
                    continue;
                }
                double overlap = rectangleOverlap(slots.get(index).trace().bounds(), placement.bounds());
                if (overlap > bestOverlap) {
                    bestOverlap = overlap;
                    bestIndex = index;
                }
            }
            BoardPieceTracer.BoundaryTrace trace = new BoardPieceTracer.BoundaryTrace(
                    offsetPolygon(placement), placement.bounds(), placement.iou());
            if (bestIndex >= 0) {
                slots.set(bestIndex, new HybridSlot(trace, true));
                usedSlots.add(bestIndex);
            } else {
                slots.add(new HybridSlot(trace, true));
            }
            refined.add(placement);
        }
        return new HybridResult(List.copyOf(slots), List.copyOf(refined),
                usedSlots.size(), refined.size() - usedSlots.size());
    }

    private static Point[] offsetPolygon(Placement placement) {
        Point[] points = placement.polygon();
        Point[] offset = new Point[points.length];
        for (int index = 0; index < points.length; index++) {
            offset[index] = new Point(
                    points[index].x + placement.bounds().x,
                    points[index].y + placement.bounds().y);
        }
        return offset;
    }

    private static void drawHybridSlots(Mat preview, List<HybridSlot> slots) {
        int gridIndex = 0;
        int refinedIndex = 0;
        for (HybridSlot slot : slots) {
            if (slot.directFit()) {
                drawPolygon(preview, slot.trace().polygon(), new Scalar(255, 0, 220),
                        "fit" + (++refinedIndex));
            } else {
                drawPolygon(preview, slot.trace().polygon(), new Scalar(0, 220, 0),
                        "g" + (++gridIndex));
            }
        }
    }

    private static void drawPolygon(Mat image, Point[] points, Scalar color, String label) {
        if (points.length < 3) {
            return;
        }
        MatOfPoint contour = new MatOfPoint(points);
        try {
            Imgproc.polylines(image, List.of(contour), true, color, 2, Imgproc.LINE_AA);
            Rect bounds = Imgproc.boundingRect(contour);
            Imgproc.putText(image, label,
                    new Point(Math.max(0, bounds.x), Math.max(14, bounds.y - 3)),
                    Imgproc.FONT_HERSHEY_SIMPLEX, 0.38, color, 1, Imgproc.LINE_AA);
        } finally {
            contour.release();
        }
    }

    private static Mat createComparison(Mat[] panels, String[] titles) {
        if (panels.length == 0 || titles.length != panels.length) {
            throw new IllegalArgumentException("Slot comparison requires at least one labeled method panel.");
        }
        Mat first = panels[0];
        if (first == null || first.empty() || first.channels() != 3) {
            throw new IllegalArgumentException("Slot comparison panels must be non-empty color images.");
        }
        for (Mat panel : panels) {
            if (panel == null || panel.empty() || panel.channels() != 3
                    || panel.rows() != first.rows() || panel.cols() != first.cols()) {
                throw new IllegalArgumentException("Slot comparison panels must have identical dimensions.");
            }
        }
        int headerHeight = 34;
        int columns = Math.min(panels.length, panels.length <= 4 ? 2 : 3);
        int rows = (panels.length + columns - 1) / columns;
        int panelWidth = Math.max(1, first.cols() / columns);
        int panelHeight = Math.max(1, first.rows() / rows);
        Mat comparison = new Mat(rows * (panelHeight + headerHeight), columns * panelWidth,
                CvType.CV_8UC3, new Scalar(24, 24, 24));
        List<Mat> resizedPanels = new ArrayList<>();
        List<Mat> panelRois = new ArrayList<>();
        try {
            for (int index = 0; index < panels.length; index++) {
                Mat resized = new Mat();
                Imgproc.resize(panels[index], resized, new Size(panelWidth, panelHeight), 0, 0, Imgproc.INTER_AREA);
                resizedPanels.add(resized);
                int column = index % columns;
                int row = index / columns;
                int left = column * panelWidth;
                int top = row * (panelHeight + headerHeight);
                Mat roi = comparison.submat(new Rect(left, top + headerHeight, panelWidth, panelHeight));
                panelRois.add(roi);
                resized.copyTo(roi);
                Imgproc.putText(comparison, titles[index],
                        new Point(left + 10, top + 23), Imgproc.FONT_HERSHEY_SIMPLEX, 0.52,
                        new Scalar(235, 235, 235), 1, Imgproc.LINE_AA);
            }
            return comparison;
        } catch (RuntimeException | Error exception) {
            comparison.release();
            throw exception;
        } finally {
            resizedPanels.forEach(Mat::release);
            panelRois.forEach(Mat::release);
        }
    }

    private static Point[] readScaledPoints(JsonNode polygon, double scale) {
        Point[] points = new Point[polygon.size()];
        for (int index = 0; index < points.length; index++) {
            JsonNode point = polygon.get(index);
            points[index] = new Point(point.path("x").asDouble() * scale, point.path("y").asDouble() * scale);
        }
        return points;
    }

    private static double rectangleOverlap(Rect first, Rect second) {
        int left = Math.max(first.x, second.x);
        int top = Math.max(first.y, second.y);
        int right = Math.min(first.x + first.width, second.x + second.width);
        int bottom = Math.min(first.y + first.height, second.y + second.height);
        int intersection = Math.max(0, right - left) * Math.max(0, bottom - top);
        int union = first.width * first.height + second.width * second.height - intersection;
        return union == 0 ? 0 : (double) intersection / union;
    }

    private static void requireFiles(Path... paths) throws IOException {
        List<String> missing = new ArrayList<>();
        for (Path path : paths) {
            if (!Files.isRegularFile(path)) {
                missing.add(path.getFileName().toString());
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("Slot experiment is missing required files: " + String.join(", ", missing));
        }
    }

    private static double requiredPositiveDouble(JsonNode node, String field, Path file) throws IOException {
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber() || !Double.isFinite(value.asDouble()) || value.asDouble() <= 0) {
            throw new IOException("Missing positive " + field + " in " + file);
        }
        return value.asDouble();
    }

    private record Region(int id, Rect bounds, double areaRatio) {
    }

    private record TraceCandidate(Point[] points, Rect bounds, double areaRatio) {
    }

    private record Template(String id, Mat mask) {
    }

    record Placement(
            String pieceId,
            int componentId,
            Rect bounds,
            int rotationDegrees,
            double iou,
            double inside,
            double areaRatio,
            Point[] polygon) {
        PlacementSummary summary() {
            return new PlacementSummary(pieceId, componentId, bounds.x, bounds.y,
                    rotationDegrees, iou, inside, areaRatio);
        }
    }

    private record PlacementSummary(
            String pieceId,
            int componentId,
            int x,
            int y,
            int rotationDegrees,
            double iou,
            double inside,
            double areaRatio) {
    }

    private record DirectSearchResult(List<Placement> candidates, List<Placement> displayed) {
    }

    enum SlotAlgorithm {
        ALL("all", null), CONNECTED_COMPONENTS("connected", "slot-experiment-current.jpg"), GRID("grid",
                "slot-experiment-grid-cells.jpg"), PIECE_MASK("piece-mask",
                        "slot-experiment-mask-template.jpg"), HYBRID("hybrid", "slot-experiment-hybrid.jpg");

        private final String cliName;
        private final String previewFileName;

        SlotAlgorithm(String cliName, String previewFileName) {
            this.cliName = cliName;
            this.previewFileName = previewFileName;
        }

        static SlotAlgorithm parse(String value) {
            for (SlotAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(value)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException(
                    "Unknown slot algorithm '" + value + "'. Choose all, connected, grid, piece-mask, or hybrid.");
        }

        static List<SlotAlgorithm> comparisonMethods() {
            return List.of(
                    CONNECTED_COMPONENTS, GRID, PIECE_MASK, HYBRID);
        }

        String cliName() {
            return cliName;
        }

        String previewFileName() {
            if (previewFileName == null) {
                throw new IllegalStateException("The all-method selection has no individual preview.");
            }
            return previewFileName;
        }

        String title(
                int currentCount,
                int gridCount,
                int directCount,
                int hybridCount) {
            return switch (this) {
                case CONNECTED_COMPONENTS -> "Current connected gaps: " + currentCount;
                case GRID -> "Grid-cell baseline: " + gridCount;
                case PIECE_MASK -> "Direct piece-mask fits: " + directCount;
                case HYBRID -> "Hybrid refined/added: " + hybridCount;
                case ALL -> throw new IllegalStateException("The all-method selection has no panel title.");
            };
        }
    }

    record HybridSlot(BoardPieceTracer.BoundaryTrace trace, boolean directFit) {
    }

    record HybridResult(
            List<HybridSlot> slots,
            List<Placement> refinedPlacements,
            int replacedGridSlots,
            int addedSlots) {
    }

    record TemplateFit(int x, int y, double iou, double inside) {
    }

    record GridResult(
            List<BoardPieceTracer.BoundaryTrace> slots,
            int markerCount,
            double phaseX,
            double phaseY) {
    }

    record ExperimentReport(
            String selectedAlgorithm,
            List<String> computedAlgorithms,
            int selectedCandidateCount,
            int boardWidth,
            int boardHeight,
            double analysisScale,
            double estimatedPitchX,
            double estimatedPitchY,
            double gridPhaseX,
            double gridPhaseY,
            int gridSeedCount,
            int currentConnectedGapCount,
            int gridCellSlotCount,
            int pieceTemplateCount,
            int directDisplayedPlacementCount,
            int directPlacementDisplayLimit,
            int hybridRefinedSlotCount,
            int hybridReplacedGridSlotCount,
            int hybridAddedSlotCount,
            List<PlacementSummary> topPlacements,
            List<PlacementSummary> hybridRefinedPlacements) {
    }
}
