package com.jigsaw.solver.cli;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RijksArtworkClientTest {
    private static final String LICENSE = "https://creativecommons.org/publicdomain/mark/1.0/";

    @Test
    void refusesUntrustedDownloadUrlsBeforeOpeningConnections() {
        var transport = new ArtworkHttpClient(Set.of("data.rijksmuseum.nl"), Set.of("iiif.micr.io"));
        for (String url : List.of("http://iiif.micr.io/sample", "https://user@iiif.micr.io/sample",
                "https://iiif.micr.io:443/sample", "https://untrusted.invalid/sample", "file:///sample")) {
            assertThrows(IOException.class, () -> transport.get(URI.create(url), 1024), url);
        }
    }

    @Test
    void refusesTruncatedJpegEvenWhenItsHeaderDimensionsAreCorrect(@TempDir Path directory) throws Exception {
        byte[] complete = jpeg(128, 128);
        byte[] truncated = Arrays.copyOf(complete, complete.length - 2);
        var client = new RijksArtworkClient((uri, maximum) -> {
            if (uri.getHost().equals("data.rijksmuseum.nl")) {
                return metadata(LICENSE);
            }
            return uri.getPath().endsWith("info.json")
                    ? bytes("{\"width\":300,\"height\":300,\"maxArea\":100000}")
                    : truncated;
        }, List.of(entry(1, 300, 300, 100_000)), directory);
        assertThrows(IOException.class, () -> client.download(42, 2, 2, 1));
    }

    @ParameterizedTest
    @EnabledIfSystemProperty(named = "jigsaw.test.liveArtwork", matches = "true")
    @CsvSource({
            "6001884525460535897,31,33,2",
            "42,31,33,2",
            "-42,31,33,2",
            "9223372036854775807,31,33,2",
            "42,20,30,2",
            "-42,30,20,2",
            "42,2,2,6",
            "-9223372036854775808,2,2,1"
    })
    void downloadsLiveArtworkAtRequiredResolutionAndReplaysOffline(long seed, int rows, int columns, int scale,
            @TempDir Path directory) throws Exception {
        var catalog = RijksArtworkClient.readCatalog();
        var transport = new ArtworkHttpClient(Set.of("data.rijksmuseum.nl"), Set.of("iiif.micr.io"));
        var client = new RijksArtworkClient(transport::get, catalog, directory);
        byte[] original;
        try (var artwork = client.download(seed, rows, columns, scale)) {
            original = Files.readAllBytes(artwork.image());
            var decoded = ImageIO.read(artwork.image().toFile());
            assertEquals(columns * 64 * scale, decoded.getWidth());
            assertEquals(rows * 64 * scale, decoded.getHeight());
            decoded.flush();
            System.out.printf("LIVE seed=%d grid=%dx%d scale=%d object=%d bytes=%d sha256=%s%n",
                    seed, rows, columns, scale, artwork.source().objectId(), original.length,
                    artwork.source().provenance().sha256());
            if (seed == 6001884525460535897L) {
                Path output = directory.resolve("scene");
                SyntheticPuzzle.generate(output, new SyntheticPuzzle.Options(rows, columns, seed, artwork.image(),
                        50, true, SyntheticPuzzle.CutStyle.CLASSIC, 12), artwork.source(), artwork.originalImage());
                Path run = output.resolve(SyntheticPuzzle.readGenerated(output).annotationArtifacts());
                try (var input = ImageIO.createImageInputStream(run.resolve("scene.png").toFile())) {
                    var reader = ImageIO.getImageReaders(input).next();
                    try {
                        reader.setInput(input);
                        assertEquals(4000, reader.getWidth(0));
                        assertEquals(3000, reader.getHeight(0));
                    } finally {
                        reader.dispose();
                    }
                }
                assertArrayEquals(original, Files.readAllBytes(run.resolve("source-artwork.jpg")));
                System.out.println("LIVE reported seed rendered 31x33 pieces at 4000x3000 (12 MP).");
            }
        }
        var offline = new RijksArtworkClient((uri, maximum) -> {
            throw new AssertionError("Cached replay must not make network requests");
        }, catalog, directory);
        try (var artwork = offline.download(seed, rows, columns, scale)) {
            assertArrayEquals(original, Files.readAllBytes(artwork.image()));
        }
    }

    @Test
    void publishesDownloadedBytesAndProvenanceInGeneratedRun(@TempDir Path directory) throws Exception {
        var client = new RijksArtworkClient((uri, maximum) -> {
            if (uri.getHost().equals("data.rijksmuseum.nl")) {
                return metadata(LICENSE);
            }
            return uri.getPath().endsWith("info.json")
                    ? bytes("{\"width\":300,\"height\":300,\"maxArea\":100000}")
                    : jpeg(128, 128);
        }, List.of(entry(1, 300, 300, 100_000)), directory.resolve("cache"));
        Path output = directory.resolve("puzzle");
        try (var artwork = client.download(42, 2, 2, 1)) {
            SyntheticPuzzle.generate(output, new SyntheticPuzzle.Options(2, 2, 42, artwork.image(), 50),
                    artwork.source(), artwork.originalImage());
            Path run = output.resolve(SyntheticPuzzle.readGenerated(output).annotationArtifacts());
            assertArrayEquals(Files.readAllBytes(artwork.image()),
                    Files.readAllBytes(run.resolve("source-artwork.jpg")));
            assertEquals(artwork.source(), new ObjectMapper().readValue(run.resolve("artwork-source.json").toFile(),
                    SyntheticPuzzle.ArtworkSource.class));
        }
    }

    @Test
    void selectsEligibleNativeCropAndReplaysCachedBytesWithoutNetwork(@TempDir Path directory) throws Exception {
        List<URI> requests = new ArrayList<>();
        byte[] image = jpeg(128, 128);
        var entry = entry(200100001, 300, 200, 20_000);
        var client = new RijksArtworkClient((uri, maximum) -> {
            requests.add(uri);
            if (uri.getHost().equals("data.rijksmuseum.nl")) {
                return metadata(LICENSE);
            }
            if (uri.getPath().endsWith("info.json")) {
                return bytes("{\"width\":300,\"height\":200,\"maxArea\":20000}");
            }
            assertEquals("/sample/50,0,200,200/128,128/0/default.jpg", uri.getPath());
            return image;
        }, List.of(entry(200100000, 127, 300, 20_000), entry), directory);
        Path temporary;
        try (var first = client.download(42, 2, 2, 1)) {
            temporary = first.image();
            assertEquals(entry.objectId(), first.source().objectId());
            assertEquals("rijksmuseum-v1", first.source().provenance().catalogVersion());
            assertEquals(LICENSE, first.source().provenance().license());
            assertEquals(50, first.source().provenance().crop().x());
            assertArrayEquals(image, Files.readAllBytes(first.image()));
        }
        assertFalse(Files.exists(temporary));
        assertEquals(3, requests.size());
        var offline = new RijksArtworkClient((uri, maximum) -> {
            throw new IOException("Network must not be used for a cached replay");
        }, List.of(entry(200100000, 127, 300, 20_000), entry), directory);
        try (var replay = offline.download(42, 2, 2, 1)) {
            assertArrayEquals(image, Files.readAllBytes(replay.image()));
        }
    }

    @Test
    void rejectsResolutionAndServerLimitsBeforeAnyRequests(@TempDir Path directory) {
        var transport = (ArtworkHttpClient.Transport) (uri, maximum) -> {
            throw new AssertionError("Ineligible artwork must not be downloaded");
        };
        var tooSmall = new RijksArtworkClient(transport, List.of(entry(1, 127, 1000, 100_000)), directory);
        IOException resolution = assertThrows(IOException.class, () -> tooSmall.download(42, 2, 2, 1));
        assertTrue(resolution.getMessage().contains("128x128"));
        assertTrue(resolution.getMessage().contains("resolution"));
        var limited = new RijksArtworkClient(transport, List.of(entry(1, 1000, 1000, 16_383)), directory);
        IOException area = assertThrows(IOException.class, () -> limited.download(42, 2, 2, 1));
        assertTrue(area.getMessage().contains("server"));
    }

    @Test
    void rejectsMetadataRightsRatherThanAssumingMetadataCc0LicensesTheImage(@TempDir Path directory) {
        for (String license : List.of("", "https://creativecommons.org/licenses/by/4.0/")) {
            var client = new RijksArtworkClient((uri, maximum) -> {
                assertEquals("data.rijksmuseum.nl", uri.getHost());
                return metadata(license);
            }, List.of(entry(1, 300, 300, 100_000)), directory);
            IOException error = assertThrows(IOException.class, () -> client.download(42, 2, 2, 1));
            assertTrue(error.getMessage().contains("image rights"));
        }
    }

    @Test
    void rejectsChangedImageMetadataAndUndersizedDownloadedImage(@TempDir Path directory) throws Exception {
        for (boolean changed : new boolean[]{true, false}) {
            var client = new RijksArtworkClient((uri, maximum) -> {
                if (uri.getHost().equals("data.rijksmuseum.nl")) {
                    return metadata(LICENSE);
                }
                if (uri.getPath().endsWith("info.json")) {
                    return bytes(changed
                            ? "{\"width\":100,\"height\":100,\"maxArea\":100000}"
                            : "{\"width\":300,\"height\":300,\"maxArea\":100000}");
                }
                return jpeg(127, 128);
            }, List.of(entry(1, 300, 300, 100_000)), directory.resolve(Boolean.toString(changed)));
            assertThrows(IOException.class, () -> client.download(42, 2, 2, 1));
        }
    }

    @Test
    void refusesCorruptCacheAndDoesNotSwitchArtworkAfterDownloadFailure(@TempDir Path directory) throws Exception {
        var client = new RijksArtworkClient((uri, maximum) -> {
            if (uri.getHost().equals("data.rijksmuseum.nl")) {
                return metadata(LICENSE);
            }
            if (uri.getPath().endsWith("info.json")) {
                return bytes("{\"width\":300,\"height\":300,\"maxArea\":100000}");
            }
            return jpeg(128, 128);
        }, List.of(entry(1, 300, 300, 100_000)), directory);
        try (var result = client.download(42, 2, 2, 1)) {
            assertTrue(Files.exists(result.image()));
        }
        try (var files = Files.walk(directory)) {
            Path cached = files.filter(path -> path.getFileName().toString().equals("image.jpg"))
                    .findFirst().orElseThrow();
            Files.writeString(cached, "corrupt");
        }
        IOException corrupt = assertThrows(IOException.class, () -> client.download(42, 2, 2, 1));
        assertTrue(corrupt.getMessage().contains("cache"));
        var failed = new RijksArtworkClient((uri, maximum) -> {
            if (uri.getHost().equals("data.rijksmuseum.nl")) {
                return metadata(LICENSE);
            }
            throw new IOException("HTTP 503");
        }, List.of(entry(1, 300, 300, 100_000)), directory.resolve("failure"));
        IOException error = assertThrows(IOException.class, () -> failed.download(42, 2, 2, 1));
        assertTrue(error.getMessage().contains("42"));
    }

    private static RijksArtworkClient.Entry entry(int id, int width, int height, long maxArea) {
        return new RijksArtworkClient.Entry(id, "Painting", "Artist", "Rijksmuseum",
                "https://www.rijksmuseum.nl/collection/sample", "sample", LICENSE, width, height, maxArea);
    }

    private static byte[] metadata(String license) {
        return bytes("{\"subject_of\":[{\"digitally_carried_by\":[{\"access_point\":["
                + "{\"id\":\"https://iiif.micr.io/sample/full/max/0/default.jpg\"}],"
                + "\"referred_to_by\":[{\"content\":\"" + license + "\"}]}]}]}");
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] jpeg(int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", output));
        return output.toByteArray();
    }
}
