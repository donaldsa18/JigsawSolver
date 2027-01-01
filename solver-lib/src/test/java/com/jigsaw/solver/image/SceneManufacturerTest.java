package com.jigsaw.solver.image;

import java.nio.file.Path;
import java.util.EnumSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;
import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;
import com.jigsaw.solver.image.SyntheticPuzzle.Options;
import com.jigsaw.solver.image.SyntheticPuzzle.ReferenceStyle;
import com.jigsaw.solver.image.SyntheticPuzzle.SceneArrangement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SceneManufacturerTest {
    private static Options scene(long seed, CutStyle cut, Manufacturer manufacturer, ReferenceStyle reference) {
        return new Options(3, 3, seed, null, 50, true, cut, 0.1, SceneArrangement.SPACED, false, reference,
                manufacturer);
    }

    @Test
    void seedReproduciblyPicksEveryManufacturerAndBothReferenceStyles() {
        var manufacturers = EnumSet.noneOf(Manufacturer.class);
        var references = EnumSet.noneOf(ReferenceStyle.class);
        for (long seed = 0; seed < 400; seed++) {
            var options = scene(seed, CutStyle.RANDOM, Manufacturer.RANDOM, ReferenceStyle.RANDOM);
            var manufacturer = options.resolvedManufacturer();
            var reference = options.resolvedReference();
            assertEquals(manufacturer, options.resolvedManufacturer());
            assertEquals(reference, options.resolvedReference());
            manufacturers.add(manufacturer);
            references.add(reference);
        }
        assertEquals(EnumSet.complementOf(EnumSet.of(Manufacturer.RANDOM)), manufacturers);
        assertEquals(EnumSet.of(ReferenceStyle.BOX, ReferenceStyle.POSTER), references);
    }

    @Test
    void manufacturerPicksTheCutOnlyWhenTheCutIsRandom() {
        var cobble = scene(5, CutStyle.RANDOM, Manufacturer.COBBLE_HILL, ReferenceStyle.BOX);
        assertEquals(CutStyle.JITTERED_GRID, cobble.resolvedCutStyle());
        var explicit = scene(5, CutStyle.CLASSIC, Manufacturer.COBBLE_HILL, ReferenceStyle.BOX);
        assertEquals(CutStyle.CLASSIC, explicit.resolvedCutStyle());
        var puzzle = new Options(3, 3, 5, null, 50);
        assertEquals(CutStyle.RANDOM.resolve(5), puzzle.resolvedCutStyle());
    }

    @Test
    void sceneOnlyChoicesRequireAScene() {
        assertThrows(IllegalArgumentException.class, () -> new Options(3, 3, 5, null, 50, false, CutStyle.RANDOM,
                0.1, SceneArrangement.SPACED, false, ReferenceStyle.RANDOM, Manufacturer.RAVENSBURGER));
        assertThrows(IllegalArgumentException.class, () -> new Options(3, 3, 5, null, 50, false, CutStyle.RANDOM,
                0.1, SceneArrangement.SPACED, false, ReferenceStyle.BOX, Manufacturer.RANDOM));
    }

    @Test
    void generatedSceneRecordsItsPackaging(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("scene");
        var dataset = SyntheticPuzzle.generate(output,
                scene(11, CutStyle.RANDOM, Manufacturer.SPRINGBOK, ReferenceStyle.POSTER));

        assertEquals(CutStyle.JITTERED_GRID, dataset.cutStyle());
        var run = SyntheticPuzzle.readGenerated(output).annotationArtifacts();
        var truth = new ObjectMapper().readTree(output.resolve(run).resolve("scene-ground-truth.json").toFile());
        assertEquals("springbok", truth.path("manufacturer").asText());
        assertEquals("poster", truth.path("referenceStyle").asText());
        assertEquals(0, truth.path("boxHeight").asInt());
    }
}
