# Jigsaw Solver

A Java 17+ Maven project with a reusable OpenCV-backed image-processing library and a Windows command-line client. Java-only domain types remain free of OpenCV imports.

See [REQUIREMENTS.md](REQUIREMENTS.md) for the project constitution and coding standards, target workflow, requirements, architecture, validation plan, and GitHub prior art.
See [DESIGN.md](DESIGN.md) for the implementation design that describes how the current repository is organized and how to recreate the application.

## Build

Install a JDK and Maven, then run:

```powershell
mvn test
mvn package
```

The CLI is packaged as `solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar`.

Java sources, tests, and benchmarks use the checked-in Eclipse formatter and ordered imports. Run
`mvn spotless:apply` from the repository root to format them, or `mvn spotless:check` to verify them.
The check also runs during `mvn verify`.

Error Prone 2.42.0 runs during Java compilation, including test and benchmark-profile compilation.
It has been checked with JDK 17 and 21. Compilation uses `-Werror`, so any Error Prone or javac warning fails
the build. Run `mvn clean test-compile` to check production and test sources.

The Maven reactor has two modules: `solver-lib` owns image processing, the public `JigsawImageService` API, and the file-backed run adapter; `solver-cli` owns command parsing, desktop selection and animation adapters, the desktop OpenCV runtime, and the shaded executable. The library uses OpenCV as a provided dependency; clients supply a compatible OpenCV Java binding and native runtime.

The public library entry points remain in `com.jigsaw.solver.image`; Java-only domain types remain in `com.jigsaw.solver.core`. Implementation code lives under `com.jigsaw.solver.image.internal`:

- `solve.bestbuddy`, `solve.loop`, `solve.genetic`, `solve.puzzlesolver` and `solve.zolver` each hold one algorithm. `solve.contour` holds the contour edge, extraction and assembly models they share, and `solve.search` the grid search used by best-buddy, loop-constraints and genetic.
- `solve` owns computational preparation, readiness reconciliation, common assembly screening, board matching models and file-backed adapters. `solve.pipeline` routes a prepared puzzle to its solver and adapts the shared contour assemblers to solve reports; the Zolver-specific adapter stays in `solve.zolver`. `model` owns saved annotation records, independent of annotation processing or a particular solver.
- `annotation`, `detection`, `board` and `reference` separate annotation orchestration, loose-piece processing, board processing and reference alignment/correction.
- Image-only loose-piece detectors, including board-shadow and board-reference detection, live in `detection`; their adapters that orchestrate annotation selections and map results to photo/workspace coordinates stay in `annotation`.
- `geometry` and `opencv` contain shared image/coordinate helpers; `run` owns caching, history and publication; `synthetic` implements the public synthetic-puzzle facade. Diagnostic experiments used only by tests live in test sources.

Internal types are not a supported client API. Cross-package collaborators have public visibility where Java requires it, while algorithm-local helpers remain package-private. Scene detection details and synthetic scene variants are available through `SyntheticPuzzle`, without requiring CLI imports of library internals. The CLI keeps desktop selection in `cli.desktop`, native loading in `cli.runtime`, and animation in `cli.render`. Tests and benchmarks follow their subject's package; external-client tests intentionally use a separate package to check the public boundary.

Library clients can call `annotate(photo, output, selector)` with a `RegionSelector` that returns the board, loose-piece, and reference quadrilaterals in original-photo pixel coordinates, ordered top-left, top-right, bottom-right, bottom-left. The selector receives a scaled PNG preview, the original dimensions, and any saved regions; it owns the selection UI. Call `annotateSaved(photo, output)` to reuse saved selections without a selector. The former boolean-based `annotate` overload has been replaced by these methods.

The overloads `annotate(photo, output, selector, force, algorithm, boardAlgorithm)` and `annotateSaved(photo, output, force, algorithm, boardAlgorithm)` select outside-board and on-board detectors independently. Existing overloads default to `GRABCUT` and `NONE`. `SyntheticPuzzle.annotateScene(truth, output, algorithm, boardAlgorithm)` provides the same choices for generated scenes.

Library clients can also supply a `ProcessingStage` listener alongside the existing progress-message listener. Each event starts a stage; it ends when the next stage starts or the operation returns or fails.

`solveWithoutPublishing(annotationDirectory, options)` reads the saved annotation artifacts and returns immutable typed candidates and suggestions without writing a report or animation. The existing `solve` method retains the cached, file-backed workflow and uses a `SolveRenderer` adapter; the desktop CLI discovers its renderer using Java's service-provider mechanism. A client can supply its own renderer through the `JigsawImageService` constructor. The request exposes immutable results, piece and slot geometry, image paths, coordinate spaces, and a board-to-workspace mapping when suggestions require it; it does not expose native images or internal annotation types. Renderers read the input paths during the call and must create the requested output file or fail explicitly.

Call `inspectReadiness(annotationDirectory, options)` before assembly to obtain a native-resource-free `PuzzleReadiness`: saved grid provenance, occupied/empty/uncertain cells, loose-piece inventory, solver capabilities, and machine-readable issues with corrective actions. Blocking readiness issues cause `PuzzleNotReadyException`, which exposes the same report; contour solvers can proceed provisionally with an inventory mismatch. Malformed JSON or unreadable annotations still fail as I/O errors. Readiness does not invent missing pieces or repair the grid from ground truth.

The CLI also supplies an `OpenCvRuntime` service provider. It extracts the native library from the OpenPnP JAR once per library build into a per-user cache (`%LOCALAPPDATA%\JigsawSolver\opencv` on Windows, `~/Library/Caches/JigsawSolver/opencv` on macOS, otherwise `$XDG_CACHE_HOME` or `~/.cache` followed by `JigsawSolver/opencv`), verifies its size and CRC on each run, and falls back to OpenPnP's temporary-directory loader if that fails. The cache can be deleted when no CLI process is running. Other clients can initialize native OpenCV themselves before using the library or provide their own `OpenCvRuntime`. These boundaries prepare the library for reuse, but Android bindings, native loading, and device compatibility have not yet been implemented or verified.

From Windows, `make.bat` builds the packaged CLI without running tests, and `test.bat` runs a clean, headless build, all tests, and JaCoCo coverage reports.

Maven package builds inspect the shaded JAR for Eclipse compilation-error stubs and smoke-test CLI help, adapter discovery, and native OpenCV loading. The Eclipse/VS Code Maven integration uses `target-ide` for IDE build outputs, separate from Maven's `target`; refresh the imported Maven projects or run **Java: Clean Java Language Server Workspace** after updating this configuration. Then run `mvn clean package` once to discard old classes left in `target` by the IDE or by the module reorganization. Maven clean removes the build output directories.

## CLI commands

The CLI provides `annotate`, `solve`, `evaluate`, and `generate`, plus help. `annotate` detects piece candidates, `solve` assembles pieces, `evaluate` generates a puzzle or scene and compares solvers on it, and `generate` creates a synthetic puzzle.

Both processing commands reuse their latest results when the compiled library and its dependencies, relevant inputs and options, and generated outputs are unchanged. Cache metadata lives in the existing JSON reports; older reports are processed once before they can be reused. A cache hit does not create another run. Interactive annotation still asks for regions so changes can be detected; use `-silent` to reuse saved selections without the dialogs.

This remains whole-operation reuse, not per-stage caching.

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

`-annotation-algorithm grabcut|auto|threshold` selects the outside-board detector for `annotate`, `generate scene`, `evaluate annotation`, `evaluate annotation-suite`, and `evaluate scene`. The default `grabcut` tries region-seeded GrabCut, then refined forest, plain forest, warm-table, local-table and threshold, in that order, when a method reports unsuitability or a forest model or inference failure. The reason and the method actually used are reported; an empty successful result is not treated as failure or proof of accuracy. `auto` uses the warm-table slicer and threshold fallback, and `threshold` selects the threshold detector. Independently, `-board-annotation-algorithm threshold|shadow|reference|none` selects an on-board loose-piece detector for any outside-board algorithm. The default `none` disables this pass because the experimental detectors can produce many false positives. Explicit `threshold` combines threshold candidates with suitable warm-table candidates, suppressing substantially overlapping duplicates. `shadow` and `reference` both require an image-derived piece size, and `reference` also requires a selected and successfully registered artwork reference. They report unavailable inputs or registration failures instead of silently skipping the board. All board detections require manual review. These options are separate from the solver's `-algorithm`.

GrabCut estimates table color from the selected region boundary; when reliable seeds are unavailable, annotation reports the reason and falls back to another detector. Segmentation is limited to one million pixels. Similar-colored pieces, shadows, textured backgrounds, touching pieces and pieces near exclusions can still be missed or merged; review the output.

New photo annotations record `annotationAlgorithm`, `annotationMethod`, and `boardAnnotationAlgorithm`; scene evaluation JSON also identifies the selected methods. Older JSON without these fields remains readable. Both selections are included in annotation cache fingerprints. Strategies transfer ownership of returned native contours to the annotation tool.

Annotation publishes `annotations.json`; solving publishes `matches.json`. Board traces are in `annotations.json` under `boardTrace`, and assembly results are in `matches.json` under `boardSlotReport`. Each report names its current run's files under `runs`. Complete per-run report snapshots are stored under `history\annotations` or `history\matches`; `report` points to the current snapshot and `previousRuns` is a compact index whose entries have their own `report` paths. Consumers that previously read full results from `previousRuns` must follow those paths. Existing embedded history is migrated when the next run is published; its contents and existing run artifacts are preserved. A solve report also records the annotation run it used.

