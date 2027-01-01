# Issue #16: excessive board-background removal

## Selected improvement

The board GrabCut output previously discarded every disconnected component smaller than an entire
estimated piece cell. Its scale also included the expanded table context. This removed legitimate
artwork fragments even when GrabCut had correctly classified them.

Use the transformed board's area to scale the cutoff and retain components at least 1/16 of a cell.
Keep the smaller-speck filter. Do not change color seeding, reference calibration, loose-piece
detection, morphology or public CLI options.

This is **a partial improvement**, not a complete solution to #16. Most missing Garden artwork still
disappears. The issue should remain open for additional segmentation work.

## Actual before/after annotation output

![Before and after on the identical photograph](issue16-before-after.jpg)

| Saved board mask | Precision | Recall | IoU | Boundary F1 |
|---|---:|---:|---:|---:|
| Before | 99.648% | 20.961% | 20.945% | 25.572% |
| After | 99.722% | 30.083% | 30.057% | 25.382% |

The changed mask retains 72,576 additional true-foreground pixels. Loose-piece detections are unchanged
(407 candidates). Both runs use the same saved photograph and selected regions and the normal
annotation pipeline with `-silent -force`; the after run does not receive a truth mask or piece scale.
Reference calibration still rejects this photograph.

## Nine isolated hypotheses

The raw segmentation measurements below use the existing `BOARD_SEGMENTATION` stage with exact
corners and piece scale supplied **only inside evaluation**. These `ORACLE` results are not the
ordinary saved-mask results above. All measurements score pixel masks against the renderer's
placed-piece silhouettes in rectified-board coordinates; boundary tolerance is two pixels.

| Isolated variant | Precision | Recall | IoU | Decision |
|---|---:|---:|---:|---|
| Baseline | 99.670% | 22.600% | 22.583% | Reference |
| Narrower table-color thresholds | 28.859% | 39.994% | 20.139% | Reject: extensive table leakage |
| Only corner background seeds | 34.187% | 51.464% | 25.852% | Reject: extensive table leakage |
| Texture-aware foreground seeds | 99.714% | 42.301% | 42.250% | Reject: white-control precision drops to 49.576% |
| Texture refinement | 98.087% | 42.294% | 41.948% | Reject: white-control failure |
| No component filtering | 99.722% | 30.084% | 30.059% | Near-identical gain, but admits specks |
| Fractional component cutoff | 99.722% | 30.083% | 30.057% | **Selected: retains fragments and rejects specks** |
| Piece-scale spatial closing | 99.535% | 31.058% | 31.013% | Reject: more leakage and altered gaps |
| Localized color plus texture | 99.651% | 33.524% | 33.484% | Reject: large-Millet precision drops to 88.742% |
| Hard foreground seeds from color plus texture | 99.665% | 23.441% | 23.422% | Reject: white-control precision drops to 49.576% |

![Each individually tested raw cutout](issue16-isolated-theories.jpg)

The seeding trials ran independently from the component-filtering trials, in separate worktrees
based on main `a4f6959`. The selected implementation is not an unmeasured combination of proposals.
Repeated seeding measurements were identical. Full-precision measurements, false positives and
boundary scores are in [the JSON data](issue16-background-removal.json).

## Independent controls

| Fixture | Precision before / after | Recall before / after | IoU before / after |
|---|---:|---:|---:|
| White, 8x8, seed 7 | 98.767% / 98.767% | 99.411% / 99.411% | 98.192% / 98.192% |
| Millet, 8x10, seed 19 | 99.259% / 99.259% | 61.823% / 61.823% | 61.539% / 61.539% |
| Garden, 10x6, seed 23 | 99.038% / 99.038% | 98.730% / 98.730% | 97.792% / 97.792% |
| Millet, 15x20, seed 42 | 94.441% / 94.458% | 45.445% / 45.592% | 44.261% / 44.405% |

These are raw `ORACLE` board-segmentation comparisons. Controls use 1-MP scenes, while the reported
fixture uses 12 MP; compare before/after within a fixture, not absolute accuracy across resolutions.
Focused colored/white fragment tests ensure sub-cell artwork survives while tiny specks and table
gaps remain transparent. They fail against the original full-cell cutoff.

## Reproduce

The exact reported input is the saved scene for seed `-1344593514128482513`, a 31x33 jittered-grid
puzzle with 511 placed and 512 loose pieces, rendered at 4000x3000. Its SHA-256 photo fingerprint is
`fd085ab90cb01d6bda6fa151c095bc5efc098810d5a2f9b90879c298378d5510`.
The source is [Fidelia Bridges, Garden View, Brooklyn](https://www.metmuseum.org/art/collection/search/853646),
Met object 853646; the Met API confirms it is public domain.

Use the saved scene and its original `annotations.json` to avoid regenerating different geometry
when an artwork image supplied through the CLI changes the inferred aspect ratio:

```powershell
$jar = "solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar"
$truth = "jigsaw-generated\synthetic\runs\<generated-run>\scene-ground-truth.json"
java -jar $jar evaluate stages $truth jigsaw-generated\annotations.json -stage board-segmentation -stage end-to-end-masks -json
```

For a fresh exact-grid fixture, use the existing public generation API with
`new SyntheticPuzzle.Options(31, 33, -1344593514128482513L, artwork, 50, true, SyntheticPuzzle.CutStyle.JITTERED_GRID, 12)`,
where `artwork` is the [original Met JPEG](https://images.metmuseum.org/CRDImages/ad/original/DP-24073-001.jpg).
Generate into a fresh directory with `SyntheticPuzzle.generate`, then pass its scene truth to
`SyntheticPuzzle.annotateScene`. Keep the resulting photograph fixed for all algorithm comparisons.

To rerun the ordinary pipeline without changing selections, copy the annotation folder (including
its `history` and `runs`) to an isolated comparison directory and run:

```powershell
java -jar $jar annotate "<original-scene.png>" "<comparison-directory>" -silent -force
java -jar $jar evaluate stages $truth "<comparison-directory>\annotations.json" -stage end-to-end-masks -json
```

Build the original baseline in a separate worktree at `a4f6959` and use its packaged CLI for the before
run. Run the after build against the same photograph and selections. Do not overwrite user artifacts.

## Limits

- Garden raw recall remains 30.083%; this is not an accurate complete puzzle mask.
- Raw boundary F1 decreases from 25.646% to 25.382%; not every quality metric improves.
- Similar-colored artwork and table textures still defeat the color model.
- The reference-assisted stage remains unavailable for this fixture; its rejection is not suppressed.
- The trials do not establish accuracy on independently annotated real photographs.
- Runtime measurements were not serialized, so no performance improvement is claimed.

## Verification

Full `mvn -B -Djava.io.tmpdir=R:\tmp verify` passed: 459 tests passed, 17 skipped, zero failures/errors.
Spotless, compilation with Error Prone, PMD/CPD, SpotBugs and the packaged CLI smoke checks passed.
The focused background-removal suite passed all three cases, including colored and white fragments
with speck rejection. The complete implementation and branch diff were reviewed directly.
