#!/usr/bin/env python3
"""Read apksigner verify --verbose --print-certs output; fail closed."""
import re
import sys

report = sys.stdin.read()
counts = re.findall(r"^Number of signers:\s*(\d+)\s*$", report, re.MULTILINE)
# Build-tools 37 uses scheme-prefixed labels (V2 Signer:); older tools use Signer #1.
digests = {
    match.lower()
    for match in re.findall(
        r"^(?:Signer #\d+|V\d+(?:\.\d+)? Signer(?: #\d+)?:?) certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$",
        report,
        re.MULTILINE,
    )
}
if counts != ["1"] or len(digests) != 1:
    print("Expected one verified APK signer and one consistent certificate digest", file=sys.stderr)
    sys.exit(1)
print(digests.pop())
