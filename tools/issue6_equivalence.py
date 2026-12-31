"""Compare separate JVM solves of one deterministic white fixture; no network access."""

import argparse
import hashlib
import json
import subprocess
import sys
import time
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent


def project(report):
    """Keep ordered assignments, all their scores, and assembly/geometry decisions."""
    try:
        board = report["boardSlotReport"]
        matches = board["matches"]
        suggestions = report["boardSlotSuggestions"]
        assembly = board["assembly"]
        if (report["algorithm"] != "best-buddy" or not isinstance(matches, list)
                or not matches or not isinstance(suggestions, list)
                or not isinstance(assembly, dict)):
            raise ValueError("Report lacks a meaningful best-buddy assembly")
        return {
            "algorithm": report["algorithm"],
            "slotCount": board["slotCount"],
            "colorAvailable": board["colorAvailable"],
            "matches": matches,
            "suggestions": suggestions,
            "assembly": assembly,
            "validation": board.get("validation"),
        }
    except (KeyError, TypeError) as exc:
        raise ValueError("Incomplete solve report") from exc


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False,
                      allow_nan=False).encode("utf-8")


def checksum(value):
    return hashlib.sha256(canonical(value)).hexdigest()


def run_bounded(command, log, deadline):
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise TimeoutError("Total process time budget expired before " + log.name)
    with log.open("wb") as stream:
        try:
            result = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT,
                                    timeout=remaining, check=False)
        except subprocess.TimeoutExpired as exc:
            raise TimeoutError("Timed out; JVM stopped. See " + str(log)) from exc
    if result.returncode:
        raise RuntimeError(f"JVM exited {result.returncode}; see {log}")


def run_java(java, jar, args, log, deadline):
    run_bounded([java, "-jar", str(jar), *args], log, deadline)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True, help="Baseline executable CLI JAR")
    parser.add_argument("--candidate", type=Path, required=True, help="Candidate executable CLI JAR")
    parser.add_argument("--java", default="java", help="Java executable, default: java on PATH")
    parser.add_argument("--timeout", type=int, default=600,
                        help="Shared wall-clock budget in seconds for generation and both JVM solves")
    parser.add_argument("--work-dir", type=Path, default=ROOT / "target" / "issue6-equivalence",
                        help="New output directory inside the worktree")
    args = parser.parse_args()
    if not 1 <= args.timeout <= 3600:
        parser.error("--timeout must be between 1 and 3600 seconds")
    baseline = args.baseline.resolve(strict=True)
    candidate = args.candidate.resolve(strict=True)
    work = args.work_dir.resolve()
    try:
        work.relative_to(ROOT)
    except ValueError:
        parser.error("--work-dir must be inside the worktree")
    if work == ROOT or work.exists():
        parser.error("--work-dir must not already exist")
    if not baseline.is_file() or not candidate.is_file():
        parser.error("Both JARs must be files")
    work.mkdir(parents=True)
    deadline = time.monotonic() + args.timeout
    fixture = work / "white-81"
    run_java(args.java, baseline, ["generate", "puzzle", str(fixture), "-white", "-pieces", "81",
                                  "-seed", "42", "-completion", "50"],
             work / "generate.log", deadline)
    outputs = {}
    for label, jar in (("baseline", baseline), ("candidate", candidate)):
        report_path = fixture / "matches.json"
        report_path.unlink(missing_ok=True)
        run_java(args.java, jar, ["solve", str(fixture), "-algorithm", "best-buddy", "-force"],
                 work / (label + ".log"), deadline)
        with report_path.open(encoding="utf-8") as stream:
            result = project(json.load(stream))
        outputs[label] = result
        (work / (label + "-assignments.json")).write_text(
            json.dumps(result, indent=2, ensure_ascii=False, allow_nan=False) + "\n", encoding="utf-8")
        print(f"{label}: {len(result['matches'])} matches; SHA-256 {checksum(result)}", flush=True)
    if time.monotonic() > deadline:
        raise TimeoutError("Total budget expired while reading results")
    if canonical(outputs["baseline"]) != canonical(outputs["candidate"]):
        raise RuntimeError("Assignments, scores, summaries, or validation differ; inspect JSON outputs")
    print("Equivalent. Detailed projections and logs: " + str(work))


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, TimeoutError, ValueError) as exc:
        print("Equivalence run failed: " + str(exc), file=sys.stderr)
        sys.exit(1)
