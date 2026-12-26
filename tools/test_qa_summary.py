"""Exercise report integrity with temporary Kotlin declarations and synthetic Gradle XML."""

from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from qa_summary import report


class SummaryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.src = Path(temp.name)
        self.xml = self.src / "xml"
        self.xml.mkdir()
        (self.src / "testDorsal").mkdir()
        for name in ("LightTest", "HealthTest", "RpcSessionTest", "UsbPortTest"):
            self.source(name)
            self.results(name)
        self.source("UiTest", extra="@Test @Config(sdk = [26, 30])\nfun small() {}")
        self.results("UiTest", ["ok", "small[26]", "small"])
        self.source("MotionPreferenceTest", config="@Config(sdk = [26, 30, 35])")
        self.results("MotionPreferenceTest", ["ok[26]", "ok[30]", "ok"])

    def source(self, name, config="", extra=""):
        (self.src / "testDorsal" / f"{name}.kt").write_text(
            f"package dev.dorsal\n{config}\nclass {name} {{\n@Test fun ok() {{}}\n{extra}\n}}\n",
            encoding="utf-8")

    def results(self, name, cases=("ok",), outcome=None, **override):
        suite = "dev.dorsal." + name
        root = ET.Element("testsuite", name=suite, tests=str(len(cases)), skipped="0", failures="0", errors="0")
        for case in cases:
            row = ET.SubElement(root, "testcase", classname=suite, name=case)
            if outcome:
                ET.SubElement(row, outcome)
                root.set("skipped" if outcome == "skipped" else outcome + "s", "1")
        root.attrib.update(override)
        ET.ElementTree(root).write(self.xml / f"{name}.xml")

    def check_incomplete(self, reason):
        text, complete = report(self.src, self.xml)
        self.assertFalse(complete)
        self.assertIn("INCOMPLETE", text)
        self.assertIn(reason, text)

    def test_complete_inventory_counts_class_and_method_sdk_variants_once(self):
        text, complete = report(self.src, self.xml)
        self.assertTrue(complete, text)
        self.assertIn("10/10 across 6 source suites", text)
        self.assertEqual(text.count("100.0%"), 6)

    def test_bluetooth_cannot_stand_in_for_missing_usb_coverage(self):
        (self.xml / "UsbPortTest.xml").unlink()
        self.check_incomplete("missing suite")
        self.check_incomplete("9/10")
        (self.src / "testDorsal" / "UsbPortTest.kt").unlink()
        self.check_incomplete("No source tests for USB")

    def test_missing_suite_or_filtered_sdk_never_reduces_the_denominator(self):
        self.results("UiTest", ["ok", "small"])
        self.check_incomplete("missing or filtered")
        self.check_incomplete("66.7% INCOMPLETE")
        (self.xml / "HealthTest.xml").unlink()
        self.check_incomplete("missing suite")
        self.check_incomplete("8/10")

    def test_duplicate_cases_empty_suites_and_copied_files_do_not_earn_credit(self):
        self.results("LightTest", ["ok", "ok"])
        self.results("HealthTest", [])
        (self.xml / "copy.xml").write_bytes((self.xml / "RpcSessionTest.xml").read_bytes())
        for reason in ("duplicate case", "empty suite", "duplicate suite", "7/10"):
            self.check_incomplete(reason)

    def test_bad_outcomes_and_disagreeing_counts(self):
        for outcome in ("failure", "error", "skipped"):
            self.results("HealthTest", outcome=outcome)
            self.check_incomplete(outcome)
            self.check_incomplete("9/10")
        self.results("HealthTest", failures="1")
        self.check_incomplete("inconsistent XML counts")

    def test_unknown_stale_and_malformed_results(self):
        self.source("AddedTest")
        self.results("AddedTest")
        self.results("RetiredTest")
        (self.xml / "broken.xml").write_text("<broken>", encoding="utf-8")
        for reason in ("assign a group", "Unexpected suite", "Invalid XML"):
            self.check_incomplete(reason)


if __name__ == "__main__":
    unittest.main()
