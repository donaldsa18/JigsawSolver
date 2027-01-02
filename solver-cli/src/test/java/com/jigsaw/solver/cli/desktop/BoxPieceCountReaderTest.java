package com.jigsaw.solver.cli.desktop;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BoxPieceCountReaderTest {
    @Test
    void interruptionAbortsOcrAndPreservesInterruptStatus() {
        Thread.currentThread().interrupt();
        try {
            IOException exception = assertThrows(IOException.class,
                    () -> BoxPieceCountReader.read(new byte[]{1, 2, 3}));
            assertInstanceOf(InterruptedException.class, exception.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void nativeWorkerReadsCountLabelAndRejectsUnreadableInput(@TempDir Path directory) throws Exception {
        BufferedImage image = new BufferedImage(600, 180, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 600, 180);
            graphics.setColor(Color.BLACK);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 48));
            graphics.drawString("1000 PIECES", 50, 110);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        assertEquals(1000, BoxPieceCountReader.read(bytes.toByteArray()).count());
        Path input = directory.resolve("label.png");
        Path output = directory.resolve("result.json");
        ImageIO.write(image, "png", input.toFile());
        BoxPieceCountReader.main(new String[]{input.toString(), output.toString()});
        assertEquals(1000, new com.fasterxml.jackson.databind.ObjectMapper().readTree(output.toFile())
                .path("count").asInt());
        BufferedImage rotated = new BufferedImage(180, 600, BufferedImage.TYPE_INT_RGB);
        var rotate = rotated.createGraphics();
        try {
            rotate.translate(180, 0);
            rotate.rotate(Math.PI / 2);
            rotate.drawImage(image, 0, 0, null);
        } finally {
            rotate.dispose();
        }
        ImageIO.write(rotated, "png", input.toFile());
        BoxPieceCountReader.main(new String[]{input.toString(), output.toString()});
        assertEquals(1000, new com.fasterxml.jackson.databind.ObjectMapper().readTree(output.toFile())
                .path("count").asInt());
        assertThrows(IOException.class, () -> BoxPieceCountReader.read(new byte[]{1, 2, 3}));
    }

    @Test
    void requiresNearbyCountLabelAndRejectsConflictingCounts() {
        var number = word("1000", 0.82, 100, 100, 100, 30);
        var label = word("PIECES", 0.95, 100, 135, 100, 25);
        assertEquals(1000, BoxPieceCountReader.suggest(List.of(number, label)).count());
        assertNull(BoxPieceCountReader.suggest(List.of(number, word("2027", 0.99, 400, 100, 80, 30))).count());
        assertNull(BoxPieceCountReader.suggest(List.of(number, word("PIECES", 0.95, 800, 800, 100, 25))).count());
        assertNull(BoxPieceCountReader.suggest(List.of(number, label,
                word("500 PCS", 0.95, 400, 400, 100, 30))).count());
    }

    @Test
    void acceptsCombinedLabelButNotLowConfidenceOrNumericDistractors() {
        assertEquals(1500, BoxPieceCountReader.suggest(List.of(word("1,500 PIECES", 0.95, 0, 0, 160, 40))).count());
        assertEquals(35, BoxPieceCountReader.suggest(List.of(word("35 PCS", 0.95, 0, 0, 100, 40))).count());
        for (String text : List.of("1000", "AGES 12+", "50 x 70 cm", "2027", "1000O PIECES", "0 PIECES",
                "999999 PIECES", "100,000 PIECES")) {
            assertNull(BoxPieceCountReader.suggest(List.of(word(text, 0.99, 0, 0, 160, 40))).count(), text);
        }
        assertNull(BoxPieceCountReader.suggest(List.of(word("1000 PIECES", 0.4, 0, 0, 160, 40))).count());
    }

    private static BoxPieceCountReader.Word word(String text, double confidence, int x, int y, int w, int h) {
        return new BoxPieceCountReader.Word(text, confidence, x, y, w, h);
    }
}