New annotation run directory names contain a UTC timestamp to the second followed by the Maven version, build-time Git commit, and a fingerprint of the running JAR or library classes. A numeric suffix distinguishes annotations created in the same second with the same build. New solve run names start with the associated annotation's timestamp to the second, followed by the current build identifiers and a unique suffix for each solve. If an older annotation run has no recognizable timestamp, the solve uses its own timestamp and reports that fallback. The fingerprint distinguishes different builds of the same commit, including builds with uncommitted changes. Building the library requires a Git checkout to record the commit; existing run directories remain valid.

Runs are written to a temporary directory and their JSON is replaced atomically only after all images or animation finish. A failed run leaves the previous published results intact. Atomic moves must be supported by the output filesystem. Previous-format annotations are not supported; annotate into a new folder. Images described below live in the run folder named by `artifactDirectory`, rather than directly in the output folder.

The first window lets you select the reference artwork or choose **Skip reference**. If selecting it, draw a rough box, then move its four numbered corner handles onto the artwork's corners. The crop is perspective-corrected. Then mark the board with a rough rectangle and move its four numbered corner handles onto the board corners. **Auto-fix corners** can snap the board edges toward nearby image gradients; inspect the proposal, undo it, or drag the handles before submitting. This is a best-effort estimate, not a guarantee. In the next window, mark a four-corner region containing all loose pieces, including pieces resting on the board, leaving some margin around them. Existing reference, board, and loose-area selections from `annotations.json` are loaded when the folder belongs to the same photo and dimensions, so you can adjust rather than redraw them. The selected reference quadrilateral, expanded by 5% on each side as an approximate box-lid margin, is excluded from background sampling and piece detection. Pieces overlapping that area can be missed; select only the printed reference artwork and review the results. Detection runs separately outside and inside the board, using the outside estimate of typical piece size to filter the board pass. This also lets the review window show the actual board pixels instead of a gray masked area.

Every new `annotations.json` records `referenceAvailable` as `true` or `false`. A reference image and its coordinates are present only when selected. This is separate from artwork scoring: a white generated puzzle has a reference image but disables artwork scoring. Older annotations without the field infer availability from saved regions and artifacts; silent reannotation still requires saved reference coordinates unless the annotation explicitly records `false`.

`annotations.json` contains board and loose-region coordinates, estimated piece size, detected source/rectified polygons and bounds, each cutout’s filename and canonical rotation, and, when selected, the four reference-artwork corners (and a bounding box for compatibility); when present, `reference-image.jpg` is cropped to the detected printed-artwork boundaries and aligned to the output edges when all four boundaries are reliable, otherwise the perspective-corrected crop is retained; `annotations-preview.jpg` overlays the regions and detected polygons with thin, unlabeled outlines; `board-region.jpg` is the perspective-corrected board; `board-region-background-removed.png` is a best-effort GrabCut preview seeded from a context band outside the selected board corners and Lab colors similar to its table samples, with isolated foreground components smaller than 1/16 of an estimated piece cell removed using the transformed board area rather than the expanded table context; `board-gap-outline.png` keeps removed table areas transparent, cuts out only those loose-piece candidates on the board that do not match the color-corrected reference at that spot (stray pieces rather than placed ones; none are cut without a reliable reference), and draws smoothed antialiased foreground boundaries, including openings that reach the board-crop edge (a narrow band along the crop border is left unmarked so the puzzle's solved outer edge is not highlighted), plus the seams between placed pieces (the piece grid is counted from the seam lines, assuming a board cropped to the puzzle's edges and roughly square pieces, up to about 2000 pieces; each seam follows the visible groove, or a standard tab shape where the groove is faint, so some seams are guesses; a seam that would run alongside a gap edge is left out so each edge is drawn once). `annotate` also prints the puzzle's piece count, how many pieces are placed (grid cells mostly covered by puzzle) and how many remain, and stores these under `boardTrace.progress` in `annotations.json`; `boardTrace` also contains experimental watershed traces of likely occupied piece regions plus connected internal gaps in board coordinates; `loose-pieces-rectified.jpg` shows the selected workspace, including the board; `loose-pieces-excluding-board.jpg` is a downscaled preview of the selected region in the original photo with the board masked; and `loose-pieces-background-removed.png` contains traced, smoothed piece silhouettes with transparency. Traces and gaps are not merged into loose-piece candidates and remain incomplete and noisy; watershed and background removal can split artwork details or miss real seams, so review them rather than treating them as confirmed piece boundaries. Small disconnected solved groups may also be removed if they fall below the isolated-component size threshold. Each resulting piece candidate gets its own antialiased, transparent, silhouette-oriented image under `pieces\piece-####.png`; when size and shape cues suggest a merged candidate, an OpenCV watershed pass attempts to split it into separately annotated pieces (with `-part-##` suffixes). The canonical angle aligns the piece’s principal silhouette axis; a symmetric piece may still have 180-degree ambiguity. The previous annotation format is not supported; create a new annotation folder. Board-area candidates can include seams from already assembled pieces. Segmentation and piece detection remain best-effort: similar colors, shadows, glare, merged pieces, or poor region selections can cause misses or false detections.

The smaller board-component cutoff retains disconnected artwork fragments while still rejecting specks. In the reported Garden View fixture, ordinary saved-mask recall improves from 20.96% to 30.08%, with precision 99.65% to 99.72%; most missing artwork remains missing and boundary F1 slightly decreases. Three white/artwork controls are unchanged and a larger artwork control improves slightly. [Nine isolated hypotheses, before/after images and exact data](docs/experiments/issue16-background-removal.md) document this partial improvement; it is not validated real-photo accuracy.

When a grid is detected, `board-gap-outline.png` also shows translucent red dotted lines over transparent areas. These shared grid guides are approximate, not detected piece boundaries, and do not count as occupied pixels when solving.

New real and generated annotations also persist `coordinateMetadata` and each piece's `canonicalToWorkspace` transform. These named, row-major 3-by-3 pixel transforms record source/target dimensions and connect the original photo, rectified workspace, rectified board and canonical cutouts. The public immutable `CoordinateTransform` and `CoordinatePoint` values support mapping, inversion and composition without OpenCV. Preparation and rendering use the saved cutout-to-board scale instead of estimating it from tabs or bounding boxes. Stale dimensions, projective cutout scaling, shear and nonuniform scales are rejected rather than reduced to a guessed scalar. Current-format annotations missing the optional metadata retain the legacy reconstruction/size-estimate path.

Grid provenance is saved independently of display notes: generated grids are `EXACT`, seam-estimated photo grids are `INFERRED`, and older current-format records without provenance are `UNKNOWN`. This describes where the grid came from, not confidence in its accuracy. Annotation counting and solver preflight share central-cell occupancy sampling; partly covered cells remain `UNCERTAIN` instead of silently becoming fixed placements.

When feature-based board/reference alignment is reliable, `annotate` also writes `reference-image-board-corrected.jpg`, aligned to the board and color-corrected. After the feature-based alignment, smoothed DIS optical flow removes local distortion such as bends in the printed reference. The reference's Lab quantiles (lightness, a*, b*) are then matched to the visible foreground board pixels, which keeps the board's saturation and contrast, and a heavily blurred lightness difference follows uneven lighting. The standard `reference-image.jpg` remains unchanged. Annotation records fingerprints of the aligned reference and board; solve reuses their alignment only when both still match. Older or modified artifacts without verifiable alignment are registered again, with a notice.

To compare additional corrections against the robust-affine result and test stacking after the smooth spatial Lab residual, run `.\scripts\compare-reference-corrections.ps1`. It uses held-out pixels for the initial methods and for residuals fitted on top of affine plus spatial correction, including median BGR, Reinhard Lab, Lab histogram matching, global or hue-binned LCh chroma gains, a linear-RGB 3x3 matrix, and degree-2/degree-3 root-polynomial color corrections. The output folder contains `reference-sequential-comparison.jpg`, `reference-stacked-comparison.jpg`, `reference-chroma-comparison.jpg`, `reference-root-polynomial-comparison.jpg`, their metrics CSVs, and candidate PNGs. Use `-RawImage`, `-AffineImage`, `-BoardImage`, and `-OutputDirectory` to run the comparisons on another sample. The same run also tries Reinhard transfer on lightness only, with a*b* blended at 0–100%, and writes `luminance-before-after.jpg`, `luminance-all-weights.jpg`, and `luminance-metrics.csv`. It also compares color-distribution matching (BGR and Lab quantile, 3x3 covariance transfer) by saturation, black/highlight levels, and distribution gap in `saturation-metrics.csv` and `saturation-comparison-*.jpg`; per-pixel DeltaE00 alone favors muted results when the images are not sharply aligned. `score-metrics.csv` and `score-comparison.jpg` cross the color methods (including quadratic and local lightness corrections) with no extra alignment, ECC, and DIS optical flow. The combined score averages how much of the uncorrected reference's error is removed (0 = none, 100 = identical) for per-pixel DeltaE00, 8x8 tile Lab distribution gap, and whole-image distribution gap; `flow-heldout` rows fit the flow on half the tiles only.

To experiment with filling transparent holes in `board-region-background-removed.png`, run `.\scripts\compare-board-reference-gap-fill.ps1`. It compares hard reference fill, feathered boundaries, local Lab edge matching, and rejection of detached or locally inconsistent foreground. The local mismatch filter is deliberately diagnostic: it can also flag valid board pixels when alignment or color correction is imperfect. The script writes candidate PNGs, `reference-gap-fill-comparison.jpg`, and `gap-fill-metrics.csv` under `solver-cli\target\reference-gap-fill-experiments`. This remains an experiment; it does not change the production background-removal output. Use `-SampleDirectory` and `-OutputDirectory` for another annotated sample.

