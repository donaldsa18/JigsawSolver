package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

final class ProjectLayout {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path root;
    private final String kind;

    private ProjectLayout(Path root, String kind) {
        this.root = root;
        this.kind = kind;
    }

    static ProjectLayout openOrCreate(Path directory, String kind) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        Path manifest = root.resolve("project.json");
        if (Files.exists(manifest)) {
            ProjectLayout project = open(root);
            if (kind != null && !kind.equals(project.kind)) {
                throw new IOException("Project is not a " + kind + " project: " + root);
            }
            return project;
        }
        if (Files.exists(root)) {
            if (!Files.isDirectory(root)) {
                throw new IOException("Project path is not a directory: " + root);
            }
            try (var entries = Files.list(root)) {
                if (entries.findAny().isPresent()) {
                    throw new IOException("Existing directory is not a project: " + root);
                }
            }
        } else {
            Files.createDirectories(root);
        }
        String actualKind = kind == null ? "photo" : kind;
        Path temporary = Files.createTempFile(root, ".project-", ".tmp");
        try {
            JSON.writeValue(temporary.toFile(), Map.of("formatVersion", 1, "kind", actualKind));
            Files.move(temporary, manifest, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return new ProjectLayout(root, actualKind);
    }

    static ProjectLayout open(Path directory) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        Path manifest = root.resolve("project.json");
        JsonNode data = JSON.readTree(manifest.toFile());
        if (data == null || data.path("formatVersion").asInt() != 1
                || !data.path("kind").isTextual()
                || !java.util.Set.of("scene", "puzzle", "photo").contains(data.path("kind").asText())) {
            throw new IOException("Invalid project manifest: " + manifest);
        }
        return new ProjectLayout(root, data.path("kind").asText());
    }

    Path generated() {
        return root.resolve("generated");
    }

    Path detected() {
        return root.resolve("detected");
    }

    Path solveDataset() throws IOException {
        if (Files.isRegularFile(detected().resolve("annotations.json"))) {
            validateDetectedScene();
            return detected();
        }
        if (Files.exists(detected())) {
            throw new IOException("Detected dataset has no annotation report: " + detected());
        }
        if ("scene".equals(kind)) {
            throw new IOException("Scene project has no current detection results: " + root);
        }
        if (Files.isRegularFile(generated().resolve("annotations.json"))) {
            return generated();
        }
        throw new IOException("Project has no annotations to solve: " + root);
    }

    void validateDetectedScene() throws IOException {
        if (!"scene".equals(kind)) {
            return;
        }
        JsonNode annotation = JSON.readTree(detected().resolve("annotations.json").toFile());
        if (annotation == null || !annotation.path("photo").isTextual()) {
            throw new IOException("Detected annotations have no scene source: " + root);
        }
        Path source = Path.of(annotation.path("photo").asText()).toAbsolutePath().normalize();
        if (!source.startsWith(generated().resolve("runs"))) {
            Path run = source.getParent();
            Path runs = run == null ? null : run.getParent();
            Path generated = runs == null ? null : runs.getParent();
            if (source.getFileName() != null && source.getFileName().toString().equals("scene.png")
                    && runs != null && generated != null
                    && runs.getFileName().toString().equals("runs")
                    && generated.getFileName() != null && generated.getFileName().toString().equals("generated")) {
                throw new IOException("Detected annotations refer to a generated scene outside this project; "
                        + "regenerate or reannotate the scene: " + root);
            }
            return;
        }
        var current = SyntheticPuzzle.readGenerated(generated());
        Path expected = generated().resolve(current.annotationArtifacts()).resolve("scene.png")
                .toAbsolutePath().normalize();
        if (!expected.equals(source)) {
            throw new IOException("Detected annotations do not belong to the current generated scene: " + root);
        }
    }

    static Path solveDirectory(Path input) throws IOException {
        Path path = input.toAbsolutePath().normalize();
        if (Files.isRegularFile(path.resolve("project.json"))) {
            return open(path).solveDataset();
        }
        Path parent = path.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("project.json"))
                && "detected".equals(path.getFileName().toString())) {
            open(parent).validateDetectedScene();
        }
        return path;
    }
}
