package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class RunPublication implements AutoCloseable {
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ANNOTATION_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSSSSSSSS'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter PARSE_TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("uuuuMMdd'T'HHmmss")
            .optionalStart().appendPattern(".SSSSSSSSS").optionalEnd()
            .appendLiteral('Z').toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern CURRENT_ANNOTATION_NAME = Pattern.compile(
            "^annotation-(\\d{8}T\\d{6}\\.\\d{9}Z)-v.+-g[0-9a-fA-F]{7,40}-b[0-9a-fA-F]{12}$");
    private static final Pattern PREVIOUS_ANNOTATION_NAME = Pattern.compile(
            "^annotation-v.+-g[0-9a-fA-F]{7,40}-b[0-9a-fA-F]{12}-(\\d{8}T\\d{6}Z)-[A-Za-z0-9_-]+$");
    private final Path root;
    private final Path temporaryDirectory;
    private final Path completedDirectory;
    private boolean moved;
    private boolean published;

    RunPublication(Path root, String kind) throws IOException {
        this(root, kind, Instant.now());
    }

    RunPublication(Path root, String kind, Instant timestamp) throws IOException {
        this(root, kind, timestamp, null);
    }

    private RunPublication(Path root, String kind, Instant timestamp, String annotationTimestamp) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Properties build = new Properties();
        try (var input = RunPublication.class.getResourceAsStream("build-info.properties")) {
            if (input == null) {
                throw new IOException("Missing build metadata; rebuild the solver library with Maven.");
            }
            build.load(input);
        }
        String version = build.getProperty("version", "");
        String commit = build.getProperty("commit", "");
        if (!version.matches("[A-Za-z0-9._+-]+") || !commit.matches("[0-9a-fA-F]{7,40}")) {
            throw new IOException("Invalid build metadata; rebuild the solver library from a Git checkout.");
        }
        String identity = "-v" + version + "-g" + commit
                + "-b" + buildFingerprint(RunCache.codeLocation(JigsawImageService.class));
        Path runs = Files.createDirectories(this.root.resolve("runs"));
        if ("annotation".equals(kind)) {
            Path temporary;
            Path completed;
            while (true) {
                String name = kind + "-" + ANNOTATION_TIMESTAMP.format(timestamp) + identity;
                temporary = runs.resolve("." + name);
                completed = runs.resolve(name);
                try {
                    Files.createDirectory(temporary);
                } catch (FileAlreadyExistsException exception) {
                    timestamp = timestamp.plusNanos(1);
                    continue;
                }
                if (!Files.exists(completed)) {
                    break;
                }
                Files.delete(temporary);
                timestamp = timestamp.plusNanos(1);
            }
            temporaryDirectory = temporary;
            completedDirectory = completed;
        } else {
            String prefix = annotationTimestamp == null
                    ? "." + kind + identity + "-" + TIMESTAMP.format(timestamp) + "-"
                    : "." + kind + "-" + annotationTimestamp + identity + "-";
            temporaryDirectory = Files.createTempDirectory(runs, prefix);
            completedDirectory = temporaryDirectory.resolveSibling(
                    temporaryDirectory.getFileName().toString().substring(1));
        }
    }

    static RunPublication forSolve(Path root, Path annotationDirectory, Consumer<String> progress) throws IOException {
        Optional<String> timestamp = annotationTimestamp(annotationDirectory.getFileName().toString());
        if (timestamp.isEmpty()) {
            progress.accept("The annotation run has no recognizable timestamp; "
                    + "the solve run will use its own timestamp.");
            return new RunPublication(root, "solve");
        }
        return new RunPublication(root, "solve", Instant.now(), timestamp.get());
    }

    private static Optional<String> annotationTimestamp(String name) {
        var matcher = CURRENT_ANNOTATION_NAME.matcher(name);
        if (!matcher.matches()) {
            matcher = PREVIOUS_ANNOTATION_NAME.matcher(name);
            if (!matcher.matches()) {
                return Optional.empty();
            }
        }
        String timestamp = matcher.group(1);
        try {
            LocalDateTime.parse(timestamp, PARSE_TIMESTAMP);
            return Optional.of(timestamp);
        } catch (DateTimeParseException exception) {
            return Optional.empty();
        }
    }

    static String buildFingerprint(Path code) throws IOException {
        RunCache.Fingerprint fingerprint = new RunCache.Fingerprint();
        if (Files.isDirectory(code)) {
            fingerprint.addDirectory(code);
        } else {
            fingerprint.addFile(code);
        }
        return fingerprint.finish().substring(0, 12);
    }

    Path temporaryDirectory() {
        return temporaryDirectory;
    }

    Path completedDirectory() {
        return completedDirectory;
    }

    String relativeDirectory() {
        return root.relativize(completedDirectory).toString().replace('\\', '/');
    }

    static ObjectNode withHistory(Path path, Object report, ObjectMapper json) throws IOException {
        ObjectNode current = json.valueToTree(report);
        ArrayNode history = json.createArrayNode();
        if (Files.exists(path)) {
            JsonNode existing = json.readTree(path.toFile());
            if (!(existing instanceof ObjectNode previous) || previous.path("formatVersion").asInt() != 1) {
                throw new IOException("Unsupported existing result format: " + path
                        + ". Use a new output folder.");
            }
            JsonNode previousRuns = previous.remove("previousRuns");
            if (previousRuns != null) {
                if (!previousRuns.isArray()) {
                    throw new IOException("Invalid previous runs in " + path);
                }
                history.addAll((ArrayNode) previousRuns);
            }
            history.add(previous);
        }
        current.set("previousRuns", history);
        return current;
    }

    void publish(String fileName, Object document, ObjectMapper json) throws IOException {
        Path temporaryJson = Files.createTempFile(root, ".report-", ".tmp");
        try {
            json.writeValue(temporaryJson.toFile(), document);
            Files.move(temporaryDirectory, completedDirectory, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
            Files.move(temporaryJson, root.resolve(fileName),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            published = true;
        } finally {
            Files.deleteIfExists(temporaryJson);
        }
    }

    @Override
    public void close() throws IOException {
        if (published) {
            return;
        }
        Path directory = moved ? completedDirectory : temporaryDirectory;
        if (Files.exists(directory)) {
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
