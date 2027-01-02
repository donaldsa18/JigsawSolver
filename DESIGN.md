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

Desktop region selectors validate loose-piece polygons through `JigsawImageService` using public
annotation points. The facade delegates to the same validator used by annotation, keeping the
desktop adapter independent of internal model and annotation packages.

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
The CLI's `--version` reads the tag-derived Git description from filtered build metadata;
the same build metadata also records the Maven project version and commit for run identities.
It also dispatches bounded annotation-seed searches.

The CLI is divided by adapter responsibility:

- `cli.desktop` selects reference, board, and loose-piece regions and refines board corners.
- `cli.runtime` locates OpenPnP OpenCV native assets and maintains a per-user native cache.
- `cli.render` renders solve animations and owns desktop frame generation.
- `cli` root classes perform argument parsing, progress reporting, museum artwork selection/download,
  evaluation, and packaged-JAR smoke verification.

The shaded executable is `solver-cli/target/solver-cli.jar`.

## 3. Public workflows

### 3.1 Annotation

1. `JigsawImageService` validates and fingerprints the photo.
2. It either calls `RegionSelector` or loads saved regions for silent annotation. The optional
   photo-space polygon for the full physical reference object is separate from the printed-art crop.
3. It computes an annotation cache key from photo and selected-region fingerprints, output
   metadata, annotation algorithms, compiled code, and runtime identity.
4. If a cached report and required preview exist and `-force` is not set, it returns the cached
   result.
5. Otherwise, `DatasetAnnotationTool` processes the loaded photo, rectifies the workspace, processes the
   reference and board, detects and splits piece candidates, exports cutouts, and prepares
   board traces and previews.
6. `RunPublication` writes a temporary run and atomically publishes the report and artifacts.

Outside-board annotation supports `GRABCUT`, `AUTO`, and `THRESHOLD`. Board annotation supports
`TABLE` (the default), `THRESHOLD`, `SHADOW`, `REFERENCE`, and `NONE`. These choices are independent of the solver
algorithm.

Annotation strategies return typed outcomes: produced candidates (including a successful empty
list), unavailability that permits fallback, or a failure that stops the strategy chain.
Candidate outcomes own native contours until closed or transferred to a caller.
The selected method is a typed internal value carrying its splitting policy; report names are
rendered only at output boundaries, not used as processing switches. Only region-seeded GrabCut
enables size-assisted splitting of its loose outlines.

#### Annotation stage contract

`ProcessingStage` callbacks mark entry into work; they are not completion signals or resumable
checkpoints. The annotation data flow is:

| Stage | Inputs | Outputs |
| --- | --- | --- |
| `RECTIFY_WORKSPACE` | Photo and selected board/loose-piece regions | Rectified workspace, exclusion polygons, and photo/workspace transforms |
| `DETECT_PIECES` | Workspace image and selected/excluded regions | Outside-board detection result and estimated piece size |
| `CUT_PIECES` | Photo, workspace, size estimate, and selected detector outcomes | Piece candidate annotations and cutout artifacts |
| `PREPARE_BOARD` | Photo, selected board, optional full reference-object polygon, annotations, and pending board cut | Board image, background-removed board, and board-space occlusion mask |
| `REFINE_BOARD` | Board foreground, optional registered reference, and occlusion mask | Corrected reference and refinement evidence; omitted when no reference is selected |
| `TRACE_BOARD` | Board masks, optional occlusion mask, cutout annotations, and piece-size estimate | Board trace report and trace evidence |
| `WRITE_PREVIEWS` | Photo, workspace, masks, and candidate annotations | Loose-piece and annotation previews |
| `PUBLISH_ANNOTATION` | Processed annotations and temporary artifacts | Current `annotations.json` and the published run directory |

`DatasetAnnotationTool` owns stage sequencing. `DatasetAnnotationCandidateExporter` owns candidate
filtering, splitting, cutout export, and the native candidates used to build the board foreground
mask. Its result is scoped through board processing and releases those candidates when closed;
detector selection, coordinates, and stage order remain with the orchestrator.

`REFINE_BOARD` is conditional; the other processing stages run in order. A failure is surfaced by
the operation and prevents later stages and publication. Current reruns are whole-operation only:
the cache key includes the photo, selected regions, algorithm choices, compiled library/dependency
code, and runtime identity, while reuse also checks the report and published artifact fingerprints.
Any cache miss reruns all processing stages. Per-stage checkpointing and invalidation are not
implemented; publication remains transactional.

The initial board mask starts with table-seeded GrabCut. If at least three of eight
distributed patches on each of at least two border sides have poor opaque coverage,
a separately seeded, no-reference GrabCut can propose additions using an exterior
modal table color and narrow interior border bands. The alternative must preserve
existing alpha, recover distributed border coverage and pass a table-color conflict
screen and a 35%-additions limit. Missing or implausible piece scale, clipped photo
context, contexts over three million pixels, substantial partial alpha in a border
patch, and insufficient table/border evidence leave the original mask unchanged.
These screens are heuristics, not proof of safe table or seam classification. A worker
isolates GrabCut's random state from the caller. Reference refinement's existing flow,
near-black uncertainty, partial-alpha, and 35% guards apply unchanged to the new initial
mask.

The pending board cut owns the worker's completed board, background-removed board and optional
occlusion mask; board processing borrows these images until the pending cut is closed. On worker
failure, the worker releases its partial results. Closing the pending cut waits for the worker
before releasing completed results, including when interrupted, and restores the interrupt flag.
The photo remains borrowed by the worker until that wait completes.

The selected full-object polygon is photo-space geometry, independent of the artwork crop.
It is projected through the board homography into a board-sized binary occlusion mask.
Board segmentation excludes that footprint; reference feature extraction and refinement
ignore it, and the alpha channel is cleared again after refinement. Board grid/seam analysis
and occupancy consume the same mask. A cell with less than half of its central sample visible
is uncertain, while visible neighboring cells remain classifiable. The optional
`board-occlusion-mask.png` artifact records this mask; a missing selection or an object fully
outside the board creates no occlusion and preserves legacy behavior.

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
resolution to `internal.solve.SolveInputLoader`, which returns `SolveInputs`. A separate
`PreparedSolveAssets` file adapter loads images and candidates, prepares readiness and owns
the native inputs borrowed by `PreparedPuzzle` until close, including cleanup on failed loading.
Matching and run publication remain separate.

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

When scene truth includes a full reference-object footprint, board-segmentation reports retain
the legacy visible-board score keys and add `before.*`, `falseForegroundPixelsBefore`,
`falseForegroundPixelsAfter`, and `occludedPixels`. Occupancy reports include before/after false
occupied-cell counts and the number of unknown cells after masking. "Before" simulates treating
the object's board footprint as foreground; scores exclude pixels hidden by the object after
masking. An absent or fully off-board footprint contributes no board occlusion. These synthetic
metrics test mask and occupancy behavior only, not real-photo accuracy.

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
- optional user-confirmed puzzle piece count;
- outside and board annotation algorithms and actual outside-board method;
- run identity and compact/per-run history.

When loading synthetic annotations, solve normalizes legacy candidate rotations through an
annotation copy that preserves all other metadata. In particular, the confirmed count remains
available to flag a conflicting saved grid during readiness checks.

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

Annotation preview stages borrow their input images. Preview masks borrow their contours, and
the caller releases those contours; successfully returned masks and images transfer to the caller.
Partial outputs and intermediate channels are released if allocation or OpenCV processing fails.
This keeps the existing pixels while covering failures before preview publication.

## 8. Build, test, and quality system

The root POM uses Java 17 as the release target and a Maven reactor with `solver-lib` and
`solver-cli`.

- Spotless formats production, test, and benchmark Java sources with the checked-in Eclipse
  profile.
- Error Prone runs with `-Werror`; only `ArrayRecordComponent` is disabled.
- PMD/CPD inspect production and test Java and exclude generated JMH sources.
- SpotBugs runs with max effort and low threshold.
- JaCoCo prepares coverage data and publishes reports during `verify`. The Java 21 container job enforces
  80% line/70% branch coverage per module and 90% line coverage of a PR's changed lines.
- Maven package verifies the shaded JAR, CLI help, adapter discovery, and native loading.
- Checkstyle is not currently implemented.

CI runs Node tests for formatting automation, applies formatting only for main/same-repository
PR pushes, and verifies Java 17 library builds and Java 21 full builds in the prebuilt Linux image. It also
compiles benchmark sources and uploads test/static-analysis reports. The separate benchmark-profile
`compile` follows normal `clean verify`: benchmark sources are main sources in that profile, so this
checks them without recompiling the test sources already verified by the preceding command.

Tests are JUnit 5 tests in matching packages, with external-client contract tests in a separate
package. Synthetic image tests are deterministic. File runs use temporary directories.

### Local feedback loop

The root `validate.ps1` provides Windows PowerShell 5.1-compatible quick and full modes.
Quick mode requires explicit Surefire selectors, selects a module (plus prerequisites for the CLI),
and runs `spotless:check test` in one Maven invocation. Error Prone and JaCoCo's agent remain enabled.
Modules without matching tests may be skipped, but the launcher checks live Surefire summaries and
fails when no non-skipped tests execute anywhere. Maven failures retain their exit code. Deferred
quality/report/package checks are printed explicitly; partial validation is never described as full.
Full mode rejects module/test filters and runs the existing headless `clean verify` command.
CI coverage threshold enforcement remains separate. Node launcher regressions mock Maven in a child
PowerShell process and run alongside the existing CI helper tests.

PMD uses its built-in analysis cache under each module's `target/pmd/pmd.cache`; source/ruleset changes
are handled by PMD, not a custom changed-file filter. `-Dpmd.analysisCache=false` permits diagnostic
uncached comparisons. A clean build removes the cache and remains authoritative. CPD and SpotBugs
retain their existing scope/settings; there is no parallel execution of native tests or suppression
of analyzers to claim full verification. Measurements and limitations are in requirements.

### Container verification image

The root Dockerfile builds an experimental Linux x86-64 Java 21/Maven image.
OpenCV 4.9.0 is built from a checksum-verified source archive with static OpenCV
modules and a dynamically linked FFmpeg backend. A separate final stage contains
FFmpeg runtime libraries, Node 24 and Python for the existing CI scripts.
Native compilation uses two workers to bound memory usage; build the image once
and reuse it rather than rebuilding native code for every verification run.

Only `nu/pattern/opencv/linux/x86_64/libopencv_java490.so` in the image's private
`org.openpnp:opencv:4.9.0-0` Maven dependency is replaced. The Java classes and other
platform binaries remain unchanged. This deliberately produces a container-specific
dependency and shaded CLI, without changing the application loader or skipping video
tests. The same-version replacement must pass the existing suite; it is not assumed
equivalent to the upstream native build. The image build also runs a three-frame
mp4v encode/decode check through the actual Java dependency.

The private repository is `/opt/maven-repository`, selected by `MAVEN_ARGS`.
Do not override that path or mount a different dependency cache over it.
Bind-mount the checkout at `/workspace`; the default command runs headless
`mvn clean verify`. Coverage scripts and benchmark compilation remain separate
commands, as in CI.
Container-built artifacts require the compatible FFmpeg shared libraries included
in the image and are not standalone Linux distributions. Licensing review is
required before redistributing the native binary and its codec dependencies.
GitHub Actions container jobs still need a Linux host runner.

`publish-ci-image.yml` builds and publishes to
`ghcr.io/donaldsa18/jigsawsolver-ci` only on pushes changing image inputs or manual
dispatch. It uses repository-scoped package-write credentials, links the package
to this repository, caches native build layers and tags each build with its source
commit. Publication does not automatically advance CI: copy the successful run's
digest from its summary into `ci.yml`. This makes dependency upgrades explicit and
keeps ordinary project changes from rebuilding OpenCV.

The verification jobs pull that digest with package-read credentials. Java 21
comes from the image; the library job installs Java 17 without replacing the
private native dependency. No Maven cache is restored over the image's private
repository. Each job trusts only its checked-out workspace in Git's global
configuration, because the runner mount and container user can have different
owners. The full job checks the MP4 backend before building, retains all quality
and coverage gates, compiles benchmarks, and uploads the container-built CLI.
Changed-line coverage installs its Python tool in a virtual environment rather than
modifying the image's externally managed Python. Formatting and status-report jobs
remain separate host jobs. There is no Windows CI job, so Windows-specific native
loading, path and process regressions are no longer checked.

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

## 10. Detailed usage and operational reference

