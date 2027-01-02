package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.videoio.VideoCapture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import nu.pattern.OpenCV;

/**
 * Times {@code annotate -silent} followed by {@code solve}, or just {@code solve} for a saved generated puzzle,
 * and fingerprints everything they produce so output equivalence can be checked.
 *
 * <p>Arguments: photo (or {@code -} for solve-only), saved annotations.json, work folder, manifest to write,
 * and optionally the manifest the output must be identical to (exit status 1 otherwise).
 */
public final class EndToEndBenchmark {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> RUN_PATH_FIELDS = Set.of(
            "artifactDirectory", "animation", "annotationArtifacts", "report");
    private static final Set<String> RUN_IMAGE_PATH_FIELDS = Set.of("photo", "boardImage", "referenceImage");
    private static final Set<String> CACHE_FINGERPRINT_FIELDS = Set.of("input", "report", "artifacts");

    private EndToEndBenchmark() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 4 || args.length > 5) {
            System.err.println(
                    "Usage: EndToEndBenchmark <photo|-> <annotations.json> <work-folder> <manifest> [expected]");
            System.exit(2);
        }
        OpenCV.loadLocally();
        String requestedThreads = System.getProperty("benchmark.opencv.threads");
        int originalThreads = Core.getNumThreads();
        try {
            configureOpenCvThreads(requestedThreads);
            System.out.printf(Locale.ROOT, "OpenCV threads=%d, available processors=%d%n",
                    Core.getNumThreads(), Runtime.getRuntime().availableProcessors());
            boolean solveOnly = "-".equals(args[0]);
            Path photo = solveOnly ? null : Path.of(args[0]).toAbsolutePath().normalize();
            Path work = Files.createDirectories(Path.of(args[2]).toAbsolutePath().normalize());
            Path output = Files.createTempDirectory(work, "run-");
            ProjectLayout project = ProjectLayout.openOrCreate(output, solveOnly ? "puzzle" : "photo");
            Path dataset = solveOnly ? project.generated() : project.detected();
            Files.createDirectories(dataset);
            seedAnnotations(Path.of(args[1]), dataset);
            if (solveOnly) {
                seedSolveAssets(Path.of(args[1]), dataset);
            }

            PrintStream console = System.out;
            StageRecorder recorder = new StageRecorder(console);
            System.setOut(new PrintStream(recorder, true, StandardCharsets.UTF_8));
            double annotateSeconds = 0;
            double solveSeconds;
            try {
                if (!solveOnly) {
                    annotateSeconds = time("annotate", photo.toString(), output.toString(), "-silent");
                }
                solveSeconds = time(solveArguments(output, System.getProperty("benchmark.solve.algorithm")));
            } finally {
                System.setOut(console);
            }

            List<String> manifest = manifest(output, recorder.lines);
            Path manifestPath = Path.of(args[3]).toAbsolutePath().normalize();
            if (manifestPath.getParent() != null) {
                Files.createDirectories(manifestPath.getParent());
            }
            Files.write(manifestPath, manifest);
            if (System.getProperty("keepOutput") == null) {
                delete(output);
            }
            System.out.printf(Locale.ROOT, "RESULT annotate=%s solve=%.1fs total=%.1fs%n",
                    solveOnly ? "skipped" : String.format(Locale.ROOT, "%.1fs", annotateSeconds),
                    solveSeconds, annotateSeconds + solveSeconds);

            if (args.length == 5) {
                Set<String> expected = new TreeSet<>(Files.readAllLines(Path.of(args[4])));
                Set<String> actual = new TreeSet<>(manifest);
                if (!expected.equals(actual)) {
                    expected.stream().filter(line -> !actual.contains(line))
                            .forEach(line -> System.out.println("EXPECTED " + line));
                    actual.stream().filter(line -> !expected.contains(line))
                            .forEach(line -> System.out.println("ACTUAL   " + line));
                    System.out.println("OUTPUT DIFFERS");
                    System.exit(1);
                }
                System.out.println("OUTPUT IDENTICAL (" + actual.size() + " entries)");
            }
        } finally {
            if (requestedThreads != null) {
                Core.setNumThreads(originalThreads);
            }
        }
    }

    static String[] solveArguments(Path output, String algorithm) {
        return algorithm == null
                ? new String[]{"solve", output.toString()}
                : new String[]{"solve", output.toString(), "-algorithm", algorithm};
    }

    static void configureOpenCvThreads(String requested) {
        if (requested != null) {
            int threads;
            try {
                threads = Integer.parseInt(requested);
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException(
                        "benchmark.opencv.threads must be a positive integer", exception);
            }
            if (threads < 1) {
                throw new IllegalArgumentException("benchmark.opencv.threads must be a positive integer");
            }
            Core.setNumThreads(threads);
        }
    }

    static void seedAnnotations(Path annotations, Path output) throws IOException {
        Path source = annotations.toAbsolutePath().normalize();
        Path sourceRoot = source.getParent();
        if (sourceRoot == null) {
            throw new IOException("Annotation file must have a parent directory: " + annotations);
        }
        JsonNode report = JSON.readTree(source.toFile());
        Set<String> references = new TreeSet<>();
        addHistoryReference(report, "report", references, source);
        JsonNode previousRuns = report.path("previousRuns");
        if (!previousRuns.isMissingNode()) {
            if (!previousRuns.isArray()) {
                throw new IOException("Invalid previous runs in " + source);
            }
            for (JsonNode previous : previousRuns) {
                addHistoryReference(previous, "report", references, source);
            }
        }

        Path sourceHistory = sourceRoot.resolve("history").resolve("annotations").normalize();
        Path realHistory = Files.exists(sourceHistory) ? sourceHistory.toRealPath() : null;
        if (realHistory != null && !realHistory.startsWith(sourceRoot.toRealPath())) {
            throw new IOException("Annotation history escapes its input folder: " + sourceHistory);
        }
        List<Path> sourceReports = new ArrayList<>();
        for (String reference : references) {
            Path relative;
            try {
                relative = Path.of(reference);
            } catch (InvalidPathException exception) {
                throw new IOException("Invalid annotation history reference: " + reference, exception);
            }
            Path reportPath = sourceRoot.resolve(relative).normalize();
            if (relative.isAbsolute() || !reportPath.startsWith(sourceHistory) || realHistory == null
                    || !Files.isRegularFile(reportPath) || !reportPath.toRealPath().startsWith(realHistory)) {
                throw new IOException("Invalid or missing annotation history report: " + reference);
            }
            sourceReports.add(reportPath);
        }

        Path target = output.toAbsolutePath().normalize();
        for (Path reportPath : sourceReports) {
            Path relative = sourceRoot.relativize(reportPath);
            Path targetReport = target.resolve(relative).normalize();
            if (!targetReport.startsWith(target)) {
                throw new IOException("Annotation history reference escapes benchmark output: " + relative);
            }
            Files.createDirectories(targetReport.getParent());
            Files.copy(reportPath, targetReport);
        }
        Files.copy(source, target.resolve("annotations.json"));
    }

    static void seedSolveAssets(Path annotations, Path output) throws IOException {
        Path source = annotations.toAbsolutePath().normalize();
        Path sourceRoot = source.getParent();
        if (sourceRoot == null) {
            throw new IOException("Annotation file must have a parent directory: " + annotations);
        }
        JsonNode document = JSON.readTree(source.toFile());
        JsonNode artifactDirectory = document.path("artifactDirectory");
        if (!artifactDirectory.isTextual() || artifactDirectory.asText().isBlank()) {
            throw new IOException("Missing annotation artifact directory in " + source);
        }
        Path relative;
        try {
            relative = Path.of(artifactDirectory.asText());
        } catch (InvalidPathException exception) {
            throw new IOException("Invalid annotation artifact directory: " + artifactDirectory.asText(), exception);
        }
        Path runs = sourceRoot.resolve("runs").normalize();
        Path sourceArtifacts = sourceRoot.resolve(relative).normalize();
        Path realRoot = sourceRoot.toRealPath();
        Path realRuns = Files.exists(runs) ? runs.toRealPath() : null;
        if (relative.isAbsolute() || !sourceArtifacts.startsWith(runs) || !Files.isDirectory(sourceArtifacts)
                || realRuns == null || !realRuns.startsWith(realRoot)
                || !sourceArtifacts.toRealPath().startsWith(realRuns)) {
            throw new IOException("Invalid annotation artifact directory: " + artifactDirectory.asText());
        }
        Path target = output.toAbsolutePath().normalize();
        Path targetArtifacts = target.resolve(relative).normalize();
        if (!targetArtifacts.startsWith(target)) {
            throw new IOException("Annotation artifact directory escapes benchmark output: " + relative);
        }
        try (Stream<Path> paths = Files.walk(sourceArtifacts)) {
            for (Path path : paths.toList()) {
                if (Files.isSymbolicLink(path)) {
                    throw new IOException("Symbolic link in annotation artifacts: " + path);
                }
                Path targetPath = targetArtifacts.resolve(sourceArtifacts.relativize(path));
                if (Files.isDirectory(path)) {
                    Files.createDirectories(targetPath);
                } else if (Files.isRegularFile(path)) {
                    Files.createDirectories(targetPath.getParent());
                    Files.copy(path, targetPath);
                } else {
                    throw new IOException("Unsupported annotation artifact: " + path);
                }
            }
        }
    }

    private static void addHistoryReference(JsonNode document, String field, Set<String> references, Path source)
            throws IOException {
        JsonNode reference = document.path(field);
        if (reference.isMissingNode()) {
            return;
        }
        if (!reference.isTextual() || reference.asText().isBlank()) {
            throw new IOException("Invalid annotation history reference in " + source);
        }
        references.add(reference.asText());
    }

    private static double time(String... command) throws IOException {
        long started = System.nanoTime();
        int status = JigsawSolverCli.run(command);
        if (status != 0) {
            throw new IllegalStateException(command[0] + " failed with status " + status);
        }
        return (System.nanoTime() - started) / 1e9;
    }

    /** Removes the run's temporary folder, so that runs in different work folders compare equal. */
    private static String withoutRunFolder(String text, Path output) {
        String path = output.toString();
        return text.replace(path.replace("\\", "\\\\"), "<run>")
                .replace(path, "<run>")
                .replace(output.getFileName().toString(), "<run>")
                // Run folders are named from the time, build fingerprint and a random suffix.
                .replaceAll("(annotation|solve)-[0-9v][A-Za-z0-9._+-]*", "$1-<id>")
                .replaceAll("report-[A-Za-z0-9_-]+\\.json", "report-<id>.json");
    }

    /** One entry per output file and per console line. */
    private static List<String> manifest(Path output, List<String> consoleLines) throws IOException {
        List<String> manifest = new ArrayList<>();
        try (Stream<Path> files = Files.walk(output)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                byte[] content = file.toString().endsWith(".mp4") ? lastFrame(file) : Files.readAllBytes(file);
                if (file.toString().endsWith(".json")) {
                    content = normalizeJson(new String(content, StandardCharsets.UTF_8), output)
                            .getBytes(StandardCharsets.UTF_8);
                }
                manifest.add(sha256(content) + " " + withoutRunFolder(output.relativize(file).toString(), output));
            }
        }
        consoleLines.stream()
                .filter(line -> !line.startsWith("Finished in ") && !line.startsWith("[done] ")
                        && !line.startsWith("Rendering animation: "))
                .forEach(line -> manifest.add("console " + withoutRunFolder(line, output)));
        return manifest;
    }

    static String normalizeJson(String text, Path output) throws IOException {
        JsonNode document = JSON.readTree(text);
        normalizeJson(document, output);
        return JSON.writeValueAsString(sortedObjectKeys(document));
    }

    private static JsonNode sortedObjectKeys(JsonNode value) {
        if (value.isObject()) {
            ObjectNode sorted = JSON.createObjectNode();
            Set<String> names = new TreeSet<>();
            value.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                sorted.set(name, sortedObjectKeys(value.get(name)));
            }
            return sorted;
        }
        if (value.isArray()) {
            var sorted = JSON.createArrayNode();
            value.forEach(child -> sorted.add(sortedObjectKeys(child)));
            return sorted;
        }
        return value;
    }

    private static void normalizeJson(JsonNode value, Path output) {
        if (value.isObject()) {
            ObjectNode object = (ObjectNode) value;
            Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String name = entry.getKey();
                JsonNode child = entry.getValue();
                if (child.isTextual() && (RUN_PATH_FIELDS.contains(name)
                        || (RUN_IMAGE_PATH_FIELDS.contains(name)
                                && child.asText().startsWith(output.toString()
                                        + output.getFileSystem().getSeparator())))) {
                    object.put(name, withoutRunFolder(child.asText(), output));
                } else if ("cache".equals(name) && child.isObject()) {
                    normalizeCache((ObjectNode) child);
                } else {
                    normalizeJson(child, output);
                }
            }
        } else if (value.isArray()) {
            value.forEach(child -> normalizeJson(child, output));
        }
    }

    private static void normalizeCache(ObjectNode cache) {
        for (String field : CACHE_FINGERPRINT_FIELDS) {
            JsonNode value = cache.path(field);
            if (value.isTextual() && value.asText().matches("[0-9a-fA-F]{64}")) {
                cache.put(field, "<hash>");
            }
        }
    }

    /** Encoded video bytes are not compared, only the size and pixels of the final decoded frame. */
    private static byte[] lastFrame(Path video) throws IOException {
        VideoCapture capture = new VideoCapture(video.toString());
        Mat frame = new Mat();
        Mat last = new Mat();
        try {
            while (capture.read(frame)) {
                frame.copyTo(last);
            }
            if (last.empty()) {
                throw new IOException("No frames could be read from " + video);
            }
            byte[] pixels = new byte[Math.toIntExact(last.total() * last.elemSize())];
            last.get(0, 0, pixels);
            return (last.cols() + "x" + last.rows() + " " + sha256(pixels)).getBytes(StandardCharsets.UTF_8);
        } finally {
            capture.release();
            frame.release();
            last.release();
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void delete(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /** Collects console lines and echoes each with the time it appeared, to show where the time goes. */
    private static final class StageRecorder extends OutputStream {
        private final PrintStream console;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final List<String> lines = new ArrayList<>();
        private final long started = System.nanoTime();

        private StageRecorder(PrintStream console) {
            this.console = console;
        }

        @Override
        public synchronized void write(int value) {
            if (value == '\n') {
                String text = line.toString(StandardCharsets.UTF_8).stripTrailing();
                line.reset();
                lines.add(text);
                console.printf(Locale.ROOT, "[%6.1fs] %s%n", (System.nanoTime() - started) / 1e9, text);
            } else {
                line.write(value);
            }
        }
    }
}
