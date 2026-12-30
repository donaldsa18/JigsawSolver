# Jigsaw Solver

A Java 17+ Maven project with a reusable OpenCV-backed image-processing library and a Windows command-line client. Java-only domain types remain free of OpenCV imports.

See [REQUIREMENTS.md](REQUIREMENTS.md) for the project constitution and coding standards, target workflow, requirements, architecture, validation plan, and GitHub prior art.

## Build

Install a JDK and Maven, then run:

```powershell
mvn test
mvn package
```

The CLI is packaged as `solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar`.

The Maven reactor has two modules: `solver-lib` owns image processing, the public `JigsawImageService` API, and the file-backed run adapter; `solver-cli` owns command parsing, desktop selection and animation adapters, the desktop OpenCV runtime, and the shaded executable. The library uses OpenCV as a provided dependency; clients supply a compatible OpenCV Java binding and native runtime.

The public library entry points remain in `com.jigsaw.solver.image`; Java-only domain types remain in `com.jigsaw.solver.core`. Implementation code lives under `com.jigsaw.solver.image.internal`:

- `solve.slot` contains the shared baseline/Lab-histogram matcher and placement fitting; `solve.zolver` and `solve.puzzlesolver` contain independent edge assemblers.
- `solve` owns shared matching inputs, results and acceptance thresholds. `model` owns saved annotation records, independent of annotation processing or a particular solver.
- `annotation`, `detection`, `board` and `reference` separate annotation orchestration, loose-piece processing, board processing and reference alignment/correction.
- `geometry` and `opencv` contain shared image/coordinate helpers; `run` owns caching, history and publication; `synthetic` implements the public synthetic-puzzle facade; `experiment` contains diagnostic experiments.

Internal types are not a supported client API. Cross-package collaborators have public visibility where Java requires it, while algorithm-local helpers remain package-private. The CLI keeps desktop selection in `cli.desktop`, native loading in `cli.runtime`, and animation in `cli.render`. Tests and benchmarks follow their subject's package; external-client tests intentionally use a separate package to check the public boundary.

Library clients can call `annotate(photo, output, selector)` with a `RegionSelector` that returns the board, loose-piece, and reference quadrilaterals in original-photo pixel coordinates, ordered top-left, top-right, bottom-right, bottom-left. The selector receives a scaled PNG preview, the original dimensions, and any saved regions; it owns the selection UI. Call `annotateSaved(photo, output)` to reuse saved selections without a selector. The former boolean-based `annotate` overload has been replaced by these methods.

Library clients can also supply a `ProcessingStage` listener alongside the existing progress-message listener. Each event starts a stage; it ends when the next stage starts or the operation returns or fails.

`solveWithoutPublishing(annotationDirectory, options)` reads the saved annotation artifacts and returns immutable typed candidates and suggestions without writing a report or animation. The existing `solve` method retains the cached, file-backed workflow and uses a `SolveRenderer` adapter; the desktop CLI discovers its renderer using Java's service-provider mechanism. A client can supply its own renderer through the `JigsawImageService` constructor. The request exposes immutable results, piece and slot geometry, image paths, coordinate spaces, and a board-to-workspace mapping when suggestions require it; it does not expose native images or internal annotation types. Renderers read the input paths during the call and must create the requested output file or fail explicitly.

The CLI also supplies an `OpenCvRuntime` service provider. Other clients can initialize native OpenCV themselves before using the library or provide their own `OpenCvRuntime`. These boundaries prepare the library for reuse, but Android bindings, native loading, and device compatibility have not yet been implemented or verified.

From Windows, `make.bat` builds the packaged CLI without running tests, and `test.bat` runs a clean, headless build, all tests, and JaCoCo coverage reports.

Maven package builds inspect the shaded JAR for Eclipse compilation-error stubs and smoke-test CLI help, adapter discovery, and native OpenCV loading. The Eclipse/VS Code Maven integration uses `target-ide` for IDE build outputs, separate from Maven's `target`; refresh the imported Maven projects or run **Java: Clean Java Language Server Workspace** after updating this configuration. Then run `mvn clean package` once to discard old classes left in `target` by the IDE or by the module reorganization. Maven clean removes the build output directories.

## CLI commands

The CLI provides `annotate`, `solve`, `evaluate`, and `generate`, plus help. `annotate` detects piece candidates, `solve` ranks matches, `evaluate` compares algorithms against reviewed placements, and `generate` creates a synthetic puzzle.

Both processing commands reuse their latest results when the compiled library and its dependencies, relevant inputs and options, and generated outputs are unchanged. Cache metadata lives in the existing JSON reports; older reports are processed once before they can be reused. A cache hit does not create another run. Interactive annotation still asks for regions so changes can be detected; use `-silent` to reuse saved selections without the dialogs.

Add `-force` to either command to run it again, for example `annotate photo.jpg puzzle-data -silent -force` or `solve puzzle-data -force`. Fingerprints cover input file contents, selected regions, annotation artifacts, solve options, compiled code, and the Java/OS runtime identity; changes to external native codecs or system configuration may not be detected, so use `-force` after such changes. Fingerprinting large files can still take time.

## Inspect automatic piece candidates

To create an initial machine-readable example from a photo, run:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations
```

`annotate` and `solve` print each processing stage as it starts and its duration when it finishes. The processing total excludes interactive region selection (including its preview preparation); that time is reported separately. Reference-file chooser time is also excluded. Cached runs show only the stages actually performed, and failed stages are labeled as failures.

To rerun detection without opening selection windows or changing the saved coordinates, add `-silent`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations -silent
```

