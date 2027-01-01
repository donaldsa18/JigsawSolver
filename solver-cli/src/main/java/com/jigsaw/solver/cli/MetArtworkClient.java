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
import java.util.List;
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
    // Version 1: all 422 highlighted painting search IDs retrieved on 2026-12-31.
    // Keep this snapshot fixed: even appending IDs would change Random.nextInt's bound.
    private static final List<Integer> ARTWORK_IDS = List.of(
            488660, 544502, 250939, 247009, 250945, 247008, 487065, 547951, 436839, 494509,
            488730, 435853, 488978, 435844, 497143, 459110, 844405, 733808, 482746, 436244,
            436579, 890800, 459052, 437329, 10464, 437053, 486014, 483246, 701989, 459107,
            486392, 437926, 892457, 72589, 436966, 435702, 437891, 436002, 459112, 669451,
            459161, 484686, 459119, 435888, 436944, 812918, 435826, 488486, 499032, 459088,
            437879, 16584, 655833, 485901, 493210, 435882, 459142, 848796, 438754, 459086,
            437881, 437131, 437394, 436947, 435600, 437835, 437490, 436918, 752049, 436504,
            437133, 436838, 490012, 901207, 459082, 435839, 500194, 11122, 904106, 459174,
            459016, 436575, 437658, 786826, 11311, 470600, 458994, 459093, 436121, 436896,
            439933, 10159, 11417, 490036, 436851, 437175, 437749, 438820, 456949, 484362,
            37801, 10393, 892409, 436095, 436964, 895946, 912363, 436101, 437654, 441769,
            435641, 11145, 488916, 489307, 438814, 437609, 482399, 436819, 435962, 61429,
            848826, 10522, 437153, 495248, 435984, 815112, 21126, 459080, 438112, 437854,
            12127, 10497, 438815, 488315, 37800, 11764, 483000, 435908, 10481, 437532,
            875741, 459046, 435868, 436105, 825669, 489994, 458967, 458977, 436106, 764091,
            459123, 910299, 651079, 437826, 282883, 437127, 500488, 459028, 459027, 489674,
            440393, 897034, 459144, 677910, 698529, 853449, 458971, 437397, 459131, 488732,
            635401, 436603, 499035, 459045, 909908, 676458, 437430, 436323, 459092, 817303,
            16947, 436840, 482605, 436532, 437097, 488319, 785431, 459139, 459087, 749639,
            436253, 707486, 769369, 485416, 437769, 11050, 10127, 10819, 626692, 816458,
            10065, 436545, 486996, 438417, 435728, 679844, 632918, 459136, 485302, 435876,
            438817, 10154, 435817, 489972, 913107, 459090, 492697, 634108, 488221, 459038,
            436573, 437283, 490064, 436528, 437900, 459007, 853450, 702950, 437971, 459037,
            484829, 725889, 486049, 438818, 435809, 458961, 459159, 895906, 459106, 435802,
            459083, 459084, 490004, 490184, 490117, 489321, 486395, 435896, 459182, 485308,
            486316, 438605, 438816, 482672, 10997, 436440, 436658, 437299, 488915, 744940,
            490127, 482413, 488694, 437160, 437326, 438822, 485934, 494826, 435621, 436037,
            436535, 436892, 437056, 437344, 437675, 437869, 438821, 471904, 489625, 495554,
            499568, 675873, 892461, 38039, 436622, 437423, 437455, 437487, 440723, 458978,
            459055, 482740, 488496, 38038, 437549, 459072, 37971, 458956, 435739, 10830,
            435851, 437447, 505722, 39901, 437372, 458998, 437790, 74448, 44696, 857205,
            459254, 39881, 78189, 459062, 37966, 21209, 39883, 42716, 37962, 436282,
            459061, 15026, 36029, 74813, 843659, 50360, 830024, 14521, 488043, 503625,
            39889, 45428, 39936, 436792, 437261, 40055, 827660, 910543, 38021, 483438,
            78197, 37942, 48948, 853194, 436516, 40447, 37813, 39888, 64893, 37799,
            459185, 75274, 39915, 656430, 37947, 195456, 74906, 459208, 50897, 499559,
            37788, 470304, 39887, 11380, 45636, 36131, 40081, 247017, 860960, 466070,
            854907, 37802, 78195, 459207, 50486, 900001, 851349, 44858, 459253, 459242,
            845852, 470309, 193632, 36457, 78193, 327830, 653727, 37789, 37886, 481891,
            760942, 39668, 38006, 477499, 37854, 38011, 682118, 714877, 72419, 78188,
            78190, 854908, 853646, 471061, 492777, 49156, 36451, 39664, 44918, 59669,
            65584, 665918, 910555, 39918, 816189, 788081, 459206, 466191, 466198, 470306,
            500396, 547900);
    private static final String OBJECT = "https://collectionapi.metmuseum.org/public/collection/v1/objects/";
    private static final int MAX_ATTEMPTS = 12;
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 64 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 100_000_000L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Transport transport;
    private final List<Integer> artworkIds;

    MetArtworkClient() {
        this(new HttpTransport());
    }

    MetArtworkClient(Transport transport) {
        this(transport, ARTWORK_IDS);
    }

    MetArtworkClient(Transport transport, List<Integer> artworkIds) {
        this.transport = transport;
        if (artworkIds.isEmpty() || artworkIds.stream().anyMatch(id -> id <= 0)) {
            throw new IllegalArgumentException("Met artwork IDs must be positive and nonempty.");
        }
        this.artworkIds = artworkIds.stream().distinct().sorted().toList();
    }

    Downloaded download(long seed, int rows, int columns) throws IOException {
        return download(seed, rows, columns, 1);
    }

    Downloaded download(long seed, int rows, int columns, int artworkScale) throws IOException {
        int total = artworkIds.size();
        Random random = new Random(seed);
        Set<Integer> tried = new HashSet<>();
        for (int attempt = 0; attempt < Math.min(total, MAX_ATTEMPTS); attempt++) {
            int offset;
            do {
                offset = random.nextInt(total);
            } while (!tried.add(offset));
            int id = artworkIds.get(offset);
            JsonNode object = json(URI.create(OBJECT + id));
            if (!object.path("isPublicDomain").isBoolean()
                    || (object.path("isPublicDomain").asBoolean() && !object.path("primaryImage").isTextual())) {
                throw new IOException("The Met returned invalid artwork metadata for object " + id
                        + " and seed " + seed + ".");
            }
            if (!object.path("isPublicDomain").asBoolean() || object.path("primaryImage").asText().isBlank()) {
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
            } catch (IOException exception) {
                throw new IOException("Met artwork " + id + " download failed for seed " + seed
                        + "; retry the same seed or use a saved -image. " + exception.getMessage(), exception);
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
