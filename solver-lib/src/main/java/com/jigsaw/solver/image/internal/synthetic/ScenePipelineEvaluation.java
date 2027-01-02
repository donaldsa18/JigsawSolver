package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.Inputs;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.Stage;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.StageResult;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.Status;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.SyntheticPuzzle.BoardOutlineEvaluation;
import com.jigsaw.solver.image.SyntheticPuzzle.BoardOutlineScore;
import com.jigsaw.solver.image.SyntheticPuzzle.DetectionEvaluation;
import com.jigsaw.solver.image.SyntheticPuzzle.TouchingSplitterEvaluation;
import com.jigsaw.solver.image.internal.annotation.AnnotationStrategy;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationTool;
import com.jigsaw.solver.image.internal.board.BoardBackgroundRemover;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;
import com.jigsaw.solver.image.internal.board.BoardOcclusionMask;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.board.GridOccupancy;
import com.jigsaw.solver.image.internal.board.PlacedPieceOutliner;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.detection.PieceCandidateSplitter;
import com.jigsaw.solver.image.internal.detection.PieceImageExporter;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunPublication;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation.Shape;

/** Calls production operations independently, with each operation's upstream inputs supplied by scene truth. */
public final class ScenePipelineEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ScenePipelineEvaluation() {
    }

    public static AnnotationPipelineEvaluation evaluate(Path groundTruth, Path annotations) throws IOException {
        return evaluate(groundTruth, annotations, List.of(Stage.values()));
    }

    public static BoardOutlineEvaluation evaluateBoardOutlines(Path groundTruth, Path annotations) throws IOException {
        SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotations);
        JsonNode truth = JSON.readTree(groundTruth.toFile());
        AnnotationData.Annotations actual = JSON.readValue(annotations.toFile(), AnnotationData.Annotations.class);
        Path artifacts = RunPublication.resolveArtifactDirectory(parentDirectory(annotations),
                actual.artifactDirectory());
        try (InputsScope input = new InputsScope(truth, actual, groundTruth)) {
            if (actual.coordinateMetadata() == null || actual.boardTrace() == null) {
                return new BoardOutlineEvaluation(input.rows, input.columns, null, null,
                        List.of("Saved board coordinate metadata or traces are unavailable."));
            }
            CoordinateTransform transform = actual.coordinateMetadata().photoToBoard();
            int width = transform.targetWidth();
            int height = transform.targetHeight();
            List<Shape> expected = input.placed.stream().map(piece -> shape(piece.id(),
                    mapped(piece.points().toArray(Point[]::new), transform))).toList();
            Mat truthSeams = truthSeams(expected, width, height);
            try {
                var traces = actual.boardTrace().traces();
                BoardOutlineScore standard = null;
                Path seamPath = artifacts.resolve("board-seams.png");
                if (traces != null && Files.isRegularFile(seamPath)) {
                    List<Shape> predicted = SceneAnnotationEvaluation.shapes(JSON.valueToTree(traces), width, height);
                    Mat seams = Imgcodecs.imread(seamPath.toString(), Imgcodecs.IMREAD_GRAYSCALE);
                    try {
                        standard = new BoardOutlineScore("standard", SceneAnnotationEvaluation.compare(expected,
                                predicted, 0), seamScores(truthSeams, seams), null, null);
                    } finally {
                        seams.release();
                    }
                }
                BoardOutlineScore experimental = null;
                Path experimentalPath = artifacts.resolve("board-interlock-outlines.json");
                if (Files.isRegularFile(experimentalPath)) {
                    JsonNode result = JSON.readTree(experimentalPath.toFile());
                    if (!"interlock-photo".equals(result.path("algorithm").asText())
                            || !result.path("outlines").isArray() || !result.path("seams").isArray()) {
                        throw new IOException("Invalid experimental board-outline artifact.");
                    }
                    List<Shape> predicted = new ArrayList<>();
                    for (JsonNode outline : result.path("outlines")) {
                        List<Point> polygon = SceneAnnotationEvaluation.polygon(outline.path("polygon"), width, height);
                        predicted.add(shape("cell-" + outline.path("row").asInt() + "-"
                                + outline.path("column").asInt(), polygon.toArray(Point[]::new)));
                    }
                    Mat seams = Mat.zeros(height, width, CvType.CV_8UC1);
                    try {
                        for (JsonNode line : result.path("seams")) {
                            if (!line.isArray() || line.size() < 2) {
                                throw new IOException("Invalid experimental board seam.");
                            }
                            Point previous = null;
                            for (JsonNode point : line) {
                                if (!point.path("x").isIntegralNumber() || !point.path("y").isIntegralNumber()
                                        || !point.path("x").canConvertToInt() || !point.path("y").canConvertToInt()) {
                                    throw new IOException("Invalid experimental seam coordinate.");
                                }
                                Point current = new Point(point.path("x").asInt(), point.path("y").asInt());
                                if (current.x < 0 || current.x >= width || current.y < 0 || current.y >= height) {
                                    throw new IOException("Experimental seam coordinate is outside the board.");
                                }
                                if (previous != null) {
                                    Imgproc.line(seams, previous, current, new Scalar(255), 1);
                                }
                                previous = current;
                            }
                        }
                        experimental = new BoardOutlineScore("interlock-photo",
                                SceneAnnotationEvaluation.compare(expected, predicted, 0),
                                seamScores(truthSeams, seams),
                                result.path("incompleteCells").asInt(), result.path("uncertainCells").asInt());
                    } finally {
                        seams.release();
                    }
                }
                return new BoardOutlineEvaluation(input.rows, input.columns, standard, experimental, List.of(
                        "Cumulative saved predictions use generated truth only for scoring.",
                        "Standard pieces are board traces; standard seams are the separately saved grid seams.",
                        "Internal truth seams are placed-piece boundaries inside the eroded union of placed masks.",
                        "Seam precision and recall use a two-pixel tolerance; missing denominators are omitted.",
                        "Piece boundary scores cover matched pairs only; missed and extra pieces are listed separately.",
                        "Synthetic scene accuracy does not establish real-photo accuracy."));
            } finally {
                truthSeams.release();
            }
        }
    }

    static Mat truthSeams(List<Shape> pieces, int width, int height) {
        Mat union = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat boundaries = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat interior = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(7, 7));
        try {
            for (Shape piece : pieces) {
                MatOfPoint contour = new MatOfPoint(piece.points().toArray(Point[]::new));
                try {
                    Imgproc.fillPoly(union, List.of(contour), new Scalar(255));
                    Imgproc.drawContours(boundaries, List.of(contour), -1, new Scalar(255), 1);
                } finally {
                    contour.release();
                }
            }
            Imgproc.erode(union, interior, kernel);
            Core.bitwise_and(boundaries, interior, boundaries);
            return boundaries;
        } catch (RuntimeException | Error failure) {
            boundaries.release();
            throw failure;
        } finally {
            union.release();
            interior.release();
            kernel.release();
        }
    }

    static Map<String, Double> seamScores(Mat expected, Mat actual) throws IOException {
        if (actual.empty() || actual.rows() != expected.rows() || actual.cols() != expected.cols()) {
            throw new IOException("Saved board seam dimensions do not match rectified board.");
        }
        Mat nearExpected = new Mat();
        Mat nearActual = new Mat();
        Mat overlap = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5));
        try {
            Imgproc.dilate(expected, nearExpected, kernel);
            Imgproc.dilate(actual, nearActual, kernel);
            double expectedPixels = Core.countNonZero(expected);
            double actualPixels = Core.countNonZero(actual);
            Core.bitwise_and(actual, nearExpected, overlap);
            double matchedActual = Core.countNonZero(overlap);
            Core.bitwise_and(expected, nearActual, overlap);
            double matchedExpected = Core.countNonZero(overlap);
            Map<String, Double> result = new LinkedHashMap<>();
            result.put("expectedPixels", expectedPixels);
            result.put("detectedPixels", actualPixels);
            result.put("unmatchedDetectedPixels", actualPixels - matchedActual);
            result.put("unmatchedExpectedPixels", expectedPixels - matchedExpected);
            if (actualPixels > 0) {
                result.put("precision", matchedActual / actualPixels);
            }
            if (expectedPixels > 0) {
                result.put("recall", matchedExpected / expectedPixels);
            }
            if (actualPixels > 0 && expectedPixels > 0) {
                double precision = matchedActual / actualPixels;
                double recall = matchedExpected / expectedPixels;
                result.put("f1", precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall));
            }
            result.put("tolerancePixels", 2.0);
            return Map.copyOf(result);
        } finally {
            nearExpected.release();
            nearActual.release();
            overlap.release();
            kernel.release();
        }
    }

    public static List<TouchingSplitterEvaluation> evaluateSplitters(Path groundTruth, Path annotations)
            throws IOException {
        SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotations);
        JsonNode truth = JSON.readTree(groundTruth.toFile());
        AnnotationData.Annotations actual = JSON.readValue(annotations.toFile(), AnnotationData.Annotations.class);
        try (InputsScope input = new InputsScope(truth, actual, groundTruth)) {
            List<TouchingSplitterEvaluation> results = new ArrayList<>();
            for (var algorithm : PieceCandidateSplitter.Algorithm.values()) {
                results.add(new TouchingSplitterEvaluation(
                        algorithm.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
                        run(Stage.TOUCHING_SPLIT, Inputs.ORACLE, () -> splitting(input, algorithm))));
            }
            return List.copyOf(results);
        }
    }

    public static AnnotationPipelineEvaluation evaluate(Path groundTruth, Path annotations, List<Stage> selected)
            throws IOException {
        if (selected == null || selected.isEmpty() || selected.stream().anyMatch(java.util.Objects::isNull)
                || selected.stream().distinct().count() != selected.size()) {
            throw new IllegalArgumentException("Stage evaluation requires unique, non-null stages.");
        }
        // Validate identity and formats before any oracle-assisted computation.
        DetectionEvaluation cumulative = SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotations);
        JsonNode truth = JSON.readTree(groundTruth.toFile());
        AnnotationData.Annotations actual = JSON.readValue(annotations.toFile(), AnnotationData.Annotations.class);
        Path root = parentDirectory(annotations);
        Path artifacts = RunPublication.resolveArtifactDirectory(root, actual.artifactDirectory());
        try (InputsScope input = new InputsScope(truth, actual, groundTruth)) {
            List<StageResult> stages = new ArrayList<>();
            for (Stage stage : selected) {
                stages.add(run(stage, stage == Stage.END_TO_END_MASKS ? Inputs.CUMULATIVE : Inputs.ORACLE,
                        () -> switch (stage) {
                            case RECTIFICATION -> rectification(input);
                            case LOOSE_DETECTION -> detection(input, actual);
                            case TOUCHING_SPLIT -> splitting(input);
                            case CUTOUT_EXPORT -> cutouts(input, input.loose, null);
                            case BOARD_SEGMENTATION -> segmentation(input);
                            case REFERENCE_REFINEMENT -> refinement(input);
                            case GRID_INFERENCE -> grid(input);
                            case OCCUPANCY -> occupancy(input);
                            case BOARD_TRACING -> tracing(input);
                            case END_TO_END_MASKS -> cumulative(input, actual, artifacts, cumulative);
                        }));
            }
            return new AnnotationPipelineEvaluation(stages, List.of(
                    "ORACLE runs replace upstream errors with scene-derived inputs only inside evaluation.",
                    "CUMULATIVE scores use actual saved outputs; no truth is injected into annotation or solving.",
                    "Region selection is supplied, not scored. Synthetic accuracy does not establish real-photo accuracy.",
                    "Mask boundary tolerance is two pixels in the stage's stated image space.",
                    "Metrics and oracle masks use full silhouettes, not visibility-clipped masks; clustered occlusions remain explicit in scene truth.",
                    "Refinement checks exact, dilated and eroded masks; these controlled errors do not model every segmentation failure.",
                    "No single combined correctness score is computed; unavailable stages and missing denominators stay explicit."));
        }
    }

    private static Path parentDirectory(Path path) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("Stage evaluation requires a file with a parent directory: " + path);
        }
        return parent;
    }

    private static StageResult run(Stage stage, Inputs inputs, Operation operation) {
        long start = System.nanoTime();
        try {
            Measurement measurement = operation.measure();
            return new StageResult(stage, inputs, measurement.status(), measurement.metrics(),
                    seconds(start), measurement.notes(), null);
        } catch (IOException exception) {
            return new StageResult(stage, inputs, Status.FAILED, Map.of(), seconds(start),
                    List.of("Stage failed; no correctness measurements are available."), exception.toString());
        }
    }

    private static double seconds(long start) {
        return (System.nanoTime() - start) / 1_000_000_000.0;
    }

    private static Measurement rectification(InputsScope input) {
        double squared = 0;
        int count = 0;
        for (Shape shape : input.loose) {
            for (Point point : shape.points()) {
                var actual = input.photoToBoard.map(point.x, point.y);
                var plane = input.photoToPlane.map(point.x, point.y);
                double x = (plane.x() - input.planeBoard.get(0).x)
                        * (input.board.cols() - 1) / (input.planeBoard.get(1).x - input.planeBoard.get(0).x);
                double y = (plane.y() - input.planeBoard.get(0).y)
                        * (input.board.rows() - 1) / (input.planeBoard.get(3).y - input.planeBoard.get(0).y);
                squared += Math.pow(actual.x() - x, 2) + Math.pow(actual.y() - y, 2);
                count++;
            }
        }
        return measured(count == 0 ? Map.of() : Map.of("rmsProjectionErrorPixels", Math.sqrt(squared / count)),
                "Photo-to-board projection versus the renderer's independent plane transform; includes rounded corners.");
    }

    private static Measurement detection(InputsScope input, AnnotationData.Annotations actual) throws IOException {
        MatOfPoint2f board = new MatOfPoint2f(input.boardCorners);
        try {
            if (input.loose.stream().anyMatch(piece -> Imgproc.pointPolygonTest(board,
                    new Point(piece.bounds().x + piece.bounds().width / 2.0,
                            piece.bounds().y + piece.bounds().height / 2.0),
                    false) >= 0)) {
                return unavailable("Outside-board detection is not scored when loose-piece truth includes "
                        + "pieces on the board; use cumulative detection metrics.");
            }
        } finally {
            board.release();
        }
        if (actual.annotationAlgorithm() == null) {
            return unavailable("The saved annotation does not identify its loose-piece algorithm.");
        }
        AnnotationAlgorithm algorithm;
        try {
            algorithm = AnnotationAlgorithm.fromCliName(actual.annotationAlgorithm());
        } catch (IllegalArgumentException exception) {
            return unavailable("The saved annotation identifies an unknown loose-piece algorithm: "
                    + actual.annotationAlgorithm());
        }
        Point[] referenceExclusion = DatasetAnnotationTool.referenceExclusion(Arrays.stream(input.referenceCorners)
                .map(point -> new AnnotationData.PixelPoint((int) point.x, (int) point.y)).toList());
        List<Shape> predicted = new ArrayList<>();
        String note;
        try (var result = AnnotationStrategy.forAlgorithm(algorithm).detect(input.photo, input.workspaceCorners,
                input.boardCorners, input.photoPieceSize, referenceExclusion)) {
            if (result.outcome() instanceof AnnotationStrategy.Failed failed) {
                throw failed.failure();
            }
            note = "Selected algorithm: " + algorithm.cliName() + ". Actual method: " + result.method()
                    + ". Oracle piece scale; outside-board detection only; source-photo pixels."
                    + (result.fallbackReason() == null ? "" : " Fallback: " + result.fallbackReason());
            if (result.outcome() instanceof AnnotationStrategy.Candidates candidates) {
                for (MatOfPoint outline : candidates.contours()) {
                    predicted.add(shape("detected-" + predicted.size(), outline.toArray()));
                }
                return detected(input.loose, predicted, note);
            }
        }
        try (var rectified = PerspectiveCropper.rectifyRegion(input.photo, input.boardCorners,
                input.workspaceCorners)) {
            Point[] reference = mapped(referenceExclusion, rectified.photoToWorkspace());
            int width = Math.max(1, (int) Math.round(input.boardPieceSize.width() * rectified.scale()));
            int height = Math.max(1, (int) Math.round(input.boardPieceSize.height() * rectified.scale()));
            var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(width, height);
            try (var outside = new LoosePieceDetectionPipeline().detect(rectified.image(), rectified.excludedPolygon(),
                    rectified.includedPolygon(), size, reference)) {
                for (PieceCandidate candidate : outside.candidates()) {
                    predicted.add(shape("detected-" + predicted.size(), mapped(candidate.contour().toArray(),
                            rectified.photoToWorkspace().inverse())));
                }
                return detected(input.loose, predicted, note + " Before candidate splitting.");
            }
        }
    }

    private static Measurement splitting(InputsScope input) {
        return splitting(input, PieceCandidateSplitter.Algorithm.COLOR_WATERSHED);
    }

    private static Measurement splitting(InputsScope input, PieceCandidateSplitter.Algorithm algorithm) {
        Mat union = mask(input.loose, input.photo.cols(), input.photo.rows(), null);
        Mat hierarchy = new Mat();
        List<MatOfPoint> components = new ArrayList<>();
        List<Shape> predicted = new ArrayList<>();
        try {
            Imgproc.findContours(union, components, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            for (int index = 0; index < components.size(); index++) {
                try (PieceCandidate candidate = candidate(input.photo, components.get(index).toArray(),
                        "component-" + index)) {
                    List<PieceCandidate> parts = new PieceCandidateSplitter().split(input.photo, candidate,
                            input.photoPieceSize, candidate.piece().id(), algorithm);
                    try {
                        for (PieceCandidate part : parts) {
                            predicted.add(shape(part.piece().id(), part.contour().toArray()));
                        }
                    } finally {
                        parts.forEach(PieceCandidate::close);
                    }
                }
            }
            Measurement result = detected(input.loose, predicted,
                    "Splitter receives connected components of the exact loose-piece union, not detector output; photo pixels.");
            Map<String, Double> metrics = new LinkedHashMap<>(result.metrics());
            metrics.put("inputComponents", (double) components.size());
            var comparison = SceneAnnotationEvaluation.compare(input.loose, predicted, 0);
            int denominator = input.loose.size() + predicted.size();
            if (denominator > 0) {
                metrics.put("objectF1", 2.0 * comparison.metrics().matchedPieces() / denominator);
            }
            long matchedContact = comparison.detectedToExpected().values().stream()
                    .filter(input.contactIds::contains).count();
            metrics.put("contactPieces", (double) input.contactIds.size());
            metrics.put("matchedContactPieces", (double) matchedContact);
            if (!input.contactIds.isEmpty()) {
                metrics.put("contactRecall", (double) matchedContact / input.contactIds.size());
            }
            return new Measurement(Status.MEASURED, metrics, List.of(result.notes().get(0),
                    "Object matching uses one-to-one IoU >= 0.5. Mean matched IoU excludes misses; objectF1 penalizes misses and extras.",
                    "Full silhouettes are scored; hidden portions of overlapping pieces are not reconstructed.",
                    "This oracle comparison isolates splitting, not detector accuracy or real-photo correctness."));
        } finally {
            union.release();
            hierarchy.release();
            components.forEach(MatOfPoint::release);
        }
    }

    private static Measurement cutouts(InputsScope input, List<Shape> shapes, Path artifacts) throws IOException {
        Path temporary = artifacts == null ? Files.createTempDirectory("jigsaw-cutout-eval") : null;
        double total = 0;
        int count = 0;
        try {
            for (Shape shape : shapes) {
                CoordinateTransform transform;
                Path image;
                if (artifacts == null) {
                    try (PieceCandidate candidate = candidate(input.photo, shape.points().toArray(Point[]::new),
                            shape.id())) {
                        var metadata = PieceImageExporter.write(input.photo, candidate, shape.id(), temporary);
                        transform = metadata.canonicalToSource();
                        image = temporary.resolve(shape.id() + ".png");
                    }
                } else {
                    var candidate = input.annotations.pieceCandidates().stream()
                            .filter(piece -> shape.id().equals(piece.id())).findFirst().orElseThrow();
                    if (candidate.canonicalToWorkspace() == null || input.annotations.coordinateMetadata() == null) {
                        return unavailable("Cumulative cutout scoring requires persisted coordinate transforms.");
                    }
                    transform = candidate.canonicalToWorkspace()
                            .then(input.annotations.coordinateMetadata().photoToWorkspace().inverse());
                    image = artifacts.resolve(candidate.imageFile());
                }
                Mat rgba = readRgba(image);
                Mat alpha = new Mat();
                Mat projected = new Mat();
                Shape canvas = shape("canvas", mapped(new Point[]{new Point(0, 0), new Point(rgba.cols() - 1, 0),
                        new Point(rgba.cols() - 1, rgba.rows() - 1), new Point(0, rgba.rows() - 1)}, transform));
                Rect bounds = unionBounds(shape.bounds(), canvas.bounds());
                Shape local = shape(shape.id(), shape.points().stream()
                        .map(point -> new Point(point.x - bounds.x, point.y - bounds.y)).toArray(Point[]::new));
                Mat expected = mask(List.of(local), bounds.width, bounds.height, null);
                Mat homography = matrix(transform.matrix());
                try {
                    Core.extractChannel(rgba, alpha, 3);
                    for (int col = 0; col < 3; col++) {
                        homography.put(0, col, homography.get(0, col)[0] - bounds.x * homography.get(2, col)[0]);
                        homography.put(1, col, homography.get(1, col)[0] - bounds.y * homography.get(2, col)[0]);
                    }
                    Imgproc.warpPerspective(alpha, projected, homography, bounds.size(), Imgproc.INTER_NEAREST);
                    Double iou = MaskScores.compare(expected, projected).get("iou");
                    if (iou != null) {
                        total += iou;
                        count++;
                    }
                } finally {
                    rgba.release();
                    alpha.release();
                    projected.release();
                    expected.release();
                    homography.release();
                }
            }
            return measured(
                    count == 0 ? Map.of() : Map.of("meanMaskIou", total / count, "scoredCutouts", (double) count),
                    "Exported alpha projected back to photo space including padding/spill; conditional on supplied outlines.");
        } finally {
            if (temporary != null) {
                try (var files = Files.list(temporary)) {
                    for (Path file : files.toList()) {
                        Files.delete(file);
                    }
                }
                Files.delete(temporary);
            }
        }
    }

    private static Measurement segmentation(InputsScope input) {
        Mat rgba = new BoardBackgroundRemover().remove(input.board, input.photo, input.boardCorners,
                input.boardPieceSize, input.referenceObjectCorners);
        Mat alpha = new Mat();
        try {
            Core.extractChannel(rgba, alpha, 3);
            Map<String, Double> metrics = new LinkedHashMap<>();
            Mat baseline = alpha.clone();
            try {
                if (input.occlusion != null) {
                    baseline.setTo(new org.opencv.core.Scalar(255), input.occlusion);
                }
                MaskScores.compare(input.foreground, baseline)
                        .forEach((name, value) -> metrics.put("before." + name, value));
                compareVisible(input.foreground, alpha, input.occlusion).forEach(metrics::put);
                metrics.put("falseForegroundPixelsBefore",
                        (double) falseForegroundPixels(input.foreground, baseline));
                metrics.put("falseForegroundPixelsAfter",
                        (double) falseForegroundPixels(withoutOcclusion(input.foreground, input.occlusion),
                                withoutOcclusion(alpha, input.occlusion)));
                metrics.put("occludedPixels", input.occlusion == null
                        ? 0.0
                        : (double) Core.countNonZero(input.occlusion));
            } finally {
                baseline.release();
            }
            return measured(metrics,
                    "Before simulates an unmasked reference object; after excludes the selected footprint and "
                            + "scores only visible board pixels. Rectified-board pixels.");
        } finally {
            rgba.release();
            alpha.release();
        }
    }

    private static Measurement refinement(InputsScope input) {
        int radius = Math.max(1, Math.min(input.boardPieceSize.width(), input.boardPieceSize.height()) / 12);
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(2 * radius + 1, 2 * radius + 1));
        Mat dilated = new Mat();
        Mat eroded = new Mat();
        Map<String, Double> metrics = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        int measured = 0;
        try {
            Imgproc.dilate(input.foreground, dilated, kernel);
            Imgproc.erode(input.foreground, eroded, kernel);
            List<Mat> masks = List.of(input.foreground, dilated, eroded);
            List<String> names = List.of("exact", "dilated", "eroded");
            for (int index = 0; index < masks.size(); index++) {
                String name = names.get(index);
                Mat seed = masks.get(index);
                MaskScores.compare(input.foreground, seed)
                        .forEach((key, value) -> metrics.put(name + ".before." + key, value));
                var result = refine(input, seed);
                notes.add(name + ": " + String.join(" ", result.notes()));
                if (result.status() == Status.MEASURED) {
                    result.metrics().forEach((key, value) -> metrics.put(name + ".after." + key, value));
                    measured++;
                }
            }
            notes.add("True scale and clean reference; mask perturbation radius " + radius + " board pixels. "
                    + "Rejections remain unavailable, not successful unchanged corrections.");
            return new Measurement(measured == 0 ? Status.UNAVAILABLE : Status.MEASURED, metrics, notes);
        } finally {
            kernel.release();
            dilated.release();
            eroded.release();
        }
    }

    private static Measurement refine(InputsScope input, Mat mask) {
        Mat rgba = new Mat();
        try {
            Imgproc.cvtColor(input.board, rgba, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(mask, rgba, 3);
            var result = BoardForegroundRefiner.refine(
                    input.board, rgba, input.reference, input.boardPieceSize, input.occlusion);
            try {
                return result.mask() == null
                        ? unavailable(result.note())
                        : measured(compareVisible(input.foreground, result.mask(), input.occlusion), result.note());
            } finally {
                if (result.mask() != null) {
                    result.mask().release();
                }
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
                if (result.rejectedProposal() != null) {
                    result.rejectedProposal().release();
                }
            }
        } finally {
            rgba.release();
        }
    }

    private static Measurement grid(InputsScope input) {
        var result = PlacedPieceOutliner.outline(input.board, input.foreground, input.occlusion);
        return measured(Map.of("expectedRows", (double) input.rows, "expectedColumns", (double) input.columns,
                "inferredRows", (double) result.rows(), "inferredColumns", (double) result.columns(),
                "correct", result.rows() == input.rows && result.columns() == input.columns ? 1.0 : 0.0),
                "Grid inference with exact board foreground; missing grids count as incorrect.");
    }

    private static Measurement occupancy(InputsScope input) {
        var cells = GridOccupancy.classify(input.foreground, input.occlusion, input.columns, input.rows);
        var occlusionCells = input.occlusion == null
                ? List.<GridOccupancy.Cell>of()
                : GridOccupancy.classify(input.occlusion, input.columns, input.rows);
        Mat baselineForeground = input.foreground.clone();
        List<GridOccupancy.Cell> baselineCells;
        try {
            if (input.occlusion != null) {
                baselineForeground.setTo(new org.opencv.core.Scalar(255), input.occlusion);
            }
            baselineCells = GridOccupancy.classify(baselineForeground, input.columns, input.rows);
        } finally {
            baselineForeground.release();
        }
        var placed = input.placed.stream().map(shape -> {
            var bounds = shape(shape.id(), mapped(shape.points().toArray(Point[]::new), input.photoToBoard)).bounds();
            int column = Math.min(input.columns - 1,
                    (int) ((bounds.x + bounds.width / 2.0) * input.columns / input.board.cols()));
            int row = Math.min(input.rows - 1,
                    (int) ((bounds.y + bounds.height / 2.0) * input.rows / input.board.rows()));
            return row * input.columns + column;
        }).collect(java.util.stream.Collectors.toSet());
        int correct = 0;
        int uncertain = 0;
        int falseOccupiedBefore = 0;
        int falseOccupiedAfter = 0;
        for (int index = 0; index < cells.size(); index++) {
            var state = cells.get(index).state();
            if (state == GridOccupancy.State.UNCERTAIN) {
                uncertain++;
            }
            boolean unknown = !occlusionCells.isEmpty() && occlusionCells.get(index).coverage() > 0.5;
            GridOccupancy.State expected = unknown
                    ? GridOccupancy.State.UNCERTAIN
                    : placed.contains(index) ? GridOccupancy.State.OCCUPIED : GridOccupancy.State.EMPTY;
            if (state == expected) {
                correct++;
            }
            if (unknown
                    && baselineCells.get(index).state() == GridOccupancy.State.OCCUPIED) {
                falseOccupiedBefore++;
            }
            if (unknown && state == GridOccupancy.State.OCCUPIED) {
                falseOccupiedAfter++;
            }
        }
        return measured(Map.of("accuracy", (double) correct / cells.size(), "uncertainCells", (double) uncertain,
                "expectedPlacedPieces", (double) placed.size(), "falseOccupiedCellsBefore",
                (double) falseOccupiedBefore, "falseOccupiedCellsAfter", (double) falseOccupiedAfter,
                "unknownCellsAfter", (double) uncertain),
                "Occupancy with exact mask and true grid; occluded cells remain unknown, not empty.");
    }

    private static Measurement tracing(InputsScope input) {
        var result = new BoardPieceTracer().trace(
                input.board, input.foreground, input.boardPieceSize, input.occlusion);
        List<Shape> expected = input.placed.stream().map(shape -> shape(shape.id(),
                mapped(shape.points().toArray(Point[]::new), input.photoToBoard))).toList();
        List<Shape> predicted = result.traces().stream()
                .map(trace -> shape("trace-" + trace.bounds(), trace.polygon())).toList();
        return detected(expected, predicted,
                "Placed-piece traces with exact foreground and scale; rectified-board pixels. " + result.note());
    }

    private static Measurement cumulative(InputsScope input, AnnotationData.Annotations actual, Path artifacts,
            DetectionEvaluation detection) throws IOException {
        Map<String, Double> metrics = new LinkedHashMap<>(detectionMetrics(detection));
        Mat rgba = readRgba(artifacts.resolve("board-region-background-removed.png"));
        Mat alpha = new Mat();
        try {
            Core.extractChannel(rgba, alpha, 3);
            if (alpha.cols() != input.board.cols() || alpha.rows() != input.board.rows()) {
                throw new IOException("Cumulative board mask dimensions differ from scene rectification.");
            }
            compareVisible(input.foreground, alpha, input.occlusion)
                    .forEach((name, value) -> metrics.put("board." + name, value));
        } finally {
            rgba.release();
            alpha.release();
        }
        List<Shape> shapes = SceneAnnotationEvaluation.shapes(JSON.valueToTree(actual.pieceCandidates()),
                input.photo.cols(), input.photo.rows());
        var exports = cutouts(input, shapes, artifacts);
        exports.metrics().forEach((name, value) -> metrics.put("cutouts." + name, value));
        Mat foreground = BoardTraceStage.readForeground(artifacts, input.board);
        Mat occlusion = BoardTraceStage.readOcclusion(artifacts, input.board);
        if (foreground == null) {
            if (occlusion != null) {
                occlusion.release();
            }
            throw new IOException("Cumulative scoring requires the saved computational board foreground.");
        }
        try {
            compareVisible(input.foreground, foreground, occlusion)
                    .forEach((name, value) -> metrics.put("solverMask." + name, value));
            metrics.put("occupancyAccuracy", occupancyAccuracy(input, foreground, occlusion));
        } finally {
            foreground.release();
            if (occlusion != null) {
                occlusion.release();
            }
        }
        return measured(metrics,
                "Actual detections, board mask and exported alpha; cutout fidelity is relative to detected outlines, "
                        + "not truth identity. " + String.join(" ", exports.notes()));
    }

    private static double occupancyAccuracy(InputsScope input, Mat foreground, Mat occlusion) {
        var expected = GridOccupancy.classify(input.foreground, input.occlusion, input.columns, input.rows);
        var actual = GridOccupancy.classify(foreground, occlusion, input.columns, input.rows);
        int correct = 0;
        for (int index = 0; index < expected.size(); index++) {
            if (actual.get(index).state() == expected.get(index).state()) {
                correct++;
            }
        }
        return (double) correct / expected.size();
    }

    private static Map<String, Double> compareVisible(Mat expected, Mat actual, Mat occlusion) {
        Mat visibleExpected = withoutOcclusion(expected, occlusion);
        Mat visibleActual = withoutOcclusion(actual, occlusion);
        try {
            return MaskScores.compare(visibleExpected, visibleActual);
        } finally {
            visibleExpected.release();
            visibleActual.release();
        }
    }

    private static Mat withoutOcclusion(Mat mask, Mat occlusion) {
        Mat visible = mask.clone();
        if (occlusion != null) {
            visible.setTo(new org.opencv.core.Scalar(0), occlusion);
        }
        return visible;
    }

    private static int falseForegroundPixels(Mat expected, Mat actual) {
        Mat expectedBinary = new Mat();
        Mat actualBinary = new Mat();
        Mat falsePositive = new Mat();
        try {
            Imgproc.threshold(expected, expectedBinary, 127, 255, Imgproc.THRESH_BINARY);
            Imgproc.threshold(actual, actualBinary, 127, 255, Imgproc.THRESH_BINARY);
            Core.bitwise_not(expectedBinary, expectedBinary);
            Core.bitwise_and(actualBinary, expectedBinary, falsePositive);
            return Core.countNonZero(falsePositive);
        } finally {
            expectedBinary.release();
            actualBinary.release();
            falsePositive.release();
        }
    }

    private static Measurement detected(List<Shape> expected, List<Shape> predicted, String note) {
        return measured(detectionMetrics(SceneAnnotationEvaluation.compare(expected, predicted, 0)), note);
    }

    private static Map<String, Double> detectionMetrics(DetectionEvaluation evaluation) {
        Map<String, Double> metrics = new LinkedHashMap<>();
        var detection = evaluation.metrics();
        metrics.put("expectedObjects", (double) detection.expectedPieces());
        metrics.put("actualObjects", (double) detection.detectedPieces());
        metrics.put("matchedObjects", (double) detection.matchedPieces());
        put(metrics, "precision", detection.precision());
        put(metrics, "recall", detection.recall());
        put(metrics, "meanMatchedIou", detection.meanMatchedIntersectionOverUnion());
        put(metrics, "matchedBoundaryF1", evaluation.boundaryF1());
        return metrics;
    }

    private static void put(Map<String, Double> metrics, String key, Double value) {
        if (value != null) {
            metrics.put(key, value);
        }
    }

    private static Measurement measured(Map<String, Double> metrics, String note) {
        return new Measurement(Status.MEASURED, metrics, List.of(note));
    }

    private static Measurement unavailable(String note) {
        return new Measurement(Status.UNAVAILABLE, Map.of(), List.of(note));
    }

    private static Shape shape(String id, Point[] points) {
        MatOfPoint contour = new MatOfPoint(points);
        try {
            return new Shape(id, Arrays.asList(points), Imgproc.boundingRect(contour));
        } finally {
            contour.release();
        }
    }

    private static PieceCandidate candidate(Mat image, Point[] points, String id) {
        MatOfPoint contour = new MatOfPoint(points);
        Rect bounds = Imgproc.boundingRect(contour);
        return new PieceCandidate(new PuzzlePiece(id, new NormalizedBounds((double) bounds.x / image.cols(),
                (double) bounds.y / image.rows(), (double) bounds.width / image.cols(),
                (double) bounds.height / image.rows()),
                points.length, 1), contour, bounds);
    }

    private static Rect unionBounds(Rect a, Rect b) {
        int x = Math.min(a.x, b.x);
        int y = Math.min(a.y, b.y);
        return new Rect(x, y, Math.max(a.x + a.width, b.x + b.width) - x,
                Math.max(a.y + a.height, b.y + b.height) - y);
    }

    private static Mat mask(List<Shape> shapes, int width, int height, CoordinateTransform transform) {
        Mat mask = Mat.zeros(height, width, CvType.CV_8UC1);
        for (Shape shape : shapes) {
            Point[] points = shape.points().toArray(Point[]::new);
            MatOfPoint contour = new MatOfPoint(transform == null ? points : mapped(points, transform));
            try {
                Imgproc.fillPoly(mask, List.of(contour), new Scalar(255));
            } finally {
                contour.release();
            }
        }
        return mask;
    }

    private static Point[] mapped(Point[] points, CoordinateTransform transform) {
        return Arrays.stream(points).map(point -> {
            var target = transform.map(point.x, point.y);
            return new Point(Math.round(target.x()), Math.round(target.y()));
        }).toArray(Point[]::new);
    }

    private static Mat matrix(List<Double> values) {
        Mat matrix = new Mat(3, 3, CvType.CV_64F);
        matrix.put(0, 0, values.stream().mapToDouble(Double::doubleValue).toArray());
        return matrix;
    }

    private static Mat readRgba(Path path) throws IOException {
        Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
        if (image.empty() || image.type() != CvType.CV_8UC4) {
            image.release();
            throw new IOException("Stage evaluation requires a readable 8-bit RGBA image: " + path);
        }
        return image;
    }

    private record Measurement(Status status, Map<String, Double> metrics, List<String> notes) {
    }

    @FunctionalInterface
    private interface Operation {
        Measurement measure() throws IOException;
    }

    private static final class InputsScope implements AutoCloseable {
        private final List<Mat> owned = new ArrayList<>();
        private final AnnotationData.Annotations annotations;
        private final Mat photo;
        private final Mat board;
        private final Mat foreground;
        private final Mat reference;
        private final Point[] boardCorners;
        private final Point[] workspaceCorners;
        private final Point[] referenceCorners;
        private final Point[] referenceObjectCorners;
        private final Mat occlusion;
        private final CoordinateTransform photoToBoard;
        private final CoordinateTransform photoToPlane;
        private final List<Point> planeBoard;
        private final List<Shape> loose;
        private final List<Shape> placed;
        private final java.util.Set<String> contactIds;
        private final int rows;
        private final int columns;
        private final LoosePieceDetectionPipeline.PieceSizeEstimate boardPieceSize;
        private final LoosePieceDetectionPipeline.PieceSizeEstimate photoPieceSize;

        private InputsScope(JsonNode truth, AnnotationData.Annotations annotations, Path truthPath) throws IOException {
            this.annotations = annotations;
            try {
                photo = own(OpenCvImages.readColor(Path.of(annotations.photo())));
                int width = photo.cols();
                int height = photo.rows();
                boardCorners = SceneAnnotationEvaluation.polygon(truth.path("board"), width, height)
                        .toArray(Point[]::new);
                workspaceCorners = SceneAnnotationEvaluation.polygon(truth.path("loosePieceRegion"), width, height)
                        .toArray(Point[]::new);
                referenceCorners = SceneAnnotationEvaluation.polygon(truth.path("reference"), width, height)
                        .toArray(Point[]::new);
                referenceObjectCorners = truth.path("referenceObject").isArray()
                        ? SceneAnnotationEvaluation.polygon(truth.path("referenceObject"), width, height)
                                .toArray(Point[]::new)
                        : null;
                loose = SceneAnnotationEvaluation.shapes(truth.path("loosePieces"), width, height);
                placed = SceneAnnotationEvaluation.shapes(truth.path("placedPieces"), width, height);
                contactIds = new java.util.HashSet<>();
                truth.path("contacts").forEach(contact -> {
                    contactIds.add(contact.path("firstPieceId").asText());
                    contactIds.add(contact.path("secondPieceId").asText());
                });
                truth.path("clusters").forEach(cluster -> cluster.forEach(id -> contactIds.add(id.asText())));
                board = own(PerspectiveCropper.rectify(photo, boardCorners));
                photoToBoard = PerspectiveCropper.photoToBoard(boardCorners, width, height, board.cols(), board.rows());
                occlusion = referenceObjectCorners == null
                        ? null
                        : own(BoardOcclusionMask.project(boardCorners, referenceObjectCorners,
                                board.cols(), board.rows()));
                foreground = own(mask(placed, board.cols(), board.rows(), photoToBoard));
                Path truthDirectory = parentDirectory(truthPath);
                reference = own(OpenCvImages.readColor(truthDirectory.resolve("reference.png")));
                JsonNode dataset = JSON
                        .readTree(truthDirectory.resolve("ground-truth.json").toFile());
                if (dataset == null || !dataset.isObject()) {
                    throw new IOException("Stage evaluation requires an object in ground-truth.json.");
                }
                rows = dataset.path("rows").asInt();
                columns = dataset.path("columns").asInt();
                if (rows < 2 || columns < 2) {
                    throw new IOException("Stage evaluation requires a valid generated grid.");
                }
                boardPieceSize = new LoosePieceDetectionPipeline.PieceSizeEstimate(
                        Math.max(1, board.cols() / columns), Math.max(1, board.rows() / rows));
                int medianWidth = median(loose.stream().map(shape -> shape.bounds().width).toList());
                int medianHeight = median(loose.stream().map(shape -> shape.bounds().height).toList());
                photoPieceSize = new LoosePieceDetectionPipeline.PieceSizeEstimate(medianWidth, medianHeight);
                if (!truth.path("planeToPhoto").isArray() || !truth.path("boardPlane").isArray()) {
                    throw new IOException(
                            "Isolated stage evaluation requires scene truth format 2 with plane geometry.");
                }
                List<Double> values = new ArrayList<>();
                truth.path("planeToPhoto").forEach(row -> row.forEach(value -> values.add(value.asDouble())));
                photoToPlane = new CoordinateTransform("plane", "photo", "pixel", width, height, width, height, values)
                        .inverse();
                planeBoard = new ArrayList<>();
                truth.path("boardPlane").forEach(
                        point -> planeBoard.add(new Point(point.path("x").asDouble(), point.path("y").asDouble())));
            } catch (IOException | RuntimeException | Error exception) {
                close();
                throw exception;
            }
        }

        private static int median(List<Integer> values) {
            return values.isEmpty() ? 1 : values.stream().sorted().toList().get(values.size() / 2);
        }

        private Mat own(Mat image) {
            owned.add(image);
            return image;
        }

        @Override
        public void close() {
            owned.forEach(Mat::release);
        }
    }
}
