package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.opencv.core.Mat;
import org.opencv.videoio.VideoCapture;

import nu.pattern.OpenCV;

/**
 * Times {@code annotate -silent} followed by {@code solve} on a real photo and fingerprints everything they
 * produce, so that an optimization can be checked for both speed and identical output.
 *
 * <p>Arguments: photo, saved annotations.json, work folder, manifest to write, and optionally the manifest the
 * output must be identical to (exit status 1 otherwise).
 */
public final class EndToEndBenchmark {
    private EndToEndBenchmark() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 4 || args.length > 5) {
            System.err.println(
                    "Usage: EndToEndBenchmark <photo> <annotations.json> <work-folder> <manifest> [expected]");
            System.exit(2);
        }
        OpenCV.loadLocally();
        Path photo = Path.of(args[0]).toAbsolutePath().normalize();
        Path work = Files.createDirectories(Path.of(args[2]).toAbsolutePath().normalize());
        Path output = Files.createTempDirectory(work, "run-");
        Files.copy(Path.of(args[1]), output.resolve("annotations.json"));

        PrintStream console = System.out;
        StageRecorder recorder = new StageRecorder(console);
        System.setOut(new PrintStream(recorder, true, StandardCharsets.UTF_8));
        double annotateSeconds;
        double solveSeconds;
        try {
            annotateSeconds = time("annotate", photo.toString(), output.toString(), "-silent");
            solveSeconds = time("solve", output.toString());
        } finally {
            System.setOut(console);
        }

        List<String> manifest = manifest(output, recorder.lines);
        Files.write(Path.of(args[3]), manifest);
        if (System.getProperty("keepOutput") == null) {
            delete(output);
        }
        System.out.printf(Locale.ROOT, "RESULT annotate=%.1fs solve=%.1fs total=%.1fs%n",
                annotateSeconds, solveSeconds, annotateSeconds + solveSeconds);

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
                .replaceAll("report-[0-9]+\\.json", "report-<id>.json")
                // Cache keys hash files that contain those names.
                .replaceAll("\"(input|report|artifacts)\"( ?: ?)\"[0-9a-f]{64}\"", "\"$1\"$2\"<hash>\"");
    }

    /** One entry per output file and per console line. */
    private static List<String> manifest(Path output, List<String> consoleLines) throws IOException {
        List<String> manifest = new ArrayList<>();
        try (Stream<Path> files = Files.walk(output)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                byte[] content = file.toString().endsWith(".mp4") ? lastFrame(file) : Files.readAllBytes(file);
                if (file.toString().endsWith(".json")) {
                    content = withoutRunFolder(new String(content, StandardCharsets.UTF_8), output)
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
