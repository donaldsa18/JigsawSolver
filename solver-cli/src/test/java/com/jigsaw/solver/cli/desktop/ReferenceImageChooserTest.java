package com.jigsaw.solver.cli.desktop;

import org.junit.jupiter.api.Test;

import java.awt.GraphicsEnvironment;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceImageChooserTest {
    @Test
    void explainsHowToSelectReferenceImageWithoutDesktop() {
        assumeTrue(GraphicsEnvironment.isHeadless());

        IOException exception = assertThrows(IOException.class, ReferenceImageChooser::choose);
        assertTrue(exception.getMessage().contains("passing its path"));
    }
}
