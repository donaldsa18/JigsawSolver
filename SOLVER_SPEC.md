# Jigsaw Solver Specification

Status: target product and technical behavior. This document describes the intended solver, not a claim that every feature is already implemented.

## 1. Goal

Given a photo of a partially assembled physical jigsaw puzzle, its loose pieces, and an image of the completed puzzle artwork, automatically:

1. Detect the puzzle board, reference artwork, and loose pieces; reference artwork is optional. Ask the user that everything is correct
2. Correct camera perspective and image rotation based on the puzzle board
3. Produce clean board and reference images
4. Create piece images with usable masks using curved lines to avoid jagged or wrong edges 
5. Trace the gaps in the board using curved lines
6. Match the pieces to the board's edges, using shape, overlap, and orientation
7. Rank useful placement suggestions from strongest to weakest; and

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

### FR-2: Geometric and photometric correction

- Estimate lens distortion when calibration is available; otherwise preserve a best-effort estimate and report its limitations.
- Rectify the board and reference artwork to stable coordinate spaces using detected corners.
- Record forward and inverse transforms from source photo to rectified board/reference and back.
- Normalize rotation and scale for analysis without discarding the original pixels.
- Keep any color/lighting correction separate from geometry so the solver can compare corrected and original evidence.

### FR-3: Piece segmentation

- Produce one mask, contour, bounding box, and canonical cutout per piece candidate.
- Remove table/background pixels while retaining the complete piece, including tabs and blanks.
- Smooth small segmentation noise without erasing real jigsaw features.
- Detect touching or merged pieces and propose splits; expose uncertain splits for correction.
- Include loose pieces on the board in the unplaced-piece inventory.
- Avoid classifying artwork texture or internal printing as a piece boundary without supporting shape/seam evidence.

### FR-4: Completed-board and gap tracing

- Trace likely seams between placed pieces, including seams surrounding completed regions.
- Distinguish true piece seams from printed artwork edges, glare, shadows, and background-removal holes.
- Identify candidate missing slots from interior gaps and/or neighboring seam evidence.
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

### FR-6: Global solve and ranked suggestions

- Enforce one piece per slot and one slot per piece in a proposed complete assignment.
- Treat confirmed placements as constraints and reject assignments that collide with the board or contradict confirmed neighbors.
- Rank hypotheses using score and ambiguity margin, not score alone.
- Show alternatives when the best candidate is not clearly better than the runner-up.
- Permit partial solutions: unresolved pieces/slots remain unresolved rather than receiving forced assignments.
- Recompute assignments after confirmations, rejections, outline corrections, or a new photo.

### FR-7: Guidance and AR

- Highlight the selected loose piece and predicted target.
- Indicate target position, rotation, and a concise explanation of why the suggestion ranks well.
- In AR, track the board plane and piece pose, draw a line/target overlay, and indicate when registration is not reliable.
- Keep visual guidance synchronized with the current puzzle session and confirmed placements.

### FR-8: Persistence and diagnostics

- Save source image references, transforms, detection results, masks/contours, reference region, board state, candidate scores, user corrections, and placement confirmations.
- Make correction and confirmation actions undoable.
- Provide an exportable diagnostic report containing stage notes and score components without requiring the user to inspect logs.
- Never overwrite original photos.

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

## 6. Shared architecture and platforms

- Keep the solver's domain model and ranking contracts in reusable Java modules.
- Keep OpenCV image operations behind a boundary that can be used by the Windows CLI/desktop application and an Android adapter.
- Make the CLI suitable for batch processing and repeatable experiments.
- Build the Windows desktop UI and Android UI as clients of the same session and matching concepts; do not duplicate solver rules in the UI.
- Treat live camera capture/tracking as a separate adapter around the same board registration and placement engine.
- Third-party libraries may be used where their platform support and license fit; adopting code from another repository requires a separate license and provenance review.

## 7. Data and result contracts

Every detected object should have a stable session ID, source/rectified geometry, confidence, and review state. A placement hypothesis should include:

