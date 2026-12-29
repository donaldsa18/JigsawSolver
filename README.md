# Jigsaw Solver

A Java 17+ project with a pure-Java matching core and an OpenCV-backed Windows command-line prototype. The core is kept free of OpenCV native dependencies so an Android app can reuse its models and ranking logic.

See [SOLVER_SPEC.md](SOLVER_SPEC.md) for the target product workflow, requirements, processing pipeline, validation plan, and GitHub prior art.

## Build

Install a JDK and Maven, then run:

```powershell
mvn test
mvn package
```

The CLI is packaged as `solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar`.

From Windows, `make.bat` builds the packaged CLI without running tests, and `test.bat` runs a clean, headless build, all tests, and JaCoCo coverage reports.

## Extract reference candidates

When a photo contains the puzzle artwork, generate perspective-corrected quadrilateral candidates and a numbered review image:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar extract-reference path\to\photo.jpg
```

The default output folder is `jigsaw-output`. Review `reference-candidates.jpg` and the generated `reference-candidate-*.jpg` files before choosing a reference image. Candidate confidence describes rectangle geometry only; it does not identify which rectangle contains the puzzle artwork.

## Analyze and rank matches

With no reference argument, the CLI opens a file chooser so you can select the reference image:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar analyze path\to\progress.jpg
```

To use the highest-ranked automatically extracted candidate instead, pass `auto`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar analyze path\to\progress.jpg auto
```

An explicit reference image overrides automatic extraction:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar analyze path\to\progress.jpg path\to\reference.jpg
```

The command writes `guidance-preview.jpg` and `matches.json`. Suggestions are ordered by feature-match confidence, and the preview draws a line between each suggested loose piece and its location in the reference image. Pieces without enough matching image features are left unsuggested instead of receiving guessed positions. A future app can offer web search as another way to replace the selected reference image; that integration is intentionally not part of this CLI milestone.

`analyze` is a one-shot path that detects pieces directly from a photo. To reuse the saved piece detections from `annotate`, use `solve` instead.

Automatic reference candidates are ranked by rectangle geometry only, not by whether they contain puzzle artwork. If the automatic crop is wrong, select regions manually:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar analyze path\to\progress.jpg manual
```

The CLI opens two resizable selection windows. Drag a rectangle around the reference artwork, then drag a rough box around the partly assembled board and adjust its four corner handles to the board edges. The solver uses the reference crop for matching, perspective-corrects the board crop, and excludes the board polygon from loose-piece detection. It writes `reference-manual.jpg`, `board-region.jpg`, `loose-pieces-excluding-board.jpg` (the full photo with the board area masked), and `manual-regions.jpg` to show the selected regions. The outside-board image can still contain non-piece surroundings; review the crops and annotated photo before relying on results.

## Inspect automatic piece candidates

To create an initial machine-readable example from a photo, run:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations
```

To rerun detection without opening selection windows or changing the saved coordinates, add `-silent`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar annotate path\to\progress.jpg jigsaw-annotations -silent
```

Silent mode requires an existing `annotations.json` for the same photo and dimensions. It reuses the saved reference, board, and loose-piece regions, then regenerates the detection results and previews.

The first window asks you to draw a rough box around the reference artwork, then move its four numbered corner handles onto the artwork's corners. The crop is perspective-corrected. Then mark the board with a rough rectangle and move its four numbered corner handles onto the board corners. **Auto-fix corners** can snap the board edges toward nearby image gradients; inspect the proposal, undo it, or drag the handles before submitting. This is a best-effort estimate, not a guarantee. In the next window, mark a four-corner region containing all loose pieces, including pieces resting on the board, leaving some margin around them. Existing reference, board, and loose-area selections from `annotations.json` are loaded when the folder belongs to the same photo and dimensions, so you can adjust rather than redraw them. Detection runs separately outside and inside the board, using the outside estimate of typical piece size to filter the board pass. This also lets the review window show the actual board pixels instead of a gray masked area.

The output folder contains `annotations.json` with the four reference-artwork corners (and a bounding box for compatibility), board and loose-region coordinates, estimated piece size, detected source/rectified polygons and bounds, and each cutout’s filename and canonical rotation; `reference-image.jpg` is the perspective-corrected artwork crop; `annotations-preview.jpg` overlays the regions and detected polygons with thin, unlabeled outlines; `board-region.jpg` is the perspective-corrected board; `board-region-background-removed.png` is a best-effort GrabCut preview seeded from a context band outside the selected board corners and Lab colors similar to its table samples, with isolated foreground components smaller than about one estimated piece removed; `board-gap-outline.png` preserves that RGBA foreground mask, keeps connected gaps transparent, and draws only their smoothed outer contours without inventing internal seams; `board-piece-traces.jpg` and `board-piece-traces.json` contain experimental watershed traces of likely occupied piece regions plus connected internal gaps in board coordinates; `loose-pieces-rectified.jpg` shows the selected workspace, including the board; `loose-pieces-excluding-board.jpg` is a downscaled preview of the selected region in the original photo with the board masked; and `loose-pieces-background-removed.png` contains traced, smoothed piece silhouettes with transparency. Traces and gaps are not merged into loose-piece candidates and remain incomplete and noisy; watershed and background removal can split artwork details or miss real seams, so review them rather than treating them as confirmed piece boundaries. Small disconnected solved groups may also be removed if they fall below the isolated-component size threshold. Each resulting piece candidate gets its own antialiased, transparent, silhouette-oriented image under `pieces\piece-####.png`; when size and shape cues suggest a merged candidate, an OpenCV watershed pass attempts to split it into separately annotated pieces (with `-part-##` suffixes). The canonical angle aligns the piece’s principal silhouette axis; a symmetric piece may still have 180-degree ambiguity. Older annotation files containing only a reference rectangle are still loaded and converted to four initial corners. Board-area candidates can include seams from already assembled pieces, so review and reject false proposals. Segmentation and piece detection remain best-effort: similar colors, shadows, glare, merged pieces, or poor region selections can cause misses or false detections.

