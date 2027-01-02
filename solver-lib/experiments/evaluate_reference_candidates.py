"""Evaluate diagnostic candidates against a scene-eval JSON and its local artifacts."""

import argparse
import hashlib
import json
import time
from collections import Counter
from pathlib import Path

import cv2
import numpy as np

from reference_candidates import candidates


def create_artwork(seed, output):
    rng = np.random.default_rng(seed)
    y, x = np.indices((1600, 1600), dtype=np.float32)
    artwork = np.empty((1600, 1600, 3), dtype=np.uint8)
    artwork[:, :, 0] = (40 + 140 * x / 1600 + 30 * np.sin(y / 65)).clip(0, 255)
    artwork[:, :, 1] = (70 + 110 * y / 1600 + 25 * np.sin(x / 90)).clip(0, 255)
    artwork[:, :, 2] = (110 + 35 * np.sin((x + y) / 80)).clip(0, 255)
    for index in range(500):
        x1, y1 = rng.integers(0, 1600, 2)
        color = tuple(int(value) for value in rng.integers(0, 256, 3))
        if index % 2:
            x2, y2 = (int(value) for value in rng.integers(0, 1600, 2))
            cv2.line(artwork, (int(x1), int(y1)), (x2, y2), color, int(rng.integers(2, 9)))
        else:
            cv2.circle(artwork, (int(x1), int(y1)), int(rng.integers(5, 65)), color, -1)
    if not cv2.imwrite(str(output), artwork):
        raise ValueError(f"Unable to write artwork: {output}")


def image(path, mode):
    result = cv2.imread(str(path), mode)
    if result is None:
        raise ValueError(f"Unable to read image: {path}")
    return result


def fingerprint(path):
    data = path.read_bytes()
    return hashlib.sha256(len(data).to_bytes(8, "big") + data).hexdigest()


def scale_piece(piece, candidate, board):
    canonical = candidate["canonicalToWorkspace"]
    if (canonical["targetSpace"] != board["targetSpace"]
            or canonical["targetWidth"] != board["targetWidth"]
            or canonical["targetHeight"] != board["targetHeight"]
            or canonical["sourceWidth"] != piece.shape[1]
            or canonical["sourceHeight"] != piece.shape[0]):
        raise ValueError(f"Inconsistent transform for {candidate['id']}")
    transform = np.linalg.inv(np.array(board["matrix"]).reshape(3, 3)) @ np.array(
        canonical["matrix"]).reshape(3, 3)
    transform /= transform[2, 2]
    if not np.allclose(transform[2], [0, 0, 1], atol=1e-8):
        raise ValueError(f"Perspective scale unsupported for {candidate['id']}")
    scales = np.linalg.svd(transform[:2, :2], compute_uv=False)
    if not np.isfinite(scales).all() or scales[1] <= 0:
        raise ValueError(f"Invalid scale for {candidate['id']}")
    if scales[0] / scales[1] > 1.05:
        raise ValueError(f"Anisotropic scale unsupported for {candidate['id']}")
    scale = float(np.mean(scales))
    return cv2.resize(piece, None, fx=scale, fy=scale, interpolation=cv2.INTER_LINEAR)


