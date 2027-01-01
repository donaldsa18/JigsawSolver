# Jigsaw Solver Design

This document describes the implementation that exists in this repository. It complements
[REQUIREMENTS.md](REQUIREMENTS.md), which is the source of truth for product behavior and
acceptance criteria. The design is for Java 17+ developers who need to understand or recreate the
application.

## 1. System goals and boundaries

Jigsaw Solver has two deployable modules:

- `solver-lib` provides reusable image-processing and puzzle-assembly APIs.
- `solver-cli` adapts the library to desktop Java, command-line arguments, Windows/macOS/Linux
  OpenCV native loading, file selection, console progress, and MP4/GIF rendering.

The library is not a UI framework. It accepts file paths and a caller-owned region selector, and
it accepts a caller-owned solve renderer. The CLI supplies both adapters. Java-only domain types
in `com.jigsaw.solver.core` do not depend on OpenCV or UI classes.

Native OpenCV types are implementation details of `solver-lib`. Public APIs expose paths,
immutable Java records, piece and slot geometry, coordinate transforms, readiness reports,
and progress callbacks. Internal types must not be consumed as supported client APIs.

## 2. Module structure

The Maven reactor is:

```text
JigsawSolver/
  solver-lib/
  solver-cli/
```

### 2.1 `solver-lib`

Public entry points are in `com.jigsaw.solver.image`:

- `JigsawImageService` performs annotation and solving.
- `PuzzleReadiness` and `PuzzleNotReadyException` provide native-free preflight data and errors.
- `RegionSelector` collects board, loose-area, and optional reference regions.
- `SolveRenderer` receives typed solve geometry and writes an external representation.
- `OpenCvRuntime` initializes or supplies platform-native OpenCV.
- `SyntheticPuzzle` generates and evaluates deterministic synthetic puzzles and scenes.
- `CoordinateTransform`, `CoordinatePoint`, `PieceGeometry`, and result records preserve
  coordinate-space boundaries.

Implementation packages are under `com.jigsaw.solver.image.internal`:

| Package | Responsibility |
| --- | --- |
| `annotation` | Region orchestration, annotation strategies, and board-detector coordinate adapters |
| `detection` | Image-only piece detectors, masks, contours, splitting, filtering, and cutouts |
| `board` | Board analysis, foreground masks, grid/slot inference, and gap traces |
| `reference` | Artwork extraction, registration, rectification, and calibration |
| `geometry` | Perspective and coordinate helpers |
| `opencv` | Shared native Mat and image operations |
| `run` | Cache fingerprints, history, atomic publication, and solve runs |
| `solve` | Readiness, preparation, board matching, validation, and file adapters |
| `solve.contour` | Shared contour edges, extraction, assembly, and contour models |
| `solve.search` | Shared best-buddy, loop, and genetic assembly search |
| `solve.bestbuddy` | Best-buddy contour assembly |
| `solve.loop` | Closed-loop constraint assembly |
| `solve.genetic` | Deterministic bounded genetic assembly |
| `solve.puzzlesolver` | Joe Zeimen-style port with MIT-license provenance |
| `solve.zolver` | Border-first unstarted-puzzle assembly |
| `solve.pipeline` | Solver dispatch and contour solve stages |
| `synthetic` | Generated puzzles, scenes, truth, and evaluation |
| `model` | Saved annotation result types independent of processing |

`BoardReferenceLoosePieceAdapter` and `BoardShadowAnnotationAdapter` belong in `annotation`:
they coordinate selected regions and map detector results to annotation coordinates.
Their image-only board-reference and board-shadow detectors remain in `detection`.

Domain types in `com.jigsaw.solver.core` represent pieces, assembly summaries, normalized bounds,
and assembly validation. They are reused across library and CLI code without native dependencies.

### 2.2 `solver-cli`

`JigsawSolverCli` parses commands and delegates to the library. `EvaluateCommand` owns solve,
scene, annotation-stage, touching-splitter, and annotation-suite evaluation.

The CLI is divided by adapter responsibility:

- `cli.desktop` selects reference, board, and loose-piece regions and refines board corners.
- `cli.runtime` locates OpenPnP OpenCV native assets and maintains a per-user native cache.
- `cli.render` renders solve animations and owns desktop frame generation.
- `cli` root classes perform argument parsing, progress reporting, MET artwork download,
  evaluation, and packaged-JAR smoke verification.

The shaded executable is `solver-cli/target/solver-cli-0.1.0-SNAPSHOT.jar`.

## 3. Public workflows

### 3.1 Annotation

