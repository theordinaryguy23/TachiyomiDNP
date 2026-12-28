#!/usr/bin/env python3
import pathlib
import subprocess
import sys
import unittest

SCRIPT = pathlib.Path(__file__).with_name("parse-apk-signer.py")
A = "ab" * 32
B = "cd" * 32

class ParseApkSignerTest(unittest.TestCase):
    def run_report(self, report):
        return subprocess.run([sys.executable, str(SCRIPT)], input=report, text=True, capture_output=True)

    def test_legacy_label(self):
        r = self.run_report(f"Verifies\nNumber of signers: 1\nSigner #1 certificate SHA-256 digest: {A.upper()}\n")
        self.assertEqual((r.returncode, r.stdout.strip()), (0, A))

    def test_sdk37_v2_label(self):
        r = self.run_report(f"Verifies\nNumber of signers: 1\nV2 Signer: certificate SHA-256 digest: {A}\nV2 Signer: public key SHA-256 digest: {B}\n")
        self.assertEqual((r.returncode, r.stdout.strip()), (0, A))

    def test_same_signer_multiple_schemes(self):
        r = self.run_report(f"Number of signers: 1\nV2 Signer: certificate SHA-256 digest: {A}\nV3.1 Signer: certificate SHA-256 digest: {A}\n")
        self.assertEqual((r.returncode, r.stdout.strip()), (0, A))

    def test_reject_two_signers(self):
        self.assertNotEqual(self.run_report(f"Number of signers: 2\nSigner #1 certificate SHA-256 digest: {A}\n").returncode, 0)

    def test_reject_conflicting_digests(self):
        self.assertNotEqual(self.run_report(f"Number of signers: 1\nV2 Signer: certificate SHA-256 digest: {A}\nV3 Signer: certificate SHA-256 digest: {B}\n").returncode, 0)

    def test_reject_no_count_and_invalid_digest(self):
        for report in (f"Signer #1 certificate SHA-256 digest: {A}", "Number of signers: 1\nV2 Signer: certificate SHA-256 digest: bad"):
            self.assertNotEqual(self.run_report(report).returncode, 0)

if __name__ == "__main__":
    unittest.main()
