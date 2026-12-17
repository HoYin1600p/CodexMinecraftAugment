"""Tests for tools/mc-check/nbt_level_name.py. Run: python -m unittest discover -s tools/tests -p "test_*.py"."""

import gzip
import importlib.util
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

_PATH = Path(__file__).resolve().parents[1] / "mc-check" / "nbt_level_name.py"
_SPEC = importlib.util.spec_from_file_location("nbt_level_name", _PATH)
nbt = importlib.util.module_from_spec(_SPEC)
sys.modules["nbt_level_name"] = nbt
_SPEC.loader.exec_module(nbt)


def _tag(tag: int, name: str, payload: bytes) -> bytes:
    raw = name.encode()
    return bytes([tag]) + struct.pack(">H", len(raw)) + raw + payload


def _string(text: str) -> bytes:
    raw = text.encode()
    return struct.pack(">H", len(raw)) + raw


def build_level(level_name: str | None = "Old Name", with_data: bool = True) -> bytes:
    """A small but varied level.dat: every tag type appears at least once."""
    inner = b""
    inner += _tag(1, "flag", b"\x01")
    inner += _tag(2, "short", struct.pack(">h", -5))
    inner += _tag(3, "DataVersion", struct.pack(">i", 3465))
    inner += _tag(4, "LastPlayed", struct.pack(">q", 1700000000000))
    inner += _tag(5, "f", struct.pack(">f", 1.5))
    inner += _tag(6, "d", struct.pack(">d", 2.25))
    inner += _tag(7, "bytes", struct.pack(">i", 3) + b"\x01\x02\x03")
    inner += _tag(11, "ints", struct.pack(">i", 2) + struct.pack(">ii", 7, 8))
    inner += _tag(12, "longs", struct.pack(">i", 1) + struct.pack(">q", 9))
    inner += _tag(9, "list", bytes([3]) + struct.pack(">i", 2) + struct.pack(">ii", 1, 2))
    inner += _tag(10, "Nested", _tag(8, "inner", _string("keep me")) + b"\x00")
    if level_name is not None:
        inner += _tag(8, "LevelName", _string(level_name))
    inner += _tag(8, "Tail", _string("after"))
    data = _tag(10, "Data", inner + b"\x00") if with_data else b""
    return _tag(10, "", data + b"\x00")


def write_world(root: Path, **kwargs) -> Path:
    world = root / "World"
    world.mkdir()
    (world / "level.dat").write_bytes(gzip.compress(build_level(**kwargs)))
    return world


class NbtLevelNameTests(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def test_round_trip_is_byte_exact(self) -> None:
        raw = build_level()
        name, entries = nbt.loads(raw)
        self.assertEqual(nbt.dumps(name, entries), raw)

    def test_rename_changes_only_the_level_name(self) -> None:
        world = write_world(self.root)
        before = gzip.decompress((world / "level.dat").read_bytes())
        nbt.rename_world(world, "Showcase Alias Test")
        after = gzip.decompress((world / "level.dat").read_bytes())
        self.assertEqual(nbt.read_world_name(world), "Showcase Alias Test")
        # Replacing the name string with the new one must reproduce the new file exactly.
        expected = before.replace(_string("Old Name"), _string("Showcase Alias Test"))
        self.assertEqual(after, expected)

    def test_accepts_level_dat_path_and_unicode(self) -> None:
        world = write_world(self.root)
        name = "Welt über \U0001F600 \u0000 end"
        nbt.rename_world(world / "level.dat", name)
        self.assertEqual(nbt.read_world_name(world), name)

    def test_modified_utf8_encoding(self) -> None:
        self.assertEqual(nbt.encode_mutf8("\u0000"), b"\xc0\x80")
        self.assertEqual(len(nbt.encode_mutf8("\U0001F600")), 6)
        self.assertEqual(nbt.decode_mutf8(nbt.encode_mutf8("aé€\U0001F600")), "aé€\U0001F600")

    def test_adds_missing_level_name(self) -> None:
        world = write_world(self.root, level_name=None)
        self.assertIsNone(nbt.read_world_name(world))
        nbt.rename_world(world, "Added")
        self.assertEqual(nbt.read_world_name(world), "Added")

    def test_missing_data_compound_is_an_error(self) -> None:
        world = write_world(self.root, with_data=False)
        with self.assertRaises(nbt.NbtError):
            nbt.rename_world(world, "x")

    def test_empty_name_and_garbage_are_errors(self) -> None:
        world = write_world(self.root)
        with self.assertRaises(nbt.NbtError):
            nbt.rename_world(world, "")
        (world / "level.dat").write_bytes(gzip.compress(b"\x0a\x00"))
        with self.assertRaises(nbt.NbtError):
            nbt.read_world_name(world)

    def test_cli_set_and_get(self) -> None:
        world = write_world(self.root)
        run = subprocess.run([sys.executable, "-B", str(_PATH), str(world), "CLI Name"], capture_output=True, text=True, check=False)
        self.assertEqual(run.returncode, 0, run.stderr)
        got = subprocess.run([sys.executable, "-B", str(_PATH), "--get", str(world)], capture_output=True, text=True, check=False)
        self.assertEqual(got.stdout.strip(), "CLI Name")
        bad = subprocess.run([sys.executable, "-B", str(_PATH), str(self.root / "missing"), "x"], capture_output=True, text=True, check=False)
        self.assertEqual(bad.returncode, 1)
        usage = subprocess.run([sys.executable, "-B", str(_PATH)], capture_output=True, text=True, check=False)
        self.assertEqual(usage.returncode, 2)


if __name__ == "__main__":
    unittest.main()
