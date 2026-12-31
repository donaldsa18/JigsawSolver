package com.jigsaw.solver.image.internal.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class RunHistory {
    private static final int VERSION = 1;
    private static final List<String> INDEX_FIELDS = List.of("formatVersion", "artifactDirectory", "animation",
            "annotationArtifacts");

    private final Path root;
    private final Path directory;
    private final ObjectMapper json;
    private final List<PendingReport> pending = new ArrayList<>();
    private PendingReport current;

    RunHistory(Path root, String fileName, ObjectMapper json) throws IOException {
        this.root = root;
        this.json = json;
        if (!fileName.equals("annotations.json") && !fileName.equals("matches.json")) {
            throw new IOException("Unsupported report name: " + fileName);
        }
        directory = root.resolve("history").resolve(fileName.substring(0, fileName.length() - 5));
        Files.createDirectories(directory);
        if (!directory.toRealPath().startsWith(root.toRealPath())) {
            throw new IOException("Report history directory escapes the output folder: " + directory);
        }
    }

    ObjectNode attach(Path previousPath, Object report) throws IOException {
        ObjectNode currentReport = json.valueToTree(report);
        ArrayNode history = json.createArrayNode();
        if (Files.exists(previousPath)) {
            readPrevious(previousPath, history);
        }
        current = reserve();
        currentReport.put("historyFormatVersion", VERSION);
        currentReport.put("report", relative(current.target));
        currentReport.set("previousRuns", history);
        return currentReport;
    }

    private void readPrevious(Path path, ArrayNode history) throws IOException {
        PendingReport snapshot = reserve();
        ObjectNode metadata = json.createObjectNode();
        try (JsonParser parser = json.getFactory().createParser(path.toFile());
                JsonGenerator output = json.getFactory().createGenerator(snapshot.temporary.toFile(),
                        com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException("Invalid result document: " + path);
            }
            output.writeStartObject();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.FIELD_NAME) {
                    throw new IOException("Invalid result document: " + path);
                }
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (value == null) {
                    throw new IOException("Incomplete result document: " + path);
                }
                if ("previousRuns".equals(field)) {
                    if (value != JsonToken.START_ARRAY) {
                        throw new IOException("Invalid previous runs in " + path);
                    }
                    while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                        if (token == null) {
                            throw new IOException("Incomplete previous runs in " + path);
                        }
                        readPreviousEntry(parser, history, path);
                    }
                    continue;
                }
                captureMetadata(metadata, field, value, parser);
                output.writeFieldName(field);
                output.copyCurrentStructure(parser);
            }
            output.writeEndObject();
            if (parser.nextToken() != null) {
                throw new IOException("Invalid trailing data in result document: " + path);
            }
        }
        if (!"1".equals(metadata.path("formatVersion").asText())) {
            throw new IOException("Unsupported existing result format: " + path + ". Use a new output folder.");
        }
        String reportPath;
        if (metadata.has("report") || metadata.has("historyFormatVersion")) {
            if (!Integer.toString(VERSION).equals(metadata.path("historyFormatVersion").asText())
                    || !metadata.path("report").isTextual()) {
                throw new IOException("Unsupported report history format: " + path);
            }
            reportPath = checkedReference(metadata.path("report").asText());
            Files.delete(snapshot.temporary);
            pending.remove(snapshot);
        } else {
            reportPath = relative(snapshot.target);
        }
        history.add(indexEntry(metadata, reportPath));
    }

    private void readPreviousEntry(JsonParser parser, ArrayNode history, Path source) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw new IOException("Invalid previous run in " + source);
        }
        PendingReport snapshot = reserve();
        ObjectNode metadata = json.createObjectNode();
        try (JsonGenerator output = json.getFactory().createGenerator(snapshot.temporary.toFile(),
                com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
            output.writeStartObject();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.FIELD_NAME) {
                    throw new IOException("Invalid previous run in " + source);
                }
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (value == null) {
                    throw new IOException("Incomplete previous run in " + source);
                }
                captureMetadata(metadata, field, value, parser);
                output.writeFieldName(field);
                output.copyCurrentStructure(parser);
            }
            output.writeEndObject();
        }
        String reportPath;
        if (metadata.has("report")) {
            if (!metadata.path("report").isTextual()) {
                throw new IOException("Invalid historical report reference in " + source);
            }
            reportPath = checkedReference(metadata.path("report").asText());
            Files.delete(snapshot.temporary);
            pending.remove(snapshot);
        } else {
            reportPath = relative(snapshot.target);
        }
        history.add(indexEntry(metadata, reportPath));
    }

    private static void captureMetadata(ObjectNode metadata, String field, JsonToken value, JsonParser parser)
            throws IOException {
        if (INDEX_FIELDS.contains(field) || "report".equals(field) || "historyFormatVersion".equals(field)) {
            if (value.isNumeric()) {
                metadata.put(field, parser.getNumberValue().intValue());
            } else if (value.isScalarValue() && value != JsonToken.VALUE_NULL) {
                metadata.put(field, parser.getValueAsString());
            } else if ("report".equals(field) || "historyFormatVersion".equals(field)) {
                metadata.putNull(field);
            }
        }
    }

    private ObjectNode indexEntry(ObjectNode report, String reference) {
        ObjectNode entry = json.createObjectNode();
        for (String field : INDEX_FIELDS) {
            if (report.has(field)) {
                entry.set(field, report.get(field));
            }
        }
        entry.put("report", reference);
        return entry;
    }

    private String checkedReference(String reference) throws IOException {
        validateReference(root, directory, reference);
        return relative(root.resolve(reference).normalize());
    }

    static void validateCurrentSnapshot(Path root, String fileName, ObjectNode report) throws IOException {
        if (!report.has("historyFormatVersion") && !report.has("report")) {
            return;
        }
        if (report.path("historyFormatVersion").asInt() != VERSION || !report.path("report").isTextual()) {
            throw new IOException("Invalid report history metadata in " + root.resolve(fileName));
        }
        Path base = root.toAbsolutePath().normalize();
        Path directory = base.resolve("history").resolve(fileName.substring(0, fileName.length() - 5));
        validateReference(base, directory, report.path("report").asText());
    }

    private static void validateReference(Path root, Path directory, String reference) throws IOException {
        Path path;
        try {
            path = root.resolve(reference).normalize();
        } catch (InvalidPathException exception) {
            throw new IOException("Invalid historical report reference: " + reference, exception);
        }
        if (reference.isBlank() || !path.startsWith(directory) || !Files.isRegularFile(path)
                || !directory.toRealPath().startsWith(root.toRealPath())
                || !path.toRealPath().startsWith(directory.toRealPath())) {
            throw new IOException("Invalid or missing historical report: " + reference);
        }
    }

    private PendingReport reserve() throws IOException {
        Path temporary = Files.createTempFile(directory, ".report-", ".tmp");
        Path fileName = temporary.getFileName();
        if (fileName == null) {
            throw new IOException("Could not determine the name of the temporary history report: " + temporary);
        }
        String name = fileName.toString();
        Path target = directory.resolve(name.substring(1, name.length() - 4) + ".json");
        PendingReport report = new PendingReport(temporary, target);
        pending.add(report);
        return report;
    }

    private String relative(Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    void writeCurrent(ObjectNode report) throws IOException {
        PendingReport active = current;
        if (active == null) {
            throw new IllegalStateException("A current history report must be attached before it is written.");
        }
        try (JsonGenerator output = json.getFactory().createGenerator(active.temporary.toFile(),
                com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
            output.writeStartObject();
            var fields = report.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (!field.getKey().equals("previousRuns")) {
                    output.writeObjectField(field.getKey(), field.getValue());
                }
            }
            output.writeEndObject();
        }
    }

    void publish() throws IOException {
        for (PendingReport report : pending) {
            Files.move(report.temporary, report.target, StandardCopyOption.ATOMIC_MOVE);
            report.moved = true;
        }
    }

    void close(boolean published) throws IOException {
        IOException failure = null;
        for (PendingReport report : pending) {
            try {
                Files.deleteIfExists(report.temporary);
                if (!published && report.moved) {
                    Files.deleteIfExists(report.target);
                }
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static final class PendingReport {
        private final Path temporary;
        private final Path target;
        private boolean moved;

        private PendingReport(Path temporary, Path target) {
            this.temporary = temporary;
            this.target = target;
        }
    }
}