This reference preserves the detailed API, command, artifact and developer guidance
moved out of [README.md](README.md). Sections 1-9 describe the architecture; the
README covers setup and everyday use. Historical measurements and rejected paths
are recorded in [Requirements section 12](REQUIREMENTS.md#12-supporting-experiment-records).

- [10.1 Build and library integration](#101-build-and-library-integration)
- [10.2 Command execution and caching](#102-command-execution-and-caching)
- [10.3 Photo annotation and assembly](#103-photo-annotation-and-assembly)
- [10.4 Synthetic puzzle generation](#104-synthetic-puzzle-generation)
- [10.5 Solver evaluation](#105-solver-evaluation)
- [10.6 Synthetic scene rendering](#106-synthetic-scene-rendering)
- [10.7 Annotation evaluation and splitters](#107-annotation-evaluation-and-splitters)
- [10.8 Scene evaluation and solve rendering](#108-scene-evaluation-and-solve-rendering)
- [10.9 Packaged forest detector](#109-packaged-forest-detector)
- [10.10 Build quality and benchmark reproduction](#1010-build-quality-and-benchmark-reproduction)
- [10.11 Platform and prototype limitations](#1011-platform-and-prototype-limitations)
- [10.12 Opt-in cutout cleanup](#1012-opt-in-cutout-cleanup)

### 10.1 Build and library integration

Install a JDK and Maven, then run:

```powershell
mvn test
mvn package
```

The CLI is packaged as `solver-cli\target\solver-cli.jar`.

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

Call `inspectReadiness(annotationDirectory, options)` before assembly to obtain a native-resource-free `PuzzleReadiness`: saved grid provenance, occupied/empty/uncertain cells, loose-piece inventory, solver capabilities, and machine-readable issues with corrective actions. Blocking readiness issues cause `PuzzleNotReadyException`, which exposes the same report; contour solvers can proceed provisionally with a genuine inventory mismatch. Malformed JSON or unreadable annotations still fail as I/O errors. Readiness does not invent missing pieces or repair the grid from ground truth.

`JigsawImageService.GridHint` is supplied on solve options (CLI: `-puzzle-pieces <count>` and `-grid <rows>x<columns>`). The count and dimensions are independent user assertions; if both are supplied their product must agree. Solve-time hints check the saved grid, rather than rewriting it, but for image input the CLI also supplies `-puzzle-pieces` to annotation before analysis. A conflicting count or dimensions blocks solving. A count alone cannot establish the layout: inferred and legacy-unknown grids require separately confirmed, matching dimensions unless the caller explicitly opts into the unverified estimate with `useEstimate`. This option does not assert independent confirmation, and solve reports warn that results may be incorrect. Exact generated grids need no hint. Without this opt-in the preflight abstains on unconfirmed grids because annotations lack calibrated confidence or independently validated border evidence. Grid pitch is not compared directly with tab-inclusive loose-piece bounding boxes. Hint values participate in the solve cache key.

For `<image>` or `solve <image>`, the desktop CLI annotates interactively into a photo project beside the source image, named with the complete image filename plus `.jigsaw`, and then invokes the ordinary solve pipeline. If an inferred grid needs confirmation and no dimensions were passed, it shows the estimate and offers either independently known dimensions or explicit use of the unverified estimate. Independently supplied dimensions that differ from the inferred grid retrace the board using the saved selections before solving; this also applies to `-grid` on image input. The supplied dimensions must fit the board and tracing limits and must agree with any confirmed exact count. Project or dataset input does not retrace: its grid hint only checks the saved grid. Cancellation stops the solve, and all other readiness checks still apply. The image is not modified, existing unrelated directories are not adopted, and `-force` reruns both stages. This convenience workflow does not imply automatic region selection or solve accuracy.

Interactive desktop annotation asks for an approximate or box count before board analysis, with an explicit unknown choice; it stores this as `nominalPieceCount`, separately from a genuinely exact `confirmedPieceCount`. A previous nominal count may be offered, but an image estimate is never prefilled. The existing library selector and `-puzzle-pieces` option still supply exact counts: these use exact factor pairs and conflicting totals block readiness. For a nominal count, image-groove inference is used if it finds a grid within 10% of the supplied count. Otherwise the bounded search considers grids within that range and scores their aspect-ratio difference plus 0.3 times the relative logarithmic count difference. Both orientations are considered. If no feasible grid exists, none is claimed. Without a count, image-groove inference is unchanged. A nominal count does not independently confirm the grid or conflict with a different estimated total; explicit opt-in or matching independent dimensions remain necessary for solve readiness. The selected grid drives seam tracing and occupancy, and both kinds of count participate in whole-run annotation cache identity.

The 10% window and fallback ranking are heuristic, not a manufacturer guarantee or calibrated confidence interval. [Ravensburger's FAQ](https://service.ravensburger.de/Marken_und_Produkte/Ravensburger_Produkte/Ravensburger_Puzzle/Puzzle_FAQ) gives a nominal 1,000-piece example with 36 by 28 pieces (1,008) and documents a nominal 100-piece puzzle with 104. Those examples establish that exact factorization is unsafe, not that 10% covers all puzzles. Even within the window, non-square pieces, weak seams, texture, incomplete masks, or imperfect board corners can favor the wrong grid. Confirm the result independently. A corrected grid drives both tracing and occupancy but does not independently verify seams or hidden cells. Corrected dimensions are included in annotation cache identity; the resulting grid remains inferred and a later solve still needs matching independent dimensions or explicit estimate opt-in. Ordinary reannotation without dimensions may infer a different grid.

An unconfirmed or conflicting grid, or a selected reference region overlapping the board, makes expected loose inventory unknown (`-1`) and suppresses inventory-correction advice. A reference footprint is only the selected print, not the complete box; a detected overlap is a conservative blocker, not physical-object segmentation. Until the separate occlusion work is available, all saved cells are reported uncertain in this situation. Uncertain occupancy, an inconsistent placed count, or a missing foreground mask also leaves inventory unknown; individually classified cells remain visible when the grid itself is confirmed. Hints cannot remove these blockers or establish that a matching inferred grid is correct. Known-region generated-scene solver evaluations without independent grid confirmation will consequently abstain; `evaluate scene` accepts and records optional explicit hints but never supplies generated truth automatically. If a tester supplies truth-derived dimensions, that evaluation is conditional on the supplied information.

The CLI also supplies an `OpenCvRuntime` service provider. It extracts the native library from the OpenPnP JAR once per library build into a per-user cache (`%LOCALAPPDATA%\JigsawSolver\opencv` on Windows, `~/Library/Caches/JigsawSolver/opencv` on macOS, otherwise `$XDG_CACHE_HOME` or `~/.cache` followed by `JigsawSolver/opencv`), verifies its size and CRC on each run, and falls back to OpenPnP's temporary-directory loader if that fails. The cache can be deleted when no CLI process is running. Other clients can initialize native OpenCV themselves before using the library or provide their own `OpenCvRuntime`. These boundaries prepare the library for reuse, but Android bindings, native loading, and device compatibility have not yet been implemented or verified.

From Windows, `make.bat` builds the packaged CLI without running tests, and `test.bat` runs a clean, headless build, all tests, and JaCoCo coverage reports.

Maven package builds inspect the shaded JAR for Eclipse compilation-error stubs and smoke-test CLI help, adapter discovery, and native OpenCV loading. The Eclipse/VS Code Maven integration uses `target-ide` for IDE build outputs, separate from Maven's `target`; refresh the imported Maven projects or run **Java: Clean Java Language Server Workspace** after updating this configuration. Then run `mvn clean package` once to discard old classes left in `target` by the IDE or by the module reorganization. Maven clean removes the build output directories.

### 10.2 Command execution and caching

The CLI provides `annotate`, `solve`, `evaluate`, and `generate`, plus help. `annotate` detects piece candidates, `solve` assembles pieces, `evaluate` generates a puzzle or scene and compares solvers on it, and `generate` creates a synthetic puzzle.

Both processing commands reuse their latest results when the compiled library and its dependencies, relevant inputs and options, and generated outputs are unchanged. Cache metadata lives in the existing JSON reports; older reports are processed once before they can be reused. A cache hit does not create another run. Interactive annotation still asks for regions so changes can be detected; use `-silent` to reuse saved selections without the dialogs.

This remains whole-operation reuse, not per-stage caching.

Add `-force` to either command to run it again, for example `annotate photo.jpg puzzle-data -silent -force` or `solve puzzle-data -force`. Fingerprints cover input file contents, selected regions, annotation artifacts, solve options, compiled code, and the Java/OS runtime identity; changes to external native codecs or system configuration may not be detected, so use `-force` after such changes. Fingerprinting large files can still take time.

### 10.3 Photo annotation and assembly

To create an initial machine-readable example from a photo, run:

```powershell
java -jar solver-cli\target\solver-cli.jar annotate path\to\progress.jpg jigsaw-annotations
```

`annotate` and `solve` print each processing stage as it starts and its duration when it finishes. The processing total excludes interactive region selection (including its preview preparation); that time is reported separately. Reference-file chooser time is also excluded. Cached runs show only the stages actually performed, and failed stages are labeled as failures.

To rerun detection without opening selection windows or changing the saved coordinates, add `-silent`:

```powershell
java -jar solver-cli\target\solver-cli.jar annotate path\to\progress.jpg jigsaw-annotations -silent
```

Silent mode requires an existing `detected\annotations.json` for the same photo and dimensions. It reuses the saved reference choice, board, and loose-piece regions, then regenerates the detection results and previews.

`-annotation-algorithm grabcut|auto|threshold` selects the outside-board detector for `annotate`, `generate scene`, `evaluate annotation`, `evaluate annotation-suite`, and `evaluate scene`. The default `grabcut` tries region-seeded GrabCut, then refined forest, plain forest, warm-table, local-table and threshold, in that order, when a method reports unsuitability or a forest model or inference failure. The reason and the method actually used are reported; an empty successful result is not treated as failure or proof of accuracy. `auto` uses the warm-table slicer and threshold fallback, and `threshold` selects the threshold detector. Independently, `-board-annotation-algorithm table|threshold|shadow|reference|none` selects the detector for loose pieces inside the puzzle, with any outside-board algorithm. The default `table` (`BoardTableColorPieceDetector`) samples the table colour just outside the board, measures a typical piece from the table-colour islands there, and reports islands of that size inside the board that touch neither its edge nor the assembled puzzle. It says so when it finds too few pieces to measure. Its detections are removed from the assembled-puzzle mask. Explicit `threshold` combines threshold candidates with suitable warm-table candidates, suppressing substantially overlapping duplicates. `shadow` and `reference` both require an image-derived piece size, and `reference` also requires a selected and successfully registered artwork reference. They report unavailable inputs or registration failures instead of silently skipping the board. All board detections require manual review. These options are separate from the solver's `-algorithm`.

`-board-outline-algorithm interlock-photo` opts `annotate`, `generate scene`, and annotation evaluation into a separate experimental preview; the default is `standard`. It uses the existing foreground mask and inferred seams, fits shared interlocking edge templates, and compares local photo evidence for opposing tab directions. Unsupported, uncertain, out-of-bounds, or self-crossing candidates are omitted. `board-interlock-outlines.json` records candidates, shared seams, incomplete and uncertain cell counts and a warning; `board-interlock-preview.png` overlays candidates on the board. These are review artifacts only: `boardTrace`, the gap outline, and solver inputs remain the standard outputs. Shared edges do not guarantee globally nonoverlapping or correct polygons. The selection participates in the whole-run annotation cache key.

`evaluate annotation` additionally scores saved board traces and the optional experimental candidates against generated placed-piece polygons in rectified-board coordinates. It reports piece matches at IoU 0.5, misses and extras, matched boundary scores, and internal seam precision, recall and F1 at two pixels. Standard grid seams are saved separately as `board-seams.png`; they are not the watershed trace polygons. For seam truth, placed-piece boundaries are restricted to the union of placed masks eroded by three pixels, which approximates internal boundaries and excludes exposed edges. Pixel counts and unmatched pixels accompany the rates; zero denominators are unavailable, not perfect scores. Grid accuracy remains a separate cumulative result. Generated regions are supplied, and these metrics do not establish accuracy on real photographs.

For repeatable algorithm comparisons, `evaluate outline-search <new-folder>` generates and annotates each scene once with the experimental preview enabled, then scores both standard and experimental outputs against the same truth and production mask. Use `-seeds 48007,48008` for specific seeds, `-count 5` for random seeds, or `-seed 48007 -count 5` for consecutive seeds. It accepts scene options such as `-white`, `-image`, `-pieces`, `-completion`, `-cut` and `-megapixels`. It saves the selected seeds before running, atomically updates `outline-search.json` after each case, records failures without discarding other cases, and retains each scene, annotations, foreground/outline previews, individual scores, grid result and replay arguments. Annotation's OpenCV random state is seeded per scene so replay is independent of the order of earlier cases. Replaying a supplied image or external artwork still requires the source to remain available and unchanged. Per-method mean F1 scores weight each available scene equally; misses and extras are also totaled. Two separate ascending rankings use the best available piece-detection F1 and best seam F1 across the algorithms; an unavailable score sorts last. The two best scores may belong to different algorithms, so neither the rankings nor a 0.5-IoU piece match proves one algorithm has a visually correct outline.

GrabCut estimates table color from the selected region boundary; when reliable seeds are unavailable, annotation reports the reason and falls back to another detector. Segmentation is limited to one million pixels. Similar-colored pieces, shadows, textured backgrounds, touching pieces and pieces near exclusions can still be missed or merged; review the output.

Cutout export checks both the source bounding box and the expanded canonical rotation before
allocating native-resolution cutouts or their supersampled/float intermediates. Workspace trace
mask bounds are also checked before supersampling. Each is limited
to 2,000,000 pixels and 32,766 pixels per side. An over-limit candidate raises
`OversizedCutoutException` before allocation. Annotation export catches only that type, drops the
candidate before the trace mask is built, warns with its ID and dimensions, reports the total, and
continues; other export errors still abort. Skipped IDs are consumed so a warning never names a
later piece. Stopping the run (the earlier behavior) lost all work for one bad detection; the cost
of skipping is that a genuine large group can be left out, which readiness reports as an inventory
mismatch. The warnings are not saved, so a cached rerun does not repeat them. This is a work limit,
not a foreground classifier or guarantee that smaller groups are valid pieces. The public
annotation workflow publishes transactionally, so a failed run does not replace the previous report.

Outside-piece distance splitting calibrates its working size from the detected outlines projected
into the rectified workspace. With at least ten outlines, each estimated dimension is raised to
the corresponding median bounding-box dimension when smaller; with fewer outlines or no initial
estimate, the existing estimate is retained. This prevents an undersized threshold estimate from
splitting ordinary colored pieces into fragments. It changes only outside splitting, not the
board/grid scale, detector selection or scene truth. Merged outlines can still bias the median;
the measurements and limitations are recorded in REQUIREMENTS.md.

The table-based board detector retains its original candidate contours when checking narrow
seams. A separately closed mask supplies connectivity evidence: reject a candidate only when
its dominant component is larger than a piece, reaches a real board edge, and another foreground
region is near at least half a typical piece side along its perimeter. A clipped image edge does
not count as a board edge. This distinguishes placed pieces separated by narrow seams without
joining independent loose pieces or turning separate small islands into a new candidate.
Corner-only proximity is insufficient. Wider disconnected placed groups remain a limitation.

New photo annotations record `annotationAlgorithm`, `annotationMethod`, and `boardAnnotationAlgorithm`; scene evaluation JSON also identifies the selected methods. Older JSON without these fields remains readable. Both selections are included in annotation cache fingerprints. Strategies transfer ownership of returned native contours to the annotation tool.

The CLI stores a `project.json` marker at the project root and keeps each dataset under `detected` or `generated`. Real-photo annotation creates only `detected`; puzzle generation creates `generated`; scene generation creates both. Annotation publishes `annotations.json` inside its dataset; solving publishes `matches.json` there. `solve <project>` selects `detected` when available, otherwise `generated`, except that a scene project without detections requires an explicit `generated` selection; either dataset may be named explicitly. Scene projects reject detected annotations referring to an older generated scene. Existing nonempty directories without a project marker are not adopted by generation or annotation; use a new project directory. Public library APIs continue to operate on dataset directories.

Board traces are in `annotations.json` under `boardTrace`, and assembly results are in `matches.json` under `boardSlotReport`. Each report names its current run's files under that dataset's `runs`. Complete per-run report snapshots are stored under that dataset's `history\annotations` or `history\matches`; `report` points to the current snapshot and `previousRuns` is a compact index whose entries have their own `report` paths. Consumers that previously read full results from `previousRuns` must follow those paths. Existing embedded history is migrated when the next run is published; its contents and existing run artifacts are preserved. A solve report also records the annotation run it used.

New annotation run directory names contain a UTC timestamp to the second followed by the Maven version, build-time Git commit, and a fingerprint of the running JAR or library classes. A numeric suffix distinguishes annotations created in the same second with the same build. New solve run names start with the associated annotation's timestamp to the second, followed by the current build identifiers and a unique suffix for each solve. If an older annotation run has no recognizable timestamp, the solve uses its own timestamp and reports that fallback. The fingerprint distinguishes different builds of the same commit, including builds with uncommitted changes. Building the library requires a Git checkout to record the commit; existing run directories remain valid.

Runs are written to a temporary directory and their JSON is replaced atomically only after all images or animation finish. A failed run leaves the previous published results intact. Atomic moves must be supported by the output filesystem. Previous-format annotations are not supported; annotate into a new folder. Images described below live in the run folder named by `artifactDirectory`, rather than directly in the output folder.

The first window lets you select the reference artwork or choose **Skip reference**. If selecting it, draw a rough box, then move its four numbered corner handles onto the printed artwork's corners; this crop is perspective-corrected. A separate optional selection asks for the full visible footprint of the physical box or sheet, including lid borders and visible sides. Its photo-space corners are saved independently from the artwork crop and projected into board space to suppress false board foreground and reference/seam evidence; cells mostly hidden by it remain unknown. Then mark the board with a rough rectangle and move its four numbered corner handles onto the board corners. **Auto-fix corners** can snap the board edges toward nearby image gradients; inspect the proposal, undo it, or drag the handles before submitting. This is a best-effort estimate, not a guarantee. In the next window, draw a rectangle around all loose pieces, including pieces resting on the board, leaving a margin. Drag handles, Shift-click an edge to add a handle, and right-click a handle to remove it. The resulting simple polygon is transformed and applied to loose-piece candidates on and off the board; candidates touching or crossing the boundary can be omitted. Self-crossing and degenerate boundaries cannot be submitted. Existing reference, object, board, and loose-area selections from `annotations.json`, including legacy four-point regions, are loaded when the folder belongs to the same photo and dimensions. A single boundary cannot exclude a fully enclosed object as a hole or mark hidden board cells. The full object polygon (or the expanded artwork crop when no object was selected) is excluded from outside-board background sampling and piece detection. Pieces overlapping that area can be missed; review the results. Detection runs separately outside and inside the board, using the outside estimate of typical piece size to filter the board pass. This also lets the review window show the actual board pixels instead of a gray masked area.

Every new `annotations.json` records `referenceAvailable` as `true` or `false`. A reference image and its coordinates are present only when selected. This is separate from artwork scoring: a white generated puzzle has a reference image but disables artwork scoring. Older annotations without the field infer availability from saved regions and artifacts; silent reannotation still requires saved reference coordinates unless the annotation explicitly records `false`.

Interactive `annotate` asks for an approximate puzzle piece count before board analysis, or allows the user to indicate it is unknown. A supplied positive count is saved as `nominalPieceCount`, separately from an independently confirmed exact `confirmedPieceCount` and the inferred `boardTrace.progress`; it guides approximate grid estimation, not independent confirmation of the grid. Cancelling the prompt aborts publication, while non-interactive annotation does not prompt.

Interactive board selection compares the four rectified corner seed samples of the 1.12x expanded context in Lab space on the selection preview. `PhotoCoverage` marks which context pixels come from the photo: a corner patch less than half covered is skipped, and fewer than three usable patches triggers the off-photo warning. Background removal takes table seeds only from covered pixels and fills the rest with the mean seed color so GrabCut does not learn the black warp border; if no seed pixel is covered it falls back to the unfiltered seeds. Contexts fully inside the photo are processed as before. Large inter-sample color differences or within-sample variation trigger a warning with continue, reselect and cancel choices; reselect preserves the previous corners. The color check is approximate because preview scaling can change the samples, and it cannot reliably distinguish patterned table, shadows, or similarly colored obstructions. It is not a segmentation guarantee. Saved-region and noninteractive processing do not prompt or alter coordinates.

The warning maps each rectified seed rectangle back to the preview using the inverse context homography.
The photo is padded with shaded space, and the board, expanded context and numbered samples are drawn
with distinct outlines. Per-corner reasons report excessive variation, largest pairwise color disagreement
(ties remain ambiguous), and approximate overflow beyond each photo edge in original-image pixels.
A patch skipped for being mostly off the photo is shown gray and labeled NOT CHECKED rather than failed.
This only explains the existing heuristic.

Box piece-count suggestions use RapidOCR-Java 0.0.7 with bundled PP-OCRv3 ONNX models in the desktop CLI.
The library facade supplies only a masked bounding crop of the selected full reference-object footprint
from original photo pixels (longest side at most 2400), not the artwork-only crop or selection thumbnail.
The crop is not rectified as a single plane: a footprint can contain both lid and side faces.
An isolated JVM performs text detection/recognition; native failure, unsupported platform, or a 25-second
timeout produces an explicit manual-entry notice. Temporary crop/result files are deleted after the worker
exits; the dependency maintains its own extracted model/native cache in the system temporary directory.
No external OCR service is used. The API overload defaults to the existing count callback, preserving other
selectors; only the desktop selector requests the crop. Saved counts take precedence and bypass OCR.

Suggestions require a positive numeric count (up to 99999) beside a recognized piece-count label or combined
with it, with mean character scores at least 0.75; unsupported languages and low-resolution labels may be
missed. Bare numbers, ages and dimensions are not accepted merely because they are plausible puzzle sizes.
The worker first tries native-size input, then bounded upscaling and quarter-turn rotations if no candidate
was found. Conflicting candidates abstain. Scores are not calibrated probabilities; acceptance remains a
user action, and the advertised nominal count does not independently confirm exact grid dimensions.

`annotations.json` contains board and loose-region coordinates, estimated piece size, detected source/rectified polygons and bounds, each cutout’s filename and canonical rotation, and, when selected, the four reference-artwork corners (and a bounding box for compatibility) plus separate `referenceObjectCorners`; when present, `reference-image.jpg` is cropped to the detected printed-artwork boundaries and aligned to the output edges when all four boundaries are reliable, otherwise the perspective-corrected crop is retained; `annotations-preview.jpg` overlays the regions and detected polygons with thin, unlabeled outlines; `board-region.jpg` is the perspective-corrected board; `board-region-background-removed.png` is a best-effort GrabCut preview seeded from a context band outside the selected board corners and Lab colors similar to its table samples, with isolated foreground components smaller than 1/16 of an estimated piece cell removed using the transformed board area rather than the expanded table context; optional `board-occlusion-mask.png` marks the selected reference object's projection in board coordinates. The mask is applied to board segmentation/refinement, grid/seam analysis, and occupancy; cells mostly hidden by it remain uncertain, not empty. `board-gap-outline.png` keeps removed table areas transparent, cuts out only those loose-piece candidates on the board that do not match the color-corrected reference at that spot (stray pieces rather than placed ones; none are cut without a reliable reference), and draws smoothed antialiased foreground boundaries, including openings that reach the board-crop edge (a narrow band along the crop border is left unmarked so the puzzle's solved outer edge is not highlighted), plus the seams between placed pieces (the piece grid is counted from the seam lines, assuming a board cropped to the puzzle's edges and roughly square pieces, up to about 2000 pieces; each seam follows the visible groove, or a standard tab shape where the groove is faint, so some seams are guesses; a seam that would run alongside a gap edge is left out so each edge is drawn once). `annotate` also prints the puzzle's piece count, how many pieces are placed (grid cells mostly covered by puzzle) and how many remain, and stores these under `boardTrace.progress` in `annotations.json`; `boardTrace` also contains experimental watershed traces of likely occupied piece regions plus connected internal gaps in board coordinates; `loose-pieces-rectified.jpg` shows the selected workspace, including the board; `loose-pieces-excluding-board.jpg` is a downscaled preview of the selected region in the original photo with the board masked; and `loose-pieces-background-removed.png` contains traced, smoothed piece silhouettes with transparency. Traces and gaps are not merged into loose-piece candidates and remain incomplete and noisy; watershed and background removal can split artwork details or miss real seams, so review them rather than treating them as confirmed piece boundaries. Small disconnected solved groups may also be removed if they fall below the isolated-component size threshold. Each resulting piece candidate gets its own antialiased, transparent, silhouette-oriented image under `pieces\piece-####.png`; when size and shape cues suggest a merged candidate, an OpenCV watershed pass attempts to split it into separately annotated pieces (with `-part-##` suffixes). The canonical angle aligns the piece’s principal silhouette axis; a symmetric piece may still have 180-degree ambiguity. The previous annotation format is not supported; create a new annotation folder. Board-area candidates can include seams from already assembled pieces. Segmentation and piece detection remain best-effort: similar colors, shadows, glare, merged pieces, or poor region selections can cause misses or false detections.


When a grid is detected, `board-gap-outline.png` also shows translucent red dotted lines over transparent areas. These shared grid guides are approximate, not detected piece boundaries, and do not count as occupied pixels when solving.

New real and generated annotations also persist `coordinateMetadata` and each piece's `canonicalToWorkspace` transform. These named, row-major 3-by-3 pixel transforms record source/target dimensions and connect the original photo, rectified workspace, rectified board and canonical cutouts. The public immutable `CoordinateTransform` and `CoordinatePoint` values support mapping, inversion and composition without OpenCV. Preparation and rendering use the saved cutout-to-board scale instead of estimating it from tabs or bounding boxes. Stale dimensions, projective cutout scaling, shear and nonuniform scales are rejected rather than reduced to a guessed scalar. Current-format annotations missing the optional metadata retain the legacy reconstruction/size-estimate path.

New rectified workspaces cover the union of the selected loose-piece region and board, so board
candidates and suggested destinations remain in bounds when the regions are separate. The
outside-board detector still uses only the selected loose-piece polygon. For older annotations
without coordinate metadata, reconstruction retains the former loose-region-only geometry.

Grid provenance is saved independently of display notes: generated grids are `EXACT`, count-guided and seam-estimated photo grids are `INFERRED`, and older current-format records without provenance are `UNKNOWN`. This describes where the grid came from, not confidence in its accuracy. Annotation counting and solver preflight share central-cell occupancy sampling; partly covered cells remain `UNCERTAIN` instead of silently becoming fixed placements.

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
java -jar solver-cli\target\solver-cli.jar solve jigsaw-annotations
```

The default solver is `best-buddy`, a shape-based assembler requiring a saved rectangular grid. The selected algorithm is recorded in the solve report and cache fingerprint. The remaining solvers do not support face-down matching or slot score/margin thresholds; the legacy `-no-flip`, `-min-score` and `-min-margin` options are accepted but ignored.

Before search, a shared prepared-puzzle boundary reconciles the saved grid, foreground occupancy, placed count, unique piece IDs, transparent cutouts and board-space scales. Contour solvers can attempt an inventory mismatch and report provisional partial results; other input problems, including ambiguous occupancy, remain failures. Zolver still requires a complete inventory and an unstarted board.

All five assemblers attach independent geometric screening to `SolveData.validation()` and `boardSlotReport.validation`: occupied-board overlap, board spill, suggested-piece collisions and local suggested-neighbor boundary support. The report includes measurements, heuristic tolerances and `CONSISTENT`, `INCONSISTENT` or `UNVERIFIED` status. This does not change `assembly.complete`, confirm artwork or piece identity, or silently remove doubtful suggestions. Partial and questionable results remain inspectable; cached runs retain their warnings. Geometry remains limited by the approximate foreground/cutouts; fixed-to-suggested seam support and real-photo accuracy are not established.

New photo annotations save `board-foreground-mask.png`, a lossless grayscale processing mask after reference-assisted loose-piece exclusions. Solver preparation reads this mask independently of decorated previews. Older annotations still use the alpha channel of `board-gap-outline.png`; an invalid new mask is an error, not a reason to fall back. The mask participates in existing artifact fingerprints.

You can provide a reference path at solve time without changing the saved annotation. If the annotation says a reference is available but its file is missing, solving fails unless an explicit reference is supplied. For library callers, `AnnotationRegions.referenceCorners()` may be null; `SolveData.referenceImage()` is null and its reference dimensions are zero when no reference was used.

For an entirely unstarted rectangular puzzle, `solve puzzle-data -algorithm zolver` uses an experimental Java adaptation of [Zolver](https://github.com/Kawaboongawa/Zolver): classify four edges per piece, assemble the border first, and prefer empty cells with more placed neighbors using edge shape, length, and available edge colors. This is an adaptation, not a line-for-line port: it uses the saved grid and cutouts, a different corner detector and edge scoring, and reports an error instead of Zolver's fallback when no compatible placement is found. Zolver is MIT-licensed; its license is included in the library.

`-algorithm zolver-elastic` is an opt-in variant which replaces the aligned Lab edge-color term with
a two-sample-bounded alignment; without artwork it uses the original scoring. Both Zolver modes require
an unstarted puzzle and complete inventory, so neither solves the partially completed board workflow.
This option is experimental and is not the default; retrieval experiments alone do not prove an
assembly improvement. The selected scoring applies to greedy and bounded search.

For puzzles of at most 64 pieces, Zolver also retains up to 256 border-first partial assemblies,
scores their accumulated edge distances, and selects a completed assembly only when it improves
on the greedy/backtracking result (or that result failed). Pairwise edge scores are cached for
this bounded search. Larger puzzles retain the original greedy/backtracking path. This reduces
premature acceptance of compatible but incorrect layouts, especially for white pieces, but costs
additional computation and does not guarantee a globally optimal or ground-truth-correct solution.

This algorithm requires a saved grid, an empty board foreground mask, and every piece as a transparent cutout. It does not support partially assembled boards or face-down pieces. The assembly's global orientation is arbitrary. It ignores `-min-score`, `-min-margin`, and flip options; its scores are uncalibrated edge similarities, not probabilities. Only selected placements are reported; the anchor's unmeasured score and unmeasured shape-overlap, outside-slot and margin fields are `null` in JSON and `NaN` in the Java API. Corner detection, greedy placement, and symmetric or similar edges can produce errors or prevent a solution; real-photo accuracy has not been established. Large puzzles with blank or repetitive artwork may produce mostly incorrect placements even when assembly completes. The default MP4 animation can be very long for large puzzles.

For **unstarted or partially assembled** rectangular puzzles, use the Java port of Joe Zeimen's C++ **PuzzleSolver**:

```powershell
java -jar solver-cli\target\solver-cli.jar solve jigsaw-generated -algorithm puzzlesolver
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
java -jar solver-cli\target\solver-cli.jar solve jigsaw-generated -algorithm best-buddy -gif
```

These approaches share PuzzleSolver's extracted contours and fixed board anchors and require a saved
rectangular grid. They use shape rather than artwork. They support unstarted and
partially assembled boards; fixed pieces never move. An unstarted assembly's global orientation is
arbitrary. `best-buddy` and `loop-constraints` place pieces greedily; if that leaves pieces unplaced on a
puzzle of at most 64 pieces, a bounded search for the lowest total contour distance looks for a complete
assembly instead. A complete greedy assembly is kept, even if it is wrong. If no further legal placement
is found, the result and animation are marked **PARTIAL** and list unresolved pieces; the cluster count treats each unplaced piece as a separate singleton. If no
piece can be fitted, the solver reports an error. These are heuristics, not accuracy guarantees;
lookahead and population searches can be expensive on large puzzles.

`-algorithm best-buddy-elastic` is a separate, opt-in partial-board variant. It adds a bounded-warp
Lab a*/b* edge-color distance to the contour shape score, sampling loose cutouts and the board image
at reconstructed fixed anchors. It does not need a reference image; when artwork is unavailable it
uses the original shape score. Fixed-to-fixed hidden seams remain unscored. The color and shape terms
are not calibrated, and reconstructed boundaries, segmentation and lighting can distort samples.
The default remains `best-buddy`; generated comparisons and photo limitations are in section 10.13.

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

### 10.4 Synthetic puzzle generation

Generate paired shape-only and artwork puzzles using the same piece count and seed:

```powershell
java -jar solver-cli\target\solver-cli.jar generate puzzle white-puzzle -white -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli.jar generate puzzle art-puzzle -image path\to\high-res.png -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli.jar generate puzzle rijks-puzzle -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli.jar generate puzzle met-puzzle -artwork-source met -pieces 9 -seed 42
java -jar solver-cli\target\solver-cli.jar generate puzzle unstarted -white -pieces 9 -completion 0 -seed 42
java -jar solver-cli\target\solver-cli.jar generate puzzle quarter-done -white -pieces 9 -completion 25 -seed 42
```

Without `-white` or `-image`, the CLI now defaults to Rijksmuseum; `-artwork-source rijksmuseum|met` makes selection explicit for generation and generated evaluations. This intentional default change was approved for issue #55. The provider-neutral `ArtworkDownloader` boundary returns disposable `DownloadedArtwork` working copies; safe HTTPS transport is shared while catalog, rights and crop policies remain provider-specific. No local image is uploaded, and no provider/painting substitution occurs after failure.

Rijksmuseum requires no key. The shipped `rijksmuseum-v1` catalog freezes 99 paintings from the first 100 paintings-with-images [search results](https://data.rijksmuseum.nl/docs/search) retrieved on 2027-01-01. One entry lacked a qualifying image-specific rights declaration and was excluded. Each entry records its image ID, attribution, Public Domain Mark/CC0 image license, native dimensions and IIIF maximum output area. This is a non-random bounded sample, not a complete collection or a hand-picked Night Watch pool. Freeze catalog contents; refresh under a new version rather than silently changing a seed's candidate set.

For a required `columns * 64 * scale` by `rows * 64 * scale` plane, filter native resolution and server-area eligibility before selecting a seeded index in sorted object IDs. The largest exact-grid-ratio native crop is centered and requested through [IIIF](https://data.rijksmuseum.nl/tutorials/iiif/) at exactly the target JPEG size. On cache misses, the live object's digital-image reference must still match the catalog's image URL and license; the metadata record's own CC0 license is not image permission. Recheck native dimensions, maximum area and any maximum width/height before download, then decode/validate output dimensions. Fail with required/available dimensions or rights/resolution/server rejection counts. Larger requests do not trigger upscaling or a lower scene resolution. Prepared artwork preserves its recorded crop in clean and scene rendering, bypassing subsequent margin heuristics; frames in Rijksmuseum artwork may remain and need review.

The per-user cache is `%USERPROFILE%\.jigsaw-solver\artwork-cache\rijksmuseum-v1`. Its key includes the selected catalog entry, native crop and output size. Publish an image/metadata directory atomically, verify SHA-256 and exact provenance on replay, and give generation a temporary copy so cleanup cannot delete cached originals. Corrupt/incomplete entries fail explicitly. Retain the cache for museum-independent replay; a first uncached download is still an external input, not a previously pinned checksum. Published `source-artwork.jpg` and `artwork-source.json` include provider/object/image IDs, attribution, license, catalog version, URLs, native dimensions/crop, output size and SHA-256.

Catalog preflight admits 53/99 entries for the default 31x33 scale-2 plane (4224x3968), 56/99 for 4096-square, 62/99 for 3840x2560, 71/99 for 2560x3840, and 38/99 for 4480-square. A 4608-square output exceeds every captured 20,250,000-pixel limit. These are geometric/rights/server eligibility counts, not measured museum-wide download reliability. Use local artwork, explicit Met selection, or deliberately lower the requested scene resolution when no catalog entry qualifies.

Explicit `-artwork-source met` retains [The Metropolitan Museum of Art Collection API](https://metmuseum.github.io/) behavior. The selected artwork and its source are printed; the original JPEG and its title, artist, credit, object ID, and URLs are saved in the annotation run as `source-artwork.jpg` and `artwork-source.json`. Selection uses a sorted, fixed version-1 snapshot of all 422 IDs returned by the [highlighted-painting query](https://collectionapi.metmuseum.org/public/collection/v1.1/search?hasImages=true&isHighlight=true&medium=Paintings&q=painting&limit=10000&offset=0) on 2026-12-31, rather than live search offsets. Public-domain status, JPEG format and resolution are checked, with at most 12 distinct candidates. A failed image download stops generation instead of silently selecting a different painting. The CLI crops likely rectangular frames or borders and saves `cropped-artwork.png` when applicable, preserving the original JPEG. This heuristic can miss frames or remove artwork, so review the result; it does not screen or modify user-supplied `-image` files. Only HTTPS provider-specific metadata/image hosts are accepted, including redirects, with bounded responses and image dimensions. Use `-image` or `-white` to avoid museum lookup; scenes still require their table texture.

The CLI prints `Generation seed: <seed>` before downloads or generation begin, including when it generates the seed automatically. Replay it with `-seed <seed>` and the same options, generator/native-library version and image inputs. Generated PNG/JPEG bytes and geometric ground truth are repeatable; timestamped publication folders and history are intentionally new on each run. Met image bytes and metadata are external inputs, not hash-pinned by this ID snapshot. Retain both `source-artwork.jpg` and `cropped-artwork.png` when present; reuse the cropped image, or the original JPEG if none was cropped, offline with `-image`. That CLI mode recalculates the grid from the image aspect ratio and may differ from the original Met grid; exact offline scene replay requires the [SyntheticPuzzle API](solver-lib/src/main/java/com/jigsaw/solver/image/SyntheticPuzzle.java) with explicit rows, columns and options from `ground-truth.json`, plus the saved processed/original images and provenance. Scene table textures are already hash-pinned and cached.


`-pieces` requests an approximate piece count (default: 1000). With `-image`, the grid follows the picture's shape and has close to the requested count (500 pieces on a 1.27:1 picture gives 20×25). Otherwise the generator uses a near-square grid with at least the requested count: rows are the square root rounded down (minimum 2), and columns are rounded up to fit (minimum 2). For example, 1000 produces a 31×33 grid with 1023 pieces. The CLI prints the actual dimensions and count. Larger puzzles require more time, memory, and disk space; image dimensions and available resources impose practical limits. If omitted, the random seed is printed and saved so a run can be reproduced. Use a new directory or an existing generated-puzzle directory; other existing directories are not overwritten. Image mode center-crops to the board aspect ratio. For `generate puzzle`, the cropped image must be at least `64 * columns` by `64 * rows` pixels; scene generation instead warns and continues with smaller local artwork. The source image is not modified.

`-completion` accepts an integer percentage from 0 to 100. The number of placed pieces is the percentage of the total rounded to the nearest whole piece (halves round up); the CLI prints the actual count. The border is placed first; if the requested count is too small to complete it, only part of the border is placed. Once the border is complete, interior pieces grow into a seeded, connected shape. Without this option, approximately half the pieces are placed in the same way.

The generated dataset is under `<output>\generated`: `annotations.json` points to a timestamped annotation run under `runs`, and its snapshot is under `history\annotations`. The run contains the solve artifacts, transparent rotated PNGs in `pieces` when pieces remain, and the benchmark's `reference.png`, `board.png`, `workspace.png`, and `ground-truth.json`. It also includes `board-region-background-removed.png`, with transparent gaps derived from the exact generated piece masks rather than photo segmentation. Ground truth records the seed, mode, requested completion percentage (or null for the default), slot outlines, piece IDs, workspace coordinates, and rotations. Annotations record whether artwork is available; both normal solving and the benchmark disable artwork scoring for white puzzles. Older generated puzzles read their mode from ground truth if that annotation field is absent; restore the ground-truth file or regenerate if it is missing. Large workspaces are downscaled in the solve artifacts to the solver's rectification size; the benchmark images retain their original resolution. Pass the project directory directly to `solve`:

```powershell
java -jar solver-cli\target\solver-cli.jar solve white-puzzle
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
java -jar solver-cli\target\solver-cli.jar generate scene classic-puzzle -white -pieces 36 -seed 42 -cut classic
java -jar solver-cli\target\solver-cli.jar generate puzzle varied-puzzle -white -pieces 36 -seed 42 -cut jittered-grid
```

Generation prints and saves the resolved `cutStyle` in annotations and ground truth.
Older saved puzzles without cut metadata are treated as `rounded`; their geometry is not
modified. Regenerate to obtain new shapes. These are conventional-jigsaw-inspired cuts, not replicas of a
manufacturer's cutting dies or a physical cutting simulation.

The Bezier control-point geometry adapts the CC0 cutting portion of
[Draradech/jigsaw](https://github.com/Draradech/jigsaw); its browser save function is not used.

### 10.5 Solver evaluation

`evaluate` generates one input, then scores the solvers against its ground truth:

```powershell
java -jar solver-cli\target\solver-cli.jar evaluate puzzle
java -jar solver-cli\target\solver-cli.jar evaluate scene -pieces 500 -seed 42 -algorithm genetic -json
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

### 10.6 Synthetic scene rendering

When a scene is regenerated successfully, annotation uses the new scene's known regions instead of trying to reuse selections from the old scene. Earlier generated scenes and annotation reports remain in their respective run histories. If scene annotation fails during generation, the previous generated report is restored. If a process is interrupted between the two publications, solving the project or its detected dataset rejects a stale scene reference.

`generate scene <output>` draws a scene and then runs the normal annotation pipeline on it, using the scene's known board, loose-piece and reference regions (no selection window). `<output>\detected` holds photo-analysis results, so `solve <output>` works on the detected pieces. The exact puzzle, `scene.png` and `scene-ground-truth.json` are kept in `<output>\generated`; and `solve <output>\generated` solves the clean pieces. The seed selects a preferred coffee-table, dining-table, farmhouse-table or wooden writing-desk construction, seen from its long edge. Coffee and dining tables have several distinct underframes; the narrow console is no longer generated. The puzzle is near the middle and the box is in the far-right corner by default. Loose pieces are scattered over the tabletop, at least 4 cm from the edges. Unless `-no-board-pieces` is given, some are also placed in empty puzzle space near its centre when they fit, without covering assembled pieces. Physical sizes live in `SceneDimensions` and `SceneTable`:

| Item | Size |
|---|---|
| Piece cell, by puzzle count | up to 100: 4.2 cm; up to 200: 3.0 cm; up to 300: 2.4 cm; more: 1.9 cm |
| Finished puzzle | cells × piece size (500 pieces: about 47.5 × 38 cm; retail is 49 × 36 cm) |
| Piece thickness | 0.2 cm |
| Box lid | standard: up to 500 pieces: 33.5 × 23 × 3.7 cm; up to 1000: 37 × 27 × 5.5 cm; more: 43 × 30 × 6 cm. Each brand scales these by its 1000-piece box |
| Coffee table | 90 × 55 or 118 × 78 cm; 45 cm high, 5 cm top, square 5 cm legs and a shelf 16 cm above the floor |
| Dining table | 120 × 60, 140 × 70, 140 × 78, 160 × 80, 180 × 80 or 200 × 80 cm; 74 cm high, 2.5 cm top, wooden legs tapering from 4.5 to 2.5 cm with 4 cm outward splay |
| Farmhouse table | 152 × 95 or 223 × 95 cm; 75 cm high, 3 cm top, square 7 cm legs and a 9 cm apron |
| Wooden writing desk | 155 × 65 cm; 74 cm high, 3 cm top, legs tapering from 4.5 to 3.5 cm and a 6 cm apron |
| Slatted coffee table | 140 × 60 cm; 37 cm high, 3 cm top, rounded corners, square 4.5 cm legs and an open slatted shelf 12 cm above the floor |
| Pine coffee table | 100 × 75 cm; 48 cm high, 3 cm top, square 6 cm legs, a 6 cm apron and a shelf with raised rails 12 cm above the floor |
| Trestle dining table | 160 × 81 or 235 × 100 cm; 74 cm high, 3 cm top, dark A-shaped supports, floor crossbars and a central stretcher |
| Traditional dining table | 155 × 87 or 215 × 87 cm; 74 cm high, 3 cm top, tapered unsplayed 5-to-3.5 cm legs and an 8 cm apron |
| Open-storage panel coffee table | 90 × 55 cm; 40 cm high, 3 cm top/end panels, a centre partition and a 3 cm bottom shelf with 7 cm clearance underneath |
| Square coffee table | 90 × 90 cm; 46 cm high, 3 cm top, square 4.5 cm legs, a 6 cm apron and a shelf 15 cm above the floor |
| Oak end-frame dining table | 220 × 100 cm; 74 cm high, 4 cm top, straight 10 cm legs, end-frame crossbars/ties and a longitudinal stretcher |

The preferred construction uses a separate seeded shuffle, independent of puzzle cuts,
texture selection and piece orientations. Try its sizes smallest first; if the board,
box and loose pieces cannot be packed, try the other constructions in that same seeded
order. This is fit-constrained variation, not a uniform distribution of final table
types. A 200 × 80 cm dining table preserves the previous large-table fallback;
the farmhouse construction also offers a static extended 223 × 95 cm top.
Ground truth format 2 adds `tableModel`, recording the selected style and dimensions
in centimetres, including top, leg, foot, corner, shelf and apron parameters. Table height
drives leg endpoints, floor projection and contact shadows; tapered legs, shelves and
four-sided wooden aprons are projected as solid faces. Aprons meet the inside of the
leg tops below the tabletop, using the same elevation-aware projection. Removing
the old metal-leg desk and narrow console changes some historical
seeded scenes; identical inputs remain repeatable within the same generator version.
See [Requirements section 13](REQUIREMENTS.md#13-issue-47-seeded-table-construction)
for manufacturer references, modeling assumptions and comparison evidence.

The slatted coffee shelf uses twelve planks occupying 70% of each evenly spaced
bay. Pine shelf rims reuse the apron rail geometry at the shelf elevation.
Trestle leg tops are paired around the depth centreline, while feet spread only
across depth; their floor crossbars, upper cross-ties and longitudinal stretcher reuse the same
prism renderer. Rendering, framing and floor contacts share these leg/foot points.
There are eleven styles and twenty size candidates. Extended tops are static
sizes; turned legs and moving extension mechanisms are not modeled. Product
dimensions anchor generic approximations, not replicas: tabletop textures remain
seed-selected and need not match the manufacturer finish.

The open-storage coffee construction replaces four ordinary posts with two full-depth
end panels and a centre partition resting on a bottom shelf. Its panel positions use
the same four support samples as camera framing and floor contacts; continuous panel
footprints are not separately shadowed. The square coffee model reuses existing shelf
and apron geometry. The oak dining model reuses the trestle beam renderer with straight,
widely separated legs rather than the A-shaped model's centrally paired, splayed legs.
HOLMERUD, HEMNES and MÖRBYLÅNGA inform these generic constructions; their detailed joinery
and finishes are not reproduced.

The printed picture is at most 65% of the finished puzzle. Puzzles under 100 pieces get a lid that fits the picture instead of a retail size. Generation fails if no candidate table holds the puzzle, reference and loose pieces; use fewer pieces or a higher `-completion`. The seed selects a CC0 wood texture at its true scale; the same seed selects the same texture. Expanding the catalogue intentionally changes seed-to-table choices and scene images; replay remains deterministic within a fixed generator version.

The CLI places some loose pieces on the board by default; `-no-board-pieces` keeps every piece on the desk. It targets about 10% of loose pieces, at least one and at most eight, while leaving at least one on the desk. It may place fewer or none on the board if gaps are too small. Both board and desk placements remain loose pieces in scene ground truth; the separate solve-ready artifacts are unchanged. Detection of pieces on the board is heuristic, so review it. The library's `SyntheticPuzzle.Options` still defaults to no board pieces.

The camera is 105 cm above the tabletop and 20 cm back from its near edge, looking down. A small seed-dependent roll and a pinhole projection give a handheld viewpoint with converging verticals. Framing includes the tabletop, raised reference and leg-foot centres, making the construction visible rather than clipping it below the photograph. Far legs can still be occluded by the tabletop or shelf. A seeded point light above the far-left of the table supplies shadow geometry; an area-light approximation softens face illumination. The scene adds contact shadows, textured cardboard edges, tabletop microdetail, subtle box and table shading, and a camera finish with seeded noise, vignetting and JPEG quantization. Loose-piece packing is also varied by the seed. These are appearance approximations, not measured physical materials; box folds are simulated by shading, not geometry. The scene is separate from the existing solve-ready artifacts. Scene generation trims narrow black scan margins before sampling both clean puzzle artwork and high-resolution scene artwork. Detection requires an almost-black outer edge and a broadly bright transition within 5% of the image dimension, tolerating small JPEG artifacts and skew. Wider, fading or ambiguous borders remain unchanged and may require manual cropping; a deliberately black frame can resemble a scan border. Source files are never modified. Clean `generate puzzle` retains its previous center-crop behavior.

The earlier tabletop-only framing was informed by two photos of the same room.
Whole-table framing intentionally changes those image coordinates to show the
construction. Neither framing is a calibrated camera model or evidence of improved
photorealism. The plain wall does not reproduce the real background; there is no
corresponding color calibration.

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

![Brand boxes](https://github.com/donaldsa18/JigsawSolver/blob/a35fb11103cce2c9f045008e707e1cbb154593bd/experiments/issue31-brand-boxes.jpg)

For `generate scene`, the brand therefore decides a `random` cut, so the same seed can give a different cut than `generate puzzle`; an explicit `-cut` always wins.

The poster applies to `generate scene`, `evaluate annotation`, and `evaluate scene`; `-reference-sheet` is an alias for `-reference poster`. It uses the same artwork and reserved tabletop footprint as the box, stays clear of the puzzle and loose pieces, and is projected onto the tabletop plane; no duplicate reference is added. For a poster `boxHeight` is zero and the reference/sheet coordinates use `planeToPhoto`. Ground truth records `manufacturer` and `referenceStyle`. No extra household props are synthesized: the room stays intentionally quiet, since the real photos show very different clutter and generic geometric furniture would add false detail or compete with the puzzle.

Piece faces have a light- and camera-dependent glossy reflection, with independently seeded microscopic tilt per piece. Each highlight averages five samples over the existing area light (one-half weight at the center and one-eighth at each corner), spreading a point-source glint into a broader, softer response. This appearance-only approximation is motivated by the broad sheen visible on puzzle faces in the repository photos, but is not a measured coating, reflected environment, or photometric calibration.

Assembled joins use a narrow dark groove and light-facing highlight; printed faces also receive subtle seeded grain, per-piece shading and an inset bevel. These are raster appearance effects, not cut geometry or a calibrated print model, and may soften at low resolution.

The landscape photo defaults to 12 megapixels (4000 × 3000). Set `-megapixels` to a number from 0.1 to 48 to change its approximate pixel count; dimensions are rounded to retain a 4:3 aspect ratio. Larger scenes need substantially more native memory, time and disk space. Scene artwork is sampled from the original image at the rendering-plane resolution, including rotated loose pieces; the solve-ready puzzle assets retain their existing resolution. The silhouette edges still originate from the lower-resolution puzzle masks. If local artwork is too small for the rendering plane, a warning is printed and generation continues, but fine detail can be blurred. Automatic Met selection instead skips images too small for a conservative estimate of the scene's required artwork size, based on the smallest supported tabletop's rounded pixel width using the same calculation as layout rendering; a bounded search can fail even if another suitable image exists.

The loose pieces surround the box, so `loosePieceRegion` covers the whole usable desktop, including the puzzle and box. Annotation excludes the selected artwork and an approximate lid margin, but any remaining lid outside that margin can still affect loose-piece detection.

Scene ground truth format 2 retains photo-space `board`, `reference`, `loosePieceRegion`, and piece polygons. `planeToPhoto` and the corresponding board, workspace and piece plane coordinates describe the tabletop; `table` and `tablePlane` give the corners of the desk rectangle (the drawn corners are rounded). In box mode, `referencePlane` and the legacy-named `paperPlane` give the printed image and outer box coordinates in the parallel box-top plane, using the same x/y coordinates as their vertical footprints; use **`boxTopToPhoto`**, not `planeToPhoto`, to project them. For a poster, the same fields describe the printed image and sheet on the tabletop, and `boxHeight` is zero. `reference` bounds the printed image; legacy-named `paper` bounds the box top or sheet, and `boxBase` its tabletop footprint. `boxHeight` is in the same units as plane coordinates. Both transforms come from the same rolled pinhole camera, with elevation affecting both perspective depth and vertical position. Pixel points are rounded after projection; shadows and side faces are excluded. The light is an approximation: ambient fill, artistic highlight compression and blurred shadows soften the point-source shadow model; piece faces remain on the annotated tabletop plane with a thin simulated edge rather than a 3D extrusion. The table texture retains its original baked-in lighting. `generate scene` and `evaluate scene` supply the exact generated regions to the normal annotation pipeline; they do **not** evaluate automatic region selection.

These are stylized scenes, not photorealistic or validated substitutes for real photos: they use a small set of table textures, one camera transform, simple piece shapes and lighting, approximate piece-face sheen, and no camera-space flare/bloom or human occluders. Results measure these fixtures only; appearance changes may also change annotation metrics, which are not a standalone measure of visual realism. The selected 8K texture ([Oak Wood Planks](https://polyhaven.com/a/oak_wood_planks), [American Walnut Veneer](https://polyhaven.com/a/american_walnut_veneer), or [Coated Pine](https://polyhaven.com/a/coated_pine), all [CC0](https://polyhaven.com/license)) is downloaded from Poly Haven into the user's `JigsawSolver/scene-textures` cache when needed. Subsequent runs selecting that texture reuse it offline; generation fails if it cannot be downloaded and no valid cached copy exists.

### 10.7 Annotation evaluation and splitters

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

Cutout-mask supersampling preserves pixel centers. Seam-grid counting rescales the longest board dimension
to at most 2,000 pixels, enlarging by at most 6x so smaller piece pitches are considered. A candidate grid
must have sufficiently prominent periodic seam evidence on both axes; otherwise the grid is unavailable.
This rescaling is internal to counting: the input puzzle and its saved images are unchanged, and traced
seams are returned in the original board-image coordinates. After counting, tracing separately enlarges
small-pitch boards by at most 2x, targeting a 100-pixel working pitch and a maximum enlarged long side
of 2,000 pixels. Boards already larger than that limit are not enlarged; larger pitches may still be
downscaled. The foreground mask is resized with nearest-neighbor interpolation.
Upsampling does not recover missing photographic detail, and the prominence screen is a heuristic rather
than a guarantee against artwork texture or an incorrect grid. It increases counting work and does not
change the requirement to independently confirm inferred grid dimensions before solving.

To rerun only selected stages on saved scene data, without regenerating or changing annotations:

```powershell
java -jar solver-cli\target\solver-cli.jar evaluate stages path\to\scene-ground-truth.json path\to\annotations.json -stage touching-split -stage cutout-export -json
```

Omit `-stage` for all stages. Names are `rectification`, `loose-detection`, `touching-split`, `cutout-export`,
`board-segmentation`, `reference-refinement`, `grid-inference`, `occupancy`, `board-tracing`, and
`end-to-end-masks`. The report is saved beside the annotations as `annotation-stage-evaluation.json`.
Library callers use `SyntheticPuzzle.evaluateAnnotationStages(truth, annotations[, stages])` and receive an
immutable native-free `AnnotationPipelineEvaluation`.

To compare touching-piece splitters on **the same saved scene**:

```powershell
java -jar solver-cli\target\solver-cli.jar evaluate splitters path\to\scene-ground-truth.json path\to\annotations.json -json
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


Scene generation and evaluation accept `-arrangement spaced|touching|clustered` (default `spaced`). Touching deliberately
brings a loose-piece pair into silhouette contact, retains separate truth polygons, and records contact evidence.
It fails if contact cannot be created safely or fewer than two loose pieces remain. This is a contact fixture,
not a model of stacked/occluded pieces.

`clustered` is opt-in **natural scatter**: seeded irregular clumps of 2–4 pieces, biased toward 3–4-piece
groups to make the scatter denser; a group may stop at two when clearance prevents another safe attachment.
Clumps include silhouette contact and a few mild partial overlaps. Unattached pieces retain their spaced
positions. Pieces stay off the box and board except for those the CLI places on the unfinished puzzle by default
(`-no-board-pieces` opts out); those board pieces are not moved into desk clumps. The layout caps the sum of pairwise overlap at
15% of each full piece area, so no piece is fully hidden and at least 85% remains visible. Impossible
layouts and fewer than two loose pieces fail explicitly. Orientations and rendering order are unchanged.

```powershell
java -jar solver-cli\target\solver-cli.jar generate scene natural-scatter -image artwork.jpg -pieces 300 -seed 42 -completion 50 -megapixels 1 -arrangement clustered
```

`scene-ground-truth.json` retains **full**, not visibility-clipped, plane/photo silhouettes. `clusters`
lists clump IDs; `occlusions` records each piece's zero-based `drawOrder` (later pieces draw on top),
`fullAreaPixels`, union `occludedPixels`, `visiblePixels`, and `occludingPieceIds`. Counts are binary
desk-plane silhouette pixels before projection/camera processing, not photo-pixel estimates.
Existing IoU/boundary evaluation still compares full silhouettes; occluded regions can therefore lower
scores even when visible segmentation is correct. No visible-mask correctness or physical stacking claim
is made. This mode changes only loose-piece placement, not the renderer, artwork, or oracle solve data.


For a repeatable tuning/holdout matrix:

```powershell
java -jar solver-cli\target\solver-cli.jar evaluate annotation-suite annotation-suite -white -pieces 16 -seed 42 -completion 50 -megapixels 1
```

The suite runs three consecutive seeds across all three cut styles and spaced/touching arrangements (18 scenes).
It deliberately excludes clustered occlusion cases; evaluate those separately with `evaluate annotation -arrangement clustered`.
The first two seeds are tuning cases; the third is a held-out check. It saves every scene, annotation and stage
report plus `annotation-suite.json`, retaining failed cases explicitly. Repeat with different sizes, completion
levels, resolutions and `-image` artwork; compare `-annotation-algorithm auto` and `threshold` on the same matrix.
Do not supply `-cut` or `-arrangement` to the suite; it varies them itself. A held-out synthetic seed is not a
held-out real photograph, and tuning this limited renderer cannot establish real-world accuracy.

For a reproducible bad-seed search:

```powershell
java -jar solver-cli\target\solver-cli.jar evaluate annotation-search bad-seeds -white -pieces 16 -seed 322 -count 10 -completion 50 -cut rounded -megapixels 0.5 -arrangement touching -json
```

The output directory must not already exist. The explicit `-seed` and `-count` select 1–1000 consecutive
seeds; overflow is rejected before creating output. Other options match `evaluate annotation`. Each case
keeps its scene, truth, annotation and detailed stage report in `seed-<seed>`. The incrementally written
`annotation-search.json` and optional JSON-only stdout contain settings, replay argument arrays, ranked
successes and separate generation/annotation/scoring failures. Replace `<new-output-directory>` in a
case's replay arguments with an unused path and prepend the Java/JAR invocation. Replay uses the same
generator and native-library version and source artwork; Met artwork is external and not hash-pinned.
The same generated fixture does not guarantee bit-identical detector scores: native annotation
algorithms can vary between runs.

Ranking uses ascending detection object F1, `2 * matched / (expected + detected)`, with both empty
sets scoring 1 and ties ordered by seed. This puts misses and false detections in the ranking without
mistaking matched-only shape quality for overall detection quality. Precision, recall, missed and extra
counts, matched IoU and boundary F1 remain separate; undefined metrics remain null. Pipeline failures
are not ranked, and any case failure makes the command exit nonzero. The summary is not a real-photo
accuracy claim: regions are supplied, the scene model is limited, and full-silhouette truth penalizes
occluded pieces even where the visible part is correctly annotated.

For low-resolution board crops, GrabCut now upscales the context when its shortest dimension is below
100 pixels, by at most 3x and without exceeding 1600 pixels on the longest side. It uses linear
interpolation for upsampling and maps the mask back to board coordinates. This compensates for
GrabCut's tendency to absorb small table gaps into foreground; it does not restore lost image detail.

`evaluate annotation` generates and annotates one scene without running any solvers. It reports detection
precision/recall, matched-pair IoU and boundary scores, missed and extra IDs, inferred-grid accuracy and
annotation timing. The JSON report includes scene dimensions for comparisons across `-megapixels` settings.
The console lists the ten lowest-IoU matches; `-json` includes every match. An output
directory retains the scene under `generated` and the annotations, cutouts and `annotation-evaluation.json`
under `detected` (the evaluation report is replaced on another run);
without one, generated files are deleted. Generation options and defaults match `evaluate scene`;
`-algorithm` and `-repeat` do not apply. Scene regions are supplied from ground truth, so this does not
evaluate region selection. Overlap and boundaries compare source-photo polygons, not exported PNG alpha masks.
Matching is greedy one-to-one at 0.5 IoU. Match and boundary scores exclude misses and extras, which are reported
separately. Use multiple seeds and validate with real photos.

### 10.8 Scene evaluation and solve rendering

Unlike `evaluate puzzle`, `evaluate scene` runs ordinary photo annotation and then assembly from the detected cutouts, inferred grid and foreground. It never replaces solver inputs with generated truth.

Use at least a 4-by-4 puzzle; smaller generated grids are below the current photo grid estimator's minimum. Every run annotates the newly rendered scene.

The report separates detection precision/recall, matched-pair IoU and boundary F1 (2-photo-pixel tolerance), inferred-grid correctness, `groundTruthAgreement`, each algorithm's actual public `readiness`, assembly metrics, independent `validation`, stage errors and timings. Boundary scores are conditional on matched pairs; misses and false detections remain visible in detection precision/recall. Ground-truth inventory/grid agreement is evaluation-only, not computational readiness. Missing reference artwork is not a failure for shape-only algorithms.

Detected-to-truth IDs and scene geometry are used only for scoring. Positions use the actual annotated board dimensions, and pose scoring accounts for canonical cutout orientation and saved coordinate transforms. Unavailable orientation evidence produces null pose metrics, not invented rotations. Completion, truth-correctness and geometric consistency remain separate. Like `evaluate puzzle`, each applicable solver receives a warmup and 1-10 measured repetitions (`-repeat`); unsupported algorithms are identified, and processing failures produce a nonzero exit status. Timing excludes publication and animation; preflight and annotation remain visible in total runtime.

Real-world table variation, clustered-piece detection accuracy and held-out real photographs remain unverified. On Windows, use reasonably short output and temporary paths because native image codecs can fail on long filenames.

By default, `solve` uses `reference-image-board-corrected.jpg` when `annotate` produced it, otherwise it uses `reference-image.jpg`; pass a different reference-image path or `choose` to select another. It loads `annotations.json`, the rectified workspace, and the canonical piece cutouts, then writes `matches.json` back into the annotation folder. `boardSlotSuggestions` and `boardSlotReport` contain selected assembly placements, not ranked alternatives. The saved grid and board foreground mask are required; missing or inconsistent inputs cause an error. The foreground mask is approximate and may include stray pieces. Placements are experimental and unconfirmed, and scores are not calibrated probabilities. Annotations in the previous format are not supported.

`solve` also writes `solve-suggestions.mp4`, showing the globally assigned board-slot suggestions within the rectified workspace image at 15 frames per second and up to 1080p. The video shows the workspace alongside an uncluttered close-up of the original slot, the placed piece, and a light outline. OpenCV needs an MP4-capable video backend and MPEG-4 (`mp4v`) encoder on the host; if unavailable, the command reports an error. Add `-gif` after the annotation folder (and optional reference path or `choose`) to produce `solve-suggestions.gif` instead. In the overview, each source piece and its suggested gap gain matching colored outlines and a connecting line; the outlines and line remain visible afterward. Flipped suggestions are marked `FLIP` and show the observed back mirrored; their actual front artwork is unknown. New annotations use persisted piece transforms and scales. Legacy photo pieces use the estimated board-piece size (or detected grid pitch), not the gap size, and unusually large candidates are capped using their rotated silhouette. Generated cutouts retain their known board scale. Full-size pieces that fail the animation overlap check are omitted rather than shrunk to fit. If a legacy photo has neither estimate, rendering preserves its displayed workspace size and reports the fallback. Legacy workspaces must include the suggested board locations. These are unconfirmed guesses, not necessarily correct placements. If there are no board-slot suggestions, the animation says so instead. The overview uses an inpainted approximation of the workspace behind moved pieces.

MP4 and GIF animations show the initial workspace followed by one completed placement per frame, without intermediate movement. Every placement is included, with no frame or duration cap; a 1,023-piece solve produces 1,024 frames (about 68 seconds). GIF delays approximate the same 15 FPS pace. Rendering reports completed and total frames, percentage, and average rendering FPS.

Videos and `boardSlotSuggestions` preserve the solver's selected-placement order. Zolver uses its final assembly order, excluding undone attempts; PuzzleSolver follows first participation in accepted merges.

The video displays the selected algorithm and the current suggestion's match score from 0 to 1. The score is a ranking score, not a probability, and it is not recomputed after the placement is refined.

Related solvers cover different parts of the problem: [puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) emphasizes scanned piece silhouettes, edge compatibility, artwork matching, and user confirmation; [Alya0's solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) uses contours, edge types, and optional SIFT hints. These systems solve piece matching/assembly and do not directly establish boundaries between adjacent empty board slots.

Run `java -jar solver-cli\target\solver-cli.jar help` to see all commands.

The [Alya0 Jigsaw Puzzle Solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) is useful inspiration for a later stage: it separates the preprocessing/contour-finding problem from edge and image-feature matching. Its Python implementation is not used as a dependency here; this Java prototype starts with user-guided regions and its own OpenCV contour pipeline.

### 10.9 Packaged forest detector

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

### 10.10 Build quality and benchmark reproduction

Run the full test suite and generate JaCoCo line/branch coverage reports with:

```powershell
mvn clean verify
```

GitHub Actions runs headless verification for the library with Java 17 and for the full
reactor with Java 21 in a digest-pinned prebuilt Linux container, on pushes and pull requests.
The container supplies a video-capable OpenCV native dependency, so the full job tests the CLI
and its MP4 rendering. CI uploads test/coverage reports and the container-built CLI JAR as artifacts.
The Maven quality gates include Spotless, PMD/CPD and Error Prone. CI also compiles the optional
benchmark sources in each job's scope.

Coverage is gated after the Java 21 build, the only job that runs every test.
[coverage-gate.cjs](.github/scripts/coverage-gate.cjs) reads each module's JaCoCo XML and requires 80%
line and 70% branch coverage; on pull requests `diff-cover` requires 90% line coverage of changed lines.
Both tables appear in the job summary, and a failure fails `CI / formatted commit`.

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
`node --test .github/scripts/format-and-push.test.cjs`, and the coverage gate's with
`node --test .github/scripts/coverage-gate.test.cjs`.

The image-library coverage report is written to `solver-lib\target\site\jacoco\index.html`; the CLI report is in `solver-cli\target\site\jacoco\index.html`. Swing selection behavior is tested through its panels; dialog-launch tests are skipped when running without a desktop.

`mvn clean verify` also runs PMD and its duplicate detector (CPD) and fails on violations of [config/pmd/ruleset.xml](config/pmd/ruleset.xml); see [REQUIREMENTS.md §0.3](REQUIREMENTS.md#03-quality-gates-linting-and-coverage). To run only those checks, use `mvn test-compile pmd:check@pmd-check pmd:cpd-check@cpd-check`.

The optional JMH benchmarks use deterministic synthetic workspaces with 80 and 900 piece-shaped contours. Their setup checks candidate counts before timing:

```powershell
mvn -Pbenchmarks '-DskipTests' package
$jar = "solver-cli\target\solver-cli.jar"
java -cp $jar org.openjdk.jmh.Main PieceDetectorBenchmark -wi 3 -i 5 -f 2
java -cp $jar org.openjdk.jmh.Main LoosePieceDetectionBenchmark -wi 3 -i 5 -f 2
```

`BoardRefinementBenchmark`, `BoardSlotMatcherBenchmark`, and `FillHolesBenchmark` cover image-library operations and run the same way.
`FillHolesBenchmark` compares the original and optimized contour drawing on synthetic masks with 100 and 900 holes.

`PlacedForegroundBenchmark` compares the previous per-piece mask union with a row-wise label lookup;
its setup verifies equal masks. Run it with `java -cp $jar org.openjdk.jmh.Main PlacedForegroundBenchmark`.
In exploratory serialized CLI runs on Windows with Zulu JDK 17, a white 506-piece puzzle at 100%
completion took a median 6.78 seconds before and 5.28 seconds after (six runs each, including JVM
startup). At 50% completion the medians were 9.19 and 8.93 seconds (three runs each); a white
81-piece, 50%-complete case took 2.58 and 2.66 seconds. These limited measurements were noisy and
do not establish a general speedup. Generated artifact manifests matched for the measured pairs,
and one generated puzzle also produced identical normalized solve output and decoded last video frame.

`EndToEndBenchmark` times `annotate -silent` and `solve` on a photo with saved selections, and records a hash of every output file and each console line. Use `-` instead of the photo path for solve-only trials on a saved generated puzzle; the harness copies the referenced annotation-history reports and artifact run into its disposable output, leaving the input puzzle untouched. For MP4 output it hashes only the decoded last frame. It normalizes only run paths and cache fingerprints in JSON; report fields and non-JSON artifacts remain part of the comparison. Pass an earlier manifest as the last argument to fail if the output changed:

Set `-Dbenchmark.solve.algorithm=zolver` to benchmark Zolver instead of the default solver. Compare
the same input and benchmark harness against the baseline library first on the classpath, then the
candidate; stop on a failed solve or output difference. Use fresh generated datasets over 64 pieces
and multiple seeds, and also a representative local photo dataset when available. Run all measurements
serially and do not infer whole-solve equivalence from an edge-level or assembly-only test.

The Zolver greedy path uses a bounded, per-solve, directed identity cache for edge costs above 64
pieces. Eviction only causes recomputation, retaining the original arithmetic and ordering. The
historical `solve-zolver500.jfr` (profiled revision `e08e0051`, 10 ms settings) sampled 1,241 Java
execution stacks; most leaf samples were in `hypot` under edge scoring. That 506-piece solve failed
at the backtracking limit, and the newer greedy path has changed since that recording. The profile
therefore motivates a hypothesis, not a current performance result. One synthetic 81-piece solve
matched the baseline output, including the decoded last video frame; its single end-to-end timings
were 12.4 seconds baseline and 10.5 seconds cached. A subsequent candidate run failed to open the
MP4 encoder, so broader output comparison and repeated performance measurements remain required.

The saved annotations must use the current format. The consolidated JSON and run folders intentionally differ from the old output format, so create a new baseline after upgrading.

```powershell
mvn -Pbenchmarks -DskipTests package
java -cp solver-cli\target\solver-cli.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\detected\annotations.json work before.txt
java -cp solver-cli\target\solver-cli.jar com.jigsaw.solver.cli.EndToEndBenchmark photo.jpg puzzle-data\detected\annotations.json work after.txt before.txt
```

The default OpenCV thread count is unchanged unless `-Dbenchmark.opencv.threads=N` is explicitly passed; an override is restored after the trial. Use a separate JVM to compare settings serially. `-XX:ActiveProcessorCount=N` is a JVM-level control for Java worker pools that size themselves from `Runtime.availableProcessors()`; it is independent of the benchmark-only OpenCV override:

```powershell
$jar = "solver-cli\target\solver-cli.jar"
$small = "data-9\generated\annotations.json"
$annotations = "data-500\generated\annotations.json"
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
$jar = "solver-cli\target\solver-cli.jar"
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

### 10.11 Platform and prototype limitations

- Piece contours are found with OpenCV edge processing and geometric filters inside a user-selected region. Busy backgrounds, touching pieces, glare, shadows, and incomplete region selections can cause missed pieces or false detections.
- Reference-color scoring requires the printed side of a loose piece to be visible and an accurate reference image of the same puzzle. Back-side-only pieces cannot be matched by artwork.
- Reference extraction returns geometric candidates for review; it does not perform OCR or automatically recognize the correct candidate. Use manual selection or supply a known reference image when the automatic crop is wrong.
- Assembly is heuristic; backs-up or occluded pieces and inaccurate annotations can lead to incorrect suggestions.
- This milestone is a CLI, not an Android, Windows desktop, or live-camera AR app. The pure-Java core is the shared foundation for those clients.

OpenCV Java desktop bindings are provided by [OpenPnP's OpenCV package](https://github.com/openpnp/opencv). The CLI supplies the desktop OpenCV loader and AWT-based animation renderer; Android integration requires platform-specific adapters and has not been validated.

### 10.12 Opt-in cutout cleanup

Cleanup is **not enabled in `annotate` or `solve`**. The isolated comparison tool uses
the saved photo/canonical transforms and original PNGs, protects the interior, and
applies a two-pixel trimap GrabCut band with one iteration. It rejects a result that
removes more than 1.5% of original alpha mass or creates another significant component.
These guards reduce damage but do not prove tab preservation.

```powershell
mvn -pl solver-cli -am package '-DskipTests'
$cp = 'solver-cli\target\test-classes;solver-cli\target\solver-cli.jar'
java -cp $cp com.jigsaw.solver.cli.CutoutCleanupExperiment jigsaw-generated\detected cutout-comparison
```

Use an existing **current-format photo annotation folder** and a new output folder.
The tool writes byte-identical `before` copies, independent `after` cutouts and
`cleanup-report.json`; it never replaces annotations or creates a solve-ready dataset.
Missing transforms, bad images, duplicate IDs and existing output folders fail explicitly.
The tool resets native RNG before each cutout in its own JVM. Timing is cleanup-only,
not annotation or solve performance.

### 10.13 Puzzling AI evaluation

For [issue #143](https://github.com/donaldsa18/JigsawSolver/issues/143), source and saved outputs of
[MatttHong/puzzling-ai](https://github.com/MatttHong/puzzling-ai/tree/1b1543e328f098f8a82278462879098e18e30045)
at commit `1b1543e328f098f8a82278462879098e18e30045` were reviewed on 2027-01-02. Its code was
not run. The independent experiment below tests one related idea, not that upstream implementation.
No upstream code or image assets were copied.

**Permission and setup.** No license file or grant of reuse was found at this commit. Obtain permission
from the rights holders and agree attribution before copying, adapting or redistributing its code or
images. Its README credits Eric Feng, Matthew Hong and Jackson Shelby and references earlier work,
whose rights also need review. The README says to clone the repository, install
[requirements.txt](https://github.com/MatttHong/puzzling-ai/blob/1b1543e328f098f8a82278462879098e18e30045/requirements.txt)
and launch the main notebook with Jupyter. The package versions are pinned, but Python and Jupyter
versions are not; an independently reproducible environment has not been verified. The
[main notebook](https://github.com/MatttHong/puzzling-ai/blob/1b1543e328f098f8a82278462879098e18e30045/gh_puzzle_solver.ipynb)
loads `images/IMG_9065a.png`, which is absent from the commit. The similarly named JPEG is not
established to be equivalent. A future run must choose an authorised input, disclose path changes and
preprocessing, and record Python, Jupyter and installed dependency versions.

EXIF identifies `images/IMG_4849.jpg` as an iPhone 13 Pro image and `images/IMG_9065.jpg` and
`images/6piece.jpg` as iPhone 14 images, despite a notebook comment saying "scanned tiles". This
establishes camera origin, not unprocessed-photo accuracy or reviewed ground truth.

**Source comparison.**

| Area | Puzzling AI notebook | JigsawSolver |
|---|---|---|
| Segmentation | Adaptive threshold, largest 15 contours by point count, smoothing and fixed 300x300 tiles; no touching-piece split | Selectable detectors, GrabCut and attempted splitting of merged candidates |
| Shape | Sliding 160-point subcontours, complementary tab/blank and size tests, then `matchShapes`; fixed pixel-scale thresholds | Corner-to-corner contour edges and shape scoring; Zolver also checks edge type and length |
| Color | Sums pixels on both sides of each contour, converts to HSV and compares reversed sequences with FastDTW | Zolver compares aligned interior Lab a*/b* samples; it works without a reference image |
| Assembly | Pair screening by overlap and joined-outline length, followed by greedy growth from piece zero; pair IDs sort before fit | Border-first Zolver and four contour assemblers; some support fixed partial boards |
| Hints | Numbers and colors accepted piece-to-piece joins on the source image | Ordered piece-to-board slot suggestions with outlines and connecting lines |

The notebook estimates pair rotation, but has no fixed-board model, backtracking or grid consistency
check; it stops after 15 pieces or ten passes, so disconnected pieces may remain. Shape and color
threshold candidate pairs rather than being included in the final fit ranking. Its color sampling can
wrap 8-bit sums, read negative indices from the other side of a tile or fail out of bounds. A saved
run fails to fit a 452-pixel crop into a 300-pixel tile; another saved output shows an out-of-bounds
color sample. The [workshop notebook](https://github.com/MatttHong/puzzling-ai/blob/1b1543e328f098f8a82278462879098e18e30045/puzzle_workshop.ipynb)
also records an index error. Saved outputs do not establish end-to-end accuracy. The separate
[template notebook](https://github.com/MatttHong/puzzling-ai/blob/1b1543e328f098f8a82278462879098e18e30045/template_matching.ipynb)
requires a completed reference image. Pair and window enumeration and large intermediate tiles can
be expensive, but its runtime was not measured.

**Independent elastic-color experiment.** The offline
[`ElasticEdgeExperiment.java`](solver-lib/experiments/ElasticEdgeExperiment.java) keeps Zolver's edge
type, length and shape scoring, replacing only its pointwise a*/b* color term with a separately
implemented dynamic-programming alignment of reversed color samples. The maximum warp is two samples;
the chosen minimum-total-cost path is normalized by its path length. This is not a port of upstream
HSV/FastDTW code. The radius and procedure were fixed before this run. These experiments led to the
opt-in `zolver-elastic` variant; the original scoring and default solver remain unchanged.

Each query ranks *pieces*, using the minimum score across all pairs of their four extracted edges.
Top-1 counts queries whose first piece is any true grid neighbor, not whether the scored edges or pose
are correct. Top-5 counts directed true-neighbor relationships whose piece occurs in the first five.
Ties use generated-piece order. Every query had at least one finite-scored candidate. This is a retrieval
experiment, not an assembly evaluation: the independently lowest-scoring edges may not be the true
shared edge. It uses generated transparent cutouts and grid ground truth, not detected pieces or scenes.

Four tuning seeds (`11, 22, 37, 40`) and six disjoint holdout seeds (`101, 108, 127, 148, 163, 178`)
each use classic, rounded and jittered-grid cuts. Even seeds use 3x4 grids and odd seeds 4x4; seeded
procedural colored bands supply artwork. Seeds change palettes and geometry but the artwork family is
shared, so these are not independent real-world artwork families. There was no manual selection,
preprocessing or upstream input. The [per-case results](solver-lib/experiments/issue143-results.csv)
are from one Windows/Zulu Java 17.0.14 run at base `cb49ebb`.

| Split | Scorer | Top-1 correct / covered queries | Top-5 true neighbors / all directed true neighbors | Wrong top-1 | Median scoring time per puzzle |
|---|---|---:|---:|---:|---:|
| Tuning | Baseline | 157/168 | 435/492 | 11 | 2.085 ms |
| Tuning | Elastic | 158/168 | 433/492 | 10 | 15.647 ms |
| Holdout | Baseline | 242/252 | 657/738 | 10 | 1.375 ms |
| Holdout | Elastic | 243/252 | 669/738 | 9 | 14.739 ms |

The holdout contains 18 puzzles but only six seeds per cut. On rounded tuning cases, top-1 fell from
51/56 to 49/56; on holdout classic cases it remained 79/84. The small aggregate top-5 gain does not
establish general improvement or compensate for the observed extra cost. Timings include ranking, are
single unpaired baseline-first measurements without warmup control, on a shared machine, and are not
an end-to-end or reliable performance benchmark. These data do not justify making it the default.
The prototype has an alignment sanity check and verifies that the generated cells are unique and
inside the expected grid; its focused baseline artwork test also passed.

Reproduce on Windows after compiling the library (the example uses the pinned local Maven artifacts):

```powershell
.\validate.ps1 -Module solver-lib -Tests 'ZolverAssemblyTest#usesEdgeArtworkToDistinguishSimilarShapes'
$repo = Join-Path $env:USERPROFILE '.m2\repository'
$cp = @('solver-lib\target\classes',
    (Join-Path $repo 'org\openpnp\opencv\4.9.0-0\opencv-4.9.0-0.jar'),
    (Join-Path $repo 'com\fasterxml\jackson\core\jackson-databind\2.18.12\jackson-databind-2.18.12.jar'),
    (Join-Path $repo 'com\fasterxml\jackson\core\jackson-core\2.18.12\jackson-core-2.18.12.jar'),
    (Join-Path $repo 'com\fasterxml\jackson\core\jackson-annotations\2.18.12\jackson-annotations-2.18.12.jar')) -join ';'
New-Item -ItemType Directory -Force 'solver-lib\target\experiment-classes' | Out-Null
javac -cp $cp -d 'solver-lib\target\experiment-classes' 'solver-lib\experiments\ElasticEdgeExperiment.java'
$out = Join-Path $env:TEMP ("jigsaw-143-" + [guid]::NewGuid())
java -Xmx1g -cp "solver-lib\target\experiment-classes;$cp" com.jigsaw.solver.image.internal.solve.zolver.ElasticEdgeExperiment $out
```

**Larger colored scene follow-up (2027-01-02).** The small clean-cutout test above was too easy and
did not exercise photo annotation. A separate
[`ElasticSceneExperiment.java`](solver-lib/experiments/ElasticSceneExperiment.java) renders colored
tabletop scenes, runs ordinary GrabCut annotation with the generated board, reference and workspace
regions supplied, and compares the same two edge scorers on both detected and ideal cutouts. The
detected-to-truth mapping is used *only for evaluation*, using the existing greedy one-to-one
photo-polygon match at IoU >= 0.5. False detections that can be extracted compete in the ranking;
extraction failures are reported, not replaced with truth. Ideal cutouts are from the same generated
puzzle, not the photo. The experiment ranks candidate pieces and does not assemble a board, check
the matched edge, or run Puzzling AI.

The pilot was a 6x8, 50%-complete classic scene, seed 301, 1 MP, using Jean-Francois Millet's
[Haystacks: Autumn](https://www.metmuseum.org/art/collection/search/437097), Met object 437097.
Detection matched 14/24 pieces, and both scorers ranked a true neighbor first for 3/14 covered
matched queries; ideal cutouts scored 23/24 for both. The subsequent exploratory evaluation used
nine new seeds (302-310), each at 50% completion, with a 6x8, 8x10 and 10x12 puzzle for each
of classic, rounded and jittered-grid cuts. Scenes were 1-2 MP, spaced pieces, and used two different
Met public-domain paintings not used in the pilot:

- Vincent van Gogh, [Wheat Field with Cypresses](https://www.metmuseum.org/art/collection/search/436535),
  object 436535, original JPEG SHA-256
  `b46d02a42fd3bb13b022cefc5beaa997b1d7a28cd7b53e4413d940aa0dc4014d`.
- Claude Monet, [Garden at Sainte-Adresse](https://www.metmuseum.org/art/collection/search/437133),
  object 437133, original JPEG SHA-256
  `c64edbe971a72533c0cd478341eb200e659086c2880b3a85c0e4c65572d65b7c`.

The Met API marked both public domain. The generator trimmed narrow black scan margins from the Monet
image (`0,16,3748,2842`), and applied its normal image crop/scale and scene perspective, lighting and
table rendering. There were no manual scene selections. Three scenes were added after the initial six
to cover every size/cut combination; the scorer and warp radius were unchanged. This is exploratory,
not a statistically independent final holdout or evidence of real-phone accuracy. The
[per-scene results](solver-lib/experiments/issue143-scenes.csv) identify each seed, painting, size,
cut, resolution, outcome and single-run time.

| Input | Size | Matched detections / expected; detections | Covered true-piece queries | Top-1 baseline / elastic | Top-5 true neighbors baseline / elastic |
|---|---|---:|---:|---:|---:|
| Detected | 6x8 | 60/72; 86 | 60/72 | 14/60 / 15/60 | 70/228 / 72/228 |
| Detected | 8x10 | 104/120; 135 | 103/120 | 36/103 / 40/103 | 105/370 / 107/370 |
| Detected | 10x12 | 155/180; 237 | 155/180 | 19/155 / 18/155 | 86/560 / 89/560 |
| Ideal | 6x8 | n/a | 72/72 | 68/72 / 70/72 | 210/228 / 214/228 |
| Ideal | 8x10 | n/a | 120/120 | 111/120 / 114/120 | 318/370 / 327/370 |
| Ideal | 10x12 | n/a | 180/180 | 160/180 / 163/180 | 455/560 / 476/560 |

Across all nine scenes detection precision was 319/458 and recall 319/372. Of the 458 detections,
71 could not be extracted; all 319 matched detections were extracted, along with 68 false detections.
One matched query had no finite compatible candidate. Across covered matched queries, detected top-1
was 69/318 versus 73/318; wrong top-1 suggestions were 249 versus 245. Directed top-5 true-neighbor
recall against *all* 1,158 expected relationships, including missed pieces, was 261/1158 versus
268/1158. These numbers include segmentation misses and false candidates, but exclude unmatched
detections as queries because they have no ground-truth identity. Detected top-1 worsening in 10x12
cases and the much stronger ideal-cutout scores show why an aggregate alone is insufficient.

Median per-puzzle scoring times were 21.015 ms baseline versus 174.868 ms elastic for detected
inputs, and 17.307 versus 335.382 ms for ideal inputs. These single baseline-first runs were not
warmup-controlled and exclude generation and detection. The prototype allocates dynamic-programming
tables per comparison, so the timings do not establish an inherent cost of all elastic algorithms.
The ideal-cutout gains justify further investigation, but weak detected results, mixed top-1 behavior
and prototype cost do not establish an end-to-end solver improvement. The alternative is opt-in.
An independent repeat of seed 302 reproduced all detection and retrieval counts.

To reproduce, obtain the two original Met JPEGs, verify the hashes above, set `$vanGogh` and `$monet`
to their local paths, and use the `$cp` from the preceding example. Each output must be a new directory:

```powershell
javac -cp $cp -d 'solver-lib\target\experiment-classes' 'solver-lib\experiments\ElasticEdgeExperiment.java' 'solver-lib\experiments\ElasticSceneExperiment.java'
$cases = @(
    @(302,6,8,'classic',$vanGogh,1.0), @(303,6,8,'rounded',$monet,2.0),
    @(304,8,10,'jittered-grid',$vanGogh,1.5), @(305,8,10,'classic',$monet,2.0),
    @(306,10,12,'rounded',$vanGogh,2.0), @(307,10,12,'jittered-grid',$monet,2.0),
    @(308,6,8,'jittered-grid',$monet,1.5), @(309,8,10,'rounded',$vanGogh,2.0),
    @(310,10,12,'classic',$monet,2.0))
foreach ($c in $cases) {
    $out = Join-Path $env:TEMP ("jigsaw-143-scene-" + [guid]::NewGuid())
    java -Xmx2g -cp "solver-lib\target\experiment-classes;$cp" com.jigsaw.solver.image.internal.solve.zolver.ElasticSceneExperiment $out $c[4] $c[1] $c[2] $c[0] $c[3] 50 $c[5]
}
```

**Partial-board assembly follow-up.** The Zolver variants cannot use fixed boards. To test whether
the idea transfers, `best-buddy-elastic` independently adds the same bounded color alignment to the
existing contour score, including reconstructed fixed anchors. Seven 50%-complete clean generated
puzzles used the two paintings above, with no supplied reference image. The baseline and alternative
were run separately with the same seed, cut, size and image. Seed 321 was the initial trial; the
other six were chosen afterward across three sizes, three cuts and both images. These are exploratory
tests on ideal inputs, not an independent holdout or photo measurements. The table counts only loose
pieces and loose-to-loose neighbor pairs; correct pose includes position and rotation.

| Seed | Grid | Cut | Painting | Suggested baseline / elastic | Correct positions baseline / elastic | Correct poses baseline / elastic | Correct neighbors baseline / elastic | Seconds baseline / elastic |
|---:|---|---|---:|---:|---:|---:|---:|---:|
| 321 | 6x8 | classic | 436535 | 24 / 24 | 24 / 24 of 24 | 24 / 24 | 38 / 38 of 38 | 0.374 / 0.510 |
| 322 | 6x8 | rounded | 436535 | 24 / 24 | 24 / 24 of 24 | 24 / 24 | 38 / 38 of 38 | 0.433 / 0.603 |
| 323 | 8x10 | jittered-grid | 437133 | 40 / 40 | 40 / 40 of 40 | 40 / 40 | 61 / 61 of 61 | 0.624 / 0.949 |
| 324 | 10x12 | classic | 437133 | 57 / 60 | 41 / 60 of 60 | 41 / 60 | 50 / 91 of 91 | 1.131 / 1.996 |
| 325 | 6x8 | jittered-grid | 437133 | 24 / 24 | 24 / 24 of 24 | 24 / 24 | 38 / 38 of 38 | 0.342 / 0.617 |
| 326 | 8x10 | classic | 436535 | 38 / 40 | 33 / 40 of 40 | 33 / 40 | 39 / 61 of 61 | 0.546 / 1.100 |
| 327 | 10x12 | rounded | 436535 | 57 / 55 | 16 / 45 of 60 | 14 / 45 | 16 / 65 of 98 | 0.965 / 1.842 |

Across these cases correct positions were 202/272 versus 257/272, correct poses 200/272 versus
257/272, and correct loose-neighbor pairs 280/425 versus 392/425. Four cases tied on position and
three improved; the alternative did not fully solve seed 327. All runs reported status `ok`, including
partial or incorrect results; status is not accuracy. Times are one measured run after a warmup,
baseline-first on a shared machine with other tests running, and exclude generation and publication.
They are indicative only, not a controlled benchmark. These results do not justify changing the default.

For example, after building the CLI and setting `$vanGogh` as above, reproduce the first pair with:

```powershell
foreach ($algorithm in @('best-buddy', 'best-buddy-elastic')) {
    java -Xmx2g -jar solver-cli\target\solver-cli.jar evaluate puzzle -image $vanGogh -pieces 48 -seed 321 -completion 50 -cut classic -algorithm $algorithm -json
}
```

**Detected partial-board scenes.** Six further 50%-complete 1 MP scenes used known selection regions,
spaced pieces, no loose pieces on the board, and a poster reference. The grid hints below were supplied
from generated truth, so the results are conditional on that information. The ordinary annotation and
solver inputs otherwise came from the rendered scene, not truth. The same seed, cut, painting and
options were used for each algorithm. Both solvers failed on all six, with no placement or timing
accuracy to compare. Detection matching is one-to-one at IoU >= 0.5.

| Seed | Grid | Cut | Painting | Matched / expected; detected | Failure for both algorithms |
|---:|---|---|---:|---:|---|
| 331 | 6x8 | classic | 436535 | 18 / 24; 24 | Inconsistent fixed-board geometry |
| 332 | 6x8 | rounded | 436535 | 17 / 24; 24 | Inconsistent fixed-board geometry |
| 333 | 8x10 | jittered-grid | 437133 | 40 / 40; 47 | Inconsistent fixed-board geometry |
| 334 | 10x12 | classic | 437133 | 59 / 60; 61 | One uncertain occupancy cell |
| 335 | 6x8 | jittered-grid | 437133 | 10 / 24; 25 | Inconsistent fixed-board geometry |
| 336 | 8x10 | classic | 436535 | 31 / 40; 40 | Fixed contour not aligned with saved grid |

These are solver-stage failures, not evidence that elastic color improved or worsened the photo
pipeline. They expose a practical limitation of both partial-board variants. The reference poster
assists annotation, but neither algorithm uses it for matching. To reproduce seed 331:

```powershell
foreach ($algorithm in @('best-buddy', 'best-buddy-elastic')) {
    java -Xmx2g -jar solver-cli\target\solver-cli.jar evaluate scene -image $vanGogh -pieces 48 -seed 331 -completion 50 -cut classic -megapixels 1 -arrangement spaced -no-board-pieces -reference poster -grid 6x8 -algorithm $algorithm -json
}
```

**Unavailable measurements and next steps.** Upstream segmentation precision/recall, neighbor
accuracy, position/rotation accuracy, coverage and runtime are unmeasured; no same-input comparison
with it was made. The retrieval experiments do not measure complete assembly or real-photo behavior.
Before any adoption, compare same-input baseline and
candidate on additional independent artwork families and held-out synthetic scenes, followed by
permitted phone photos with reviewed masks, neighbor pairs and poses. Keep private photos local and
report failures, preprocessing, manual selection, coverage and runtime. Other untested possibilities
are scale-normalized contour windows when corner extraction fails and numbered loose-piece pair hints;
evaluate false matches and abstention rather than assuming these differ enough to improve the product.
