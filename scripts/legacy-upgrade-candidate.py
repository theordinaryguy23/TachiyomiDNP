#!/usr/bin/env python3
"""Fail closed unless an exact signed APK from the approved fixed build is present."""
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

def require(condition, reason):
    if not condition:
        raise AssertionError(reason)

def verify(inputs, metadata, archive, output):
    require(re.fullmatch(r"[0-9a-f]{40}", inputs["head_sha"]), "Malformed candidate commit pin")
    require(re.fullmatch(r"[0-9a-f]{64}", inputs["x86_64_sha256"]), "Malformed APK SHA pin")
    require(metadata["id"] == inputs["artifact_id"], "Artifact ID mismatch")
    require(metadata["name"] == "signed-android-candidate", "Wrong artifact name")
    require(not metadata["expired"], "Expired artifact")
    require(metadata["workflow_run"]["head_sha"] == inputs["head_sha"], "Candidate HEAD mismatch")
    require(metadata["workflow_run"]["id"] == inputs["run_id"], "Candidate workflow run mismatch")
    # GitHub artifact metadata may include the archive SHA; check it if present.
    digest = metadata.get("digest")
    if digest:
        with archive.open("rb") as stream:
            require(digest == "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest(), "Artifact ZIP digest mismatch")
    with zipfile.ZipFile(archive) as z:
        candidates = [n for n in z.namelist() if Path(n).name == "TachiyomiDNP-2.0.0-release-x86_64.apk"]
        sums = [n for n in z.namelist() if Path(n).name == "SHA256SUMS"]
        require(len(candidates) == len(sums) == 1, "APK/checksum entry absent or duplicate")
        relevant = [line.split() for line in z.read(sums[0]).decode().splitlines()
                    if line.split() and line.split()[-1].lstrip("*").endswith("TachiyomiDNP-2.0.0-release-x86_64.apk")]
        require(len(relevant) == 1 and relevant[0][0] == inputs["x86_64_sha256"], "Signed checksum mismatch")
        output.mkdir(parents=True, exist_ok=False)
        apk = output / "candidate.apk"
        with z.open(candidates[0]) as source, apk.open("wb") as dest:
            while chunk := source.read(1024 * 1024):
                dest.write(chunk)
    with apk.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == inputs["x86_64_sha256"], "Candidate APK bytes mismatch")
    (output / "identity.json").write_text(json.dumps(inputs, indent=2) + "\n")
    print("PASS immutable candidate:", inputs["head_sha"], inputs["x86_64_sha256"])

if __name__ == "__main__":
    verify(json.loads(Path(sys.argv[1]).read_text()), json.loads(Path(sys.argv[2]).read_text()),
           Path(sys.argv[3]), Path(sys.argv[4]))