Silent mode requires an existing `annotations.json` for the same photo and dimensions. It reuses the saved reference choice, board, and loose-piece regions, then regenerates the detection results and previews.

Annotation publishes `annotations.json`; solving publishes `matches.json`. Board traces are in `annotations.json` under `boardTrace`, and ranked matches are in `matches.json` under `boardSlotReport`. Each report names its current run's files under `runs`. Complete per-run report snapshots are stored under `history\annotations` or `history\matches`; `report` points to the current snapshot and `previousRuns` is a compact index whose entries have their own `report` paths. Consumers that previously read full results from `previousRuns` must follow those paths. Existing embedded history is migrated when the next run is published; its contents and existing run artifacts are preserved. A solve report also records the annotation run it used.

New annotation run directory names contain a UTC timestamp to the second followed by the Maven version, build-time Git commit, and a fingerprint of the running JAR or library classes. A numeric suffix distinguishes annotations created in the same second with the same build. New solve run names start with the associated annotation's timestamp to the second, followed by the current build identifiers and a unique suffix for each solve. If an older annotation run has no recognizable timestamp, the solve uses its own timestamp and reports that fallback. The fingerprint distinguishes different builds of the same commit, including builds with uncommitted changes. Building the library requires a Git checkout to record the commit; existing run directories remain valid.

Runs are written to a temporary directory and their JSON is replaced atomically only after all images or animation finish. A failed run leaves the previous published results intact. Atomic moves must be supported by the output filesystem. Previous-format annotations are not supported; annotate into a new folder. Images described below live in the run folder named by `artifactDirectory`, rather than directly in the output folder.

The first window lets you select the reference artwork or choose **Skip reference**. If selecting it, draw a rough box, then move its four numbered corner handles onto the artwork's corners. The crop is perspective-corrected. Then mark the board with a rough rectangle and move its four numbered corner handles onto the board corners. **Auto-fix corners** can snap the board edges toward nearby image gradients; inspect the proposal, undo it, or drag the handles before submitting. This is a best-effort estimate, not a guarantee. In the next window, mark a four-corner region containing all loose pieces, including pieces resting on the board, leaving some margin around them. Existing reference, board, and loose-area selections from `annotations.json` are loaded when the folder belongs to the same photo and dimensions, so you can adjust rather than redraw them. Detection runs separately outside and inside the board, using the outside estimate of typical piece size to filter the board pass. This also lets the review window show the actual board pixels instead of a gray masked area.

Every new `annotations.json` records `referenceAvailable` as `true` or `false`. A reference image and its coordinates are present only when selected. This is separate from artwork scoring: a white generated puzzle has a reference image but disables artwork scoring. Older annotations without the field infer availability from saved regions and artifacts; silent reannotation still requires saved reference coordinates unless the annotation explicitly records `false`.

`annotations.json` contains board and loose-region coordinates, estimated piece size, detected source/rectified polygons and bounds, each cutout’s filename and canonical rotation, and, when selected, the four reference-artwork corners (and a bounding box for compatibility); when present, `reference-image.jpg` is cropped to the detected printed-artwork boundaries and aligned to the output edges when all four boundaries are reliable, otherwise the perspective-corrected crop is retained; `annotations-preview.jpg` overlays the regions and detected polygons with thin, unlabeled outlines; `board-region.jpg` is the perspective-corrected board; `board-region-background-removed.png` is a best-effort GrabCut preview seeded from a context band outside the selected board corners and Lab colors similar to its table samples, with isolated foreground components smaller than about one estimated piece removed; `board-gap-outline.png` keeps removed table areas transparent, cuts out only those loose-piece candidates on the board that do not match the color-corrected reference at that spot (stray pieces rather than placed ones; none are cut without a reliable reference), and draws smoothed antialiased foreground boundaries, including openings that reach the board-crop edge (a narrow band along the crop border is left unmarked so the puzzle's solved outer edge is not highlighted), plus the seams between placed pieces (the piece grid is counted from the seam lines, assuming a board cropped to the puzzle's edges and roughly square pieces, up to about 2000 pieces; each seam follows the visible groove, or a standard tab shape where the groove is faint, so some seams are guesses; a seam that would run alongside a gap edge is left out so each edge is drawn once). `annotate` also prints the puzzle's piece count, how many pieces are placed (grid cells mostly covered by puzzle) and how many remain, and stores these under `boardTrace.progress` in `annotations.json`; `boardTrace` also contains experimental watershed traces of likely occupied piece regions plus connected internal gaps in board coordinates; `loose-pieces-rectified.jpg` shows the selected workspace, including the board; `loose-pieces-excluding-board.jpg` is a downscaled preview of the selected region in the original photo with the board masked; and `loose-pieces-background-removed.png` contains traced, smoothed piece silhouettes with transparency. Traces and gaps are not merged into loose-piece candidates and remain incomplete and noisy; watershed and background removal can split artwork details or miss real seams, so review them rather than treating them as confirmed piece boundaries. Small disconnected solved groups may also be removed if they fall below the isolated-component size threshold. Each resulting piece candidate gets its own antialiased, transparent, silhouette-oriented image under `pieces\piece-####.png`; when size and shape cues suggest a merged candidate, an OpenCV watershed pass attempts to split it into separately annotated pieces (with `-part-##` suffixes). The canonical angle aligns the piece’s principal silhouette axis; a symmetric piece may still have 180-degree ambiguity. The previous annotation format is not supported; create a new annotation folder. Board-area candidates can include seams from already assembled pieces. Segmentation and piece detection remain best-effort: similar colors, shadows, glare, merged pieces, or poor region selections can cause misses or false detections.

