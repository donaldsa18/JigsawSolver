package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.stream.Stream;

final class RunPublication implements AutoCloseable {
    private final Path root;
    private final Path temporaryDirectory;
    private final Path completedDirectory;
    private boolean moved;
    private boolean published;

    RunPublication(Path root, String kind) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Path runs = Files.createDirectories(this.root.resolve("runs"));
        temporaryDirectory = Files.createTempDirectory(runs, "." + kind + "-");
        completedDirectory = temporaryDirectory.resolveSibling(temporaryDirectory.getFileName().toString().substring(1));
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
