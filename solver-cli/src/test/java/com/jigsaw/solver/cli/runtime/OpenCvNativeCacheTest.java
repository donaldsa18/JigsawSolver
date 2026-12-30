package com.jigsaw.solver.cli.runtime;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class OpenCvNativeCacheTest {
    private static final String CONTENT = "native library bytes";

    @TempDir
    Path temporary;

    @Test
    void openPnpJarContainsTheLibraryForThisPlatform() {
        assertNotNull(OpenCV.class.getResource(OpenCvNativeCache.resourceName(
                System.getProperty("os.name"), System.getProperty("os.arch"))));
    }

    @Test
    void reusesValidFileAndReplacesTruncatedOrCorruptOne() throws IOException {
        URL resource = jarResource();
        Path root = temporary.resolve("cache");

        Path library = OpenCvNativeCache.extract(resource, root);
        assertEquals(CONTENT, Files.readString(library));

        FileTime marker = FileTime.fromMillis(1_000_000);
        Files.setLastModifiedTime(library, marker);
        assertEquals(library, OpenCvNativeCache.extract(resource, root));
        assertEquals(marker, Files.getLastModifiedTime(library));

        for (String damaged : new String[] {CONTENT.substring(0, 5), CONTENT.replace('n', 'N')}) {
            Files.writeString(library, damaged);
            assertEquals(CONTENT, Files.readString(OpenCvNativeCache.extract(resource, root)));
        }
        try (Stream<Path> files = Files.list(library.getParent())) {
            assertEquals(1, files.count(), "partial files must not remain");
        }
    }

    private URL jarResource() throws IOException {
        Path jar = temporary.resolve("natives.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("natives/library.bin"));
            output.write(CONTENT.getBytes(StandardCharsets.UTF_8));
        }
        return URI.create("jar:" + jar.toUri() + "!/natives/library.bin").toURL();
    }
}
