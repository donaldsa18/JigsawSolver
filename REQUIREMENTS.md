# Jigsaw Solver Specification

Status: living product and engineering specification. It distinguishes target behavior from verified implementation; it does not claim that every feature is already implemented.
The implementation design and module boundaries are described in [DESIGN.md](DESIGN.md).

## 0. Project constitution and spec-driven workflow

This specification is the version-controlled source of truth for product behavior and engineering constraints. The project follows the constitution → specify → clarify → plan → tasks → implement/validate cycle described by [SpecDriven](https://specdriven.ai/). Requirements use **MUST** for required behavior, **SHOULD** for the default unless an exception is documented, and **MAY** for optional behavior.

### 0.1 Project constitution

- **Stack:** Java 17 or newer, Maven, and OpenCV for image processing. Keep Java-only domain value types free of image dependencies; image processing and matching live in `solver-lib` behind its public service API. Platform-specific runtime and UI concerns require adapters.
- **Current layout:** the Maven reactor contains `solver-lib` and `solver-cli`. `solver-lib` owns OpenCV-backed processing, the file-backed run adapter, and the public path-based `JigsawImageService` API; `solver-cli` owns argument parsing, console output, desktop selections, animation and native-runtime adapters, and the executable, and depends on the library. Keep Java-only domain types free of OpenCV imports. Do not create a third solver-core module unless a reviewed platform/dependency need justifies it.
- **Solve input boundary:** the public service delegates saved annotation loading and artifact, artwork and reference resolution to an internal file-backed collaborator. Its inputs are the annotation directory and optional reference override; matching and publication remain separate. This keeps the existing path-based API and saved-run behavior; the collaborator is not a supported client API.
- **Coding style:** use explicit imports, standard Java naming, four-space indentation, and braces on the same line. Keep methods focused, prefer immutable value types (including records where appropriate), and keep implementation types no more visible than required. Do not expose mutable arrays, collections, or geometry objects: defensively copy them at API boundaries, including nested mutable elements. Keep tests and benchmarks in their subject's package, except external-client contract tests. Linting tools MUST enforce these conventions as described in §0.3.
- **Types and boundaries:** represent domain concepts with meaningful types rather than loosely structured strings or positional values. Keep image coordinates and transforms explicit; do not mix source-photo, rectified-board, and reference-image coordinate spaces.
- **Errors:** reject invalid inputs with actionable errors. Do not swallow exceptions, silently substitute invalid data, or report success after an incomplete operation. CLI failures must retain a nonzero exit status and useful stderr output.
- **OpenCV ownership:** every native `Mat` and related native resource must have one clear owner and be released on every path. Use `try/finally` or an established ownership helper; document any ownership transfer. Any SpotBugs exception for exposing a native object MUST be narrowly scoped to the exact constructor or accessor and explain the ownership contract.
- **Annotation previews:** preview generation MUST preserve borrowed inputs, release partial native images and contours on failure, and retain existing preview pixels and output names.
- **Annotation algorithm selection:** `annotate`, `generate scene`, `evaluate annotation`, `evaluate annotation-suite`, and `evaluate scene` MUST accept `-annotation-algorithm grabcut|auto|threshold` and `-board-annotation-algorithm table|threshold|shadow|reference|none`, independently of the solver's `-algorithm`. Default `grabcut` tries region-seeded GrabCut, refined forest, plain forest, warm-table, local-table and threshold, in that order, falling through only on reported unsuitability or forest model/inference failure. Report the reason and actual method; a successful empty result is not a failure. `auto` uses the warm-table/threshold fallback and `threshold` uses the threshold pipeline. The board detector MUST default to `table` for every outside algorithm (issue #2, data below). `table` MUST measure piece size from the image, MUST report when it cannot, and its detections MUST be removed from the assembled-puzzle mask. Explicit `threshold` combines threshold and suitable warm-table candidates without substantially overlapping duplicates. The experimental `shadow` and `reference` detectors require an image-derived piece size; `reference` also requires a selected and successfully registered artwork reference. Unavailable inputs and registration failures MUST be reported. Unknown, missing, or duplicate choices MUST fail. New photo annotations and scene evaluation JSON MUST record both selections and the outside method used; old JSON remains readable. Annotation cache fingerprints MUST include both selections.
- **Build isolation:** Eclipse/m2e output uses `target-ide`, separate from command-line Maven's `target`. Packaging must reject Eclipse compilation-error stubs and smoke-test the shaded CLI and its desktop adapters.
- **Determinism:** keep processing repeatable for the same inputs and settings. Make tie-breaking stable, and do not describe heuristic scores as probabilities unless they have been calibrated.
- **OpenCV algorithms:** image-processing steps MUST use OpenCV's implementation when one exists (for example filtering, morphology, connected components, contours, feature matching, homography, optical flow, GrabCut, and watershed) rather than reimplementing it with per-pixel Java loops. Custom code SHOULD only compose OpenCV operations or supply puzzle-specific logic; document why when replacing a library algorithm. Verify that a chosen algorithm is available in the desktop and Android OpenCV builds.
- **Tests:** follow TDD (§0.4); use JUnit 5, focused tests in the matching package, temporary directories for file outputs, and deterministic synthetic images for algorithm cases. Add regression tests for changed behavior and test failure/edge cases, not only successful examples.
- **Dependencies and provenance:** add third-party libraries only when they materially help. Review platform compatibility, license, maintenance status, and transitive dependencies; record provenance and required attribution for reused code.
- **Privacy and input safety:** process images locally by default. Do not transmit user images or annotations to external services without an explicit product decision and user-facing disclosure. Treat images and saved JSON as untrusted input; validate dimensions, paths, coordinates, counts, and native-memory cost before processing.
- **Source data:** never overwrite original photos. Generated outputs must use documented names and must not be presented as confirmed placements unless the user or a validated process confirms them.

### 0.2 Change workflow

1. **Specify:** connect each change to a user need and numbered requirement. Define observable acceptance criteria, including expected output and relevant failure cases.
2. **Clarify:** identify ambiguity, empty states, uncertainty, and error behavior before implementation. Record decisions here; ask the user instead of guessing when a choice materially changes behavior.
3. **Plan:** identify affected stages, data contracts, platform boundaries, dependencies, and risks. Prefer the smallest design that satisfies the acceptance criteria.
4. **Decompose:** split multi-stage work into small, independently testable tasks with explicit dependencies. Keep a task independent when it has no actual prerequisite.
5. **Implement and validate:** write the failing test first (§0.4), make the smallest cohesive code change that passes it, update directly related documentation, and run the narrowest relevant check. Run `mvn clean verify` for release-level validation.
6. **Maintain the spec:** update this document when behavior, constraints, architecture, outputs, or acceptance criteria change. Mark work implemented only when the implementation and its tests support the claim; distinguish measured results from hypotheses and historical samples.

Each feature is complete only when its acceptance criteria are testable, relevant tests pass, user-visible behavior and errors are documented, and any known deviations or unverified claims are stated. The quality gates in §0.3 MUST pass.

### 0.3 Quality gates: linting and coverage

`mvn clean verify` MUST run all of the following and fail on any violation:

| Tool | Purpose |
| --- | --- |
| Spotless | Consistent formatting and import order; `mvn spotless:apply` fixes violations. |
| Checkstyle | Naming and style rules from §0.1. |
| SpotBugs | Max-effort, low-threshold bytecode analysis for likely bugs, including resource and null-handling errors; unsuppressed findings fail verification. |
| PMD | Unused code, duplication (CPD), and overly complex methods. |
| Error Prone | Compile-time detection of common Java mistakes. Compilation uses `-Werror`, so Error Prone and javac warnings fail the build as well as errors. |
| JaCoCo | Reports test coverage; the CI coverage gate below enforces the minimums. |

- Keep tool versions and rule sets in version control, wired into Maven. SpotBugs MUST analyze all production modules and fail `verify` on every unsuppressed finding.
- Fix violations rather than disabling rules. A suppression MUST be as narrow as possible and state its reason; it MUST document an intentional API/ownership contract or a verified analyzer false positive, never conceal a real defect.
- Do not exclude production code from coverage, or add assertion-free tests, to reach the minimum.
- The default test run MUST meet the minimum on its own, without opt-in experiments or benchmarks.

Spotless MUST format production, test, and benchmark Java sources with the checked-in Eclipse profile
and order imports consistently. Run `mvn spotless:apply` before `mvn spotless:check` or `mvn verify`.

Error Prone 2.42.0 MUST run during production and test compilation, including with the benchmark
profile. Compilation uses `-Werror`, so warnings fail it as well as errors. `ArrayRecordComponent` is the only
disabled check (records carry pixel buffers and lookup tables and are never compared by value), and generated
sources are excluded. Any other suppression MUST be `@SuppressWarnings("CheckName")` on the smallest
declaration, with a comment explaining why.

PMD is the coding standard check. [config/pmd/ruleset.xml](config/pmd/ruleset.xml) is its only rule set:

- PMD's Java quickstart rules (unused code, braces, unnecessary imports and qualifiers, error-prone constructs), applied to production and test code.
- A cognitive complexity limit: a method MUST score below 40. New and changed methods SHOULD stay below 25.
- CPD: production code MUST NOT contain duplicated blocks of 100 tokens or more. Test duplication MAY remain where sharing it would make a test harder to read.
- Rules excluded from the whole rule set, each with its reason in the file, are the only blanket exceptions. Any other suppression MUST be `@SuppressWarnings("PMD.RuleName")` on the smallest declaration, with a comment explaining why.

Coverage gate (GitHub Actions, full Java 21 container test run; part of the `CI / formatted commit` status):

- **Overall:** `solver-lib` and `solver-cli` MUST each cover at least **80% of lines and 70% of branches**.
- **New code:** on pull requests, at least **90% of the changed production lines** (against the PR base) MUST be covered. Changes without executable Java lines pass.

Decision (issue #71): overall is checked per module because the larger library would hide a low CLI in a
combined figure (combined was 90.8% lines / 75.4% branches while the CLI was below both minimums, at
79.5% / 69.5%; the library was 93.3% / 76.9%). CLI tests raised it to about 82% / 72% before the gate was
enabled. The gate lives in CI rather than `jacoco:check`, so focused local `-Dtest=` runs do not fail.
New code is measured by line, with a higher bar so that coverage does not erode.

Status: Spotless, PMD, CPD, Error Prone, and SpotBugs run during `mvn clean verify` and fail on violations. Checkstyle is not implemented. Coverage minimums are enforced by CI, not by `mvn verify`.

#### Local validation speed (#130)

Small-edit feedback SHOULD use the explicit, module-scoped `validate.ps1` quick path rather than
repeated targeted `verify` runs. Quick mode MUST keep formatting, Error Prone compilation and selected
tests, propagate Maven failure and reject selectors that execute no tests. It MUST explicitly report
PMD/CPD, SpotBugs, coverage reporting/gates and packaging as deferred. It MUST NOT substitute for full
headless `clean verify` before merge and CI coverage enforcement. Documentation-only edits need no
Java build unless they affect tested documentation or build instructions.

PMD MAY reuse its built-in per-module analysis cache, but source and ruleset changes MUST still expose
violations. Full clean verification MUST remain uncached and retain existing thresholds, native/package
checks and test intent. Do not introduce shared mutable fixture reuse or parallel native tests without
independent safety evidence. More aggressive test/CI optimizations remain future work, not prerequisites
for a usable quick loop.

Local measurements on Windows, Corretto 21.0.5/Maven 3.6.3, offline with dependencies already present:

| Workload | Observed time |
| --- | --- |
| Pre-change library targeted `verify`, one native image-service test, warm/no compilation | 109.1 s (one baseline run) |
| Same selected test through quick mode, five warm runs | 19.1 s median; 17.4-21.4 s range |
| Pure library `PuzzlePieceTest`, warm quick | 14.5 s |
| CLI selector tests plus box-count parsing, warm quick (13 tests) | 14.7 s |
| Same CLI selection after a test-source removal forced library test recompilation | 42.4 s |
| Same CLI selection after merging main forced production/test recompilation in both modules | 104.6 s |
| Library image-service quick after `solver-lib` output was cleaned | 80.9 s |
| Standalone library PMD, cache disabled, three runs | 17.71 s median; 17.05-18.33 s range |
| Same PMD with caching, three runs | 13.79 s median; 13.62-19.28 s range; first run rebuilt the cache |
| Final targeted full-reactor `verify`, all existing quality/package checks, 15 tests | 171 s Maven time; all passed |

The warm native quick median was about 82% lower than the single original targeted-verify observation.
This is a deliberately smaller **feedback stage**, not an equally comprehensive verification run.
PMD's unchanged rule/scope checks separately improved about 22% by the three-run medians. These small
samples were collected on a shared machine, sometimes alongside independent measurement work; they
are not stable p95 estimates or promises for every test. The initial baseline with test recompilation
was 146.6 s and is not used as the warm comparator. "Clean" here means module build output, not cold
dependencies, OS caches or OCR model caches. Full-suite runtime has not been optimized or benchmarked anew.
An initial warm selected-feedback budget is 30 s for representative small library/CLI edits; recompilation
and expensive image/integration tests can exceed it. Investigate outliers rather than dropping coverage.
The post-main-merge run shows that full reactor recompilation can still dominate even without analyzers;
the quick path is not a fix for every build bottleneck.

Reproduce the quick/native workload and PMD-only comparison after compilation:

```powershell
.\validate.ps1 -Module solver-lib -Tests 'JigsawImageServiceTest#validatesConcaveLoosePieceRegionThroughPublicApi' -Offline
mvn -o -B -ntp -pl solver-lib "-Dpmd.analysisCache=false" pmd:check@pmd-check
mvn -o -B -ntp -pl solver-lib "-Dpmd.analysisCache=true" pmd:check@pmd-check
```

Retain the per-module cache between warm runs; `clean` removes it. Quick runs must never be used for
coverage claims; clean full verification removes stale JaCoCo data.

Validation included six launcher regressions, actual intentional compile/JUnit/formatting failures,
and cached PMD detecting a changed production source and changed ruleset, followed by restoration.
No intentional probes remain. Dependency/classpath invalidation relies on PMD's built-in mechanism
and has not been separately fault-injected. No test bodies, analyzer effort, thresholds, native safety
checks or CI verification jobs were weakened. Existing Bash formatting-automation tests could not run
in the local Windows environment (the available `bash` was the WSL launcher); they remain in Linux CI.

GitHub Actions MUST run headless verification of the full reactor with Java 21 and
the library with Java 17 in a digest-pinned prebuilt Linux image, including the
full CLI/MP4 tests and corresponding benchmark sources. Preserve overall and
changed-line coverage gates, report uploads, packaged CLI checks and formatted-commit
status behavior. There is no Windows CI job; Windows-specific regressions are
outside this verification coverage. Container CLI artifacts require compatible
FFmpeg shared libraries and MUST NOT be described as standalone distributions.

The image MUST be published separately to GitHub Container Registry on image-input
changes or manual dispatch, using repository-scoped package-write credentials.
Ordinary project builds MUST pull the prebuilt digest rather than compile native
OpenCV. Publication MUST retain source-commit provenance and report a digest for
an explicit CI update; do not silently follow a mutable tag. Verification requires
only package-read access, MUST preserve the image's private native dependency,
and MUST fail if the MP4 backend cannot encode/decode. GitHub still supplies a
Linux host runner. Compare successful equivalent hosted runs, including image-pull
overhead, before claiming a speedup.

Container migration also exposed a race in the worker-close interruption test:
it observed the caller in WAITING, then sampled the state a second time after the
interrupted caller could resume, falsely reporting that close never waited. Record
the successful observation immediately. Preserve the wait, interruption-restoration
and image-release assertions; no production worker behavior is changed.

Container experiment (#115, #121): provide a reusable Linux x86-64 Java 21/Maven image
that builds checksum-verified OpenCV 4.9.0 with FFmpeg, replaces only the Linux
native entry in its private Maven dependency, and checks mp4v encoding and decoding
through the Java binding during image creation. Preserve the Java API, other
platform binaries and all existing video tests. Container artifacts MUST be
identified as requiring compatible FFmpeg runtime libraries; do not present them
as portable upstream builds. This avoids production loader changes, but native
build equivalence and full-suite success require validation. Image construction
time and cached verification time MUST be reported separately; Docker alone does
not remove the need for a Linux host or establish a CI speedup.

Local Docker Desktop validation (2027-01-02): the image's three-frame mp4v
encode/decode check passed. On a Linux-local copy of revision `aa353e8`, full
headless verification reported 678 tests with no failures or errors (19 skipped);
all eight CI-script tests passed. Packaging/native-loader verification, Spotless,
PMD/CPD, Error Prone and SpotBugs passed. Overall coverage passed at 93.30% lines /
77.51% branches for the library and 80.88% / 71.11% for the CLI; benchmark sources
compiled. Changed-line coverage and hosted container CI were not exercised.
One successful image build took 20m 45s with some earlier layers cached; its final
uncompressed size was about 1.32 GB. Reusing that image with largely cold Maven
dependencies took 20m 02s for `clean verify` and 1m 26s for benchmark compilation.
The complete validation command, including copying the checkout and script tests,
took 21m 52s. A Windows bind-mount trial was stopped after unusually slow
compilation; LF shell-script checkout was also required. These local measurements
are not comparable to hosted Windows CI and do not establish a speedup. Native
image construction must be amortized across builds.

CI MUST apply and check Spotless formatting on every push to `main` and on same-repository PRs,
and push a Java-only bot commit when fixes are needed. Fork PRs MUST remain check-only with no write
credentials. Formatter errors, rejected pushes and analyzer findings MUST fail explicitly; no force
pushes or rule suppressions are allowed. CI MUST test the actual formatted commit, including its
merge with the PR base, and publish `CI / formatted commit` on that SHA because bot pushes made with
the built-in token do not automatically run another workflow. Branch rules must permit the bot push and can
require that status. Regression tests MUST cover no-op runs, fixes, formatter failure and stale pushes.

### 0.4 Test-driven development

Every behavior change and bug fix MUST follow red, green, refactor:

1. **Red:** write a small test for the acceptance criterion or bug and confirm it fails for the expected reason.
2. **Green:** write the least code needed to pass it.
3. **Refactor:** simplify the code while all tests and quality gates stay passing.

For image processing, assert observable properties on deterministic synthetic images (for example mask overlap, pixel error, or corner error) with stated tolerances. Changes justified by visual quality SHOULD also include a before/after comparison on a representative photo. Exploratory experiments MAY precede tests, but their code MUST be developed test-first before it enters the production pipeline.

## 1. Goal

Given a photo of a partially assembled physical jigsaw puzzle, its loose pieces, and an image of the completed puzzle artwork, automatically:

1. Detect the puzzle board, reference artwork, and loose pieces; reference artwork is optional. Show the proposed detections and let the user confirm or correct them.
2. Correct camera perspective and image rotation based on the puzzle board.
3. Produce clean board and reference images.
4. Create piece images with usable masks using curved lines to avoid jagged or incorrect edges.
5. Trace the gaps in the board using curved lines.
6. Match the pieces to the board's edges using shape, overlap, and orientation.
7. Rank useful placement suggestions from strongest to weakest.

Normal use must not require the user to draw regions or label pieces. A correction workflow is always available when automatic detection is uncertain.

## 2. Product principles

- **Automatic first, editable second.** Infer image regions and geometry automatically, but show editable proposals rather than making uncertain results opaque.
- **Keep evidence separate.** Report shape fit, artwork fit, seam fit, overlap, and registration quality independently as well as in any combined ranking.
- **Do not invent certainty.** If the best and second-best hypotheses are too close, show an ambiguous result and ask for confirmation.
- **Preserve source data.** Keep the original photo and retain the transforms needed to map every corrected coordinate back to it.
- **Reproducible stages.** Save intermediate masks, polygons, transforms, and scores so a user can inspect or rerun one stage without changing unrelated annotations.
- **Human feedback is data.** Confirmations, rejections, and edited outlines should be undoable and usable to improve later rankings.

## 3. User workflow

### 3.1 Start a puzzle

The user takes a picture or selects an existing picture. The application automatically proposes:

- the puzzle board boundary;
- the completed-artwork/reference region, if visible in the image;
- individual loose-piece outlines, including loose pieces resting on the board;
- already placed pieces and visible unfilled regions.

If the reference artwork is not in the selected image, the user can choose a separate image. The app should still detect and rectify its artwork region automatically when possible.

### 3.2 Review or correct

Show an overview with proposed board, reference, piece, and slot outlines. The user can:

- accept all high-confidence proposals;
- drag board/reference corners or select a different detected region;
- edit, split, merge, add, or reject piece outlines;
- adjust a candidate gap/slot outline;
- rerun only the affected processing stages.

Corrections must be saved with the puzzle session and reflected in later solves.

### 3.3 Solve and guide

For each candidate placement, show the piece, target slot, suggested rotation, score breakdown, and uncertainty. Present the clearest suggestions first. The user can confirm or reject a suggestion; confirmed placements constrain subsequent suggestions.

### 3.4 Update progress

The user can take or select a new board photo at any time. The solver registers it to the saved board, detects what changed, preserves known piece identities where possible, and reruns the affected placement ranking. It must not silently erase confirmed state when tracking is uncertain.

### 3.5 AR guidance

An optional live-camera mode highlights a detected loose piece and draws a guide to its predicted board location. It shows orientation guidance and only displays a precise target when board registration and placement confidence are adequate. If tracking is lost, the overlay must visibly pause or mark itself uncertain.

## 4. Functional requirements

### FR-1: Image intake and automatic detection

- Accept a camera capture or existing image.
- Detect the board quadrilateral/outline, reference-artwork region, and piece candidates without requiring manual coordinates.
- Provide confidence and an editable correction for each detection class.
- Support an explicit separate reference-image input when no reference is found in the scene.
- Surface missing/ambiguous inputs instead of silently choosing a poor region.
- The rectified workspace MUST include both the board and selected loose-piece region, even when
  they are separate. Outside-board detection remains limited to the selected region; old annotations
  without coordinate metadata retain their original loose-region-only mapping.
- Current CLI prototype: `annotate` asks the user to select board and loose-piece quadrilaterals and either select or skip the reference; automatic scene detection remains a target. `-silent` reuses saved regions and the saved reference choice without opening selection windows and requires annotations for the same photo and dimensions.
- The desktop selector offers an optional **Auto-fix corners** action after the user draws a rough board or reference quadrilateral. It locally snaps edges toward nearby image evidence and presents the result for review, adjustment, or undo; it does not detect or choose a region automatically and is not a correctness guarantee.
- **Reference-corner correction (issue #62):** Try a bounded translation only when every edge retains at least 50% of its strongest sampled gradient score, at least three retain 75%, and the total score improves substantially; otherwise retain the existing independent-edge correction. This preserves the selection's shape when a translation is accepted, but can still leave or worsen an inaccurate selection, so review remains necessary. The 48 MP, four-piece artwork scale assertion was already corrected to 6 by #55.
  On Windows/Java 21, four existing 1 MP generated scenes with a (+5,+5) pixel shift improved from 7.07 to 1.00–2.24 pixels mean corner error. Across 12 generated scenes covering box/poster references, 0.5–2 MP and 3x4/4x3 puzzles, the mean across four five-pixel diagonal shifts was 6.40 pixels with the old refiner and 2.37 with the guarded translation; for misshapen selections it was 5.20 with both. Individual results can worsen: seed 17's (+5,-5) shift went from 7.07 to 9.22 pixels. Synthetic artwork was undersized for the rendering plane; these results do not establish real-photo accuracy. An unguarded translation was rejected because it worsened misshapen selections.

### FR-2: Geometric and photometric correction

- Partially assembled board inputs are assumed to have a completed outer border, including all four corners.
  This does not imply that every pixel along a selected or rectified board edge is puzzle material.
- Estimate lens distortion when calibration is available; otherwise preserve a best-effort estimate and report its limitations.
- Rectify the board and reference artwork to stable coordinate spaces using detected corners.
- Record forward and inverse transforms from source photo to rectified board/reference and back.
- Normalize rotation and scale for analysis without discarding the original pixels.
- Keep any color/lighting correction separate from geometry so the solver can compare corrected and original evidence.
- In the current annotation workflow, save a board-aligned, color-corrected reference when correction is reliable; otherwise retain the original reference. Solve uses the corrected reference by default when available, unless the user supplies another reference.
- **Initial board foreground:** Where estimated piece scale and surrounding photo permit it, a distributed border-loss heuristic MAY propose a no-reference alternative. Preserve the existing nonzero and partial alpha for this additive alternative and retain the original mask when evidence is insufficient. Do not paint entire cells or border strips as foreground. The heuristic can miss artwork and add table pixels; it does not guarantee gap safety.
- Save board and corrected-reference fingerprints with verified alignment; reuse that alignment only while both files match. If provenance is absent or stale, report the fallback and register the reference again.
- Current annotations persist named pixel homographies and dimensions for photo-to-workspace, photo-to-board and board-to-workspace mappings, plus canonical-cutout-to-workspace transforms. Expose native-free public mapping/inversion/composition values. Computational preparation and rendering MUST use persisted similarity scales when present, reject stale dimensions and unsupported projective/nonuniform cutout scales, and retain an explicit legacy-estimate path when metadata is absent.
- Reference-assisted foreground refinement MUST preserve its original input and expose refined, changed, uncertain and rejected-proposal evidence with registration matrices and quality/rejection measurements. Require spatial support, held-out registration/color checks and bounded flow deformation; reject changes affecting more than 35% of board pixels. Do not describe checks fitted on all foreground as independently validated flow. Treat near-black reference coverage as a conservative uncertainty proxy, not an exact validity mask or proof that legitimate dark artwork is absent.
- Registration MUST keep ORB as its first attempt and try mutual-nearest SIFT matches only after ORB rejection, using the same ratio, spatial, geometric and held-out validation limits. Record both attempts when the fallback runs.
- Unsafe optical flow MUST NOT be applied. A separately validated homography may still support color correction after spatially held-out color validation. Without safe flow, board refinement MUST only restore reference-compatible color/texture regions, preserve existing foreground and partial alpha, leave uncertain reference coverage unchanged, and retain the 35% change rejection limit. Report that restoration-only mode separately from classification and edge snapping.
- After unsafe initial flow, a smoother retry may be used only when it passes the same deformation limits and improves held-out equalized grayscale error by at least 3%; exclude conservatively unknown near-black reference coverage and prevent held-out board pixels from influencing flow preprocessing. Because the held-out tiles select the retry, do not claim independent final flow validation. Keep board refinement restoration-only for this retry until its downstream effects are validated.
- Report the heuristic closeness score `100 / (1 + heldOutMedianLabError / 10)` with calibration diagnostics. It is not a probability or perceptual rating; comparisons require the same board and foreground coverage.
- On one real photo, the guarded retry changed a fixed-mask held-out mean Delta E76 from 15.504 to 13.465. A separate experimental score `100 / (1 + mean Delta E76 / 10)` rose from 39.21 to 42.62; it is not the report's median Lab score. Refinement changed 121,291 board pixels versus 112,931 before, with confidently occupied cells 807 versus 806. A first version that enabled classification changed 2,085,546 pixels and reported 755 occupied cells, motivating the restoration-only guard. These are exploratory results on one tuning photo, not proof of segmentation accuracy or generalization.

### FR-3: Piece segmentation

- Produce one mask, contour, bounding box, and canonical cutout per piece candidate.
- Remove table/background pixels while retaining the complete piece, including tabs and blanks.
- In `auto` mode, use the warm-table slicer when the table color and estimated scale are suitable; otherwise use the threshold detector and report that fallback.
- Detect loose-piece candidates both outside and inside the selected board region so loose pieces resting on the board can be included.
- In the warm-table slicer, remove shadowed table from piece outlines only where the removed patch differs in colour from the adjacent piece and the new cut follows a visible edge. Otherwise keep the patch.
- Smooth small segmentation noise without erasing real jigsaw features.
- Detect touching or merged pieces and propose splits; expose uncertain splits for correction.
- Before allocating a piece cutout or its mask/rotation intermediates, reject source or expanded
  canonical bounds above 2,000,000 pixels or 32,766 pixels per side. Apply the same limit to
  workspace bounds before supersampling a trace mask.
- Skip an over-limit loose-piece candidate and continue with the rest (issue #97); one bad
  detection must not abort the run. Never skip silently: report its ID, dimensions and limit plus
  the total skipped. Leave it out of cutouts, trace mask, annotations and inventory, and do not
  reuse its ID. A genuine large group can also hit this conservative work limit, in which case
  readiness reports the inventory mismatch (solvers without partial assembly still refuse it). If
  every candidate is skipped, the result is the same as detecting no pieces.
- **Oversized-cutout safeguard (partial issue #85):** One saved 100-candidate real-photo run had
  14 rectified boxes exceeding 2.2 times the estimated width or height. Its largest canonical
  cutout was 7,130 x 6,347 (45,254,110 pixels); only one of the 100 saved canonical cutouts
  exceeded 2,000,000 pixels, while the next largest was 1,791,582. This comparison checks saved
  canonical sizes only. A local replay of the saved rectified polygons, approximately projected
  back to native cutout scale, accepted 99 and rejected the same oversized contour at 6,234 x 3,496;
  it did not rerun detection or measure accuracy. Against the same main revision, seven paired
  generated scenes (300/600/1000-piece requests, colored/white artwork, plus one touching layout)
  retained identical detection counts, matched IoU and boundary scores; all 871 exported cutout
  PNGs were byte-identical. These limited cases establish no real-photo accuracy. The limit prevents
  this class of excessive per-piece allocation by failing explicitly; it can also stop on genuine
  large pieces and does not resolve forest fallback quality, smaller tabletop contours, or merged
  groups. The 2-million-pixel threshold is a conservative work budget, not a validated accuracy
  threshold. No improvement in detection or solver results is claimed.
- **Photo fallback diagnostic (issue #85):** On one additional local capture of the same puzzle
  and table, a quarter-resolution detector comparison used approximate region polygons and
  23 manually selected piece-interior points plus 22 table points selected before detection.
  The estimated piece size was 67 x 59 pixels. The default refined forest matched 4 of 23
  piece points one-to-one, and local warm-table matched 4 of 23, with no table points covered
  by either. Exploratory local warm-table runs at 48 x 40 and 40 x 40 matched 21 and 20
  piece points respectively, with no table points covered. These alternative sizes were tried
  after inspecting the initial results and are not held-out validation. Point matches do not
  measure instance precision, full recall, split/merge rates or boundary quality, and the same
  puzzle and table cannot establish generality. This suggests size-estimation sensitivity worth
  investigating, but does not justify changing the fallback policy or hard-coding a scale factor.
- Include loose pieces on the board in the unplaced-piece inventory.
- When estimated pieces are under 40 px on their short side, the warm-table slicer MUST segment an enlarged crop (at most 3× and 24 megapixels) and map outlines back to photo coordinates.
- The warm-table slicer MUST exclude the reference-artwork region from loose-piece detection.
- The warm-table slicer rejects unusually slender candidate outlines close to the reference relative to the estimated
  piece aspect ratio, reducing false detections from box sides. This heuristic can miss unusually slender nearby pieces
  when the estimate is inaccurate; real-photo accuracy remains unverified.
- A candidate on the board MUST be removed from board occupancy as a stray piece only when it differs from the reference artwork at that position. Without a reference, board occupancy is left unchanged.
- Avoid classifying artwork texture or internal printing as a piece boundary without supporting shape/seam evidence.

### FR-4: Completed-board and gap tracing

- Trace likely seams between placed pieces, including seams surrounding completed regions.
- Consider small piece pitches by enlarging low-resolution boards for grid counting, bounded to 6x and
  2,000 pixels on the longest side. Require distinct periodic seam evidence on both axes; report no grid
  when the evidence is insufficient rather than inventing one from weak texture.
- **Grid counting evidence and limits:** The former 3x limit excluded eight rows on an 81-pixel-high
  board before scoring. On 15 previously saved distinct white boards, exact grid counts improved from
  12/15 to 15/15 using the same images and masks; nine pairs of spaced/touching runs share board
  configurations and are not independent. On 14 additional generated white and procedural-color scenes,
  exact counts improved from 12/14 to 14/14; four use rectangular grids. On 12 prior varied-size
  generated boards (4x4 to 20x20), exact counts improved from 11/12 to 12/12. On 20 fresh seam-free
  synthetic textures, false grids decreased from two to zero; two of those seeds became regression tests
  after evaluation. Full annotation reruns on five selected previously failing scenes reproduced the
  corresponding count improvements. The 12-board mean seam F1 at two board pixels changed from 0.8782
  to 0.8786, but the corrected 20x20 case remained at 0.005.
  Five-sample median full-outliner times on three saved boards rose from 0.032, 0.029 and 0.314 seconds
  to 0.059, 0.072 and 0.562 seconds respectively, after two warmups; these local timings are not a
  throughput benchmark. Generated scenes share a renderer and truth-derived region selections, and
  seam truth is approximate. No independently checked real-photo accuracy is established. Upsampling
  cannot restore missing photographic detail, and readiness must still require independently confirmed
  dimensions for inferred grids.
- Trace small-pitch seams at increased internal resolution, enlarging by at most 2x and never enlarging
  past a 2,000-pixel longest side; preserve the saved image and return seams in original coordinates.
- Distinguish true piece seams from printed artwork edges, glare, shadows, and background-removal holes.
- Identify candidate missing slots from interior gaps and/or neighboring seam evidence.
- Any estimated grid guides over gaps must be identified as approximate guides, not detected piece boundaries; they must not count as occupied pixels during matching.
- In the current solver, split connected gaps using the estimated grid and rank empty cells adjacent to the detected completed-puzzle boundary. These cells and the boundary remain approximate.
- Current annotation progress and solver preparation MUST share occupancy classification. Preserve uncertain central-cell coverage rather than forcing it to occupied or empty; save grid provenance as `EXACT`, `INFERRED` or `UNKNOWN` independently of human-readable notes.
- Region selection MUST distinguish the printed-art crop from an optional four-corner polygon around the full physical reference object. Project that polygon into board space and exclude its footprint from board foreground, reference registration/refinement, seam and grid evidence. Cells whose central sample is mostly occluded MUST remain `UNCERTAIN`, not `EMPTY` or `OCCUPIED`; visible neighboring cells remain classifiable. A footprint outside the board clips to no occlusion, and legacy annotations without the selection retain existing behavior. Report that the box hides board evidence and recommend moving it outside the assembled border before reannotation.
- Loose-piece selection MUST accept an editable simple polygon of at least three points, while retaining the existing rectangle-first workflow and saved four-corner selections. Persist and restore its vertices, reject self-intersecting or degenerate boundaries, and honor the polygon in rectification and candidate detection, including on-board candidates. Do not treat it as a hole or as evidence of hidden board cells. The library MUST expose the same polygon validation to region selectors using public, native-free point types.
- Offer `-board-outline-algorithm standard|interlock-photo` as an independent opt-in preview for annotation and generated-scene annotation evaluation. The experimental candidate polygons and seams MUST use the existing foreground mask, report uncertainty and incompleteness, and remain separate from solver inputs. Default to standard and include the selection in the whole-run cache key.
- Annotation evaluation MUST score the saved standard and, when selected, experimental placed-piece candidates and internal seams against generated truth, separately from grid inference. Report misses, extras, matched polygon quality and two-pixel seam precision/recall, with unavailable denominators explicit. Disclose the approximate seam truth and synthetic-only limitations.
- **Decision and evidence:** Keep interlock/photo review opt-in and out of solving because improvements are mixed. In 18 white 8x8 scenes (seeds 67001-67003, three cut styles, spaced/touching loose pieces, 60% completion, 0.5 MP, no loose pieces on the board), the nine distinct board configurations included six correct grids, two incorrect grids and one unavailable grid. With correct grids the experimental preview matched 38/38 placed polygons in each configuration at IoU 0.5, but one produced 20 extra polygons. With incorrect or unavailable grids it matched none. Seam F1 increased in four, decreased in four and was unavailable in one of the nine configurations. On colored seed 48007 at 12 MP, with the production mask and the correct 15x13 grid, standard versus experimental polygon matches were 112/117 versus 109/117, and seam F1 was 0.903 versus 0.882. Standard polygons are watershed traces whereas standard seams are the separate grid-seam result; these numbers do not compare identical stages. Scene masks, projected outlines and the eroded-union seam truth are approximations, and this limited synthetic set does not establish real-photo performance.
- Store each slot's polygon, bounds, neighbors, evidence source, and confidence.
- Allow correction of false, fragmented, or missed seam/slot traces.

### FR-5: Piece-to-slot matching

For each piece, slot, and plausible rotation, calculate and retain:

- silhouette/contour compatibility, including tab/blank and side-profile agreement;
- candidate-piece overlap with the occupied board and spill outside the slot;
- color and local artwork/texture similarity to the corresponding reference region;
- seam compatibility with neighboring placed pieces;
- geometric registration quality and detector confidence.

Rotation search must support arbitrary in-plane piece orientation; an implementation may use coarse-to-fine search. Shape and artwork evidence must remain inspectable and independently weighted.

The CLI and library MUST default to the experimental `best-buddy` contour assembler. Record the selected algorithm in solve reports and cache keys. The current assemblers do not support face-down matching or slot score/margin thresholds; legacy CLI options for these are accepted with an explicit warning and ignored.

All five assemblers MAY run an opt-in, default-off post-solve artwork diagnostic without changing
placements or completion. It MUST report per-suggestion and aggregate raw measurements, or explicit
unavailability for missing artwork/reference, white puzzles, unreliable registration and insufficient
coverage. Reuse corrected references only when their board and reference fingerprints match; otherwise
require reliable registration. Include the option in the cache key and preserve published reports.
Measurements are not calibrated probabilities or correctness claims; previous real-photo color matching
was ineffective and the diagnostic remains experimental.

### FR-6: Global solve and ranked suggestions

Contour edges MUST include both snapped corner endpoints when calculating their normalization chord. Adjacent edges share the corner sample; the directional scoring formula and greedy rotating-cluster assembly remain unchanged.

- Enforce one piece per slot and one slot per piece in a proposed complete assignment.
- Treat confirmed placements as constraints and reject assignments that collide with the board or contradict confirmed neighbors.
- When choosing a set of suggestions, use a global one-piece-per-slot assignment so a locally lower-ranked candidate may be selected when it improves the complete assignment.
- Fit and animate canonical cutouts using persisted coordinate scales when available, including generated cutouts at their original board scale. For legacy photo data without transforms, cap unusually large candidates using their rotated silhouettes rather than the rotated bounding rectangle.
- **Readiness reconciliation:** expose `inspectReadiness` with immutable grid provenance, occupied/empty/uncertain cells, inventory, solver capabilities and machine-readable issues with corrective actions. Reject inconsistent board counts, uncertain occupancy, invalid/duplicate IDs, missing or unusable cutouts and unsupported scales before assembly, using `PuzzleNotReadyException` at the public solve boundary. Contour solvers may proceed provisionally on an inventory mismatch; report the discrepancy without inventing IDs or substituting ground truth. Do not silently drop malformed inventory entries. Distinguish invalid inputs from partial search results.
- **Grid plausibility preflight:** accept optional known piece count and explicit board-image rows/columns in solve options and the CLI; reject invalid or conflicting hints. Hints check the saved grid and do not replace it or fabricate occupancy. Block conflicting grids and, absent calibrated independent confidence, inferred or legacy grids without matching explicitly confirmed dimensions unless the caller explicitly opts into the unverified estimate. Preserve the distinction from independent confirmation and warn in solve reports. A selected reference overlapping the board blocks readiness and leaves all grid cells unknown; its print bounds are not assumed to describe the whole physical box. Unknown grids, occlusion, uncertain occupancy and placed-count conflicts leave expected loose inventory unknown and suppress inventory-correction advice. Preserve true mismatch diagnostics for confirmed grids and occupancy, including legitimate partial assemblies. Include hints in solve cache identity. `evaluate scene` accepts and records explicit hints without automatically substituting generated truth.
- **Image-only solve workflow:** `<image>` or `solve <image>` MUST open the existing interactive annotation selections, create or reuse a photo project next to the source named `<image-filename>.jigsaw`, and attempt the ordinary solve after annotation. Show the estimated grid when independent confirmation is needed and dimensions were not supplied; allow the user to enter independently known dimensions or explicitly use the estimate with a warning, without representing it as confirmed. Preserve other readiness checks, explicit cancellation and errors, the original image, and unrelated directories. `-force` reprocesses both annotation and solve. Generated suggestions remain provisional.
- **Grid preflight evidence and tradeoff:** On six new white 8x8 scenes (seeds 88001-88006, 60% complete, 0.5 MP, classic or rounded cuts, no loose pieces on the board), the saved grid was exact in 6/6. Before this change all six passed readiness; with no dimensions supplied this conservative policy abstained on all six, leaving expected inventory unknown. Supplying the truth-derived 8x8 dimensions as a test-only oracle allowed all six through the grid check; two retained a provisional inventory-mismatch diagnostic. In six older holdout runs (seed 67003, three cut styles, spaced/touching variants share each board configuration), four grids were wrong and two unavailable. Previously the four wrong cases were blocked by uncertain occupancy but nevertheless gave inventory-mismatch advice; the new preflight makes their inventory unknown. The supplied 8x8 dimensions also rejected the four wrong grids and could not repair the two missing grids. These tests are not independent real-photo validation or proof that a matching hint verifies occupancy. In the six new scenes, board-space loose-piece bounding-box width divided by true body pitch ranged 1.24-1.36 and height 1.29-1.36; treating those tab-inclusive bounds as grid pitch would bias count estimates, so no such equality threshold is used.
- **Unstarted puzzles:** the experimental `zolver` algorithm assembles an entirely unstarted rectangular puzzle from all available transparent piece cutouts and a saved grid, using border-first edge matching. Reject partial boards or missing pieces explicitly. The result is a heuristic, not a guarantee of correct assembly. It requires a saved grid, an empty board foreground mask and a transparent cutout of every piece. It does not support face-down pieces and ignores the score, margin and flip options. It MUST fail with an error if no assembly is found within its backtracking limit. Report only selected placements and include the upstream MIT license.
- **PuzzleSolver port:** `puzzlesolver` supports entirely unstarted and partially assembled rectangular boards using saved transparent cutouts, foreground and grid data. Preserve Joe Zeimen's directional nearest-contour-point score and greedy rotating-cluster assembly; use scale-aware Harris corner selection and a near-collinearity check for shallow generated tabs. Existing placements, including disconnected islands, MUST stay fixed and MUST NOT appear as loose-piece suggestions. Derive anchors without ground truth, including legacy generated boards with no placed-piece traces; do not score hidden seams between fixed pieces. Reject ambiguous/inconsistent foreground, overlapping cells, incompatible incidental edge types, and impossible grid fits explicitly. If merging stalls, return the anchored cluster for a started board or the largest grid-fitting cluster for an unstarted board; fail only if no cluster can fit. Mark the report, console, cached-result warnings and GIF/MP4 as PARTIAL, list unresolved loose-piece IDs, and report assembled/total counts including fixed pieces and the remaining cluster count. Do not invent relative positions for independent clusters or present a partial pose as a completed solution. Rejected merges MUST NOT mutate clusters. Report edge-pair progress and remaining clusters, include the upstream MIT license, and identify the algorithm as experimental. Reference artwork, flipped-piece search and slot acceptance thresholds do not apply.
- **Contour assemblers:** `puzzlesolver`, `best-buddy`, `loop-constraints` and `genetic` MUST support unstarted and partially assembled rectangular boards, using shape only. They require a saved grid and MUST NOT move placed pieces. Attempt mismatched inventories as provisional partial results, report count shortfalls without fabricated IDs, and retain detected candidates with unusable contours as unresolved with reasons. Fail explicitly if there are no usable pieces or fixed placements. `best-buddy` favors mutually closest edges, `loop-constraints` scores closed 2-by-2 cycles with bounded lookahead, and `genetic` evolves a bounded, deterministic population. Incomplete results MUST be marked PARTIAL and list unresolved pieces. These are experimental adaptations, not reproductions of the published solvers.
- **Independent assembly screening:** after search, measure suggested silhouettes against occupied board pixels, board bounds and other suggested silhouettes; measure geometric support along suggested-neighbor seams independently of the search score. Persist the measurements, heuristic tolerances and diagnostic reasons. Keep assembly completion distinct from `CONSISTENT`, `INCONSISTENT` or `UNVERIFIED` geometry. A consistent screen MUST NOT be described as proof of piece identity, artwork agreement or real-world correctness. Preserve partial results and questionable suggestions with explicit diagnostics rather than silently deleting them or claiming they are confirmed.
- Reports and animations MUST preserve placement order: final assembly order for `zolver`, excluding undone attempts; first participation in accepted cluster merges for `puzzlesolver`, using final coordinates and rotations.
- Rank hypotheses using score and ambiguity margin, not score alone.
- Show alternatives when the best candidate is not clearly better than the runner-up.
- Permit partial solutions: unresolved pieces/slots remain unresolved rather than receiving forced assignments.
- Recompute assignments after confirmations, rejections, outline corrections, or a new photo.

### FR-7: Guidance and AR

- Highlight the selected loose piece and predicted target.
- Indicate target position, rotation, and a concise explanation of why the suggestion ranks well.
- The CLI MUST write a suggestion animation as MP4 by default and support GIF when requested. If the animation displays a match score, label it as a ranking score rather than a probability.
- Start animated pieces in their saved workspace orientation and position. Normalize incorrect rotation metadata from older generated annotations in memory without modifying their saved annotations or ground truth.
- The MP4 MUST show the workspace alongside an uncluttered slot close-up throughout each placement.
- The MP4 MUST display the selected algorithm, including when there are no suggestions.
- MP4 and GIF animations MUST show the initial workspace, then one completed placement per frame at 15 FPS (approximate for GIF), with no intermediate movement. Include every placement, with no frame or duration cap. Each placement adds matching source and destination outlines and a connecting line, which stay visible. Rendering MUST report completed and total frames, percentage and average rendering FPS.
- Mark flipped pieces and make clear that their front artwork is unknown.
- Show an empty-state message when there are no suggestions, and report MP4 encoder failures.
- The displayed score is an uncalibrated ranking score, not a probability, and is not recomputed after placement refinement. The current animation labels it "Match score" rather than explicitly identifying it as a ranking score.
- In AR, track the board plane and piece pose, draw a line/target overlay, and indicate when registration is not reliable.
- Keep visual guidance synchronized with the current puzzle session and confirmed placements.

### FR-8: Persistence and diagnostics

- Save source image references, transforms, detection results, masks/contours, reference region, board state, candidate scores, user corrections, and placement confirmations.
- Every newly published real or synthetic annotation MUST record a boolean `referenceAvailable`: `true` when the annotation run includes a reference image and `false` otherwise. This records image presence, not artwork-scoring suitability: a white synthetic puzzle has a reference image but no useful artwork. Legacy annotations without the field infer availability from their saved reference regions and artifacts; an explicitly available reference whose required file is missing MUST report an error.
- The default and other contour assemblers use shape only. The `zolver` assembler may compare colors between piece edges without a reference. A reference image supplied at solve time overrides the saved reference choice without changing the saved annotation; report the actual reference used.
- `solve` MUST accept an optional reference-image path, or `choose` to open a file chooser.
- Make correction and confirmation actions undoable.
- Provide an exportable diagnostic report containing stage notes and score components without requiring the user to inspect logs.
- Interactive desktop `annotate` MUST ask before board analysis for an approximate or box piece count, accept a positive whole number or an explicit unknown choice, and persist it as `nominalPieceCount`, separately from a genuinely exact `confirmedPieceCount` and `boardTrace.progress`. Never prefill an image-derived estimate as a user-supplied count. Nominal counts guide grid selection using nearby totals, image seams and rectified board aspect ratio; exact count inputs retain exact-factor selection and conflict checks. Without a count, retain image-based inference. The resulting dimensions and occupancy remain provisional and use the same selected grid for tracing. If no feasible grid exists, report that explicitly. A disagreement with a confirmed exact count MUST make the grid unreliable during readiness inspection, whereas a nominal count need not match exactly. Include both counts in whole-run cache identity. Cancelling MUST abort publication. Non-interactive annotation does not prompt. The workflow continues to report estimated total, placed, and remaining counts as estimates, not confirmed progress. Solve fails explicitly when a missing board image, grid, or foreground mask prevents assembly.
- When solving an image, independently supplied dimensions that differ from the estimated grid MUST retrace and reclassify occupancy using the saved selections and the supplied dimensions, subject to tracing limits and confirmed exact-count conflicts. Include those dimensions in annotation cache identity, preserve the original photo, and publish only completed annotations. Project or dataset hints continue to check rather than alter the saved grid. Correction does not verify seam tracing or hidden occupancy, and cancellation stops the solve.
- **Count-guided grid check:** Exercised the production outliner on 33 idealized, empty rectangular boards: 11 grids from 4x4 to 50x20 (columns x rows), each with piece width-to-height ratios 0.8, 1.0, and 1.2. Board widths were `columns * 20 * ratio` pixels and heights `rows * 20` pixels; the true count was supplied. The chosen grid matched in 10/11, 11/11, and 11/11 cases respectively. At ratio 0.8 a 30x20 grid was guessed as 25x24, demonstrating why the result remains unverified. An initial per-axis image-counting-resolution cap also rejected a 50x20 example at ratio 1.2; bounding each grid dimension by the existing maximum counting dimension instead retained a finite tracing limit and accepted that case. These synthetic rectangles have no artwork, seams, perspective errors, segmentation errors, or occupied cells; they do not measure real-photo accuracy or seam quality.
- **Nominal-count evaluation:** Compared the old exact-factor path and nominal-count path on the same eight idealized grids: 8x6/50, 12x8/100, 17x12/200, 21x15/300, 26x19/500, 36x28/1000, 38x27/1000 and 40x25/1000 (columns x rows / nominal total). Cell widths/heights in pixels were respectively 20/20, 24/20, 16/20, 20/20, 22/20, 22/20, 20/20 and 20/20. On uniform images with empty masks and no seams, exact factors chose the true grid in 1/8 cases versus 4/8 for the nominal method; in particular 36x28 was guessed as 38x27. On the same boards with dark two-pixel straight lines at every internal edge and full masks, the exact-factor path remained 1/8 while the nominal method was 8/8. This deliberately includes inexact labels and is not an evaluation of exact-count behavior. These are idealized development fixtures, not a held-out real-photo evaluation: the lines are easier than realistic seams, while empty masks provide no seam evidence. Texture, perspective, occlusion, rounded counts beyond the 10% window and real puzzle-piece proportions can change the outcome. The 10% window contains the published 100-to-104 and 1000-to-1008 examples, but has not been validated as a universal tolerance. The 0.3 count penalty is a heuristic, not a fitted probability.
- **Held-out generated boards:** Generated six new white puzzles with seeds 81701–81706, 70% completion, no scene rendering, and RANDOM, CLASSIC, JITTERED_GRID, ROUNDED, RANDOM and CLASSIC cuts respectively. Their true grids and nominal counts (columns x rows / count) were 8x6/50, 8x12/100, 10x10/100, 15x10/150, 17x12/200 and 19x26/500. On the same saved `board-region.jpg` and generated `board-gap-outline.png` alpha mask for both methods, exact factors returned 10x5, 10x10, 10x10, 15x10, 20x10 and 20x25 (2/6 correct); the nominal method returned the six true grids (6/6). These boards and their masks come from synthetic truth, not a real photo or the real-photo mask pipeline. This small held-out set does not establish accuracy on colored artwork, photographs, imperfect masks or other manufacturers.
- Never overwrite original photos.
- Version persisted session/result schemas and define compatibility or migration behavior before saved data becomes a supported cross-version contract.
- Store complete per-run reports separately and retain compact report references in `previousRuns`. Migrate embedded legacy history on the next successful publication without modifying previous run artifacts.
- `java -jar <cli.jar> --version` MUST report the nearest reachable `vMAJOR.MINOR.PATCH` Git tag, including commit distance and abbreviated hash when built after that tag. It MUST use build-time Git metadata rather than a separately maintained version file or manually updated Maven version; missing or invalid tag metadata MUST fail clearly.

### Non-functional requirements

- **Reliability:** malformed or incomplete inputs must produce a clear failure or an explicitly marked partial result, never a success-shaped fallback. Release gates must include corrupted files, missing stages, and out-of-bounds geometry.
- **Bounded resource use:** do not impose an application-level maximum photo size. Bound concurrent native-heavy per-piece work (half the logical processors, at least four where available and at most 14), release native allocations, and report candidate truncation. Memory use still depends on image dimensions; measure and improve it on target desktop and Android devices.
- **Performance:** measure each expensive stage separately on a documented representative dataset and hardware. Set numeric latency and memory targets before release; do not infer them from synthetic benchmarks alone.
- **Algorithm evaluation:** `evaluate puzzle` and `evaluate scene` are the solver-evaluation commands. Each MUST generate one input from the `generate` options (default 300 pieces, 80% complete) and compare assemblers on it without publishing a solve or animation. Run every applicable solver, or the one chosen with `-algorithm`, once for warmup and then 1–10 measured times (`-repeat`, default 1); support `-json`. Report correct grid positions, correct poses (position and rotation within 10 degrees), coverage, neighbor agreement and elapsed time separately for each. For unstarted puzzles only, allow one whole-assembly rotation and translation. Report failures per solver with a nonzero exit status. `evaluate puzzle` and `evaluate scene` MUST accept an optional output folder that keeps the generated files; otherwise they use a temporary folder and delete it. With `-json`, progress goes to stderr so stdout contains only the report. Synthetic fixtures do not establish real-puzzle accuracy.
- **Photographed-scene evaluation:** `evaluate scene` MUST run ordinary annotation and production assembly without substituting truth for masks, inventory, grid or scale. Disclose known-region selection; report detection misses/extras, matched IoU and conditional boundary scores, inferred-grid accuracy, evaluation-only truth agreement, production readiness, assembly coverage/pose/neighbors, independent geometry diagnostics, timings and stage failures. Use annotated board dimensions and canonical transforms for scoring; report unavailable pose evidence as null. Table/touching variation and real-photo accuracy remain unverified, not implied by passing synthetic tests.
- **Generated cut styles:** `generate` MUST accept `-cut random|classic|jittered-grid|rounded`, defaulting to a seeded `random` choice among the other three. Save and print the resolved style. Treat older puzzles without one as `rounded`. The same seed, dimensions, completion setting and cut style MUST produce the same geometry. Include attribution for the adapted CC0 cutting code.
- **Annotation-only evaluation:** `evaluate annotation` MUST generate a seeded scene, run normal annotation using its known regions and score it without invoking a solver. Report detection precision/recall, matched-pair IoU and boundary scores, per-match IDs and quality, missing and extra IDs, inferred-grid accuracy and timing. Disclose that known regions and synthetic scenes do not measure automatic region selection or establish real-photo accuracy. Support JSON and retain the scene, annotations and JSON report when an output directory is supplied.
- **Annotation bad-seed search:** `evaluate annotation-search` MUST require a new output directory, explicit starting seed and count of 1–1000, reject overflowing ranges, and accept the same scene and annotation options as `evaluate annotation`. Run consecutive seeds through normal generation, annotation and scoring, retaining each case and its replay arguments. Rank successful cases by ascending object F1 `2 * matched / (expected + detected)` (both empty gives 1), breaking ties by seed; report misses, extras, precision, recall and conditional matched IoU and boundary F1 separately. Record generation, annotation and scoring failures separately from ranked cases, continue other cases, and return nonzero if any case fails. Save an incremental JSON summary and support JSON-only stdout. Disclose the known-region, synthetic-scene and full-silhouette occlusion limitations.
- **Board-outline comparison search:** `evaluate outline-search` MUST accept a new output directory and either explicit comma-separated seeds, a single seed with an optional consecutive count, or a count of random distinct seeds. Record chosen seeds before starting so random cases can be replayed. Generate each scene once and score both board-outline methods on its same saved production mask, inferred grid and truth, without changing solver inputs. Retain each scene, annotations, previews, per-method scores and replay arguments; continue after failures and return nonzero if any fail. Report separate weakest-first rankings by best available piece F1 and seam F1, with unavailable values last, and explain that the best scores may belong to different methods. Support JSON-only stdout and preserve scoring and synthetic-scene limitations.
- **Comparison-search example:** For white 8x8 seeds 42, 43 and 44 at 60% completion and 0.6 MP, all three grids were correct. Standard versus experimental mean piece F1 was 0.428 versus 0.925 and mean seam F1 was 0.738 versus 0.742. Seed 44 ranked weakest for both metrics; the experimental method matched all 38 placed pieces but added 22 extra polygons. These three synthetic scenes are an example of the report, not evidence that the experimental method is generally superior.
- **Project layout:** CLI projects MUST distinguish photo-derived `detected` data from exact `generated` data, with independent annotation/solve reports, runs, and histories. Real-photo projects MUST NOT create an empty `generated` dataset. Root `solve` selects detected data when present, otherwise generated data, except that scene projects without detections require explicit generated selection; either dataset can be selected explicitly. Do not silently adopt or delete unrelated nonempty directories.
- **Generated scene reannotation:** On successful regeneration, use the new scene's known regions without loading coordinates from the previous photo, and preserve earlier generated and detection run histories. If annotation fails during scene generation, restore the previous generated report. Scene-project and explicit detected solves MUST reject annotations from an older scene, including after interrupted publication. Generated-scene paths under another `generated/runs` directory MUST be rejected; regenerate or reannotate a moved scene project before solving.
- **Generated synthetic benchmark:** `generate` MUST create a seeded puzzle in white or image mode, with transparent loose pieces, saved ground truth, and annotation artifacts that let the generated folder be processed directly by the `solve` CLI. Publish the annotation report, history, and timestamped run using the same folder structure as `annotate`; keep synthetic benchmark artifacts in that run. Regenerating into an existing generated-puzzle directory MUST publish a new run while preserving prior runs and reports; unrelated existing directories MUST NOT be overwritten. The optional `-pieces` count defaults to 1000; select a near-square grid of at least the requested count, or with a supplied image a grid following its shape with close to that count, and report its actual dimensions and count. Do not impose an arbitrary puzzle-size cap, though integer, image-format, memory, and disk limits apply. It MUST support an optional integer completion percentage from 0 to 100, round the placed-piece count to the nearest whole piece (halves up), and print the actual count; without the option generate an approximately half-complete puzzle. Place the border first, or a partial border if the requested count is smaller; then grow a seeded, connected interior shape. Zero completion has no placed pieces, and 100 has no loose pieces. Matching dimensions, seed, and completion setting MUST yield matching geometry, placement, and rotation in both modes. Generated evaluation requires at least one loose piece and MUST NOT be presented as real-photo accuracy.
- **Generated annotation scenes:** `generate puzzle` creates the existing puzzle dataset; opt-in `generate scene` MUST publish the same solve artifacts under `<output>/generated`, plus a seeded scene with a licensed table texture, a smaller reference printed on a box, placed and loose pieces, shadows, perspective, and photo-space ground-truth regions and piece polygons. The finite table plane MUST use seed-selected furniture from the construction catalogue, choosing the smallest fitting size of the preferred type and falling back to other types in seeded order when necessary. Puzzle, pieces, box, table and legs MUST be sized from the scene size guidelines below, vertical edges MUST follow the same camera projection as the horizontal planes, and the box MUST remain clear of the puzzle and loose pieces. The poster scene presentation (`-reference poster`, alias `-reference-sheet`) MUST replace the box with one matte printed sheet in the same reserved tabletop footprint, use the tabletop homography for the printed image and sheet bounds, and record zero box height. By default the seed chooses between box and poster. It MUST preserve the single unambiguous artwork reference, piece inventory, puzzle geometry and truth, avoid all puzzle/piece overlap, and add no third-party image assets. By default, the CLI (`generate scene` and the evaluation commands) MUST place some loose pieces near the board centre within empty puzzle space when they fit, without overlapping assembled or other loose pieces, and keep at least one loose piece on the desktop when any exist; `-no-board-pieces` MUST keep every loose piece off the board, and giving both options MUST fail. The library `SyntheticPuzzle.Options` keeps board pieces opt-in. Place loose pieces on the desktop away from its edges. Shadow geometry MUST follow one point light, with equal piece heights for placed and loose pieces and a larger box height; face shading uses the area-light approximation described below. Tabletop objects MUST share a front-facing standing-camera table-plane-to-photo perspective; save that homography and the corresponding unwarped points for verification. The raised reference MUST use a camera-consistent projection with its own saved top-plane homography and an accurately bounded printed image. `generate scene` MUST then annotate the scene with its known regions, without a selection window, into `<output>/detected` using the same folder layout as `annotate`. Scene evaluation verifies image identity and reports loose-piece precision, recall and matched IoU at a 0.5 threshold using deterministic greedy one-to-one pairing, plus mean board-corner error. Undefined metrics are reported as unavailable. Known-region runs do not evaluate region selection. Generated scenes are stylized and MUST NOT be presented as validated real-photo accuracy.
- **Cardboard material:** Scene piece edges MUST show subtle thickness, warm cut-edge tint, fine texture and fiber-like variation, confined to the existing rendered edge band so silhouettes, ground-truth geometry and solve artifacts remain unchanged.
- **Scene texture variation:** generated scenes MUST select a table texture deterministically from the seed, use the texture's physical scale, and cache and validate each downloaded texture independently. Add subtle seed-dependent, physically scaled directional grain, pores and scratches, and anisotropic highlight variation over the selected texture without changing texture selection or scene geometry. The microdetail is procedural rather than evidence of a specific measured material, and preserves black and white texture endpoints.
- **Scene camera finish:** the generated photo MUST use seed-deterministic mild vignette and sensor noise followed by high-quality JPEG quantization, while retaining PNG output and unchanged geometric truth coordinates. No lens distortion is applied so the saved homographies remain valid.
- **Seeded furniture construction:** table choice MUST use a separate random stream from puzzle cuts, texture selection and piece rotations. The catalogue MUST include coffee tables, dining tables, farmhouse tables and wooden writing desks; the old metal-leg desk and narrow console MUST NOT be generated. Record the selected style and physical dimensions in `tableModel`, including apron height. Coffee constructions include the existing square-leg/shelf model, a low rounded-top model with an open slatted shelf, and a pine-inspired model with an apron and raised shelf rails. Dining constructions include tapered outward-splayed legs, chunky farmhouse legs, dark trestles with floor crossbars and a central stretcher, and a traditional apron frame with tapered unsplayed legs. Trestle feet MUST spread only across table depth, and rendering/framing/contact geometry MUST share their positions. Farmhouse tables, writing desks, pine coffee tables and traditional dining tables MUST render wooden aprons below the tabletop. Floor height, projected feet and contact shadows MUST use the selected table height. Retain the previous tabletop sizes as wooden dining-table candidates, including the 200 × 80 cm fallback, and explicit packing failure without shrinking pieces. Removing styles and expanding the catalogue intentionally change historical seeded scenes; replay remains deterministic for the same generator version and inputs.
- **Handheld scene viewpoint:** frame the table from 105 cm above its surface and 20 cm behind its near edge, with small seed-dependent roll and a true pinhole projection rather than forced vertical alignment. Rendering and truth MUST use the same elevation-aware homographies; box occlusion footprints MUST follow the same camera rays. Bias the framing below centre while keeping the fitted tabletop, raised reference and leg-foot centres visible. The view is a reproducible fixture, not a calibrated phone-camera model.
- **Additional panel/square furniture:** include an open-storage coffee construction with full-depth end panels, a centre partition and raised bottom shelf; a square coffee construction with an apron and shelf; and an oak-inspired dining construction with straight end-frame legs, crossbars/ties and a longitudinal stretcher. Reuse existing seeded selection, face rendering and support/framing geometry. The narrow console and metal-leg desk MUST remain excluded.
- **Framing evidence and limits:** two manually inspected repository photos of the same room have far desktop-edge midpoints near 0.338 and 0.408 of image height. For 100-piece artwork scenes at seeds 42 and 43 (0.3 and 1.2 megapixels respectively), the old far-edge midpoint was approximately 0.179 and the revised midpoint approximately 0.340. This follows the framing cue without matching camera intrinsics, room contents, table dimensions or artwork. The photos are correlated and manually measured; this narrow comparison does not establish broader realism. Color is unchanged because no matched artwork or calibrated color target is available.
- **Combined scene comparison:** the [before](https://github.com/donaldsa18/JigsawSolver/blob/7b00da5613633663f4bc257a8daf5ff6770bddf0/docs/experiments/issue1-scene-before.png) and [after](https://github.com/donaldsa18/JigsawSolver/blob/7b00da5613633663f4bc257a8daf5ff6770bddf0/docs/experiments/issue1-scene-after.png) use the same artwork, box, 300 pieces, seed 42, 50% completion, rounded cut, clustered layout and 1 MP output. The after combines the revised framing, clustered layout and gloss; changed piece positions follow from the revised clustering. The optional sheet is not shown. These images illustrate the changes, not a measured realism improvement.
- **Scene artwork scan margins:** conservatively trim narrow near-black scan borders before both puzzle and high-resolution scene sampling, without changing source files or non-scene generation. Require a near-black outer edge and a bright transition within 5% of that dimension. Log accepted crops; retain ambiguous or wide borders. Deliberately black frames may resemble scans, so this heuristic does not establish artwork fidelity.
- **Scene contact shadows:** placed pieces, loose pieces, and the box MUST have soft, footprint-adjacent contact darkening in addition to their light-directed shadows, attenuating the underlying surface brightness.
- **Loose-piece layout variation:** offset the target for loose pieces on the board slightly from its centre and perturb desktop packing positions by a small seeded amount, checking the same widened silhouettes against obstacles and other pieces. Retry without perturbation if the irregular packing cannot fit. This breaks up aligned packing rows without changing the piece inventory, original seeded rotations, physical piece heights, or ground-truth silhouettes.
- **Box lid appearance:** render subtle, deterministic fold and paper/print variation in lid-plane coordinates before camera projection. Use shading to suggest shallow warping rather than displacing the surface: this preserves the exact printed-image bounds and the saved top-plane homography and ground truth. These are appearance cues, not a physical deformation model.
- **Desk environment finish:** use subtle, seeded, physically scaled variation in the desktop side finish and shade the floor according to its projected room coordinates and the shared point light. These are appearance-only changes: desk and leg dimensions, camera projection, and ground-truth geometry remain unchanged. A smooth finish variation avoids the visible segment bands caused by independently sampled rim colours; the floor uses ambient fill to avoid implausibly black distant areas. Visual realism remains unvalidated against real photographs.
- **Room and printed packaging:** render a seeded wood-plank floor in projected physical coordinates with a plain wall and baseboard behind the desk. Print the box or poster as brand packaging (below), retaining the complete undistorted reference in its saved bounds and placing all print outside those bounds; print the brand and piece count on visible box sides. These procedural finishes require no external furniture assets and do not alter camera or truth geometry. Visual realism remains unvalidated against real photographs.
- **Brand packaging (issue #31):** scene references MUST look like a real brand's puzzle. `-manufacturer random|<name>` selects Ravensburger, Clementoni, Educa, Trefl, Schmidt, Heye, Eurographics, Castorland, Jumbo, Buffalo Games, Ceaco, MasterPieces, Galison, Pomegranate, eeBoo, Cobble Hill, Springbok, White Mountain or New York Puzzle Company; `-reference random|box|poster` selects the presentation. Random choices MUST be derived from the seed, be reproducible, and be recorded in ground truth as `manufacturer` and `referenceStyle`. With `-cut random`, a scene MUST use its brand's cut; an explicit cut wins, and `generate puzzle` is unchanged.
  - **Decisions:** print real brand names as plain text with brand-like colour schemes and layouts, without official logos or artwork, to keep scenes recognisable without shipping third-party assets. The brand picks the cut so packaging and pieces agree: grid-cut brands use `classic`, ribbon/interlocking-style brands `rounded`, and random-cut brands `jittered-grid` (an approximation; no true random cut exists). White Mountain's cut was not confirmed and is assumed grid. Box sizes and colours are approximations from web research, not measurements.
  - **Not yet supported:** Gibsons, Cra-Z-Art, Dowdle, Lang, Anatolian, Melissa & Doug, wooden puzzles (for example Liberty), Wasgij (its box shows a different scene from the puzzle), Heye's triangular box and a true random cut.
  - **Evidence:** [before/after scenes](https://github.com/donaldsa18/JigsawSolver/blob/a35fb11103cce2c9f045008e707e1cbb154593bd/experiments/issue31-before-after.jpg), [all boxes](https://github.com/donaldsa18/JigsawSolver/blob/a35fb11103cce2c9f045008e707e1cbb154593bd/experiments/issue31-brand-boxes.jpg) and [all posters](https://github.com/donaldsa18/JigsawSolver/blob/a35fb11103cce2c9f045008e707e1cbb154593bd/experiments/issue31-brand-posters.jpg). Using one Met painting, 100 pieces, 50% completion, classic cut and seeds 1–6, missed loose pieces totalled 81 of 300 with the old box and 74 of 300 with random brand packaging. The grid was inferred in 6/6 old scenes and 4/6 new ones: seed 6's poster also fails with the previous reference sheet; seed 1 fails with a Clementoni box but not with Ravensburger, Eurographics or Heye boxes. The sample is too small to claim a change in accuracy.

- **Glossy piece faces:** render a light- and camera-dependent specular response on assembled and loose faces, with independently seeded per-piece surface tilt. Evaluate each face highlight over the same five-point area-light footprint as diffuse illumination (half weight at the center and one-eighth at each corner); this distributes the point-source lobe across a soft source without introducing a new random stream. The approximation is motivated by broad, soft face sheen visible in the repository photos, but does not model reflected surroundings or measured coating properties and is not photometrically calibrated. It must not change geometry, point-light shadow projection, or ground truth.

- **Printed faces and seams:** add a crisp recessed groove with a light-facing highlight to assembled interior joins and subtle seeded print grain, per-piece shading and an inset face bevel. These are raster appearance approximations, not changes to piece silhouettes or calibrated physical printing, and can be softened by downsampling.
- **Scene size guidelines:** generated scenes MUST use these real-world sizes.

  | Item | Size (cm) |
  | --- | --- |
  | Piece grid pitch | ≤100 pieces: 4.2; ≤200: 3.0; ≤300: 2.4; more: 1.9 |
  | Piece thickness / minimum gap / desk-edge margin | 0.2 / 0.15 / 4 |
  | Standard box (length × width × height), scaled per brand | ≤500 pieces: 33.5 × 23 × 3.7; ≤1000: 37 × 27 × 5.5; more: 43 × 30 × 6 |
  | Coffee top / height / thickness / corner radius | 90 × 55 or 118 × 78 / 45 / 5 / 0.6 |
  | Coffee leg width / inset / shelf height above floor | 5 / 4 / 16 |
  | Dining top (width × depth) | 120 × 60, 140 × 70, 140 × 78, 160 × 80, 180 × 80 or 200 × 80 |
  | Dining height / thickness / corner radius | 74 / 2.5 / 5 |
  | Dining leg width / foot width / inset / outward splay | 4.5 / 2.5 / 7 / 4 |
  | Farmhouse top / height / thickness / corner radius | 152 × 95 or 223 × 95 / 75 / 3 / 1 |
  | Farmhouse leg width / inset / apron height | 7 / 6 / 9 |
  | Writing-desk top / height / thickness / corner radius | 155 × 65 / 74 / 3 / 0.8 |
  | Writing-desk leg width / foot width / inset / apron height | 4.5 / 3.5 / 5 / 6 |
  | Slatted coffee top / height / thickness / corner radius | 140 × 60 / 37 / 3 / 8 |
  | Slatted coffee leg width / inset / shelf height | 4.5 / 5 / 12 |
  | Slatted shelf | 12 planks; 70% of each evenly spaced bay occupied |
  | Pine coffee top / height / thickness / corner radius | 100 × 75 / 48 / 3 / 0.6 |
  | Pine coffee leg width / inset / shelf height / apron height / shelf rim height | 6 / 5 / 12 / 6 / 3 |
  | Trestle dining top / height / thickness / corner radius | 160 × 81 or 235 × 100 / 74 / 3 / 0.8 |
  | Trestle leg width / foot width / lengthwise inset | 7 / 5 / 18 |
  | Trestle depthwise splay / floor crossbar / stretcher | depth / 2 − 21.5; 8 wide × 4 high; 6 thick, 25–31 above floor |
  | Traditional dining top / height / thickness / corner radius | 155 × 87 or 215 × 87 / 74 / 3 / 1 |
  | Traditional dining leg width / foot width / inset / apron height | 5 / 3.5 / 6 / 8 |
  | Panel coffee top / height / thickness / corner radius | 90 × 55 / 40 / 3 / 0.6 |
  | Panel thickness / support inset / bottom shelf top / shelf thickness | 3 / 4 / 10 / 3 |
  | Square coffee top / height / thickness / corner radius | 90 × 90 / 46 / 3 / 0.6 |
  | Square coffee leg width / inset / shelf top / apron height | 4.5 / 5 / 15 / 6 |
  | Oak end-frame dining top / height / thickness / corner radius | 220 × 100 / 74 / 4 / 0.8 |
  | Oak end-frame leg width / foot width / inset / splay | 10 / 10 / 18 / 0 |
  | Wooden apron rail thickness | 2 |

- **Generated artifacts and image input:** Include `board-region-background-removed.png` with transparent gaps derived from the exact generated piece masks. Image mode center-crops to the board aspect ratio. For puzzle generation, the cropped image must be at least 64 pixels per column by 64 pixels per row. Scene generation MUST warn and continue if local artwork is too small for its rendering plane. Do not modify the source image.
- **Scene resolution and detail:** Generate a 4:3 landscape photo at approximately 12 megapixels by default, with a scene-only `-megapixels` option from 0.1 to 48. Render scene artwork from the original source at the scene-plane resolution, including rotated loose pieces, rather than enlarging the solve-ready reference. Preserve solve-ready artifact behavior and ground-truth alignment. Scene masks originate at solve-ready resolution, and larger outputs require more resources.
- **Scene lighting variation:** Add soft area-light illumination around the existing point light for smooth highlight falloff, with seed-deterministic exposure and white-balance variation applied across the final photo. Keep point-light shadow geometry and ground truth unchanged.
- **Reproducible generation:** `generate` MUST accept any signed 64-bit seed, generate one when omitted, print it before downloads/generation can fail, and save it in ground truth. The same seed, options, generator/native-library version and image inputs MUST produce identical generated image bytes and substantive ground-truth data, including scenes. Publication timestamps, run identifiers and accumulated history remain intentionally distinct. Verify complete generated-run file sets across fresh JVMs, with different ambient native RNG states, concrete/random cuts, all scene arrangements and opt-in board pieces; verify that an automatically chosen seed can replay the generated artifacts.
  Compare corresponding pixels across repeated outputs, not colors at different coordinates: seeded room shading, sensor noise and JPEG compression intentionally permit unequal corner colors.
- **Artwork provider decision (issue #55):** When CLI generation or generated evaluation omits both `-white` and `-image`, use Rijksmuseum by default, as explicitly approved. Accept `-artwork-source rijksmuseum|met`; reject unknown providers and combinations with local/white artwork. Do not silently switch paintings/providers after a download failure, upscale downloaded artwork or lower scene quality. Local artwork retains its existing warning-and-continue scene behavior.
- **Rijksmuseum artwork generation:** Use the fixed `rijksmuseum-v1` catalog of native image identifiers, dimensions, image-specific public-domain/CC0 declarations and IIIF maximum output areas. Filter all catalog entries by required native crop dimensions and output area before seeded selection from sorted object IDs. On a cache miss, recheck the selected image's license on its own digital-image reference, not the metadata record's CC0 declaration; verify unchanged native dimensions and live server limits before downloading an exactly sized center-cropped JPEG. Apply bounded HTTPS downloads, provider-specific host/redirect validation, a 64-MiB image limit and a 100-million-pixel processing limit. Validate the decoded JPEG dimensions. Preserve the recorded geometric crop in both clean and scene rendering; do not run a second margin heuristic on prepared artwork. Frame removal is not promised for Rijksmuseum.
- **Artwork caching and provenance:** Atomically publish Rijksmuseum image bytes and metadata under a per-user, catalog-versioned cache keyed by the selected entry, native crop and output dimensions. Validate provenance and SHA-256 on every replay; incomplete/corrupt caches MUST fail explicitly rather than fetch or select a replacement. Return disposable working copies without deleting persistent cached assets. Publish the JPEG, provider/object/image identifiers, title, artist, credit, URLs, image license, catalog version, native dimensions/crop, output dimensions and checksum in each generated run. A seed/catalog alone does not pin remote bytes before the first successful cached download; retain the cache or saved run assets for durable offline replay. Changes to catalog contents require a new intentional catalog version.
- **Artwork selection evidence (issue #55):** The initial non-random sample is the first 100 results of Rijksmuseum's paintings-with-images search retrieved on 2027-01-01. Image-specific rights were verified for 99 entries; one was excluded for missing qualifying image rights. Among these 99 entries, native-crop/server-area preflight admits 97 at 2048x2048, 56 at 4096x4096, 53 at the default 31x33 scale-2 plane (4224x3968), 62 at 3840x2560, 71 at 2560x3840, and 38 at 4480x4480. None admit 4608x4608 under the captured 20,250,000-pixel IIIF area limit. These are catalog eligibility counts, not full-collection acceptance rates or successful-download guarantees; a server failure, changed rights/dimensions or a tighter live limit still stops the selected request. This broad preflight avoids tuning only for The Night Watch or the reported seed.
- **Live artwork evidence (issue #55):** Eight opt-in live client cases passed on 2027-01-01, each delivering an exactly sized JPEG and replaying byte-identically with network access disabled. The 31x33 scale-2 cases used the reported seed `6001884525460535897`, 42, -42 and `Long.MAX_VALUE`; additional cases used 20x30 and 30x20 scale-2 planes and 2x2 scale-6/scale-1 planes, including `Long.MIN_VALUE`. The reported seed selected object 200107828 and downloaded 2,753,659 bytes at 4224x3968, SHA-256 `8a4086d9fee0906d00ac65d2c7157c40088756085c2bd23cb1a8fd48f42e5a38`. The eight files ranged from 4,453 to 3,224,982 bytes. These verify artwork-plane delivery and cached replay, not annotation correctness or long-term service availability. Run with `mvn -pl solver-cli -am "-Dtest=RijksArtworkClientTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Djigsaw.test.liveArtwork=true" test`; normal tests remain independent of museum availability.
- **Implementation verification (issue #55):** The reported seed also generated a full 31x33-piece scene at 4000x3000 (12 MP), preserving the downloaded source bytes. Across affected-suite runs, 100 CLI and 41 library tests were discovered, with two conditional high-resolution skips and no remaining failures/errors. The final live-client/prepared-renderer rerun passed all 21 cases, including eight live download/offline replay cases and the full-resolution scene. Formatting, Error Prone compilation, PMD/CPD, SpotBugs and packaged-CLI verification passed. TDD exposed silent acceptance of truncated JPEGs and a host-less URL producing a null-pointer error; both now fail explicitly. A flaky scene-scale regression was pinned to seed 42 and its measured scale 6. The deliberate one-shot seeded selection has a method-local SpotBugs annotation using the library's existing provided-annotation dependency convention; no global check was disabled. The full unrelated test suite and real-photo annotation accuracy were not evaluated.
- **Explicit Met artwork generation:** With `-artwork-source met`, retrieve a public-domain highlighted painting from the Metropolitan Museum of Art Collection API. Choose seeded candidates from the sorted, fixed version-1 snapshot of all 422 highlighted-painting query IDs retrieved on 2026-12-31, not live offsets or a live collection-size bound. Screen a bounded-size decoded preview for strong rectangular borders on all four sides and crop likely frames from the image used for both puzzle and scene. Validate the remaining image and its size; for scenes, use a conservative estimate based on the requested resolution. This heuristic can miss frames or remove artwork; do not screen or modify user-supplied `-image` files. Try at most 12 distinct candidates, skipping intrinsically unsuitable images or non-public-domain objects. Image-download errors MUST stop generation, not change its painting. Save the original image, provenance, and lossless cropped image when used in the published run. `-white` and `-image` avoid museum lookup; scene generation may still need the table-texture download. Met pixels/metadata remain external, unpinned inputs: retain the original/processed images, provenance and explicit original grid for durable/offline replay if those inputs change. Scene table textures remain hash-pinned.
- **Reproducibility decision (issue #17):** Static object IDs alone do not stabilize selection: even append-only growth changes `Random.nextInt(total)`, while live search ordering changes the ID at an offset. Freeze the full query's ID snapshot rather than restricting diversity to a small hand-picked artwork pool. Do not append IDs to this snapshot without an intentional generator-version change. Do not retry unavailable downloads by selecting different images; availability must not silently alter a replay.
- **Reproducibility evidence (issue #17):** Four new regressions failed against the previous implementation before the fix. Before integrating concurrent main changes, fresh-JVM scene comparisons passed for seed 42/classic/spaced, -42/jittered-grid/touching, `Long.MAX_VALUE`/rounded/clustered, and `Long.MIN_VALUE`/random/spaced with board pieces enabled, using native RNG states 1 and 987 and complete generated-run file-set comparisons. Automatically selected seeds replayed identical white-puzzle artifacts. Independent live-Met seed-42 runs selected object 437609 and matched all 17 puzzle artifacts and all 19 scene artifacts (all non-JSON bytes exact, JSON trees equal). The scene PNG SHA-256 was `6dbc79aaff5ad3bd27c3977f26e09f6e005af120f9f981f1e82dca115c8e0d3e`; normal scene annotation also matched its 18-file set, image bytes and substantive report fields, with only publication paths/report/cache metadata differing. Scene comparisons used 0.1 megapixels; larger resolutions were not separately replay-tested. Full headless `mvn verify` on that pre-integration candidate passed: 351 library and 130 CLI tests discovered, 16 conditional/headless skips, no failures/errors; formatting, Error Prone, PMD/CPD, SpotBugs and packaged-CLI verification passed. External image changes are outside this unchanged-input comparison.
- **Integration verification (issue #17):** After integrating main's frame-cropping/background/splitter changes, all affected CLI test classes passed (65 discovered, one conditional high-resolution skip) along with the full formatting/static-analysis/package gates. Fresh-JVM replay also included a framed JPEG and verified its original and cropped artifacts. A fifth failing regression exposed malformed Met metadata being treated as another candidate; invalid required metadata now fails with its object ID and seed instead. The final packaged CLI repeated live-Met seed 42 with all 19 generated scene artifacts identical, the same scene SHA-256 above, and an identical 18-file annotation set containing 17 byte-identical images and equal substantive report data. The full suite was not rerun after integrating main; the complete affected CLI classes and quality gates were rerun instead.

  In a non-random exploratory sample of 23 Met web-sized public-domain previews, this screen identified
  18 for cropping, including visibly bordered objects 435853 and 701989; object 436244 was not detected
  despite a visible narrow border. The same images were used to tune the heuristic, so this is not an
  independent accuracy estimate, and full-resolution downloads can differ. Preserving the original and
  the processed image makes potential false-positive crops reviewable and reproducible.
- **Synthetic artwork scoring:** Generated annotations MUST record artwork availability. Solvers that use artwork MUST disable artwork scoring for white puzzles; older generated annotations without that field use their ground-truth mode.
- **Privacy:** image processing remains local. The CLI's default artwork generation contacts Rijksmuseum's data API and IIIF image host on cache misses; explicit Met selection contacts the Met. No local images are uploaded, and `-white` and `-image` avoid museum lookup. Scene generation downloads its seed-selected CC0 table texture from Poly Haven when a validated local cached copy is unavailable; it must fail clearly if the download fails. Any other network-backed reference lookup or cloud processing requires an explicit product decision, disclosure, and user control.
- **Native library cache:** the CLI MUST extract OpenCV to a per-user cache once per library build, verify it by size and CRC, and publish it atomically.
- **Portability:** the Java-only domain/ranking code must not depend on Android objects. Platform adapters must preserve the same coordinate, score, and result contracts.
- **Repeat runs:** reuse a completed annotation or solve only when its input, compiled-library/dependency, and output fingerprints match. Interactive annotation collects selections before checking the cache; `-silent` uses saved selections. The `-force` option bypasses reuse for either command; incomplete, modified, or older unversioned cache metadata must cause a fresh run.
- **Annotation stage contract (current behavior):** `ProcessingStage` notifications mark ordered work entry points and are not resumable checkpoints. The stage inputs and outputs are documented in [DESIGN.md](DESIGN.md#annotation-stage-contract). Annotation cache misses rerun the complete processing pipeline; partial stage reuse/invalidation is not implemented. Keep run publication transactional.
- **Usability and accessibility:** uncertainty and errors must be visible and understandable. Future desktop/mobile controls must not rely on color alone to communicate status and must support the platform's standard accessibility and input conventions.
- **Observability:** each stage must expose structured status, warnings, and evidence needed to diagnose failures without logging sensitive image contents by default.
- **CLI progress:** annotation and solve must display stage starts and elapsed times, indicate failed stages, and report a processing total separately from interactive region-selection time. Cached runs must show only stages actually performed.

## 5. Processing pipeline

1. **Intake:** load/capture image and validate dimensions, color channels, and orientation metadata.
2. **Scene proposals:** find board/reference quadrilaterals and piece-like regions; retain alternatives where ambiguity is material.
3. **Correction:** allow the user to adjust proposals; store the selected geometry.
4. **Rectification:** build stable board and reference coordinate spaces and preserve source transforms.
5. **Segmentation:** create piece and occupied-board masks; split touching candidates and keep confidence/evidence.
6. **Board state:** register the current board image to the reference, trace occupied seams, and find candidate gaps.
7. **Matching:** compare piece contours and artwork against slots under rotation; calculate component scores and alternatives.
8. **Global assignment:** enforce piece/slot uniqueness and confirmed-placement constraints.
9. **Guidance:** render the ordered suggestions and optional AR overlays.
10. **Feedback/update:** apply user confirmation or correction, persist it, and rerun only dependent stages.

Each stage must be callable independently for tests and diagnostics.

### Box piece-count OCR (#124)

Interactive annotation SHOULD suggest the advertised count from a selected full reference-box footprint
when no count is saved. Users MUST review/correct, choose unknown, or cancel; saved values and explicit CLI
counts take precedence. OCR MUST remain local, bound image/worker resources, surface failure to the manual
prompt, and never treat a suggestion as independently verified grid dimensions. Silent workflows remain
unchanged. Missing labels, unreadable text, conflicting numbers, glare, occlusion, and unsupported languages
can require manual entry. This implementation does not automatically find a box in an unselected photo.

Java-library comparison used the same local crops: Tess4J 5.23.0 failed native initialization on this Windows
machine; JavaCPP Tesseract 5.5.3-1.5.14 read 1000 among noisy real-box output but did not correctly read the
three initial generated boxes; RapidOCR-Java 0.0.7 detected 1000 next to PIECES in the real-box crop.
These are different bindings/models, not three independent Tesseract algorithms. RapidOCR was selected for
its learned text detector and demonstrated box-label result; its native/model packages add approximately
31 MB of compressed artifacts on Windows, plus transitive dependencies.

An initial low-resolution generated set (100, 500, 1000 pieces; three manufacturers, 1 MP) exposed unreadable
labels and an incorrect low-score raw reading of 800 for 500. The final packaged reader abstained on all
three rather than promoting the misread. On a separate-seed 4 MP set, it suggested all three advertised counts
correctly; the local real-box crop suggested 1000 with an uncalibrated OCR score about 0.88. Final packaged
worker calls took roughly 1.5-3.3 seconds including startup in this small test. The Windows shaded CLI was
146,309,695 bytes (about 140 MiB), including existing OpenCV dependencies. These are localized crop
checks, not a representative accuracy estimate or evidence of automatic box localization; no private
images were uploaded. Wider real-photo, language, layout, and resolution evaluation remains necessary.

Interactive board selection MUST warn before processing when the corner samples appear inconsistent, or when
fewer than three of the four lie inside the photo, and allow continuing, reselecting with the previous
corners, or cancelling. Selection guidance MUST keep corners on the actual board and request visible,
unobstructed table around it. This preview-scale color heuristic can miss similarly colored or uniformly
contaminated samples and can warn on strongly patterned surfaces or lighting; silent/saved-region workflows
remain unchanged. In a limited eight-seed synthetic check, 0/8 natural scenes warned and 8/8 warned after
injecting a contrasting patch into one corner; this is not a real-photo accuracy estimate.
The warning MUST show the photo, board and expanded sampling outlines, numbered sample patches, shaded
off-photo space, and per-corner pass/fail/not-checked explanations including approximate original-pixel edge
overflows. A sample skipped for being mostly off-photo MUST NOT be reported as failed.
Use labels and line styles as well as color. Color disagreement identifies the corners with the greatest
number of inconsistent pairwise comparisons; ties are ambiguous rather than proof of obstruction.

Pixels of the expanded context that lie outside the photo MUST NOT be sampled as table, either for the
warning or for background removal (#127). Decision: a single off-photo corner no longer warns. The earlier
rule warned whenever the context left the photo, and the black warp fill also triggered the inconsistency
warning. In a synthetic case with one corner off-photo, that fill caused shaded artwork to be removed.

For board-background removal, a rectified context whose shortest side is below 100 pixels MUST be
upsampled by at most 3x, subject to the 1600-pixel longest-side bound, before GrabCut. Use linear
interpolation for upsampling and map the segmentation back to board coordinates. This is a bounded
small-crop adjustment; it MUST NOT change the processing scale of larger contexts. The README records
paired synthetic improvements, the observed recall and timing tradeoffs, and remaining limitations.

When a usable piece-size estimate is available, board-background component filtering MUST scale its
cutoff using the transformed board area, excluding the expanded table context. Retain components at
least 1/16 of the estimated piece-cell area so disconnected artwork fragments are not discarded merely
because they are smaller than a complete piece; continue rejecting smaller specks. This is a heuristic,
not a guarantee that table-colored artwork survives GrabCut.

**Isolated annotation evaluation:** `evaluate annotation` MUST include individually timed correctness measurements
for rectification, loose detection, touching-component splitting, cutout export, board segmentation, reference
refinement, grid inference, occupancy, board tracing and cumulative saved artifacts. Isolated runs MUST supply
scene-derived upstream inputs only inside evaluation and label them `ORACLE`; cumulative runs MUST score ordinary
saved outputs without replacing them with truth. The public native-free result MUST expose stage identity, input
mode, measurements, timings, limitations and `MEASURED`, `UNAVAILABLE` or `FAILED` status. Missing measurements
MUST NOT become zero; stage failures MUST remain inspectable and cause a nonzero CLI exit status.

`evaluate stages <scene-ground-truth.json> <annotations.json>` MUST allow named stage selection and re-scoring
without regenerating the scene or changing annotation/solve results. Object metrics MUST expose misses/extras
alongside conditional matched IoU/boundary quality; mask metrics MUST penalize false-positive and false-negative
pixels. Cutout-export fidelity MUST be identified as preservation of supplied geometry, not detection correctness.
Grid inference MUST be tested against true dimensions; uncertain occupancy MUST count against accuracy.
Reference refinement MUST report preservation with an exact mask and before/after correction of controlled
dilated/eroded masks. These perturbations MUST NOT be described as robustness to arbitrary upstream segmentation
errors. Region selection and real-photo accuracy remain unverified.

The oracle loose-detection stage MUST execute the saved outside-board strategy and its actual fallback sequence
with oracle piece scale, report the selected strategy and the method actually used, and score threshold detection
before candidate splitting. A missing or unknown saved strategy MUST be unavailable rather than guessed. When a
loose-piece truth bounding-box center lies inside the board, this outside-only stage MUST be unavailable; cumulative
detection continues to score the actual saved outputs. Earlier stage reports that substituted warm-table detection
for other selected strategies are not valid strategy comparisons.

**Initial loose-piece comparison (2026-12-31).** Generated white 4x4 puzzles, 50% complete, 0.3 MP, without
loose pieces on the board, were evaluated against scene polygons using local baseline `cd62d92` with the corrected
stage evaluator. That baseline includes low-resolution board-segmentation changes not included in this PR. Each
strategy received the same generated scene for each row (verified with scene-image SHA-256);
42 classic/spaced and 43 rounded/touching were tuning cases; 44 classic/spaced and 44 rounded/touching were
held out before this comparison. The table shows cumulative matched/expected objects, detected count, conditional
mean matched IoU and total annotation seconds from one run. False detections equal detected minus matched; missed
pieces equal expected minus matched. Timings include the whole annotation, are not warmed up or replicated, and
must not be treated as algorithm-only benchmarks.

| Scene | Strategy | Actual method | Matched/expected | Detected | Matched IoU | Annotation s |
|---|---|---|---:|---:|---:|---:|
| 42 classic spaced | grabcut | grabcut | 8/8 | 8 | 0.797 | 3.64 |
| 42 classic spaced | auto | warm-table | 8/8 | 8 | 0.834 | 4.18 |
| 42 classic spaced | threshold | threshold | 8/8 | 8 | 0.742 | 4.51 |
| 43 rounded touching | grabcut | grabcut | 6/8 | 9 | 0.926 | 4.97 |
| 43 rounded touching | auto | warm-table | 8/8 | 8 | 0.894 | 4.12 |
| 43 rounded touching | threshold | threshold | 8/8 | 8 | 0.731 | 4.06 |
| 44 classic spaced | grabcut | grabcut | 8/8 | 8 | 0.797 | 5.37 |
| 44 classic spaced | auto | threshold | 0/8 | 0 | unavailable | 2.88 |
| 44 classic spaced | threshold | threshold | 0/8 | 0 | unavailable | 2.78 |
| 44 rounded touching | grabcut | grabcut | 6/8 | 7 | 0.875 | 5.51 |
| 44 rounded touching | auto | threshold | 0/8 | 0 | unavailable | 6.16 |
| 44 rounded touching | threshold | threshold | 0/8 | 0 | unavailable | 3.16 |

Across these four scenes GrabCut matched 28/32 truth pieces with four false detections; auto and threshold each
matched 16/32 with none. GrabCut's poorer touching-scene recall and the others' complete failure on seed 44
preclude selecting a universally best detector. IoU is conditional on matches and cannot compensate for missed
pieces. A tuning-only threshold trial changed the minimum saturation from 55 to 25 and multiplier from 0.78 to 0.5
(upper bound 115 unchanged): seed 42 remained 8/8 but IoU fell from 0.742 to 0.663 and boundary F1 from 0.984
to 0.909; seed 43 remained 8/8 with IoU 0.731 and boundary F1 0.962. The parameter change was rejected and
not evaluated on a new holdout. This is one parameter combination, not a complete sweep. The seed 44 outcomes
were visible before that trial, so they cannot serve as its independent holdout. Tests use synthetic white scenes,
known regions, two cut styles and one resolution; additional seeds, artwork, sizes, real photos and independent
holdouts are needed. No complete pipeline rebuild, comprehensive parameter optimum, or real-photo accuracy is
established by these measurements.

**Touching-splitter comparison (issue #7):** `evaluate splitters <scene-ground-truth.json> <annotations.json> [-json]`
MUST compare `none`, `color-watershed`, and `distance-partition` independently on the same saved photo,
oracle connected components and truth-derived piece scale. Save a named array of stage reports as
`touching-splitter-evaluation.json` beside the unchanged annotations; expose the same native-free results via
`SyntheticPuzzle.evaluateTouchingSplitters`. Reject stage-selection/unknown options and return nonzero for
failed algorithms. Each report MUST retain object precision/recall, matched IoU/boundary scores, input component
counts and contact recall (including clustered group members), and add `objectF1 = 2 * matched / (expected + detected)` with one-to-one IoU >= 0.5
matching. Missing denominators remain omitted; matched-only quality MUST NOT conceal misses or extras.
Full silhouettes, including hidden regions, remain the evaluation target.

**Decision:** retain production color watershed. The shape-only alternative uses existing separated
distance-transform peaks and partitions the candidate mask by nearest seed; it avoids artwork-gradient
dependence but assumes suitable seed locations and does not reconstruct occluded contours. An attempted
distance-watershed variant was rejected because it created a narrow wrong region in the touching-circle
regression. Comparison is evaluation-only: no truth enters annotation or solving, and synthetic results
MUST NOT be presented as real-photo correctness or proof of a generally optimal algorithm.

**Measured comparison:** 14 generated scenes, 4x4 / 50% complete / 0.3 MP, with white and committed
procedural artwork. Seeds 42 and 44 use classic cuts; seed 43 uses rounded cuts. Both textures run
all three seeds spaced and touching, plus seed 44 clustered. Each case scores all algorithms against
identical saved inputs. Aggregate object F1 below uses summed match/expected/detected counts, not an
average of case percentages.

| Arrangement (expected objects) | Algorithm | Matched / detected | Object F1 | Contact matches / expected |
| --- | --- | --- | --- | --- |
| Spaced (48) | none | 48 / 48 | 1.000 | unavailable |
| Spaced (48) | color-watershed | 46 / 50 | 0.939 | unavailable |
| Spaced (48) | distance-partition | 48 / 56 | 0.923 | unavailable |
| Touching (48) | none | 42 / 42 | 0.933 | 6 / 12 |
| Touching (48) | color-watershed | 45 / 49 | 0.928 | 10 / 12 |
| Touching (48) | distance-partition | 48 / 56 | 0.923 | 12 / 12 |
| Clustered (16) | none | 2 / 6 | 0.182 | 2 / 16 |
| Clustered (16) | color-watershed | 10 / 12 | 0.714 | 10 / 16 |
| Clustered (16) | distance-partition | 10 / 12 | 0.714 | 10 / 16 |

The alternative finds all contact-pair pieces here, but false splits reduce precision; neither method
is a universal improvement. Clustered scenes expose missed pieces despite high matched-only IoU.
The next tuning target is piece-count/seed validity, with spaced controls retained to detect over-splitting.
No thresholds or production selection were changed from these exploratory results.

[Raw per-case scores](https://github.com/donaldsa18/JigsawSolver/blob/2224798dae701a0c40d23dd0b337322c6a13a897/docs/experiments/issue7/splitter-scores.json) retain IoU, boundary quality and
single-run stage latency (Zulu Java 17.0.14 / OpenCV 4.9); timings are not warmed performance benchmarks.
[Before/after](https://github.com/donaldsa18/JigsawSolver/blob/2224798dae701a0c40d23dd0b337322c6a13a897/docs/experiments/issue7/same-scene-splitters.png) shows the identical seed-42 contact crop
in every column: unsplit oracle union on the left, each actual splitter output in the middle, and truth
on the right. The extra distance-partition cut is intentionally visible, not hidden.

Reproduce a white case with
`java -jar solver-cli\target\solver-cli.jar evaluate annotation <folder> -white -pieces 16 -seed 42 -completion 50 -cut classic -megapixels 0.3 -arrangement touching -annotation-algorithm threshold -json`,
then use `evaluate splitters` with the report's `groundTruth` and saved `annotations.json`.
For artwork, replace `-white` with `-image docs\experiments\issue7\procedural-art.png`; vary seed, cut and
arrangement as listed above. Results use cached renderer textures and these synthetic conditions only;
they do not establish correctness on photographed real puzzles.

Scene inputs MUST support opt-in `-arrangement spaced|touching|clustered`, preserving default spaced behavior. Touching
fixtures MUST verify silhouette contact, retain per-piece truth and contact evidence, avoid meaningful occlusion
or collisions with the board/box/other pieces, and fail explicitly if impossible. `evaluate annotation-suite`
MUST run a repeatable matrix of three consecutive seeds, three cut styles and both arrangements, retaining
per-case stage reports and errors. The first two seeds are tuning cases and the third a held-out check; synthetic
holdout results MUST NOT be represented as independently validated real-photo performance.

**Natural scatter:** `clustered` MUST deterministically form dense irregular small groups of 2–4 loose pieces,
including contact and a few mild overlaps, without changing artwork, orientation, draw order, or oracle solve
data. Target group sizes MUST be biased toward 3–4 pieces; clearance-constrained groups MAY stop at two.
Unattached pieces MAY retain their spaced layout. Pieces MUST clear the box and board; existing
`-board-pieces`/`-no-board-pieces` are the only explicit board-placement controls, and its placements MUST be retained.
The sum of pairwise overlaps MUST NOT exceed 15% of any piece's binary full desk-plane area; this conservative
budget also bounds union occlusion and prevents fully hidden pieces. Fail explicitly if no group fits or fewer
than two loose pieces remain. Persist group membership and per-piece full/visible/union-occluded pixel counts,
occluder IDs, and zero-based draw order. Preserve full silhouette truth in plane/photo space, not clipped
visible polygons. Existing evaluation MUST continue scoring full silhouettes, with this limitation disclosed;
visible-mask correctness MUST NOT be inferred. The fixed 18-case annotation suite retains spaced/touching
only, so occlusion does not silently change its established benchmark. Decision: relocating clumps within the
existing safe layout isolates natural scatter from camera/material realism and preserves default render output.
Measured same-artwork comparison (seed 42, 300 pieces, 50% completion, 1 MP): 149/150 loose pieces in
52 groups, 18 partially occluded, maximum union occlusion 3.413% of full plane area. Board/box geometry,
camera transforms, placed-piece truth and loose-piece ID/draw order matched the spaced base. This supports
the conservative overlap budget for this fixture only; it is not evidence of segmentation accuracy.
Round 3 retained that baseline and tested a denser group-size target on the same seed/artwork/300-piece,
15-by-20, 50%-complete, rounded-cut, 1 MP clustered scene. Clustered pieces increased from 149 in 52 groups
(mean 2.87) to 146 in 47 groups (mean 3.11); the remaining pieces stayed outside clumps. Partial occlusions
decreased from 18 pieces (maximum 3.413% of one piece's full area) to 16 (maximum 2.68%). The independent
known-region `loose-detection` stage, using oracle piece scale, changed from 34/150 matched, precision/recall
0.895/0.227, mean IoU 0.798 and boundary F1 0.949 to 36/150, 0.923/0.240, 0.805 and 0.953. Actual generated
annotation candidate count changed from 74 to 71. This single synthetic paired fixture supports the denser
group bias as a layout variation, not a general detection improvement: its recall remains below the spaced
fixture's 0.247, full silhouettes are scored rather than visibility-clipped masks, and real-photo accuracy
remains unverified. This change adds no overlap allowance; the existing conservative cap and truth
limitations remain in force. A same-seed spaced regeneration was byte-identical to the pre-change scene
(SHA-256 `7041b098abbaf219ee40a99b30cdbb9575e843dfa2b5781e7a7274f3b14088e1`), confirming the opt-in change
does not alter the default render.
The expanded CLI help exceeded the Windows subprocess pipe buffer during packaged verification. Smoke
verification MUST drain child output concurrently while retaining bounded waits; its focused regression
uses the actual expanded help rather than suppressing output or reducing documented options.

Evaluation-driven tuning MUST compare unchanged scene inputs and report tuning and held-out results separately.
Cutout-mask supersampling MUST use pixel-center coordinates consistent with resizing, with regressions for
centroid alignment and bounded area loss. Seam counting MAY upsample small board crops by at most 3x; it MUST
retain no-seam rejection and existing larger-grid behavior. The initial measured improvements and unresolved
segmentation/registration limitations are recorded in the README; they do not certify every stage as optimal.

**Splitter contour-width trial (2026-12-31).** The splitter MUST estimate the extent along its canonical
axis from the contour itself, not the projection of its axis-aligned bounding rectangle. The latter can exaggerate
the width of a rotated single piece and trigger an unnecessary split. The existing area estimate, watershed,
and seed thresholds are unchanged. This affects the threshold detector's split stage; the current GrabCut
photo-outline export does not invoke this splitter.

The table compares baseline `a986992` and the contour-width change using generated white puzzles, 50% complete,
known regions, threshold annotation, and no loose pieces on the board. The 16-piece cases use 0.3 MP; 64-piece
seed 43 and 51 cases use 1 MP, and seed 44 and 52 cases use 0.5 MP. Seeds 43 and 44 were tuning cases; seeds 51
and 52 were chosen as held-out checks before their results were examined. Each baseline/candidate pair used
byte-identical scene images (SHA-256). `matched/detected` and IoU below are **oracle splitting-stage** scores:
the splitter receives connected components of the exact truth union and the truth piece size, not actual
detector outputs. Matched IoU is conditional on matches; `detected - matched` is the extra count.

| Pieces, seed, cut, arrangement | Expected | Baseline matched/detected | Baseline IoU | Candidate matched/detected | Candidate IoU |
|---|---:|---:|---:|---:|---:|
| 16, 43, classic, spaced | 8 | 8/8 | 1.0000 | 8/8 | 1.0000 |
| 16, 43, rounded, touching | 8 | 8/8 | 0.9550 | 8/8 | 0.9550 |
| 16, 44, classic, spaced | 8 | 8/8 | 0.9959 | 8/8 | 0.9959 |
| 16, 44, rounded, touching | 8 | 7/7 | 0.9303 | 7/7 | 0.9303 |
| 64, 43, classic, spaced | 32 | 32/33 | 0.9915 | 32/32 | 1.0000 |
| 64, 43, rounded, touching | 32 | 32/35 | 0.9684 | 32/34 | 0.9784 |
| 64, 44, classic, spaced | 32 | 32/32 | 0.9996 | 32/32 | 0.9996 |
| 64, 44, rounded, touching | 32 | 31/33 | 0.9624 | 31/33 | 0.9624 |
| 64, 51, classic, spaced | 32 | 32/32 | 1.0000 | 32/32 | 1.0000 |
| 64, 51, rounded, touching | 32 | 32/35 | 0.9688 | 32/32 | 0.9925 |
| 64, 52, classic, spaced | 32 | 32/34 | 0.9783 | 32/32 | 0.9999 |
| 64, 52, rounded, touching | 32 | 32/34 | 0.9691 | 32/33 | 0.9789 |

Across the four held-out rows, matched pieces remained 128/128 while extra split components fell from seven to
one; both touching pairs retained 2/2 contact recall. Actual saved-annotation matched/detected counts were
unchanged in every row, including several scenes where threshold detection found no pieces. Therefore this is
an isolated-stage improvement, not evidence of improved end-to-end annotation. One unwarmed timing per stage
ranged from 0.009 to 0.113 seconds across both versions; it is not sufficient for a speed claim. Scenes use
white artwork and a limited renderer, not real photographs or all piece counts and layouts.

Reproduce each row with separate baseline and candidate builds and output folders:
`java -jar solver-cli\target\solver-cli.jar evaluate annotation <folder> -white -pieces <16|64> -seed <seed> -completion 50 -cut <classic|rounded> -megapixels <0.3|0.5|1> -arrangement <spaced|touching> -annotation-algorithm threshold`.
Compare the `TOUCHING_SPLIT` stage in `annotation-evaluation.json`, the cumulative detection metrics, and the
scene-image hashes; do not infer accuracy on real photos from this matrix.

**Neutral-table threshold detection (issue #8).** The saturation rule treats low-saturation pixels as puzzle,
so a grey table passed as one piece-coloured region and could yield zero pieces. When that rule selects more than
half of the border sample, the threshold detector MUST instead select pixels whose Lab distance from the median
border colour exceeds 12 (8-bit Lab units), after a 5-pixel median blur that suppresses thin wood grain. Other
tables MUST keep the saturation rule unchanged.

Tuning used seeds 101-105, 64 pieces, 4 MP, 50% completion. Values are correct matches out of 32.

| Alternative | Result | Decision |
|---|---|---|
| Otsu threshold with a floor | artwork seeds 104/105: 1 and 8 | Rejected: strong colours raise the cut |
| Fixed contrast 9 / 12 / 15 / 22 / 30, no blur | 104: 0/10/9/4/4; 105: 24/18/17/17/8 | 9 merged one table into the pieces |
| Border-percentile adaptive threshold (0.95-0.995) | at most 9 and 17 | Rejected: worse than fixed |
| Blur 3, contrast 12 | 12 and 20 | Not chosen: similar to blur 5, removes less grain |
| Blur 5, contrast 9 / 12 / 15 | 104: 0/13/9; 105: 23/18/16 | Contrast 12 chosen |

Held-out seeds 201-208 (same size settings), unchanged `main` versus the change. Values are matched/detected.

| Seed, artwork, cut, arrangement | Threshold before | Threshold after | GrabCut before and after |
|---|---:|---:|---:|
| 201 white, rounded, spaced | 32/32 | 32/32 | 32/35 |
| 202 white, classic, touching | 32/32 | 32/32 | 30/40 |
| 203 white, rounded, touching | 32/33 | 32/33 | 29/39 |
| 204 white, classic, spaced | 0/1 | 24/24 | 32/32 |
| 205 art, rounded, spaced | 0/0 | 24/26 | 25/36 |
| 206 art, classic, touching | 29/31 | 29/31 | 23/38 |
| 207 art, classic, spaced | 5/29 | 5/29 | 26/38 |
| 208 art, rounded, touching | 30/33 | 30/33 | 29/44 |
| **Total of 256** | **160/191** | **208/240** | **226/302** |

Limitations: artwork colours close to the table are still missed, seed 207 remains poor, and GrabCut (the default)
did not change. ![Seed 205 before and after](https://github.com/donaldsa18/JigsawSolver/blob/8d67ca2ccbdd1706bfefb78e5c1753290ef421b7/docs/experiments/issue8-neutral-table.jpg)
The renderer is synthetic; no real-photo accuracy is claimed. Reproduce with
`evaluate annotation <folder> [-white] -pieces 64 -seed <seed> -completion 50 -cut <classic|rounded>
-megapixels 4 -arrangement <spaced|touching> -annotation-algorithm <threshold|grabcut>`; artwork cases omit
`-white` and download the seeded public-domain painting.

**GrabCut touching-piece splitting (issue #8).** Region-seeded GrabCut returns connected photo-space
outlines. When its actual method is `grabcut` and the independent threshold detector provides a piece-size
estimate, annotation MUST pass each outline through the existing splitter before exporting cutouts. Use the
`DISTANCE_PARTITION` algorithm for this integration; unavailable size keeps the original outline unchanged.
Other detector methods and board-piece handling are unchanged.
The selected method's internal splitting policy MUST be passed separately from its stable report identifier.

The splitter integration was compared with baseline `4203d42` on 8 white 64-piece scenes at 50% completion
and 1 MP. Seeds 61 and 62 were tuning cases; seeds 63 and 64 were held out for the initial candidate
evaluation. Each seed used classic/spaced and rounded/touching settings. Baseline and candidate scene PNG
SHA-256 hashes matched for all eight pairs. Candidate metrics use `DISTANCE_PARTITION`. Values are
matched/detected; IoU and boundary F1 are conditional on matched pieces.

| Seed, cut, arrangement | Baseline matches/detected | Candidate matches/detected | Baseline IoU / boundary F1 | Candidate IoU / boundary F1 |
|---|---:|---:|---:|---:|
| 61, classic, spaced | 32/32 | 32/32 | 0.9269 / 0.9998 | 0.9269 / 0.9998 |
| 61, rounded, touching | 30/31 | 32/32 | 0.9365 / 0.9998 | 0.9365 / 0.9983 |
| 62, classic, spaced | 32/32 | 32/32 | 0.9217 / 0.9993 | 0.9217 / 0.9993 |
| 62, rounded, touching | 30/31 | 32/32 | 0.9341 / 0.9999 | 0.9314 / 0.9943 |
| 63, classic, spaced (held out) | 32/32 | 32/32 | 0.9323 / 0.9998 | 0.9323 / 0.9998 |
| 63, rounded, touching (held out) | 32/32 | 32/32 | 0.9279 / 0.9990 | 0.9279 / 0.9990 |
| 64, classic, spaced (held out) | 32/32 | 32/32 | 0.9219 / 0.9998 | 0.9219 / 0.9998 |
| 64, rounded, touching (held out) | 30/31 | 32/32 | 0.9288 / 0.9999 | 0.9292 / 0.9984 |

Across the four held-out rows, matches improved from 126/128 with 127 detections to 128/128 with 128 detections;
recall increased from 0.9844 to 1.0000 and precision from 0.9921 to 1.0000. Across all eight rows, matches
improved from 250/256 with 253 detections to 256/256 with 256 detections. The three rounded/touching scenes
with baseline merges gained one correctly matched piece each; all other rows were unchanged. A later splitter
comparison produced the same detection counts with `COLOR_WATERSHED` and `DISTANCE_PARTITION`. The latter had
higher conditional IoU on corrected touching cases but lower boundary F1 on two; its boundary F1 remains at
least 0.9943. Because this geometry comparison informed the algorithm choice, the conditional shape scores
are descriptive rather than an independent held-out validation. The detection-count gains are unchanged
between splitter options. These measurements are synthetic-only, and single-run elapsed times are not
performance evidence. Real-photo behavior, cases without a size estimate, and other puzzle scales remain
unverified.

Reproduce with separate baseline and candidate CLI builds and output folders:
`java -jar solver-cli\target\solver-cli.jar evaluate annotation <folder> -white -pieces 64
-seed <61|62|63|64> -completion 50 -cut <classic|rounded> -megapixels 1
-arrangement <spaced|touching> -annotation-algorithm grabcut`. Compare detection metrics and scene PNG hashes
in `annotation-evaluation.json`; the saved `END_TO_END_MASKS` measurement includes the actual split contours.

**Bad-seed search: distance-split oversegmentation (issue #8).** The distance-partition splitter MUST use
0.6 times the estimated piece bounding-box area as its expected foreground area, rather than 0.5. Keep the
existing 0.5 assumption for color watershed. On white seed 301, a pair with approximately 863 foreground
pixels and estimated box size 28 x 24 was estimated as three pieces by the old area rule, although its
projected width suggested two. The revised heuristic avoids the extra split; it is not a universal model
of piece area. This applies wherever distance partition is selected, including the GrabCut integration.

Comparison with baseline `2079132` used GrabCut, known regions, 50% completion, identical scene-image
SHA-256 hashes for each of 68 baseline/candidate pairs, and the end-to-end photo-polygon scores. Counts
are matched/detected out of expected pieces, summed over cases. Seed 301 was used to choose the change;
301-303 are exploratory. Seeds 321-323, 331-333, 341-346 and 351-354 were chosen for validation after fixing
the candidate. The suite's own tuning/holdout labels do not imply that these validation sets were used
for tuning this change.

| Cases | Settings | Baseline matched/detected/expected | Candidate matched/detected/expected |
|---|---|---:|---:|
| 301-303, 18 scenes | white, 64 pieces, 0.5 MP, 3 cuts x 2 arrangements | 575/576/576 | 575/575/576 |
| 321-323, 18 scenes | white, 16 pieces, 0.5 MP, 3 cuts x 2 arrangements | 142/169/144 | 142/169/144 |
| 331-333, 18 scenes | white, 64 pieces, 1 MP, 3 cuts x 2 arrangements | 575/614/576 | 575/612/576 |
| 341-346, 6 scenes | colored image, 16 or 64 requested pieces, 0.3-1 MP, varied cuts/layouts | 85/131/117 | 85/130/117 |
| 351-354, 4 scenes | white/colored, 64 requested pieces, 0.5-1 MP, clustered | 85/131/126 | 86/115/126 |
| 61-64, 4 earlier cases | white, 64 pieces, 1 MP, rounded/touching | 128/131/128 | 128/131/128 |

Seed 301 jittered/touching improved from 32/33 to 32/32; conditional mean IoU rose from 0.8631 to 0.8716
and boundary F1 from 0.9923 to 0.9995. On validation seed 333, rounded/spaced and rounded/touching each
improved from 32/37 to 32/36; conditional IoU declined from 0.9304 to 0.9276 and 0.9315 to 0.9286
respectively, while boundary F1 declined from 0.9817 to 0.9815 and 0.9812 to 0.9809. Colored validation
seed 345 improved from 8/14 to 8/13, with conditional IoU 0.8879 to 0.9162 and boundary F1 0.9528 to
0.9816. Clustered seed 352 improved from 32/40 to 32/32 (IoU 0.8613 to 0.9353); colored clustered seed 354
improved from 30/52 to 31/44 (IoU 0.8147 to 0.8790). Other detection counts in the matrix were unchanged.
IoU and boundary scores exclude misses and extras; these tradeoffs do not establish improved real-photo
performance.

The colored input was `experiments/issue31-brand-boxes.jpg` from baseline `2079132` (SHA-256
`9949c173c7da31c8c2db4df2b90990750fc4e60a79d4f20e7ae5a2449c827d81`); this file was later removed from
main. Its aspect ratio generated 9 x 7 puzzles for the 64-piece requests and 4 x 4 for the 16-piece
requests. Seeds 341-346 respectively used classic/spaced 0.5 MP, jittered/touching 0.5 MP, rounded/touching
1 MP, classic/spaced 0.5 MP, jittered/touching 0.5 MP, and rounded/touching 0.3 MP. Strong failures remain:
seed 323 rounded/spaced detects 13 objects for 8
pieces, including small wood-grain contours, while colored seed 341 matches only 19 of 31 and clustered
seed 351 matches 1 of 32. Clustered seeds 351-354 respectively use white classic 0.5 MP, white rounded 1 MP,
colored jittered 0.5 MP and colored rounded 1 MP. Clustered scores compare full silhouettes even where
pieces overlap, so they also reflect occlusion. No filter or general fix for those cases is claimed. These
synthetic scenes have limited artwork, table, lighting and camera variety; matching uses IoU >= 0.5.

Reproduce the white matrices with separate builds:
`java -jar solver-cli\target\solver-cli.jar evaluate annotation-suite <folder> -white
-pieces <16|64> -seed <301|321|331> -completion 50 -megapixels <0.5|1>
-annotation-algorithm grabcut`. Use 64/0.5, 16/0.5 and 64/1 respectively; the suite spans each seed and
the following two. For colored, clustered or earlier individual cases, use `evaluate annotation` with the
settings above and `-image <historical-image-path>` or `-white`. The image can be obtained from baseline
`2079132` with `git archive --format=tar --output=<archive.tar> 2079132 experiments/issue31-brand-boxes.jpg`
and extracting the archive. Compare
`annotation-evaluation.json` and scene hashes; baseline and candidate must use separate output folders.

**Bad-seed search validation:** On the post-#56, pre-#57 generator, a white 16-piece, 50%-complete,
rounded/spaced 0.5 MP GrabCut search ranked seeds 323 and 324 worst: each matched 8 of 8 pieces but
detected 13 (object F1 0.7619). Seeds 321 and 322 detected 9 and 8 respectively. This rediscovers the
previously reported seed 323 without conflating the five extras with matched-only IoU.
A separate 16-piece request using a procedural 512 x 384 colored gradient, classic/clustered layout,
0.5 MP and threshold detector found 0 of 7 matches for seeds 341–343, with 1, 2 and 0 detections.
For white 64-piece jittered/touching scenes at 0.5 MP with threshold, seed 301 matched 32/32 with
32 detections, while seed 302 matched 29/32 with 29 detections. Replaying seed 323 from its recorded
arguments reproduced the scene bytes and 8/13 matched/detected counts.
The gradient is an artificial stress input, and clustered ground truth includes occluded silhouettes;
these results do not estimate real-photo accuracy. The searches retained per-case artifacts and produced
JSON stdout matching their saved summaries.

After merging #57's expanded table catalog, the same white 16-piece search produced 8 matched and 18
detected for seed 323, and 8 matched and 14 detected for seed 324; seeds 321 and 322 remained at 8/9
and 8/8. The 64-piece threshold counts above were unchanged. In the clustered gradient search,
seeds 341–343 respectively matched 0, 0 and 1 of 7 with 2, 1 and 4 detections. Changing the table
catalog changes seeded fixtures, so compare scores only with the generator version stated.

**Larger photographed-scene investigation (issue #8; baseline `308ac5f`).** Run the production
`evaluate scene` path, not just annotation scoring, at 300, 600 and 1000 requested pieces. This
investigation fixed 80% completion, 12 MP, classic cuts, spaced layout, default loose pieces inside
the board, GrabCut outside detection, `table` board detection, `best-buddy`, and one measured
repetition. The near-square white grids contain 306, 600 and 1023 actual pieces; the historical
colored stress image produces 304, 594 and 1015. Compare actual loose inventory, not requested
piece count. All cases use known generated regions; no ground truth is substituted into solving.

The packaged CLI SHA-256 was
`0c8ab779c6d9093f07ca5a524ed659dde5b4b202a7f43012d12b8af7aea60e9b`.
The colored input is the same historical `2079132` image and SHA-256 documented above, not a
representative painting or real photograph. Seeds 42-44 were paired across white sizes; colored
cases use only seed 42 and therefore establish a reproducible stress failure, not a population trend.

| Input | Seed | Requested / actual pieces | Matched / detected / expected loose | Misses / extras | Object F1 | Matched IoU | Matched boundary F1 | Correct grid |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| White | 42 | 300 / 306 | 59 / 62 / 61 | 2 / 3 | 0.9593 | 0.8642 | 0.9395 | yes |
| White | 42 | 600 / 600 | 117 / 117 / 120 | 3 / 0 | 0.9873 | 0.8590 | 0.9362 | yes |
| White | 42 | 1000 / 1023 | 205 / 245 / 205 | 0 / 40 | 0.9111 | 0.8568 | 0.8500 | yes |
| White | 43 | 300 / 306 | 59 / 76 / 61 | 2 / 17 | 0.8613 | 0.8722 | 0.9021 | yes |
| White | 43 | 600 / 600 | 114 / 123 / 120 | 6 / 9 | 0.9383 | 0.8843 | 0.9207 | yes |
| White | 43 | 1000 / 1023 | 204 / 208 / 205 | 1 / 4 | 0.9879 | 0.8609 | 0.9103 | yes |
| White | 44 | 300 / 306 | 61 / 61 / 61 | 0 / 0 | 1.0000 | 0.8353 | 0.8909 | no |
| White | 44 | 600 / 600 | 120 / 120 / 120 | 0 / 0 | 1.0000 | 0.8264 | 0.8798 | no |
| White | 44 | 1000 / 1023 | 205 / 205 / 205 | 0 / 0 | 1.0000 | 0.8236 | 0.8728 | no |
| Colored | 42 | 300 / 304 | 47 / 69 / 61 | 14 / 22 | 0.7231 | 0.7884 | 0.8145 | yes |
| Colored | 42 | 600 / 594 | 82 / 143 / 119 | 37 / 61 | 0.6260 | 0.6756 | 0.6771 | yes |
| Colored | 42 | 1000 / 1015 | 52 / 322 / 203 | 151 / 270 | 0.1981 | 0.6074 | 0.5746 | yes |

Object F1 is `2 * matched / (expected + detected)`; IoU and boundary F1 are conditional on
matched pairs, not substitutes for misses/extras. Pooled white object F1 is 0.9372, 0.9750 and
0.9647 respectively. Thus more pieces do not monotonically worsen detection on this white set,
although the 1000-piece seed-42 case reveals 40 additional false detections. The colored case
does worsen markedly with size. At fixed photo resolution, size also changes projected piece
scale, layout and random-number consumption; these are paired seeds, not identical physical
scenes with additional pieces inserted.

All 12 CLI invocations returned exit status 1 and reported a failed `best-buddy` stage. These
are genuine evaluation failures, not completed assemblies or successful solves. White seed 42
at 300 pieces, white seed 43 at 300 and 600 pieces, all seed-44 cases and all colored cases fail
readiness checks for uncertain occupancy and/or inconsistent inventory. White seed 42 at 600
and 1000 pieces and white seed 43 at 1000 pieces instead report board foreground outside
placed-piece cells. Annotation itself succeeds and produces measurable segmentation in every case.
Reported evaluation duration excludes generation;
white annotation durations range from 8.45 to 35.44 seconds.

Stage isolation separates failures that a detection score alone hides:

- White seed 44 has perfect loose inventory at every size but infers 11 x 18, 16 x 25 and
  30 x 33 rather than 17 x 18, 24 x 25 and 31 x 33. At 1000 pieces, `GRID_INFERENCE` still
  returns 30 x 33 with exact board foreground. This is a grid-estimation failure independent
  of production segmentation. Oracle occupancy with the true grid is perfect.
- Colored seed 42 at 1000 pieces infers the correct 35 x 29 grid, but production readiness
  reports 138 uncertain cells and expects 448 loose pieces rather than the true 203.
  Oracle grid inference and true-mask/true-grid occupancy both pass, locating additional
  error in production mask/occupancy inputs rather than the oracle occupancy calculation.
- White seed 42 at 1000 pieces matches all 205 loose pieces. All 40 extras have bounding-box
  centers inside the board, rather than in the outside loose region. The table detector's
  documented inability to distinguish disconnected placed islands from loose pieces is
  consistent with this result; no individual island classification is claimed from this test.

**Rejected default change:** Reannotating the identical retained 1000-piece white images with
the existing `threshold` board detector preserves the outside GrabCut selection. It gives:

| Seed | Default table matched / detected / expected | Threshold matched / detected / expected | Default / threshold object F1 |
|---:|---:|---:|---:|
| 42 | 205 / 245 / 205 | 205 / 219 / 205 | 0.9111 / 0.9670 |
| 43 | 204 / 208 / 205 | 204 / 233 / 205 | 0.9879 / 0.9315 |
| 44 | 205 / 205 / 205 | 197 / 217 / 205 | 1.0000 / 0.9336 |

The apparent seed-42 improvement fails validation on seeds 43 and 44; do not switch the default
or claim a general accuracy improvement. The alternate runs only measure reannotation and
`END_TO_END_MASKS`; they do not demonstrate a successful production assembly. No production
algorithm or threshold was changed during this initial measurement phase.

Reproduce each baseline in a new, short output path:

```text
java -Xmx4g -jar solver-cli\target\solver-cli.jar evaluate scene <new-folder>
  -white -pieces <300|600|1000> -seed <42|43|44> -completion 80 -megapixels 12
  -cut classic -algorithm best-buddy -json
```

For colored cases replace `-white` with `-image <historical-image-path>` and use seed 42.
Retain stdout JSON, stderr and generated/annotation artifacts even on nonzero exit. Native
image writing failed with the deeply nested session output path on this Windows environment;
shortening the output path allowed the same baseline to complete annotation. That filesystem
failure is excluded from the 12 scene measurements.

**Colored-scene follow-up holdouts (issue #8).** Before changing the detector, retain two additional
1000-piece colored scenes with seeds 43 and 44, using the same historical image, baseline generator
and settings above. Both have 1015 actual pieces and 203 loose pieces:

| Seed | Matched / detected / expected | Misses / extras | Object F1 | Correct production grid |
|---:|---:|---:|---:|---|
| 43 | 198 / 207 / 203 | 5 / 9 | 0.9659 | yes |
| 44 | 133 / 174 / 203 | 70 / 41 | 0.7056 | no |

Both production solves fail. Seed 43 is strong regression protection: a change that helps exploratory
seed 42 must not discard its already correctly detected pieces. Seed 44 adds a second substantial
failure without using the seed-42 scene to choose every threshold. Evaluate outside segmentation
and inside-board loose detection separately, then validate any combined change on the original
scene bytes. Replaying the ordinary production scene evaluator on seed 43's saved generated input,
without regeneration, reproduces its 198 / 207 / 203 detection counts and failed solver stage.

**Initial board-seam candidate (issue #8; `b29d1e6`, rejected as a standalone change).** Close narrow foreground
seams before opening the board mask, using a kernel derived from the measured piece area.
The candidate removes all 40 false board detections on white 1000-piece seed 42, preserving
205 matches and leaving 205 detections. However, white 300-piece seed 43 drops from 59 / 76 / 61
to 58 / 75 / 61, and colored 1000-piece seed 42 changes from 52 / 322 / 203 to 52 / 323 / 203.
The other 11 cases retain their matching/detection counts. Seven focused detector tests and
the targeted quality gates pass, but those tests do not negate the measured regressions.
Do not integrate this initial candidate solely on the aggregate removal of false detections.

Spatial accounting also limits its relevance to the colored failure: colored 1000-piece seed 42
has 195 expected outside pieces and 8 inside pieces, while its baseline has 317 outside detections
and 5 inside detections. Its 52 matches comprise 47 outside and 5 inside. Improving board
classification alone cannot address the large outside segmentation/splitting failure.

**Outside splitter-scale calibration (issue #8; `6d12ca9`).** An undersized threshold-derived
piece estimate caused distance partition to split ordinary colored pieces into multiple detections.
For outside splitting only, project detected outlines into workspace coordinates and, when at
least ten outlines are available, raise each estimated dimension to the median outline bounding-box
dimension if larger. Retain the existing estimate for smaller samples or an absent estimate.
Do not change board/grid scale, detector choice, or production inputs to use generated truth.
The estimate is robust to an occasional merged-outline outlier, not to a majority of merged
or spurious outlines; it remains an image-derived heuristic rather than a physical piece-size model.

Simply switching outside algorithms on colored 1000-piece seed 42 was not a fix: `auto` used
warm-table detection and produced 32 / 103 / 203 matched/detected/expected (object F1 0.2092,
matched IoU 0.7493, boundary F1 0.7781); `threshold` produced 21 / 246 / 203 (object F1 0.0935,
matched IoU 0.6535, boundary F1 0.6900). Both lose matches relative to baseline GrabCut's
52 / 322 / 203. Retain GrabCut and correct the splitter's input scale instead of hiding its
over-splitting by selecting an algorithm that detects fewer genuine pieces.

An exact-image replay of the ordinary production scene evaluator compares baseline `308ac5f`
with the outside fix across all 14 retained scenes. No case loses matched pieces or object F1:

| Case | Baseline matched / detected / expected | Candidate matched / detected / expected | Baseline / candidate object F1 | Baseline / candidate matched IoU | Baseline / candidate matched boundary F1 |
|---|---:|---:|---:|---:|---:|
| Colored 1000, seed 42 | 52 / 322 / 203 | 118 / 174 / 203 | 0.1981 / 0.6260 | 0.6074 / 0.7994 | 0.5746 / 0.7619 |
| Colored 1000, seed 43 | 198 / 207 / 203 | unchanged | 0.9659 / 0.9659 | 0.8381 / 0.8381 | 0.8616 / 0.8616 |
| Colored 1000, seed 44 | 133 / 174 / 203 | unchanged | 0.7056 / 0.7056 | 0.7722 / 0.7722 | 0.7963 / 0.7963 |
| Colored 600, seed 42 | 82 / 143 / 119 | 82 / 109 / 119 | 0.6260 / 0.7193 | 0.6756 / 0.7704 | 0.6771 / 0.7885 |
| Colored 300, seed 42 | 47 / 69 / 61 | 47 / 68 / 61 | 0.7231 / 0.7287 | 0.7884 / 0.7884 | 0.8145 / 0.8145 |
| White, all nine cases above | See baseline table | unchanged | unchanged | unchanged | unchanged |

Colored 1000-piece seed 42 still misses 85 pieces and has 56 extras. Its inside matches/detections
remain 5 / 5 out of 8; outside matches rise from 47 to 113 and detections fall from 317 to 169
out of 195 expected. IoU and boundary F1 remain conditional on matched pairs. All 14 production
solver stages still fail; do not report successful assembly or real-photo improvement.
The evaluated CLI snapshot SHA-256 is
`96ddf2fd0f1793bd4880c904f0b065905e17a8e1400010bbfeef7ee9a17164c4`.
Two additional touching-scene checks in the isolated outside investigation retain their object
counts, but they do not establish correctness for every touching/clustered arrangement.
These use the historical colored image, 600 requested / 594 actual pieces, 80% completion,
classic cuts, touching layout and 4 MP. Seeds 42 and 43 respectively retain 79 / 106 / 119
and 113 / 119 / 119 matched/detected/expected; no solver runs in these two checks.
Seed 43 has 107 raw outside contours and its splitter estimate changes from 44 x 36 to
46 x 38. A raw contour covers almost all of two true silhouettes; both pieces remain split
and matched. This exercises active calibration with a genuine merged contour, rather than
only the fewer-than-ten-outlines guard. Seed 42 has 96 raw contours but its estimate is unchanged.

Validation passed 12 `DatasetAnnotationToolTest` cases and 13 scene/command evaluator cases,
plus packaging, Spotless, PMD/CPD and SpotBugs. The first integrated verification failed native
extraction under the shared Windows temporary directory. A task-local temporary directory
resolved it; setting `JAVA_TOOL_OPTIONS` additionally produced a startup banner that invalidated
the packaged CLI's strict stdout smoke check. The final successful verification uses local
`TEMP`/`TMP` and Maven's `-Djava.io.tmpdir` property without that banner. No production workaround
or disabled check was added. Full-suite verification is not claimed.

**Corrected board-seam ownership (issue #8; through `ecd59bb`).** Preserve original contours
and use a separately closed mask only to classify connectivity. Require a dominant closed
component larger than 1.6 measured piece areas, substantial neighboring foreground along the
candidate's perimeter (at least half a typical piece side), and contact with a real board edge.
Contact with an image-clipped edge is not sufficient. This prevents narrow seams from making
placed pieces appear loose while retaining corner-near pieces and two loose pieces separated
by a thin gap. Do not create candidate shapes from the closed mask.

The initial closure-only candidate lost a genuine match and introduced an extra, as recorded
above. A perimeter-based follow-up fixed those two cases, but review found that it could reject
two independent nearby loose pieces if their combined component exceeded the area threshold.
The added board-edge ownership check and focused loose-pair counterexample address that bug
before integration. On the isolated 14-case board comparison, white 1000-piece seed 42 changes
from 205 / 245 / 205 to 205 / 205 / 205 matched/detected/expected; all other cases retain their
counts and no matching/object-F1 score decreases. Ten targeted board detector tests pass.

**Combined production validation (issue #8; `ecd59bb`).** The final combined fixes were replayed
through the ordinary photographed-scene annotation and production solve evaluator on all 14
retained generated inputs. Each pair uses the same scene-image path and loose inventory, and
both reports declare that generated truth is not used for solving. No case loses matched pieces
or object F1; the four improved cases are:

| Case | Baseline matched / detected / expected | Combined matched / detected / expected | Baseline / combined object F1 |
|---|---:|---:|---:|
| Colored 1000, seed 42 | 52 / 322 / 203 | 118 / 174 / 203 | 0.1981 / 0.6260 |
| Colored 600, seed 42 | 82 / 143 / 119 | 82 / 109 / 119 | 0.6260 / 0.7193 |
| Colored 300, seed 42 | 47 / 69 / 61 | 47 / 68 / 61 | 0.7231 / 0.7287 |
| White 1000, seed 42 | 205 / 245 / 205 | 205 / 205 / 205 | 0.9111 / 1.0000 |

All other ten cases retain their matching/detection counts. Across this specific matrix,
matched/detected/expected improves from 1656 / 2132 / 1947 to 1722 / 1909 / 1947; pooled object
F1 rises from 0.8120 to 0.8932, misses decline from 291 to 225 and extras from 476 to 187.
This pooled score does not replace individual holdout evidence or establish real-photo accuracy.
The final CLI snapshot SHA-256 is
`d35bd941784f39154077b334c704c7630b0d38cc3fb4654dbe285bc9f8905289`.
The exploratory colored seed-42 scene SHA-256 remains
`9617c6503a3d00be6af01cb685fdae99dc0b204a2f6091883862821a3011b93d`.

All 14 solver stages still fail. White 1000-piece seed 42 now passes evaluation-only inventory
and grid agreement, but `best-buddy` still reports board foreground outside placed-piece cells.
Do not relax readiness checks, substitute truth masks, or claim completed assembly from this
annotation improvement. The final combined `verify` passes 35 focused tests (12 annotation-tool,
10 board-detector, 5 scene-evaluator and 8 command-parser tests), stable-JAR smoke verification,
Spotless, PMD/CPD and SpotBugs. No full-suite, real-photo or speed improvement is claimed.

Checked-in evidence: [paired comparison CSV](https://github.com/donaldsa18/JigsawSolver/blob/55a0c4b634646d9138253986e3e9de8128c1bbc5/experiments/issue8-annotation-accuracy/comparison.csv),
[colored detections before/after](https://github.com/donaldsa18/JigsawSolver/blob/55a0c4b634646d9138253986e3e9de8128c1bbc5/experiments/issue8-annotation-accuracy/colored-detections.jpg), and
[board detections before/after](https://github.com/donaldsa18/JigsawSolver/blob/55a0c4b634646d9138253986e3e9de8128c1bbc5/experiments/issue8-annotation-accuracy/board-detections.jpg).

PR #73 was created before merging latest main into its branch. The clean upstream merge
`2d5440e` was revalidated with 50 focused tests, packaging and quality checks. Four critical
1000-piece production replays (colored seeds 42-44 and white seed 42) retain the measured
matching/detection counts and improvements. Their solver stages still fail. The original
baseline images are retained rather than regenerated with the newer upstream table catalogue.

## 6. Shared architecture and platforms

**Decision (periodic namespace review, issue #21; baseline `8a37bdf`):** move
`BoardReferenceLoosePieceAdapter` and its tests from `detection` to `annotation`.
It coordinates selected regions, reference registration and photo-space mapping, rather than implementing
the image-only detector. Keep `BoardReferenceLoosePieceDetector` in `detection`. No solver relocation is
needed: shared contour/search models are already separate, and `ZolverColorCenter` intentionally remains
Zolver-specific because the common color checker uses it only for Zolver's pose pivot.
The new scene-reference renderer and splitter evaluation belong in `synthetic`. This is a namespace-only
change, not a new feature; validate existing behavior and use a clean build to discard old-package classes.

- `solver-lib` MUST expose processing through a stable library API rather than requiring callers to invoke CLI commands. Keep image paths, options, results, and progress reporting at this public boundary; keep OpenCV `Mat` values and implementation classes internal.
- Keep public entry points in `com.jigsaw.solver.image` and implementation packages under `com.jigsaw.solver.image.internal`. Give each solver its own package, separate from the contour models and search they share; shared solve models MUST NOT belong to a particular algorithm, and solver packages MUST NOT depend on the pipeline that dispatches to them. Separate annotation, detection, board/reference processing, geometry, run storage and synthetic generation by responsibility. Keep desktop selection, native runtime loading and rendering in their respective CLI adapter packages. Java public visibility needed between internal packages does not make those types a supported client API.
- Keep Zolver, PuzzleSolver, best-buddy, loop-constraints and genetic assembly implementations in their respective `solve.zolver`, `solve.puzzlesolver`, `solve.bestbuddy`, `solve.loop` and `solve.genetic` packages. Shared contour extraction and edge/assembly models belong in `solve.contour`; shared grid search belongs in `solve.search`. The shared contour-to-report adapter and dispatcher belong in `solve.pipeline`, since they coordinate multiple algorithms rather than implement one. The CLI MUST use public library APIs rather than importing library internals. Experiments used only by tests belong in test sources.
- The internal `PreparedPuzzle` boundary MUST contain computational board, occupancy, cutout and scale inputs without artifact filenames or hidden native ownership transfers. The file-backed prepared-assets adapter owns and releases borrowed native inputs after preparation, assembly and validation, including failed preparation. Shared contour models/extraction and grid search MUST NOT live in a solver-specific namespace.
- Image-only loose-piece detectors, including the board-shadow and board-reference detectors, belong in `detection`. Their annotation-coordinate adapters and orchestration belong in `annotation`; board segmentation, grid analysis and placed-piece tracing belong in `board`. Tests follow the subject's package. Namespace-only relocations MUST preserve algorithm behavior and the public library API.
- Board tracing computation MUST remain callable independently of preview writing and JSON publication through a borrowed-image `BoardAnalysis` boundary. New photo annotations MUST persist a lossless grayscale `board-foreground-mask.png` after loose-piece exclusions; readiness and assembly MUST read it rather than decorated preview alpha. Existing supported annotations without it retain the legacy preview-alpha path; a present but invalid mask MUST fail explicitly. Existing artifact fingerprints MUST cover the mask.
- `solver-cli` MUST remain an adapter: parse arguments, collect CLI-side file selections, call the image library, render results/errors to the console, and supply desktop animation and OpenCV runtime integrations.
- The image library receives region selections from its caller rather than opening selection windows. It exposes typed solve results without publication and accepts a renderer adapter for the file-backed solve workflow. Clients initialize OpenCV or provide a runtime adapter; the library does not bundle the desktop runtime or AWT renderer. Android bindings and device compatibility still require implementation and validation.
- Renderer requests expose the selected algorithm, immutable piece and slot geometry, image paths, and an optional board-to-workspace transform through public types, without requiring access to native `Mat` values. The desktop renderer MUST use this same contract rather than library-internal processing objects.
- Make the CLI suitable for batch processing and repeatable experiments.
- Build the Windows desktop UI and Android UI as clients of the same session and matching concepts; do not duplicate solver rules in the UI.
- Treat live camera capture/tracking as a separate adapter around the same board registration and placement engine.
- Third-party libraries may be used where their platform support and license fit; adopting code from another repository requires a separate license and provenance review.

## 7. Data and result contracts

The current CLI workflow publishes `annotations.json` and `matches.json` as the current reports. Annotation board traces are embedded in `boardTrace`; ranked match details are embedded in `boardSlotReport`. Each document points to its run-specific artifacts, its complete report snapshot, and compact `previousRuns` entries that reference earlier snapshots under `history`. History format version 1 replaces embedded prior reports with references; legacy embedded history is migrated on the next successful publication. A solve result identifies the annotation run it used. Previous-format annotation files are not supported.

New annotation run directory names include the UTC timestamp to the second followed by the Maven version, build-time Git commit, and running JAR or library-class fingerprint; a numeric suffix distinguishes same-build runs created in the same second. New solve run names use the associated annotation timestamp to the second, current build identifiers, and a unique suffix. When an older annotation name has no recognizable timestamp, solve reports that it uses its own timestamp instead. The fingerprint distinguishes different builds even when their Maven version and commit are unchanged. Existing run paths remain supported.

Generate artifacts in a temporary run directory and atomically publish the completed run and its JSON only after all processing succeeds. Failed runs must leave prior published JSON and artifacts unchanged. Keep completed runs; report an error if the filesystem cannot provide the required atomic moves.

Every detected object should have a stable session ID, source/rectified geometry, confidence, and review state. A placement hypothesis should include:

- piece ID, slot ID, target location, and rotation;
- shape, seam, overlap, and artwork component scores;
- combined heuristic score and top-versus-runner-up margin;
- registration and source-detection confidence;
- explanations or warnings, including missing evidence.

Unmeasured components MUST be reported as unavailable (`null` in JSON, `NaN` in Java), not zero. Scores are not probabilities unless calibrated against reviewed data. A result may be `suggested`, `ambiguous`, `confirmed`, `rejected`, or `unresolved`.

Current additive annotation metadata includes `coordinateMetadata`, candidate `canonicalToWorkspace` and `boardTrace.gridProvenance`; their absence in otherwise supported current-format annotations selects documented legacy behavior. Independent geometric diagnostics are optional in older solve reports and exposed as `boardSlotReport.validation` and public `SolveData.validation()`. Completion and geometric support are separate result properties.

`SyntheticPuzzle.evaluateSceneDetailed` exposes scene detection metrics, the evaluation-only detected-to-ground-truth ID mapping, missed and extra IDs, and boundary precision/recall/F1 for matched pairs. The mapping MUST NOT replace production solver inputs.

## 8. Acceptance and validation

Use a versioned set of real and synthetic puzzles with reviewed board borders, reference regions, piece outlines, occupied seams, missing slots, and known placements. Keep training/tuning images separate from held-out evaluation images.

For every implemented requirement, define input conditions, expected observable results, failure behavior, and the tests that prove them. Numeric accuracy and performance thresholds must be derived from the reviewed evaluation set and target hardware before becoming release gates; do not invent targets when that evidence is unavailable.

Known unresolved decisions, to be closed before their relevant release phase:

- Representative labeled dataset composition and numeric accuracy thresholds.
- Candidate counts and target-device performance limits; no application-level maximum image dimensions are planned.
- Persisted session schema migration policy for future format versions.
- Android camera/AR tracking stack and supported device capabilities.

Measure each stage separately:

- board/reference detection precision, recall, and corner error;
- piece detection precision/recall and mask/contour overlap;
- gap/slot precision/recall and boundary overlap;
- top-1 and top-k piece/slot accuracy, rotation error, and correct rejection of ambiguous cases;
- full-assignment accuracy with duplicate-piece and collision checks;
- update correctness after a new photo, including confirmed-state preservation;
- AR registration stability and target-placement error.

Release gates and numeric targets should be set from a representative labeled dataset, not guessed from one sample image. Include regressions for perspective, uneven light, glare, shadows, textured artwork, touching pieces, pieces on the board, missing border pieces, and low-texture/ambiguous art.

Performance benchmarks SHOULD isolate expensive stages, use repeatable inputs, and record the JDK, machine, and benchmark parameters. Where an optimization is intended to preserve behavior, tests or end-to-end comparisons MUST verify the relevant output equivalence; report performance measurements separately from accuracy evidence. Optimizations MUST leave `annotate` and `solve` output unchanged; for animations, comparing the last frame is sufficient. The end-to-end benchmark MAY set OpenCV thread counts only in its isolated benchmark process, and MUST restore an explicitly overridden count after the trial; production code MUST NOT change OpenCV's process-global thread setting without evidence that concurrent ownership is safe. Java worker-pool trials SHOULD use JVM-level `-XX:ActiveProcessorCount` limits separately from explicit benchmark-only OpenCV controls. Threading timings MUST be serialized on the same machine and JDK, and numerical output differences from native parallel image processing MUST be reported rather than normalized away. Artifact equivalence MUST preserve substantive JSON fields and image bytes, and compare animations by decoded final-frame dimensions and pixels; only ephemeral run paths and cache fingerprints may be normalized. Normalizing all JSON strings or treating encoded MP4 bytes as stable was rejected because it either hides report changes or is codec-dependent. Concurrent benchmark runs are not accepted as timing evidence because they compete for shared CPU and memory. On Windows, use short fixture/work paths for native OpenCV image writes; deeply nested synthetic-run paths can exceed native path limits and fail even when Java path handling succeeds.

Issue #6 contour trial was not adopted: caching immutable edge flags and sharing the seed's nearest-cost scan did not address distance-cache eviction. Serial nearest-scan measurements at 256 pieces were 7165.584 ms/op baseline versus 8993.704 ms/op candidate; cold frontier selection with 512 loose pieces was 35033.771 ms baseline versus 39146.244 ms candidate. These short synthetic measurements establish no speedup, so the production changes were removed from the proposed integration.

The earlier unvalidated trial copied the entire nearest-cost array after every edge; it was rejected in favor of one write per edge, avoiding O(n²) array copying. An unbounded all-edge-pair distance table was also rejected without timing because its O(n²) memory grows with puzzle size; stopping at the first equally good seed was rejected because it can change ties. The initial proposed 225-piece test expectation of no placements failed against baseline: it actually places two pieces; the committed golden records the observed placements and unresolved IDs. This intentionally partial, synthetic contour fixture is not evidence of full-puzzle speed or accuracy. The subject-package JMH benchmark compares only seed nearest-edge scans, not complete solves. The initial generated-source PMD/CPD failures are resolved by excluding only generated JMH roots; handwritten benchmarks remain checked. Final measurements, output checks and the separate SpotBugs benchmark-profile limitation are recorded below.

On the original 1023-piece, 511-loose white fixture, baseline `4fa7c9d` was stopped after about 24 minutes with 464 loose pieces remaining; its approximately 1400 seconds of main-thread CPU time is not a completion time. A smaller 81-piece, 50%-complete white-fixture runner compares detailed ordered assignments, scores, summaries and validation in separate baseline/candidate JVMs with a shared process-time budget; it excludes runtime paths and metadata from its checksum. A separate cold frontier-selection JMH fixture models 128 or 512 loose pieces with fixed anchors. The final comparisons below use published main `9e55e9c`, including the independently merged PR #11, rather than treating the old baseline as current.

The stopped baseline's CPU recording reported 52,698 leaf samples in contour nearest-point distance, versus 3,560 in `HashMap.computeIfAbsent`, 1,817 in `removeNode`, and 865 in `AssemblySearch.edgeCost`; stacks included candidate/frontier generation and buddy contacts. The 200,000-entry cache can be overwhelmed by potential edge pairs; the seed-only reuse does not apply to a fixed-anchor board. An unimplemented alternative is to accumulate partial nearest minima for both endpoints during each lazily requested edge scan, marking completed scans and skipping pairs already covered by a completed endpoint. It uses O(n) extra state and may avoid duplicate nearest-scan pair evaluations, but it does not eliminate the quadratic pair space or prevent candidate-cost eviction. Its floating-point, NaN, tie and query-order equivalence and actual performance require tests and serial measurement before adoption.

**Decision (issue #6): reuse identical board-cutout PNGs.** The annotation stage encoded the same full-board RGBA pixels up to three times: `board-reference-refined.png` and `board-region-background-removed.png` always matched after reference refinement, and `board-reference-original.png` matched both when refinement produced no mask. The stage now copies the already written file, saving one full-board PNG encode (two, plus a full-board copy, without a mask) with byte-identical files. `BoardReferenceEvidenceTest` checks the bytes against direct encoding; `BoardCutoutBenchmark` measures the stage. The gain is limited to this output step and is not an end-to-end claim.

Alternatives not adopted: building the transparent loose-piece image with `cvtColor` and `insertChannel` instead of split/merge (prior draft; not ported or measured, so no benefit is claimed); changing PNG compression (rejected without trial because output bytes would differ); reusing the in-memory board instead of re-reading `board-region.jpg` and `reference-image.jpg` (rejected without trial because refinement consumes the JPEG-decoded pixels, so output could change).

**Decision (issue #16): retain small board artwork fragments.** Nine isolated background-removal
hypotheses were tested against the reported Garden View fixture. The selected component cutoff improves
raw board recall from 22.60% to 30.08% and IoU from 22.58% to 30.06%, with precision improving from
99.67% to 99.72%. Re-running the ordinary annotation pipeline on the identical photograph and selected
regions improves saved board-mask recall from 20.96% to 30.08%. Three independent white/artwork controls
are unchanged; a larger Millet control improves slightly. The narrower color, corner-only, texture and
localized texture/color trials are not adopted because of table leakage or control regressions.
Spatial closing is not adopted because it adds background and changes gap geometry. Raw boundary F1
slightly decreases (25.65% to 25.38%), most missing artwork remains missing, and reference calibration
still rejects this fixture. This is a partial synthetic-fixture improvement, not a complete fix or
real-photo validation. [Individual comparisons, exact metrics and reproduction](https://github.com/donaldsa18/JigsawSolver/blob/4c74c11b5902fd6875ecd77cf84b90fbcac190a9/docs/experiments/issue16-background-removal.md)
record the evidence and remaining limitations.

**Follow-up decision (issue #16): guarded reference-based artwork restoration.** On the identical
reported photograph, ORB-first mutual-SIFT registration passes the unchanged spatial, geometric and
held-out checks. Simply retaining a validated homography after unsafe flow is rejected reduces
saved-mask recall from 30.08% to 26.89%; that destructive classification path is not adopted without
safe flow. Instead, homography-only refinement restores pixels whose corrected-reference Lab distance
is below 8 and whose local grayscale standard-deviation difference, divided by reference deviation
plus a 2-level noise floor, is below 0.7. Texture uses an 11-pixel Gaussian window with sigma 3.
Keep components down to 1/16 of the estimated piece-cell area, then restore all original foreground;
do not snap edges or fit another calibration to the newly restored pixels.

The actual annotation pipeline increases saved-mask recall to 39.89% and IoU from 30.06% to 39.84%,
with precision increasing from 99.72% to 99.75%. It retains every original foreground pixel, restores
77,993 true foreground pixels and adds 139 false foreground pixels. Four independently rerun controls
(white 64/seed 7, Millet 80/seed 19, Garden 60/seed 23, Millet 300/seed 42) are unchanged.
Unfiltered restoration reaches 42.06% recall but adds more background; spatial opening and larger
component cutoffs sacrifice recall without fixing boundaries. Boundary F1 decreases from 25.38%
to 21.00%, most missing artwork remains missing, and real-photo accuracy remains unvalidated.
This is a partial mask-area improvement, not full-piece recovery or a complete resolution of #16.
[Before/after comparison](https://github.com/donaldsa18/JigsawSolver/blob/b8420ce025e98993a39f7de21f0e897eb7d580ab/docs/experiments/issue16-reference-restoration-before-after.jpg) includes
the unchanged input and an evaluation-only ground-truth silhouette.

**Board-mask regression gates (issue #16).** The saved end-to-end board alpha is scored against
generated scene truth for three fixed seeds, using separate minimum precision, recall, IoU and
boundary-F1 values per scene. Seed 42 uses a white 4x4 puzzle at 0.5 MP; seeds 17 and 23 use
procedural artwork at 1 MP. All use 50% completion, spaced pieces, no loose pieces on the board,
and explicit reference style, manufacturer and cut style. On Windows/Java 21, the respective
precision/recall/IoU/boundary-F1 baselines are 0.984/0.980/0.964/0.884,
0.987/0.971/0.959/0.876 and 0.987/0.994/0.981/0.862. The test floors allow small numerical
variation; missing measurements fail. Review and raise floors when validated gains are established,
and investigate fixture changes rather than silently relaxing them. These limited generated scenes
do not guarantee monotonic improvement on every commit or accuracy on other scenes or real photos.
The original Garden scene file was unavailable for this follow-up, so it is not included in this CI
gate; its saved rectified inputs were used only for offline hypothesis screening.

## 9. Delivery phases

1. **Data/evaluation foundation:** define session/result contracts and build a reviewed image set.
2. **Automatic intake and correction:** auto-detect board/reference/pieces, rectify images, and provide editable proposals.
3. **Reliable board state:** improve placed-piece seam and missing-slot traces; evaluate them independently.
4. **Matching and global solve:** combine geometry and artwork evidence, enforce one-to-one assignment, and rank with calibrated uncertainty.
5. **Windows clients:** provide batch CLI and interactive desktop review/guidance using the shared core.
6. **Android and progress updates:** capture new images, register changes, and preserve confirmed state.
7. **AR:** add tracked live overlays after board registration and offline placement guidance are reliable.

## 10. Current prototype status

The current Java/OpenCV prototype is split into the `solver-lib` library and a `solver-cli` client with `annotate`, `solve`, `evaluate`, `generate`, and help. The library exposes path-based annotation and solve operations while keeping native image types internal; the CLI translates command-line inputs and progress/results to console output. Annotation uses saved or user-selected image regions, perspective correction, piece candidates and cutouts, and experimental board traces. Piece slicing defaults to region-seeded GrabCut; the earlier warm-table and threshold methods remain selectable. Board refinement uses detected piece scale when available. These are heuristics and require review. The shadow-removal thresholds were tuned on one photo and have not been validated on others.

The public library entry points are in `com.jigsaw.solver.image`. `JigsawImageService` supports region-based and silent annotation, annotation/solve cache reuse, native-resource-free readiness preflight, solve computation without publication, algorithm measurement, and optional solve rendering. `RegionSelector` owns interactive region collection, `SolveRenderer` owns external visual output, and `OpenCvRuntime` owns platform-native initialization. Implementations and native `Mat` values remain below the public boundary.

Annotation is cached by input, selections, annotation options, compiled code, runtime identity, relevant artifacts and generated outputs. Cached runs reuse published reports and preview outputs; `-force` bypasses reuse. Annotation and solve runs are published atomically from temporary directories. Reports contain the current snapshot, complete per-run history under `history`, and compact `previousRuns` entries. Builds record a Git commit and JAR/class fingerprint when Maven has a Git checkout.

Saved annotations expose photo-to-board, board-to-workspace and photo-to-workspace transforms, plus canonical cutout transforms. `inspectReadiness` validates grid provenance, occupancy, inventory, cutouts and capabilities without native image ownership. It returns machine-readable issue codes and corrective actions; blocking issues throw `PuzzleNotReadyException` unless the selected algorithm can proceed provisionally with an inventory mismatch.

The CLI includes desktop region selection and corner refinement, a desktop native OpenCV loader, MP4/GIF solve rendering, synthetic puzzle/scene generation, and synthetic solver or annotation evaluation. It uses Java service providers for `SolveRenderer` and `OpenCvRuntime` while preserving constructor injection for library clients.

Board outputs include approximate grid guides, foreground/gap outlines, and experimental traces. Grid guides indicate estimated cells only; they are not confirmed piece boundaries. Reference-based cleanup and seam tracing can be inaccurate, particularly with poor alignment, shadows, glare, or textured artwork.

Generated scenes include seeded clustered loose-piece layouts, simulated cardboard edges, a paper border around the reference and gently uneven illumination. They remain stylized fixtures, not validated substitutes for real photos; known-region annotation does not measure automatic region detection.

The scene-realism comparison used seed 42, a 15-by-20 rounded-cut puzzle at 50% completion, approximately
1 megapixel, and the same 3867-by-3020 public-domain image of Millet's *Haystacks: Autumn* (Met object 437097).
With `grabcut` annotation, the existing appearance baseline had precision/recall 0.473/0.287, the combined
spaced scene 0.442/0.253, and the combined clustered scene 0.405/0.200. Matched IoU was 0.741, 0.788 and
0.749 respectively; boundary F1 was 0.877, 0.912 and 0.854. Grid inference was unavailable for the baseline
and incorrect for both combined cases. These single-fixture results support keeping clustering opt-in:
the rendering changes create harder evaluation inputs, not a demonstrated detector or solver improvement.
Compare additional seeds, resolutions, artworks and independently labelled real photos before setting accuracy targets.

The experimental `best-buddy` contour assembler is the default. The `genetic`, `loop-constraints`, and `puzzlesolver` assemblers also support partial boards; the experimental `zolver` assembler starts with loose pieces and places the border first. These solvers produce uncalibrated heuristic suggestions. Generated puzzles offer selectable cut styles, and `evaluate` compares solvers against their ground truth and scores annotation on generated scenes.

The solver produces an MP4 suggestion animation by default, or a GIF with `-gif`; the animation displays match scores. Suggestions are unconfirmed and may be wrong.

Performance work includes benchmarks for piece detection, loose-piece detection, board refinement, and hole filling. Some optimized operations have equivalence tests; end-to-end benchmarks can compare output hashes against a prior run. Performance results depend on the machine and dataset and do not establish placement accuracy.

Automatic scene detection, calibrated confidence, reliable separation of seams from artwork, robust individual-slot inference for connected openings, interactive correction of all detections, progress tracking across new photos, and live AR remain incomplete.

An earlier isolated sample run found 8 connected candidate gaps and ranked 912 piece/slot pairs. Reference alignment succeeded, but top-versus-runner-up margins were only 0.004-0.018, and some gap regions were larger than one piece. This historical sample validates pipeline wiring, not placement accuracy or a release threshold.

## 11. GitHub references

These projects are examples to study, not dependencies or accuracy guarantees:

- [BanaanKiamanesh/JigSaw-OpenCV](https://github.com/BanaanKiamanesh/JigSaw-OpenCV) describes classical segmentation, watershed splitting, ORB matching, and affine placement. Its README reports results on small sample puzzles; this is useful prior art for the image-feature baseline, not evidence of general physical-board performance.
- [tiagompita/puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) describes a physical-puzzle workflow that combines piece shape and artwork, produces ranked suggestions, and uses user confirmation/correction. Its architecture and feature log are especially relevant to piece identity, hole fitting, and feedback-driven ranking.
- [ShouryMishra/jigsaw-puzzle-assistant](https://github.com/ShouryMishra/jigsaw-puzzle-assistant) describes a camera-based assistant with segmentation, tracking, feature matching, rotation search, and live guidance. These are useful architectural ideas for the later camera/AR phase; README claims should be independently tested before adoption.
- [MaiHamed/Image_Puzzle_Solver](https://github.com/MaiHamed/Image_Puzzle_Solver) focuses on pre-cut square-grid puzzles, not physical scene detection. Its multi-feature edge compatibility, reciprocal matching, and confidence-margin ideas are relevant to the global assembly stage.

## Contour solver performance experiment (2026-12-31)

The contour assembly search now snapshots each piece's defensive-copy `knownEdges` mask once,
then shares that private, never-mutated snapshot between search copies. This removes repeated
four-boolean-array clones without changing edge-distance calculations, cache policy, traversal,
floating-point operations, or tie breaking. Piece masks are immutable from the search's point of
view: construction and the public accessor both clone them.

**Scope and method.** JMH 1.37 `AssemblySearchBenchmark` compares the original `edgeCost`
implementation (retained in the benchmark) with the production implementation. A deterministic
4x4 or 30x30 synthetic grid uses six-point contours, 12 amplitudes, flat exterior sides and known
edges. Each operation scans the first 64 directed edges against every edge, including the original
bounded 200,000-entry LRU and original same-piece exclusions; it does not time the entire seed or
solve. Before timing, the benchmark checks ordered score checksums against the original. Each of
five paired runs uses independent JMH forks, three warmup iterations and one measured single-shot
iteration per implementation and size; order alternates by pair. `-prof gc` reports allocated bytes
per operation including JMH iteration setup. Intel i9-9940X (14 cores/28 logical), Windows,
Zulu OpenJDK 17.0.14, 512 MiB initial/1 GiB maximum heap. Maven builds used Corretto 21.0.5.
The timing mutex prevents other participating performance experiments from overlapping, but other
builds and OS activity may coexist.

| Pieces | Implementation | Five measured milliseconds | Median (range), ms | Median allocated bytes/op |
|---|---|---|---|---|
| 16 | baseline | 7.2463, 17.5972, 8.0707, 4.8488, 8.2165 | 8.0707 (4.8488–17.5972) | 894,528 |
| 16 | candidate | 6.1499, 4.7469, 5.3740, 6.5935, 7.5621 | 6.1499 (4.7469–7.5621) | 710,208 |
| 900 | baseline | 741.7476, 891.9601, 917.8129, 736.0663, 626.4192 | 741.7476 (626.4192–917.8129) | 73,073,144 |
| 900 | candidate | 528.9915, 716.6513, 520.1162, 948.5257, 916.3384 | 716.6513 (520.1162–948.5257) | 62,026,288 |

Allocation decreases by 20.6% and 15.1% respectively. Timing ranges overlap substantially,
and only three of five 900-piece pairs favored the candidate; no reliable time or end-to-end
speedup is claimed. The result supports retaining this bounded allocation reduction, not claiming
an improvement to real-photo assembly or full compatibility-table construction.

The small and large ordered-score checksums were `9028192301627916783` and
`-1572983626614821702` respectively in both implementations. The characterization test also
compares direct score bits, reversed calls, unknown edges and copied searches. Independently
running the actual original and candidate classes on a 2x2 fixture produced identical ordered moves,
placements, rotations, scores and summary; the exact output is now a regression test. An additional
9x9 fixture with initially rotated edges and nonzero scores produced the same complete 81 ordered
placements, rotations, scores and summary with the actual original (`0dc5577`) and candidate
classes. Its captured original result is checked element by element in the regression suite. This
fixture uses repeated contour shapes and does not establish real-photo solution quality. A shuffled
variant also matched exactly, but both searches stopped with 77/81 placements.

On the 900-piece fixture a separate, non-timed check compared all 12,960,000 ordered edge pairs
element by element, using raw double bits from the benchmark's original and candidate scorers;
every value matched, including pairs beyond the timed 64-edge scan and after LRU eviction. This
checks edge scores only, not a complete 900-piece placement result. Reassess or reject this change
if representative end-to-end trials show regressions or if future mutable piece masks invalidate
the snapshot assumption.

Run the non-timed elementwise check after compiling the benchmark profile:

```powershell
mvn -f solver-lib\pom.xml -Pbenchmarks exec:exec '-Dexec.executable=java' '-Dexec.args=-Xms512m -Xmx1g -classpath %classpath com.jigsaw.solver.image.internal.solve.contour.AssemblySearchBenchmark'
```

Reproduce the paired experiment from the repository root in PowerShell, after compiling with
`mvn -pl solver-lib -am -Pbenchmarks '-DskipTests' package`:

```powershell
$m = [System.Threading.Mutex]::new($false, 'JigsawSolverPerformanceExperiments')
$held = $false
try {
    try { $held = $m.WaitOne() } catch [System.Threading.AbandonedMutexException] { $held = $true }
    foreach ($i in 1..5) {
        $order = if ($i % 2 -eq 1) { 'baseline,candidate' } else { 'candidate,baseline' }
        $json = (Join-Path (Get-Location) "solver-lib\target\contour-pair-$i.json")
        $args = "-Xms512m -Xmx1g -classpath %classpath org.openjdk.jmh.Main AssemblySearchBenchmark -wi 3 -i 1 -f 1 -prof gc -p implementation=$order -rf json -rff $json"
        mvn -f solver-lib\pom.xml -Pbenchmarks exec:exec '-Dexec.executable=java' "-Dexec.args=$args"
        if ($LASTEXITCODE -ne 0) { throw "JMH failed in pair $i" }
    }
} finally {
    if ($held) { $m.ReleaseMutex() }
    $m.Dispose()
}
```

No other optimization candidate was attempted. An initial targeted-test command failed because
PowerShell split an unquoted Maven property, and an initial Spotless command supplied a glob where
a regex was expected; both commands were corrected before measurements.

Validation: `mvn '-Djava.awt.headless=true' clean verify` passed (library: 243 tests, six
skipped; CLI: 108 tests, two skipped), including Spotless, PMD/CPD and SpotBugs. PMD warned that
its auxiliary classpath did not provide the requested Java 27; shading warned about overlapping
resources and module metadata. The benchmark profile compiled with
`mvn -pl solver-lib -am -Pbenchmarks '-DskipTests' package`. The baseline targeted contour tests
passed before the implementation change. After adding the larger equivalence checks, the benchmark
profile compiled and 11 targeted contour tests passed using
`mvn -pl solver-lib -am -Pbenchmarks '-Dtest=AssemblySearchEquivalenceTest,BestBuddyAssemblyTest,ContourEdgeTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`.
The full reactor verify above predates those test-only additions; no benchmark was rerun.
Spotless passed. An extra PMD check with the benchmark profile failed on JMH-generated Java
sources (29 generated files; no handwritten-source violations); a clean normal-profile
`mvn -pl solver-lib -am clean test-compile 'pmd:check@pmd-check' 'pmd:cpd-check@cpd-check'`
passed, with the same Java 27 auxiliary-classpath warning.

## Warm-table annotation performance experiment (2026-12-31)

On isolated branch `perf/warm-annotation-experiment-20261231`, the slicer now computes BGR-to-Lab once per selected workspace and uses that same Lab image to derive both table warmth and seam ridges. No thresholds, GrabCut iterations, masks, contour ordering, worker counts, or coordinate transforms changed. Ordered contour coordinates and byte-exact rasterized output masks matched the unoptimized revision. Returned `MatOfPoint` contours use `CV_32SC2` integer coordinates, so the contour fingerprints compare every coordinate exactly; the implementation's intermediate mapped points are quantized when stored in the returned contour. A regression test also compares the independently recomputed legacy warmth float bits and ridge bytes directly against the shared-Lab outputs. The existing scaled-piece test exercises crop enlargement and checks source-photo coordinates.

Benchmark provenance: baseline `0dc5577`; Zulu OpenJDK 17.0.14; Intel i9-9940X (14 cores / 28 threads); JMH 1.37, `SingleShotTime`, one fork, 3 warmups and 5 measured invocations. Each invocation called `GrabCutPieceSlicer.slice` directly, and setup verified 80 and 900 returned contours, so neither workload used threshold fallback. The large 2560×1920 synthetic workspace uses 900 separated pieces and exercises the slicer's bounded small-piece upscaling; it remains synthetic and is not an end-to-end annotation measurement. Identical benchmark code, fixtures and runtime settings were used for baseline and candidate. The entire baseline suite ran before the candidate suite (not interleaved or independently paired); both were serialized with the .NET named mutex `JigsawSolverPerformanceExperiments`:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Zulu\zulu-17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
mvn -pl solver-lib -Pbenchmarks -DskipTests compile
$classpathFile = Join-Path (Get-Location) 'solver-lib\target\benchmark-classpath.txt'
mvn -pl solver-lib -Pbenchmarks dependency:build-classpath "-Dmdep.outputFile=$classpathFile" -Dmdep.includeScope=compile
$classpath = 'solver-lib\target\classes;' + (Get-Content $classpathFile -Raw).Trim()
& "$env:JAVA_HOME\bin\java.exe" -cp $classpath org.openjdk.jmh.Main GrabCutPieceSlicerBenchmark -wi 3 -i 5 -f 1
```

| Warm-table fixture | Baseline median [min, max] | Shared-Lab median [min, max] | Median change |
| --- | ---: | ---: | ---: |
| 80 pieces, 1280×960 | 1037.764 ms [945.162, 1121.545] | 1049.103 ms [987.007, 1207.403] | +1.1% (no measurable change; ranges overlap) |
| 900 pieces, 2560×1920 | 7229.098 ms [6658.364, 7728.191] | 5737.161 ms [4931.897, 5824.976] | −20.6% |

The 900-piece result is a measured synthetic win; the 80-piece result is inconclusive. Ordered whole-pixel contours and rasterized output-mask bytes matched for both benchmark fixtures. A separate two-piece regression test freezes exact source-coordinate contour ordering and output-mask bytes. No alternative code variant was tested in this pass. No additional parallel work was introduced: OpenCV's [parallel-backend documentation](https://docs.opencv.org/5.1.0/de/d55/group__core__parallel__backend.html) warns about oversubscription when OpenCV and application thread pools are combined; existing bounded worker behavior remains unchanged. Previously rejected parallel and image-round-trip experiments remain recorded in `README.md`. These synthetic measurements do not establish real-photo or end-to-end annotation gains.

## Threshold annotation performance experiment (2026-12-31)

`LoosePieceDetectionPipeline.findContours` passes its mask directly to OpenCV rather than cloning it first. OpenCV documents that `findContours` has not modified its source since version 3.2 ([OpenCV 4.5.3 contours tutorial](https://docs.opencv.org/4.5.3/d5/daa/tutorial_js_contours_begin.html)); the bundled OpenCV 4.9 runtime was also checked by a test that compares the source mask before and after the call. This removes one full-size native mask copy for each contour extraction without changing the segmentation or contour operations.

The change was measured on Windows 10, Intel Core i9-9940X (14 cores/28 logical processors), Zulu OpenJDK 17.0.14 for JMH 1.37. The full Maven build used Amazon Corretto JDK 21.0.5; the compiler targets Java 17. JMH used the existing deterministic 1280x960/80-piece and 2560x1920/900-piece fixtures, with 3 warmups and 5 measured iterations in each of 2 forks, average time per operation. Baseline and candidate were run as separate batches in fixed order (baseline first, candidate second) under the named mutex; they were not alternated and the measurements are not statistically paired. The table reports the median of the 10 measurements and their full range; percentage changes compare the two batch medians only.

| Fixture | Baseline median (range) | Candidate median (range) | Candidate median vs. baseline median |
| --- | ---: | ---: | ---: |
| 80 pieces | 45.45 ms (41.66–56.66) | 28.84 ms (25.86–40.21) | 36.6% lower |
| 900 pieces | 241.25 ms (188.00–289.49) | 190.91 ms (117.40–206.35) | 20.9% lower |

The timing runs used the same benchmark profile and JMH parameters; each returned the fixture's expected candidate count. Exact SHA-256 snapshots captured before the change and asserted afterward cover the foreground-mask bytes, ordered contour points, IDs, bounds, piece metadata, and confidence for both a separate-piece case (`0973351220c768713a55452f27052f2c071db65a57be59721c55793bbba2417e`) and a touching/split case (`f97f1bf4a3c29b27c7e8b0728fd015c3aa3e6f9724d799436640cfc0835b81f4`). Additional tests cover source-image immutability, native contour release through `DetectionResult.close()`, and cleanup after an OpenCV exception.

Reproduction commands:

```powershell
mvn -pl solver-lib -Pbenchmarks test-compile
mvn -f solver-lib\pom.xml -Pbenchmarks exec:exec '-Dexec.executable=java' '-Dexec.args=-classpath %classpath org.openjdk.jmh.Main LoosePieceDetectionBenchmark -wi 3 -i 5 -f 2 -bm avgt -tu ms -rf json -rff target\loose-detection.json'
```

An attempted `mvn -pl solver-lib -am -Pbenchmarks install -DskipTests` failed because PMD analyzed generated JMH harness sources and reported 728 `AvoidInstanceofChecksInCatchClause` violations. Benchmark compilation was therefore verified with the `test-compile` phase, and the ordinary full build was checked separately without the benchmark profile.

The runs were serialized with the named `JigsawSolverPerformanceExperiments` mutex. Iteration ranges are wide and overlap, and the fixed batch order permits time-related confounding, so these synthetic timings are preliminary evidence, not a statistically paired result, release latency target, or end-to-end accuracy claim. No allocation profiler was used; the only memory claim is the explicit removal of one mask clone per `findContours` call. Reusing first-pass contours on the unchanged-mask branch was deferred to avoid combining another ownership/behavior change with this measurement. Threshold changes, pruning, and downsampling remain unacceptable for this behavior-preserving experiment because they can change detections.

## Performance decision ledger

Retain unsuccessful results as well as improvements. Do not repeat the following approaches
without a materially different workload or hypothesis and a stated reason for reopening them.
Historical real-photo results below come from the existing README benchmark record; they were
not rerun in the 2026-12-31 experiments.

| Approach | Evidence and decision |
| --- | --- |
| Direct four-channel cutout merge, 256×256 and 1024×1024 | Adopted: identical BGR-alpha bytes and unchanged alpha input; 28.5%/21.1% lower single-shot JMH median. Synthetic merge-stage result only, not an end-to-end claim. |
| Shared Lab conversion, 900 loose pieces | Candidate for adoption: 20.6% lower synthetic stage median with exact returned contours and masks. No end-to-end claim. |
| Shared Lab conversion, 80 loose pieces | Inconclusive: median increased 1.1% and ranges overlap. Do not claim a small-puzzle speedup. |
| Direct contour extraction without defensive mask clone | Candidate for adoption: 20.9% lower 900-piece synthetic median, exact split/unsplit snapshots, and source-mask preservation. Fixed-order batches and overlapping ranges limit certainty. |
| Cached contour edge masks | Candidate for adoption as an allocation reduction: 15.1% fewer allocated bytes per 900-piece edge scan. Timing is inconclusive; not evidence of a faster complete solve. |
| 28 per-piece workers instead of 14 | Previously rejected: slightly faster slicing, but slot matching was about 60% slower. |
| Parallel touching-blob splitting | Previously rejected: less than one second saved end-to-end. |
| Parallel cutout export | Previously rejected: about 1.5 seconds saved, insufficient to justify complexity. |
| Concurrent refinement evidence blurs | Previously rejected: microbenchmark improvement did not improve end-to-end time. |
| One blurred weight channel instead of three | Previously rejected: output was not bit-identical. |
| Reusing decoded photos or skipping intermediate JPEG round trips | Previously rejected: the large photo is already decoded once; removing JPEG round trips changes pixels. |
| Benchmark-profile install/verification | Historically generated JMH harnesses triggered PMD findings. Issue #6 now excludes their generated roots from PMD/CPD, not handwritten sources. SpotBugs still reports generated/framework benchmark findings; compile/package benchmarks and validate production separately with normal `clean verify`, without bypass flags. |

The three current experiments were developed independently from local main `0dc5577`.
Integration uses the newer main containing the solver-package reorganization and optional
scene-board pieces. Search tests and benchmarks follow the new `solve.search` package, and
the public `edgeCost` contract is retained. Measurements describe the original isolated
experiments, not a new measurement of the combined branch. Improvements across different
stages MUST NOT be added together or reported as total annotation/solve acceleration.

Integrated validation: headless root `mvn clean verify` passed on the updated main layout
with 263 library tests and 112 CLI tests, eight skipped and no failures or errors.
Spotless, Error Prone compilation, PMD/CPD and SpotBugs passed; both production modules
reported zero SpotBugs findings. The additional raw warmth/ridge regression was added
after that full run and is covered by the final focused validation. The latest main
instruction-only update was merged into the isolated integration branch; the performance
experiments have not been merged into main.

Final focused validation passed all 28 changed-algorithm tests and reran Spotless,
Error Prone compilation, PMD/CPD and SpotBugs without bypass flags; SpotBugs again
reported zero findings. Review of the combined production diff confirmed unchanged
scoring arithmetic and tie ordering, private immutable edge-mask snapshots, unchanged
contour extraction parameters, and release of the shared Lab image on success and failure.

## Issue #6: bounded distance cache and PNG reuse

These are additional changes beyond merged PR #11. Three isolated agents tested PNG
reuse, seed/edge-flag reuse, and the comparison/thread-control harness; a separate
bounded dense-cache trial followed the regressing seed trial. No production thread
count, algorithm, score arithmetic, pruning threshold or tie ordering is changed.

Final comparison baseline: published main `9e55e9c`. The candidate includes that
main and the isolated changes. Later, unpublished local-main scene changes were
not folded into this comparison or the PR. Hardware: Intel i9-9940X, 14 cores / 28
logical processors, 63.7 GiB RAM; runtime Zulu OpenJDK 17.0.14, OpenCV 4.9.0,
JMH 1.37. Maven compilation used JDK 21 with Java 17 release output. Runs were
serial, baseline first, on a shared Windows machine; unrelated machine activity
cannot be excluded. Short samples are preliminary evidence, not release targets.

| Trial and measured scope | Baseline mean (range), ms | Candidate mean (range), ms | Decision |
| --- | ---: | ---: | --- |
| Cold anchored frontier, 1,024 total / 512 loose pieces | 12,609.129 (11,462.907–13,755.352) | 984.433 (982.441–986.424) | Adopt packed distance cache: 92.2% lower stage mean. |
| Evidence plus final PNG, 7,723×4,900 RGBA, no refinement mask | 6,381.285 (6,302.840–6,532.981) | 2,492.653 (2,415.754–2,638.115) | Adopt PNG reuse: 60.9% lower stage mean. |
| OpenCV native-1, full 81-piece solve | 6.5 seconds, default native threads | 6.5 seconds, native-1 | Inconclusive small-puzzle timing; do not change production threads. |

The frontier used one fork, no warmups and two single-shot measurements, excluding
fixture/search construction. The PNG case used one fork, one one-second warmup
and three one-second measurement iterations; each operation exceeded the requested
iteration duration. No confidence or end-to-end percentage is inferred from these
small stage samples, and gains across stages must not be added.

**Large-run check:** seed 42, 50%-complete white puzzle, 31×33 cells, 1,023 pieces
and 511 loose. The candidate finished `solve`, including MP4 rendering and publication,
in 67.5 seconds: 495 suggestions, a PARTIAL 1,007/1,023 assembly and 16 unresolved
pieces. This is a completed operation, not a complete or accurate puzzle solution.
The unchanged current-baseline JVM did not finish within its 180-second process
budget; its last progress message had 504 pieces remaining. There is no completed
baseline latency or full-output comparison for this large fixture, so no whole-solve
percentage or large-fixture equivalence claim is made.

**Output checks:** independent baseline/candidate 81-piece solves had identical
71-entry manifests, including every substantive JSON value, ordered placements,
scores, other artifact bytes and the decoded final MP4 frame's dimensions/pixels.
Both returned the same partial 75/81 assembly and 34 suggestions. Native-1 also
matched all 71 entries. JSON object keys are canonicalized; arrays, values and image
names are not. Only ephemeral run paths and cache fingerprints are normalized.
Image-path fields are normalized only when inside the disposable run, not for
external photos/references. A failing regression exposed the missing image-path
handling before it was fixed; changed scores, image names, external paths and image
bytes still fail comparison.

**Annotation evidence and blocker:** the original isolated `4fa7c9d` real-photo trial
was 174.406 seconds versus 146.537 seconds (16.0% lower), with 276 equivalent artifact
entries and byte-identical non-JSON files. That is historical, single-pair evidence,
not a measurement of current main. Repeating the saved 16,320×12,240 photo on unchanged
`9e55e9c` failed during piece export, before the changed board-writing stage:
`NormalizedBounds` rejected a candidate in `DatasetAnnotationTool.workspaceCandidate`
("Bounds must be finite and fit inside the normalized image"). The candidate photo
timing was not run after this control failure. Do not claim a current whole-photo
speedup; the byte-equivalence tests and current PNG-stage measurements are the
evidence for PNG reuse.

**Cache decision:** store symmetric edge distances as original `double` results
in a packed triangular array, with a separate computed `BitSet` so zero, infinity
and NaN do not act as missing-value sentinels. Search copies share the cache, just
as they shared the original map. A conservative nine-byte-per-pair budget caps
allocation at 128 MiB; the 1,023-piece table plus computed bits is about 64.9 MiB,
not measured peak process memory. Above roughly 1,365 total pieces, retain the
existing 200,000-entry bounded map. This is not a puzzle-size rejection, but the
dense-cache speed benefit is not established beyond that threshold.

**Do not repeat without new evidence:** seed/edge-flag reuse on the original baseline
regressed the 256-piece nearest scan by 25.5% and the 512-loose frontier by 11.7%;
those trial production changes were removed. PR #11's independently measured
immutable edge snapshots remain in main. Unbounded pair tables, early tie exits,
PNG compression changes and skipped JPEG round trips were rejected without trials
for memory/output reasons. Partial-nearest accumulation and larger native/Java
thread budgets remain unmeasured hypotheses, not failed or successful optimizations.
The small native-1 result does not justify a global native setting or new concurrency.

**Validation:** 315 library tests passed their suite (six skipped); all CLI tests
passed production validation, and eight benchmark-harness tests passed after the
path regression fix (aggregate CLI reports: 121 tests, two skipped). Five Python
runner tests passed. Production headless `clean verify` with CLI selectors passed
Spotless, Error Prone with `-Werror`, PMD/CPD, SpotBugs and package/native smoke checks,
reusing the already successful unchanged library suite. Benchmark-profile package,
Spotless, Error Prone and PMD/CPD also passed. Full benchmark-profile `verify` still
fails SpotBugs on generated JMH padding/harness and benchmark-framework/fixture
findings; no SpotBugs rules were weakened or bypassed to make it pass. Shared circle
fixture drawing removes the handwritten CPD duplication without changing layouts,
backgrounds or colors; both detector setups still verified their 80/900-piece counts.
Changes remain on the isolated topic branch pending review.

### Piece-cutout cleanup trials (issue #34)

**Decision: keep cleanup opt-in pending selection and real-photo validation.**
An independent experiment MUST preserve the source dataset and refuse an existing
output folder. It MUST use persisted photo/canonical transforms, keep PNG dimensions
and RGB unchanged, prohibit alpha expansion, protect its interior, cap total alpha
removal at 1.5%, and reject newly split significant components. Missing metadata or
invalid inputs MUST fail, not invent geometry. Independent cutouts are not a
solve-ready dataset. Default annotation, tracing and solve behavior remain unchanged.

Three isolated branches started at `49d1c43`. Java/OpenCV 4.9 trials used identical
inputs: 421 published cutouts from a 31-by-33 generated puzzle with 511 true loose
pieces; an independent seed-43 classic scene with 35 total/17 loose pieces and
26 detections; and 85 actual cutouts from a fresh threshold annotation of a
4080-by-3060 real photograph. Nine unmatched small-scene detections are retained
in the gallery but excluded from matched-pixel accuracy. The large scene's 280
exploratory and 141 held-out cutouts share one scene; they are not independent
photograph-level validation. Generated truth is used only for scoring, never cleanup.

| Method | Held-out strict spill removed | True piece retained | Worst piece retained | Decision |
| --- | ---: | ---: | ---: | --- |
| One-pixel erosion | 65.62% | 88.48% | 64.12% | Reject: shaves real edges/tabs |
| Local color, conservative | 56.27% | 97.87% | 79.66% | Reject: color ambiguity damages pieces |
| Edge-guided, 2px | 24.65% | 99.33% | 96.06% | Do not enable: individual losses |
| GrabCut + 1.5% mass/component guards | 12.43% | 99.84% | 98.73% | Promising opt-in diagnostic only |

Strict spill is alpha-weighted area outside projected generated piece footprints,
not an RGB table-color classifier. Ground truth excludes shadows and side faces;
one-pixel boundary quantization/interpolation is therefore reported separately.
For guarded GrabCut the tolerance-band scores are 19.44% definite-spill removal
and 99.96% definite-piece retention. Retention is relative to true foreground
already present in the baseline, not detection recall or complete-piece correctness.
The independent small scene retained 99.87% strictly, worst 98.61%.
Fresh-real guarded cleanup removed 0.172% of alpha mass, changing 74/85 cutouts;
without labelled real truth this is not evidence of accuracy.

Rejected additional paths:
- Two-pixel erosion loses 26.47% of held-out true-piece mass.
- Unguarded trimap GrabCut's gentlest Python trial retained 99.37% on average but
  only 88.39% on its worst held-out cutout. Wider bands worsened losses.
- Wider 4px/6px edge-guided bands reduced worst large-scene retention to
  86.09%/70.36%; balanced local-color cleanup reduced it to 70.49%.
- A 0.5% mass guard nearly disabled cleanup: edge-guided strict spill removal was
  only 0.64% on held-out cutouts; 0.5%-guarded GrabCut rejected 408/421 large trials.
- Old real-photo metadata referenced a missing artifact run. Reconstructed
  polygons were diagnostic only, not presented as actual published before images.
- Fresh real-photo GrabCut failed after forest fallback with invalid normalized
  bounds in the frozen baseline; this pre-existing failure was not changed.
  The successful threshold baseline is labelled separately.

Research distinguishes hard segmentation from RGB edge decontamination/matting.
The [original GrabCut paper](https://doi.org/10.1145/1015706.1015720) and
[OpenCV's mask initialization](https://github.com/opencv/opencv/blob/4.9.0/doc/py_tutorials/py_imgproc/py_grabcut/py_grabcut.markdown)
motivate protected foreground and sampled background, not blanket erosion.
[Closed-form matting](https://people.csail.mit.edu/alevin/papers/Matting-Levin-Lischinski-Weiss-PAMI-o.pdf)
requires reliable constraints and local color assumptions; it was researched but
not trialled, and must not be recorded as a failed experiment. Warm artwork,
cardboard, shadows and similar table colors remain ambiguous. None of these
trials proves complete tab retention or fixes missed/merged detections.

The opt-in Java tool has focused preservation/error regressions. Isolated method
tests passed (GrabCut 5, edge-guided 6, local-color 4); targeted production
formatting, Error Prone, PMD/CPD, SpotBugs and package gates passed before main
integration. After integrating main `da41783`, all ten affected tests and the
same production gates passed again. A fresh JVM reproduced all 26 small-scene
after PNGs byte-for-byte. All 532 actual before copies matched their source PNG
bytes, RGB/size stayed unchanged, alpha never grew, and per-cutout alpha removal
stayed within 1.5%. No full-suite result is claimed.
See [representative close-ups](tools/issue34-cutout-comparison.png) and
[exact data](tools/issue34-cutout-comparison.csv). Failures are also recorded in
the issue so they are not repeated.

## 12. Supporting experiment records

These observations, limitations, reproduction commands and fixture provenance were
moved from [README.md](README.md). They preserve the originally reported evidence,
not new measurements or additional accuracy guarantees. The functional requirements
and decision records above remain authoritative. Detailed operational instructions
are in [Design section 10](DESIGN.md#10-detailed-usage-and-operational-reference).

### Reference-assisted candidate experiment (issue #145)

**Decision:** Keep this independently implemented matcher outside the application.
Do not promote it to a solver or automatically place pieces. Its apparent successes
depend heavily on detection, registration and occupancy, and its scores and
0.05 separation threshold are uncalibrated, not probabilities. No code was copied
from PuzzleSorter. The scripts under `solver-lib/experiments` are opt-in research
tools, not application dependencies or a new command-line feature.

The diagnostic uses detected RGBA cutouts scaled from saved coordinate transforms,
a board-corrected reference and the existing per-cell occupancy classifications.
It searches masked, normalized color correlation at 15-degree rotations, retaining
the best pose in each of up to five distinct **empty** grid cells. Candidate pixels
must have complete reference coverage; near-black corrected pixels are treated as
unknown, as in the existing color diagnostic. It abstains for missing registration,
insufficient mask or texture, unknown/occupied cells, and a top-two difference below
0.05 or fewer than two alternatives. Even a non-ambiguous result is unconfirmed.
The experiment does not score shape, choose globally unique assignments, check
neighbor geometry or independently verify that reference registration is correct.
Matching board/reference fingerprints establishes saved-file integrity, not
registration correctness or protection against the printed-box failure in #86.

The results below use the original scene-evaluator's known region selections,
explicit generated grid hints, 0.5-IoU one-to-one detection mapping and saved
board occupancy. Truth is used only to score outcomes, not to create candidates.
Top-1/top-5 counts mean the true **cell** appears in the respective ranked list,
even for ambiguous results; they do not establish position within the cell or
rotation correctness. Denominators include all ground-truth loose pieces, including
missed detections. Non-ambiguous counts are diagnostics, not accepted placements.
Duplicate claims count every repeated top-1 cell after its first claim, including
ambiguous and unmapped detections.

| Scene | Conditions and detected/truth (matched) | Raw correct cell top-1 / top-5 | Non-ambiguous correct / wrong or unmapped | Duplicate claims | Existing best-buddy baseline |
| --- | --- | --- | --- | --- | --- |
| 14101 | 5x5, spaced, poster; 10/8 (8) | 0/8, 0/8 | 0 / 0 | 0 | 0 suggestions; all cells estimated occupied. |
| 14102 | 5x5, touching/on-board, box; 12/8 (8) | 8/8, 8/8 | 8 / 0 | 1 | Failed on inconsistent fixed-piece geometry. |
| 14103 | 6x6, spaced, poster; 45/9 (9) | 9/9, 9/9 | 8 / 2 | 24 | 8 suggestions, 0 correct cells. |
| 14511 | 5x5, spaced, poster; 12/10 (10) | unavailable | unavailable | unavailable | Readiness failed; reference registration rejected. |
| 14512 | 5x5, touching/on-board, box; 9/7 (6) | 1/7, 1/7 | 0 / 0 | 7 | Readiness failed on uncertain occupancy. |
| 14513 | 5x5, clustered, walnut-grain artwork, poster; 3/8 (0) | unavailable | unavailable | unavailable | 0 suggestions; all cells estimated occupied. |

For 14101 all ten detected candidates abstained because no cell was considered
empty. For 14512 four of the six mapped true cells were classified occupied and
one uncertain; only one was empty. Eight detections produced ambiguous diagnostic
lists (all claiming that same single empty cell), and one was unavailable.
For 14511 both ORB and SIFT registration were rejected; 14513 also lacked a usable
size estimate and both registration methods were rejected. These are explicit
stage failures, not zero-accuracy matcher observations. For 14103 two extra
detections passed the uncalibrated separation screen and claimed wrong/unmapped
slots; this is not a measured high-confidence false-positive rate.

The three 141xx cases informed the earlier investigation; 14102 and 14103 share
artwork. The fresh 145xx cases use two new procedural artwork seeds and a resized
CC0 Poly Haven American walnut texture, with no matcher threshold changes after
the first results. The artwork seeds share a drawing procedure, and all six scenes
share a synthetic renderer and truth-derived selections; these are not independent
real-photo validation. An available local phone photo lacks reviewed piece/pose
truth and was not scored. No position-distance, rotation, wrong-high-confidence
rate, downstream geometry/assembly accuracy, or real-photo accuracy is claimed.
Single local matcher runs took about 0.01, 29.1, 17.6 and 1.1 seconds for 14101,
14102, 14103 and 14512 respectively, excluding annotation and registration.
Baseline solver times were 0.077 and 0.196 seconds for 14101 and 14103; 14102
and 14512 failed before a solver timing was available. These are not comparable
benchmarks and include neither warmup nor a timing distribution.

Reproduction requires a built CLI, cached scene textures, and a separate Python
environment with NumPy and OpenCV (tested with Python 3.13, NumPy 2.6.0 and
OpenCV 4.14.0). Run the following in PowerShell from the repository root; the
scene evaluator can return a nonzero exit code while still emitting the failure
report. The local paths and generated files are examples:

```powershell
$py = (Resolve-Path 'path\to\python.exe').Path
$tool = 'solver-lib\experiments\evaluate_reference_candidates.py'
$jar = 'solver-cli\target\solver-cli.jar'
foreach ($seed in 14101,14102,14511,14512) {
  & $py $tool artwork $seed "art-$seed.png"
}
$wood = "$env:LOCALAPPDATA\JigsawSolver\scene-textures\american_walnut_veneer_diff_8k.jpg"
& $py -c "import cv2,sys; im=cv2.imread(sys.argv[1]); assert im is not None; assert cv2.imwrite(sys.argv[2],cv2.resize(im,(1600,1600)))" $wood 'art-14513.png'
java -jar $jar evaluate scene case-14101 -image art-14101.png -pieces 25 -seed 14101 -completion 68 -cut classic -megapixels 1 -no-board-pieces -reference poster -grid 5x5 -puzzle-pieces 25 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14101.json
java -jar $jar evaluate scene case-14102 -image art-14102.png -pieces 25 -seed 14102 -completion 68 -cut rounded -megapixels 4 -board-pieces -arrangement touching -reference box -grid 5x5 -puzzle-pieces 25 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14102.json
java -jar $jar evaluate scene case-14103 -image art-14102.png -pieces 36 -seed 14103 -completion 75 -cut jittered-grid -megapixels 2 -no-board-pieces -reference poster -grid 6x6 -puzzle-pieces 36 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14103.json
java -jar $jar evaluate scene case-14511 -image art-14511.png -pieces 25 -seed 14511 -completion 60 -cut jittered-grid -megapixels 1 -no-board-pieces -reference poster -grid 5x5 -puzzle-pieces 25 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14511.json
java -jar $jar evaluate scene case-14512 -image art-14512.png -pieces 25 -seed 14512 -completion 72 -cut rounded -megapixels 2 -board-pieces -arrangement touching -reference box -grid 5x5 -puzzle-pieces 25 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14512.json
java -jar $jar evaluate scene case-14513 -image art-14513.png -pieces 25 -seed 14513 -completion 68 -cut classic -megapixels 1 -no-board-pieces -arrangement clustered -reference poster -grid 5x5 -puzzle-pieces 25 -algorithm best-buddy -json | Out-File -Encoding Unicode scene-14513.json
foreach ($seed in 14101,14102,14103,14511,14512,14513) {
  & $py $tool evaluate "scene-$seed.json" "case-$seed\generated"
}
Push-Location solver-lib\experiments
& $py -m unittest -v test_reference_candidates
Pop-Location
```

The source walnut JPEG SHA-256 was
`269ae158bafa7a9b553b3fd5efbb36f3678c383d7692efaf10c5f10c293aaa60`;
the resized PNG hash was
`dc90bb47d6d5ebec22ca019705839538e5926193683c6d62dd9d51039bb35298`.
Native-library versions and generation inputs can change outputs. More diverse
independently reviewed photos, reliable registration/occupancy, pose scoring,
shape/geometry checks and calibrated abstention are required before production
evaluation.

### 12.1 Board-component validation

The smaller board-component cutoff retains disconnected artwork fragments while still rejecting specks. In the reported Garden View fixture, ordinary saved-mask recall improves from 20.96% to 30.08%, with precision 99.65% to 99.72%; most missing artwork remains missing and boundary F1 slightly decreases. Three white/artwork controls are unchanged and a larger artwork control improves slightly. [Nine isolated hypotheses, before/after images and exact data](https://github.com/donaldsa18/JigsawSolver/blob/4c74c11b5902fd6875ecd77cf84b90fbcac190a9/docs/experiments/issue16-background-removal.md) document this partial improvement; it is not validated real-photo accuracy.

The conditional border-retention alternative improves the reconstructed synthetic Garden Java final board mask from precision/recall/IoU/boundary-F1 .9975/.3989/.3984/.2100 (807 false pixels) to .9949/.9725/.9677/.7950 (3,966 false pixels). The [before-and-after comparison](https://github.com/donaldsa18/JigsawSolver/blob/ee0fbcd46ec0b14e306fb6e986814ecde40ada7d/docs/experiments/issue16-garden-java-before-after.png) shows an enlarged false-positive overlay. Without a reference, recall changes from .3008 to .9694 and false pixels from 668 to 3,890. In twelve separately generated complete-border scenes, two recover artwork with 39 and 55 additional false pixels; ten remain unchanged. The screen avoids known strong-mask failures in tested cases but misses some undersegmentation. Scenes use truth-derived selections, one renderer and limited artwork; no independently annotated real photograph or general gap-safety guarantee is available. One matched Garden process sample rose from 18.19 to 25.07 seconds and from 924 to 1,286 MiB peak working set; this is not a benchmark distribution.

### 12.2 Generated-scene replay example

[Example replayed scene, seed 42](https://github.com/donaldsa18/JigsawSolver/blob/d3dead6a476c4a46fd219985d0522968e028a431/docs/images/reproducible-scene-seed42.png): two independent JVM runs with `-pieces 9 -seed 42 -megapixels 0.1` produced identical generated images and ground truth. The sample uses public-domain Met artwork (object 437609) and a CC0 Poly Haven table texture; it is a stylized synthetic scene, not evidence of real-photo accuracy.

### 12.3 Touching-splitter observations

The [14-case results and decisions](REQUIREMENTS.md) include spaced controls, touching pairs and
clusters with white/procedural artwork. See [raw scores](https://github.com/donaldsa18/JigsawSolver/blob/2224798dae701a0c40d23dd0b337322c6a13a897/docs/experiments/issue7/splitter-scores.json)
and [same-scene before/after outputs](https://github.com/donaldsa18/JigsawSolver/blob/2224798dae701a0c40d23dd0b337322c6a13a897/docs/experiments/issue7/same-scene-splitters.png).
The shape-only method found every contact-pair piece in this sample but also over-split single pieces;
the comparison does not justify changing the default.

### 12.4 Clustered-scene observations

Example comparison with the same artwork, seed 42, 300 pieces, 50% completion, and 1 MP:
149 of 150 loose pieces formed 52 clumps; 18 pieces had partial occlusion, with at least 96.59% visible.
Board, box, camera transforms, placed-piece truth, and loose ID/draw order were unchanged. These are
layout observations for one synthetic scene, not detection-accuracy measurements.

### 12.5 Annotation-stage validation results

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

For the grid-counting follow-up, both versions used the same saved board photographs and actual pipeline
foreground masks. Exact grid counts improved from 9/25 to 25/25 on earlier complete-border development
scenes and from 3/12 to 12/12 on a subsequent set of seeds 26001–26012 spanning 4x4 to 20x20 grids.
The enlargement was chosen before generating the latter set; the separate prominence threshold was
chosen afterward using synthetic seam-free controls. On those 12 scenes, the per-scene mean internal-seam
F1 improved from 0.533 to 0.864. This diagnostic projects the generated individual piece polygons into
board coordinates and compares seams between neighboring placed-piece labels with a two-pixel tolerance;
missing predictions score zero. It is not the existing board-mask boundary F1. Correct grid counts do not
guarantee accurate seams: seed 26011 reaches only 0.399 seam F1, with foreground-mask recall 0.321.

On a further 12 complete-border scenes (seeds 37001–37012) generated after fixing both the enlargement
and the screen, exact counts improved from 3/12 to 11/12 and mean seam F1 from 0.447 to 0.837 using
the same two-pixel diagnostic. The remaining case, seed 37012, was incorrectly counted as 5x4 rather
than 20x20 by both versions and had zero seam F1; its foreground-mask recall was only 0.010 against
the projected piece union. This set repeats the same scene specifications with new seeds and reversed
artwork choices, and is not independent real-photo evidence.

Enlargement without a prominence screen invented grids in all 20 smooth-noise controls used to select
the screen; the previous detector and the screened version both abstained on all 20. Both also abstained
on 20 further noise seeds generated after the screen was fixed. These controls are synthetic and do not
establish that arbitrary artwork will be rejected. On three existing incomplete-border controls, grid
results are unchanged: two are correct and seed 17 remains incorrect (6x4 versus 4x4). Single-shot
tracing times on the 12 new scenes had medians of 0.073 s before and 0.182 s after; they include seam
tracing and unequal detected seam counts and are not a controlled benchmark. The scene tests use
truth-derived region selections, one renderer and limited artwork; real-photo accuracy is unverified.

For the seam-resolution follow-up, tracing at up to 2x internal enlargement improved mean seam F1
on the preceding 24 development scenes from 0.850 to 0.889 with pipeline masks, and from 0.923 to
0.973 with oracle masks. Oracle masks are diagnostic projected piece unions, not production inputs:
in the unchanged tracer, they raised seed 26011 from 0.399 to 0.889 F1 and seed 37012 from 0 to
0.915, indicating that foreground segmentation is a major remaining limitation.

A separate set generated after selecting the tracing scale used seeds 48001–48012, dimensions from
5x5 to 24x24, and completion levels from 60% to 90%. It varied the earlier specifications but still
used one renderer, limited artwork and truth-derived region selections. Using the same pipeline mask
and board image for both versions, exact grid counts were unchanged at 11/12, and mean internal-seam
F1 improved from 0.858 to 0.884. Individual precision / recall / F1 at two rectified-board pixels:

| Seed | Before | After |
| --- | --- | --- |
| 48001 | 0.980 / 0.980 / 0.980 | 0.971 / 0.989 / 0.980 |
| 48002 | 0.657 / 0.848 / 0.740 | 0.672 / 0.972 / 0.795 |
| 48003 | 0.997 / 0.851 / 0.918 | 1.000 / 0.940 / 0.969 |
| 48004 | 0.999 / 0.836 / 0.910 | 1.000 / 0.954 / 0.976 |
| 48005 | 0.986 / 0.967 / 0.976 | 0.985 / 0.991 / 0.988 |
| 48006 | 0.982 / 0.854 / 0.913 | 0.980 / 0.937 / 0.958 |
| 48007 | 0.979 / 0.078 / 0.144 | 1.000 / 0.086 / 0.158 |
| 48008 | 0.990 / 0.976 / 0.983 | 0.991 / 0.998 / 0.995 |
| 48009 | 0.994 / 0.888 / 0.938 | 0.999 / 0.934 / 0.966 |
| 48010 | 0.965 / 0.988 / 0.976 | 0.966 / 0.997 / 0.981 |
| 48011 | 0.791 / 0.917 / 0.849 | 0.795 / 0.942 / 0.862 |
| 48012 | 1.000 / 0.933 / 0.965 | 1.000 / 0.955 / 0.977 |

Seed 48007 remains incorrectly estimated as 13x14 instead of 13x15; its foreground-mask recall
against projected truth is 0.087. The tracer still may report unsupported seams when masks are wrong.
Three incomplete-border control counts remained unchanged, including one wrong count, and 20
seam-free noise controls still yielded no grid. In a separate local timing check, with one warmup and
four measured repetitions per case, median full-trace times were 0.126 to 0.176 s for seed 26006 and
0.155 to 0.195 s for the 20x20 seed 26012. These small, sequential samples are not a controlled
performance benchmark. Real-photo seam accuracy and reliable uncertainty reporting remain unverified.
The [before/after seam comparison in PR #81](https://github.com/donaldsa18/JigsawSolver/pull/81)
shows the same input in each pair, including the unresolved weak-mask case.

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
java -jar solver-cli\target\solver-cli.jar evaluate annotation annotation-eval -white -pieces 16 -seed 42 -completion 50
```

### 12.6 Performance experiments and reproduction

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

### 12.7 Sample puzzle provenance

A reverse-image search of the partially completed puzzle identified it as Thomas Kinkade Studios' **MARVEL: Iron Man**, a 1,000-piece Schmidt puzzle (EAN 4001504599607). A matching full-image product photo is available from [Puzzle-USA](https://www.puzzle-usa.com/kinkade-marvel-iron-man-1000-pieces-schmidt); a local copy used for the sample run is in `jigsaw-output\reference-official.webp`.

### 12.8 Cutout-cleanup measurements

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

### 12.9 Loose pieces inside the puzzle (issue #2)

Measured with `evaluate annotation` on generated scenes (64 pieces, 50% complete, 4 MP unless stated).
Each seed ran with and without pieces on the board. "Found" counts on-board loose pieces matched at IoU
0.5 or more. "False" counts unmatched detections inside the board, as board scenes + controls.

| Seeds and condition | `table` found | `table` false | `threshold` found | `threshold` false |
| --- | --- | --- | --- | --- |
| 301–308 | 19/24 | 0 + 0 | 7/24 | 55 + 34 |
| 401–410, held out (one control failed) | 25/30 | 0 + 0 | 9/30 | 50 + 45 |
| 501–508, rounded cut | 22/24 | 2 + 2 | 9/24 | 50 + 43 |
| 601–606, white puzzle | 18/18 | 0 + 0 | 9/18 | 22 + 4 |
| 611–616, 25% complete | 19/24 | 0 + 0 | 9/24 | 16 + 15 |
| 621–626, 75% complete | 6/6 | 1 + 1 | 0/6 | 97 + 54 |
| 631–636, touching | 17/18 | 1 + 1 | 9/18 | 30 + 34 |
| 641–646, 1 MP | 15/18 | 0 + 0 | 10/18 | 24 + 6 |
| 651–654, 12 MP | 11/12 | 0 + 0 | 3/12 | 26 + 46 |
| 661–664, 300 pieces, 12 MP | 24/32 | 0 + 0 | 20/32 | 75 + 68 |
| **Total** | **176/206** | **4 + 4** | **85/206** | **445 + 349** |

These runs used this branch merged with `main` at 4203d42. Later `main` added more table styles and a
splitter change; on that newer code `table` found 16/24 (301–308) and 20/30 (401–410), with 3 + 2 and
1 + 2 false, against 6/24 and 9/30 for `threshold`.

`shadow` and `reference` found 0/24 on seeds 301–308 during the initial baseline. Seeds 301–308 were
used to tune the method; the other rows were not, but all use the same renderer. The real photo from the
issue has not been tested.

A before/after image is attached to the pull request.

Decisions:

- **`table` is the default**, and the CLI now generates board pieces by default, so the case is
  exercised routinely.
- **Piece size comes from table-colour islands around the board.** The pipeline's estimated piece size
  was 0.19–1.98 times the true area, and the median of exported outside outlines was typically
  0.58–0.76 times.
- **The size estimate is anchored on the area-weighted median.** An earlier 90th-percentile anchor
  failed on a 16-piece scene, where wood-grain specks outnumbered the seven real pieces.
- **Detections are removed from the assembled-puzzle mask, with a thin margin.** Otherwise a piece that
  matches the artwork below, or any piece when there is no reference, counted as placed, and its rim
  split the empty cell so the solver failed.

Rejected during prototyping (seeds 301–308, unless noted the plain median table colour found 21/24):
a Gaussian (Mahalanobis) table model (15/24, more false detections); GrabCut refinement of the mask
(3–10/24); Canny edge outlines (14/24, 5 false); down-weighting lightness (12/24); a larger opening
kernel (about half the recall); ring margins of 0.1 or 0.4 (slightly worse).

Known limitations: pieces coloured like the table, pieces touching the assembled puzzle, placed pieces
not connected to the border (reported as loose), and photos with fewer than three measurable pieces
outside the board.

## 13. Issue #47: Seeded table construction

The following section records the original experiment. The metal-leg desk was subsequently
removed; its former tabletop sizes are now available with the wooden dining construction.
The narrow console added in PR #57 was also removed in the coffee/dining follow-up below.

### Research and modeling decisions

Manufacturer specifications informed three distinct, generic constructions:

- [IKEA LACK, 90 × 55 cm](https://www.ikea.com/us/en/p/lack-coffee-table-white-90449905/)
  and [118 × 78 cm](https://www.ikea.com/ca/en/p/lack-coffee-table-black-brown-00104291/):
  45 cm-high rectangular coffee tables with square legs and a storage shelf.
- [IKEA LAGKAPTEN / ADILS, 120 × 60 cm](https://www.ikea.com/ca/en/p/lagkapten-adils-desk-white-black-s29416763/):
  a 73 cm-high desktop with coated steel legs. The existing five desktop sizes remain.
- [IKEA LISABO, 140 × 78 cm](https://www.ikea.com/se/en/p/lisabo-table-ash-veneer-70294339/):
  a 74 cm-high veneer table with solid-wood legs, motivating rounded corners and tapered,
  splayed supports rather than another black-cylinder frame.

These are original procedural approximations, not product replicas or manufacturer
CAD models. Published footprint and overall height anchor the models; top thickness,
corner radius, leg widths/insets/splay and shelf height are explicit modeling choices,
not claimed manufacturer measurements. No product photographs, logos or third-party
furniture models are bundled. Existing independently validated CC0 table textures are
reused; their wood species and finish need not match the referenced products.

The seed shuffles construction preference uniformly before fit checks. Within each
construction, sizes are tried smallest first; failures advance to the next construction.
The final distribution therefore depends on puzzle size, completion and packing, and
is not claimed uniform. Keeping the old 200 × 80 cm fallback avoids removing previously
supported tabletop capacity. New scenes intentionally change table geometry, piece
packing and photo framing; old scene image hashes and annotation metrics are not expected
to match. Clean generated puzzle artifacts and normal annotation/solve algorithms are
not changed.

Framing only the tabletop initially hid the coffee shelf below the photo; the revised
fit also includes physical leg-foot centres. Geometry, floor shading and contact
shadows share the selected height and outward foot positions. `tableModel` is additive
metadata in scene truth format 2. Repeatability still requires the same seed, options,
generator/native-library version and image inputs.

Automatic artwork selection uses the smallest supported tabletop's rounded pixel
width, shared with layout rendering, rather than the former 120 cm desktop estimate.
This conservative bound covers 90 cm coffee tables even when a larger table eventually
fits. Rounding matters: a 1920-pixel photo can require scale 2 when the rendered
coffee tabletop is only 1919 pixels wide.

### Evidence and validation

The comparison uses the same original procedural artwork, classic cuts, 36 pieces,
50% completion and 0.6 MP before/after scenes at seeds 0, 3 and 42. The images illustrate
construction and framing changes, not a quantitative photorealism or detector-accuracy
improvement. Round/oval tops, drawers, chairs, glass, calibrated materials and imported
furniture meshes are not implemented; round tops need a shape-aware packing region,
so a circular appearance over rectangular placement bounds was not used.

![Paired original and seed-selected table scenes](https://github.com/donaldsa18/JigsawSolver/blob/a43fb7d0b9602967534a6ebb4075e53548f012c1/docs/experiments/issue47/table-comparison.png)

| Seed | Selected construction | Width × depth × height (cm) | Unchanged clean files | Fresh-JVM photo/truth replay |
| --- | --- | --- | --- | --- |
| 0 | Dining table | 140 × 78 × 74 | 28/28 | Byte-identical |
| 3 | Metal-leg desk | 120 × 60 × 73 | 28/28 | Byte-identical |
| 42 | Coffee table | 90 × 55 × 45 | 28/28 | Byte-identical |

The final paired baseline source was `4203d42`, including the newly merged
manufacturer packaging and reference selection; all three original scenes used the existing
120 × 60 × 73 cm desk. All 84 non-scene run files, including clean truth and piece
PNGs, matched before/after bytes; all three photos and their scene truth files
matched fresh-JVM replay bytes after integration. [Exact comparison data and image hashes](https://github.com/donaldsa18/JigsawSolver/blob/a43fb7d0b9602967534a6ebb4075e53548f012c1/docs/experiments/issue47/table-comparison.csv)
are retained with the [original procedural artwork](https://github.com/donaldsa18/JigsawSolver/blob/84de5290f15cd64d715d8ada421346f838e84df6/docs/experiments/issue47/artwork.png).
Publication reports and timestamps are not part of that clean-artifact identity claim.

The new scene-construction regression failed on the original renderer and passed
after implementation. Before main integration, the affected scene suite
(`Scene*Test,SyntheticPuzzleTest`) ran 92 tests: 91 passed and the opt-in
maximum-resolution case was skipped. After integrating main at `4203d42`, the same
scope ran 99 tests: 98 passed and that case was skipped.
An additional artwork-bound regression failed on the old desktop-only estimate;
after fixing it and covering the rounding boundary, the final focused scope
(`SceneTableTest,SceneManufacturerTest,SyntheticPuzzleTest#sceneRecordsPhysicalTableConstructionAndPreservesReplay`)
passed all 10 tests. Library `verify` passed Spotless, Error Prone compilation,
PMD/CPD, SpotBugs and packaging after the fix. PMD emitted an auxiliary-classpath
warning on the local JDK; no analyzer violations were reported.
A full repository test-suite result is not claimed.

To reproduce a displayed scene after packaging:

```powershell
$jar = 'solver-cli\target\solver-cli.jar'
java -jar $jar generate scene table-42 -image docs\experiments\issue47\artwork.png -pieces 36 -completion 50 -cut classic -seed 42 -megapixels 0.6
```

Repeat with seeds 0 and 3 for the other constructions. This command also runs normal
annotation; inspect the generated scene and `tableModel` in its synthetic scene truth.
The final full-reactor package and native CLI checks passed. The packaged CLI
smoke run for seed 42 completed, produced the exact comparison photo bytes and
reported 18 loose-piece candidates for the 18 actual loose pieces; this is one
fixture, not an accuracy study. All three photo/truth pairs also remained byte-identical
in fresh JVMs after the artwork-bound fix.
The reference models and images do not establish improved real-photo segmentation,
solver accuracy, or photorealism.

### Catalogue expansion after PR #52

The follow-up adds three generic constructions. After integrating main's removal
of the metal-leg desk and its expanded dining sizes, the catalogue has five
styles/twelve sizes:

- [IKEA NORDVIKEN](https://www.ikea.com/gb/en/p/nordviken-extendable-table-black-20368714/)
  anchors the farmhouse footprint at 152 × 95 cm or an extended 223 × 95 cm,
  both 75 cm high. Chunky straight wooden legs and a deep apron distinguish it
  from the rounded, splayed-leg dining model. The extension is a static size
  candidate, not an animated mechanism.
- [IKEA HEMNES desk](https://www.ikea.com/th/en/p/hemnes-desk-white-stain-light-brown-90535045/)
  supplies the 155 × 65 × 74 cm solid-wood writing-desk proportions. The generic
  model uses lightly tapered, unsplayed wooden legs and an apron instead of the
  removed desktop's round metal supports.
- [IKEA HEMNES console](https://www.ikea.com.tr/en/product/hemnes-brown-157x40x74-cm-console-50282139)
  supplies the narrow 157 × 40 × 74 cm proportions. Square wooden legs, an apron
  and one low shelf suggest a console without reproducing its storage compartments.

Published overall dimensions anchor these models; leg geometry, aprons, shelf
height, corner radius and top thickness remain explicit modeling assumptions.
The 2 cm-thick apron rails join the inside of leg tops and share the existing
projected-prism renderer, lighting and native-resource cleanup. Coffee and dining
styles retain their physical models, including a zero apron height. Main's six
dining footprints, including the 200 × 80 cm fallback, remain available.
No furniture photographs, logos or imported meshes are added.

All five styles enter the same seeded preference shuffle. Expanding that set
intentionally changes seed-to-table choices, scene geometry and photo bytes;
replay is guaranteed only for fixed generator/native versions and inputs.
Clean puzzle generation and normal annotation/solve algorithms are unchanged.
The shared smallest-rounded-table artwork bound still includes the 90 cm coffee
table. Narrow consoles may fail packing for larger boards and MUST fall back,
not resize the puzzle; the static extended farmhouse provides additional capacity.
Packing failure now names the available catalogue rather than incorrectly
claiming that 200 × 80 cm is the only largest table.

Drawers, console compartment dividers, moving extensions and round/oval tops
remain deferred. Their omission is deliberate: these are simple procedural
constructions using the existing rectangular packing region, not product replicas.
The high-angle camera can hide aprons, shelves and far legs; the examples do not
establish photorealism or detector/solver accuracy.

#### Expanded-catalogue evidence before main integration

The paired baseline is `cc76466`, containing merged PR #52. The new examples use
the existing original procedural artwork, 6 × 6 classic pieces, 50% completion
and 0.6 MP output. These are actual renders, not mockups. They describe candidate
`6b73ed3`, before main's metal-leg desk removal and dining-size expansion; those
upstream changes intentionally alter some selected styles, dimensions and photos.

See [follow-up PR #57](https://github.com/donaldsa18/JigsawSolver/pull/57) for the
validation summary. Comparison reports and original procedural artwork are retained
locally outside the source tree, preserving main's experiment-folder cleanup.
Attachment upload was deferred at the user's request.

| Seed | Construction | Width × depth × height (cm) |
| --- | --- | --- |
| 0 | Metal-leg desk | 120 × 60 × 73 |
| 1 | Coffee table | 90 × 55 × 45 |
| 4 | Dining table | 140 × 78 × 74 |
| 3 | Farmhouse table | 152 × 95 × 75 |
| 11 | Wooden writing desk | 155 × 65 × 74 |
| 2 | Console table | 157 × 40 × 74 |

The wider matrix covers 25 cases: these six seeds at 3 × 3/0%, 6 × 6/50% and
12 × 12/90%; touching and clustered 6 × 6/50% cases for each new style; and a
20 × 65/90% white puzzle. Small/larger/alternate-arrangement cases use 0.1 MP;
the six examples use 0.6 MP. Every candidate scene and truth file matched
fresh-JVM replay bytes with native RNG states 1 and 987. All 734 non-scene run
files matched baseline bytes, excluding publication reports/timestamps.
Board, reference and piece polygon vertices stayed inside the table plane,
allowing one plane pixel for rasterized boundaries.
Exact per-case data and photo hashes are retained in the local reports. The console
correctly falls back to a farmhouse for the 12 × 12
board; the wide 1,300-piece case advances to the 223 cm farmhouse candidate.
These synthetic checks do not measure annotation or solve accuracy.

The catalogue regression failed with only the original three styles. A second
regression failed when apron dimensions existed but no apron pixels were drawn;
all seven construction tests passed after rendering the rails. The initial
102-case affected run had 100 passes, one opt-in skip and one failed physical-size
assertion: it measured OpenCV's inclusive pixel bounds rather than geometric
table-plane extents. The assertion now checks the exact rounded width/depth
against coordinate differences, not a larger tolerance. The final focused
`Scene*Test,SyntheticPuzzleTest#sceneRecordsPhysicalTableConstructionAndPreservesReplay`
scope passed all 67 tests. No full repository test-suite result is claimed.
Library `verify` also passed Spotless, Error Prone compilation, PMD/CPD, SpotBugs
and packaging; PMD retained its local JDK auxiliary-classpath warning, with no
reported analyzer violations. Full-reactor package/native CLI checks passed.
The actual seed-2 console CLI run produced the same scene PNG and truth bytes as
the comparison and detected 17 candidates for 18 loose pieces. This single
known-region fixture is a smoke test, not evidence of improved annotation accuracy.

To exercise the expanded catalogue after packaging, supply your own image.
The historical example seeds were 3, 11 and 2; integrating main changes their
selected constructions, so inspect the generated `tableModel`:

```powershell
java -jar solver-cli\target\solver-cli.jar generate scene farmhouse-3 -image artwork.png -pieces 36 -completion 50 -cut classic -seed 3 -megapixels 0.6
```

#### PR #57 merge-conflict resolution

Integrated main at `20229e7`, preserving its metal-leg desk removal, all six wooden
dining footprints, generated/detected project layout, distance-splitter fixes and
experiment-folder cleanup. The merged catalogue contains five styles/twelve sizes.
Catalogue types, model signatures, regression tests and documentation were resolved
together without restoring the removed style or report assets.

Post-merge library `verify` passed all 71 tests in
`Scene*Test,SyntheticPuzzleTest#sceneRecordsPhysicalTableConstructionAndPreservesReplay,AnnotationPipelineEvaluationTest`,
including the upstream touching-piece splitter regression. Spotless, Error Prone,
PMD/CPD and SpotBugs passed; full-reactor packaging and packaged-CLI checks passed.
The local build retained PMD's JDK auxiliary-classpath warning and JaCoCo warnings
about stale execution data from earlier builds; no coverage result or full-suite
pass is claimed.

### Coffee and dining follow-up after PR #57

Remove the narrow 157 × 40 cm console at the user's request. Add two coffee-table
and two dining-table constructions, yielding eight styles/seventeen size candidates.
The existing coffee, splayed dining, farmhouse and writing-desk constructions remain,
including the 200 × 80 cm wooden dining fallback.

| Generic construction | Manufacturer reference | Published footprint × height (cm) |
| --- | --- | --- |
| Slatted coffee | [IKEA LISTERBY](https://www.ikea.com/gb/en/p/listerby-coffee-table-dark-brown-beech-veneer-90562246/) | 140 × 60 × 37 |
| Pine coffee | [IKEA HAVSTA](https://www.ikea.com.cy/en/products/havsta-coffee-table/00414203/) | 100 × 75 × 48 |
| Trestle dining | [IKEA SKOGSTA small](https://www.ikea.com/qa/en/p/skogsta-table-acacia-black-00452643/) and [large](https://www.ikea.com/bh/en/p/skogsta-dining-table-acacia-black-70419264/) | 160 × 81 × 74 or 235 × 100 × 74 |
| Traditional dining | [IKEA INGATORP](https://www.ikea.com/jo/en/p/ingatorp-extendable-table-black-90222407/) | 155 × 87 × 74 or static extended 215 × 87 × 74 |

LISTERBY's solid-wood slatted shelf motivates twelve separated planks; HAVSTA's
solid-pine construction and high-edged shelf motivate an apron and raised shelf
rails. SKOGSTA's dark wooden trestle underframe motivates depthwise A-shaped
supports with floor crossbars, upper cross-ties and a longitudinal stretcher.
INGATORP's solid-wood underframe motivates a dark traditional apron frame.

Only published footprints and overall heights are manufacturer dimensions.
Leg widths, insets, taper/splay, top thickness, corners, rail sizes and elevations
are explicit procedural modeling assumptions, listed in the scene size guidelines.
The slatted shelf occupies 70% of each bay. Trestle feet spread only across depth;
the cross-ties attach the stretcher to both A-shaped supports rather than leaving
it floating. Floor crossbars are 4 cm high; upper ties and the stretcher span
25–31 cm above the floor. Rendering, camera framing and contact geometry reuse
the same leg and foot points.

These are generic rectangular constructions, not product replicas. LISTERBY's
rounded legs and INGATORP's turned-leg detail are approximated by prisms; tabletop
textures remain seed-selected and need not match the reference finish. Extension
sizes are static, not mechanisms. Horizontal trestle beams do not have separate
floor-shadow footprints; contact shading still uses the four feet. High-angle
views can hide shelves, ties and far legs. Round/oval tabletops, moving extensions,
chairs and calibrated materials remain deferred. No manufacturer photos, logos,
meshes or new dependencies are bundled.

The catalogue changes intentionally alter historical seed-to-style mappings,
scene photos and scene truth. The removed console is absent from new candidate
selection; old scene files are retained, not rewritten. Clean puzzle generation
and annotation/solve algorithms are unchanged. Replay requires fixed generator,
native library, options and input files. At the user's subsequent request, the
final comparison pictures and CSV are committed under
`docs/experiments/issue47-coffee-dining`; full generated datasets and scratch
comparison tools remain outside the source tree. Earlier deleted experiments
are not restored.

#### Follow-up validation and examples

Compared against merged main `2cd680e` using the same procedural artwork
(SHA-256 `f101122b30b15e44e49d787d254dfc0d6e18a9aea091937cc8651d68df4e2fba`).
The 25-case matrix covers an example of each retained construction; each new
construction at 9 pieces/0%, 36 pieces/50% and 144 pieces/90%; touching and
clustered 36-piece layouts; and a white 1,300-piece/90% wide-table case.
Example photos use 0.6 MP; other cases use 0.1 MP. Cuts are classic throughout.

- All 760 non-scene generated run files are byte-identical to baseline, with
  matching complete run-file inventories. Root publication reports and their
  timestamps are outside this comparison.
- All 25 candidate scene PNGs and scene truth files replay byte-for-byte in a
  fresh JVM with OpenCV RNG seed 987 rather than 1.
- All recorded board, reference and piece polygons remain within the table
  plane, allowing one pixel for boundary rounding.
- Every example selects its intended construction; none selects the removed
  console. The wide puzzle advances to the 235 × 100 cm trestle top.
- Test-first catalogue/rendering regressions failed before implementation.
  A further failing pixel regression exposed a floating trestle stretcher;
  adding upper cross-ties fixed it without changing existing frame geometry.

Final affected library `verify` passed 73 tests, zero failures/errors/skips,
Spotless, Error Prone, PMD/CPD and SpotBugs. Full-reactor packaging and the
packaged-CLI check passed. PMD retained its auxiliary-classpath/JDK warning;
small artwork fixtures also emit their expected resolution warning.
No full-suite, annotation-accuracy, performance or photorealism claim is made.
Scene photos and truth intentionally change with the new catalogue; clean
puzzle equivalence is not a promise that downstream detections on changed
photos will be identical.

![Same-seed baseline and new construction scenes](https://github.com/donaldsa18/JigsawSolver/blob/bec02804de1f38a627cd24a2e84ef4b8123d2144/docs/experiments/issue47-coffee-dining/coffee-dining-comparison.png)

[All eight construction examples](https://github.com/donaldsa18/JigsawSolver/blob/bec02804de1f38a627cd24a2e84ef4b8123d2144/docs/experiments/issue47-coffee-dining/coffee-dining-catalogue.png),
[underframe-only diagnostics](https://github.com/donaldsa18/JigsawSolver/blob/bec02804de1f38a627cd24a2e84ef4b8123d2144/docs/experiments/issue47-coffee-dining/coffee-dining-underframes.png)
and [exact 25-case results](https://github.com/donaldsa18/JigsawSolver/blob/bec02804de1f38a627cd24a2e84ef4b8123d2144/docs/experiments/issue47-coffee-dining/coffee-dining-validation.csv)
are included for review. Diagnostic views omit the tabletop to expose shelves,
rails and ties hidden in the real high-angle scene; they use the production
frame renderer, not another proposed scene renderer.

Reproduce representative scenes with your own image after packaging:

```powershell
foreach ($seed in 0, 3, -1, -4) {
    java -jar solver-cli\target\solver-cli.jar generate scene "coffee-dining-$seed" -image artwork.png -pieces 36 -completion 50 -cut classic -seed $seed -megapixels 0.6
}
mvn -B -pl solver-lib "-Dtest=Scene*Test,SyntheticPuzzleTest#sceneRecordsPhysicalTableConstructionAndPreservesReplay,AnnotationPipelineEvaluationTest" "-Djacoco.append=false" verify
mvn -B -DskipTests package
```

Those seeds select slatted coffee, pine coffee, trestle dining and traditional
dining respectively for this example. Different puzzle sizes can require a
different fitting construction. Keep issue #47 open for additional options.

### Open-storage, square coffee and oak dining follow-up after PR #66

Add three more constructions from merged main `21a0394`, yielding eleven styles
and twenty size candidates. All eight previous constructions and sizes remain;
the removed narrow console and metal-leg desk remain excluded.

| Generic construction | Official manufacturer reference | Published footprint × height (cm) |
| --- | --- | --- |
| Open-storage panel coffee | [IKEA HOLMERUD](https://www.ikea.com/ph/en/p/holmerud-coffee-table-oak-effect-20530094/) | 90 × 55 × 40; 7 cm clearance underneath |
| Square coffee | [IKEA HEMNES](https://www.ikea.com/ma/en/p/hemnes-coffee-table-white-stain-light-brown-30413495/) | 90 × 90 × 46 |
| Oak end-frame dining | [IKEA MÖRBYLÅNGA](https://www.ikea.com/ph/en/p/moerbylanga-table-oak-veneer-brown-stained-80365802/) | 220 × 100 × 74 |

HOLMERUD's documented side panels, partition, bottom panel and open storage motivate
two end walls and a centre divider instead of another four-post coffee table.
The bottom shelf is 3 cm thick with its top 10 cm above the floor, leaving the
published 7 cm clearance below it. HEMNES motivates a square solid-pine-inspired
apron/shelf frame; MÖRBYLÅNGA's oak underframe/cross rail motivates broad, straight
end-frame legs with connecting beams, distinct from SKOGSTA-inspired splayed trestles.

Only footprint, overall height and HOLMERUD's clearance are manufacturer measurements.
Panel thickness, insets, shelf elevations, leg widths, beam placement and top thickness
are procedural assumptions. The oak model reuses the existing crossbar/cross-tie/
stretcher geometry; this is not a claim that the detailed product joinery is replicated.
All new geometry uses the existing prism renderer. Framing and contact samples share
support positions; panel walls and horizontal beams do not add continuous floor-shadow
footprints. High-angle complete scenes can hide shelves and partitions, so separate
underframe diagnostics explicitly omit the tabletop.

The catalogue changes historical seed-to-style choices and scene packing intentionally.
The separate puzzle RNG, clean puzzle generation and annotation/solve algorithms remain
unchanged. The smallest supported width remains 90 cm, preserving artwork sizing.
No product photos, logos, meshes or new dependencies are added. Finishes remain
seed-selected generic textures, not manufacturer-matched materials.

#### Panel/square follow-up evidence

Compared the three additions against `21a0394` using the same original procedural
artwork and classic cuts. Sixteen cases cover each new construction at 9 pieces/0%,
36 pieces/50% and 144 pieces/90%, touching and clustered 36-piece layouts, and
a white 1,300-piece/90% wide-table case. Representative photos use 0.6 MP; other
cases use 0.1 MP.

- All 521 non-scene run files match baseline bytes, with identical complete
  run-file inventories. Root publication reports/timestamps are excluded.
- All 16 scene PNGs and truth files replay byte-for-byte in a fresh JVM with
  OpenCV RNG seed 987 rather than 1.
- All board, reference and piece polygons fit inside the tabletop, allowing
  one pixel for rounding. All examples select the intended new construction;
  none selects the removed console. The wide case selects the 220 × 100 cm oak model.
- Catalogue, apron and distinct-frame regressions fail before implementation
  and pass after it; frame comparisons use identical dimensions and palettes
  to distinguish real geometry from a color-only change.

![Same-seed panel, square and oak before/after scenes](https://github.com/donaldsa18/JigsawSolver/blob/bf1f40cc8be0081a379bb06eb88e226615f68e2c/docs/experiments/issue47-panel-square/panel-square-comparison.png)

[New scene examples](https://github.com/donaldsa18/JigsawSolver/blob/bf1f40cc8be0081a379bb06eb88e226615f68e2c/docs/experiments/issue47-panel-square/panel-square-examples.png),
[underframe-only diagnostic views](https://github.com/donaldsa18/JigsawSolver/blob/bf1f40cc8be0081a379bb06eb88e226615f68e2c/docs/experiments/issue47-panel-square/panel-square-underframes.png)
and [exact 16-case CSV](https://github.com/donaldsa18/JigsawSolver/blob/bf1f40cc8be0081a379bb06eb88e226615f68e2c/docs/experiments/issue47-panel-square/panel-square-validation.csv)
are committed for review. The diagnostics omit the tabletop and are not complete
scene proposals. Scene photos/truth intentionally change; clean-file equivalence
does not promise identical downstream detections on different photos.

Reproduce the three representative scenes with your own artwork:

```powershell
foreach ($seed in 0, 10, 1) {
    java -jar solver-cli\target\solver-cli.jar generate scene "panel-square-$seed" -image artwork.png -pieces 36 -completion 50 -cut classic -seed $seed -megapixels 0.6 -no-board-pieces -board-annotation-algorithm none
}
```

Those seeds select panel coffee, square coffee and oak end-frame dining respectively
for this fixture; different puzzle sizes may need a different fitting construction.
No annotation-accuracy, performance, calibrated-photorealism or full-suite claim is made.
Keep issue #47 open for further table options.

The affected scene suite passed 75 tests with zero failures/errors/skips. Static
analysis initially caught duplicate palette switch branches; grouping the identical
branches preserves the pixels. The final ten frame tests and library Spotless,
Error Prone, PMD/CPD and SpotBugs gates passed after that correction.

Full-reactor packaging also exposed an inherited integration error: annotation-search
still constructed the old four-argument `GenerateArguments` after artwork-provider
support added a fifth field. Forward the parsed provider, as annotation-suite already
does, and update its two offline downloader mocks to the current signature/result
type. Existing failure-path regressions now also check explicit Met and default
Rijksmuseum forwarding. This repair is required to build the CLI on merged main;
it does not change table geometry or clean puzzle generation.

After the repair, all 13 targeted CLI tests passed (annotation-search and evaluation
parsing), with zero failures/errors/skips. Reactor formatting, Error Prone, PMD/CPD
and SpotBugs passed; full-reactor packaging and the packaged-CLI check passed.
PMD retained its JDK auxiliary-classpath warning, and shading reported its existing
module/resource overlaps. No checks or analyzer rules were disabled.

```powershell
mvn -B -pl solver-lib "-Dtest=Scene*Test,SyntheticPuzzleTest#sceneRecordsPhysicalTableConstructionAndPreservesReplay,AnnotationPipelineEvaluationTest" "-Djacoco.append=false" verify
mvn -B -pl solver-lib "-Dtest=SceneTableTest" "-Djacoco.append=false" verify
mvn -B -pl solver-cli -am "-Dtest=AnnotationSearchEvaluationTest,EvaluateCommandTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Djacoco.append=false" verify
mvn -B -DskipTests package
```

## 14. Issue #50: Versioning

Releases are annotated `vMAJOR.MINOR.PATCH` Git tags on commits in `main`,
following [Semantic Versioning](https://semver.org/).

- The project stays at `0.y.z` while the CLI, file formats and library API are
  experimental. A minor release adds features or breaks compatibility; a patch
  release only fixes bugs.
- `main` carries the next minor version as `-SNAPSHOT` in the Maven POMs. To
  release, set the release version, tag that commit, then move to the next
  snapshot (`mvn versions:set -DnewVersion=<version> -DgenerateBackupPoms=false`).
  Pushed tags are never moved or deleted.
- Packaged JARs are named `solver-cli.jar` and `solver-lib.jar`, so documented
  commands do not change with each release. `--version` reports the version from
  the nearest Git tag; run reports record the POM version and Git commit.

### Historical tags

`v0.1.0` to `v0.15.0` were added afterwards to feature milestones in the history.
Their POMs all read `0.1.0-SNAPSHOT`, so the tag, not the POM, identifies them.
They are dated to the tagged commit and were not individually rebuilt or tested.
Milestones were chosen over one tag per pull request to keep each version meaningful.

| Tag | Commit | Milestone |
|---|---|---|
| `v0.1.0` | `63a3770` | Annotate, solve and help CLI |
| `v0.2.0` | `56da108` | Color correction, board cleanup, animation, GrabCut |
| `v0.3.0` | `cb18a6f` | Reusable `solver-lib` module |
| `v0.4.0` | `dfd06a9` | Synthetic puzzle generation |
| `v0.5.0` | `b6532d3` | Optional reference image, Zolver |
| `v0.6.0` | `4e1c5ff` | PuzzleSolver port, cut styles, evaluation |
| `v0.7.0` | `ef686cf` | Desk scenes, breaking CLI change |
| `v0.8.0` | `549bc31` | Best-buddy default, missing and extra pieces |
| `v0.9.0` | `ed981c9` | Annotation algorithm selection, quality gates |
| `v0.10.0` | `a4f6959` | Photorealism, touching-piece evaluation |
| `v0.11.0` | `8a37bdf` | Pull requests #14 to #29 |
| `v0.12.0` | `4f53003` | Pull requests #32 to #46 |
| `v0.13.0` | `4203d42` | Brand boxes (#48), corner auto-fix (#49) |
| `v0.14.0` | `2079132` | Realistic tables (#52), touching-piece split (#53) |
| `v0.15.0` | `422d890` | Unified project layout (#54) |