1. `JigsawImageService` validates and fingerprints the photo.
2. It either calls `RegionSelector` or loads saved regions for silent annotation.
3. It computes an annotation cache key from photo and selected-region fingerprints, output
   metadata, annotation algorithms, compiled code, and runtime identity.
4. If a cached report and required preview exist and `-force` is not set, it returns the cached
   result.
5. Otherwise, `DatasetAnnotationTool` processes the loaded photo, rectifies the workspace, processes the
   reference and board, detects and splits piece candidates, exports cutouts, and prepares
   board traces and previews.
6. `RunPublication` writes a temporary run and atomically publishes the report and artifacts.

Outside-board annotation supports `GRABCUT`, `AUTO`, and `THRESHOLD`. Board annotation supports
`THRESHOLD`, `SHADOW`, `REFERENCE`, and `NONE`. These choices are independent of the solver
algorithm.

Annotation strategies return typed outcomes: produced candidates (including a successful empty
list), unavailability that permits fallback, or a failure that stops the strategy chain.
Candidate outcomes own native contours until closed or transferred to a caller.

#### Annotation stage contract

`ProcessingStage` callbacks mark entry into work; they are not completion signals or resumable
checkpoints. The annotation data flow is:

| Stage | Inputs | Outputs |
| --- | --- | --- |
| `RECTIFY_WORKSPACE` | Photo and selected board/loose-piece regions | Rectified workspace, exclusion polygons, and photo/workspace transforms |
| `DETECT_PIECES` | Workspace image and selected/excluded regions | Outside-board detection result and estimated piece size |
| `CUT_PIECES` | Photo, workspace, size estimate, and selected detector outcomes | Piece candidate annotations and cutout artifacts |
| `PREPARE_BOARD` | Photo, selected board, annotations, and pending board cut | Board image and background-removed board artifacts |
| `REFINE_BOARD` | Board foreground and optional registered reference | Corrected reference and refinement evidence; omitted when no reference is selected |
| `TRACE_BOARD` | Board masks, cutout annotations, and piece-size estimate | Board trace report and trace evidence |
| `WRITE_PREVIEWS` | Photo, workspace, masks, and candidate annotations | Loose-piece and annotation previews |
| `PUBLISH_ANNOTATION` | Processed annotations and temporary artifacts | Current `annotations.json` and the published run directory |

`REFINE_BOARD` is conditional; the other processing stages run in order. A failure is surfaced by
the operation and prevents later stages and publication. Current reruns are whole-operation only:
the cache key includes the photo, selected regions, algorithm choices, compiled library/dependency
code, and runtime identity, while reuse also checks the report and published artifact fingerprints.
Any cache miss reruns all processing stages. Per-stage checkpointing and invalidation are not
implemented; publication remains transactional.

Reference registration tries ORB first, then mutual-nearest SIFT matches if ORB is rejected;
both use the same spatial, geometric and held-out checks. Reference calibration never applies
unsafe optical flow, but can retain a separately validated homography and color correction.
In that case, board refinement only restores color/texture-compatible regions and preserves
original foreground, partial alpha and uncertain reference coverage. It does not snap edges
or recalibrate restored pixels. Proposals changing more than 35% of the board are rejected;
the quality artifact records registration attempts, flow safety and the refinement mode.

The result is `annotations.json` plus a run-specific artifact directory. The report records
piece candidates, estimated piece size, board and loose regions, reference availability,
board traces, coordinate metadata, selected algorithms, and actual outside-board method.

### 3.2 Readiness

`inspectReadiness(annotationDirectory, options)` performs preflight using native images and returns
a native-resource-free result. It:

1. Reads and validates `annotations.json`.
2. Resolves the artifact directory and optional reference override.
3. Validates the saved grid, occupancy, inventory, cutouts, scales, and board masks.
4. Returns immutable grid, cell, capability, inventory, and issue data.

Blocking issues make `solve` throw `PuzzleNotReadyException`. `INVENTORY_MISMATCH` may be
provisional for contour solvers that explicitly support partial assembly.

Readiness never substitutes ground-truth piece IDs or repairs missing grid data.

### 3.3 Solve

1. Load and validate the saved annotation.
2. Prepare a `PreparedPuzzle` containing the grid, occupancy, cutouts, scales, and fixed
   placements, without artifact names or native ownership escapes.
3. Dispatch to `zolver`, `puzzlesolver`, `best-buddy`, `loop-constraints`, or `genetic`.
4. Screen placements against board geometry and overlap.
5. Build typed candidate and suggestion records.
6. Optionally run a post-solve artwork diagnostic.
7. For the file-backed `solve`, render an animation through the supplied or discovered renderer,
   then publish `matches.json`. A renderer is required for this workflow.

