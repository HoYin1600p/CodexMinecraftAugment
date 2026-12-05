"""Offline tests for tools/mc-logscan/mc_logscan.py using a synthetic log."""
import io
import json
import os
from contextlib import redirect_stdout
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mc-logscan"))
import mc_logscan

LOG = """[16Oct2026 10:00:00.001] [main/INFO] [minecraft/Main]: Setting user: x
[16Oct2026 10:00:01.002] [main/WARN] [mixin/]: Error loading class: foo/Bar (java.lang.ClassNotFoundException: foo.Bar)
[16Oct2026 10:00:02.003] [main/WARN] [mixin/]: Mixin apply failed examplemod.mixins.json:FooMixin -> net.minecraft.Foo
[16Oct2026 10:00:03.004] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception
java.lang.NullPointerException: boom
\tat com.example.examplemod.Thing.run(Thing.java:10)
\tat net.minecraft.Foo.tick(Foo.java:5)
[16Oct2026 10:00:04.005] [Server thread/ERROR] [minecraft/MinecraftServer]: Other mod failure
java.lang.IllegalStateException: nope
\tat com.other.Stuff.run(Stuff.java:1)
[16Oct2026 10:00:05.006] [main/WARN] [examplemod/]: examplemod is a bit odd
[16Oct2026 10:00:06.007] [main/WARN] [noisy/]: unrelated warning
[16Oct2026 10:00:07.008] [main/ERROR] [ModernFix/]: jeresources chatter 12
---- Minecraft Crash Report ----
"""


class ScanTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.log = os.path.join(self.dir.name, "latest.log")
        Path(self.log).write_text(LOG.replace("\t", "\t"), encoding="utf-8")

    def tearDown(self):
        self.dir.cleanup()

    def run_tool(self, *args):
        buf = io.StringIO()
        with redirect_stdout(buf):
            code = mc_logscan.main(list(args))
        return code, buf.getvalue()

    def result(self, *args):
        code, out = self.run_tool(*args, "--json")
        self.assertEqual(code, 0)
        return json.loads(out)

    def kinds(self, r):
        return sorted(f["kind"] for f in r["findings"])

    def test_kinds_without_mod(self):
        r = self.result(self.log)
        self.assertEqual(r["counts"]["class"], 1)
        self.assertEqual(r["counts"]["mixin"], 1)
        self.assertEqual(r["counts"]["crash"], 1)
        self.assertEqual(r["counts"]["exception"], 2)
        self.assertNotIn("warn", r["counts"])  # default WARN filter is 'mixin' and those became hard findings

    def test_mod_filter_keeps_only_named_entries_and_frames(self):
        r = self.result(self.log, "--mod", "examplemod")
        kinds = self.kinds(r)
        self.assertIn("mixin", kinds)
        self.assertIn("warn", kinds)
        self.assertNotIn("class", kinds)
        exc = [f for f in r["findings"] if f["kind"] == "exception"]
        self.assertEqual(len(exc), 1)
        self.assertTrue(exc[0]["modFrames"][0].startswith("at com.example.examplemod"))
        self.assertFalse(any("Other mod" in f["raw"] or "IllegalState" in f["raw"] for f in r["findings"]))

    def test_noise_drops_errors_not_hard(self):
        r = self.result(self.log, "--noise", "jeresources", "--noise", "IllegalState")
        self.assertFalse(any("jeresources" in f["raw"] for f in r["findings"]))
        self.assertEqual(r["counts"]["exception"], 1)
        self.assertEqual(r["counts"]["crash"], 1)

    def test_since_offset_reads_only_new_bytes(self):
        raw = Path(self.log).read_bytes()
        mark = len(raw)
        with open(self.log, "ab") as fh:
            fh.write(b"[16Oct2026 10:01:00.000] [main/ERROR] [x/]: fresh error 5\n")
        r = self.result(self.log, "--since-offset", str(mark))
        self.assertEqual([f["kind"] for f in r["findings"]], ["error"])
        self.assertEqual(r["offsets"][self.log]["from"], mark)
        # an offset past the end (rotated log) reads from the start
        r = self.result(self.log, "--since-offset", "999999999")
        self.assertEqual(r["offsets"][self.log]["from"], 0)

    def test_baseline_shows_only_new(self):
        base = os.path.join(self.dir.name, "base.log")
        Path(base).write_text(LOG.replace("\t", "\t"), encoding="utf-8")
        with open(self.log, "a", encoding="utf-8") as fh:
            fh.write("[16Oct2026 10:02:00.000] [main/WARN] [mixin/]: Mixin apply failed other.mixins.json:Bar -> net.Bar\n")
            fh.write("[16Oct2026 10:02:01.000] [main/WARN] [mixin/]: Error loading class: foo/Bar (java.lang.ClassNotFoundException: foo.Bar)\n")
        r = self.result(self.log, "--baseline", base)
        self.assertEqual(self.kinds(r), ["class", "mixin"])  # one extra of each; the originals are suppressed
        self.assertGreater(r["baselineSuppressed"], 0)

    def test_legacy_out_and_txt_formats(self):
        out = os.path.join(self.dir.name, "scan.json")
        txt = os.path.join(self.dir.name, "scan.txt")
        code, _ = self.run_tool("--log", self.log, "--out", out, "--txt", txt)
        self.assertEqual(code, 0)
        data = json.loads(Path(out).read_text(encoding="utf-8"))
        self.assertEqual(sorted(data), ["errors", "hard", "warns"])
        self.assertEqual(len(data["hard"]), 3)
        self.assertTrue(Path(txt).read_text(encoding="utf-8").startswith("hard=3 errors="))

    def test_fail_flag_and_missing_log(self):
        code, _ = self.run_tool(self.log, "--fail")
        self.assertEqual(code, 1)
        self.assertEqual(self.run_tool(os.path.join(self.dir.name, "nope.log"))[0], 2)

    def test_crash_dir(self):
        cd = os.path.join(self.dir.name, "crash-reports")
        os.makedirs(cd)
        Path(cd, "crash-2026-10-16_10.00.00-client.txt").write_text(
            "---- Minecraft Crash Report ----\nDescription: Ticking entity examplemod\n", encoding="utf-8")
        r = self.result(self.log, "--crash-dir", cd)
        self.assertEqual(r["counts"]["crash"], 2)


if __name__ == "__main__":
    unittest.main()