When a grid is detected, `board-gap-outline.png` also shows translucent red dotted lines over transparent areas. These shared grid guides are approximate, not detected piece boundaries, and do not count as occupied pixels when solving.

When feature-based board/reference alignment is reliable, `annotate` also writes `reference-image-board-corrected.jpg`, aligned to the board and color-corrected. After the feature-based alignment, smoothed DIS optical flow removes local distortion such as bends in the printed reference. The reference's Lab quantiles (lightness, a*, b*) are then matched to the visible foreground board pixels, which keeps the board's saturation and contrast, and a heavily blurred lightness difference follows uneven lighting. The standard `reference-image.jpg` remains unchanged. Annotation records fingerprints of the aligned reference and board; solve reuses their alignment only when both still match. Older or modified artifacts without verifiable alignment are registered again, with a notice.

To compare additional corrections against the robust-affine result and test stacking after the smooth spatial Lab residual, run `.\scripts\compare-reference-corrections.ps1`. It uses held-out pixels for the initial methods and for residuals fitted on top of affine plus spatial correction, including median BGR, Reinhard Lab, Lab histogram matching, global or hue-binned LCh chroma gains, a linear-RGB 3x3 matrix, and degree-2/degree-3 root-polynomial color corrections. The output folder contains `reference-sequential-comparison.jpg`, `reference-stacked-comparison.jpg`, `reference-chroma-comparison.jpg`, `reference-root-polynomial-comparison.jpg`, their metrics CSVs, and candidate PNGs. Use `-RawImage`, `-AffineImage`, `-BoardImage`, and `-OutputDirectory` to run the comparisons on another sample. The same run also tries Reinhard transfer on lightness only, with a*b* blended at 0–100%, and writes `luminance-before-after.jpg`, `luminance-all-weights.jpg`, and `luminance-metrics.csv`. It also compares color-distribution matching (BGR and Lab quantile, 3x3 covariance transfer) by saturation, black/highlight levels, and distribution gap in `saturation-metrics.csv` and `saturation-comparison-*.jpg`; per-pixel DeltaE00 alone favors muted results when the images are not sharply aligned. `score-metrics.csv` and `score-comparison.jpg` cross the color methods (including quadratic and local lightness corrections) with no extra alignment, ECC, and DIS optical flow. The combined score averages how much of the uncorrected reference's error is removed (0 = none, 100 = identical) for per-pixel DeltaE00, 8x8 tile Lab distribution gap, and whole-image distribution gap; `flow-heldout` rows fit the flow on half the tiles only.

To experiment with filling transparent holes in `board-region-background-removed.png`, run `.\scripts\compare-board-reference-gap-fill.ps1`. It compares hard reference fill, feathered boundaries, local Lab edge matching, and rejection of detached or locally inconsistent foreground. The local mismatch filter is deliberately diagnostic: it can also flag valid board pixels when alignment or color correction is imperfect. The script writes candidate PNGs, `reference-gap-fill-comparison.jpg`, and `gap-fill-metrics.csv` under `solver-cli\target\reference-gap-fill-experiments`. This remains an experiment; it does not change the production background-removal output. Use `-SampleDirectory` and `-OutputDirectory` for another annotated sample.

When a reference image is available, `annotate` then cleans the board cutout against the color-corrected reference before saving `board-region-background-removed.png`, so the gap outline and piece traces use the cleaned cutout too. It removes pixels that look more like the nearby table than like the expected artwork, drops loose pieces that are separate or joined only by narrow bridges (areas freed only by the wider of its two cuts must be at least 60% of a piece), restores strongly matching pieces, extends gaps into neighboring pixels that share their table color, trims the table rim along the photo border, and snaps outlines to image edges with a watershed. Its scale comes from the detected loose-piece dimensions transformed to the board, rather than a fixed piece count. The printed equivalent count is only an approximate scale, not a confirmed puzzle count: bounding boxes include tabs, and merged pieces, shadows, or perspective errors can distort the estimate. Review the cutout. If the estimate is missing or unusable, the original GrabCut cutout is retained, but reference correction is still attempted. If the reference cannot be aligned reliably, the original cutout and reference are retained. Refinement can add a minute or two.

Loose-piece slicing detects whether warm pixels dominate the selected area outside the board before using its warm-table-specific algorithm; it also requires sufficiently large estimated pieces. Otherwise it reports that it is using the threshold detector instead. Neither method handles all table and piece colors: similar colors, shadows, a crowded selection, or warm artwork can mislead detection. Include exposed table around the pieces and review `annotations-preview.jpg` and the exported cutouts; the threshold fallback is also heuristic.

The threshold detector retains at most 1,500 candidates per board or outside-board pass and reports any omitted candidates. Per-piece matching and slicing use half the logical processors (at least four where available, at most 14) to bound native-memory pressure. There is no application-imposed maximum photo size; available memory and decoder limits still apply.

