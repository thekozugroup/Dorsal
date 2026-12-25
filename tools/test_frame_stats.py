"""Synthetic profile tables only. No ADB installation or device required."""

from contextlib import redirect_stderr, redirect_stdout
import io
import subprocess
import unittest
from unittest.mock import patch

import frame_stats as stats


def table(*rows):
    return "\r\n".join(("---PROFILEDATA---", *rows, "---PROFILEDATA---", ""))


OLD = "Flags,IntendedVsync,Vsync,FrameCompleted,"
NEW = "Flags,FrameTimelineVsyncId,IntendedVsync,FrameDeadline,FrameCompleted,GpuCompleted,"


class FrameStatsTest(unittest.TestCase):
    def test_mixed_windows_and_unknown_deadlines(self):
        dump = "Janky frames: 999\n" + table(OLD, "0,100,101,110,")
        dump += table(NEW, "0,2,100,120,120,121,", "0,3,140,150,158,159,")
        result = dict(stats.frames(dump))
        self.assertEqual(result, {(100, 110): None, (100, 120): False, (140, 158): True})
        self.assertIn("1/2 (50.0%)", stats.summary(result))
        self.assertIn("unavailable", stats.summary({(100, 110): None}))

    def test_incomplete_and_flagged_rows_are_excluded(self):
        dump = table(NEW, "1,2,100,120,130,", "0,2,100,120,0,", "0,2,100,120,9223372036854775807,",
                     "0,2,100,120,99,", "0,2,torn", "0,3,150,invalid,165,", "0,4,190,0,200,")
        self.assertEqual(dict(stats.frames(dump)), {(150, 165): None, (190, 200): None})
        self.assertEqual(dict(stats.frames(table("Flags,Vsync", "0,100,"))), {})

    def test_nearest_rank_and_integer_nanosecond_precision(self):
        start = 900000000000000000
        rows = {(start + i, start + i + i * 1000000): None for i in range(1, 101)}
        result = stats.summary(rows)
        for value in ("latest 100.00", "p50 50.00", "p90 90.00", "p95 95.00", "p99 99.00"):
            self.assertIn(value, result)

    @patch("frame_stats.time.sleep")
    @patch("frame_stats.capture")
    def test_baseline_and_overlapping_samples(self, capture, sleep):
        a, b, c = "0,100,101,110,", "0,200,201,220,", "0,300,301,330,"
        capture.side_effect = [table(OLD, a), table(OLD, a, b), table(OLD, b, c)]
        self.assertEqual(stats.sample("SERIAL", 2, 1, True), {(200, 220): None, (300, 330): None})
        self.assertEqual(sleep.call_count, 2)

    @patch("frame_stats.subprocess.run")
    def test_only_explicit_target_and_read_only_command(self, run):
        output = io.StringIO()
        with redirect_stderr(output), redirect_stdout(output):
            for args in ([], ["--serial", ""], ["--serial", "s", "--interval", "nan"]):
                with self.assertRaises(SystemExit):
                    stats.main(args)
            run.assert_not_called()
            run.return_value.stdout = "PRIVATE RAW OUTPUT"
            self.assertEqual(stats.main(["--serial", "TEST"]), 1)
            self.assertEqual(run.call_args[0][0],
                             ["adb", "-s", "TEST", "shell", "dumpsys", "gfxinfo", "dev.dorsal", "framestats"])
            run.side_effect = subprocess.TimeoutExpired("PRIVATE RAW OUTPUT", 15)
            self.assertEqual(stats.main(["--serial", "TEST"]), 2)
        self.assertNotIn("PRIVATE RAW OUTPUT", output.getvalue())


if __name__ == "__main__":
    unittest.main()