def evaluate(report_path, generated):
    report = json.loads(report_path.read_text(encoding="utf-16"))
    annotation_dir = Path(report["annotationDirectory"])
    annotation = json.loads((annotation_dir / "annotations.json").read_text(encoding="utf-8"))
    artifacts = annotation_dir / annotation["artifactDirectory"]
    runs = list((generated / "runs").iterdir())
    if len(runs) != 1:
        raise ValueError("Expected exactly one generated run.")
    run = runs[0]
    truth = json.loads((run / "ground-truth.json").read_text(encoding="utf-8"))
    source = image(run / "reference.png", cv2.IMREAD_COLOR)
    reference_path = artifacts / "reference-image-board-corrected.jpg"
    if not reference_path.is_file():
        quality_path = artifacts / "board-reference-quality.json"
        quality = json.loads(quality_path.read_text(encoding="utf-8")) if quality_path.is_file() else {}
        return {
            "seed": report["seed"], "status": "blocked",
            "reason": "Corrected reference unavailable: " + quality.get("reason", "no saved quality report"),
            "expected_loose": report["expectedLoosePieces"],
            "detections": len(annotation["pieceCandidates"]),
            "matched_detections": len(report["segmentation"]["detectedToExpected"]),
            "top1_correct_cells": None, "top5_correct_cells": None, "results": [],
        }
    reference = image(reference_path, cv2.IMREAD_COLOR)
    board_image = image(artifacts / "board-region.jpg", cv2.IMREAD_COLOR)
    alignment = annotation.get("referenceAlignment") or {}
    verified = (
        alignment.get("referenceFingerprint") == fingerprint(reference_path)
        and alignment.get("boardFingerprint") == fingerprint(artifacts / "board-region.jpg")
        and reference.shape == board_image.shape
    )
    coverage = np.where(np.any(reference > 3, axis=2), 255, 0).astype(np.uint8)
    rows, columns = truth["rows"], truth["columns"]
    states = np.full((rows, columns), "uncertain", dtype=object)
    for cell in report["solvers"][0]["readiness"]["cells"]:
        states[cell["row"], cell["column"]] = cell["state"].lower()
    expected = {}
    for placement in truth["placements"]:
        points = np.array([[p["x"], p["y"]] for p in placement["slotContour"]])
        center = (points.min(axis=0) + points.max(axis=0)) / 2
        expected[placement["pieceId"]] = (
            int(center[1] * rows / source.shape[0]), int(center[0] * columns / source.shape[1]))
    mapping = report["segmentation"]["detectedToExpected"]
    results = []
    started = time.perf_counter()
    for candidate in annotation["pieceCandidates"]:
        cutout = image(artifacts / candidate["imageFile"], cv2.IMREAD_UNCHANGED)
        cutout = scale_piece(cutout, candidate, annotation["coordinateMetadata"]["boardToWorkspace"])
        match = candidates(reference, cutout, coverage, states, registration_valid=verified)
        item = {"id": candidate["id"], "expected_id": mapping.get(candidate["id"]), **match}
        target = expected.get(item["expected_id"])
        item["expected_cell"] = target
        item["target_occupancy"] = None if target is None else states[target]
        item["top1"] = bool(target and match["candidates"]
                            and (match["candidates"][0]["row"], match["candidates"][0]["column"]) == target)
        item["top5"] = bool(target and any(
            (entry["row"], entry["column"]) == target for entry in match["candidates"]))
        results.append(item)
    elapsed = time.perf_counter() - started
    claims = Counter((item["candidates"][0]["row"], item["candidates"][0]["column"])
                     for item in results if item["candidates"])
    return {
        "seed": report["seed"], "status": "evaluated", "fingerprints_match": verified,
        "registration_note": "Fingerprint integrity does not prove geometrically correct registration.",
        "expected_loose": report["expectedLoosePieces"], "detections": len(results),
        "matched_detections": len(mapping), "occupancy_states": dict(Counter(states.flat)),
        "target_occupancy": dict(Counter(item["target_occupancy"] for item in results
                                         if item["expected_id"])),
        "top1_correct_cells": sum(item["top1"] for item in results),
        "top5_correct_cells": sum(item["top5"] for item in results),
        "statuses": dict(Counter(item["status"] for item in results)),
        "nonambiguous_correct_cells": sum(item["top1"] and item["status"] == "unconfirmed"
                                          for item in results),
        "nonambiguous_wrong_or_unmapped": sum(not item["top1"] and item["status"] == "unconfirmed"
                                               for item in results),
        "top1_duplicate_claims": sum(count - 1 for count in claims.values() if count > 1),
        "seconds": elapsed, "results": results,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    evaluation = commands.add_parser("evaluate")
    evaluation.add_argument("report", type=Path)
    evaluation.add_argument("generated", type=Path)
    artwork = commands.add_parser("artwork")
    artwork.add_argument("seed", type=int)
    artwork.add_argument("output", type=Path)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    if args.command == "artwork":
        create_artwork(args.seed, args.output)
    else:
        print(json.dumps(evaluate(args.report, args.generated), indent=2))


if __name__ == "__main__":
    main()
