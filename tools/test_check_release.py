"""Synthetic APK metadata. No Android SDK, secrets or network required."""

from contextlib import redirect_stderr, redirect_stdout
import hashlib
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import check_release as release


def package(version, code):
    return f"package: name='dev.dorsal' versionCode='{code}' versionName='{version}'\n"


def certificates(*digits):
    return f"Number of signers: {len(digits)}\n" + "".join(
        f"Signer #{n} certificate SHA-256 digest: {digit * 64}\n"
        for n, digit in enumerate(digits, 1))


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.old = Path(folder.name) / "trusted.apk"
        self.new = Path(folder.name) / "Dorsal-0.10.0.apk"
        self.old.write_bytes(b"old")
        self.new.write_bytes(b"candidate")
        self.metadata = {self.old: package("0.9.9", 8), self.new: package("0.10.0", 9)}
        self.certs = {self.old: certificates("a", "b"), self.new: certificates("B", "a")}
        mock = patch("check_release.subprocess.run", side_effect=self.sdk)
        self.run_sdk = mock.start()
        self.addCleanup(mock.stop)

    def sdk(self, command, **kwargs):
        self.assertTrue(kwargs["check"])
        path = Path(command[-1])
        outputs = {("apksigner", "verify", "--print-certs", "--verbose"): self.certs[path],
                   ("aapt", "dump", "badging"): self.metadata[path],
                   ("zipalign", "-c", "-P", "16", "4"): ""}
        return subprocess.CompletedProcess(command, 0, stdout=outputs[tuple(command[:-1])])

    def test_numeric_upgrade_and_reordered_signers(self):
        report = release.check(self.old, self.new)
        self.assertEqual(self.run_sdk.call_count, 6)
        self.assertIn("https://github.com/thekozugroup/Dorsal/releases/download/v0.10.0/Dorsal-0.10.0.apk", report)
        self.assertIn("9 bytes", report)
        self.assertIn(hashlib.sha256(b"candidate").hexdigest(), report)

    def test_download_commit_generates_both_lines_for_release_notes(self):
        commit = "12ab" * 10
        digest = hashlib.sha256(b"candidate").hexdigest()
        report = release.check(self.old, self.new, commit)
        url = f"https://raw.githubusercontent.com/thekozugroup/Dorsal/{commit}/{self.new.name}"
        self.assertIn(f"URL      {url}\n", report)
        self.assertTrue(report.endswith(f"[Download Dorsal 0.10.0 for Android]({url})\n\n"
                                        f"<!-- dorsal-apk-v1 {commit} 9 {digest} -->"))

    def test_download_requires_a_full_canonical_git_revision(self):
        for revision in ("", "downloads", "a" * 39, "b" * 41, "AB" * 20, "x" * 40, "e" * 40 + "/"):
            with self.subTest(revision=revision), self.assertRaisesRegex(ValueError, "Git commit"):
                release.check(self.old, self.new, revision)
        self.run_sdk.assert_not_called()

    def test_wrong_filename(self):
        self.metadata[self.new] = package("0.10.1", 9)
        with self.assertRaisesRegex(ValueError, "filename"):
            release.check(self.old, self.new)

    def test_noncanonical_or_unstable_versions(self):
        for version in ("0.01.2", "1.0", "1.2.3-beta", "v1.2.3", "1234567890.0.0"):
            self.metadata[self.new] = package(version, 9)
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "stable"):
                release.inspect(self.new)

    def test_both_versions_must_increase(self):
        for previous in (package("0.10.0", 8), package("0.11.0", 8), package("0.9.9", 9), package("0.9.9", 10)):
            self.metadata[self.old] = previous
            with self.subTest(previous=previous), self.assertRaisesRegex(ValueError, "increase"):
                release.check(self.old, self.new)

    def test_package_and_debug_flag_checked_on_both_inputs(self):
        for path in (self.old, self.new):
            original = self.metadata[path]
            for bad in (original.replace("dev.dorsal", "dev.other"), original + "application-debuggable\n"):
                self.metadata[path] = bad
                with self.subTest(path=path, bad=bad), self.assertRaises(ValueError):
                    release.check(self.old, self.new)
            self.metadata[path] = original

    def test_partial_or_mismatched_signer_sets(self):
        for bad in ("", certificates("a"), certificates("a", "c"), certificates("a", "a"),
                    certificates("a", "b").replace("b" * 64, "truncated")):
            self.certs[self.new] = bad
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                release.check(self.old, self.new)

    def test_empty_and_oversize_rejected_before_sdk(self):
        with patch.object(release, "MAX_APK", 8), self.assertRaises(ValueError):
            release.inspect(self.new)
        self.new.write_bytes(b"")
        with self.assertRaises(ValueError):
            release.inspect(self.new)
        self.run_sdk.assert_not_called()

    def test_requires_reference_and_fails_closed_on_tool_error(self):
        output = io.StringIO()
        with redirect_stdout(output), redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit):
                release.main([str(self.new)])
            self.run_sdk.side_effect = subprocess.CalledProcessError(1, "apksigner")
            self.assertEqual(release.main(["--previous", str(self.old), str(self.new)]), 1)
        self.assertEqual(output.getvalue(), "")


if __name__ == "__main__":
    unittest.main()