To solve from those saved candidates instead of detecting the photo again:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-annotations
```

Without a reference, solving uses shape only and reports that artwork scoring is unavailable. You can provide a reference path at solve time without changing the saved annotation. If the annotation says a reference is available but its file is missing, solving fails unless an explicit reference is supplied. For library callers, `AnnotationRegions.referenceCorners()` may be null; `SolveData.referenceImage()` is null and its reference dimensions are zero when no reference was used.

The provisional, uncalibrated abstention defaults are a minimum score of `0.55` and a minimum top-versus-runner-up slot margin of `0.01`. Override them with `-min-score <0..1>` and `-min-margin <0..1>`. A slot with no runner-up is checked against the score threshold only. `matches.json` contains `boardSlotReport`, which retains all ranked candidates and marks threshold-qualified candidates with `eligible`; only eligible candidates can be globally assigned or used as placement-fit fallbacks. These heuristic cutoffs are configurable, not probabilities, and should be recalibrated against reviewed placement outcomes before being treated as accuracy guarantees.

The default `-algorithm baseline` retains the existing pixel-based artwork score. To try the experimental 3D Lab histogram/Bhattacharyya artwork score instead, use `solve jigsaw-annotations -algorithm lab-histogram`. Both use the same segmentation, silhouette scoring, rotation search, assignment, and placement refinement. Histogram matching compares color distributions, not spatial texture, and requires a reliably aligned reference for artwork evidence. Flipped pieces still have unknown artwork. The selected algorithm is recorded in the solve report and included in cache fingerprints; the provisional thresholds have not been calibrated separately for the histogram score.

For an entirely unstarted rectangular puzzle, `solve puzzle-data -algorithm zolver` uses an experimental Java adaptation of [Zolver](https://github.com/Kawaboongawa/Zolver): classify four edges per piece, assemble the border first, and prefer empty cells with more placed neighbors using edge shape, length, and available edge colors. This is an adaptation, not a line-for-line port: it uses the saved grid and cutouts, a different corner detector and edge scoring, and reports an error instead of Zolver's fallback when no compatible placement is found. Zolver is MIT-licensed; its license is included in the library.

This algorithm requires a saved grid, an empty board foreground mask, and every piece as a transparent cutout. It does not support partially assembled boards or face-down pieces. The assembly's global orientation is arbitrary. It ignores `-min-score`, `-min-margin`, and flip options; its scores are uncalibrated edge similarities, not probabilities. Only selected placements are reported; the anchor's unmeasured score and unmeasured shape-overlap, outside-slot and margin fields are `null` in JSON and `NaN` in the Java API. Corner detection, greedy placement, and symmetric or similar edges can produce errors or prevent a solution; real-photo accuracy has not been established. Large puzzles with blank or repetitive artwork may produce mostly incorrect placements even when assembly completes. The default MP4 animation can be very long for large puzzles.

For **unstarted or partially assembled** rectangular puzzles, use the Java port of Joe Zeimen's C++ **PuzzleSolver**:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-generated -algorithm puzzlesolver
```

This separate algorithm normalizes contour edges, compares each contour point with its nearest point on the reversed candidate edge, and greedily merges rotating disjoint-set clusters in increasing edge-cost order. A spatial index accelerates the original directional distance without resampling contours. Existing pieces form one fixed cluster, including disconnected islands; only loose pieces become suggestions. Anchors are reconstructed from the saved foreground and grid, so older generated partial puzzles with no placed-piece traces work without consulting ground truth. Hidden seams between fixed pieces are not scored. Photo cutouts are scaled using the saved board/workspace piece-size estimates.

The port adapts upstream corner extraction to scale-aware Harris features and a maximum-area corner quadrilateral, because the original exact-four quality search can fail on tied raster responses. Flat edges must also be nearly collinear: the original `1.3` arc/chord test alone misclassifies shallow generated tabs. Rejected joins never mutate clusters; joins reject occupied-cell collisions, incompatible incidental edge types, and layouts that cannot fit the saved grid. Missing cutouts, inconsistent placed counts, ambiguous occupied cells, or having no grid-fitting cluster produce an error rather than a forced solution. The original scan-directory loader and image-viewer frontend are not included; this algorithm uses existing annotation artifacts. Its MIT license is bundled with the library.

When greedy merging exhausts the candidate pairs with multiple clusters remaining, PuzzleSolver publishes a **PARTIAL** report and animation instead of discarding all progress. It selects the cluster containing the fixed board pieces for a started puzzle, or the largest grid-fitting cluster for an unstarted puzzle. Only that cluster's loose pieces become suggestions, retaining their accepted-merge order; the other pieces stay unresolved. An unstarted partial cluster's board pose is provisional, and disconnected clusters are not assigned invented relative positions. `boardSlotReport.assembly` contains `complete`, `clustersRemaining`, `assembledPieces` (including existing fixed pieces), `totalPieces`, and `unresolvedPieceIds`. Console output, cached-result warnings, and GIF/MP4 headers identify partial results. Library callers can inspect `SolveData.assembly()`; it is null for algorithms that do not publish assembly metadata. A valid partial result exits normally; invalid inputs still fail.

