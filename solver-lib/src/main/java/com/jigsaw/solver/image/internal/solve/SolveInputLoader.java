package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationTool;
import com.jigsaw.solver.image.internal.annotation.PuzzleArtwork;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.run.RunPublication;

/** Internal file-backed solve input adapter; not a supported client API. */
public final class SolveInputLoader {
    public SolveInputs load(Path annotationDirectory, Path referenceOverride) throws IOException {
        annotationDirectory = annotationDirectory.toAbsolutePath().normalize();
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        String annotationFingerprint = RunCache.fileFingerprint(annotationsPath);
        AnnotationData.Annotations annotations = DatasetAnnotationTool.readAnnotations(annotationsPath);
        RunCache.verifyFileUnchanged(annotationsPath, annotationFingerprint);
        if (annotations == null || annotations.formatVersion() != 1
                || annotations.artifactDirectory() == null
                || annotations.pieceCandidates() == null) {
            throw new IOException("Unsupported or incomplete annotation format: " + annotationsPath
                    + ". Create a new annotation run.");
        }
        if ("synthetic".equals(annotations.photo()) && annotations.cutStyle() == SyntheticPuzzle.CutStyle.RANDOM) {
            throw new IOException("Generated annotations must record the resolved cut style: " + annotationsPath);
        }
        annotations = normalizeSyntheticPieceRotations(annotations);
        Path artifactDirectory = RunPublication.resolveArtifactDirectory(annotationDirectory,
                annotations.artifactDirectory());
        PuzzleArtwork.Availability artwork = PuzzleArtwork.resolve(
                annotationDirectory, artifactDirectory, annotations.photo(), annotations.artworkAvailable());

        Path correctedReferencePath = artifactDirectory.resolve("reference-image-board-corrected.jpg");
        Path savedReferencePath = artifactDirectory.resolve("reference-image.jpg");
        if (Boolean.FALSE.equals(annotations.referenceAvailable())
                && (annotations.referenceImage() != null || annotations.referenceCorners() != null)) {
            throw new IOException("Annotations mark the reference unavailable but contain reference regions: "
                    + annotationsPath);
        }
        boolean referenceAvailable = annotations.referenceAvailable() != null
                ? annotations.referenceAvailable()
                : annotations.referenceImage() != null || annotations.referenceCorners() != null
                        || Files.isRegularFile(correctedReferencePath) || Files.isRegularFile(savedReferencePath);
        Path referencePath;
        if (referenceOverride != null) {
            referencePath = referenceOverride;
        } else if (referenceAvailable) {
            referencePath = Files.isRegularFile(correctedReferencePath)
                    ? correctedReferencePath
                    : savedReferencePath;
        } else {
            referencePath = null;
        }
        referencePath = referencePath == null ? null : referencePath.toAbsolutePath().normalize();
        return new SolveInputs(annotationDirectory, annotationsPath, annotationFingerprint, annotations,
                artifactDirectory, referencePath, artwork);
    }

    private static AnnotationData.Annotations normalizeSyntheticPieceRotations(
            AnnotationData.Annotations annotations) {
        if (!"synthetic".equals(annotations.photo())) {
            return annotations;
        }
        // Older synthetic runs stored the generated rotation even though their cutouts were already rotated.
        var candidates = annotations.pieceCandidates().stream().map(candidate -> candidate == null
                ? null
                : new AnnotationData.PieceCandidateAnnotation(
                        candidate.id(), candidate.bounds(), candidate.polygon(), candidate.rectifiedBounds(),
                        candidate.rectifiedPolygon(), candidate.confidence(), candidate.contourPointCount(),
                        candidate.imageFile(), 0, candidate.canonicalToWorkspace()))
                .toList();
        return new AnnotationData.Annotations(
                annotations.photo(), annotations.imageWidth(), annotations.imageHeight(), annotations.board(),
                annotations.loosePieceRegion(), annotations.referenceImage(), annotations.referenceCorners(),
                annotations.estimatedPieceSize(), candidates, annotations.formatVersion(),
                annotations.artifactDirectory(), annotations.boardTrace(), annotations.referenceAlignment(),
                annotations.artworkAvailable(), annotations.referenceAvailable(), annotations.cutStyle(),
                annotations.coordinateMetadata(), annotations.annotationAlgorithm(), annotations.annotationMethod(),
                annotations.boardAnnotationAlgorithm(), annotations.referenceObjectCorners());
    }
}
