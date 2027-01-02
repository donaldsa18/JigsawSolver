package com.jigsaw.solver.cli;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardAnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardOutlineAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvaluateCommandTest {
    @Test
    void acceptsIndependentSceneGridHintsAndRejectsConflicts() {
        var settings = EvaluateCommand.parse(new String[]{"evaluate", "scene", "-grid", "4x5",
                "-puzzle-pieces", "20"}).settings();
        assertEquals(4, settings.gridHint().rows());
        assertEquals(5, settings.gridHint().columns());
        assertEquals(20, settings.gridHint().pieceCount());
        assertThrows(IllegalArgumentException.class,
                () -> EvaluateCommand.parse(new String[]{"evaluate", "scene", "-grid", "4x5", "-puzzle-pieces", "16"}));
        assertThrows(IllegalArgumentException.class,
                () -> EvaluateCommand.parse(new String[]{"evaluate", "annotation", "-grid", "4x5"}));
    }

    @Test
    void selectsBoardOutlineAlgorithmIndependentlyForGeneratedScenes() {
        var standard = EvaluateCommand.parse(new String[]{"evaluate", "annotation", "-white"});
        assertEquals(BoardOutlineAlgorithm.STANDARD, standard.generate().boardOutlineAlgorithm());
        var experimental = EvaluateCommand.parse(new String[]{"evaluate", "annotation", "-white",
                "-board-outline-algorithm", "interlock-photo"});
        assertEquals(BoardOutlineAlgorithm.INTERLOCK_PHOTO, experimental.generate().boardOutlineAlgorithm());
        expect("Unknown board outline algorithm: invalid (expected standard or interlock-photo)",
                "annotation", "-board-outline-algorithm", "invalid");
        expect("Unknown evaluate option: -board-outline-algorithm", "puzzle",
                "-board-outline-algorithm", "interlock-photo");
    }

    @Test
    void forwardsArtworkProviderForEveryGeneratedEvaluationMode() {
        for (String mode : new String[]{"puzzle", "scene", "annotation"}) {
            assertEquals(ArtworkProvider.RIJKSMUSEUM,
                    EvaluateCommand.parse(new String[]{"evaluate", mode}).generate().artworkProvider());
            assertEquals(ArtworkProvider.MET, EvaluateCommand.parse(new String[]{
                    "evaluate", mode, "-artwork-source", "met", "-seed", "42"
            }).generate().artworkProvider());
        }
    }

    @Test
    void defaultsToAnEightyPercentCompleteThreeHundredPiecePuzzleAndEverySolver() {
        var arguments = EvaluateCommand.parse(new String[]{"evaluate", "scene"});

        var options = arguments.generate().options();
        assertEquals(300, options.rows() * options.columns(), 20);
        assertEquals(80, options.completionPercentage());
        assertTrue(options.scene());
        assertNull(arguments.folder());
        assertNull(arguments.settings().only());
        assertEquals(BoardAnnotationAlgorithm.TABLE, arguments.settings().boardAlgorithm());
        assertEquals(BoardAnnotationAlgorithm.TABLE,
                EvaluateCommand.parse(new String[]{"evaluate", "annotation"}).settings().boardAlgorithm());
        assertEquals(BoardAnnotationAlgorithm.TABLE,
                JigsawSolverCli.parseGenerateOptions("generate", new String[0], 16, 50, true).boardAlgorithm());
    }

    @Test
    void acceptsGenerateOptionsMixedWithEvaluationOptions() {
        var arguments = EvaluateCommand.parse(new String[]{"evaluate", "puzzle", "out", "-repeat", "3",
                "-pieces", "16", "-white", "-json", "-completion", "50", "-seed", "-7"});

        var options = arguments.generate().options();
        assertEquals(Path.of("out"), arguments.folder());
        assertEquals(16, options.rows() * options.columns());
        assertEquals(50, options.completionPercentage());
        assertEquals(-7, options.seed());
        assertTrue(arguments.generate().white());
        assertTrue(arguments.settings().json());
        assertEquals(3, arguments.settings().repetitions());
    }

    @Test
    void acceptsMegapixelsOnlyForSceneEvaluation() {
        var arguments = EvaluateCommand.parse(new String[]{
                "evaluate", "scene", "-white", "-megapixels", "24"
        });
        assertEquals(24, arguments.generate().options().sceneMegapixels());
        var annotation = EvaluateCommand.parse(new String[]{
                "evaluate", "annotation", "-white", "-megapixels", "24"
        });
        assertEquals(24, annotation.generate().options().sceneMegapixels());
        expect("Unknown evaluate option: -megapixels", "puzzle", "-megapixels", "24");
    }

    @Test
    void placesPiecesOnTheBoardOfScenesUnlessOptedOut() {
        assertTrue(EvaluateCommand.parse(new String[]{"evaluate", "scene", "-white"})
                .generate().options().boardPieces());
        assertTrue(EvaluateCommand.parse(new String[]{"evaluate", "scene", "-board-pieces", "-white"})
                .generate().options().boardPieces());
        assertFalse(EvaluateCommand.parse(new String[]{"evaluate", "scene", "-no-board-pieces", "-white"})
                .generate().options().boardPieces());
        assertFalse(EvaluateCommand.parse(new String[]{"evaluate", "puzzle"}).generate().options().boardPieces());
        expect("Unknown evaluate option: -board-pieces", "puzzle", "-board-pieces");
        expect("Unknown evaluate option: -no-board-pieces", "puzzle", "-no-board-pieces");
        expect("Choose at most one of -board-pieces or -no-board-pieces",
                "scene", "-board-pieces", "-no-board-pieces");
    }

    @Test
    void rejectsInvalidArgumentsAndRemovedCommands() {
        expect("evaluate expects puzzle, scene, or annotation");
        for (String removed : new String[]{"solve", "scene-solve", "scene-suite"}) {
            expect("evaluate expects puzzle, scene, or annotation", removed);
        }
        expect("-repeat must be an integer from 1 to 10", "puzzle", "-repeat", "0");
        expect("evaluate accepts -json only once", "puzzle", "-json", "-json");
        expect("Unknown evaluate option: -unknown", "puzzle", "-unknown");
        expect("evaluate needs loose pieces; use a -completion below 100", "scene", "-completion", "100");
        expect("-algorithm applies only to solver evaluation", "annotation", "-algorithm", "genetic");
        expect("-repeat applies only to solver evaluation", "annotation", "-repeat", "2");
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"annotate-scene", "truth.json", "out"}));
    }

    @Test
    void separatesAnnotationAndSolverAlgorithmOptions() {
        var scene = EvaluateCommand.parse(new String[]{"evaluate", "scene", "-algorithm", "genetic",
                "-annotation-algorithm", "threshold", "-board-annotation-algorithm", "shadow",
                "-arrangement", "touching", "-board-pieces"});
        assertEquals(SolveAlgorithm.GENETIC, scene.settings().only());
        assertEquals(AnnotationAlgorithm.THRESHOLD, scene.settings().annotationAlgorithm());
        assertEquals(BoardAnnotationAlgorithm.SHADOW, scene.settings().boardAlgorithm());
        assertTrue(scene.generate().options().boardPieces());
        assertEquals("touching", scene.generate().options().sceneArrangement().cliName());
        var annotation = EvaluateCommand.parse(new String[]{"evaluate", "annotation",
                "-annotation-algorithm", "threshold"});
        assertEquals(AnnotationAlgorithm.THRESHOLD, annotation.settings().annotationAlgorithm());
        var noBoard = EvaluateCommand.parse(new String[]{"evaluate", "annotation",
                "-board-annotation-algorithm", "none"});
        assertEquals(BoardAnnotationAlgorithm.NONE, noBoard.settings().boardAlgorithm());
        for (var algorithm : new BoardAnnotationAlgorithm[]{BoardAnnotationAlgorithm.SHADOW,
                BoardAnnotationAlgorithm.REFERENCE}) {
            var selected = EvaluateCommand.parse(new String[]{"evaluate", "annotation",
                    "-board-annotation-algorithm", algorithm.cliName()});
            assertEquals(algorithm, selected.settings().boardAlgorithm());
        }
        assertEquals(AnnotationAlgorithm.GRABCUT, EvaluateCommand.parse(new String[]{"evaluate", "scene"})
                .settings().annotationAlgorithm());
        expect("Unknown evaluate option: -annotation-algorithm", "puzzle", "-annotation-algorithm", "auto");
        expect("Unknown annotation algorithm: wrong (expected grabcut, auto or threshold)",
                "scene", "-annotation-algorithm", "wrong");
        expect("-annotation-algorithm requires a value", "annotation", "-annotation-algorithm");
        expect("evaluate accepts -annotation-algorithm only once", "scene",
                "-annotation-algorithm", "auto", "-annotation-algorithm", "threshold");
        expect("Unknown board annotation algorithm: wrong (expected table, threshold, shadow, reference or none)",
                "scene",
                "-board-annotation-algorithm", "wrong");
        expect("-board-annotation-algorithm requires a value", "scene", "-board-annotation-algorithm");
        expect("evaluate accepts -board-annotation-algorithm only once", "scene",
                "-board-annotation-algorithm", "none", "-board-annotation-algorithm", "threshold");
    }

    @Test
    void annotationModeGeneratesAScene() {
        var arguments = EvaluateCommand.parse(new String[]{"evaluate", "annotation", "-white", "-seed", "42"});
        assertTrue(arguments.scene());
        assertTrue(arguments.annotation());
        assertTrue(arguments.generate().options().scene());
    }

    private static void expect(String message, String... rest) {
        String[] args = new String[rest.length + 1];
        args[0] = "evaluate";
        System.arraycopy(rest, 0, args, 1, rest.length);
        assertEquals(message,
                assertThrows(IllegalArgumentException.class, () -> EvaluateCommand.parse(args)).getMessage());
    }
}
