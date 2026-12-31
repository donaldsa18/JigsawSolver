package com.jigsaw.solver.image.internal.run;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.opencv.core.Core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.JigsawImageService;

public final class RunCache {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int VERSION = 1;

    private RunCache() {
    }

    public static Fingerprint inputs(String kind) throws IOException {
        Fingerprint fingerprint = new Fingerprint();
        fingerprint.add("jigsaw-cache-" + VERSION);
        fingerprint.add(kind);
        for (String property : List.of("java.runtime.version", "java.vm.name", "os.name", "os.arch")) {
            fingerprint.add(property);
            fingerprint.add(System.getProperty(property, ""));
        }
        Set<Path> locations = new LinkedHashSet<>();
        for (Class<?> type : List.of(JigsawImageService.class, Core.class,
                ObjectMapper.class, JsonFactory.class, JsonIgnoreProperties.class)) {
            locations.add(codeLocation(type));
        }
        for (Path location : locations) {
            addCodeLocation(fingerprint, location);
        }
        return fingerprint;
    }

    static Path codeLocation(Class<?> type) throws IOException {
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IOException("Cannot identify the compiled code for " + type.getName());
        }
        try {
            return Path.of(source.getLocation().toURI()).toAbsolutePath().normalize();
        } catch (URISyntaxException | IllegalArgumentException exception) {
            throw new IOException("Cannot identify the compiled code for " + type.getName(), exception);
        }
    }

    static void addCodeLocation(Fingerprint fingerprint, Path location) throws IOException {
        fingerprint.add(location.toString());
        if (Files.isDirectory(location)) {
            fingerprint.addDirectory(location);
        } else {
            fingerprint.addFile(location);
        }
    }

    public static String fileFingerprint(Path path) throws IOException {
        Fingerprint fingerprint = new Fingerprint();
        fingerprint.addFile(path);
        return fingerprint.finish();
    }

    public static void attach(ObjectNode report, String input, Path outputDirectory) throws IOException {
        String reportFingerprint = reportFingerprint(report);
        Fingerprint output = new Fingerprint();
        output.addDirectory(outputDirectory);
        ObjectNode cache = report.putObject("cache");
        cache.put("version", VERSION);
        cache.put("input", input);
        cache.put("report", reportFingerprint);
        cache.put("artifacts", output.finish());
    }

    public static Optional<ObjectNode> find(Path root, String reportName, String input, boolean annotation)
            throws IOException {
        Path reportPath = root.resolve(reportName);
        if (!Files.isRegularFile(reportPath)) {
            return Optional.empty();
        }
        ObjectNode report = readCurrentReport(reportPath);
        JsonNode cache = report.path("cache");
        if (cache.path("version").asInt() != VERSION || !input.equals(cache.path("input").asText())
                || !reportFingerprint(report).equals(cache.path("report").asText())) {
            return Optional.empty();
        }
        RunHistory.validateCurrentSnapshot(root, reportName, report);
        String relative = annotation
                ? report.path("artifactDirectory").asText()
                : report.path("animation").asText();
        if (relative.isEmpty()) {
            return Optional.empty();
        }
        Path base = root.toAbsolutePath().normalize();
        Path artifact = base.resolve(relative).normalize();
        if (!annotation) {
            if (!Files.isRegularFile(artifact)) {
                return Optional.empty();
            }
            artifact = artifact.getParent();
        }
        Path runs = base.resolve("runs");
        if (artifact == null || !artifact.startsWith(runs) || artifact.equals(runs)
                || !Files.isDirectory(artifact) || !Files.isDirectory(runs)
                || !artifact.toRealPath().startsWith(runs.toRealPath())) {
            return Optional.empty();
        }
        Fingerprint output = new Fingerprint();
        output.addDirectory(artifact);
        return output.finish().equals(cache.path("artifacts").asText())
                ? Optional.of(report)
                : Optional.empty();
    }

    private static ObjectNode readCurrentReport(Path path) throws IOException {
        ObjectNode report = JSON.createObjectNode();
        try (JsonParser parser = JSON.getFactory().createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException("Invalid result document: " + path);
            }
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.FIELD_NAME) {
                    throw new IOException("Invalid result document: " + path);
                }
                String field = parser.currentName();
                if (parser.nextToken() == null) {
                    throw new IOException("Incomplete result document: " + path);
                }
                if ("previousRuns".equals(field)) {
                    if (parser.currentToken() != JsonToken.START_ARRAY) {
                        throw new IOException("Invalid previous runs in " + path);
                    }
                    parser.skipChildren();
                } else {
                    report.set(field, JSON.readTree(parser));
                }
            }
            if (parser.nextToken() != null) {
                throw new IOException("Invalid trailing data in result document: " + path);
            }
        }
        return report;
    }

    private static String reportFingerprint(ObjectNode report) throws IOException {
        ObjectNode current = JSON.createObjectNode();
        report.fields().forEachRemaining(entry -> {
            if (!entry.getKey().equals("previousRuns") && !entry.getKey().equals("cache")) {
                current.set(entry.getKey(), entry.getValue());
            }
        });
        MessageDigest digest = digest();
        try (OutputStream output = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            JSON.writeValue(output, current);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    public static final class Fingerprint {
        // Current callers confine each fingerprint to one thread.
        @SuppressWarnings("PMD.AvoidMessageDigestField")
        private final MessageDigest digest = digest();

        public void add(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }

        public void addJson(Object value) throws IOException {
            byte[] bytes = JSON.writeValueAsBytes(value);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }

        public void addFile(Path file) throws IOException {
            if (!Files.isRegularFile(file)) {
                throw new IOException("Cache input file does not exist: " + file);
            }
            long expectedSize = Files.size(file);
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(expectedSize).array());
            try (var stream = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                long total = 0;
                while ((count = stream.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                    total += count;
                }
                if (total != expectedSize || Files.size(file) != expectedSize) {
                    throw new IOException("File changed while fingerprinting: " + file);
                }
            }
        }

        public void addDirectory(Path root) throws IOException {
            if (!Files.isDirectory(root)) {
                throw new IOException("Cache input directory does not exist: " + root);
            }
            try (Stream<Path> paths = Files.walk(root, FileVisitOption.FOLLOW_LINKS)) {
                for (Path path : paths.filter(path -> !path.equals(root)).sorted().toList()) {
                    add(root.relativize(path).toString().replace('\\', '/'));
                    if (Files.isDirectory(path)) {
                        add("directory");
                    } else if (Files.isRegularFile(path)) {
                        add("file");
                        addFile(path);
                    } else {
                        throw new IOException("Cannot fingerprint non-file artifact: " + path);
                    }
                }
            }
        }

        public String finish() {
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    public static void verifyFileUnchanged(Path path, String expected) throws IOException {
        if (!expected.equals(fileFingerprint(path))) {
            throw new IOException("Input file changed during processing: " + path);
        }
    }
}
