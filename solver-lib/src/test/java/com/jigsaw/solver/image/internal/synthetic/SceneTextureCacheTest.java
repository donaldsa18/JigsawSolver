package com.jigsaw.solver.image.internal.synthetic;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneTextureCacheTest {
    private static final byte[] TEXTURE = {1, 2, 3, 4};

    @Test
    void selectionIsSeededAndCoversAllTextures() {
        var selected = new HashSet<String>();
        for (long seed = 0; seed < 128; seed++) {
            var texture = SceneTextureCache.select(seed);
            assertEquals(texture, SceneTextureCache.select(seed));
            selected.add(texture.name());
        }
        assertEquals(java.util.Set.of("american_walnut_veneer", "coated_pine", "oak_wood_planks"), selected);
    }

    @Test
    void downloadsOnceAndRepairsCorruptedCache(@TempDir Path root) throws Exception {
        String hash = hash(TEXTURE);
        AtomicInteger downloads = new AtomicInteger();
        SceneTextureCache.Download download = () -> {
            downloads.incrementAndGet();
            return new ByteArrayInputStream(TEXTURE);
        };
        Path cached = SceneTextureCache.resolve(root, "texture.jpg", TEXTURE.length, hash, download);
        assertArrayEquals(TEXTURE, Files.readAllBytes(cached));
        SceneTextureCache.resolve(root, "texture.jpg", TEXTURE.length, hash, download);
        assertEquals(1, downloads.get());
        Files.write(cached, new byte[]{4, 3, 2, 1});
        SceneTextureCache.resolve(root, "texture.jpg", TEXTURE.length, hash, download);
        assertEquals(2, downloads.get());
        assertArrayEquals(TEXTURE, Files.readAllBytes(cached));
    }

    @Test
    void reportsUnavailableOrInvalidDownloadWithoutPublishing(@TempDir Path root) throws Exception {
        String hash = hash(TEXTURE);
        IOException error = assertThrows(IOException.class, () -> SceneTextureCache.resolve(root, "texture.jpg",
                TEXTURE.length, hash, () -> {
                    throw new IOException("offline");
                }));
        assertTrue(error.getMessage().contains("high-resolution scene texture"));
        assertThrows(IOException.class, () -> SceneTextureCache.resolve(root, "texture.jpg", TEXTURE.length, hash,
                () -> new ByteArrayInputStream(new byte[]{9, 8, 7, 6})));
        assertThrows(IOException.class, () -> SceneTextureCache.resolve(root, "texture.jpg", TEXTURE.length, hash,
                () -> new ByteArrayInputStream(new byte[]{1, 2, 3, 4, 5})));
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
