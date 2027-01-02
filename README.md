# Jigsaw Solver

A Java 17+ project for detecting jigsaw pieces in photos and suggesting puzzle
assemblies. It includes a reusable OpenCV-backed library and a desktop command-line
client.

**This is an experimental prototype.** Review detected outlines and suggested
placements; they are not confirmed matches.

## Requirements

- JDK 17 or newer and Maven.
- A desktop session for interactive photo-region selection. Windows is the primary
  CLI environment.
- An MP4-capable OpenCV video backend for the default animation, or use `-gif`.

The packaged CLI supplies its OpenCV Java binding and native loader.

## Build and test

From the repository root:

```powershell
mvn clean verify
```

This builds the CLI, runs tests and quality checks, and generates coverage reports.
Pull requests must keep each module at 80% line and 70% branch coverage, and cover 90% of changed lines.
The executable is `solver-cli\target\solver-cli.jar`.
To format Java sources, run `mvn spotless:apply`.

For small edits on Windows, use explicit test selectors for quick feedback:

```powershell
.\validate.ps1 -Module solver-lib -Tests 'PuzzlePieceTest'
.\validate.ps1 -Module solver-cli -Tests 'DesktopRegionSelectorTest'
.\validate.ps1 -Mode full
```

Quick mode checks formatting, compiles with Error Prone and runs selected tests; it fails if none
execute. It does **not** run PMD/CPD, SpotBugs, packaging or coverage reports/gates. Use full mode
(`mvn clean verify`) before merge; CI still enforces coverage thresholds. Add `-Offline` only when
dependencies are already available. See [validation decisions and measurements](REQUIREMENTS.md#local-validation-speed-130).

### Container verification

CI uses a prebuilt Linux x86-64 image from
`ghcr.io/donaldsa18/jigsawsolver-ci`, pinned by digest in the CI workflow.
To build the same environment locally and verify a mounted checkout:

```powershell
docker build -t jigsaw-ci .
docker run --rm --mount "type=bind,source=$($PWD.Path),target=/workspace" jigsaw-ci
```

The image builds OpenCV 4.9.0 with FFmpeg and checks MP4 encoding and decoding.
Its private Maven repository contains a replacement Linux native binary; do not
mount another Maven repository over `/opt/maven-repository`. Container-built CLI
JARs include that binary and require compatible Linux FFmpeg runtime libraries.
This is a headless verification image, not a portable desktop distribution.
Use a normal clone: a Windows Git worktree's `.git` pointer is not valid inside
the Linux container unless its referenced Git directories are also mounted.
Shell scripts must use LF line endings; use a fresh checkout if an existing
Windows checkout still has CRLF shell scripts.
Windows bind mounts can be slow; use a Linux-local checkout or Docker volume
for performance comparisons.
See [DESIGN.md](DESIGN.md#container-verification-image) for details.

## Quick start

```powershell
$jar = 'solver-cli\target\solver-cli.jar'
java -jar $jar --version
java -jar $jar path\to\puzzle.jpg
```

Passing an image (or using `solve path\to\puzzle.jpg`) opens the annotation windows, saves a project beside the
photo as `puzzle.jpg.jigsaw`, and then attempts to solve it. If prompted, enter
independently known rows and columns in the board-image orientation, or choose
to use the displayed estimate with a warning that it could be wrong. Solving
can still stop when the grid conflicts with the piece count or other inputs
are unreliable. To annotate and review before solving, use
`annotate path\to\puzzle.jpg puzzle-data` followed by `solve puzzle-data`.

`--version` reports the nearest reachable semantic-version Git tag and, for later
commits, the distance and abbreviated commit ID. Build from a Git checkout with
release tags available.

During annotation:

1. Select the reference artwork, or choose **Skip reference**.
2. Align the four corners with the board itself; keep unobstructed table visible outside its corners.
   If warned about background samples, reselect, retake the photo, or continue with care.
3. Select the loose-piece area, leaving exposed table around the pieces. Shift-click an edge to add points
   for an irregular boundary; drag handles to adjust them, or right-click a handle to remove it.
4. Enter the approximate piece count, such as the number on the box, or choose **I don't know**.

When a full reference-box footprint is selected and no count is saved, local OCR tries to read the
advertised piece count before the count prompt. Review or correct its unverified suggestion, or choose
unknown. No image is uploaded. If OCR fails, the prompt explains the failure and manual entry remains available.

The loose-piece area may be separate from the board; both appear in the rectified workspace.
When an approximate count is supplied, the app considers nearby totals, board proportions,
and visible seams. Otherwise it estimates the grid from the image. Either estimate can be
wrong, especially when seams are obscured or pieces are not square.

For reference selection, **Auto-fix corners** optionally snaps a user-drawn rough
quadrilateral toward nearby image edges. Review or adjust the suggestion before
submitting; this does not automatically detect or choose the reference region.

Review the generated preview, piece cutouts, and any suggestions. Use the
separate annotation command if you want to inspect them before solving.
Annotation skips a piece candidate that is too large to cut out and warns about
it. If it was a real piece, it is missing from the results; review the selected
area and try a smaller loose-piece region.

For photo-inferred grids, pass independently confirmed board-image dimensions as
`-grid <rows>x<columns>`; optionally add
`-puzzle-pieces <count>` to check an independently confirmed exact total, not a box estimate.
For image input, the exact count guides annotation, and different supplied grid dimensions
retrace the board using the saved selections. When solving a project or dataset instead,
the dimensions only check the saved grid. Neither option determines hidden occupancy.
When solving an image interactively, you can instead explicitly use the unverified estimate;
this may produce incorrect results. Reannotate to apply improvements to an existing photo.

### Common options

| Option | Use |
| --- | --- |
| `annotate ... -silent` | Reuse saved selections for the same photo and dimensions. |
| `annotate ... -force` or `solve ... -force` | Reprocess instead of reusing cached results. |
| `solve ... -gif` | Write a GIF instead of the default MP4 animation. |
| `solve ... -algorithm puzzlesolver` | Select another assembler; the default is `best-buddy`. |
| `solve ... -grid 25x40 -puzzle-pieces 1000` | Check independently known board dimensions and total; use the actual puzzle's dimensions. |

For all commands and options:

```powershell
java -jar $jar help
```

## Generate and evaluate puzzles

Create a small shape-only puzzle without downloading artwork:

```powershell
java -jar $jar generate puzzle demo -white -pieces 36 -seed 42
java -jar $jar solve demo
```

Generate a scene to exercise photo annotation, or evaluate against generated truth:

```powershell
java -jar $jar generate scene scene-demo -white -pieces 36 -seed 42 -megapixels 1
java -jar $jar evaluate puzzle -white -pieces 36 -seed 42 -json
```

Scenes show the artwork on a seeded puzzle brand's box or poster; choose one with
`-manufacturer` and `-reference box|poster`.

Use `-image path\to\artwork.jpg` for local artwork. Without `-white` or `-image`,
generation now uses **Rijksmuseum** public-domain artwork, without an API key.
Use `-artwork-source met` to select the Metropolitan Museum of Art explicitly;
`-artwork-source rijksmuseum` is the default. This option also applies to generated
evaluation inputs and cannot be combined with `-white` or `-image`.
There is no automatic provider fallback, artwork upscaling, or scene-resolution reduction.
Selection checks image-specific public-domain/CC0 rights, native crop dimensions
and IIIF output limits before requesting an exactly sized JPEG. Failures report the
required dimensions and rejection reasons rather than substituting another painting.

Rijksmuseum downloads are cached under
`%USERPROFILE%\.jigsaw-solver\artwork-cache\rijksmuseum-v1`; the same seed, grid,
scale and catalog version reuse checksum-validated image bytes without contacting
the museum. Keep this cache for offline replay. A corrupt cache fails explicitly;
restore the identified entry or remove only that entry to download it again.
Each generated run saves `source-artwork.jpg` and `artwork-source.json`, including
the image license, native dimensions/crop, output dimensions and SHA-256.
The Rijksmuseum JPEG is the requested crop, not the full-resolution museum original.
Rijksmuseum uses a geometric center crop, not automatic frame removal; review
artwork that includes a frame. The explicit Met source retains its existing frame heuristic.

The initial catalog checks 100 paintings with images: 99 have verified image rights,
and 53 support the default 31x33, scale-2 artwork plane (4224x3968).
This non-random sample is not a museum-wide success rate. The captured IIIF limit
is 20,250,000 output pixels: larger requests can still require local artwork,
explicit Met selection, or a deliberately lower scene resolution.
Scenes also download and cache a CC0 table texture. Use `-seed` to repeat a run with
the same options and image inputs.

## Outputs

Each CLI project has a `project.json` marker and up to two datasets:

```text
puzzle-data\
  detected\     Photo annotations, when available
  generated\    Exact generated puzzle and scene, when available
```

Each dataset stores `annotations.json`, `matches.json` after solving, and its own
`runs` and `history` folders. A real-photo project does not create `generated`.
`solve puzzle-data` uses `detected` when available, otherwise `generated`; pass
either dataset folder explicitly to choose it. A scene project without detections
requires an explicit `generated` selection instead of falling back. Scene
projects reject detected results referring to an older generated scene. After
moving a scene project, regenerate or reannotate its scene before solving:
generated scene source paths are absolute. Use a new project folder for older
layouts; existing files are not moved or deleted.

## Limitations

Shadows, glare, similar table/piece colors, touching pieces and inaccurate selections
can cause missed or incorrect detections. Assembly is heuristic and may be partial
or wrong. Synthetic evaluation does not establish real-photo accuracy. Android and
live-camera AR clients are not implemented.

## Documentation

- [Design](DESIGN.md): architecture, library APIs, detailed command behavior,
  artifact formats, rendering, developer tooling and benchmark reproduction.
- [Requirements](REQUIREMENTS.md): product behavior, acceptance criteria, decisions,
  experiment results and rejected approaches.

The Maven modules are `solver-lib` (image processing and assembly) and `solver-cli`
(desktop adapters and commands). Library clients start with `JigsawImageService`;
see the design document for integration details.
