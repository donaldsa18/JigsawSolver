package com.jigsaw.solver.cli;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetArtworkClientTest {
    @Test
    void replaysArtworkFromStaticIdsWithoutConsultingLiveSearch() throws Exception {
        byte[] image = jpeg(256, 256);
        ArtworkHttpClient.Transport transport = (uri, maximum) -> {
            assertFalse(uri.getPath().endsWith("/search"), "Live search order/count must not affect a seed");
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            return image;
        };
        for (long seed : new long[]{42, -42, Long.MIN_VALUE, Long.MAX_VALUE}) {
            try (var first = new MetArtworkClient(transport).download(seed, 2, 2);
                    var replay = new MetArtworkClient(transport).download(seed, 2, 2)) {
                assertEquals(first.source(), replay.source());
                assertArrayEquals(Files.readAllBytes(first.image()), Files.readAllBytes(replay.image()));
            }
        }
        try (var first = new MetArtworkClient(transport).download(42, 2, 2);
                var different = new MetArtworkClient(transport).download(43, 2, 2)) {
            assertNotEquals(first.source().objectId(), different.source().objectId());
        }
    }

    @Test
    void selectsOnlyPublicDomainArtworkAndKeepsItsMetadata() throws Exception {
        byte[] image = jpeg(256, 256);
        List<URI> requests = new ArrayList<>();
        var client = new MetArtworkClient((uri, maximum) -> {
            requests.add(uri);
            if (uri.getPath().contains("/objects/")) {
                int id = Integer.parseInt(uri.getPath().substring(uri.getPath().lastIndexOf('/') + 1));
                return bytes("{\"isPublicDomain\":" + (id != 3)
                        + ",\"primaryImage\":\"https://images.metmuseum.org/test.jpg\","
                        + "\"title\":\"Painting\",\"artistDisplayName\":\"Artist\","
                        + "\"creditLine\":\"Gift\",\"objectURL\":\"https://www.metmuseum.org/art/1\"}");
            }
            return image;
        }, List.of(1, 2, 3));
        Path temporary;
        try (var result = client.download(42, 2, 2)) {
            temporary = result.image();
            assertArrayEquals(image, Files.readAllBytes(temporary));
            assertEquals(1, result.source().objectId());
            assertEquals("Painting", result.source().title());
            assertEquals("Artist", result.source().artist());
        }
        assertFalse(Files.exists(temporary));
        assertTrue(requests.stream().anyMatch(uri -> uri.getPath().endsWith("/objects/3")));
        assertEquals(1, requests.stream().filter(uri -> uri.getHost().equals("images.metmuseum.org")).count());
    }

    @Test
    void rejectsUntrustedImageUrlsAndExhaustedSearch() {
        var untrusted = new MetArtworkClient(
                (uri, maximum) -> bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://example.com/image.jpg\"}"),
                List.of(1));
        assertThrows(IOException.class, () -> untrusted.download(1, 2, 2));
        var unavailable = new MetArtworkClient(
                (uri, maximum) -> bytes(
                        "{\"isPublicDomain\":false,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}"),
                List.of(1));
        assertThrows(IOException.class, () -> unavailable.download(1, 2, 2));
    }

    @Test
    void rejectsAnImageTooSmallForTheRequestedPuzzle() throws Exception {
        byte[] image = jpeg(100, 100);
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            return image;
        }, List.of(1));
        IOException error = assertThrows(IOException.class, () -> client.download(1, 2, 2));
        assertTrue(error.getMessage().contains("No suitable"));
    }

    @Test
    void searchesForArtworkLargeEnoughForSceneResolution() throws Exception {
        byte[] small = jpeg(200, 200);
        byte[] large = jpeg(256, 256);
        AtomicInteger downloads = new AtomicInteger();
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            return downloads.getAndIncrement() == 0 ? small : large;
        }, List.of(1, 2, 3));
        try (var result = client.download(42, 2, 2, 2)) {
            assertArrayEquals(large, Files.readAllBytes(result.image()));
            assertEquals(2, downloads.get());
        }
    }

    @Test
    void cliRequestsArtworkForTheChosenSceneResolution(@TempDir Path directory) {
        var calls = new AtomicInteger();
        JigsawSolverCli.ArtworkDownloader downloader = (provider, seed, rows, columns, scale) -> {
            calls.incrementAndGet();
            assertEquals(2, rows);
            assertEquals(2, columns);
            assertEquals(6, scale);
            throw new IOException("stop after verifying artwork requirements");
        };
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "scene", directory.resolve("scene").toString(), "-pieces", "4", "-megapixels", "48",
                "-seed", "42"
        }, downloader));
        assertEquals(1, calls.get());
    }

    @Test
    void failsInsteadOfChangingArtworkWhenAnImageIsUnavailable() throws Exception {
        byte[] image = jpeg(256, 256);
        AtomicInteger downloads = new AtomicInteger();
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            if (downloads.getAndIncrement() == 0) {
                throw new ArtworkHttpClient.ImageUnavailableException("HTTP 404");
            }
            return image;
        }, List.of(1, 2, 3));
        IOException error = assertThrows(IOException.class, () -> {
            try (var result = client.download(42, 2, 2)) {
                assertTrue(Files.exists(result.image()));
            }
        });
        assertTrue(error.getMessage().contains("42"));
        assertEquals(1, downloads.get());
    }

    @Test
    void rejectsInvalidMetadataWithoutSwitchingArtwork() {
        for (String metadata : List.of("{\"message\":\"temporarily unavailable\"}",
                "{\"isPublicDomain\":true,\"primaryImage\":123}")) {
            AtomicInteger requests = new AtomicInteger();
            var client = new MetArtworkClient((uri, maximum) -> {
                requests.incrementAndGet();
                return bytes(metadata);
            }, List.of(1, 2, 3));
            IOException error = assertThrows(IOException.class, () -> client.download(42, 2, 2));
            assertTrue(error.getMessage().contains("metadata"));
            assertTrue(error.getMessage().contains("42"));
            assertEquals(1, requests.get());
        }
    }

    @Test
    void cropsArtworkWithAVisibleRectangularBorder() throws Exception {
        byte[] framed = framedJpeg();
        AtomicInteger downloads = new AtomicInteger();
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            downloads.incrementAndGet();
            return framed;
        }, List.of(1));
        Path croppedFile;
        Path originalFile;
        try (var result = client.download(42, 2, 2)) {
            croppedFile = result.image();
            originalFile = result.originalImage();
            assertArrayEquals(framed, Files.readAllBytes(result.originalImage()));
            BufferedImage cropped = ImageIO.read(result.image().toFile());
            assertTrue(cropped.getWidth() < 240 && cropped.getWidth() > 200);
            assertTrue(cropped.getHeight() < 240 && cropped.getHeight() > 200);
            assertEquals(1, downloads.get());
        }
        assertFalse(Files.exists(croppedFile));
        assertFalse(Files.exists(originalFile));
    }

    @Test
    void failsClearlyWhenCroppingLeavesInsufficientResolution() throws Exception {
        byte[] framed = framedJpeg();
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            return framed;
        }, List.of(1));
        IOException error = assertThrows(IOException.class, () -> client.download(42, 4, 4));
        assertTrue(error.getMessage().contains("No suitable"));
    }

    @Test
    void doesNotRejectASingleStrongEdgeInsideArtwork() {
        BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 256, 20);
        } finally {
            graphics.dispose();
        }
        assertFalse(MetArtworkFrameDetector.hasLikelyFrame(image));
    }

    @Test
    void detectsANarrowHighContrastBorder() {
        BufferedImage image = new BufferedImage(240, 240, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(2, 2, 236, 236);
        } finally {
            graphics.dispose();
        }
        assertTrue(MetArtworkFrameDetector.hasLikelyFrame(image));
    }

    @Test
    void doesNotCropToAStrongLineFurtherInsideThePicture() {
        BufferedImage image = new BufferedImage(240, 240, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.GRAY);
            graphics.fillRect(6, 6, 228, 228);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(6, 205, 228, 5);
        } finally {
            graphics.dispose();
        }
        var bounds = MetArtworkFrameDetector.cropBounds(image);
        assertTrue(bounds != null && bounds.y + bounds.height >= 220, String.valueOf(bounds));
    }

    @Test
    void cliPreservesOriginalAndCroppedArtwork(@TempDir Path directory) throws Exception {
        byte[] framed = framedJpeg();
        var client = new MetArtworkClient((uri, maximum) -> {
            if (uri.getPath().contains("/objects/")) {
                return bytes("{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/a.jpg\"}");
            }
            return framed;
        }, List.of(1));
        Path puzzle = directory.resolve("puzzle");
        assertEquals(0, JigsawSolverCli.run(
                new String[]{"generate", "puzzle", puzzle.toString(), "-pieces", "4", "-seed", "42"},
                (provider, seed, rows, columns, scale) -> client.download(seed, rows, columns, scale)));
        Path generated = puzzle.resolve("generated");
        var annotations = new ObjectMapper().readTree(generated.resolve("annotations.json").toFile());
        Path run = generated.resolve(annotations.path("artifactDirectory").asText());
        assertArrayEquals(framed, Files.readAllBytes(run.resolve("source-artwork.jpg")));
        BufferedImage cropped = ImageIO.read(run.resolve("cropped-artwork.png").toFile());
        assertTrue(cropped.getWidth() < 240 && cropped.getHeight() < 240);
        BufferedImage reference = ImageIO.read(run.resolve("reference.png").toFile());
        assertTrue(new Color(reference.getRGB(0, 0)).getBlue() > 150);
    }

    @Test
    void downloadedScenePreservesOriginalArtworkAndReferenceSheet(@TempDir Path directory) throws Exception {
        byte[] originalBytes = framedJpeg();
        Path original = directory.resolve("original.jpg");
        Path prepared = directory.resolve("prepared.png");
        Files.write(original, originalBytes);
        assertTrue(ImageIO.write(new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB), "png", prepared.toFile()));
        ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", 1, "", "", "", "", "");
        var options = JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-pieces", "4", "-seed", "42", "-megapixels", "0.1", "-reference-sheet"}, 4, 50, true);
        Path scene = directory.resolve("scene");
        JigsawSolverCli.generateDataset(scene, options,
                (provider, seed, rows, columns, scale) -> new DownloadedArtwork(prepared, source, original),
                System.out);
        var json = new ObjectMapper();
        var annotations = json.readTree(scene.resolve("annotations.json").toFile());
        Path run = scene.resolve(annotations.path("artifactDirectory").asText());
        assertArrayEquals(originalBytes, Files.readAllBytes(run.resolve("source-artwork.jpg")));
        assertTrue(Files.isRegularFile(run.resolve("cropped-artwork.png")));
        assertEquals(0, json.readTree(run.resolve("scene-ground-truth.json").toFile()).path("boxHeight").asInt());
    }

    @Test
    void rejectsNonPngPreparedArtworkWithoutPublishing(@TempDir Path directory) throws Exception {
        Path original = directory.resolve("original.jpg");
        Path prepared = directory.resolve("prepared.jpg");
        Files.write(original, jpeg(256, 256));
        Files.write(prepared, jpeg(256, 256));
        ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", 1, "", "", "", "", "");
        Path puzzle = directory.resolve("puzzle");
        var error = assertThrows(IOException.class, () -> JigsawSolverCli.run(
                new String[]{"generate", "puzzle", puzzle.toString(), "-pieces", "4"},
                (provider, seed, rows, columns, scale) -> new DownloadedArtwork(prepared, source, original)));
        assertTrue(error.getMessage().contains("PNG"));
        assertFalse(Files.exists(puzzle.resolve("generated").resolve("annotations.json")));
        assertFalse(Files.exists(original));
        assertFalse(Files.exists(prepared));
    }

    @Test
    void cliPublishesDownloadedImageAndProvenanceAndCleansUp(@TempDir Path directory) throws Exception {
        byte[] image = jpeg(256, 256);
        Path temporary = directory.resolve("download.jpg");
        Files.write(temporary, image);
        ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", 123, "Painting", "Artist",
                "Gift", "https://www.metmuseum.org/art/123", "https://images.metmuseum.org/art.jpg");
        AtomicInteger downloads = new AtomicInteger();
        JigsawSolverCli.ArtworkDownloader downloader = (provider, seed, rows, columns, scale) -> {
            downloads.incrementAndGet();
            assertEquals(42, seed);
            assertEquals(2, rows);
            assertEquals(2, columns);
            assertEquals(1, scale);
            return new DownloadedArtwork(temporary, source);
        };
        Path puzzle = directory.resolve("puzzle");
        assertEquals(0, JigsawSolverCli.run(
                new String[]{"generate", "puzzle", puzzle.toString(), "-pieces", "4", "-seed", "42"}, downloader));
        var json = new ObjectMapper();
        Path generated = puzzle.resolve("generated");
        var annotations = json.readTree(generated.resolve("annotations.json").toFile());
        Path run = generated.resolve(annotations.path("artifactDirectory").asText());
        assertTrue(annotations.path("artworkAvailable").asBoolean());
        assertArrayEquals(image, Files.readAllBytes(run.resolve("source-artwork.jpg")));
        assertEquals(123, json.readTree(run.resolve("artwork-source.json").toFile()).path("objectId").asInt());
        assertFalse(Files.exists(temporary));
        assertEquals(1, downloads.get());
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("white").toString(), "-white", "-pieces", "4"
        }, downloader));
        Path local = directory.resolve("local.jpg");
        Files.write(local, image);
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("local").toString(), "-image", local.toString(), "-pieces", "4"
        }, downloader));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-pieces", "0"
        }, downloader));
        assertEquals(1, downloads.get());
    }

    @Test
    void cleansDownloadedFileWhenPuzzlePublicationFails(@TempDir Path directory) throws Exception {
        Path temporary = directory.resolve("download.jpg");
        Files.write(temporary, jpeg(256, 256));
        ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", 123, "Painting", "Artist",
                "Gift", "https://www.metmuseum.org/art/123", "https://images.metmuseum.org/art.jpg");
        Path existing = directory.resolve("existing");
        ProjectLayout project = ProjectLayout.openOrCreate(existing, "puzzle");
        Files.createDirectory(project.generated());
        assertThrows(IOException.class, () -> JigsawSolverCli.run(
                new String[]{"generate", "puzzle", existing.toString(), "-pieces", "4"},
                (provider, seed, rows, columns, scale) -> new DownloadedArtwork(temporary, source)));
        assertFalse(Files.exists(temporary));
        assertFalse(Files.exists(project.generated().resolve("annotations.json")));
    }

    private static byte[] jpeg(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpg", output)) {
            throw new IOException("JPEG encoder is unavailable.");
        }
        return output.toByteArray();
    }

    static byte[] framedJpeg() throws IOException {
        BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(55, 25, 10));
            graphics.fillRect(0, 0, 256, 256);
            graphics.setColor(new Color(170, 190, 210));
            graphics.fillRect(12, 12, 232, 232);
            graphics.setColor(new Color(25, 80, 120));
            graphics.fillOval(50, 50, 155, 155);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpg", output)) {
            throw new IOException("JPEG encoder is unavailable.");
        }
        return output.toByteArray();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