When a reference image is available, `annotate` then cleans the board cutout against the color-corrected reference before saving `board-region-background-removed.png`, so the gap outline and piece traces use the cleaned cutout too. It removes pixels that look more like the nearby table than like the expected artwork, drops loose pieces that are separate or joined only by narrow bridges (areas freed only by the wider of its two cuts must be at least 60% of a piece), restores strongly matching pieces, extends gaps into neighboring pixels that share their table color, trims the table rim along the photo border, and snaps outlines to image edges with a watershed. Its scale comes from the detected loose-piece dimensions transformed to the board, rather than a fixed piece count. The printed equivalent count is only an approximate scale, not a confirmed puzzle count: bounding boxes include tabs, and merged pieces, shadows, or perspective errors can distort the estimate. Review the cutout. If the estimate is missing or unusable, the original GrabCut cutout is retained, but reference correction is still attempted. If the reference cannot be aligned reliably, the original cutout and reference are retained. Refinement can add a minute or two.

Reference-assisted changes now require spatially distributed evidence, held-out registration/color checks and bounded optical-flow deformation. Color fitting reserves tiles for validation; the standard flow fits all available foreground, so its final check is not independent validation of flow. A proposal changing more than 35% of the board is rejected and the original retained. Refinement writes `board-reference-original.png`, `board-reference-refined.png`, `board-reference-changes.png`, `board-reference-uncertainty.png` and `board-reference-quality.json`; a rejected large proposal is also saved as `board-reference-rejected-proposal.png`. The quality report retains registration matrices, measurements and rejection reasons. Near-black reference pixels are conservatively treated as uncertain coverage, including legitimate dark artwork; this is a proxy, not an exact warp-validity mask. These heuristic gates reduce risk but do not establish segmentation correctness.

If the initial flow is unsafe, a more strongly smoothed retry fits on three quarters of the spatial tiles and must pass the same deformation limits and improve equalized grayscale error by at least 3% on the remaining tiles. Unknown near-black reference pixels are excluded. Because those tiles also select the retry, they are not an independent final test. An accepted retry corrects the reference, but keeps board refinement in restoration-only mode rather than enabling classification and edge snapping.

The quality report's `heldOutClosenessScore` is `100 / (1 + heldOutMedianLabError / 10)`: 100 means zero median mean-absolute Lab channel error, and higher is closer. The scale is heuristic, not a probability or a perceptual rating. It uses the report's held-out foreground and coverage mask, which can differ between runs; compare images on a fixed common mask for meaningful before/after measurements. Neither this score nor the fallback's selection tiles prove alignment or segmentation accuracy.

Loose-piece slicing detects whether warm pixels dominate the selected area outside the board before using its warm-table-specific algorithm; estimated pieces smaller than 40 pixels are first enlarged (up to 3×, with a limit on the enlarged image size). Otherwise it reports that it is using the threshold detector instead. Neither method handles all table and piece colors: similar colors, shadows, a crowded selection, or warm artwork can mislead detection. Include exposed table around the pieces and review `annotations-preview.jpg` and the exported cutouts; the threshold fallback is also heuristic.

The threshold detector treats low-saturation areas as pieces on colorful tables; when the table itself is low-saturation (for example grey), it instead separates pieces by color difference from the table, so pieces close to the table color can be missed. The threshold detector retains at most 1,500 candidates per board or outside-board pass and reports any omitted candidates. Per-piece matching and slicing use half the logical processors (at least four where available, at most 14) to bound native-memory pressure. There is no application-imposed maximum photo size; available memory and decoder limits still apply.

To solve from those saved candidates instead of detecting the photo again:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-annotations
```

The default solver is `best-buddy`, a shape-based assembler requiring a saved rectangular grid. The selected algorithm is recorded in the solve report and cache fingerprint. The remaining solvers do not support face-down matching or slot score/margin thresholds; the legacy `-no-flip`, `-min-score` and `-min-margin` options are accepted but ignored.

Before search, a shared prepared-puzzle boundary reconciles the saved grid, foreground occupancy, placed count, unique piece IDs, transparent cutouts and board-space scales. Contour solvers can attempt an inventory mismatch and report provisional partial results; other input problems, including ambiguous occupancy, remain failures. Zolver still requires a complete inventory and an unstarted board.

All five assemblers attach independent geometric screening to `SolveData.validation()` and `boardSlotReport.validation`: occupied-board overlap, board spill, suggested-piece collisions and local suggested-neighbor boundary support. The report includes measurements, heuristic tolerances and `CONSISTENT`, `INCONSISTENT` or `UNVERIFIED` status. This does not change `assembly.complete`, confirm artwork or piece identity, or silently remove doubtful suggestions. Partial and questionable results remain inspectable; cached runs retain their warnings. Geometry remains limited by the approximate foreground/cutouts; fixed-to-suggested seam support and real-photo accuracy are not established.

New photo annotations save `board-foreground-mask.png`, a lossless grayscale processing mask after reference-assisted loose-piece exclusions. Solver preparation reads this mask independently of decorated previews. Older annotations still use the alpha channel of `board-gap-outline.png`; an invalid new mask is an error, not a reason to fall back. The mask participates in existing artifact fingerprints.

You can provide a reference path at solve time without changing the saved annotation. If the annotation says a reference is available but its file is missing, solving fails unless an explicit reference is supplied. For library callers, `AnnotationRegions.referenceCorners()` may be null; `SolveData.referenceImage()` is null and its reference dimensions are zero when no reference was used.

For an entirely unstarted rectangular puzzle, `solve puzzle-data -algorithm zolver` uses an experimental Java adaptation of [Zolver](https://github.com/Kawaboongawa/Zolver): classify four edges per piece, assemble the border first, and prefer empty cells with more placed neighbors using edge shape, length, and available edge colors. This is an adaptation, not a line-for-line port: it uses the saved grid and cutouts, a different corner detector and edge scoring, and reports an error instead of Zolver's fallback when no compatible placement is found. Zolver is MIT-licensed; its license is included in the library.

For puzzles of at most 64 pieces, Zolver also retains up to 256 border-first partial assemblies,
scores their accumulated edge distances, and selects a completed assembly only when it improves
on the greedy/backtracking result (or that result failed). Pairwise edge scores are cached for
this bounded search. Larger puzzles retain the original greedy/backtracking path. This reduces
premature acceptance of compatible but incorrect layouts, especially for white pieces, but costs
additional computation and does not guarantee a globally optimal or ground-truth-correct solution.

This algorithm requires a saved grid, an empty board foreground mask, and every piece as a transparent cutout. It does not support partially assembled boards or face-down pieces. The assembly's global orientation is arbitrary. It ignores `-min-score`, `-min-margin`, and flip options; its scores are uncalibrated edge similarities, not probabilities. Only selected placements are reported; the anchor's unmeasured score and unmeasured shape-overlap, outside-slot and margin fields are `null` in JSON and `NaN` in the Java API. Corner detection, greedy placement, and symmetric or similar edges can produce errors or prevent a solution; real-photo accuracy has not been established. Large puzzles with blank or repetitive artwork may produce mostly incorrect placements even when assembly completes. The default MP4 animation can be very long for large puzzles.

For **unstarted or partially assembled** rectangular puzzles, use the Java port of Joe Zeimen's C++ **PuzzleSolver**:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-generated -algorithm puzzlesolver
```

This separate algorithm normalizes contour edges, compares each contour point with its nearest point on the reversed candidate edge, and greedily merges rotating disjoint-set clusters in increasing edge-cost order. A spatial index accelerates the original directional distance without resampling contours. Existing pieces form one fixed cluster, including disconnected islands; only loose pieces become suggestions. Anchors are reconstructed from the saved foreground and grid, so older generated partial puzzles with no placed-piece traces work without consulting ground truth. Hidden seams between fixed pieces are not scored. Photo cutouts use persisted cutout-to-board transforms when available, falling back to saved board/workspace piece-size estimates for older current-format annotations.

The port adapts upstream corner extraction to scale-aware Harris features and a maximum-area corner quadrilateral, because the original exact-four quality search can fail on tied raster responses. Each extracted edge includes both snapped corner endpoints, so contour normalization uses the actual corner-to-corner chord rather than ending one raster pixel early. Flat edges must also be nearly collinear: the original `1.3` arc/chord test alone misclassifies shallow generated tabs. Rejected joins never mutate clusters; joins reject occupied-cell collisions, incompatible incidental edge types, and layouts that cannot fit the saved grid. Missing cutouts, inconsistent placed counts, ambiguous occupied cells, or having no grid-fitting cluster produce an error rather than a forced solution. The original scan-directory loader and image-viewer frontend are not included; this algorithm uses existing annotation artifacts. Its MIT license is bundled with the library.

When greedy merging exhausts the candidate pairs with multiple clusters remaining, PuzzleSolver publishes a **PARTIAL** report and animation instead of discarding all progress. It selects the cluster containing the fixed board pieces for a started puzzle, or the largest grid-fitting cluster for an unstarted puzzle. Only that cluster's loose pieces become suggestions, retaining their accepted-merge order; the other pieces stay unresolved. An unstarted partial cluster's board pose is provisional, and disconnected clusters are not assigned invented relative positions. `boardSlotReport.assembly` contains `complete`, `clustersRemaining`, `assembledPieces` (including existing fixed pieces), `totalPieces`, and `unresolvedPieceIds`. For an inventory shortfall, `missingPieces` gives the count without inventing piece IDs; extra or mistaken detections can conceal actual misses. Candidates whose contours cannot be extracted are reported and left unresolved. Console output, cached-result warnings, and GIF/MP4 headers identify partial results. Library callers can inspect `SolveData.assembly()`; it is null for algorithms that do not publish assembly metadata. A valid partial result exits normally; invalid inputs still fail.

