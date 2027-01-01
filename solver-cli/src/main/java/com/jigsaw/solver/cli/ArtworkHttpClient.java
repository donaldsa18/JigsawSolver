package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

final class ArtworkHttpClient {
    static final int MAX_JSON_BYTES = 1024 * 1024;
    static final int MAX_IMAGE_BYTES = 64 * 1024 * 1024;
    private final Set<String> metadataHosts;
    private final Set<String> imageHosts;

    ArtworkHttpClient(Set<String> metadataHosts, Set<String> imageHosts) {
        this.metadataHosts = Set.copyOf(metadataHosts);
        this.imageHosts = Set.copyOf(imageHosts);
    }

    @FunctionalInterface
    interface Transport {
        byte[] get(URI uri, int maximumBytes) throws IOException;
    }

    static class ImageUnavailableException extends IOException {
        ImageUnavailableException(String message) {
            super(message);
        }
    }

    static void validateUrl(URI uri, Set<String> hosts) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getPort() != -1 || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new IOException("Unsupported artwork URL: " + uri);
        }
    }

    public byte[] get(URI uri, int maximumBytes) throws IOException {
        boolean image = uri.getHost() == null || !metadataHosts.contains(uri.getHost().toLowerCase(Locale.ROOT));
        Set<String> allowed = image ? imageHosts : metadataHosts;
        for (int redirects = 0; redirects <= 3; redirects++) {
            validateUrl(uri, allowed);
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
                        throw new IOException("Artwork redirect has no location: " + uri);
                    }
                    try {
                        uri = uri.resolve(location);
                    } catch (IllegalArgumentException exception) {
                        throw new IOException("Invalid artwork redirect URL.", exception);
                    }
                    continue;
                }
                if (status != 200) {
                    if (image && (status == 403 || status == 404 || status == 410)) {
                        throw new ImageUnavailableException("HTTP " + status);
                    }
                    throw new IOException("Artwork request failed with HTTP " + status + ": " + uri);
                }
                if (connection.getContentLengthLong() > maximumBytes) {
                    throw new IOException("Artwork response exceeds the download size limit: " + uri);
                }
                try (InputStream body = connection.getInputStream()) {
                    byte[] bytes = body.readNBytes(maximumBytes + 1);
                    if (bytes.length > maximumBytes) {
                        throw new IOException("Artwork response exceeds the download size limit: " + uri);
                    }
                    return bytes;
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many artwork redirects: " + uri);
    }
}
