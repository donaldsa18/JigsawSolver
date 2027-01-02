"""Diagnostic-only artwork matching; never produces confirmed placements."""

import cv2
import numpy as np


def _rotate(piece, angle):
    height, width = piece.shape[:2]
    side = int(np.ceil(np.hypot(width, height))) + 2
    matrix = cv2.getRotationMatrix2D((width / 2, height / 2), angle, 1)
    matrix[:, 2] += ((side - width) / 2, (side - height) / 2)
    color = cv2.warpAffine(piece[:, :, :3], matrix, (side, side), flags=cv2.INTER_LINEAR)
    mask = cv2.warpAffine(piece[:, :, 3], matrix, (side, side), flags=cv2.INTER_NEAREST)
    mask = np.where(mask >= 128, 255, 0).astype(np.uint8)
    points = cv2.findNonZero(mask)
    if points is None:
        return None
    x, y, w, h = cv2.boundingRect(points)
    return color[y:y + h, x:x + w], mask[y:y + h, x:x + w]


def candidates(reference, piece, coverage, occupancy, *, registration_valid):
    """Return distinct cell hypotheses, or an explicit abstention.

    Coverage and occupancy are independent inputs. Scores are not probabilities.
    All hypotheses require review and are never placement suggestions.
    """
    if (reference.dtype != np.uint8 or reference.ndim != 3 or reference.shape[2] != 3
            or piece.dtype != np.uint8 or piece.ndim != 3 or piece.shape[2] != 4
            or coverage.dtype != np.uint8 or coverage.shape != reference.shape[:2]
            or occupancy.ndim != 2 or not occupancy.size):
        raise ValueError("Expected BGR reference, BGRA piece, board-sized coverage and occupancy grid.")
    if not np.isin(occupancy, ["empty", "occupied", "uncertain"]).all():
        raise ValueError("Unknown occupancy state.")
    if not registration_valid:
        return {"status": "unavailable", "reason": "Unreliable registration.", "candidates": []}
    mask = piece[:, :, 3] >= 128
    if np.count_nonzero(mask) < 100:
        return {"status": "unavailable", "reason": "Insufficient piece mask.", "candidates": []}
    if np.mean(np.std(piece[:, :, :3][mask].astype(np.float32), axis=0)) < 5:
        return {"status": "unavailable", "reason": "Insufficient artwork texture.", "candidates": []}
    rows, columns = occupancy.shape
    if not np.any(occupancy == "empty"):
        return {"status": "unavailable", "reason": "No known empty cell.", "candidates": []}
    height, width = coverage.shape
    valid = (coverage >= 128).astype(np.float32)
    best = {}
    for angle in range(0, 360, 15):
        rotated = _rotate(piece, angle)
        if rotated is None:
            continue
        image, binary = rotated
        h, w = binary.shape
        if h > height or w > width:
            continue
        m = binary.astype(np.float32) / 255
        count = np.count_nonzero(binary)
        if count < 100:
            continue
        covered = cv2.matchTemplate(valid, m, cv2.TM_CCORR)
        score = cv2.matchTemplate(reference, image, cv2.TM_CCOEFF_NORMED, mask=binary)
        score[(covered < count - 0.1) | ~np.isfinite(score)] = -np.inf
        moments = cv2.moments(binary, binaryImage=True)
        cx, cy = moments["m10"] / moments["m00"], moments["m01"] / moments["m00"]
        for row in range(rows):
            y0 = max(0, int(np.ceil(row * height / rows - cy)))
            y1 = min(score.shape[0], int(np.ceil((row + 1) * height / rows - cy)))
            for column in range(columns):
                if occupancy[row, column] != "empty":
                    continue
                x0 = max(0, int(np.ceil(column * width / columns - cx)))
                x1 = min(score.shape[1], int(np.ceil((column + 1) * width / columns - cx)))
                if x0 >= x1 or y0 >= y1:
                    continue
                patch = score[y0:y1, x0:x1]
                index = np.unravel_index(np.argmax(patch), patch.shape)
                value = float(patch[index])
                if not np.isfinite(value):
                    continue
                key = (row, column)
                if key not in best or value > best[key]["artwork_score"]:
                    best[key] = {
                        "row": row, "column": column, "rotation": angle,
                        "x": float(x0 + index[1] + cx), "y": float(y0 + index[0] + cy),
                        "artwork_score": value, "occupancy": "empty",
                        "shape_score": None, "registration": "caller-approved",
                    }
    results = sorted(best.values(), key=lambda item: item["artwork_score"], reverse=True)[:5]
    if not results:
        return {"status": "unavailable", "reason": "No fully covered empty cell.", "candidates": []}
    if len(results) < 2 or results[0]["artwork_score"] - results[1]["artwork_score"] < 0.05:
        return {"status": "ambiguous", "reason": "Insufficient distinct alternatives or score separation.",
                "candidates": results}
    return {"status": "unconfirmed", "reason": "Diagnostic hypotheses only; not a placement.",
            "candidates": results}
