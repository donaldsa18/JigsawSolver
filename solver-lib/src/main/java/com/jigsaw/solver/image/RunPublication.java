package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Properties;
import java.util.stream.Stream;

final class RunPublication implements AutoCloseable {
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private final Path root;
    private final Path temporaryDirectory;
    private final Path completedDirectory;
    private boolean moved;
    private boolean published;

    RunPublication(Path root, String kind) throws IOException {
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
        String prefix = "." + kind + "-v" + version + "-g" + commit
                + "-b" + buildFingerprint(RunCache.codeLocation(JigsawImageService.class))
                + "-" + TIMESTAMP.format(Instant.now()) + "-";
        Path runs = Files.createDirectories(this.root.resolve("runs"));
        temporaryDirectory = Files.createTempDirectory(runs, prefix);
        completedDirectory = temporaryDirectory.resolveSibling(temporaryDirectory.getFileName().toString().substring(1));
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
