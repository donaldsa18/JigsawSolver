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
import com.jigsaw.solver.image.JigsawImageService.BoardSampleWarning;

import static org.junit.jupiter.api.Assertions.*;

class DesktopRegionSelectorTest {
    private static final List<Point> PREVIEW_CORNERS = List.of(
            new Point(10, 10), new Point(40, 10), new Point(40, 40), new Point(10, 40));
    private static final List<AnnotationPoint> SOURCE_CORNERS = List.of(
            new AnnotationPoint(20, 20), new AnnotationPoint(80, 20),
            new AnnotationPoint(80, 80), new AnnotationPoint(20, 80));

    @Test
    void reviewsBoxSuggestionWithoutOverwritingSavedCount() throws Exception {
        int[] reads = {0};
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> PREVIEW_CORNERS,
                (photo, board) -> new BoardSampleWarning(false, false),
                (image, warning) -> DesktopRegionSelector.WarningAction.CONTINUE,
                png -> {
                    reads[0]++;
                    return new BoxPieceCountReader.Suggestion(1000, 0.9, "Unverified box count");
                },
                (previous, suggestion) -> {
                    assertEquals(previous == null ? 1000 : null, suggestion.count());
                    return previous == null ? 1008 : previous;
                });
        assertEquals(1008, selector.confirmPuzzlePieceCount(null, preview()));
        assertEquals(750, selector.confirmPuzzlePieceCount(750, preview()));
        assertEquals(1, reads[0]);
    }

    @Test
    void failedBoxOcrExplainsManualFallbackAndPromptCanCancel() throws Exception {
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> PREVIEW_CORNERS,
                (photo, board) -> new BoardSampleWarning(false, false),
                (image, warning) -> DesktopRegionSelector.WarningAction.CONTINUE,
                png -> {
                    throw new IOException("OCR runtime unavailable");
                },
                (previous, suggestion) -> {
                    assertNull(suggestion.count());
                    assertEquals("OCR runtime unavailable", suggestion.message());
                    return null;
                });
        assertNull(selector.confirmPuzzlePieceCount(null, preview()));
        DesktopRegionSelector cancelled = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> PREVIEW_CORNERS,
                (photo, board) -> new BoardSampleWarning(false, false),
                (image, warning) -> DesktopRegionSelector.WarningAction.CONTINUE,
                png -> {
                    fail("No selected box must not invoke OCR");
                    return null;
                },
                (previous, suggestion) -> {
                    throw new IOException("cancelled");
                });
        assertThrows(IOException.class, () -> cancelled.confirmPuzzlePieceCount(null, null));
    }

    @Test
    void warningCanRetryOrContinueWithoutRepeatingOtherSelections() throws Exception {
        List<String> visited = new ArrayList<>();
        int[] boards = {0};
        int[] prompts = {0};
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    visited.add(title);
                    if (title.equals("Select puzzle board")) {
                        assertTrue(instruction.contains("table"));
                        if (boards[0]++ == 1) {
                            assertEquals(PREVIEW_CORNERS, initial);
                        }
                    }
                    return optional ? null : PREVIEW_CORNERS;
                },
                (photo, board) -> new BoardSampleWarning(false, true),
                (image, warning) -> prompts[0]++ == 0
                        ? DesktopRegionSelector.WarningAction.RETRY
                        : DesktopRegionSelector.WarningAction.CONTINUE);
        AnnotationRegions result = selector.select(preview(), Optional.empty());
        assertEquals(SOURCE_CORNERS, result.board());
        assertEquals(2, prompts[0]);
        assertEquals(List.of("Select reference artwork", "Select reference-object footprint",
                "Select puzzle board", "Select puzzle board", "Select loose-piece area"), visited);
    }

    @Test
    void cancellingWarningStopsSelection() throws Exception {
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional,
                        savedWithoutReference) -> optional ? null : PREVIEW_CORNERS,
                (photo, board) -> new BoardSampleWarning(true, false),
                (image, warning) -> DesktopRegionSelector.WarningAction.CANCEL);
        assertThrows(IOException.class, () -> selector.select(preview(), Optional.empty()));
    }

    @Test
    void cleanSamplesProceedWithoutPrompting() throws Exception {
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional,
                        savedWithoutReference) -> optional ? null : PREVIEW_CORNERS,
                (photo, board) -> new BoardSampleWarning(false, false),
                (image, warning) -> {
                    fail("Clean samples must not prompt");
                    return DesktopRegionSelector.WarningAction.CANCEL;
                });
        assertEquals(SOURCE_CORNERS, selector.select(preview(), Optional.empty()).board());
    }

    @Test
    void skippingReferenceStillSelectsMandatoryRegions() throws Exception {
        List<String> visited = new ArrayList<>();
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    visited.add(title);
                    boolean regionIsOptional = title.equals("Select reference artwork")
                            || title.equals("Select reference-object footprint");
                    assertEquals(regionIsOptional, optional);
                    assertFalse(savedWithoutReference);
                    assertNull(initial);
                    return optional ? null : PREVIEW_CORNERS;
                });

        AnnotationRegions result = selector.select(preview(), Optional.empty());
        assertNull(result.referenceCorners());
        assertEquals(SOURCE_CORNERS, result.board());
        assertEquals(SOURCE_CORNERS, result.loosePieceRegion());
        assertEquals(List.of("Select reference artwork", "Select reference-object footprint",
                "Select puzzle board", "Select loose-piece area"), visited);
    }

    @Test
    void referenceAutoFixIsAvailableForReviewOnFirstSelection() throws Exception {
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    if (title.equals("Select reference artwork")) {
                        assertTrue(optional);
                        assertFalse(savedWithoutReference);
                        assertNull(initial);
                        assertTrue(instruction.contains("Auto-fix corners"));
                        assertNotNull(autoFix);
                        return null;
                    }
                    if (title.equals("Select reference-object footprint")) {
                        assertTrue(optional);
                        assertNull(initial);
                        assertNull(autoFix);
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
                        if (title.equals("Select reference artwork")) {
                            assertTrue(optional);
                            assertTrue(savedWithoutReference);
                            assertNull(initial);
                            return addReference ? PREVIEW_CORNERS : null;
                        }
                        if (title.equals("Select reference-object footprint")) {
                            assertTrue(optional);
                            assertTrue(savedWithoutReference);
                            assertNull(initial);
                            return null;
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
    void savedConcaveLooseBoundaryIsRestoredAtPreviewScale() throws Exception {
        List<AnnotationPoint> polygon = List.of(new AnnotationPoint(20, 20), new AnnotationPoint(160, 20),
                new AnnotationPoint(160, 80), new AnnotationPoint(100, 80),
                new AnnotationPoint(100, 160), new AnnotationPoint(20, 160));
        AnnotationRegions saved = new AnnotationRegions(SOURCE_CORNERS, polygon, null);
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional,
                        savedWithoutReference) -> optional ? null : initial);
        assertEquals(polygon, selector.select(preview(), Optional.of(saved)).loosePieceRegion());
    }

    @Test
    void savedLooseBoundaryAtPhotoEdgeRemainsInsideThePreview() throws Exception {
        List<AnnotationPoint> polygon = List.of(new AnnotationPoint(10, 10), new AnnotationPoint(199, 10),
                new AnnotationPoint(199, 199), new AnnotationPoint(10, 199));
        AnnotationRegions saved = new AnnotationRegions(SOURCE_CORNERS, polygon, null);
        DesktopRegionSelector selector = new DesktopRegionSelector(
                (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                    if (title.equals("Select loose-piece area")) {
                        assertTrue(initial.stream().allMatch(point -> point.x < image.getWidth()
                                && point.y < image.getHeight()));
                    }
                    return optional ? null : initial;
                });
        selector.select(preview(), Optional.of(saved));
    }

    @Test
    void savedReferenceCanBeReusedOrSkipped() throws Exception {
        AnnotationRegions saved = new AnnotationRegions(SOURCE_CORNERS, SOURCE_CORNERS, SOURCE_CORNERS);
        for (boolean skip : List.of(false, true)) {
            DesktopRegionSelector selector = new DesktopRegionSelector(
                    (image, title, instruction, autoFix, initial, optional, savedWithoutReference) -> {
                        if (title.equals("Select reference artwork")) {
                            assertFalse(savedWithoutReference);
                            assertEquals(PREVIEW_CORNERS, initial);
                            return skip ? null : initial;
                        }
                        if (title.equals("Select reference-object footprint")) {
                            assertNull(initial);
                            return null;
                        }
                        assertEquals(PREVIEW_CORNERS, initial);
                        return initial;
                    });
            AnnotationRegions result = selector.select(preview(), Optional.of(saved));
            assertEquals(skip ? null : SOURCE_CORNERS, result.referenceCorners());
            assertNull(result.referenceObjectCorners());
        }
    }

    @Test
    void cancellationStopsSelectionAtAnyStage() throws Exception {
        for (int cancelAt = 1; cancelAt <= 4; cancelAt++) {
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