Three additional experimental contour assemblers can be selected with `-algorithm best-buddy`,
`-algorithm loop-constraints`, or `-algorithm genetic`. They are original adaptations of ideas from
[Paikin and Tal](https://www.cv-foundation.org/openaccess/content_cvpr_2015/papers/Paikin_Solving_Multiple_Square_2015_CVPR_paper.pdf),
[Son et al.](https://faculty.cc.gatech.edu/~hays/papers/puzzle_eccv14.pdf), and
[Sholomon et al.](https://arxiv.org/abs/1711.06769), respectively, not reproductions of the published
square-piece solvers:

- `best-buddy` prioritizes mutually closest contour edges when growing an assembly.
- `loop-constraints` uses bounded lookahead and scores closed 2-by-2 cycles of observed edges.
- `genetic` evolves a deterministic, bounded population, favoring adjacencies shared by parent assemblies.

For example:

```bat
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-generated -algorithm best-buddy -gif
```

These approaches share PuzzleSolver's extracted contours and fixed board anchors, use shape rather than
artwork, and require every remaining piece and a saved rectangular grid. They support unstarted and
partially assembled boards; fixed pieces never move. An unstarted assembly's global orientation is
arbitrary. If no further legal placement is found, the result and animation are marked **PARTIAL** and
list unresolved pieces; the cluster count treats each unplaced piece as a separate singleton. If no
piece can be fitted, the solver reports an error. These are heuristics, not accuracy guarantees;
lookahead and population searches can be expensive on large puzzles.

PuzzleSolver ignores reference artwork, face-down matching, and slot score/margin options. Scores are uncalibrated relative edge similarities; overlap, outside-slot, and margin measurements remain `null`. Suggestions and animation follow each loose piece's first participation in an accepted cluster merge, at its final coordinates and orientation. An unstarted puzzle's global orientation is arbitrary. Edge-pair computation reports counts and percentage, and assembly reports remaining clusters; pair count and memory grow quadratically with piece count. This remains an experimental greedy heuristic: even small puzzles can fail, and large puzzles or similar edges can produce incorrect placements. The separate oracle slot-matcher benchmark remains limited to baseline and Lab histogram.

To compare the two slot matchers against independently reviewed placements without publishing a solve, create a JSON file for the current annotation run:

```json
{"annotationArtifacts":"runs/annotation-example","placements":[{"slotId":"slot-0001","pieceId":"piece-0001"}]}
```

Copy `artifactDirectory` from `annotations.json` into `annotationArtifacts`. Run `java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate solve jigsaw-annotations reviewed-placements.json` (optionally append a reference image path, `-no-flip`, `-min-score`, or `-min-margin` as in `solve`). Each slot and piece may occur only once; labels must refer to the current run's slot and piece IDs. A reviewed subset is allowed. The command reports top-1/top-3 candidate accuracy, correct final assignments, assignment coverage, and elapsed time for each algorithm. Rankings include ineligible candidates; assignment metrics use the refined suggestions. Unlabeled slots are excluded. Both runs use the same verified saved inputs, but timings include startup and are not a controlled benchmark.

Library clients can also compare algorithms on the same saved annotation inputs without publishing a solve using `JigsawImageService.compareAlgorithms`.

### Generated synthetic puzzle benchmark

Generate paired shape-only and artwork puzzles using the same piece count and seed:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle white-puzzle -white -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle art-puzzle -image path\to\high-res.png -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle met-puzzle -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle unstarted -white -pieces 9 -completion 0 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle quarter-done -white -pieces 9 -completion 25 -seed 42
```

Without `-white` or `-image`, the CLI contacts [The Metropolitan Museum of Art Collection API](https://metmuseum.github.io/) and downloads a public-domain highlighted painting. No puzzle photo or other local image is uploaded. The selected artwork and its source are printed; the original JPEG and its title, artist, credit, object ID, and URLs are saved in the annotation run as `source-artwork.jpg` and `artwork-source.json`. Supply the saved JPEG with `-image` to reproduce the artwork without network access. The seed determines selection from the current search results, but the museum's collection and ordering can change. If the service is unavailable or no suitable image is found, generation fails; use `-image` or `-white` for offline generation. Only HTTPS Met image hosts are accepted, and downloads and image dimensions are bounded.

`-pieces` requests an approximate piece count (default: 1000). The generator uses a near-square grid with at least the requested count: rows are the square root rounded down (minimum 2), and columns are rounded up to fit (minimum 2). For example, 1000 produces a 31×33 grid with 1023 pieces. The CLI prints the actual dimensions and count. Larger puzzles require more time, memory, and disk space; image dimensions and available resources impose practical limits. If omitted, the random seed is printed and saved so a run can be reproduced. Use a new directory or an existing generated-puzzle directory; other existing directories are not overwritten. Image mode center-crops to the board aspect ratio and downsamples the source; the cropped image must be at least `64 * columns` by `64 * rows` pixels. The source image is not modified.

`-completion` accepts an integer percentage from 0 to 100. The number of placed pieces is the percentage of the total rounded to the nearest whole piece (halves round up); the CLI prints the actual count. The border is placed first; if the requested count is too small to complete it, only part of the border is placed. Once the border is complete, interior pieces grow into a seeded, connected shape. Without this option, approximately half the pieces are placed in the same way.

The output uses the same layout as `annotate`: `annotations.json` points to a timestamped annotation run under `runs`, and its snapshot is under `history\annotations`. The run contains the solve artifacts, transparent rotated PNGs in `pieces` when pieces remain, and the benchmark's `reference.png`, `board.png`, `workspace.png`, and `ground-truth.json`. It also includes `board-region-background-removed.png`, with transparent gaps derived from the exact generated piece masks rather than photo segmentation. Ground truth records the seed, mode, requested completion percentage (or null for the default), slot outlines, piece IDs, workspace coordinates, and rotations. Annotations record whether artwork is available; both normal solving and the benchmark disable artwork scoring for white puzzles. Older generated puzzles read their mode from ground truth if that annotation field is absent; restore the ground-truth file or regenerate if it is missing. Large workspaces are downscaled in the solve artifacts to the solver's rectification size; the benchmark images retain their original resolution. Pass the output directory directly to `solve`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve white-puzzle
```

Run `generate` again on the same generated-puzzle directory to create a new run with different options or a newer build. Earlier runs and their report history are preserved. Any existing `matches.json` still describes the previous solve; run `solve` again to update it for the new puzzle.

For an older generated puzzle, rerun `solve` with `-force` to regenerate its animation with corrected piece orientations; the saved annotations and ground truth are preserved.

The same seed, dimensions, completion setting, and cut style produce identical geometry, loose-piece selection,
IDs, workspace arrangement, and orientations regardless of artwork. Use `-cut` to select the cut algorithm:

- `random` (default): seeded selection among the three solver-compatible styles below.
- `classic`: varied cubic-Bezier tabs with narrow necks, rounded heads, and curved shoulders.
- `jittered-grid`: Bezier tabs on a perturbed grid, varying piece bodies and corner positions as well as tabs.
- `rounded`: the original square grid with simple circular protrusions and recesses, for legacy fixtures.

For example:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate scene classic-puzzle -white -pieces 36 -seed 42 -cut classic
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle varied-puzzle -white -pieces 36 -seed 42 -cut jittered-grid
```

Generation prints and saves the resolved `cutStyle` in annotations and ground truth.
Older saved puzzles without cut metadata are treated as `rounded`; their geometry is not
modified. Regenerate to obtain new shapes. These are conventional-jigsaw-inspired cuts, not replicas of a
manufacturer's cutting dies or a physical cutting simulation.

The Bezier control-point geometry adapts the CC0 cutting portion of
[Draradech/jigsaw](https://github.com/Draradech/jigsaw); its browser save function is not used.

Compare the actual solve pipeline against the current generated ground truth:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate solve white-puzzle -repeat 3
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate solve white-puzzle -algorithm genetic -json
```

By default this runs every applicable solver once for warmup and once for measurement. `-repeat` sets
the number of measured runs (1–10); `-algorithm` selects one solver, and `-json` emits a machine-readable
report. Each solver uses the same verified annotation run. Failures are reported per solver and give
the command a nonzero exit status; unsupported combinations are identified separately. No solve report
or animation is published.

The report counts suggestions, correct grid positions, and correct poses (position and rotation within
10 degrees), all against the total loose pieces. It also reports correct unordered loose-piece neighbor
pairs, both among suggested pairs and against all expected pairs; this neighbor metric does not check
edge orientation. For an unstarted puzzle only, the evaluator chooses one whole-assembly rotation and
translation that maximizes position matches, breaking ties by pose matches. This accommodates an
arbitrarily oriented or positioned partial cluster; a single-piece result can therefore score one
correct pose without establishing its true board location. Started puzzles use the fixed board coordinates.
Unresolved pieces count against accuracy and coverage. Timing is the median measured in-process solve
computation, including image loading and feature extraction, but excluding warmup, input fingerprinting,
publication, and animation. Repetitions with different suggestions are flagged; timings are not JMH
measurements.

Slot matchers require an existing board edge and only suggest currently adjacent placements, so their
coverage is not a full-assembly result. Zolver supports only unstarted puzzles. On artwork puzzles the
slot matchers can use the generated aligned reference and Zolver can use edge color, whereas the other
assemblers use shape only; this is not an equal-information comparison. These generated examples bypass
real-photo detection and use simple synthetic cut shapes. Compare several sizes, seeds, completion levels
and artworks, then validate on independently annotated real puzzles before removing an algorithm.

Library clients can use `SyntheticPuzzle.evaluate` with either algorithm when there is at least one loose piece. White mode explicitly disables artwork scoring; image mode uses the known aligned reference. It reports top-1/top-3 ranking accuracy, correct global assignments, assignment coverage, mean rotation error for correctly top-ranked pieces, and matcher time. Rankings include ineligible candidates; assignment uses the default provisional thresholds, without flips or placement refinement. Symmetric shapes can make rotation labels ambiguous.

The baseline and histogram solvers only suggest placements adjacent to an already-assembled boundary. For a generated unstarted puzzle, try `solve unstarted -algorithm zolver` or `solve unstarted -algorithm puzzlesolver`; PuzzleSolver also supports partial boards. A fully completed generated puzzle has no loose pieces to solve.

**This is an oracle piece-to-known-slot matcher benchmark**, not a full puzzle assembler or an end-to-end photo test: it bypasses detection, segmentation, alignment, and placement refinement. The clean reference, exact outlines, limited simple shapes, and rotated cutouts make it optimistic. Use held-out seeds and independently reviewed real puzzles before concluding an algorithm is better; timing is not a controlled performance measurement.

### Generated scenes for annotation

Use `generate scene` to additionally create `scene.png` and `scene-ground-truth.json` in the generated run. The scene uses a bundled CC0 wood photograph, a printed reference, partially assembled pieces, rotated loose pieces, simulated cardboard edges, soft shadows and one shared perspective transform for the whole table plane. Ground truth contains photo-space board, reference and workspace corners and placed and loose-piece top-face polygons, plus their unwarped plane coordinates and the 3-by-3 `planeToPhoto` homography. Pixel points are rounded after projection; shadows and simulated thickness are not part of the ground-truth polygons. This is separate from the existing solve-ready artifacts.

For a repeatable, noninteractive annotation benchmark:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate scene scene-puzzle -image path\to\art.png -pieces 16 -completion 50 -seed 42
$run = (Get-Content scene-puzzle\annotations.json -Raw | ConvertFrom-Json).artifactDirectory
$truth = Join-Path scene-puzzle "$run\scene-ground-truth.json"
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate-scene $truth scene-annotation
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate scene $truth scene-annotation\annotations.json
```

`annotate-scene` supplies the exact generated regions to the normal annotation pipeline; it does **not** evaluate automatic region selection. Alternatively, annotate `scene.png` normally into a separate directory and evaluate its `annotations.json` against the ground truth. Evaluation checks the photo fingerprint, greedily pairs source-photo loose-piece polygons at intersection-over-union (IoU) >= 0.5, and reports matched counts, precision, recall, mean matched IoU and mean board-corner error in pixels. Undefined ratios are reported as `n/a`. The matching is greedy, not an optimal assignment; board-corner error is necessarily zero when using `annotate-scene`.

The previous forms `generate <output> [-scene]`, `evaluate <annotation-folder> ...`, and `evaluate-scene ...` remain supported. To use a legacy output or annotation folder literally named `scene`, `puzzle`, or `solve`, use a path such as `.\scene`, or put `--` before the path (for example, `evaluate -- scene labels.json reference.png`). Without an explicit output after `generate scene` or `generate puzzle`, the name is treated as the legacy output directory for compatibility. `generate puzzle` rejects `-scene`; use `generate scene` instead.

These are stylized scenes, not photorealistic or validated substitutes for real photos: they use one table texture and camera transform, simple piece shapes and lighting, and no glare or occlusions. Results measure this fixture only. Table texture: [Wood Table by Dimitrios Savva, Poly Haven](https://polyhaven.com/a/wood_table), [CC0](https://polyhaven.com/license).

By default, `solve` uses `reference-image-board-corrected.jpg` when `annotate` produced it, otherwise it uses `reference-image.jpg`; pass a different reference-image path or `choose` to select another. It loads `annotations.json`, the rectified workspace, and the canonical piece cutouts, then writes `matches.json` back into the annotation folder. `matches.json` includes the selected candidates in `boardSlotSuggestions`; the former artwork-feature `suggestions` and `piecesWithoutVisualMatch` fields are no longer produced. The `boardSlotReport` object contains the piece/gap rankings when board traces are present. Rankings use silhouette overlap, spill outside the gap, free-angle rotation, and available aligned reference-artwork color. Ranked alternatives may reuse the same piece; selected suggestions do not. Connected gaps are split into saved grid cells, and only cells adjacent to the detected completed-puzzle boundary are ranked. Each selected piece is fitted near its cell and must touch that original boundary while allowing at most 1% silhouette overlap with occupied pixels at the analysis resolution. Earlier suggestions do not count as completed edges. When a fit fails, remaining eligible shortlisted pairs are reassigned, including pieces released by another failed slot. Successful placements remain fixed, so the resulting set is not necessarily the global optimum under all geometric conflicts. Large grids use a coarse rotation search to shortlist candidates before the full search. The saved grid and `board-gap-outline.png` are required; if either is missing, matching is skipped and the report explains why. The outline is an approximate foreground mask and may include stray pieces, especially without reliable reference alignment. These are experimental, unconfirmed placements based on approximate segmentation and grid positions, not a guarantee of zero overlap or correct matches; score margins are not calibrated probabilities. If the images cannot be aligned, color is marked unavailable and the report says so. This is not yet a complete global solver. Annotations in the previous format are not supported.

By default, the solver also tries each silhouette flipped horizontally before rotation, as a possible face-down piece. Add `-no-flip` to `solve` to disable these candidates when all pieces are face up; it can also be combined with `-gif` and a reference-image path. Flipped matches use shape only: their visible backs are not compared to the reference, and when reference color is available the unknown artwork gets a neutral contribution to the score. Reports mark these suggestions with `flipped: true` and a null `colorSimilarity`. Trying flips for every piece can produce false matches; the hidden artwork cannot be recovered from the photograph.

`solve` also writes `solve-suggestions.mp4`, showing the globally assigned board-slot suggestions within the rectified workspace image at 15 frames per second and up to 1080p. The video shows the workspace alongside an uncluttered close-up of the original slot, the placed piece, and a light outline. OpenCV needs an MP4-capable video backend and MPEG-4 (`mp4v`) encoder on the host; if unavailable, the command reports an error. Add `-gif` after the annotation folder (and optional reference path or `choose`) to produce `solve-suggestions.gif` instead. In the overview, each source piece and its suggested gap gain matching colored outlines and a connecting line; the outlines and line remain visible afterward. Flipped suggestions are marked `FLIP` and show the observed back mirrored; their actual front artwork is unknown. Photo pieces are sized using the estimated board-piece size (or the detected grid pitch), not the size of the gap; unusually large candidates are capped based on their rotated silhouette. Generated piece cutouts use the same known pixel scale as their board, without this size cap. Full-size pieces that fail the overlap check are omitted rather than shrunk to make them fit. If neither size estimate is available for a photo, its displayed workspace size is preserved and the CLI reports this fallback. The selected loose-piece region must include the suggested board locations. These are unconfirmed guesses, not necessarily correct placements. If there are no board-slot suggestions, the animation says so instead. The overview uses an inpainted approximation of the workspace behind moved pieces.

MP4 and GIF animations show the initial workspace followed by one completed placement per frame, without intermediate movement. Every placement is included, with no frame or duration cap; a 1,023-piece solve produces 1,024 frames (about 68 seconds). GIF delays approximate the same 15 FPS pace. Rendering reports completed and total frames, percentage, and average rendering FPS.

Videos and `boardSlotSuggestions` preserve the solver's selected-placement order. Zolver uses its final assembly order, excluding undone attempts. Baseline and Lab histogram use successful placement-fitting order, including later reassignment rounds; if fitting is unavailable, they retain the matcher's confidence-ranked order. Their global assignment is computed jointly, not as a sequence of physical moves. Candidate rankings in `boardSlotReport.matches` retain their existing order.

The video displays the selected algorithm and the current suggestion's match score from 0 to 1. The score is a ranking score, not a probability, and it is not recomputed after the placement is refined.

Related solvers cover different parts of the problem: [puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) emphasizes scanned piece silhouettes, edge compatibility, artwork matching, and user confirmation; [Alya0's solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) uses contours, edge types, and optional SIFT hints. These systems solve piece matching/assembly and do not directly establish boundaries between adjacent empty board slots.

Run `java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar help` to see all commands.

The [Alya0 Jigsaw Puzzle Solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) is useful inspiration for a later stage: it separates the preprocessing/contour-finding problem from edge and image-feature matching. Its Python implementation is not used as a dependency here; this Java prototype starts with user-guided regions and its own OpenCV contour pipeline.

## Tests, coverage, and performance benchmarks

Run the full test suite and generate JaCoCo line/branch coverage reports with:

```powershell
mvn clean verify
```

The image-library coverage report is written to `solver-lib\target\site\jacoco\index.html`; the CLI report is in `solver-cli\target\site\jacoco\index.html`. Swing selection behavior is tested through its panels; dialog-launch tests are skipped when running without a desktop.

The optional JMH benchmarks use deterministic synthetic workspaces with 80 and 900 piece-shaped contours. Their setup checks candidate counts before timing:

```powershell
mvn -pl solver-lib -am -Pbenchmarks install
mvn -f solver-lib\pom.xml -Pbenchmarks exec:exec "-Dexec.executable=java" "-Dexec.args=-classpath %classpath org.openjdk.jmh.Main PieceDetectorBenchmark -wi 3 -i 5 -f 2"
mvn -f solver-lib\pom.xml -Pbenchmarks exec:exec "-Dexec.executable=java" "-Dexec.args=-classpath %classpath org.openjdk.jmh.Main LoosePieceDetectionBenchmark -wi 3 -i 5 -f 2"
```

`BoardRefinementBenchmark`, `BoardSlotMatcherBenchmark`, and `FillHolesBenchmark` cover image-library operations and run the same way.
`FillHolesBenchmark` compares the original and optimized contour drawing on synthetic masks with 100 and 900 holes.

`EndToEndBenchmark` times `annotate -silent` and `solve` on a real photo with saved selections, and records a hash of every output file and each console line. For MP4 output it hashes only the decoded last frame. Pass an earlier manifest as the last argument to fail if the output changed:

The saved annotations must use the current format. The consolidated JSON and run folders intentionally differ from the old output format, so create a new baseline after upgrading.

```powershell
mvn -Pbenchmarks -DskipTests package
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work before.txt
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work after.txt before.txt
```

Use the same JDK, benchmark parameters, and machine when comparing revisions; performance on synthetic images may not predict end-to-end photo-processing time. Add `-prof gc` to either JMH command to report allocation rates alongside throughput.

Optimizations tried and not adopted (measured with `EndToEndBenchmark` on one real photo, 14-core/28-thread machine):

- 28 per-piece workers: slicing improved slightly over 14, but slot matching took about 60% longer.
- Splitting touching-piece blobs in parallel: saved less than 1 s.
- Exporting piece cutouts in parallel: saved about 1.5 s, too little to justify the code.
- Running the two refinement evidence blurs concurrently: faster in a microbenchmark, no end-to-end gain.
- Blurring one weight channel instead of three in the refiner: not bit-identical.
- Reusing decoded photos: the large photo is already decoded once; skipping the JPEG round-trips of intermediate images would change pixels.

## Supplied sample puzzle

A reverse-image search of the partially completed puzzle identified it as Thomas Kinkade Studios' **MARVEL: Iron Man**, a 1,000-piece Schmidt puzzle (EAN 4001504599607). A matching full-image product photo is available from [Puzzle-USA](https://www.puzzle-usa.com/kinkade-marvel-iron-man-1000-pieces-schmidt); a local copy used for the sample run is in `jigsaw-output\reference-official.webp`.

## Current prototype limits

- Piece contours are found with OpenCV edge processing and geometric filters inside a user-selected region. Busy backgrounds, touching pieces, glare, shadows, and incomplete region selections can cause missed pieces or false detections.
- Reference-color scoring requires the printed side of a loose piece to be visible and an accurate reference image of the same puzzle. Back-side-only pieces cannot be matched by artwork.
- Reference extraction returns geometric candidates for review; it does not perform OCR or automatically recognize the correct candidate. Use manual selection or supply a known reference image when the automatic crop is wrong.
- Board-slot matching is a heuristic placement suggester, not a complete jigsaw edge/shape assembly solver; backs-up or occluded pieces can lead to incorrect suggestions.
- This milestone is a CLI, not an Android, Windows desktop, or live-camera AR app. The pure-Java core is the shared foundation for those clients.

OpenCV Java desktop bindings are provided by [OpenPnP's OpenCV package](https://github.com/openpnp/opencv). The CLI supplies the desktop OpenCV loader and AWT-based animation renderer; Android integration requires platform-specific adapters and has not been validated.