The public service delegates saved annotation loading and artifact, artwork, and reference
resolution to the package-private `internal.solve.SolveInputLoader`. This file-backed boundary
returns the immutable `SolveInputs` contract; matching and run publication remain separate.

`solveWithoutPublishing` stops after typed computation. `measureAlgorithms` warms each
algorithm once and repeats 1-10 measurements without publication or rendering.

The default solver is `best-buddy`. Zolver requires an entirely unstarted board. The four contour
assemblers, including PuzzleSolver, may handle partial boards. Fixed placements are preserved.
The library does not claim heuristic suggestions are confirmed placements.

### 3.4 Rendering

`SolveRenderer.Request` contains the algorithm, selected output format, typed solve data,
piece and slot geometry, artifact paths, the board-to-workspace mapping, and a progress
callback. Desktop rendering is supplied through service-provider discovery or constructor
injection.

The desktop renderer creates MP4 by default or GIF by request. It starts from the current
workspace, then shows one placement per frame, without intermediate movement. It retains
source and destination outlines and the connecting line on later frames.

### 3.5 Synthetic evaluation

`SyntheticPuzzle` provides seeded puzzle generation, scenes, truth, and annotation and solve
evaluation. The CLI generates a grid with `classic`, `jittered-grid`, or `rounded` cuts,
with optional spaced, touching, or clustered loose-piece arrangements.

Evaluation outputs distinguish:

- detection misses and extras;
- matched IoU and boundary quality;
- grid inference and occupancy;
- solve position and rotation agreement;
- assembly coverage and neighbor agreement;
- independent geometry diagnostics;
- stage timings and explicit failures.

Synthetic measurements are not real-photo accuracy evidence.

## 4. Processing pipeline

The repository implements the following stage sequence:

1. **Intake:** read and validate the photo.
2. **Region selection:** obtain or reuse board, loose-area, and reference selections.
3. **Rectification:** map photo coordinates to rectified-board and rectified-workspace spaces.
4. **Reference processing:** extract, align, and where reliable, board-correct artwork.
5. **Piece detection:** run the selected outside-board strategy and optional board strategy.
6. **Cutout export:** produce canonical, transparent silhouettes and persisted transforms.
7. **Board processing:** remove table pixels, infer grid/occupancy, and trace gaps and seams.
8. **Preparation:** reconcile saved grid and inventory and validate assembly inputs. Native images
   are borrowed by the prepared puzzle and remain owned by the file-backed caller.
9. **Assembly:** search for placements and preserve fixed placements.
10. **Independent screening:** measure overlaps, board bounds, neighbor geometry, and support.
11. **Publication/rendering:** write atomic reports/artifacts and optional animation.

Many processing stages have focused tests and evaluation hooks. Native-heavy piece work is bounded and native
resources are released on success and failure. Coordinates must remain in named spaces:
source photo, rectified board, rectified workspace, canonical cutout, and reference image.

`evaluate splitters` compares unsplit, color-watershed, and distance-partition outputs on identical
scene-derived connected components and piece scale. Each native-free report retains misses/extras,
matched shape quality, object F1 and contact recall, including clustered group members. This isolates
splitting from detection errors; it does not change saved annotations or the production color-watershed
default, and does not establish real-photo correctness.

## 5. Data contracts

### 5.1 Annotation report

`annotations.json` is the current annotation format. It records:

- source photo name and dimensions;
- board, loose-region, and optional reference coordinates;
- estimated piece size;
- candidate polygons, bounds, cutout paths, and canonical rotations;
- coordinate metadata and transform matrices;
- reference availability and board/reference fingerprints;
- board traces and progress estimates;
- outside and board annotation algorithms and actual outside-board method;
- run identity and compact/per-run history.

Missing or malformed data must cause an explicit error or unavailable measurement. Previous
annotation formats are not loaded.

### 5.2 Solve report

`matches.json` records:

- the selected algorithm and associated annotation run;
- detected pieces and board/slot geometry;
- candidate and suggestion scores;
- rank, margin, target position, rotation and eligibility where available;
- assembly summary and independent geometry validation;
- optional artwork diagnostic and warning/partial-result details;
- run-specific report and animation paths.

Scores are uncalibrated ranking values unless an external calibrated model supplies them.
Unmeasured metrics are `null` in JSON and `NaN` in Java so they are not mistaken for zero.

### 5.3 Coordinate contract

The persisted coordinate metadata contains named forward transforms and dimensions; the public
transform type supports inversion.
The production transform implementation is native-free and validates:

