"""Offline tests for mcworld gamerule / level-dat / json-set (synthetic files only)."""

from contextlib import redirect_stdout, redirect_stderr
import gzip
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from mcworld import jsonset, mcworld, nbt


def run(*args):
    out, err = io.StringIO(), io.StringIO()
    with redirect_stdout(out), redirect_stderr(err):
        code = mcworld.main([str(a) for a in args])
    return code, out.getvalue(), err.getvalue()


class LevelDatTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.world = Path(self.tmp.name) / "world"
        self.world.mkdir()
        root = nbt.compound(Data=nbt.compound(
            LevelName=nbt.Tag(8, "Orig"), SpawnX=nbt.Tag(3, 5), allowCommands=nbt.Tag(1, 0),
            Time=nbt.Tag(4, 10), Gravity=nbt.Tag(6, 1.5),
            GameRules=nbt.compound(doDaylightCycle=nbt.Tag(8, "true"))))
        (self.world / "level.dat").write_bytes(gzip.compress(nbt.dumps(root, ""), mtime=0))
        self.backups = Path(self.tmp.name) / "bk"

    def level(self):
        return mcworld.read_nbt(self.world / "level.dat")[1]

    def test_gamerule_list_get_set_and_create(self):
        self.assertEqual(json.loads(run("gamerule", self.world)[1]), {"doDaylightCycle": "true"})
        self.assertEqual(run("gamerule", self.world, "doDaylightCycle")[1].strip(), "true")
        self.assertEqual(run("gamerule", self.world, "doDaylightCycle", "false", "--backup-dir", self.backups)[0], 0)
        self.assertEqual(run("gamerule", self.world, "doDaylightCycle")[1].strip(), "false")
        self.assertEqual(run("gamerule", self.world, "customRule", "7", "--backup-dir", self.backups)[0], 0)
        self.assertEqual(run("gamerule", self.world, "customRule")[1].strip(), "7")
        self.assertEqual(run("gamerule", self.world, "missing")[0], 2)
        self.assertEqual(len(list(self.backups.rglob("*.bak"))), 2)

    def test_gamerule_dry_run_changes_nothing(self):
        before = (self.world / "level.dat").read_bytes()
        self.assertEqual(run("gamerule", self.world, "x", "1", "--dry-run")[0], 0)
        self.assertEqual((self.world / "level.dat").read_bytes(), before)

    def test_gamerule_creates_missing_container(self):
        _, root, _, original = mcworld.read_nbt(self.world / "level.dat")
        del root.value["Data"].value["GameRules"]
        (self.world / "level.dat").write_bytes(gzip.compress(nbt.dumps(root, ""), mtime=0))
        self.assertEqual(run("gamerule", self.world, "a", "b", "--backup-dir", self.backups)[0], 0)
        self.assertEqual(run("gamerule", self.world, "a")[1].strip(), "b")

    def test_level_dat_keeps_stored_types(self):
        for path, value in (("Data.SpawnX", "100"), ("Data.allowCommands", "1"), ("Data.Time", "99"), ("Data.Gravity", "2")):
            self.assertEqual(run("level-dat", "set", self.world, path, value, "--backup-dir", self.backups)[0], 0)
        data = self.level().value["Data"].value
        self.assertEqual([(data[k].type, data[k].value) for k in ("SpawnX", "allowCommands", "Time", "Gravity")],
                         [(3, 100), (1, 1), (4, 99), (6, 2.0)])
        self.assertEqual(run("level-dat", "set", self.world, "Data.allowCommands", "300", "--backup-dir", self.backups)[0], 2)

    def test_level_dat_strings_and_type_change(self):
        self.assertEqual(run("level-dat", "set", self.world, "Data.LevelName", "My World", "--backup-dir", self.backups)[0], 0)
        self.assertEqual(run("level-dat", "get", self.world, "Data.LevelName", "--json")[1].strip(), '"My World"')
        self.assertEqual(run("level-dat", "set", self.world, "Data.SpawnX", "abc", "--backup-dir", self.backups)[0], 2)
        self.assertEqual(run("level-dat", "set", self.world, "Data.SpawnX", '"abc"', "--backup-dir", self.backups)[0], 2)
        self.assertEqual(run("level-dat", "set", self.world, "Data.SpawnX", '"abc"', "--allow-type-change",
                             "--backup-dir", self.backups)[0], 0)

    def test_level_dat_accepts_file_path_and_reports_missing(self):
        self.assertIn("Orig", run("level-dat", "get", self.world / "level.dat", "Data.LevelName")[1])
        self.assertEqual(run("level-dat", "get", self.world, "Data.Nope")[0], 2)

    def test_round_trip_is_stable(self):
        before = (self.world / "level.dat").read_bytes()
        run("level-dat", "set", self.world, "Data.SpawnX", "5", "--backup-dir", self.backups)
        self.assertEqual((self.world / "level.dat").read_bytes(), before)  # same value, same gzip(mtime=0) bytes