Three experimental contour assemblers can be selected with `-algorithm best-buddy`,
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
arbitrary. `best-buddy` and `loop-constraints` place pieces greedily; if that leaves pieces unplaced on a
puzzle of at most 64 pieces, a bounded search for the lowest total contour distance looks for a complete
assembly instead. A complete greedy assembly is kept, even if it is wrong. If no further legal placement
is found, the result and animation are marked **PARTIAL** and list unresolved pieces; the cluster count treats each unplaced piece as a separate singleton. If no
piece can be fitted, the solver reports an error. These are heuristics, not accuracy guarantees;
lookahead and population searches can be expensive on large puzzles.

PuzzleSolver ignores reference artwork, face-down matching, and slot score/margin options. Scores are uncalibrated relative edge similarities; overlap, outside-slot, and margin measurements remain `null`. Suggestions and animation follow each loose piece's first participation in an accepted cluster merge, at its final coordinates and orientation. An unstarted puzzle's global orientation is arbitrary. Edge-pair computation reports counts and percentage, and assembly reports remaining clusters; pair count and memory grow quadratically with piece count. This remains an experimental greedy heuristic: even small puzzles can fail, and large puzzles or similar edges can produce incorrect placements.

All five solvers accept opt-in `-color-check`. After assembly it measures the mask-covered cutout
against reliably registered reference artwork at each suggested pose, without changing placements or
completion. `matches.json` contains per-piece and pixel-weighted aggregate mean absolute BGR channel
errors (0–255), coverage and explicit unavailable reasons. White puzzles, missing artwork or reference,
failed registration, and insufficient coverage cannot be measured. A fingerprint-verified corrected
reference is reused; its near-black pixels are conservatively excluded because warp coverage is unknown.
These raw measurements are not calibrated probabilities or proof of correctness. Existing color matching
on real photos was ineffective; lighting, pose, registration and printed-image differences can also make
this diagnostic misleading. It is off by default and its setting participates in the solve cache key.

### Generated synthetic puzzle benchmark

Generate paired shape-only and artwork puzzles using the same piece count and seed:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle white-puzzle -white -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle art-puzzle -image path\to\high-res.png -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle met-puzzle -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle unstarted -white -pieces 9 -completion 0 -seed 42
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate puzzle quarter-done -white -pieces 9 -completion 25 -seed 42
```

Without `-white` or `-image`, the CLI contacts [The Metropolitan Museum of Art Collection API](https://metmuseum.github.io/) and downloads a public-domain highlighted painting. No puzzle photo or other local image is uploaded. The selected artwork and its source are printed; the original JPEG and its title, artist, credit, object ID, and URLs are saved in the annotation run as `source-artwork.jpg` and `artwork-source.json`. Selection uses a sorted, fixed version-1 snapshot of all 422 IDs returned by the [highlighted-painting query](https://collectionapi.metmuseum.org/public/collection/v1.1/search?hasImages=true&isHighlight=true&medium=Paintings&q=painting&limit=10000&offset=0) on 2026-12-31, rather than live search offsets. Reordering or appending search results cannot change the seed's candidate sequence. Public-domain status, JPEG format and resolution are still checked, with at most 12 distinct candidates. A failed image download stops generation instead of silently selecting a different painting; retry the same seed when the service recovers. The CLI crops likely rectangular frames or borders before generation and saves `cropped-artwork.png` when applicable, preserving the original JPEG. This heuristic can miss frames or remove artwork, so review the result; it does not screen or modify user-supplied `-image` files. Use `-image` or `-white` to avoid the Met download; scene generation also requires the table texture described below. Only HTTPS Met image hosts are accepted, and downloads and image dimensions are bounded.

The CLI prints `Generation seed: <seed>` before downloads or generation begin, including when it generates the seed automatically. Replay it with `-seed <seed>` and the same options, generator/native-library version and image inputs. Generated PNG/JPEG bytes and geometric ground truth are repeatable; timestamped publication folders and history are intentionally new on each run. Met image bytes and metadata are external inputs, not hash-pinned by this ID snapshot. Retain both `source-artwork.jpg` and `cropped-artwork.png` when present; reuse the cropped image, or the original JPEG if none was cropped, offline with `-image`. That CLI mode recalculates the grid from the image aspect ratio and may differ from the original Met grid; exact offline scene replay requires the [SyntheticPuzzle API](solver-lib/src/main/java/com/jigsaw/solver/image/SyntheticPuzzle.java) with explicit rows, columns and options from `ground-truth.json`, plus the saved processed/original images and provenance. Scene table textures are already hash-pinned and cached.

[Example replayed scene, seed 42](docs/images/reproducible-scene-seed42.png): two independent JVM runs with `-pieces 9 -seed 42 -megapixels 0.1` produced identical generated images and ground truth. The sample uses public-domain Met artwork (object 437609) and a CC0 Poly Haven table texture; it is a stylized synthetic scene, not evidence of real-photo accuracy.

`-pieces` requests an approximate piece count (default: 1000). With `-image`, the grid follows the picture's shape and has close to the requested count (500 pieces on a 1.27:1 picture gives 20×25). Otherwise the generator uses a near-square grid with at least the requested count: rows are the square root rounded down (minimum 2), and columns are rounded up to fit (minimum 2). For example, 1000 produces a 31×33 grid with 1023 pieces. The CLI prints the actual dimensions and count. Larger puzzles require more time, memory, and disk space; image dimensions and available resources impose practical limits. If omitted, the random seed is printed and saved so a run can be reproduced. Use a new directory or an existing generated-puzzle directory; other existing directories are not overwritten. Image mode center-crops to the board aspect ratio. For `generate puzzle`, the cropped image must be at least `64 * columns` by `64 * rows` pixels; scene generation instead warns and continues with smaller local artwork. The source image is not modified.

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

### Evaluating the solvers

`evaluate` generates one input, then scores the solvers against its ground truth:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate puzzle
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate scene -pieces 500 -seed 42 -algorithm genetic -json
```

`evaluate puzzle` solves the clean generated board and pieces. `evaluate scene` renders the photographed
scene, annotates it, and solves what was detected. Both accept the `generate` options (`-white`, `-image`,
`-pieces`, `-seed`, `-completion`, `-cut`) and default to 300 pieces, 80% complete. `-completion 100` is
rejected because it leaves nothing to solve. An optional directory after `puzzle` or `scene` keeps the
generated files; otherwise they are deleted. Use `-seed` to repeat a run.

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

Zolver supports only unstarted puzzles, so it runs only with `-completion 0`. On artwork puzzles
Zolver can use edge color, whereas the other
assemblers use shape only; this is not an equal-information comparison. These generated examples bypass
real-photo detection. Compare several sizes, seeds, completion levels
and artworks, then validate on independently annotated real puzzles before removing an algorithm.

### Generated scenes for annotation

`generate scene <output>` draws a scene and then runs the normal annotation pipeline on it, using the scene's known board, loose-piece and reference regions (no selection window). `<output>` has the same layout as `annotate` output (`annotations.json` and `runs/`), so `solve <output>` works on the detected pieces. The exact puzzle, `scene.png` and `scene-ground-truth.json` are kept in `<output>\synthetic`; and `solve <output>\synthetic` solves the clean pieces. The scene shows a desk modelled on an IKEA LAGKAPTEN top with ADILS round legs, seen by a person standing at its long edge. The puzzle is near the middle and the box is in the far-right corner by default. Loose pieces are scattered over the desktop, at least 4 cm from the edges. With `-board-pieces`, some are also placed in empty puzzle space near its centre when they fit, without covering assembled pieces. Everything is drawn at real size (`SceneDimensions` holds these values):

| Item | Size |
|---|---|
| Piece cell, by puzzle count | up to 100: 4.2 cm; up to 200: 3.0 cm; up to 300: 2.4 cm; more: 1.9 cm |
| Finished puzzle | cells × piece size (500 pieces: about 47.5 × 38 cm; retail is 49 × 36 cm) |
| Piece thickness | 0.2 cm |
| Box lid | standard: up to 500 pieces: 33.5 × 23 × 3.7 cm; up to 1000: 37 × 27 × 5.5 cm; more: 43 × 30 × 6 cm. Each brand scales these by its 1000-piece box |
| Desk | 120 × 60, 140 × 70, 160 × 80, 180 × 80 or 200 × 80 cm, the smallest that holds everything; 73 cm high, 3 cm top |
| Legs | four round legs, 4 cm across, centred 7 cm in from the edges |

The printed picture is at most 65% of the finished puzzle. Puzzles under 100 pieces get a lid that fits the picture instead of a retail size. Generation fails if the loose pieces cannot fit on the largest desk; use fewer pieces or a higher `-completion`. The seed selects a CC0 wood texture at its true scale; the same seed selects the same texture.

Board placement is off by default because the current algorithms do not handle pieces on the board reliably. With `-board-pieces`, it targets about 10% of loose pieces, at least one and at most eight, while leaving at least one on the desk. It may place fewer or none on the board if gaps are too small. Both board and desk placements remain loose pieces in scene ground truth; the separate solve-ready artifacts are unchanged. The photo annotation heuristics may miss pieces on the board, so review their detections.

