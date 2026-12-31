import copy
import subprocess
import unittest
from unittest import mock

import issue6_equivalence as runner
import issue6_frontier


class ProjectionTest(unittest.TestCase):
    def setUp(self):
        self.report = {
            "algorithm": "best-buddy",
            "animation": "run-one.mp4",
            "boardSlotSuggestions": [{"pieceId": "p1", "slotId": "slot-1", "score": 0.25}],
            "boardSlotReport": {
                "boardImage": "run-one.jpg",
                "slotCount": 81,
                "colorAvailable": False,
                "matches": [{"pieceId": "p1", "slotId": "slot-1", "score": 0.25}],
                "assembly": {"complete": False, "unresolvedPieceIds": ["p2"]},
                "validation": {"status": "UNVERIFIED"},
            },
        }

    def test_runtime_metadata_does_not_change_checksum(self):
        other = copy.deepcopy(self.report)
        other["animation"] = "run-two.mp4"
        other["boardSlotReport"]["boardImage"] = "run-two.jpg"
        self.assertEqual(runner.checksum(runner.project(self.report)),
                         runner.checksum(runner.project(other)))

    def test_score_assignment_and_unresolved_changes_are_detected(self):
        expected = runner.checksum(runner.project(self.report))
        for field in ("score", "pieceId", "unresolvedPieceIds"):
            other = copy.deepcopy(self.report)
            if field == "unresolvedPieceIds":
                other["boardSlotReport"]["assembly"][field] = ["p3"]
            else:
                other["boardSlotReport"]["matches"][0][field] = 0.5 if field == "score" else "p3"
            self.assertNotEqual(expected, runner.checksum(runner.project(other)))

    def test_missing_assignments_or_wrong_algorithm_fails_closed(self):
        missing = copy.deepcopy(self.report)
        del missing["boardSlotReport"]["matches"]
        with self.assertRaises(ValueError):
            runner.project(missing)
        self.report["algorithm"] = "genetic"
        with self.assertRaises(ValueError):
            runner.project(self.report)

    def test_jvm_timeout_uses_remaining_shared_budget(self):
        log = mock.Mock()
        log.name = "baseline.log"
        log.open = mock.mock_open()
        with mock.patch.object(runner.time, "monotonic", return_value=10), \
                mock.patch.object(runner.subprocess, "run",
                                  side_effect=subprocess.TimeoutExpired("java", 3)) as invoke:
            with self.assertRaises(TimeoutError):
                runner.run_java("java", "baseline.jar", ["solve"], log, 13)
        self.assertEqual(3, invoke.call_args.kwargs["timeout"])

    def test_frontier_runs_in_one_bounded_jvm(self):
        args = issue6_frontier.command("java", "baseline;candidate", 32)
        self.assertEqual("baseline;candidate", args[2])
        self.assertIn("side=32", args)
        self.assertEqual("0", args[args.index("-f") + 1])


if __name__ == "__main__":
    unittest.main()
