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
The executable is `solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar`.
To format Java sources, run `mvn spotless:apply`.

## Quick start

```powershell
$jar = 'solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar'
java -jar $jar --version
java -jar $jar annotate path\to\puzzle.jpg puzzle-data
java -jar $jar solve puzzle-data
```

`--version` reports the nearest reachable semantic-version Git tag and, for later
commits, the distance and abbreviated commit ID. Build from a Git checkout with
release tags available.

During annotation:

1. Select the reference artwork, or choose **Skip reference**.
2. Adjust the four board corners.
3. Select the loose-piece area, leaving exposed table around the pieces.

For reference selection, **Auto-fix corners** optionally snaps a user-drawn rough
quadrilateral toward nearby image edges. Review or adjust the suggestion before
submitting; this does not automatically detect or choose the reference region.

Inspect the generated preview and piece cutouts before solving.

### Common options

| Option | Use |
| --- | --- |
| `annotate ... -silent` | Reuse saved selections for the same photo and dimensions. |
| `annotate ... -force` or `solve ... -force` | Reprocess instead of reusing cached results. |
| `solve ... -gif` | Write a GIF instead of the default MP4 animation. |
| `solve ... -algorithm puzzlesolver` | Select another assembler; the default is `best-buddy`. |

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
generation downloads public-domain artwork from the Metropolitan Museum of Art.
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
