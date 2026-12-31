package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Function;

/** Downloads and validates the CC0 table texture once per user. */
final class SceneTextureCache {
    private static final URI TEXTURE = URI.create("https://dl.polyhaven.org/file/ph-assets/Textures/jpg/8k/"
            + "oak_wood_planks/oak_wood_planks_diff_8k.jpg");
    private static final long TEXTURE_BYTES = 32_421_286;
    private static final String TEXTURE_SHA256 =
            "e43dcf1004e3c8f7e90bccc35b8121bd08fb2906fd9e367f1973ceb6d5bf62be";
    private static final String FILE_NAME = "oak_wood_planks_diff_8k.jpg";

    @FunctionalInterface
    interface Download {
        InputStream open() throws IOException;
    }

    private SceneTextureCache() {
    }

    static Path texture() throws IOException {
        Path root = cacheRoot(System.getProperty("os.name"), System::getenv,
                Path.of(System.getProperty("user.home")));
        return resolve(root, FILE_NAME, TEXTURE_BYTES, TEXTURE_SHA256, SceneTextureCache::download);
    }

    static Path cacheRoot(String osName, Function<String, String> environment, Path home) {
        String os = osName.toLowerCase(Locale.ROOT);
        Path base;
        if (os.startsWith("windows")) {
            base = directory(environment.apply("LOCALAPPDATA"), home.resolve("AppData").resolve("Local"));
        } else if (os.startsWith("mac")) {
            base = home.resolve("Library").resolve("Caches");
        } else {
            base = directory(environment.apply("XDG_CACHE_HOME"), home.resolve(".cache"));
        }
        return base.resolve("JigsawSolver").resolve("scene-textures").toAbsolutePath();
    }

    private static Path directory(String value, Path fallback) {
        return value != null && !value.isBlank() && Path.of(value).isAbsolute() ? Path.of(value) : fallback;
    }

    static Path resolve(Path root, String name, long size, String sha256, Download download) throws IOException {
        Path target = root.resolve(name);
        if (matches(target, size, sha256)) {
            return target;
        }
        Files.createDirectories(root);
        Path temporary = Files.createTempFile(root, "scene-texture-", ".part");
        try {
            try (InputStream input = download.open(); var output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > size) {
                        throw new IOException("Downloaded scene texture exceeds its expected size.");
                    }
                    output.write(buffer, 0, count);
                }
            }
            if (!matches(temporary, size, sha256)) {
                throw new IOException("Downloaded scene texture failed integrity verification.");
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException exception) {
                if (!matches(target, size, sha256)) {
                    throw new IOException("Could not publish the downloaded scene texture in " + root, exception);
                }
            }
            return target;
        } catch (IOException exception) {
            throw new IOException("Unable to obtain the high-resolution scene texture; check your connection and "
                    + "cache permissions: " + root, exception);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean matches(Path file, long size, String sha256) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != size) {
            return false;
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
        try (InputStream input = new DigestInputStream(Files.newInputStream(file), digest)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest()).equals(sha256);
    }

    private static InputStream download() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) TEXTURE.toURL().openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(60_000);
        connection.setInstanceFollowRedirects(false);
        int status = connection.getResponseCode();
        if (status != HttpURLConnection.HTTP_OK) {
            connection.disconnect();
            throw new IOException("Scene texture download returned HTTP " + status + ".");
        }
        return connection.getInputStream();
    }
}
