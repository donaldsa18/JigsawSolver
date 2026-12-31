package com.jigsaw.solver.image.internal.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunCacheTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void detectsChangedCompiledLibrary(@TempDir Path directory) throws Exception {
        Path classes = Files.createDirectories(directory.resolve("classes"));
        Path compiled = classes.resolve("Library.class");
        Files.writeString(compiled, "version one");
        var first = new RunCache.Fingerprint();
        RunCache.addCodeLocation(first, classes);
        String oldFingerprint = first.finish();
        Files.writeString(compiled, "version two");
        var second = new RunCache.Fingerprint();
        RunCache.addCodeLocation(second, classes);
        assertNotEquals(oldFingerprint, second.finish());
    }

    @Test
    void validatesReportAndArtifactsBeforeReuse(@TempDir Path root) throws Exception {
        Path run = Files.createDirectories(root.resolve("runs").resolve("annotation-test"));
        Path output = run.resolve("preview.png");
        Files.writeString(output, "image");
        ObjectNode report = JSON.createObjectNode();
        report.put("formatVersion", 1);
        report.put("artifactDirectory", "runs/annotation-test");
        report.put("result", "original");
        RunCache.attach(report, "input", run);
        Path file = root.resolve("annotations.json");
        JSON.writeValue(file.toFile(), report);
        assertTrue(RunCache.find(root, "annotations.json", "input", true).isPresent());
        assertTrue(RunCache.find(root, "annotations.json", "other", true).isEmpty());

        report.put("result", "edited");
        JSON.writeValue(file.toFile(), report);
        assertTrue(RunCache.find(root, "annotations.json", "input", true).isEmpty());
        report.put("result", "original");
        JSON.writeValue(file.toFile(), report);
        Files.writeString(output, "changed");
        assertTrue(RunCache.find(root, "annotations.json", "input", true).isEmpty());
        Files.delete(output);
        assertFalse(RunCache.find(root, "annotations.json", "input", true).isPresent());
    }

    @Test
    void refusesToReuseAResultWithAMissingReportSnapshot(@TempDir Path root) throws Exception {
        Path run = Files.createDirectories(root.resolve("runs").resolve("annotation-test"));
        Files.writeString(run.resolve("preview.png"), "image");
        ObjectNode report = JSON.createObjectNode();
        report.put("formatVersion", 1);
        report.put("artifactDirectory", "runs/annotation-test");
        report.put("historyFormatVersion", 1);
        report.put("report", "history/annotations/report.json");
        RunCache.attach(report, "input", run);
        JSON.writeValue(root.resolve("annotations.json").toFile(), report);

        assertThrows(IOException.class, () -> RunCache.find(root, "annotations.json", "input", true));
        report.remove("cache");
        report.put("report", String.valueOf((char) 0) + "invalid");
        RunCache.attach(report, "input", run);
        JSON.writeValue(root.resolve("annotations.json").toFile(), report);
        assertThrows(IOException.class, () -> RunCache.find(root, "annotations.json", "input", true));
    }
}
