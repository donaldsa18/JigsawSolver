package com.jigsaw.solver.cli;

import java.awt.Rectangle;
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
            if (!assessment.suitable()) {
                System.out.println("Met artwork " + id + " is not a suitable high-resolution JPEG; trying another.");
                continue;
            }
            Path file = Files.createTempFile("jigsaw-met-artwork-", ".jpg");
            Path croppedFile = null;
            try {
                Files.write(file, image);
                if (assessment.crop() != null) {
                    croppedFile = Files.createTempFile("jigsaw-met-cropped-", ".png");
                    writeCrop(image, assessment.crop(), croppedFile);
                    System.out.println("Removed a likely frame or border from Met artwork " + id + ".");
                }
                ArtworkSource source = new ArtworkSource("The Metropolitan Museum of Art", id,
                        object.path("title").asText(""), object.path("artistDisplayName").asText(""),
                        object.path("creditLine").asText(""), object.path("objectURL").asText(""),
                        imageUrl.toString());
                return new Downloaded(croppedFile == null ? file : croppedFile, source, file);
            } catch (IOException | RuntimeException | Error exception) {
                Files.deleteIfExists(file);
                if (croppedFile != null) {
                    Files.deleteIfExists(croppedFile);
                }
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
                return new ImageAssessment(false, null);
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return new ImageAssessment(false, null);
            }
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase("jpeg")) {
                    return new ImageAssessment(false, null);
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    return new ImageAssessment(false, null);
                }
                long targetWidth = (long) columns * 64 * artworkScale;
                long targetHeight = (long) rows * 64 * artworkScale;
                ImageReadParam parameters = reader.getDefaultReadParam();
                int subsampling = Math.max(1, (Math.max(width, height) + 479) / 480);
                parameters.setSourceSubsampling(subsampling, subsampling, 0, 0);
                var preview = reader.read(0, parameters);
                Rectangle previewCrop = MetArtworkFrameDetector.cropBounds(preview);
                Rectangle crop = null;
                if (previewCrop != null) {
                    int x = (int) Math.ceil((double) previewCrop.x * width / preview.getWidth());
                    int y = (int) Math.ceil((double) previewCrop.y * height / preview.getHeight());
                    int right = (int) Math.ceil((double) (preview.getWidth() - previewCrop.x - previewCrop.width)
                            * width / preview.getWidth());
                    int bottom = (int) Math.ceil((double) (preview.getHeight() - previewCrop.y - previewCrop.height)
                            * height / preview.getHeight());
                    crop = new Rectangle(x, y, width - x - right, height - y - bottom);
                }
                double aspect = (double) targetWidth / targetHeight;
                int cropWidth = crop == null ? width : crop.width;
                int cropHeight = crop == null ? height : crop.height;
                if ((double) cropWidth / cropHeight > aspect) {
                    cropWidth = (int) Math.floor(cropHeight * aspect);
                } else {
                    cropHeight = (int) Math.floor(cropWidth / aspect);
                }
                if (cropWidth < targetWidth || cropHeight < targetHeight) {
                    return new ImageAssessment(false, null);
                }
                return new ImageAssessment(true, crop);
            } finally {
                reader.dispose();
            }
        }
    }

    private static void writeCrop(byte[] bytes, Rectangle crop, Path output) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            ImageReader reader = ImageIO.getImageReaders(input).next();
            try {
                reader.setInput(input, true, true);
                ImageReadParam parameters = reader.getDefaultReadParam();
                parameters.setSourceRegion(crop);
                if (!ImageIO.write(reader.read(0, parameters), "png", output.toFile())) {
                    throw new IOException("PNG encoder is unavailable for cropped artwork.");
                }
            } finally {
                reader.dispose();
            }
        }
    }

    private record ImageAssessment(boolean suitable, Rectangle crop) {
    }

    private static void requireAllowedHost(URI uri, Set<String> hosts) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getPort() != -1 || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new IOException("The Met returned an unsupported URL: " + uri);
        }
    }

    record Downloaded(Path image, ArtworkSource source, Path originalImage) implements AutoCloseable {
        Downloaded(Path image, ArtworkSource source) {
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
