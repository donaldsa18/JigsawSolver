package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.internal.annotation.PuzzleArtwork;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import java.nio.file.Path;

public record SolveInputs(
        Path annotationDirectory, Path annotationsPath, String annotationFingerprint,
        AnnotationData.Annotations annotations, Path artifactDirectory, Path referencePath,
        boolean referenceAlreadyAligned, PuzzleArtwork.Availability artwork) {
}