JSON_TEXT = (
    '{\r\n'
    '  // pillar comment\r\n'
    '  "a": 1,      // trailing comment\r\n'
    '  "mode": "standard",\r\n'
    '  "nested": { "x": [1, 2, {"y": "keep"}], "z": true },\r\n'
    '  "last": 3\r\n'
    '}\r\n')


class JsonSetTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.file = Path(self.tmp.name) / "cfg.json"
        self.file.write_bytes(JSON_TEXT.encode())

    def text(self):
        return self.file.read_bytes().decode()

    def test_replace_changes_only_the_value(self):
        self.assertEqual(run("json-set", self.file, "mode", "strict")[0], 0)
        self.assertEqual(self.text(), JSON_TEXT.replace('"standard"', '"strict"'))

    def test_numbers_bools_nested_and_array_paths(self):
        run("json-set", self.file, "a", "25")
        run("json-set", self.file, "nested.z", "false")
        run("json-set", self.file, "nested.x[2].y", "changed")
        run("json-set", self.file, "nested.x.0", "9")
        expect = (JSON_TEXT.replace('"a": 1,', '"a": 25,').replace('"z": true', '"z": false')
                  .replace('"keep"', '"changed"').replace('[1, 2', '[9, 2'))
        self.assertEqual(self.text(), expect)

    def test_string_flag_and_json_object_value(self):
        run("json-set", self.file, "a", "7", "--string")
        self.assertIn('"a": "7",', self.text())
        run("json-set", self.file, "nested.z", '{"k": [1, 2]}')
        self.assertIn('"z": {"k": [1, 2]}', self.text())

    def test_insert_missing_last_key_keeps_style_and_order(self):
        self.assertEqual(run("json-set", self.file, "added", "true")[0], 0)
        self.assertEqual(self.text(), JSON_TEXT.replace('"last": 3\r\n', '"last": 3,\r\n  "added": true\r\n'))

    def test_insert_into_empty_object_and_missing_intermediate(self):
        self.file.write_bytes(b'{\n  "o": {}\n}\n')
        self.assertEqual(run("json-set", self.file, "o.k", "1")[0], 0)
        self.assertEqual(self.text(), '{\n  "o": {\n    "k": 1\n  }\n}\n')
        self.assertEqual(run("json-set", self.file, "missing.k", "1")[0], 2)

    def test_bom_and_dry_run_and_backup(self):
        raw = b"\xef\xbb\xbf" + JSON_TEXT.encode()
        self.file.write_bytes(raw)
        run("json-set", self.file, "a", "2", "--dry-run")
        self.assertEqual(self.file.read_bytes(), raw)
        run("json-set", self.file, "a", "2", "--backup-dir", Path(self.tmp.name) / "bk")
        self.assertTrue(self.file.read_bytes().startswith(b"\xef\xbb\xbf"))
        self.assertEqual(len(list((Path(self.tmp.name) / "bk").glob("*.bak"))), 1)

    def test_json_get(self):
        code, out, _ = run("json-get", self.file, "nested.x[2]")
        self.assertEqual((code, out.strip()), (0, '{"y": "keep"}'))
        self.assertEqual(run("json-get", self.file, "nope")[0], 2)

    def test_key_with_dot_and_comment_in_value_position(self):
        self.file.write_bytes(b'{"a.b": 1, "c": /* hi */ 2}')
        run("json-set", self.file, '["a.b"]', "5")
        run("json-set", self.file, "c", "6")
        self.assertEqual(self.text(), '{"a.b": 5, "c": /* hi */ 6}')


if __name__ == "__main__":
    unittest.main()
