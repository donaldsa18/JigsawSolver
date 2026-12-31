package com.jigsaw.solver.image.internal.solve;

import java.nio.file.Path;

import com.jigsaw.solver.image.internal.annotation.PuzzleArtwork;
import com.jigsaw.solver.image.internal.model.AnnotationData;

public record SolveInputs(
        Path annotationDirectory, Path annotationsPath, String annotationFingerprint,
        AnnotationData.Annotations annotations, Path artifactDirectory, Path referencePath,
        PuzzleArtwork.Availability artwork) {
}
