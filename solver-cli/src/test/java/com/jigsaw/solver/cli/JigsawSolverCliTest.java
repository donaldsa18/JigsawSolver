package com.jigsaw.solver.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JigsawSolverCliTest {
    @Test
    void parsesCommandsAndRejectsInvalidOptionsBeforeCallingTheImageLibrary() throws Exception {
        assertEquals(2, JigsawSolverCli.run(new String[0]));
        assertEquals(0, JigsawSolverCli.run(new String[] {"help"}));
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {"unknown"}));
        assertTrue(exception.getMessage().contains("Unknown command"));
        for (String removedCommand : List.of("extract-reference", "analyze", "experiment-slots")) {
            IllegalArgumentException removed = assertThrows(
                    IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {removedCommand}));
            assertTrue(removed.getMessage().contains("Unknown command"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"annotate", "photo.png", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-gif", "-gif"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-no-flip", "-no-flip"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score", "1.1"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-margin", "NaN"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {
                        "solve", "annotations", "-min-score", "0.5", "-min-score", "0.6"
                }));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "one.png", "two.png"}));
    }
}