The camera is 105 cm above the desktop and 20 cm back from its near edge, looking down, with the desk filling the width of the 4:3 photograph. A small seed-dependent roll and a pinhole projection give a handheld viewpoint with converging verticals. From this position the desktop hides the two far legs, and the near legs may run out of the frame. A seeded point light above the far-left of the desk supplies shadow geometry; an area-light approximation softens face illumination. The scene adds contact shadows, textured cardboard edges, tabletop microdetail, subtle box and desk shading, and a camera finish with seeded noise, vignetting and JPEG quantization. Loose-piece packing is also varied by the seed. These are appearance approximations, not measured physical materials; box folds are simulated by shading, not geometry. The scene is separate from the existing solve-ready artifacts. Scene generation trims narrow black scan margins before sampling both clean puzzle artwork and high-resolution scene artwork. Detection requires an almost-black outer edge and a broadly bright transition within 5% of the image dimension, tolerating small JPEG artifacts and skew. Wider, fading or ambiguous borders remain unchanged and may require manual cropping; a deliberately black frame can resemble a scan border. Source files are never modified. Clean `generate puzzle` retains its previous center-crop behavior.

The framing leaves more space above the desktop than earlier scenes, while fitting the tabletop and
box into the frame. This is a framing choice informed by two photos of the same room, not a calibrated
camera model or evidence of improved photorealism. The scene's plain wall does not reproduce the real
background; there is no corresponding color calibration.

Procedural planks, a wall and baseboard furnish the background.

The reference is packaged like a real brand's puzzle: either a box or a loose poster (a matte sheet with a brand footer), chosen by the seed. `-reference random|box|poster` fixes the choice, and `-manufacturer <name>` fixes the brand (`random` by default). The undistorted reference always remains inside its recorded bounds, with brand print only around it. Names are printed as plain text in brand-like colours and layouts; no official logos or artwork are used, and box sizes are approximate.

| `-manufacturer` | Box layout | Cut used with `-cut random` |
|---|---|---|
| `ravensburger`, `educa` | bottom band | `classic` |
| `clementoni`, `schmidt`, `jumbo` | top band | `classic` |
| `trefl`, `eurographics` | framed | `classic` |
| `heye` | left spine | `classic` |
| `castorland` | title above, count below | `classic` |
| `white-mountain` | top band | `classic` |
| `buffalo-games` | top band | `rounded` |
| `ceaco` | left spine | `rounded` |
| `masterpieces` | title above, count below | `rounded` |
| `galison`, `eeboo` | square, framed | `rounded` |
| `pomegranate` | bottom band | `rounded` |
| `cobble-hill` | bottom band | `jittered-grid` |
| `springbok`, `new-york-puzzle-company` | title above, count below | `jittered-grid` |

![Brand boxes](experiments/issue31-brand-boxes.jpg)

For `generate scene`, the brand therefore decides a `random` cut, so the same seed can give a different cut than `generate puzzle`; an explicit `-cut` always wins.

The poster applies to `generate scene`, `evaluate annotation`, and `evaluate scene`; `-reference-sheet` is an alias for `-reference poster`. It uses the same artwork and reserved tabletop footprint as the box, stays clear of the puzzle and loose pieces, and is projected onto the tabletop plane; no duplicate reference is added. For a poster `boxHeight` is zero and the reference/sheet coordinates use `planeToPhoto`. Ground truth records `manufacturer` and `referenceStyle`. No extra household props are synthesized: the room stays intentionally quiet, since the real photos show very different clutter and generic geometric furniture would add false detail or compete with the puzzle.

Piece faces have a light- and camera-dependent glossy reflection, with independently seeded microscopic tilt per piece. Each highlight averages five samples over the existing area light (one-half weight at the center and one-eighth at each corner), spreading a point-source glint into a broader, softer response. This appearance-only approximation is motivated by the broad sheen visible on puzzle faces in the repository photos, but is not a measured coating, reflected environment, or photometric calibration.

Assembled joins use a narrow dark groove and light-facing highlight; printed faces also receive subtle seeded grain, per-piece shading and an inset bevel. These are raster appearance effects, not cut geometry or a calibrated print model, and may soften at low resolution.

The landscape photo defaults to 12 megapixels (4000 × 3000). Set `-megapixels` to a number from 0.1 to 48 to change its approximate pixel count; dimensions are rounded to retain a 4:3 aspect ratio. Larger scenes need substantially more native memory, time and disk space. Scene artwork is sampled from the original image at the rendering-plane resolution, including rotated loose pieces; the solve-ready puzzle assets retain their existing resolution. The silhouette edges still originate from the lower-resolution puzzle masks. If local artwork is too small for the rendering plane, a warning is printed and generation continues, but fine detail can be blurred. Automatic Met selection instead skips images too small for a conservative estimate of the scene's required artwork size; a bounded search can fail even if another suitable image exists.

The loose pieces surround the box, so `loosePieceRegion` covers the whole usable desktop, including the puzzle and box. Annotation excludes the selected artwork and an approximate lid margin, but any remaining lid outside that margin can still affect loose-piece detection.

Scene ground truth format 2 retains photo-space `board`, `reference`, `loosePieceRegion`, and piece polygons. `planeToPhoto` and the corresponding board, workspace and piece plane coordinates describe the tabletop; `table` and `tablePlane` give the corners of the desk rectangle (the drawn corners are rounded). In box mode, `referencePlane` and the legacy-named `paperPlane` give the printed image and outer box coordinates in the parallel box-top plane, using the same x/y coordinates as their vertical footprints; use **`boxTopToPhoto`**, not `planeToPhoto`, to project them. For a poster, the same fields describe the printed image and sheet on the tabletop, and `boxHeight` is zero. `reference` bounds the printed image; legacy-named `paper` bounds the box top or sheet, and `boxBase` its tabletop footprint. `boxHeight` is in the same units as plane coordinates. Both transforms come from the same rolled pinhole camera, with elevation affecting both perspective depth and vertical position. Pixel points are rounded after projection; shadows and side faces are excluded. The light is an approximation: ambient fill, artistic highlight compression and blurred shadows soften the point-source shadow model; piece faces remain on the annotated tabletop plane with a thin simulated edge rather than a 3D extrusion. The table texture retains its original baked-in lighting. `generate scene` and `evaluate scene` supply the exact generated regions to the normal annotation pipeline; they do **not** evaluate automatic region selection.

