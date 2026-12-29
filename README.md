# Jigsaw Solver

A Java 17+ project with a pure-Java matching core and an OpenCV-backed Windows command-line prototype. The core is kept free of OpenCV native dependencies so an Android app can reuse its models and ranking logic.

See [SOLVER_SPEC.md](SOLVER_SPEC.md) for the project constitution and coding standards, target workflow, requirements, architecture, validation plan, and GitHub prior art.

## Build

Install a JDK and Maven, then run:

```powershell
mvn test
mvn package
```

The CLI is packaged as `solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar`.

From Windows, `make.bat` builds the packaged CLI without running tests, and `test.bat` runs a clean, headless build, all tests, and JaCoCo coverage reports.

## CLI commands

The CLI exposes three commands: `annotate`, `solve`, and `help`. `annotate` handles the reference image and board selections, detects piece candidates, and saves the rectified workspace; `solve` uses that saved output to rank matches.

## Inspect automatic piece candidates

To create an initial machine-readable example from a photo, run:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations
```

`annotate` and `solve` finish by printing how long processing took, not counting time spent in selection windows or the file chooser.

To rerun detection without opening selection windows or changing the saved coordinates, add `-silent`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations -silent
```

Silent mode requires an existing `annotations.json` for the same photo and dimensions. It reuses the saved reference, board, and loose-piece regions, then regenerates the detection results and previews.

The first window asks you to draw a rough box around the reference artwork, then move its four numbered corner handles onto the artwork's corners. The crop is perspective-corrected. Then mark the board with a rough rectangle and move its four numbered corner handles onto the board corners. **Auto-fix corners** can snap the board edges toward nearby image gradients; inspect the proposal, undo it, or drag the handles before submitting. This is a best-effort estimate, not a guarantee. In the next window, mark a four-corner region containing all loose pieces, including pieces resting on the board, leaving some margin around them. Existing reference, board, and loose-area selections from `annotations.json` are loaded when the folder belongs to the same photo and dimensions, so you can adjust rather than redraw them. Detection runs separately outside and inside the board, using the outside estimate of typical piece size to filter the board pass. This also lets the review window show the actual board pixels instead of a gray masked area.

