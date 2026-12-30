package com.jigsaw.solver.cli.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;

/** Extracts the OpenCV native library from the OpenPnP JAR into a per-user cache, once per library build. */
final class OpenCvNativeCache {
    // Must match the org.openpnp:opencv dependency.
    private static final String VERSION = "4.9.0-0";
    private static final String LIBRARY = "opencv_java490";

    private OpenCvNativeCache() {
    }

    static String resourceName(String osName, String osArch) {
        String arch = switch (osArch) {
            case "amd64", "x86_64" -> "x86_64";
            case "x86", "i386", "i686" -> "x86_32";
            case "arm" -> "ARMv7";
            case "aarch64", "arm64" -> "ARMv8";
            default -> throw new UnsupportedOperationException("Unsupported architecture: " + osArch);
        };
        String os = osName.toLowerCase(Locale.ROOT);
        String file;
        if (os.startsWith("windows")) {
            file = "windows/" + arch + "/" + LIBRARY + ".dll";
        } else if (os.startsWith("mac")) {
            file = "osx/" + arch + "/lib" + LIBRARY + ".dylib";
        } else if (os.startsWith("linux")) {
            file = "linux/" + arch + "/lib" + LIBRARY + ".so";
        } else {
            throw new UnsupportedOperationException("Unsupported operating system: " + osName);
        }
        return "/nu/pattern/opencv/" + file;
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
        return base.resolve("JigsawSolver").resolve("opencv").toAbsolutePath();
    }

    private static Path directory(String value, Path fallback) {
        return value != null && Path.of(value).isAbsolute() ? Path.of(value) : fallback;
    }

    /**
     * Returns a cached copy of the JAR entry whose size and CRC match the JAR, writing it if necessary.
     * Safe to call from concurrent processes: the file is only ever published by an atomic move.
     */
    static Path extract(URL resource, Path root) throws IOException {
        if (resource == null || !(resource.openConnection() instanceof JarURLConnection connection)) {
            throw new IOException("Native library is not available from a JAR: " + resource);
        }
        connection.setUseCaches(false);
        try (JarFile jar = connection.getJarFile()) {
            JarEntry entry = connection.getJarEntry();
            Path directory = root.resolve(VERSION + "-" + Long.toHexString(entry.getCrc()));
            Path target = directory.resolve(Path.of(entry.getName()).getFileName());
            if (matches(target, entry)) {
                return target;
            }
            Files.createDirectories(directory);
            Path partial = Files.createTempFile(directory, "extract-", ".tmp");
            try {
                try (InputStream input = jar.getInputStream(entry)) {
                    Files.copy(input, partial, StandardCopyOption.REPLACE_EXISTING);
                }
                publish(partial, target, entry);
            } finally {
                Files.deleteIfExists(partial);
            }
            return target;
        }
    }

    private static void publish(Path partial, Path target, JarEntry entry) throws IOException {
        if (!matches(partial, entry)) {
            throw new IOException("Extracted native library is incomplete: " + partial);
        }
        try {
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Another process may have published the file first and already loaded it.
            if (!matches(target, entry)) {
                throw e;
            }
        }
    }

    private static boolean matches(Path file, JarEntry entry) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != entry.getSize()) {
            return false;
        }
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[1 << 16];
        try (InputStream input = Files.newInputStream(file)) {
            for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) {
                crc.update(buffer, 0, read);
            }
        }
        return crc.getValue() == entry.getCrc();
    }
}
