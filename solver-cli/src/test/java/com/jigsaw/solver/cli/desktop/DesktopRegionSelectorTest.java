package com.jigsaw.solver.cli.desktop;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPreview;
import com.jigsaw.solver.image.JigsawImageService.AnnotationRegions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopRegionSelectorTest {
    private static final List<Point> PREVIEW_CORNERS = List.of(
            new Point(10, 10), new Point(40, 10), new Point(40, 40), new Point(10, 40));
    private static final List<AnnotationPoint> SOURCE_CORNERS = List.of(
            new AnnotationPoint(20, 20), new AnnotationPoint(80, 20),
            new AnnotationPoint(80, 80), new AnnotationPoint(20, 80));

    @Test
    void skippingReferenceStillSelectsMandatoryRegions() throws Exception {
        List<String> visited = new ArrayList<>();
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    visited.add(title);
                    assertEquals(visited.size() == 1, optional);
                    assertFalse(savedWithoutReference);
                    assertNull(initial);
                    return optional ? null : PREVIEW_CORNERS;
                });

        AnnotationRegions result = selector.select(preview(), Optional.empty());
        assertNull(result.referenceCorners());
        assertEquals(SOURCE_CORNERS, result.board());
        assertEquals(SOURCE_CORNERS, result.loosePieceRegion());
        assertEquals(List.of("Select reference artwork", "Select puzzle board", "Select loose-piece area"), visited);
    }

    @Test
    void referenceAutoFixIsAvailableForReviewOnFirstSelection() throws Exception {
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    if (optional) {
                        assertFalse(savedWithoutReference);
                        assertNull(initial);
                        assertTrue(instruction.contains("Auto-fix corners"));
                        assertTrue(autoFix != null);
                        return null;
                    }
                    return PREVIEW_CORNERS;
                });

        AnnotationRegions result = selector.select(preview(), Optional.empty());

        assertNull(result.referenceCorners());
    }

    @Test
    void savedNoReferenceCanBeKeptOrChangedAndMandatoryDefaultsArePreserved() throws Exception {
        AnnotationRegions saved = new AnnotationRegions(SOURCE_CORNERS, SOURCE_CORNERS, null);
        for (boolean addReference : List.of(false, true)) {
            DesktopRegionSelector selector = new DesktopRegionSelector(
                    (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                        if (optional) {
                            assertTrue(savedWithoutReference);
                            assertNull(initial);
                            return addReference ? PREVIEW_CORNERS : null;
                        }
                        assertEquals(PREVIEW_CORNERS, initial);
                        return initial;
                    });
            AnnotationRegions result = selector.select(preview(), Optional.of(saved));
            assertEquals(addReference ? SOURCE_CORNERS : null, result.referenceCorners());
            assertEquals(SOURCE_CORNERS, result.board());
            assertEquals(SOURCE_CORNERS, result.loosePieceRegion());
        }
    }

    @Test
    void savedReferenceCanBeReusedOrSkipped() throws Exception {
        AnnotationRegions saved = new AnnotationRegions(SOURCE_CORNERS, SOURCE_CORNERS, SOURCE_CORNERS);
        for (boolean skip : List.of(false, true)) {
            DesktopRegionSelector selector = new DesktopRegionSelector(
                    (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                        assertFalse(savedWithoutReference);
                        assertEquals(PREVIEW_CORNERS, initial);
                        return optional && skip ? null : initial;
                    });
            AnnotationRegions result = selector.select(preview(), Optional.of(saved));
            assertEquals(skip ? null : SOURCE_CORNERS, result.referenceCorners());
        }
    }

    @Test
    void cancellationStopsSelectionAtAnyStage() throws Exception {
        for (int cancelAt = 1; cancelAt <= 3; cancelAt++) {
            int stage = cancelAt;
            List<String> visited = new ArrayList<>();
            DesktopRegionSelector selector = new DesktopRegionSelector(
                    (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                        visited.add(title);
                        if (visited.size() == stage) {
                            throw new IOException("cancelled");
                        }
                        return optional ? null : PREVIEW_CORNERS;
                    });
            assertThrows(IOException.class, () -> selector.select(preview(), Optional.empty()));
            assertEquals(stage, visited.size());
        }
    }

    private static AnnotationPreview preview() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new AnnotationPreview(bytes.toByteArray(), 200, 200);
    }

}
