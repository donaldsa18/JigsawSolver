import unittest
import json
import tempfile
from pathlib import Path

import cv2
import numpy as np

from reference_candidates import candidates
from evaluate_reference_candidates import evaluate, scale_piece


class ReferenceCandidateTest(unittest.TestCase):
    def setUp(self):
        rng = np.random.default_rng(413)
        self.reference = rng.integers(10, 245, (120, 120, 3), dtype=np.uint8)
        self.piece = np.dstack((
            self.reference[31:49, 61:79],
            np.full((18, 18), 255, dtype=np.uint8),
        ))
        self.coverage = np.full((120, 120), 255, dtype=np.uint8)
        self.occupancy = np.full((3, 3), "empty", dtype=object)

    def test_exact_piece_has_correct_top_slot_and_spatial_alternatives(self):
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=True)
        self.assertEqual("unconfirmed", result["status"])
        self.assertEqual((0, 1), (result["candidates"][0]["row"], result["candidates"][0]["column"]))
        self.assertEqual(0, result["candidates"][0]["rotation"])
        cells = {(item["row"], item["column"]) for item in result["candidates"]}
        self.assertGreater(len(cells), 1)
        self.assertEqual(len(result["candidates"]), len(cells))

    def test_unreliable_registration_abstains(self):
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=False)
        self.assertEqual("unavailable", result["status"])
        self.assertEqual([], result["candidates"])

    def test_low_texture_abstains(self):
        self.piece[:, :, :3] = 100
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=True)
        self.assertEqual("unavailable", result["status"])
        self.assertIn("texture", result["reason"])

    def test_incomplete_coverage_or_uncertain_occupancy_excludes_slot(self):
        self.coverage[:60, 40:80] = 0
        self.occupancy[0, 0] = "uncertain"
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=True)
        cells = {(item["row"], item["column"]) for item in result["candidates"]}
        self.assertNotIn((0, 1), cells)
        self.assertNotIn((0, 0), cells)

    def test_repeated_pattern_is_ambiguous(self):
        block = self.reference[:40, :40].copy()
        self.reference = np.tile(block, (3, 3, 1))
        self.piece = np.dstack((block[10:30, 10:30], np.full((20, 20), 255, np.uint8)))
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=True)
        self.assertEqual("ambiguous", result["status"])

    def test_quarter_turn_matches_in_board_coordinates(self):
        rotated = cv2.rotate(self.piece, cv2.ROTATE_90_CLOCKWISE)
        result = candidates(self.reference, rotated, self.coverage, self.occupancy, registration_valid=True)
        self.assertEqual((0, 1, 90), tuple(result["candidates"][0][key]
                                          for key in ("row", "column", "rotation")))

    def test_unknown_occupancy_produces_no_candidates(self):
        self.occupancy[:] = "uncertain"
        result = candidates(self.reference, self.piece, self.coverage, self.occupancy, registration_valid=True)
        self.assertEqual("unavailable", result["status"])
        self.assertEqual([], result["candidates"])

    def test_scale_piece_uses_saved_coordinate_transforms(self):
        canonical = {"sourceWidth": 18, "sourceHeight": 18, "targetWidth": 120,
                     "targetHeight": 120, "targetSpace": "workspace",
                     "matrix": [2, 0, 15, 0, 2, 20, 0, 0, 1]}
        board = {"targetWidth": 120, "targetHeight": 120, "targetSpace": "workspace",
                 "matrix": [1, 0, 50, 0, 1, 25, 0, 0, 1]}
        self.assertEqual((36, 36, 4), scale_piece(self.piece, {"canonicalToWorkspace": canonical}, board).shape)
        canonical["matrix"][0] = 3
        with self.assertRaises(ValueError):
            scale_piece(self.piece, {"id": "test", "canonicalToWorkspace": canonical}, board)
        canonical["matrix"][0] = 0
        with self.assertRaises(ValueError):
            scale_piece(self.piece, {"id": "test", "canonicalToWorkspace": canonical}, board)

    def test_invalid_shapes_are_explicit_errors(self):
        with self.assertRaises(ValueError):
            candidates(self.reference, self.piece, self.coverage[:100], self.occupancy, registration_valid=True)

    def test_missing_registered_reference_is_reported_as_blocked(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            annotation_dir = root / "detected"
            artifact = annotation_dir / "run"
            generated = root / "generated"
            run = generated / "runs" / "run"
            artifact.mkdir(parents=True)
            run.mkdir(parents=True)
            (annotation_dir / "annotations.json").write_text(json.dumps({
                "artifactDirectory": "run", "pieceCandidates": [{"id": "p"}],
            }), encoding="utf-8")
            (artifact / "board-reference-quality.json").write_text(
                json.dumps({"reason": "alignment rejected"}), encoding="utf-8")
            (run / "ground-truth.json").write_text(json.dumps({"rows": 1, "columns": 1}),
                                                     encoding="utf-8")
            cv2.imwrite(str(run / "reference.png"), self.reference)
            report_path = root / "report.json"
            report_path.write_text(json.dumps({
                "seed": 1, "annotationDirectory": str(annotation_dir), "expectedLoosePieces": 1,
                "segmentation": {"detectedToExpected": {"p": "p"}},
            }), encoding="utf-16")
            result = evaluate(report_path, generated)
            self.assertEqual("blocked", result["status"])
            self.assertIn("alignment rejected", result["reason"])
            self.assertIsNone(result["top1_correct_cells"])


if __name__ == "__main__":
    unittest.main()