- source and target spaces;
- source and target dimensions;
- affine/projective matrix shape;
- finite and nonzero scales;
- similarity-only cutout and board mappings.

Stale dimensions and unsupported projective/nonuniform cutout scales are rejected. Legacy
annotations without metadata use an explicit in-memory estimate rather than being silently
treated as validated geometry.

## 6. Persistence and run identity

Run publication writes all generated files to a temporary run directory. JSON and files are
published only after processing and rendering succeeds. Existing reports and artifacts remain
unchanged on failure.

Annotation run names contain:

- UTC timestamp to the second;
- Maven version;
- Git commit;
- JAR or library-class fingerprint;
- numeric same-second suffix.

Solve run names start with the associated annotation timestamp and add current build identifiers
and a unique solve suffix.

Each report has a `report` path for its complete snapshot and `previousRuns` entries that point
to earlier snapshots. Embedded legacy history is migrated on the next successful publication.
Existing run artifacts are retained.

Whole-operation cache fingerprints cover input files, regions, annotation artifacts, solve
options, generated output, compiled code, and Java/OS runtime identity. External native codec
changes or system configuration changes are not guaranteed to be detected, so `-force` exists.

## 7. Native resource and platform design

`solver-lib` declares OpenCV 4.9.0-0 as a provided dependency. It does not own desktop native
loading or UI.

`solver-cli` provides `OpenCvRuntime` through Java's service loader. It extracts the bundled
native library to a per-user cache, verifies size/CRC on subsequent runs, and falls back to
OpenPnP's temporary loader if caching fails. The cache roots are:

- Windows: `%LOCALAPPDATA%\JigsawSolver\opencv`
- macOS: `~/Library/Caches/JigsawSolver/opencv`
- Linux/other: `$XDG_CACHE_HOME/JigsawSolver/opencv` or `~/.cache/JigsawSolver/opencv`

Library clients may initialize OpenCV themselves or provide their own runtime. Desktop
selection and native loading are adapters, not library dependencies.

## 8. Build, test, and quality system

The root POM uses Java 17 as the release target and a Maven reactor with `solver-lib` and
`solver-cli`.

- Spotless formats production, test, and benchmark Java sources with the checked-in Eclipse
  profile.
- Error Prone runs with `-Werror`; only `ArrayRecordComponent` is disabled.
- PMD/CPD inspect production and test Java and exclude generated JMH sources.
- SpotBugs runs with max effort and low threshold.
- JaCoCo prepares coverage data and publishes reports during `verify`; the current build does
  not enforce the document's aspirational 80% line/70% branch targets.
- Maven package verifies the shaded JAR, CLI help, adapter discovery, and native loading.
- Checkstyle is not currently implemented.

CI runs Node tests for formatting automation, applies formatting only for main/same-repository
PR pushes, and verifies Linux Java 17 library builds and Windows Java 21 full builds. It also
compiles benchmark sources and uploads test/static-analysis reports.

Tests are JUnit 5 tests in matching packages, with external-client contract tests in a separate
package. Synthetic image tests are deterministic. File runs use temporary directories.

For release verification from the repository root:

```powershell
mvn "-Djava.awt.headless=true" clean verify
```

For a Windows packaged CLI:

```powershell
make.bat
```

For a clean headless test and coverage run:

```powershell
test.bat
```

## 9. Recreating the application

To recreate the current Java desktop prototype:

1. Create the Maven reactor and two modules described above.
2. Add the public Java-only domain types and public image-service records.
3. Add OpenCV 4.9.0-0 as a provided library dependency for `solver-lib`.
4. Implement public annotation and solve APIs first, with typed/native-free return values.
5. Implement region and coordinate metadata contracts before detector code.
6. Implement the run-cache, history, and atomic publication adapters.
7. Implement piece detection, cutout export, board tracing, and readiness reconciliation.
8. Implement and independently test the five solver dispatch paths.
9. Implement `SolveRenderer` and an external desktop renderer.
10. Implement CLI argument parsing, desktop region selection, native runtime loading,
    and synthetic generation/evaluation.
11. Add JUnit 5 tests alongside implementation packages, temporary-directory I/O tests,
    deterministic synthetic fixtures, and external-client boundary tests.
12. Wire Spotless, Error Prone, PMD/CPD, SpotBugs, JaCoCo, Maven package smoke checks,
    and GitHub Actions.

Automatic scene detection, calibrated confidence, user confirmation history, progress tracking
across photographs, Android support, and live AR are future adapters and require separate
validation. They should reuse the same public session concepts and solver rules rather than
duplicate implementation in UI modules.
