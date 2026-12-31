package com.jigsaw.solver.cli;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle.ArtworkSource;

/** Downloads a public-domain highlighted painting without transmitting puzzle data. */
final class MetArtworkClient {
    private static final String SEARCH = "https://collectionapi.metmuseum.org/public/collection/v1.1/search"
            + "?hasImages=true&isHighlight=true&medium=Paintings&q=painting&limit=1&offset=";
    private static final String OBJECT = "https://collectionapi.metmuseum.org/public/collection/v1/objects/";
    private static final int MAX_ATTEMPTS = 12;
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 64 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 100_000_000L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Transport transport;

    MetArtworkClient() {
        this(new HttpTransport());
    }

    MetArtworkClient(Transport transport) {
        this.transport = transport;
    }

    Downloaded download(long seed, int rows, int columns) throws IOException {
        return download(seed, rows, columns, 1);
    }

    Downloaded download(long seed, int rows, int columns, int artworkScale) throws IOException {
        JsonNode first = json(URI.create(SEARCH + "0"));
        JsonNode totalNode = first.path("total");
        if (!totalNode.canConvertToInt() || !totalNode.isIntegralNumber() || totalNode.asInt() <= 0) {
            throw new IOException("The Met returned no usable highlighted paintings.");
        }
        int total = Math.min(totalNode.asInt(), 10_000);
        Random random = new Random(seed);
        Set<Integer> tried = new HashSet<>();
        for (int attempt = 0; attempt < Math.min(total, MAX_ATTEMPTS); attempt++) {
            int offset;
            do {
                offset = random.nextInt(total);
            } while (!tried.add(offset));
            JsonNode result = offset == 0 ? first : json(URI.create(SEARCH + offset));
            JsonNode ids = result.path("objectIDs");
            if (!ids.isArray() || ids.size() != 1 || !ids.get(0).canConvertToInt()
                    || !ids.get(0).isIntegralNumber() || ids.get(0).asInt() <= 0) {
                throw new IOException("The Met returned an invalid painting search result at offset " + offset + ".");
            }
            int id = ids.get(0).asInt();
            JsonNode object = json(URI.create(OBJECT + id));
            if (!object.path("isPublicDomain").isBoolean() || !object.path("isPublicDomain").asBoolean()
                    || !object.path("primaryImage").isTextual() || object.path("primaryImage").asText().isBlank()) {
                continue;
            }
            URI imageUrl;
            try {
                imageUrl = URI.create(object.path("primaryImage").asText());
            } catch (IllegalArgumentException exception) {
                throw new IOException("The Met returned an invalid image URL for object " + id + ".", exception);
            }
            requireAllowedHost(imageUrl, Set.of("images.metmuseum.org", "images2.metmuseum.org"));
            byte[] image;
            try {
                image = transport.get(imageUrl, MAX_IMAGE_BYTES);
            } catch (ImageUnavailableException exception) {
                System.out.println("Met artwork " + id + " is unavailable: " + exception.getMessage());
                continue;
            }
            ImageAssessment assessment = assessImage(image, rows, columns, artworkScale);
            if (assessment != ImageAssessment.SUITABLE) {
                System.out.println("Met artwork " + id + " "
                        + (assessment == ImageAssessment.POSSIBLE_FRAME
                                ? "may have a frame or border"
                                : "is not a suitable high-resolution JPEG")
                        + "; trying another.");
                continue;
            }
            Path file = Files.createTempFile("jigsaw-met-artwork-", ".jpg");
            try {
                Files.write(file, image);
                ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", id,
                        object.path("title").asText(""), object.path("artistDisplayName").asText(""),
                        object.path("creditLine").asText(""), object.path("objectURL").asText(""),
                        imageUrl.toString());
                return new Downloaded(file, source);
            } catch (IOException | RuntimeException | Error exception) {
                Files.deleteIfExists(file);
                throw exception;
            }
        }
        throw new IOException("No suitable public-domain Met painting was found after " + tried.size()
                + " attempts. Try another seed, fewer pieces, -image, or -white.");
    }

    private JsonNode json(URI uri) throws IOException {
        JsonNode result = JSON.readTree(transport.get(uri, MAX_JSON_BYTES));
        if (result == null || !result.isObject()) {
            throw new IOException("The Met returned invalid JSON for " + uri + ".");
        }
        return result;
    }

    private static ImageAssessment assessImage(byte[] bytes, int rows, int columns, int artworkScale)
            throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                return ImageAssessment.UNSUITABLE;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return ImageAssessment.UNSUITABLE;
            }
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase("jpeg")) {
                    return ImageAssessment.UNSUITABLE;
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    return ImageAssessment.UNSUITABLE;
                }
                long targetWidth = (long) columns * 64 * artworkScale;
                long targetHeight = (long) rows * 64 * artworkScale;
                double aspect = (double) targetWidth / targetHeight;
                int cropWidth = width;
                int cropHeight = height;
                if ((double) width / height > aspect) {
                    cropWidth = (int) Math.floor(height * aspect);
                } else {
                    cropHeight = (int) Math.floor(width / aspect);
                }
                if (cropWidth < targetWidth || cropHeight < targetHeight) {
                    return ImageAssessment.UNSUITABLE;
                }
                ImageReadParam parameters = reader.getDefaultReadParam();
                int subsampling = Math.max(1, (Math.max(width, height) + 479) / 480);
                parameters.setSourceSubsampling(subsampling, subsampling, 0, 0);
                return MetArtworkFrameDetector.hasLikelyFrame(reader.read(0, parameters))
                        ? ImageAssessment.POSSIBLE_FRAME
                        : ImageAssessment.SUITABLE;
            } finally {
                reader.dispose();
            }
        }
    }

    private enum ImageAssessment {
        SUITABLE, UNSUITABLE, POSSIBLE_FRAME
    }

    private static void requireAllowedHost(URI uri, Set<String> hosts) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getPort() != -1 || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new IOException("The Met returned an unsupported URL: " + uri);
        }
    }

    record Downloaded(Path image, ArtworkSource source) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.deleteIfExists(image);
        }
    }

    @FunctionalInterface
    interface Transport {
        byte[] get(URI uri, int maximumBytes) throws IOException;
    }

    static final class ImageUnavailableException extends IOException {
        ImageUnavailableException(String message) {
            super(message);
        }
    }

    private static final class HttpTransport implements Transport {
        @Override
        public byte[] get(URI uri, int maximumBytes) throws IOException {
            boolean image = !uri.getHost().equals("collectionapi.metmuseum.org");
            Set<String> allowed = !image
                    ? Set.of("collectionapi.metmuseum.org")
                    : Set.of("images.metmuseum.org", "images2.metmuseum.org");
            for (int redirects = 0; redirects <= 3; redirects++) {
                requireAllowedHost(uri, allowed);
                HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(60_000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "JigsawSolver/0.1");
                try {
                    int status = connection.getResponseCode();
                    if (status >= 300 && status < 400) {
                        String location = connection.getHeaderField("Location");
                        if (location == null) {
                            throw new IOException("Met redirect has no location.");
                        }
                        try {
                            uri = uri.resolve(location);
                        } catch (IllegalArgumentException exception) {
                            throw new IOException("The Met returned an invalid redirect URL.", exception);
                        }
                        continue;
                    }
                    if (status != 200) {
                        if (image && (status == 403 || status == 404 || status == 410)) {
                            throw new ImageUnavailableException("HTTP " + status);
                        }
                        throw new IOException("Met request failed with HTTP " + status + ": " + uri);
                    }
                    long length = connection.getContentLengthLong();
                    if (length > maximumBytes) {
                        if (image) {
                            throw new ImageUnavailableException("image exceeds the download size limit");
                        }
                        throw new IOException("Met response exceeds the download size limit: " + uri);
                    }
                    try (InputStream body = connection.getInputStream()) {
                        byte[] bytes = body.readNBytes(maximumBytes + 1);
                        if (bytes.length > maximumBytes) {
                            if (image) {
                                throw new ImageUnavailableException("image exceeds the download size limit");
                            }
                            throw new IOException("Met response exceeds the download size limit: " + uri);
                        }
                        return bytes;
                    }
                } finally {
                    connection.disconnect();
                }
            }
            throw new IOException("Too many Met redirects: " + uri);
        }
    }
}
