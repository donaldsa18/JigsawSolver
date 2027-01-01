package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectLayoutTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void selectsDetectedOrGeneratedAndDoesNotCreateUnusedFolders(@TempDir Path directory) throws IOException {
        ProjectLayout project = ProjectLayout.openOrCreate(directory.resolve("photo"), null);
        Files.createDirectories(project.detected());
        Files.writeString(project.detected().resolve("annotations.json"), "{}");
        assertEquals(project.detected(), ProjectLayout.solveDirectory(directory.resolve("photo")));
        assertFalse(Files.exists(project.generated()));

        ProjectLayout puzzle = ProjectLayout.openOrCreate(directory.resolve("puzzle"), "puzzle");
        Files.createDirectories(puzzle.generated());
        Files.writeString(puzzle.generated().resolve("annotations.json"), "{}");
        assertEquals(puzzle.generated(), ProjectLayout.solveDirectory(directory.resolve("puzzle")));
        Files.createDirectories(puzzle.detected());
        assertThrows(IOException.class, puzzle::solveDataset);
        Files.writeString(puzzle.detected().resolve("annotations.json"), "{}");
        assertEquals(puzzle.detected(), ProjectLayout.solveDirectory(directory.resolve("puzzle")));
        assertEquals(puzzle.generated(), ProjectLayout.solveDirectory(puzzle.generated()));
    }

    @Test
    void rejectsStaleSceneDetectionsForRootAndExplicitDetectedDataset(@TempDir Path directory) throws IOException {
        ProjectLayout project = ProjectLayout.openOrCreate(directory.resolve("scene"), "scene");
        SyntheticPuzzle.generate(project.generated(),
                new SyntheticPuzzle.Options(2, 2, 42, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 0.3));
        Path scene = project.generated().resolve(
                SyntheticPuzzle.readGenerated(project.generated()).annotationArtifacts()).resolve("scene.png");
        Files.createDirectories(project.detected());
        Path annotations = project.detected().resolve("annotations.json");
        ObjectMapper json = new ObjectMapper();
        json.writeValue(annotations.toFile(), Map.of("photo", scene.toAbsolutePath().toString()));
        assertEquals(project.detected(), project.solveDataset());

        json.writeValue(annotations.toFile(), Map.of("photo",
                project.generated().resolve("runs").resolve("old-run").resolve("scene.png").toString()));
        assertThrows(IOException.class, project::solveDataset);
        assertThrows(IOException.class, () -> ProjectLayout.solveDirectory(project.detected()));
        assertEquals(project.generated(), ProjectLayout.solveDirectory(project.generated()));

        json.writeValue(annotations.toFile(), Map.of("photo", directory.resolve("photo.png").toString()));
        assertEquals(project.detected(), project.solveDataset());
    }

    @Test
    void checksGeneratedSceneProvenanceAfterMovingProject(@TempDir Path directory) throws IOException {
        ProjectLayout project = ProjectLayout.openOrCreate(directory.resolve("original"), "scene");
        SyntheticPuzzle.generate(project.generated(),
                new SyntheticPuzzle.Options(2, 2, 42, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 0.3));
        Path scene = project.generated().resolve(
                SyntheticPuzzle.readGenerated(project.generated()).annotationArtifacts()).resolve("scene.png");
        Files.createDirectories(project.detected());
        ObjectMapper json = new ObjectMapper();
        json.writeValue(project.detected().resolve("annotations.json").toFile(), Map.of("photo", scene.toString()));

        Path moved = Files.move(directory.resolve("original"), directory.resolve("moved"));
        ProjectLayout relocated = ProjectLayout.open(moved);
        assertThrows(IOException.class, relocated::solveDataset);
        Path stale = project.generated().resolve("runs").resolve("old-run").resolve("scene.png");
        json.writeValue(relocated.detected().resolve("annotations.json").toFile(), Map.of("photo", stale.toString()));
        assertThrows(IOException.class, relocated::solveDataset);
        assertThrows(IOException.class, () -> ProjectLayout.solveDirectory(relocated.detected()));
    }

    @Test
    void neverAdoptsAnUnrelatedNonemptyDirectory(@TempDir Path directory) throws IOException {
        Path existing = directory.resolve("existing");
        Files.createDirectory(existing);
        Files.writeString(existing.resolve("keep.txt"), "keep");
        assertThrows(IOException.class, () -> ProjectLayout.openOrCreate(existing, "puzzle"));
        assertTrue(Files.isRegularFile(existing.resolve("keep.txt")));
        assertFalse(Files.exists(existing.resolve("project.json")));
    }
}