To solve from those saved candidates instead of detecting the photo again:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar solve jigsaw-annotations
```

By default, `solve` uses that folder’s `reference-image.jpg`; pass a different reference-image path or `choose` to select another. It loads `annotations.json`, the rectified workspace, and the canonical piece cutouts, then writes `matches.json` and `guidance-preview.jpg` back into the annotation folder. `matches.json` keeps printed-face image matches in `suggestions` and includes the rank-1 shape-based candidate for each detected slot in `boardSlotSuggestions`; this still provides candidates when loose pieces do not yield enough artwork features. When board traces are present, `board-slot-matches.json` and `board-slot-matches.jpg` show all piece/gap rankings. The preview draws each candidate silhouette in magenta against the detected gap in cyan; it is a visual comparison, not a confirmed placement. Rankings use silhouette overlap, spill outside the gap, free-angle rotation, and reference-artwork color after feature-based board/reference alignment. Slot candidates are experimental, may reuse the same piece, and are not confirmed placements; score margins are not calibrated probabilities. If the images cannot be aligned, color is marked unavailable and the report says so. This is not yet a complete global solver. Older annotation files without individual cutouts can still be matched from their saved polygons and rectified workspace.

To compare experimental ways to derive individual openings from the saved background-removed board mask, run:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar experiment-slots jigsaw-annotations
```

By default this runs all methods and writes `slot-experiment-comparison.jpg`, per-method previews, and a JSON report. To run one method in isolation, pass `--algorithm`:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar experiment-slots jigsaw-annotations --algorithm hybrid
```

Available names are `all`, `connected`, `grid`, `piece-mask`, and `hybrid`. A single-method run writes its method preview and `slot-experiment-selected.jpg`; `solve` is unchanged.

The comparison covers current connected components, a grid-cell baseline, direct piece-mask fits, and the hybrid preview. Distance-transform and board-gradient watershed prototypes were evaluated but removed from the selector because their sample previews were fragmented/noisy and did not outperform the grid baseline. The hybrid replaces a grid outline, or adds a candidate if the grid missed it, only when a strong piece-mask fit occurs in a connected void no larger than about 1.35 estimated cells. These are isolated diagnostics, not validated slot detections; `solve` does not use them, and the reference image is not used to find slots.

Related solvers cover different parts of the problem: [puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) emphasizes scanned piece silhouettes, edge compatibility, artwork matching, and user confirmation; [Alya0's solver](https://github.com/Alya0/Jigsaw-Puzzle-Solver) uses contours, edge types, and optional SIFT hints. These systems solve piece matching/assembly and do not directly establish boundaries between adjacent empty board slots.

## Review candidates and measure detection

To turn the automatic outlines into a manually reviewed set, open the saved annotation folder:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar label-pieces jigsaw-annotations
```

Automatic outlines start yellow (pending). Left-click an outline to confirm it in green; right-click to reject/remove it. To add a missed piece, either click near its center or drag a rectangle around it; the boundary proposer uses the click/rectangle as a seed and estimates the piece polygon with OpenCV. This also works for pieces resting on the puzzle board. Use **Edit outlines** to select an outline and drag its vertices; **Show removed** displays rejected outlines in red so they can be restored; **Undo** reverses the last change. If a candidate is a real piece but its border is inaccurate, edit and confirm it rather than rejecting and re-adding it; rejected proposals count as false positives. The review is saved to `ground-truth.json` and can be reopened to continue.

After resolving every yellow outline and adding every visible missed piece, calculate object-detection counts:

```powershell
java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar evaluate-labels jigsaw-annotations
```

The report is written to `ground-truth-metrics.json`. Confirmed automatic candidates count as true positives, rejected automatic candidates as false positives, and confirmed manually added pieces as false negatives. Thus recall is meaningful only if the entire visible region was reviewed and every missed piece was added. These are object-level precision/recall counts; they do not measure pixel-level border accuracy. Existing labels are kept separately from `annotations.json`, which remains the untouched machine output.

Run `java -jar solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar help` for concise descriptions of every command. `extract-reference`, `label-pieces`, and `evaluate-labels` support review and evaluation; they are not required by the `annotate` → `solve` workflow.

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