These are stylized scenes, not photorealistic or validated substitutes for real photos: they use a small set of table textures, one camera transform, simple piece shapes and lighting, approximate piece-face sheen, and no camera-space flare/bloom or human occluders. Results measure these fixtures only; appearance changes may also change annotation metrics, which are not a standalone measure of visual realism. The selected 8K texture ([Oak Wood Planks](https://polyhaven.com/a/oak_wood_planks), [American Walnut Veneer](https://polyhaven.com/a/american_walnut_veneer), or [Coated Pine](https://polyhaven.com/a/coated_pine), all [CC0](https://polyhaven.com/license)) is downloaded from Poly Haven into the user's `JigsawSolver/scene-textures` cache when needed. Subsequent runs selecting that texture reuse it offline; generation fails if it cannot be downloaded and no valid cached copy exists.

### Annotation-only evaluation

Annotation evaluation now includes ten individually timed stages under `pipeline`: rectification, loose detection,
touching-component splitting, canonical cutout export, board segmentation, reference refinement, grid inference,
occupancy, board tracing, and cumulative saved outputs. `ORACLE` stages call the production operations with their
upstream geometry, masks or piece scale derived from scene truth. This isolates a stage's errors from preceding
errors; it does **not** repair production annotations or feed truth to a solver. `CUMULATIVE` measures the actual
saved outputs. Reports distinguish `MEASURED`, `UNAVAILABLE` and `FAILED`; failed stages give a nonzero command
exit status. There is deliberately no single combined "correctness" percentage.

Metrics include object precision/recall and conditional matched IoU/boundary F1, mask IoU/precision/recall and
false-positive/false-negative pixels, grid correctness, occupancy accuracy (uncertain cells count against it),
and exported-alpha fidelity after inverse projection. Mask boundary tolerance is two pixels in the stated stage
space. Conditional metrics must be read alongside misses and extras. Cutout fidelity measures preservation of
the supplied outline, not detection correctness. Reference refinement tests preservation of an exact mask and
correction of controlled dilated/eroded masks, reporting before/after metrics separately; rejection is
`UNAVAILABLE`, not a passing refinement score. These perturbations do not cover every segmentation failure.
Region selection is not evaluated.

Loose-detection stage scoring reruns the saved algorithm selection through the same strategy and fallback order as
annotation, with the piece scale supplied from scene truth. It reports both the selected strategy and the method
actually used in that oracle run; its fallback can differ from the original annotation because the scale differs.
The threshold stage is scored before its candidate splitter. It only measures outside-board detection and is
unavailable if a loose-piece truth bounding-box center falls inside the board, or the saved algorithm is unknown;
the cumulative detection report still scores the saved annotations. Older stage reports that called the
warm-table detector regardless of the selected strategy must not be used to compare strategies.

The first evaluation-driven fixes preserve pixel centers during cutout-mask supersampling and allow
small board crops to enter seam-grid counting. Counting may upsample by at most 3x when the shortest
dimension cannot accommodate four minimum-pitch cells; larger-image behavior and seam-evidence gates
are unchanged. Upsampling does not recover missing photographic detail or guarantee a correct grid.

To rerun only selected stages on saved scene data, without regenerating or changing annotations:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate stages path\to\scene-ground-truth.json path\to\annotations.json -stage touching-split -stage cutout-export -json
```

Omit `-stage` for all stages. Names are `rectification`, `loose-detection`, `touching-split`, `cutout-export`,
`board-segmentation`, `reference-refinement`, `grid-inference`, `occupancy`, `board-tracing`, and
`end-to-end-masks`. The report is saved beside the annotations as `annotation-stage-evaluation.json`.
Library callers use `SyntheticPuzzle.evaluateAnnotationStages(truth, annotations[, stages])` and receive an
immutable native-free `AnnotationPipelineEvaluation`.

To compare touching-piece splitters on **the same saved scene**:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate splitters path\to\scene-ground-truth.json path\to\annotations.json -json
```

This saves `touching-splitter-evaluation.json` beside the annotations: an array of named
`none`, `color-watershed` and `distance-partition` reports. Library callers use
`SyntheticPuzzle.evaluateTouchingSplitters(truth, annotations)`. Each method receives the same
connected components of the exact loose-piece silhouette union and truth-derived piece scale.
`none` is the unsplit baseline; color watershed uses photo gradients; distance partition assigns
foreground pixels to their nearest distance-transform seed without color. The splitting methods
share existing piece-count/seed and minimum-area/coverage gates.

Read `objectF1` (one-to-one matches at IoU >= 0.5; misses and extras lower it), precision, recall,
conditional `meanMatchedIou`/`matchedBoundaryF1`, and `contactRecall` together. Contact recall is
omitted when no contacting truth pieces exist; explicit contact pairs and clustered groups both count.
Full silhouettes are scored, including occluded
regions. This is an **isolated synthetic comparison**, not detector performance or real-photo
accuracy. A `FAILED` report produces a nonzero exit status. No annotation outputs or solver
behavior change; production continues using color watershed.

The [14-case results and decisions](REQUIREMENTS.md) include spaced controls, touching pairs and
clusters with white/procedural artwork. See [raw scores](docs/experiments/issue7/splitter-scores.json)
and [same-scene before/after outputs](docs/experiments/issue7/same-scene-splitters.png).
The shape-only method found every contact-pair piece in this sample but also over-split single pieces;
the comparison does not justify changing the default.

Scene generation and evaluation accept `-arrangement spaced|touching|clustered` (default `spaced`). Touching deliberately
brings a loose-piece pair into silhouette contact, retains separate truth polygons, and records contact evidence.
It fails if contact cannot be created safely or fewer than two loose pieces remain. This is a contact fixture,
not a model of stacked/occluded pieces.

`clustered` is opt-in **natural scatter**: seeded irregular clumps of 2–4 pieces, biased toward 3–4-piece
groups to make the scatter denser; a group may stop at two when clearance prevents another safe attachment.
Clumps include silhouette contact and a few mild partial overlaps. Unattached pieces retain their spaced
positions. Pieces stay off the box and board unless `-board-pieces` explicitly places some on the unfinished
puzzle; those board pieces are not moved into desk clumps. The layout caps the sum of pairwise overlap at
15% of each full piece area, so no piece is fully hidden and at least 85% remains visible. Impossible
layouts and fewer than two loose pieces fail explicitly. Orientations and rendering order are unchanged.

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar generate scene natural-scatter -image artwork.jpg -pieces 300 -seed 42 -completion 50 -megapixels 1 -arrangement clustered
```

`scene-ground-truth.json` retains **full**, not visibility-clipped, plane/photo silhouettes. `clusters`
lists clump IDs; `occlusions` records each piece's zero-based `drawOrder` (later pieces draw on top),
`fullAreaPixels`, union `occludedPixels`, `visiblePixels`, and `occludingPieceIds`. Counts are binary
desk-plane silhouette pixels before projection/camera processing, not photo-pixel estimates.
Existing IoU/boundary evaluation still compares full silhouettes; occluded regions can therefore lower
scores even when visible segmentation is correct. No visible-mask correctness or physical stacking claim
is made. This mode changes only loose-piece placement, not the renderer, artwork, or oracle solve data.

Example comparison with the same artwork, seed 42, 300 pieces, 50% completion, and 1 MP:
149 of 150 loose pieces formed 52 clumps; 18 pieces had partial occlusion, with at least 96.59% visible.
Board, box, camera transforms, placed-piece truth, and loose ID/draw order were unchanged. These are
layout observations for one synthetic scene, not detection-accuracy measurements.

For a repeatable tuning/holdout matrix:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate annotation-suite annotation-suite -white -pieces 16 -seed 42 -completion 50 -megapixels 1
```

The suite runs three consecutive seeds across all three cut styles and spaced/touching arrangements (18 scenes).
It deliberately excludes clustered occlusion cases; evaluate those separately with `evaluate annotation -arrangement clustered`.
The first two seeds are tuning cases; the third is a held-out check. It saves every scene, annotation and stage
report plus `annotation-suite.json`, retaining failed cases explicitly. Repeat with different sizes, completion
levels, resolutions and `-image` artwork; compare `-annotation-algorithm auto` and `threshold` on the same matrix.
Do not supply `-cut` or `-arrangement` to the suite; it varies them itself. A held-out synthetic seed is not a
held-out real photograph, and tuning this limited renderer cannot establish real-world accuracy.

Initial before/after measurements used 16 pieces, 50% completion, seeds 42–44 and the full 18-scene
matrix per input mode. Scene images and scene truth were byte-identical across builds:

| Input | Exact-mask cutout IoU, before → after | Correct oracle grids, before → after |
| --- | --- | --- |
| White, 0.3 MP | 0.8805 → 0.9006 | 0/18 → 18/18 |
| Local generated artwork, 1 MP | 0.9282 → 0.9387 | 0/18 → 12/18 |

The held-out seed's six grids were correct after tuning in each mode. Cumulative cutout fidelity also
improved (white: 0.8633 → 0.8828; artwork: 0.8859 → 0.9048), while detection precision/recall and board
mask IoU were unchanged. An additional 18 white scenes with 36 pieces, 75% completion, 0.6 MP and
seeds 100–102 produced 18 correct oracle grids; these are a generalization check, not another
before/after comparison. In that run, low-resolution white-board segmentation was weak, and reference refinement
was unavailable throughout the 36 compared scenes. This is an initial tuning pass, not an optimum
for every stage or evidence of real-photo accuracy.

For low-resolution board crops, GrabCut now upscales the context when its shortest dimension is below
100 pixels, by at most 3x and without exceeding 1600 pixels on the longest side. It uses linear
interpolation for upsampling and maps the mask back to board coordinates. This compensates for
GrabCut's tendency to absorb small table gaps into foreground; it does not restore lost image detail.

An evaluation against the seeded-table renderer used 16 pieces and 50% completion, with loose pieces
on the board enabled (now `-board-pieces`). It predates the selectable annotation detectors, so
cumulative results describe the earlier pipeline. Each row contains 18 paired, byte-identical
scene/truth inputs over three cuts and both arrangements. The last seed in each row is held out:

| Scene | Seeds | Oracle board IoU, all | Oracle board IoU, held out | Cumulative board IoU, all |
| --- | --- | --- | --- | --- |
| White, 0.3 MP | 42–44 | 0.7871 → 0.9031 | 0.9257 → 0.9683 | 0.7538 → 0.8585 |
| Generated artwork, 0.3 MP | 100–102 | 0.6439 → 0.8395 | 0.6689 → 0.8587 | 0.5801 → 0.8147 |
| Same artwork, 1 MP | 42–44 | 0.8830 → 0.8830 | 0.9285 → 0.9285 | 0.8507 → 0.8507 |

Both low-resolution groups improved in 17/18 cases; the other cases regressed by 0.0023 and 0.0024
IoU respectively. Artwork 0.3 MP mean oracle recall fell from 0.9468 to 0.9137 even as precision rose
from 0.6792 to 0.9223. Average isolated segmentation time increased from about 0.12–0.14 s to
0.95–0.96 s on this machine, under concurrent benchmark load; these are indicative, not a controlled
performance benchmark. White seed 44 still detected no loose pieces, and touching, textured and
real-photo failure modes remain. GrabCut's random initialization also affects results: a full test
run scored the white seed 42 classic fixture at 0.571 IoU despite upsampling. The regression test
fixes the OpenCV random seed to check one reproducible initialization; these aggregate results do not
measure variation across random initializations. The local artwork is a generated 1024×1024 colored-ellipse image
(SHA-256 `f101122b30b15e44e49d787d254dfc0d6e18a9aea091937cc8651d68df4e2fba`).

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate annotation annotation-eval -white -pieces 16 -seed 42 -completion 50
```

`evaluate annotation` generates and annotates one scene without running any solvers. It reports detection
precision/recall, matched-pair IoU and boundary scores, missed and extra IDs, inferred-grid accuracy and
annotation timing. The JSON report includes scene dimensions for comparisons across `-megapixels` settings.
The console lists the ten lowest-IoU matches; `-json` includes every match. An output
directory retains the scene, annotations, cutouts and `annotation-evaluation.json` (replaced on another run);
without one, generated files are deleted. Generation options and defaults match `evaluate scene`;
`-algorithm` and `-repeat` do not apply. Scene regions are supplied from ground truth, so this does not
evaluate region selection. Overlap and boundaries compare source-photo polygons, not exported PNG alpha masks.
Matching is greedy one-to-one at 0.5 IoU. Match and boundary scores exclude misses and extras, which are reported
separately. Use multiple seeds and validate with real photos.

### End-to-end photographed-scene evaluation

Unlike `evaluate puzzle`, `evaluate scene` runs ordinary photo annotation and then assembly from the detected cutouts, inferred grid and foreground. It never replaces solver inputs with generated truth.

Use at least a 4-by-4 puzzle; smaller generated grids are below the current photo grid estimator's minimum. Every run annotates the newly rendered scene.

The report separates detection precision/recall, matched-pair IoU and boundary F1 (2-photo-pixel tolerance), inferred-grid correctness, `groundTruthAgreement`, each algorithm's actual public `readiness`, assembly metrics, independent `validation`, stage errors and timings. Boundary scores are conditional on matched pairs; misses and false detections remain visible in detection precision/recall. Ground-truth inventory/grid agreement is evaluation-only, not computational readiness. Missing reference artwork is not a failure for shape-only algorithms.

Detected-to-truth IDs and scene geometry are used only for scoring. Positions use the actual annotated board dimensions, and pose scoring accounts for canonical cutout orientation and saved coordinate transforms. Unavailable orientation evidence produces null pose metrics, not invented rotations. Completion, truth-correctness and geometric consistency remain separate. Like `evaluate puzzle`, each applicable solver receives a warmup and 1-10 measured repetitions (`-repeat`); unsupported algorithms are identified, and processing failures produce a nonzero exit status. Timing excludes publication and animation; preflight and annotation remain visible in total runtime.

Real-world table variation, clustered-piece detection accuracy and held-out real photographs remain unverified. On Windows, use reasonably short output and temporary paths because native image codecs can fail on long filenames.

By default, `solve` uses `reference-image-board-corrected.jpg` when `annotate` produced it, otherwise it uses `reference-image.jpg`; pass a different reference-image path or `choose` to select another. It loads `annotations.json`, the rectified workspace, and the canonical piece cutouts, then writes `matches.json` back into the annotation folder. `boardSlotSuggestions` and `boardSlotReport` contain selected assembly placements, not ranked alternatives. The saved grid and board foreground mask are required; missing or inconsistent inputs cause an error. The foreground mask is approximate and may include stray pieces. Placements are experimental and unconfirmed, and scores are not calibrated probabilities. Annotations in the previous format are not supported.

`solve` also writes `solve-suggestions.mp4`, showing the globally assigned board-slot suggestions within the rectified workspace image at 15 frames per second and up to 1080p. The video shows the workspace alongside an uncluttered close-up of the original slot, the placed piece, and a light outline. OpenCV needs an MP4-capable video backend and MPEG-4 (`mp4v`) encoder on the host; if unavailable, the command reports an error. Add `-gif` after the annotation folder (and optional reference path or `choose`) to produce `solve-suggestions.gif` instead. In the overview, each source piece and its suggested gap gain matching colored outlines and a connecting line; the outlines and line remain visible afterward. Flipped suggestions are marked `FLIP` and show the observed back mirrored; their actual front artwork is unknown. New annotations use persisted piece transforms and scales. Legacy photo pieces use the estimated board-piece size (or detected grid pitch), not the gap size, and unusually large candidates are capped using their rotated silhouette. Generated cutouts retain their known board scale. Full-size pieces that fail the animation overlap check are omitted rather than shrunk to fit. If a legacy photo has neither estimate, rendering preserves its displayed workspace size and reports the fallback. The selected loose-piece region must include the suggested board locations. These are unconfirmed guesses, not necessarily correct placements. If there are no board-slot suggestions, the animation says so instead. The overview uses an inpainted approximation of the workspace behind moved pieces.

MP4 and GIF animations show the initial workspace followed by one completed placement per frame, without intermediate movement. Every placement is included, with no frame or duration cap; a 1,023-piece solve produces 1,024 frames (about 68 seconds). GIF delays approximate the same 15 FPS pace. Rendering reports completed and total frames, percentage, and average rendering FPS.

Videos and `boardSlotSuggestions` preserve the solver's selected-placement order. Zolver uses its final assembly order, excluding undone attempts; PuzzleSolver follows first participation in accepted merges.

The video displays the selected algorithm and the current suggestion's match score from 0 to 1. The score is a ranking score, not a probability, and it is not recomputed after the placement is refined.

Related solvers cover different parts of the problem: [puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) emphasizes scanned piece silhouettes, edge compatibility, artwork matching, and user confirmation; [Alya0's solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) uses contours, edge types, and optional SIFT hints. These systems solve piece matching/assembly and do not directly establish boundaries between adjacent empty board slots.

Run `java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar help` to see all commands.

The [Alya0 Jigsaw Puzzle Solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) is useful inspiration for a later stage: it separates the preprocessing/contour-finding problem from edge and image-feature matching. Its Python implementation is not used as a dependency here; this Java prototype starts with user-guided regions and its own OpenCV contour pipeline.

## Experimental packaged forest detector

The internal library API `RefinedForestDetector.detectUnrefined` returns the forest's
photo-space outlines; `detectRefined` applies selective image-only boundary refinement
to the same candidates. Both take an 8-bit BGR `Mat` and optional inclusion, board
exclusion, and reference exclusion polygons. The caller must release every returned
`MatOfPoint`. They do not select a detector or implement fallback policy. Invalid
arguments throw `IllegalArgumentException`; model loading and native inference errors
are reported as `IOException`. If more than 1,500 components pass the candidate
filters, either method throws `CandidateLimitExceededException` instead of returning
a truncated result.

Both methods use the same packaged checkpoint (SHA-256
`24b286f3566cdf414616a029d68eec5d850c59662380161ecb7fdd29bb26ed16`).
Git stores the original CRLF checkpoint without newline conversion; Maven copies
it unfiltered.
OpenCV requires a filename to load it, so loading needs write access to
`user.home\.jigsaw-solver\model-cache`; the staged file is deleted after loading.
The model was trained on three separate synthetic scenes, not benchmark or user
photos, with CC0 tabletop texture and generated artwork. See
`META-INF\NOTICE-refined-forest-model.txt` and the adjacent provenance JSON for
training seeds, fingerprints, licensing and configuration. To reproduce it on Windows
with OpenCV 4.9.0 and the renderer at commit `46172cc`, build with
`mvn -DskipTests package` and run `solver-lib\experiments\train-annotation-rtrees.ps1`
with a fresh output directory. Exact bytes can depend on platform and renderer.
This synthetic-trained classifier can miss pieces or merge tabletop with similarly
colored pieces; selective refinement can also be unsuitable, so callers should assess
results and retain their own fallback policy.

## Tests, coverage, and performance benchmarks

Run the full test suite and generate JaCoCo line/branch coverage reports with:

```powershell
mvn clean verify
```

GitHub Actions runs headless verification for the library on Linux with Java 17 and for the full
reactor on Windows with Java 21, on pushes and pull requests. The Windows job tests the CLI and its
MP4 rendering; the bundled Linux OpenCV runtime lacks the required video backend, so Linux does not
run the CLI tests. CI uploads test/coverage reports and the Windows CLI JAR as workflow artifacts.
The Maven quality gates include Spotless, PMD/CPD and Error Prone; JaCoCo reports coverage but does
not currently enforce a minimum. CI also compiles the optional benchmark sources in each job's scope.

On pushes to `main` and same-repository pull requests, CI first runs `spotless:apply` and
`spotless:check`, committing and pushing Java formatting fixes only when needed. Fork PRs remain
check-only, without write credentials. Other analyzer findings require manual
fixes; the formatter does not suppress them. Pushes are never forced: a newer branch commit or a
branch rule blocking the bot's push fails the job explicitly.

The built-in GitHub token does not automatically run another workflow for its formatting commit
(a follow-up PR run may require approval). This run
therefore verifies the formatted SHA itself (merged with the PR base for PRs) and publishes
`CI / formatted commit` on that SHA. Use that status as the required check for auto-formatted branches,
and allow the Actions bot to push if repository branch rules would otherwise block it. No additional
token is required. The formatting script's regression tests run with
`node --test .github/scripts/format-and-push.test.cjs`.

The image-library coverage report is written to `solver-lib\target\site\jacoco\index.html`; the CLI report is in `solver-cli\target\site\jacoco\index.html`. Swing selection behavior is tested through its panels; dialog-launch tests are skipped when running without a desktop.

`mvn clean verify` also runs PMD and its duplicate detector (CPD) and fails on violations of [config/pmd/ruleset.xml](config/pmd/ruleset.xml); see [REQUIREMENTS.md §0.3](REQUIREMENTS.md#03-quality-gates-linting-and-coverage). To run only those checks, use `mvn test-compile pmd:check@pmd-check pmd:cpd-check@cpd-check`.

The optional JMH benchmarks use deterministic synthetic workspaces with 80 and 900 piece-shaped contours. Their setup checks candidate counts before timing:

```powershell
mvn -Pbenchmarks '-DskipTests' package
$jar = "solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar"
java -cp $jar org.openjdk.jmh.Main PieceDetectorBenchmark -wi 3 -i 5 -f 2
java -cp $jar org.openjdk.jmh.Main LoosePieceDetectionBenchmark -wi 3 -i 5 -f 2
```

`BoardRefinementBenchmark`, `BoardSlotMatcherBenchmark`, and `FillHolesBenchmark` cover image-library operations and run the same way.
`FillHolesBenchmark` compares the original and optimized contour drawing on synthetic masks with 100 and 900 holes.

`EndToEndBenchmark` times `annotate -silent` and `solve` on a photo with saved selections, and records a hash of every output file and each console line. Use `-` instead of the photo path for solve-only trials on a saved generated puzzle; the harness copies the referenced annotation-history reports and artifact run into its disposable output, leaving the input puzzle untouched. For MP4 output it hashes only the decoded last frame. It normalizes only run paths and cache fingerprints in JSON; report fields and non-JSON artifacts remain part of the comparison. Pass an earlier manifest as the last argument to fail if the output changed:

The saved annotations must use the current format. The consolidated JSON and run folders intentionally differ from the old output format, so create a new baseline after upgrading.

```powershell
mvn -Pbenchmarks -DskipTests package
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work before.txt
java -cp solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\annotations.json work after.txt before.txt
```

The default OpenCV thread count is unchanged unless `-Dbenchmark.opencv.threads=N` is explicitly passed; an override is restored after the trial. Use a separate JVM to compare settings serially. `-XX:ActiveProcessorCount=N` is a JVM-level control for Java worker pools that size themselves from `Runtime.availableProcessors()`; it is independent of the benchmark-only OpenCV override:

```powershell
$jar = "solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar"
$small = "data-9\annotations.json"
$annotations = "data-500\annotations.json"
$work = "thread-bench"
java -jar $jar generate puzzle data-9 -white -pieces 9 -seed 42 -completion 50
java -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $small $work $work\small-default-a.txt
java -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $small $work $work\small-default-b.txt $work\small-default-a.txt
java -jar $jar generate puzzle data-500 -white -pieces 500 -seed 42 -completion 50
java -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $annotations $work $work\default.txt
java -Dbenchmark.opencv.threads=1 -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $annotations $work $work\native-1.txt $work\default.txt
java -Dbenchmark.opencv.threads=4 -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $annotations $work $work\native-4.txt $work\default.txt
java -XX:ActiveProcessorCount=4 -Dbenchmark.opencv.threads=4 -cp $jar com.jigsaw.solver.cli.EndToEndBenchmark - $annotations $work $work\java-workers-4.txt $work\default.txt
```

The 9-piece case is a quick full-output identity preflight. The 500-piece generated puzzle has 506 pieces and about 253 loose pieces at 50% completion; use it for the serialized larger-scale stage/timing trial, with an explicit stop budget. Do not run 1023-piece solves unbounded. Run one case at a time on the same machine/JDK. A thread-count comparison that changes numerical image-processing results is an output difference, not something to normalize away.

Use the same JDK, benchmark parameters, and machine when comparing revisions; performance on synthetic images may not predict end-to-end photo-processing time. Add `-prof gc` to either JMH command to report allocation rates alongside throughput.

For the issue #6 stage comparisons, put an unchanged baseline **library** first on
the classpath, followed by the candidate benchmark-profile CLI JAR. This runs identical
benchmark code against different production code. Use a baseline with the current
`solve.search` package (the recorded baseline is `9e55e9c`), not an older package layout:

```powershell
$baselineLib = "C:\bench\baseline\solver-lib\target\solver-lib-0.1.0-SNAPSHOT.jar"
$jar = "solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar"
java -Xmx4g -cp "$baselineLib;$jar" org.openjdk.jmh.Main BestBuddyFrontierBenchmark.select -p side=32 -wi 0 -i 2 -f 1
java -Xmx4g -cp $jar org.openjdk.jmh.Main BestBuddyFrontierBenchmark.select -p side=32 -wi 0 -i 2 -f 1
java -Xmx4g -cp "$baselineLib;$jar" org.openjdk.jmh.Main BoardCutoutBenchmark.evidenceAndCutout -p size=7723x4900 -p refinedMask=false -wi 1 -w 1s -i 3 -r 1s -f 1
java -Xmx4g -cp $jar org.openjdk.jmh.Main BoardCutoutBenchmark.evidenceAndCutout -p size=7723x4900 -p refinedMask=false -wi 1 -w 1s -i 3 -r 1s -f 1
```

Run serially, with short work/temp paths on Windows. The frontier excludes fixture
construction; neither stage percentage is a whole-operation gain. See the
[issue #6 results and limitations](REQUIREMENTS.md#issue-6-bounded-distance-cache-and-png-reuse),
including the bounded large solve, unchanged-output checks and the current saved-photo
baseline failure. Use normal `clean verify` for production quality gates and
`-Pbenchmarks package` for the optional executable; full benchmark-profile `verify`
still reports SpotBugs findings in generated/framework benchmark code.

Optimizations tried and not adopted (measured with `EndToEndBenchmark` on one real photo, 14-core/28-thread machine):

- 28 per-piece workers: slicing improved slightly over 14, but slot matching took about 60% longer.
- Splitting touching-piece blobs in parallel: saved less than 1 s.
- Exporting piece cutouts in parallel: saved about 1.5 s, too little to justify the code.
- Running the two refinement evidence blurs concurrently: faster in a microbenchmark, no end-to-end gain.
- Blurring one weight channel instead of three in the refiner: not bit-identical.
- Reusing decoded photos: the large photo is already decoded once; skipping the JPEG round-trips of intermediate images would change pixels.

Issue #33's first isolated experiment removes the duplicate alpha `Mat` clone used only while
building a four-channel piece image. Zulu OpenJDK 17.0.14 on an Intel i9-9940X (14 cores,
28 threads), JMH 1.37, one fork, 3 warmups and 5 single-shot measurements compared the old
clone-based merge with the direct-channel merge. The 256×256 fixture improved from 0.179 ms
to 0.128 ms (28.5% lower); the 1024×1024 fixture improved from 5.816 ms to 4.591 ms
(21.1% lower). A regression test compares every old/direct BGR-alpha byte and confirms the
alpha input is unchanged. This is a synthetic merge-stage result, not an end-to-end annotation
or solve claim. Reproduction:

```powershell
mvn -pl solver-lib -Pbenchmarks test-compile
mvn -pl solver-lib -Pbenchmarks dependency:build-classpath "-Dmdep.outputFile=target/benchmark-classpath.txt" "-Dmdep.includeScope=compile"
$cp = 'solver-lib\target\classes;' + (Get-Content 'solver-lib\target\benchmark-classpath.txt' -Raw).Trim()
java -cp $cp org.openjdk.jmh.Main PieceImageExporterBenchmark.merge '-p' 'side=256,1024' '-p' 'implementation=baseline' '-wi' '3' '-i' '5' '-f' '1'
java -cp $cp org.openjdk.jmh.Main PieceImageExporterBenchmark.merge '-p' 'side=256,1024' '-p' 'implementation=candidate' '-wi' '3' '-i' '5' '-f' '1'
```

## Supplied sample puzzle

A reverse-image search of the partially completed puzzle identified it as Thomas Kinkade Studios' **MARVEL: Iron Man**, a 1,000-piece Schmidt puzzle (EAN 4001504599607). A matching full-image product photo is available from [Puzzle-USA](https://www.puzzle-usa.com/kinkade-marvel-iron-man-1000-pieces-schmidt); a local copy used for the sample run is in `jigsaw-output\reference-official.webp`.

## Current prototype limits

- Piece contours are found with OpenCV edge processing and geometric filters inside a user-selected region. Busy backgrounds, touching pieces, glare, shadows, and incomplete region selections can cause missed pieces or false detections.
- Reference-color scoring requires the printed side of a loose piece to be visible and an accurate reference image of the same puzzle. Back-side-only pieces cannot be matched by artwork.
- Reference extraction returns geometric candidates for review; it does not perform OCR or automatically recognize the correct candidate. Use manual selection or supply a known reference image when the automatic crop is wrong.
- Assembly is heuristic; backs-up or occluded pieces and inaccurate annotations can lead to incorrect suggestions.
- This milestone is a CLI, not an Android, Windows desktop, or live-camera AR app. The pure-Java core is the shared foundation for those clients.

OpenCV Java desktop bindings are provided by [OpenPnP's OpenCV package](https://github.com/openpnp/opencv). The CLI supplies the desktop OpenCV loader and AWT-based animation renderer; Android integration requires platform-specific adapters and has not been validated.

## Experimental piece-cutout cleanup (issue #34)

Cleanup is **not enabled in `annotate` or `solve`**. The isolated comparison tool uses
the saved photo/canonical transforms and original PNGs, protects the interior, and
applies a two-pixel trimap GrabCut band with one iteration. It rejects a result that
removes more than 1.5% of original alpha mass or creates another significant component.
These guards reduce damage but do not prove tab preservation.

```powershell
mvn -pl solver-cli -am package '-DskipTests'
$cp = 'solver-cli\target\test-classes;solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar'
java -cp $cp com.jigsaw.solver.cli.CutoutCleanupExperiment jigsaw-generated cutout-comparison
```

Use an existing **current-format photo annotation folder** and a new output folder.
The tool writes byte-identical `before` copies, independent `after` cutouts and
`cleanup-report.json`; it never replaces annotations or creates a solve-ready dataset.
Missing transforms, bad images, duplicate IDs and existing output folders fail explicitly.
The tool resets native RNG before each cutout in its own JVM. Timing is cleanup-only,
not annotation or solve performance.

On 141 held-out generated cutouts, guarded GrabCut removed 12.43% of strict weighted
non-piece spill while retaining 99.84% of baseline true-piece mass (worst 98.73%).
Ignoring a one-pixel boundary uncertainty band, it removed 19.44% of definite spill
and retained 99.96% of definite piece mass. The independent small scene retained
99.87% (worst 98.61%). Real photographs have no labelled truth, so no real accuracy
claim is made. More aggressive methods are rejected because their averages hide
damaged individual pieces.

![Representative before/after cutouts, including worst losses](tools/issue34-cutout-comparison.png)

[Exact comparison data](tools/issue34-cutout-comparison.csv) and the requirements'
issue #34 decision record describe the rejected approaches and evaluation limits.
