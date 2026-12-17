"""Synthetic offline world tests; no Minecraft installation or packages needed."""

from contextlib import redirect_stdout, redirect_stderr
import gzip
import io
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from mcworld import anvil, mcworld, nbt, snbt


def state(name, **properties):
    result = nbt.compound(Name=nbt.Tag(8, name))
    if properties:
        result.value["Properties"] = nbt.Tag(10, {key: nbt.Tag(8, value) for key, value in properties.items()})
    return result


class NBTTests(unittest.TestCase):
    def test_all_tag_types_modified_utf8_and_empty_lists(self):
        tags = {
            "byte": nbt.Tag(1, -128), "short": nbt.Tag(2, -32768),
            "int": nbt.Tag(3, -2147483648), "long": nbt.Tag(4, -(1 << 63)),
            "float": nbt.Tag(5, 1.25), "double": nbt.Tag(6, -3.5),
            "bytes": nbt.Tag(7, b"\x00\x80\xff"),
            "string": nbt.Tag(8, "nul\0 accented é astral \U0001f642 lone \ud800"),
            "list": nbt.list_tag([nbt.Tag(3, 1), nbt.Tag(3, 2)], 3),
            "compound": nbt.compound(nested=nbt.Tag(8, "text")),
            "ints": nbt.Tag(11, [-2147483648, 2147483647]),
            "longs": nbt.Tag(12, [-(1 << 63), (1 << 63) - 1]),
        }
        for kind in range(13):
            tags[f"empty_{kind}"] = nbt.list_tag([], kind)
        root = nbt.Tag(10, tags)
        self.assertEqual(nbt.loads(nbt.dumps(root, "root\0\U0001f642")), ("root\0\U0001f642", root))
        self.assertEqual(nbt.loads(nbt.dumps(nbt.Tag(0, None))), ("", nbt.Tag(0, None)))
        encoded = nbt.encode_string("\0\U0001f642")
        self.assertEqual(encoded[2:4], b"\xc0\x80")
        self.assertEqual(len(encoded) - 2, 8)  # astral = two three-byte surrogate units
        for kind in (7, 11, 12):
            empty = nbt.Tag(kind, b"" if kind == 7 else [])
            self.assertEqual(nbt.loads(nbt.dumps(empty))[1], empty)

    def test_malformed_input_and_invalid_lists(self):
        raw = nbt.dumps(nbt.compound(text=nbt.Tag(8, "abc")))
        for broken in (raw[:-1], raw + b"junk", b"\x08\x00\x00\x00\x02\xf0\x90"):
            with self.assertRaises(ValueError):
                nbt.loads(broken)
        for broken in (b"\xc1\x81", b"\xe0\x80\x81", b"\xc2x", b"\xff"):
            with self.assertRaises(ValueError):
                nbt.decode_string(broken)
        with self.assertRaises(ValueError):
            nbt.dumps(nbt.list_tag([nbt.Tag(8, "x")], 3))
        with self.assertRaises(ValueError):
            nbt.dumps(nbt.compound(end=nbt.Tag(0, None)))