- piece ID, slot ID, target location, and rotation;
- shape, seam, overlap, and artwork component scores;
- combined heuristic score and top-versus-runner-up margin;
- registration and source-detection confidence;
- explanations or warnings, including missing evidence.

Scores are not probabilities unless calibrated against reviewed data. A result may be `suggested`, `ambiguous`, `confirmed`, `rejected`, or `unresolved`.

## 8. Acceptance and validation

Use a versioned set of real and synthetic puzzles with reviewed board borders, reference regions, piece outlines, occupied seams, missing slots, and known placements. Keep training/tuning images separate from held-out evaluation images.

Measure each stage separately:

- board/reference detection precision, recall, and corner error;
- piece detection precision/recall and mask/contour overlap;
- gap/slot precision/recall and boundary overlap;
- top-1 and top-k piece/slot accuracy, rotation error, and correct rejection of ambiguous cases;
- full-assignment accuracy with duplicate-piece and collision checks;
- update correctness after a new photo, including confirmed-state preservation;
- AR registration stability and target-placement error.

Release gates and numeric targets should be set from a representative labeled dataset, not guessed from one sample image. Include regressions for perspective, uneven light, glare, shadows, textured artwork, touching pieces, pieces on the board, missing border pieces, and low-texture/ambiguous art.

## 9. Delivery phases

1. **Data/evaluation foundation:** define session/result contracts and build a reviewed image set.
2. **Automatic intake and correction:** auto-detect board/reference/pieces, rectify images, and provide editable proposals.
3. **Reliable board state:** improve placed-piece seam and missing-slot traces; evaluate them independently.
4. **Matching and global solve:** combine geometry and artwork evidence, enforce one-to-one assignment, and rank with calibrated uncertainty.
5. **Windows clients:** provide batch CLI and interactive desktop review/guidance using the shared core.
6. **Android and progress updates:** capture new images, register changes, and preserve confirmed state.
7. **AR:** add tracked live overlays after board registration and offline placement guidance are reliable.

## 10. Current prototype status

The current Java/OpenCV project has manual/saved region annotation, perspective crops, piece candidates and canonical cutouts, an ORB-based artwork matcher, watershed-based occupied-piece traces, and experimental piece-to-gap ranking. Slot suggestions now use a global one-piece-per-region assignment so a locally second-best match can be selected when it improves the complete assignment.

The latest isolated sample run found 8 connected candidate gaps and ranked 912 piece/slot pairs. Reference alignment succeeded, but top-versus-runner-up margins were only 0.004-0.018, and some gap regions are larger than one piece. The global assignment prevents the same piece from being suggested for multiple regions, but it does not yet infer individual slots inside connected multi-piece openings or use neighbor-edge compatibility. These results validate pipeline wiring, not placement accuracy. Automatic scene detection, robust seam-versus-art discrimination, calibrated confidence, and live AR remain incomplete.

## 11. GitHub references

These projects are examples to study, not dependencies or accuracy guarantees:

- [BanaanKiamanesh/JigSaw-OpenCV](https://github.com/BanaanKiamanesh/JigSaw-OpenCV) describes classical segmentation, watershed splitting, ORB matching, and affine placement. Its README reports results on small sample puzzles; this is useful prior art for the image-feature baseline, not evidence of general physical-board performance.
- [tiagompita/puzzle-piece-finder](https://github.com/tiagompita/puzzle-piece-finder) describes a physical-puzzle workflow that combines piece shape and artwork, produces ranked suggestions, and uses user confirmation/correction. Its architecture and feature log are especially relevant to piece identity, hole fitting, and feedback-driven ranking.
- [ShouryMishra/jigsaw-puzzle-assistant](https://github.com/ShouryMishra/jigsaw-puzzle-assistant) describes a camera-based assistant with segmentation, tracking, feature matching, rotation search, and live guidance. These are useful architectural ideas for the later camera/AR phase; README claims should be independently tested before adoption.
- [MaiHamed/Image_Puzzle_Solver](https://github.com/MaiHamed/Image_Puzzle_Solver) focuses on pre-cut square-grid puzzles, not physical scene detection. Its multi-feature edge compatibility, reciprocal matching, and confidence-margin ideas are relevant to the global assembly stage.

