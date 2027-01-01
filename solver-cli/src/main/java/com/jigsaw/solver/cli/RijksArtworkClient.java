package com.jigsaw.solver.cli;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkCrop;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkProvenance;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

final class RijksArtworkClient {
    static final String CATALOG_VERSION = "rijksmuseum-v1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> LICENSES = Set.of(
            "https://creativecommons.org/publicdomain/mark/1.0/",
            "https://creativecommons.org/publicdomain/zero/1.0/");
    private final ArtworkHttpClient.Transport transport;
    private final List<Entry> entries;
    private final Path cache;

    RijksArtworkClient() throws IOException {
        this(new ArtworkHttpClient(Set.of("data.rijksmuseum.nl"), Set.of("iiif.micr.io"))::get,
                readCatalog(), Path.of(System.getProperty("user.home"), ".jigsaw-solver", "artwork-cache",
                        CATALOG_VERSION));
    }

    RijksArtworkClient(ArtworkHttpClient.Transport transport, List<Entry> entries, Path cache) {
        if (entries.isEmpty() || entries.stream().anyMatch(entry -> entry.objectId() <= 0
                || entry.width() <= 0 || entry.height() <= 0 || entry.maxArea() <= 0
                || !entry.imageId().matches("[A-Za-z0-9_-]+"))
                || entries.stream().map(Entry::objectId).distinct().count() != entries.size()) {
            throw new IllegalArgumentException("Invalid Rijksmuseum artwork catalog.");
        }
        this.transport = transport;
        this.entries = entries.stream().sorted(Comparator.comparingInt(Entry::objectId)).toList();
        this.cache = cache.toAbsolutePath().normalize();
    }

    record Entry(int objectId, String title, String artist, String creditLine, String objectUrl,
            String imageId, String license, int width, int height, long maxArea) {
    }

    static List<Entry> readCatalog() throws IOException {
        try (var input = RijksArtworkClient.class.getResourceAsStream("/artwork/rijksmuseum-v1.json")) {
            if (input == null) {
                throw new IOException("Rijksmuseum artwork catalog is missing.");
            }
            JsonNode catalog = JSON.readTree(input);
            if (catalog == null || catalog.path("formatVersion").asInt() != 1
                    || !CATALOG_VERSION.equals(catalog.path("version").asText())
                    || !catalog.path("entries").isArray()) {
                throw new IOException("Invalid Rijksmuseum artwork catalog.");
            }
            return JSON.readerForListOf(Entry.class).readValue(catalog.get("entries"));
        }
    }

    DownloadedArtwork download(long seed, int rows, int columns, int scale) throws IOException {
        Plan plan = select(seed, rows, columns, scale);
        String key = sha256(JSON.writeValueAsBytes(plan));
        Path directory = cache.resolve(key);
        try {
            if (!Files.exists(directory)) {
                publishCache(directory, plan);
            }
            ArtworkSource source = readCache(directory, plan);
            Path temporary = Files.createTempFile("jigsaw-rijks-artwork-", ".jpg");
            try {
                Files.copy(directory.resolve("image.jpg"), temporary, StandardCopyOption.REPLACE_EXISTING);
                return new DownloadedArtwork(temporary, source);
            } catch (IOException | RuntimeException | Error exception) {
                Files.deleteIfExists(temporary);
                throw exception;
            }
        } catch (IOException exception) {
            throw new IOException("Rijksmuseum artwork " + plan.entry().objectId() + " failed for seed " + seed
                    + "; no other artwork or provider was substituted. " + exception.getMessage(), exception);
        }
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "One seeded index deliberately selects an eligible artwork reproducibly.")
    Plan select(long seed, int rows, int columns, int scale) throws IOException {
        if (rows <= 0 || columns <= 0 || scale <= 0) {
            throw new IllegalArgumentException("Artwork dimensions and scale must be positive.");
        }
        if ((long) columns * scale > 100_000_000L / 64 || (long) rows * scale > 100_000_000L / 64) {
            throw new IOException("Required artwork dimensions exceed the 100-million-pixel limit.");
        }
        long width = (long) columns * 64 * scale;
        long height = (long) rows * 64 * scale;
        if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE || width > 100_000_000L / height) {
            throw new IOException("Required artwork dimensions exceed the 100-million-pixel limit: "
                    + width + "x" + height);
        }
        List<Entry> licensed = entries.stream().filter(entry -> LICENSES.contains(entry.license())).toList();
        List<Entry> nativeEligible = licensed.stream()
                .filter(entry -> entry.width() >= width && entry.height() >= height).toList();
        List<Entry> eligible = nativeEligible.stream().filter(entry -> entry.maxArea() >= width * height).toList();
        if (eligible.isEmpty()) {
            throw new IOException("No Rijksmuseum catalog painting supports " + width + "x" + height
                    + " after cropping: " + (entries.size() - licensed.size()) + " image-rights rejections, "
                    + (licensed.size() - nativeEligible.size()) + " insufficient native-resolution crops, "
                    + (nativeEligible.size() - eligible.size()) + " server output-area rejections. "
                    + "Use -image, -white, -artwork-source met, or a lower requested scene resolution.");
        }
        Entry entry = eligible.get(new Random(seed).nextInt(eligible.size()));
        int units = Math.min(entry.width() / columns, entry.height() / rows);
        int cropWidth = units * columns;
        int cropHeight = units * rows;
        var crop = new ArtworkCrop((entry.width() - cropWidth) / 2, (entry.height() - cropHeight) / 2,
                cropWidth, cropHeight);
        return new Plan(entry, crop, (int) width, (int) height);
    }

    record Plan(Entry entry, ArtworkCrop crop, int width, int height) {
        URI imageUrl() {
            return URI.create("https://iiif.micr.io/" + entry.imageId() + "/" + crop.x() + "," + crop.y() + ","
                    + crop.width() + "," + crop.height() + "/" + width + "," + height + "/0/default.jpg");
        }
    }

    private void publishCache(Path directory, Plan plan) throws IOException {
        Entry entry = plan.entry();
        JsonNode object = json(URI.create("https://data.rijksmuseum.nl/" + entry.objectId() + "?_profile=la-framed"));
        verifyImageRights(object, entry);
        JsonNode info = json(URI.create("https://iiif.micr.io/" + entry.imageId() + "/info.json"));
        long area = (long) plan.width() * plan.height();
        if (info.path("width").asInt() != entry.width() || info.path("height").asInt() != entry.height()
                || (info.has("maxArea") && info.path("maxArea").asLong() < area)
                || (info.has("maxWidth") && info.path("maxWidth").asInt() < plan.width())
                || (info.has("maxHeight") && info.path("maxHeight").asInt() < plan.height())) {
            throw new IOException("Native dimensions changed or the live IIIF server cannot deliver "
                    + plan.width() + "x" + plan.height() + ". Catalog dimensions: "
                    + entry.width() + "x" + entry.height() + "; live dimensions: "
                    + info.path("width").asInt() + "x" + info.path("height").asInt()
                    + ", maxArea=" + info.path("maxArea").asText("unspecified") + ".");
        }
        byte[] image = transport.get(plan.imageUrl(), ArtworkHttpClient.MAX_IMAGE_BYTES);
        validateImage(image, plan.width(), plan.height());
        ArtworkSource source = source(plan, sha256(image));
        Files.createDirectories(cache);
        Path temporary = Files.createTempDirectory(cache, ".download-");
        try {
            Files.write(temporary.resolve("image.jpg"), image);
            JSON.writeValue(temporary.resolve("source.json").toFile(), source);
            Files.move(temporary, directory, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary.resolve("image.jpg"));
            Files.deleteIfExists(temporary.resolve("source.json"));
            Files.deleteIfExists(temporary);
        }
    }

    private static ArtworkSource source(Plan plan, String sha256) {
        Entry entry = plan.entry();
        return new ArtworkSource("Rijksmuseum", entry.objectId(), entry.title(), entry.artist(), entry.creditLine(),
                entry.objectUrl(), plan.imageUrl().toString(),
                new ArtworkProvenance(CATALOG_VERSION, entry.imageId(), entry.license(), entry.width(),
                        entry.height(), plan.crop(), plan.width(), plan.height(), sha256));
    }

    private static void verifyImageRights(JsonNode object, Entry entry) throws IOException {
        String expected = "https://iiif.micr.io/" + entry.imageId() + "/full/max/0/default.jpg";
        for (JsonNode subject : object.path("subject_of")) {
            for (JsonNode digital : subject.path("digitally_carried_by")) {
                boolean sameImage = false;
                for (JsonNode access : digital.path("access_point")) {
                    if (expected.equals(access.path("id").asText())) {
                        sameImage = true;
                    }
                }
                if (sameImage) {
                    for (JsonNode right : digital.path("referred_to_by")) {
                        if (entry.license().equals(right.path("content").asText())
                                && LICENSES.contains(entry.license())) {
                            return;
                        }
                    }
                }
            }
        }
        throw new IOException("No matching public-domain/CC0 image rights for catalog image " + entry.imageId()
                + ". Metadata rights are not image rights.");
    }

    private ArtworkSource readCache(Path directory, Plan plan) throws IOException {
        Path image = directory.resolve("image.jpg");
        Path metadata = directory.resolve("source.json");
        if (!Files.isRegularFile(image) || !Files.isRegularFile(metadata)
                || Files.size(image) > ArtworkHttpClient.MAX_IMAGE_BYTES
                || Files.size(metadata) > ArtworkHttpClient.MAX_JSON_BYTES) {
            throw new IOException("Incomplete or oversized artwork cache: " + directory);
        }
        byte[] bytes = Files.readAllBytes(image);
        ArtworkSource saved = JSON.readValue(metadata.toFile(), ArtworkSource.class);
        if (!source(plan, sha256(bytes)).equals(saved)) {
            throw new IOException("Artwork cache checksum or provenance mismatch: " + directory
                    + ". Restore this cache entry or use the saved run's source-artwork.jpg with -image.");
        }
        validateImage(bytes, plan.width(), plan.height());
        return saved;
    }

    private JsonNode json(URI uri) throws IOException {
        JsonNode result = JSON.readTree(transport.get(uri, ArtworkHttpClient.MAX_JSON_BYTES));
        if (result == null || !result.isObject()) {
            throw new IOException("Invalid Rijksmuseum metadata: " + uri);
        }
        return result;
    }

    private static void validateImage(byte[] bytes, int width, int height) throws IOException {
        if (bytes.length > ArtworkHttpClient.MAX_IMAGE_BYTES) {
            throw new IOException("Artwork image exceeds the 64-MiB download limit.");
        }
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                throw new IOException("Cannot read downloaded artwork.");
            }
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("Downloaded artwork is not a readable JPEG.");
            }
            var reader = readers.next();
            try {
                List<String> warnings = new ArrayList<>();
                reader.addIIOReadWarningListener((source, warning) -> warnings.add(warning));
                reader.setInput(input, true, true);
                if (!"JPEG".equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0) != width || reader.getHeight(0) != height) {
                    throw new IOException("Downloaded artwork must be a " + width + "x" + height
                            + " JPEG; received " + reader.getWidth(0) + "x" + reader.getHeight(0) + " "
                            + reader.getFormatName() + "; no upscaling is permitted.");
                }
                reader.read(0).flush();
                if (!warnings.isEmpty()) {
                    throw new IOException("Downloaded artwork JPEG is incomplete or invalid: "
                            + String.join("; ", warnings));
                }
            } finally {
                reader.dispose();
            }
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
