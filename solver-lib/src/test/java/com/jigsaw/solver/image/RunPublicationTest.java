package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunPublicationTest {
    @Test
    void removesUnpublishedRunWhenDocumentCannotBeReplaced(@TempDir Path root) throws Exception {
        Path occupied = Files.createDirectory(root.resolve("matches.json"));
        Path marker = Files.writeString(occupied.resolve("keep.txt"), "keep");
        Path completed;
        try (RunPublication run = new RunPublication(root, "solve")) {
            completed = run.completedDirectory();
            Files.writeString(run.temporaryDirectory().resolve("image.png"), "image");
            assertThrows(IOException.class,
                    () -> run.publish("matches.json", Map.of("result", "new"), new ObjectMapper()));
        }
        assertTrue(Files.isRegularFile(marker));
        assertFalse(Files.exists(completed));
        try (var files = Files.list(root.resolve("runs"))) {
            assertFalse(files.findAny().isPresent());
        }
    }
}
