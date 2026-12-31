package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.opencv.core.CvException;
import org.opencv.ml.RTrees;

/** Loads the packaged model through a private, short-lived file required by OpenCV's Java API. */
final class PackagedForestModel {
    static final String RESOURCE = "/com/jigsaw/solver/image/internal/detection/forest-model.xml";
    // Hash and size of the original CRLF checkpoint, stored without Git newline conversion.
    static final String SHA256 = "24b286f3566cdf414616a029d68eec5d850c59662380161ecb7fdd29bb26ed16";
    private static final long MODEL_BYTES = 2_009_088;

    private PackagedForestModel() {
    }

    static RTrees load() throws IOException {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IOException("Cannot load packaged forest: user home is unavailable.");
        }
        return load(Path.of(home, ".jigsaw-solver", "model-cache"), RESOURCE);
    }

    static RTrees load(Path directory, String resource) throws IOException {
        MessageDigest digest = digest();
        try (InputStream source = PackagedForestModel.class.getResourceAsStream(resource)) {
            if (source == null) {
                throw new IOException("Packaged forest model resource is missing: " + resource);
            }
            Files.createDirectories(directory);
            Path file = Files.createTempFile(directory, "forest-", ".xml");
            RTrees trees = null;
            boolean delivered = false;
            try {
                try (DigestInputStream input = new DigestInputStream(source, digest);
                        OutputStream output = Files.newOutputStream(file)) {
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > MODEL_BYTES) {
                            throw new IOException("Packaged forest model has an unexpected size.");
                        }
                        output.write(buffer, 0, count);
                    }
                    if (total != MODEL_BYTES || !SHA256.equals(HexFormat.of().formatHex(digest.digest()))) {
                        throw new IOException("Packaged forest model failed integrity verification.");
                    }
                }
                try {
                    trees = RTrees.load(file.toString());
                    if (trees.empty() || !trees.isTrained() || !trees.isClassifier() || trees.getVarCount() != 6) {
                        throw new IOException("Packaged forest model is invalid.");
                    }
                } catch (CvException exception) {
                    throw new IOException("OpenCV could not load the packaged forest model.", exception);
                }
                Files.delete(file);
                delivered = true;
                return trees;
            } finally {
                if (!delivered) {
                    if (trees != null) {
                        trees.clear();
                    }
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