The output folder contains `annotations.json` with the four reference-artwork corners (and a bounding box for compatibility), board and loose-region coordinates, estimated piece size, detected source/rectified polygons and bounds, and each cutout’s filename and canonical rotation; `reference-image.jpg` is cropped to the detected printed-artwork boundaries and aligned to the output edges when all four boundaries are reliable, otherwise the perspective-corrected crop is retained; `annotations-preview.jpg` overlays the regions and detected polygons with thin, unlabeled outlines; `board-region.jpg` is the perspective-corrected board; `board-region-background-removed.png` is a best-effort GrabCut preview seeded from a context band outside the selected board corners and Lab colors similar to its table samples, with isolated foreground components smaller than about one estimated piece removed; `board-gap-outline.png` keeps removed table areas transparent, cuts out detected loose-piece candidate polygons, and draws smoothed antialiased foreground boundaries plus detected placed-piece traces clipped to opaque pixels, including openings that reach the board-crop edge (a narrow band along the crop border is left unmarked so the puzzle's solved outer edge is not highlighted); `board-piece-traces.json` contains experimental watershed traces of likely occupied piece regions plus connected internal gaps in board coordinates; `loose-pieces-rectified.jpg` shows the selected workspace, including the board; `loose-pieces-excluding-board.jpg` is a downscaled preview of the selected region in the original photo with the board masked; and `loose-pieces-background-removed.png` contains traced, smoothed piece silhouettes with transparency. Traces and gaps are not merged into loose-piece candidates and remain incomplete and noisy; watershed and background removal can split artwork details or miss real seams, so review them rather than treating them as confirmed piece boundaries. Small disconnected solved groups may also be removed if they fall below the isolated-component size threshold. Each resulting piece candidate gets its own antialiased, transparent, silhouette-oriented image under `pieces\piece-####.png`; when size and shape cues suggest a merged candidate, an OpenCV watershed pass attempts to split it into separately annotated pieces (with `-part-##` suffixes). The canonical angle aligns the piece’s principal silhouette axis; a symmetric piece may still have 180-degree ambiguity. Older annotation files containing only a reference rectangle are still loaded and converted to four initial corners. Board-area candidates can include seams from already assembled pieces. Segmentation and piece detection remain best-effort: similar colors, shadows, glare, merged pieces, or poor region selections can cause misses or false detections.

When feature-based board/reference alignment is reliable, `annotate` also writes `reference-image-board-corrected.jpg`, aligned to the board and color-corrected. After the feature-based alignment, smoothed DIS optical flow removes local distortion such as bends in the printed reference. The reference's Lab quantiles (lightness, a*, b*) are then matched to the visible foreground board pixels, which keeps the board's saturation and contrast, and a heavily blurred lightness difference follows uneven lighting. The standard `reference-image.jpg` remains unchanged.

To compare additional corrections against the robust-affine result and test stacking after the smooth spatial Lab residual, run `.\scripts\compare-reference-corrections.ps1`. It uses held-out pixels for the initial methods and for residuals fitted on top of affine plus spatial correction, including median BGR, Reinhard Lab, Lab histogram matching, global or hue-binned LCh chroma gains, a linear-RGB 3x3 matrix, and degree-2/degree-3 root-polynomial color corrections. The output folder contains `reference-sequential-comparison.jpg`, `reference-stacked-comparison.jpg`, `reference-chroma-comparison.jpg`, `reference-root-polynomial-comparison.jpg`, their metrics CSVs, and candidate PNGs. Use `-RawImage`, `-AffineImage`, `-BoardImage`, and `-OutputDirectory` to run the comparisons on another sample. The same run also tries Reinhard transfer on lightness only, with a*b* blended at 0–100%, and writes `luminance-before-after.jpg`, `luminance-all-weights.jpg`, and `luminance-metrics.csv`. It also compares color-distribution matching (BGR and Lab quantile, 3x3 covariance transfer) by saturation, black/highlight levels, and distribution gap in `saturation-metrics.csv` and `saturation-comparison-*.jpg`; per-pixel DeltaE00 alone favors muted results when the images are not sharply aligned. `score-metrics.csv` and `score-comparison.jpg` cross the color methods (including quadratic and local lightness corrections) with no extra alignment, ECC, and DIS optical flow. The combined score averages how much of the uncorrected reference's error is removed (0 = none, 100 = identical) for per-pixel DeltaE00, 8x8 tile Lab distribution gap, and whole-image distribution gap; `flow-heldout` rows fit the flow on half the tiles only.

To experiment with filling transparent holes in `board-region-background-removed.png`, run `.\scripts\compare-board-reference-gap-fill.ps1`. It compares hard reference fill, feathered boundaries, local Lab edge matching, and rejection of detached or locally inconsistent foreground. The local mismatch filter is deliberately diagnostic: it can also flag valid board pixels when alignment or color correction is imperfect. The script writes candidate PNGs, `reference-gap-fill-comparison.jpg`, and `gap-fill-metrics.csv` under `solver-cli\target\reference-gap-fill-experiments`. This remains an experiment; it does not change the production background-removal output. Use `-SampleDirectory` and `-OutputDirectory` for another annotated sample.

When a reference image is available, `annotate` then cleans the board cutout against the color-corrected reference before saving `board-region-background-removed.png`, so the gap outline and piece traces use the cleaned cutout too. It removes pixels that look more like the nearby table than like the expected artwork, drops loose pieces that are separate or joined only by narrow bridges (areas freed only by the wider of its two cuts must be at least 60% of a piece), restores strongly matching pieces, extends gaps into neighboring pixels that share their table color, trims the table rim along the photo border, and snaps outlines to image edges with a watershed. This assumes a roughly 1000-piece puzzle and adds a minute or two. If the reference cannot be aligned reliably, the GrabCut cutout is kept unchanged.

To solve from those saved candidates instead of detecting the photo again:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-annotations
```

By default, `solve` uses `reference-image-board-corrected.jpg` when `annotate` produced it, otherwise it uses `reference-image.jpg`; pass a different reference-image path or `choose` to select another. It loads `annotations.json`, the rectified workspace, and the canonical piece cutouts, then writes `matches.json` and `board-slot-matches.json` back into the annotation folder. `matches.json` keeps printed-face image matches in `suggestions` and includes the rank-1 shape-based candidate for each detected slot in `boardSlotSuggestions`; this still provides candidates when loose pieces do not yield enough artwork features. `board-slot-matches.json` contains the piece/gap rankings when board traces are present. Rankings use silhouette overlap, spill outside the gap, free-angle rotation, and reference-artwork color after feature-based board/reference alignment. Slot candidates are experimental, may reuse the same piece, and are not confirmed placements; score margins are not calibrated probabilities. If the images cannot be aligned, color is marked unavailable and the report says so. This is not yet a complete global solver. Older annotation files without individual cutouts can still be matched from their saved polygons and rectified workspace.

Related solvers cover different parts of the problem: [puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) emphasizes scanned piece silhouettes, edge compatibility, artwork matching, and user confirmation; [Alya0's solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) uses contours, edge types, and optional SIFT hints. These systems solve piece matching/assembly and do not directly establish boundaries between adjacent empty board slots.

Run `java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar help` to see the `annotate`, `solve`, and `help` commands.

The [Alya0 Jigsaw Puzzle Solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) is useful inspiration for a later stage: it separates the preprocessing/contour-finding problem from edge and image-feature matching. Its Python implementation is not used as a dependency here; this Java prototype starts with user-guided regions and its own OpenCV contour pipeline.

## Tests, coverage, and performance benchmarks

Run the full test suite and generate JaCoCo line/branch coverage reports with:

```powershell
mvn clean verify
```

The report is written to `solver-cli\target\site\jacoco\index.html`. Swing selection behavior is tested through its panels; dialog-launch tests are skipped when running without a desktop.

The optional JMH benchmarks use deterministic synthetic workspaces with 80 and 900 piece-shaped contours. Their setup checks candidate counts before timing:

```powershell
mvn -pl solver-cli -Pbenchmarks install
mvn -f solver-cli\pom.xml -Pbenchmarks exec:exec "-Dexec.executable=java" "-Dexec.args=-classpath %classpath org.openjdk.jmh.Main PieceDetectorBenchmark -wi 3 -i 5 -f 2"
mvn -f solver-cli\pom.xml -Pbenchmarks exec:exec "-Dexec.executable=java" "-Dexec.args=-classpath %classpath org.openjdk.jmh.Main LoosePieceDetectionBenchmark -wi 3 -i 5 -f 2"
```

`BoardRefinementBenchmark` and `BoardSlotMatcherBenchmark` cover the most expensive steps of `annotate` and `solve` and run the same way.

`EndToEndBenchmark` times `annotate -silent` and `solve` on a real photo with saved selections, and records a hash of every output file and each console line. Pass an earlier manifest as the last argument to fail if the output changed:

```powershell
mvn -Pbenchmarks -DskipTests package
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work before.txt
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work after.txt before.txt
```

Use the same JDK, benchmark parameters, and machine when comparing revisions; performance on synthetic images may not predict end-to-end photo-processing time. Add `-prof gc` to either JMH command to report allocation rates alongside throughput.

## Supplied sample puzzle

A reverse-image search of the partially completed puzzle identified it as Thomas Kinkade Studios' **MARVEL: Iron Man**, a 1,000-piece Schmidt puzzle (EAN 4001504599607). A matching full-image product photo is available from [Puzzle-USA](https://www.puzzle-usa.com/kinkade-marvel-iron-man-1000-pieces-schmidt); a local copy used for the sample run is in `jigsaw-output\reference-official.webp`.

## Current prototype limits

- Piece contours are found with OpenCV edge processing and geometric filters inside a user-selected region. Busy backgrounds, touching pieces, glare, shadows, and incomplete region selections can cause missed pieces or false detections.
- Image matching requires the printed side of a loose piece to be visible and an accurate reference image of the same puzzle. Back-side-only pieces cannot be matched by artwork.
- Reference extraction returns geometric candidates for review; it does not perform OCR or automatically recognize the correct candidate. Use manual selection or supply a known reference image when the automatic crop is wrong.
- Matching only reports transforms supported by at least eight geometrically consistent image features. This is a visual-feature placement suggester, not a complete jigsaw edge/shape assembly solver; photos with backs-up or occluded pieces will likely produce no suggestions.
- This milestone is a CLI, not an Android, Windows desktop, or live-camera AR app. The pure-Java core is the shared foundation for those clients.

OpenCV Java desktop bindings are provided by [OpenPnP's OpenCV package](https://github.com/openpnp/opencv). The Android app can use the official [OpenCV Android artifact](https://central.sonatype.com/artifact/org.opencv/opencv) with the same pure-Java core.
