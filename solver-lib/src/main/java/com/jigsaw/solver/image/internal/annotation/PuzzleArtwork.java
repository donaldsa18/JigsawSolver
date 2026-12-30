package com.jigsaw.solver.image.internal.annotation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.run.RunCache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class PuzzleArtwork {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PuzzleArtwork() {
    }

    public static Availability resolve(Path root, Path artifacts, String photo, Boolean artworkAvailable)
            throws IOException {
        if (artworkAvailable != null) {
            return new Availability(artworkAvailable, null, null);
        }
        if (!"synthetic".equals(photo)) {
            return new Availability(true, null, null);
        }

        Path metadata = artifacts.resolve("ground-truth.json");
        if (!Files.isRegularFile(metadata)
                && artifacts.equals(root.resolve("runs").resolve("synthetic"))) {
            metadata = root.resolve("ground-truth.json");
        }
        if (!Files.isRegularFile(metadata)) {
            throw new IOException("Generated puzzle annotations do not specify artwork availability and their "
                    + "ground truth is missing: " + metadata + ". Regenerate the puzzle or restore ground-truth.json.");
        }
        String fingerprint = RunCache.fileFingerprint(metadata);
        JsonNode groundTruth = JSON.readTree(metadata.toFile());
        RunCache.verifyFileUnchanged(metadata, fingerprint);
        JsonNode mode = groundTruth == null ? null : groundTruth.get("mode");
        if (mode == null || !mode.isTextual()
                || !("white".equals(mode.textValue()) || "image".equals(mode.textValue()))) {
            throw new IOException("Invalid generated puzzle artwork mode in " + metadata);
        }
        return new Availability("image".equals(mode.textValue()), metadata, fingerprint);
    }

    public record Availability(boolean available, Path legacyMetadata, String legacyFingerprint) {
        public void addTo(RunCache.Fingerprint fingerprint) throws IOException {
            if (legacyMetadata != null) {
                RunCache.verifyFileUnchanged(legacyMetadata, legacyFingerprint);
                fingerprint.addFile(legacyMetadata);
            }
        }
    }
}