class PaletteRegionTests(unittest.TestCase):
    def test_palette_bit_widths_and_signed_longs(self):
        for size in (1, 2, 16, 17, 32, 33, 65, 257, 4096):
            for padded in (False, True):
                with self.subTest(size=size, padded=padded):
                    values = [(index * 37) % size for index in range(4096)]
                    packed = anvil.pack_indices(values, size, padded=padded)
                    self.assertEqual(anvil.unpack_indices(packed, size, padded=padded), values)
                    self.assertTrue(all(-(1 << 63) <= value < 1 << 63 for value in packed))
        with self.assertRaises(ValueError):
            anvil.unpack_indices([], 2)
        with self.assertRaises(ValueError):
            anvil.pack_indices([2], 2)
        with self.assertRaises(ValueError):
            anvil.unpack_indices([15] * 256, 2)

    def test_state_properties_round_trip(self):
        palette = [state("minecraft:oak_log", axis=axis) for axis in ("x", "y", "z")]
        states = [palette[index % 3] for index in range(4096)]
        container = anvil.encode_states(states)
        self.assertEqual(len(container.value["palette"].value), 3)
        self.assertEqual(anvil.decode_states(container), states)
        self.assertNotIn("data", anvil.encode_states([palette[0]] * 4096).value)

    def test_region_records_compression_and_validation(self):
        region = anvil.Region(bytes(8192))
        raw = nbt.dumps(nbt.compound(value=nbt.Tag(3, 123)), "chunk")
        for index, record in enumerate((b"\x01" + gzip.compress(raw),
                                        b"\x02" + zlib.compress(raw), b"\x03" + raw)):
            region.records[index] = record
            region.timestamps[index] = 42 + index
        loaded = anvil.Region(region.to_bytes())
        self.assertEqual(loaded.records, region.records)
        self.assertEqual(loaded.timestamps, region.timestamps)
        for x in range(3):
            self.assertEqual(loaded.get_chunk(x, 0), nbt.loads(raw))
        self.assertIsNone(loaded.get_chunk(5, 5))
        loaded.set_chunk(1, 0, nbt.compound(value=nbt.Tag(3, 999)), timestamp=100)
        self.assertEqual(loaded.records[0], region.records[0])
        self.assertEqual(loaded.timestamps[0], 42)
        region.records[0] = b"\x82"
        with self.assertRaisesRegex(ValueError, "External"):
            anvil.Region(region.to_bytes())
        region.records[0] = b"\x04payload"
        with self.assertRaisesRegex(ValueError, "Unsupported"):
            anvil.Region(region.to_bytes())
        region.records[0] = b"\x03" + raw
        broken = bytearray(region.to_bytes())
        broken[4:8] = broken[0:4]
        with self.assertRaisesRegex(ValueError, "Overlapping"):
            anvil.Region(broken)


