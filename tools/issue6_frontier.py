"""Run baseline and candidate cold frontier benchmarks serially in bounded JVMs."""

import argparse
import os
import sys
import time
from pathlib import Path

from issue6_equivalence import ROOT, run_bounded


def command(java, classpath, side):
    return [java, "-cp", classpath, "org.openjdk.jmh.Main", "BestBuddyFrontierBenchmark.select",
            "-p", f"side={side}", "-wi", "0", "-i", "1", "-f", "0"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-lib", type=Path, required=True, help="Baseline solver-lib JAR")
    parser.add_argument("--candidate", type=Path, required=True, help="Candidate benchmark-profile CLI JAR")
    parser.add_argument("--java", default="java")
    parser.add_argument("--side", type=int, choices=(16, 32), default=32,
                        help="16: 128 loose; 32: 512 loose")
    parser.add_argument("--timeout", type=int, default=600,
                        help="Shared wall-clock budget in seconds for both JVMs")
    parser.add_argument("--work-dir", type=Path, default=ROOT / "target" / "issue6-frontier")
    args = parser.parse_args()
    if not 1 <= args.timeout <= 3600:
        parser.error("--timeout must be between 1 and 3600 seconds")
    baseline = args.baseline_lib.resolve(strict=True)
    candidate = args.candidate.resolve(strict=True)
    if not baseline.is_file() or not candidate.is_file():
        parser.error("Both JARs must be files")
    work = args.work_dir.resolve()
    try:
        work.relative_to(ROOT)
    except ValueError:
        parser.error("--work-dir must be inside the worktree")
    if work == ROOT or work.exists():
        parser.error("--work-dir must not already exist")
    work.mkdir(parents=True)
    deadline = time.monotonic() + args.timeout
    for label, classpath in (("baseline", str(baseline) + os.pathsep + str(candidate)),
                             ("candidate", str(candidate))):
        log = work / (label + ".log")
        print(f"Running {label}; output: {log}", flush=True)
        run_bounded(command(args.java, classpath, args.side), log, deadline)
    print("Completed. Compare JMH single-shot results in " + str(work))


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, TimeoutError, ValueError) as exc:
        print("Frontier run failed: " + str(exc), file=sys.stderr)
        sys.exit(1)
