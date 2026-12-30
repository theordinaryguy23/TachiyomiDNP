#!/usr/bin/env python3
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("candidate", Path(__file__).with_name("legacy-upgrade-candidate.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class CandidatePinTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.path = Path(self.temp.name)
        self.apk = b"synthetic candidate bytes"
        self.apk_sha = hashlib.sha256(self.apk).hexdigest()
        self.inputs = {"artifact_id": 123, "run_id": 456, "head_sha": "a" * 40, "x86_64_sha256": self.apk_sha}
        self.metadata = {"id": 123, "name": "signed-android-candidate", "expired": False,
                         "workflow_run": {"id": 456, "head_sha": "a" * 40}}
        self.archive = self.path / "artifact.zip"
        self.filename = "TachiyomiDNP-2.0.0-release-x86_64.apk"
    def tearDown(self):
        self.temp.cleanup()
    def write_archive(self, apk=None, sums=None):
        with zipfile.ZipFile(self.archive, "w") as zipped:
            zipped.writestr(self.filename, self.apk if apk is None else apk)
            zipped.writestr("SHA256SUMS", self.apk_sha+"  "+self.filename+"\n" if sums is None else sums)
        self.metadata["digest"] = "sha256:" + hashlib.sha256(self.archive.read_bytes()).hexdigest()
    def verify(self):
        module.verify(self.inputs, self.metadata, self.archive, self.path / "out")
    def test_exact_identity(self):
        self.write_archive()
        self.verify()
        self.assertEqual((self.path/"out/candidate.apk").read_bytes(), self.apk)
    def test_wrong_head_is_not_accepted(self):
        self.write_archive()
        self.metadata["workflow_run"]["head_sha"] = "b"*40
        with self.assertRaisesRegex(AssertionError, "HEAD"):
            self.verify()
    def test_wrong_artifact_id_is_not_accepted(self):
        self.write_archive()
        self.metadata["id"] = 999
        with self.assertRaisesRegex(AssertionError, "ID"):
            self.verify()
    def test_wrong_apk_bytes_fail_even_if_checksum_file_matches(self):
        self.write_archive(apk=b"other")
        with self.assertRaisesRegex(AssertionError, "APK bytes"):
            self.verify()
    def test_bad_checksum_fails(self):
        self.write_archive(sums="0"*64+"  "+self.filename+"\n")
        with self.assertRaisesRegex(AssertionError, "checksum"):
            self.verify()
    def test_bad_archive_digest_fails(self):
        self.write_archive()
        self.metadata["digest"] = "sha256:"+"0"*64
        with self.assertRaisesRegex(AssertionError, "ZIP digest"):
            self.verify()

if __name__ == "__main__":
    unittest.main()