class SNBTTests(unittest.TestCase):
    def test_values_and_paths(self):
        text = '''{a:1b,b:-2s,c:3,d:4L,e:1.25f,f:1e2d,g:"hi\\nthere",h:true,
                   i:[B; -1b, 0b],j:[I; 1,-2],k:[L; 3L],l:[{name:'x'}],
                   id:minecraft:chest,empty:[]}'''
        root = snbt.parse(text)
        self.assertEqual([root.value[key].type for key in "abcdefg"], [1, 2, 3, 4, 5, 6, 8])
        self.assertEqual(root.value["i"].value, b"\xff\x00")
        self.assertEqual(snbt.parse(snbt.format_tag(root)), root)
        snbt.set_path(root, "l[0].name", snbt.parse('"new"'))
        snbt.set_path(root, '["literal.key"]', snbt.parse("2"))
        snbt.set_path(root, "i[0]", snbt.parse("3b"))
        self.assertEqual(root.value["l"].value[0].value["name"].value, "new")
        self.assertEqual(root.value["literal.key"].value, 2)
        self.assertEqual(root.value["i"].value, b"\x03\x00")
        for path in ("missing.child", "l[9]", "l[0]oops", "a.", ""):
            with self.assertRaises(ValueError):
                snbt.set_path(root, path, snbt.parse("1"))
        with self.assertRaises(ValueError):
            snbt.set_path(root, "l[0]", snbt.parse("1"))

    def test_bad_values_refused(self):
        for value in ("", "[1,2b]", "[B;1]", "{a:1,}", "[1,]", "1 garbage",
                      "{a:1,a:2}", "{a:}", "'unterminated", "nanf"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                snbt.parse(value)
        for value in ("128b", "[B;128b]", "[B;-129b]", "[I;2147483648]", "[L;9223372036854775808L]"):
            with self.subTest(value=value), self.assertRaises(struct.error):
                snbt.parse(value)


class WorldTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.base = Path(self.temporary.name).resolve()
        self.world = self.base / "world"
        self.world.mkdir()
        root = nbt.compound(Data=nbt.compound(LevelName=nbt.Tag(8, "Original"),
                                             DataVersion=nbt.Tag(3, 5000),
                                             Extra=nbt.Tag(8, "keep\0\U0001f642")))
        self.level_raw = gzip.compress(nbt.dumps(root, "level-root"), mtime=123)
        (self.world / "level.dat").write_bytes(self.level_raw)
        self.x, self.y, self.z = -17, -1, 32
        self.make_region("dimensions/minecraft/overworld/region")

    def make_region(self, relative, legacy=False):
        directory = self.world / relative
        directory.mkdir(parents=True, exist_ok=True)
        air = state("minecraft:air")
        states = [air] * 4096
        states[anvil.block_index(self.x, self.y, self.z)] = state("minecraft:chest", facing="north")
        container = anvil.encode_states(states)
        if legacy:
            # Use a >4-bit palette to exercise continuous packing across words.
            palette = [air] + [state(f"minecraft:test_{index}") for index in range(16)]
            palette[1] = states[anvil.block_index(self.x, self.y, self.z)]
            indices = [0] * 4096
            indices[anvil.block_index(self.x, self.y, self.z)] = 1
            section = nbt.compound(Y=nbt.Tag(1, -1), Palette=nbt.list_tag(palette),
                                   BlockStates=nbt.Tag(12, anvil.pack_indices(indices, len(palette), padded=False)))
        else:
            section = nbt.compound(Y=nbt.Tag(1, -1), block_states=container)
        entity = nbt.compound(id=nbt.Tag(8, "minecraft:chest"), x=nbt.Tag(3, self.x),
                              y=nbt.Tag(3, self.y), z=nbt.Tag(3, self.z),
                              Items=nbt.list_tag([nbt.compound(Slot=nbt.Tag(1, 0),
                                  Count=nbt.Tag(1, 1), id=nbt.Tag(8, "minecraft:stone"))]))
        if legacy:
            root = nbt.compound(DataVersion=nbt.Tag(3, 2200),
                                Level=nbt.compound(Sections=nbt.list_tag([section]),
                                                    TileEntities=nbt.list_tag([entity])))
        else:
            root = nbt.compound(DataVersion=nbt.Tag(3, 5000), sections=nbt.list_tag([section]),
                                block_entities=nbt.list_tag([entity]))
        region = anvil.Region(bytes(8192))
        region.set_chunk(self.x // 16, self.z // 16, root, "chunk-root", timestamp=123)
        region.set_chunk(-32, 0, nbt.compound(sections=nbt.list_tag()), "untouched", timestamp=456)
        path = directory / "r.-1.0.mca"
        path.write_bytes(region.to_bytes())
        return path

    def cli(self, *args):
        out, err = io.StringIO(), io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            code = mcworld.main(list(map(str, args)))
        return code, out.getvalue(), err.getvalue()

    def test_block_negative_coordinates_properties_and_missing(self):
        view = mcworld.World(self.world)
        found = view.block(self.x, self.y, self.z)
        self.assertEqual(anvil.state_key(found), ("minecraft:chest", (("facing", "north"),)))
        self.assertEqual(anvil.state_key(view.block(self.x - 1, self.y, self.z))[0], "minecraft:air")
        self.assertEqual(anvil.state_key(view.block(self.x, 40, self.z))[0], "minecraft:air")
        self.assertIsNone(view.block(10000, 64, 0))

    def test_layout_detection_classic_modern_and_nested_custom(self):
        for directory in ("region", "DIM-1/region", "DIM1/region", "dimensions/example/deep/cave/region"):
            (self.world / directory).mkdir(parents=True)
        found = mcworld.dimensions(self.world)
        self.assertEqual(set(found), {"minecraft:overworld", "minecraft:the_nether",
                                      "minecraft:the_end", "example:deep/cave"})
        self.assertEqual(found["minecraft:overworld"], self.world / "dimensions/minecraft/overworld/region")
        self.make_region("DIM-1/region", legacy=True)
        found = mcworld.World(self.world, "minecraft:the_nether").block(self.x, self.y, self.z)
        self.assertEqual(anvil.state_key(found)[0], "minecraft:chest")
        self.make_region("region")
        with self.assertRaisesRegex(ValueError, "Ambiguous"):
            mcworld.dimensions(self.world)

    def test_classic_overworld_only(self):
        directory = self.world / "dimensions/minecraft/overworld/region"
        directory.rename(self.world / "region")
        self.assertEqual(mcworld.dimensions(self.world), {"minecraft:overworld": self.world / "region"})
        self.assertEqual(anvil.state_key(mcworld.World(self.world).block(self.x, self.y, self.z))[0], "minecraft:chest")

    def test_rename_gzip_preserved_and_backup_exact(self):
        backup = mcworld.rename_world(self.world, "New\0\U0001f642")
        self.assertEqual(backup.read_bytes(), self.level_raw)
        self.assertEqual(backup.parent, self.base / "world.backups")
        name, root, compressed, _ = mcworld.read_nbt(self.world / "level.dat")
        self.assertTrue(compressed)
        self.assertEqual(name, "level-root")
        self.assertEqual(root.value["Data"].value["LevelName"].value, "New\0\U0001f642")
        self.assertEqual(root.value["Data"].value["Extra"].value, "keep\0\U0001f642")
        second = mcworld.rename_world(self.world, "Second")
        self.assertNotEqual(second, backup)
        self.assertEqual(backup.read_bytes(), self.level_raw)

    def test_rename_raw_nbt_and_backup_directory(self):
        _, root, _, _ = mcworld.read_nbt(self.world / "level.dat")
        original = nbt.dumps(root)
        (self.world / "level.dat").write_bytes(original)
        backup = mcworld.rename_world(self.world, "Raw", backup_dir=self.base / "custom")
        self.assertEqual(backup.parent, self.base / "custom")
        self.assertEqual(backup.read_bytes(), original)
        self.assertFalse(mcworld.read_nbt(self.world / "level.dat")[2])

    def test_edit_round_trip_preserves_untouched_chunk_and_backup(self):
        view = mcworld.World(self.world)
        path, region, _, _ = view.block_entity(self.x, self.y, self.z)
        original = path.read_bytes()
        original_records = region.records.copy()
        edited, backup = mcworld.edit_entity(self.world, self.x, self.y, self.z,
                                            ["Items[0].Count=12b", 'CustomName=\'{"text":"Box"}\''])
        self.assertEqual(edited.value["Items"].value[0].value["Count"], nbt.Tag(1, 12))
        self.assertEqual(backup.read_bytes(), original)
        self.assertEqual(backup.parent.relative_to(self.base / "world.backups"),
                         Path("dimensions/minecraft/overworld/region"))
        saved = mcworld.World(self.world).block_entity(self.x, self.y, self.z)
        self.assertEqual(saved[3], edited)
        self.assertEqual(saved[2][0], "chunk-root")
        self.assertEqual(saved[1].records[0], original_records[0])
        self.assertEqual(saved[1].timestamps[0], 456)

    def test_edit_legacy_entity(self):
        path = self.make_region("DIM-1/region", legacy=True)
        original = path.read_bytes()
        edited, backup = mcworld.edit_entity(self.world, self.x, self.y, self.z,
                                            ["Items[0].Count=5b"], dimension="minecraft:the_nether")
        self.assertEqual(backup.read_bytes(), original)
        self.assertEqual(mcworld.World(self.world, "minecraft:the_nether").block_entity(self.x, self.y, self.z)[3], edited)

    def test_legacy_padded_palette_and_modern_dimensions(self):
        path = self.make_region("DIM-1/region", legacy=True)
        region = anvil.Region.read(path)
        name, root = region.get_chunk(self.x // 16, self.z // 16)
        section = mcworld.sections(root)[0].value
        size = len(section["Palette"].value)
        indices = anvil.unpack_indices(section["BlockStates"].value, size, padded=False)
        section["BlockStates"] = nbt.Tag(12, anvil.pack_indices(indices, size))
        root.value["DataVersion"] = nbt.Tag(3, 2566)
        region.set_chunk(self.x // 16, self.z // 16, root, name)
        path.write_bytes(region.to_bytes())
        found = mcworld.World(self.world, "minecraft:the_nether").block(self.x, self.y, self.z)
        self.assertEqual(anvil.state_key(found)[0], "minecraft:chest")
        (self.world / "DIM-1/region").rename(self.world / "dimensions/minecraft/the_nether")
        # Restore the directory shape after moving the synthetic region files.
        nether = self.world / "dimensions/minecraft/the_nether"
        (nether / "region").mkdir()
        for file in nether.glob("*.mca"):
            file.rename(nether / "region" / file.name)
        self.make_region("dimensions/minecraft/the_end/region")
        for identifier in ("minecraft:the_nether", "minecraft:the_end"):
            found = mcworld.World(self.world, identifier).block(self.x, self.y, self.z)
            self.assertEqual(anvil.state_key(found)[0], "minecraft:chest")

    def test_edit_cli_round_trip(self):
        code, output, error = self.cli("edit-be", self.world, self.x, self.y, self.z,
                                       "--set", "Items[0].Count=7b", "--set", 'CustomName="Box"',
                                       "--backup-dir", self.base / "cli-backups")
        self.assertEqual(code, 0, error)
        self.assertIn("Saved; backup:", output)
        entity = mcworld.World(self.world).block_entity(self.x, self.y, self.z)[3]
        self.assertEqual(entity.value["Items"].value[0].value["Count"].value, 7)
        self.assertEqual(entity.value["CustomName"].value, "Box")
        self.assertEqual(len(list((self.base / "cli-backups").rglob("*.bak"))), 1)

    def test_dry_run_invalid_edits_and_read_commands_do_not_write(self):
        def snapshot():
            return {str(path.relative_to(self.base)): path.read_bytes()
                    for path in self.base.rglob("*") if path.is_file()}
        original = snapshot()
        edited, backup = mcworld.edit_entity(self.world, self.x, self.y, self.z,
                                            ["Items[0].Count=4b"], dry_run=True)
        self.assertIsNone(backup)
        self.assertEqual(edited.value["Items"].value[0].value["Count"].value, 4)
        for command in (("info", self.world), ("nbt", self.world / "level.dat"),
                        ("block", self.world, self.x, self.y, self.z, "--around", 1),
                        ("block-entity", self.world, self.x, self.y, self.z, "--json"),
                        ("find", self.world, "--id", "minecraft:chest")):
            self.assertEqual(self.cli(*command)[0], 0)
        self.assertEqual(snapshot(), original)
        for edit in ("Items[0].Count=128b", "missing.child=1", "Items[10].Count=1b", "bad"):
            self.assertEqual(self.cli("edit-be", self.world, self.x, self.y, self.z, "--set", edit)[0], 2)
        self.assertEqual(snapshot(), original)
        self.assertFalse((self.base / "world.backups").exists())

    def test_find_bounds_limit_and_cli_outputs(self):
        results = list(mcworld.find(self.world, "minecraft:chest"))
        self.assertEqual([item["kind"] for item in results], ["block_entity", "block"])
        for item in results:
            self.assertEqual((item["x"], item["y"], item["z"]), (self.x, self.y, self.z))
        self.assertEqual(len(list(mcworld.find(self.world, "minecraft:chest", limit=1))), 1)
        self.assertEqual(list(mcworld.find(self.world, "minecraft:chest", bounds=(0, 0, 0, 0))), [])
        self.assertEqual(len(list(mcworld.find(self.world, "minecraft:chest", bounds=(-1, 0, -1, 0)))), 2)
        code, output, _ = self.cli("info", self.world)
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(output), {"level_name": "Original", "data_version": 5000,
                                            "dimensions": {"minecraft:overworld": 1}, "region_count": 1})
        code, output, _ = self.cli("block", self.world, self.x, self.y, self.z, "--around", 1)
        self.assertEqual(code, 0)
        self.assertEqual(len(output.splitlines()), 27)
        self.assertEqual(self.cli("find", self.world, "--id", "minecraft:chest", "--region-bounds", 1, 0, -1, 0)[0], 2)
        self.assertEqual(self.cli("block-entity", self.world, 999, 0, 0)[0], 2)

    def test_direct_cli_entrypoint_and_raw_nbt(self):
        cli = Path(mcworld.__file__)
        result = subprocess.run([sys.executable, "-B", str(cli), "info", str(self.world)],
                                capture_output=True, text=True, timeout=20, check=False)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["level_name"], "Original")
        raw = self.base / "test.nbt"
        raw.write_bytes(nbt.dumps(nbt.compound(example=nbt.Tag(4, 123))))
        code, output, _ = self.cli("nbt", raw)
        self.assertEqual(code, 0)
        self.assertIn("123L", output)

    def test_failed_atomic_replace_leaves_original_and_backup(self):
        with patch.object(mcworld.os, "replace", side_effect=OSError("simulated failure")):
            code, _, error = self.cli("rename", self.world, "New")
        self.assertEqual(code, 2)
        self.assertIn("simulated failure", error)
        self.assertEqual((self.world / "level.dat").read_bytes(), self.level_raw)
        backups = list((self.base / "world.backups").rglob("*.bak"))
        self.assertEqual(len(backups), 1)
        self.assertEqual(backups[0].read_bytes(), self.level_raw)
        self.assertEqual(list(self.world.rglob("*.tmp")), [])

    def test_changed_original_refused_before_backup(self):
        path = self.world / "level.dat"
        with self.assertRaisesRegex(ValueError, "changed"):
            mcworld.replace_with_backup(path, b"new", b"not the original", self.world)
        self.assertFalse((self.base / "world.backups").exists())

    def test_session_lock_stale_live_force_and_dry_run(self):
        lock = self.world / "session.lock"
        lock.write_bytes(b"\xe2\x98\x83")
        # Hold the actual Java-style record lock in a different process.
        script = """import os,sys
stream=open(sys.argv[1], 'r+b')
if os.name == 'nt':
 import msvcrt
 msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
else:
 import fcntl
 fcntl.lockf(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
print('locked', flush=True)
sys.stdin.readline()
stream.close()
"""
        process = subprocess.Popen([sys.executable, "-B", "-c", script, str(lock)],
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, text=True)
        try:
            self.assertEqual(process.stdout.readline().strip(), "locked")
            self.assertEqual(self.cli("rename", self.world, "Refused")[0], 2)
            self.assertEqual((self.world / "level.dat").read_bytes(), self.level_raw)
            self.assertFalse((self.base / "world.backups").exists())
            self.assertEqual(self.cli("edit-be", self.world, self.x, self.y, self.z,
                                      "--set", "Items[0].Count=2b", "--dry-run")[0], 0)
            self.assertEqual(self.cli("edit-be", self.world, self.x, self.y, self.z,
                                      "--set", "Items[0].Count=2b")[0], 2)
            self.assertEqual(self.cli("rename", self.world, "Forced", "--force")[0], 0)
        finally:
            process.communicate("release\n", timeout=10)
        self.assertEqual(self.cli("rename", self.world, "Stale accepted")[0], 0)
        self.assertEqual(lock.read_bytes(), b"\xe2\x98\x83")


if __name__ == "__main__":
    unittest.main()
