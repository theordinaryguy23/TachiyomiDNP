#!/usr/bin/env python3
"""Reject new Android lint Error/Fatal findings while retaining legacy debt.

Compare multiplicities by issue ID, severity, message and source path rather than
line number. Missing/malformed XML is a failure, not a zero-issue report.
"""
from __future__ import annotations

import argparse
from collections import Counter
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def read_issues(report: Path, checkout: Path) -> Counter[tuple[str, ...]]:
    checkout = checkout.resolve()
    tree = ET.parse(report)
    if tree.getroot().tag != "issues":
        raise ValueError(f"Not an Android lint XML report: {report}")
    findings: Counter[tuple[str, ...]] = Counter()
    for issue in tree.getroot().findall("issue"):
        severity = issue.get("severity", "").lower()
        if severity not in {"error", "fatal"}:
            continue
        issue_id = issue.get("id")
        message = issue.get("message")
        if not issue_id or message is None:
            raise ValueError(f"Incomplete lint finding in {report}")
        location = issue.find("location")
        raw_path = location.get("file", "") if location is not None else ""
        path = Path(raw_path)
        if raw_path and path.is_absolute() and path.is_relative_to(checkout):
            raw_path = path.relative_to(checkout).as_posix()
        message = message.replace(str(checkout), "<checkout>")
        findings[(issue_id, severity, message, raw_path)] += 1
    return findings


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--base-root", required=True, type=Path)
    parser.add_argument("--candidate-root", required=True, type=Path)
    args = parser.parse_args()
    try:
        baseline = read_issues(args.baseline, args.base_root)
        candidate = read_issues(args.candidate, args.candidate_root)
    except (OSError, ET.ParseError, ValueError) as exc:
        print(f"Lint gate could not evaluate reports: {exc}", file=sys.stderr)
        return 2

    new = candidate - baseline
    print(f"Lint error/fatal findings: baseline={sum(baseline.values())}, "
          f"candidate={sum(candidate.values())}, new={sum(new.values())}")
    for (issue_id, severity, message, file), count in sorted(new.items()):
        print(f"NEW {severity} [{issue_id}] {file}: {message} (x{count})", file=sys.stderr)
    return 1 if new else 0


if __name__ == "__main__":
    sys.exit(main())
