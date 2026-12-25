"""Check a local Dorsal release candidate against a trusted previous APK."""

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import sys


MAX_APK = 128 * 1024 * 1024
PART = r"(?:0|[1-9][0-9]{0,8})"
STABLE = re.compile(rf"{PART}\.{PART}\.{PART}")
REPO = "thekozugroup/Dorsal"
RELEASES = f"https://github.com/{REPO}/releases"


def sdk(*args):
    return subprocess.run(list(args), check=True, timeout=60, stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace").stdout


def inspect(path):
    if not path.is_file() or not 0 < path.stat().st_size <= MAX_APK:
        raise ValueError(f"{path} must be a nonempty APK of at most 128 MiB")

    signed = sdk("apksigner", "verify", "--print-certs", "--verbose", str(path.absolute()))
    count = re.search(r"^Number of signers: ([1-9][0-9]*)$", signed, re.M)
    certs = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", signed, re.M)
    signers = {digest.lower() for digest in certs}
    if not count or int(count[1]) != len(signers) or len(certs) != len(signers):
        raise ValueError(f"Could not verify the full signer set for {path.name}")

    sdk("zipalign", "-c", "-P", "16", "4", str(path.absolute()))
    manifest = sdk("aapt", "dump", "badging", str(path.absolute()))
    package = re.match(r"package: name='dev\.dorsal' versionCode='([1-9][0-9]*)' versionName='([^']*)'", manifest)
    if not package or not STABLE.fullmatch(package[2]):
        raise ValueError(f"{path.name} must be dev.dorsal with a positive code and stable X.Y.Z version")
    if re.search(r"^application-debuggable\b", manifest, re.M):
        raise ValueError(f"{path.name} is debuggable")
    return package[2], int(package[1]), signers


def check(previous, candidate, download_commit=None):
    if download_commit is not None and not re.fullmatch("[0-9a-f]{40}", download_commit):
        raise ValueError("Supply the full 40-character lowercase Git commit ID containing the APK")
    old, old_code, old_signers = inspect(previous)
    version, code, signers = inspect(candidate)
    if candidate.name != f"Dorsal-{version}.apk":
        raise ValueError(f"Expected the filename Dorsal-{version}.apk")
    if tuple(map(int, version.split("."))) <= tuple(map(int, old.split("."))) or code <= old_code:
        raise ValueError("Both versionName and versionCode must increase")
    if signers != old_signers:
        raise ValueError("Signing certificates differ from the trusted APK")

    digest = hashlib.sha256()
    with candidate.open("rb") as apk:
        for chunk in iter(lambda: apk.read(1024 * 1024), b""):
            digest.update(chunk)
    tag = f"v{version}"
    url = (f"https://raw.githubusercontent.com/{REPO}/{download_commit}/{candidate.name}"
           if download_commit else f"{RELEASES}/download/{tag}/{candidate.name}")
    size = candidate.stat().st_size
    report = (f"Verified dev.dorsal {old} ({old_code}) → {version} ({code})\n"
              f"Tag      {tag}\nURL      {url}\nSize     {size} bytes\nSHA-256  {digest.hexdigest()}")
    if download_commit:
        report += (f"\n\n[Download Dorsal {version} for Android]({url})\n\n"
                   f"<!-- dorsal-apk-v1 {download_commit} {size} {digest.hexdigest()} -->")
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", required=True, type=Path, help="Trusted earlier signed APK")
    parser.add_argument("--download-commit", help="Full Git commit ID for a repository-hosted APK")
    parser.add_argument("candidate", type=Path, help="Signed Dorsal-X.Y.Z.apk")
    args = parser.parse_args(argv)
    try:
        print(check(args.previous, args.candidate, args.download_commit))
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print(f"Release check failed. {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
