#!/usr/bin/env python3
"""Offline fixture tests for the CI lint comparison gate."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

SCRIPT = Path(__file__).with_name("check-new-lint.py")


class GateTest(unittest.TestCase):
    def run_gate(self, base_findings, new_findings, *, invalid=False):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            roots = [directory / "baseline", directory / "candidate"]
            files = []
            for root, findings in zip(roots, [base_findings, new_findings]):
                root.mkdir()
                report = root / "lint.xml"
                issues = ET.Element("issues")
                for issue_id, severity, message, line in findings:
                    item = ET.SubElement(issues, "issue", id=issue_id, severity=severity, message=message)
                    ET.SubElement(item, "location", file=str(root / "app" / "file.kt"), line=str(line))
                ET.ElementTree(issues).write(report)
                files.append(report)
            if invalid:
                files[0].unlink()
            return subprocess.run(
                [sys.executable, str(SCRIPT), *map(str, files), "--base-root", str(roots[0]),
                 "--candidate-root", str(roots[1])], capture_output=True, text=True,
            )

    def test_existing_error_line_shift_is_not_new(self):
        base = [("OldIssue", "Error", "Legacy issue", 1)]
        result = self.run_gate(base, [("OldIssue", "Error", "Legacy issue", 200)])
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_duplicate_error_is_new(self):
        base = [("OldIssue", "Error", "Legacy issue", 1)]
        result = self.run_gate(base, base * 2)
        self.assertEqual(result.returncode, 1)
        self.assertIn("x1", result.stderr)

    def test_new_fatal_blocks(self):
        self.assertEqual(self.run_gate([], [("FatalIssue", "Fatal", "Fatal", 1)]).returncode, 1)

    def test_warning_does_not_block_error_gate(self):
        self.assertEqual(self.run_gate([], [("Advisory", "Warning", "Warning", 1)]).returncode, 0)

    def test_missing_report_is_not_pass(self):
        self.assertEqual(self.run_gate([], [], invalid=True).returncode, 2)


if __name__ == "__main__":
    unittest.main()
