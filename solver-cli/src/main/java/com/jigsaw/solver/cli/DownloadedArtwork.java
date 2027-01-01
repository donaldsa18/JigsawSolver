package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;

record DownloadedArtwork(Path image, ArtworkSource source, Path originalImage) implements AutoCloseable {
    DownloadedArtwork(Path image, ArtworkSource source) {
        this(image, source, image);
    }

    @Override
    public void close() throws IOException {
        try {
            Files.deleteIfExists(image);
        } finally {
            if (!image.equals(originalImage)) {
                Files.deleteIfExists(originalImage);
            }
        }
    }
}
