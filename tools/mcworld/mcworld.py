"""Inspect and edit saved Minecraft Java worlds offline (Python 3.11+, stdlib)."""

import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import gzip
import json
import os
from pathlib import Path
import re
import shutil
import struct
import sys
import tempfile
import uuid
import zlib

try:
    from . import anvil, jsonset, nbt, snbt
except ImportError:  # python -B tools/mcworld/mcworld.py ...
    import anvil
    import jsonset
    import nbt
    import snbt


def read_nbt(path):
    raw = Path(path).read_bytes()
    compressed = raw.startswith(b"\x1f\x8b")
    name, root = nbt.loads(gzip.decompress(raw) if compressed else raw)
    return name, root, compressed, raw


def compound_values(tag):
    if tag.type != 10:
        raise ValueError("Expected an NBT compound")
    return tag.value


def dimensions(world):
    """Map dimension IDs to existing classic or namespaced region directories."""
    world = Path(world)
    found = {}

    def add(identifier, path):
        if not path.is_dir():
            return
        if identifier in found:
            previous = found[identifier]
            if any(previous.glob("r.*.*.mca")) and any(path.glob("r.*.*.mca")):
                raise ValueError(f"Ambiguous dimension {identifier}: {previous} and {path}")
            if any(previous.glob("r.*.*.mca")):
                return
        found[identifier] = path

    for identifier, relative in (("minecraft:overworld", "region"),
                                 ("minecraft:the_nether", "DIM-1/region"),
                                 ("minecraft:the_end", "DIM1/region")):
        add(identifier, world / relative)
    base = world / "dimensions"
    if base.is_dir():
        for path in sorted(base.glob("*/**/region")):
            parts = path.relative_to(base).parts
            if len(parts) >= 3:
                add(parts[0] + ":" + "/".join(parts[1:-1]), path)
    return found


def region_directory(world, dimension):
    choices = dimensions(world)
    if dimension not in choices:
        raise ValueError(f"Dimension {dimension!r} has no region directory; present: {', '.join(choices)}")
    return choices[dimension]


def region_files(directory, bounds=None):
    for path in sorted(directory.glob("r.*.*.mca")):
        match = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", path.name)
        if not match:
            continue
        rx, rz = map(int, match.groups())
        if bounds and not (bounds[0] <= rx <= bounds[2] and bounds[1] <= rz <= bounds[3]):
            continue
        yield path, rx, rz


class World:
    def __init__(self, path, dimension="minecraft:overworld"):
        self.path = Path(path).resolve()
        self.directory = region_directory(self.path, dimension)
        self.regions = {}

    def chunk(self, x, z):
        cx, cz = x // 16, z // 16
        path = self.directory / f"r.{cx // 32}.{cz // 32}.mca"
        if path not in self.regions:
            self.regions[path] = anvil.Region.read(path) if path.exists() else None
        region = self.regions[path]
        return path, region, region.get_chunk(cx, cz) if region else None

    def block(self, x, y, z):
        _, _, chunk = self.chunk(x, z)
        if chunk is None:
            return None  # An absent chunk is not an air block.
        _, root = chunk
        for section in sections(root):
            values = compound_values(section)
            if values["Y"].value == y // 16:
                states = section_states(section, root)
                return states[anvil.block_index(x, y, z)]
        return nbt.compound(Name=nbt.Tag(8, "minecraft:air"))

    def block_entity(self, x, y, z):
        path, region, chunk = self.chunk(x, z)
        if chunk is not None:
            for entity in block_entities(chunk[1]):
                if entity_position(entity) == (x, y, z):
                    return path, region, chunk, entity
        raise ValueError(f"No block entity at {x}, {y}, {z}")


def chunk_body(root):
    values = compound_values(root)
    return compound_values(values["Level"]) if "Level" in values else values


def sections(root):
    body = chunk_body(root)
    return body.get("sections", body.get("Sections", nbt.list_tag())).value


def block_entities(root):
    body = chunk_body(root)
    return body.get("block_entities", body.get("TileEntities", nbt.list_tag())).value


def entity_position(entity):
    values = compound_values(entity)
    return tuple(values[key].value for key in ("x", "y", "z"))


def section_states(section, root):
    values = compound_values(section)
    if "block_states" in values:
        return anvil.decode_states(values["block_states"])
    if "Palette" in values:
        palette = values["Palette"].value
        data = values.get("BlockStates", nbt.Tag(12, [])).value
        version = compound_values(root).get("DataVersion")
        if version is None:
            version = chunk_body(root).get("DataVersion")
        if version is None and len(palette) > 1:
            raise ValueError("Legacy palette chunk has no DataVersion to select packing")
        padded = version is None or version.value >= 2529
        return [palette[index] for index in anvil.unpack_indices(data, len(palette), padded=padded)]
    if "Blocks" in values:
        raise ValueError("Pre-flattening numeric block IDs are unsupported (requires Java 1.13+)")
    return [nbt.compound(Name=nbt.Tag(8, "minecraft:air"))] * 4096


@contextmanager
def write_guard(world, force=False):
    """Hold a nonblocking OS lock matching Java's session.lock, when present.

    A stale session.lock is normal; its timestamp is not evidence of a game.
    Never create or alter it. Keep the acquired lock until replacement finishes.
    """
    stream = None
    try:
        lock = Path(world) / "session.lock"
        if not force and lock.exists():
            try:
                stream = lock.open("r+b")
                if os.name == "nt":
                    import msvcrt
                    msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                else:
                    import fcntl
                    fcntl.lockf(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError as exc:
                raise ValueError("World is open or session.lock cannot be locked; close the game or use --force") from exc
        yield
    finally:
        if stream is not None:
            stream.close()  # Releases the OS lock without changing the file.


def replace_with_backup(path, data, original, world, backup_dir=None):
    """Back up original bytes and atomically replace a fully encoded file."""
    path, world = Path(path), Path(world).resolve()
    if path.read_bytes() != original:
        raise ValueError(f"File changed during inspection: {path}; retry")
    base = Path(backup_dir) if backup_dir else world.parent / (world.name + ".backups")
    relative = path.relative_to(world)
    destination = base / relative.parent
    destination.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
    backup = destination / (path.name + "." + stamp + "." + uuid.uuid4().hex[:8] + ".bak")
    # Exclusive creation ensures no previous backup can be overwritten.
    with backup.open("xb") as output:
        output.write(original)
        output.flush()
        os.fsync(output.fileno())
    shutil.copystat(path, backup)
    fd, temporary = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as output:
            output.write(data)
            output.flush()
            os.fsync(output.fileno())
        shutil.copystat(path, temporary)
        if path.read_bytes() != original:
            raise ValueError(f"File changed before replacement: {path}; backup retained")
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    return backup


def rename_world(world, name, force=False, backup_dir=None):
    world = Path(world).resolve()
    with write_guard(world, force):
        path = world / "level.dat"
        root_name, root, compressed, original = read_nbt(path)
        data = compound_values(compound_values(root)["Data"])
        data["LevelName"] = nbt.Tag(8, name)
        encoded = nbt.dumps(root, root_name)
        if compressed:
            encoded = gzip.compress(encoded, mtime=0)
        return replace_with_backup(path, encoded, original, world, backup_dir)


TYPE_NAMES = {1: "byte", 2: "short", 3: "int", 4: "long", 5: "float", 6: "double", 7: "byte[]", 8: "string",
              9: "list", 10: "compound", 11: "int[]", 12: "long[]"}
INT_RANGES = {1: (-128, 127), 2: (-32768, 32767), 3: (-2**31, 2**31 - 1), 4: (-2**63, 2**63 - 1)}


def level_dat_target(target):
    """Accept a world directory or a level.dat file; return (world_dir, level_dat_path)."""
    target = Path(target)
    if target.is_file():
        return target.parent.resolve(), target.resolve()
    if not target.is_dir():
        raise ValueError(f"Not a world directory or level.dat: {target}")
    return target.resolve(), (target / "level.dat").resolve()


def get_path(root, path):
    node = root
    for key in snbt.path_parts(path):
        if node.type == 10 and isinstance(key, str) and key in node.value:
            node = node.value[key]
        elif node.type == 9 and isinstance(key, int) and key < len(node.value):
            node = node.value[key]
        else:
            raise ValueError(f"Path not found: {path!r}")
    return node


def coerce_like(existing, new, raw_text, allow_type_change=False):
    """Keep the stored tag type: numbers are cast, strings stay strings; other type changes need a flag."""
    if existing is None or existing.type == new.type:
        return new
    if existing.type == 8:
        return nbt.Tag(8, raw_text)
    if existing.type in INT_RANGES and new.type in INT_RANGES:
        low, high = INT_RANGES[existing.type]
        if not low <= new.value <= high:
            raise ValueError(f"{new.value} does not fit a {TYPE_NAMES[existing.type]}")
        return nbt.Tag(existing.type, new.value)
    if existing.type in (5, 6) and new.type in (1, 2, 3, 4, 5, 6):
        return nbt.Tag(existing.type, float(new.value))
    if allow_type_change:
        return new
    raise ValueError(f"Type change {TYPE_NAMES[existing.type]} -> {TYPE_NAMES[new.type]}; "
                     "write the value with a matching suffix or pass --allow-type-change")


def edit_level_dat(target, edits, *, dry_run=False, force=False, backup_dir=None, allow_type_change=False):
    """edits: [(path, SNBT text, raw text)]. Returns ([(path, old, new)], backup or None)."""
    world, path = level_dat_target(target)
    with write_guard(world, force or dry_run):
        root_name, root, compressed, original = read_nbt(path)
        changes = []
        for field, value, raw_text in edits:
            try:
                existing = get_path(root, field)
            except ValueError:
                existing = None
            if isinstance(value, str):
                try:
                    value = snbt.parse(value)
                except ValueError:
                    if existing is None or existing.type != 8:
                        raise
                    value = nbt.Tag(8, raw_text)  # an existing string takes any text, e.g. a name with spaces
            value = coerce_like(existing, value, raw_text, allow_type_change)
            old = snbt.format_tag(existing) if existing is not None else None
            snbt.set_path(root, field, value)
            changes.append((field, old, snbt.format_tag(value)))
        encoded = nbt.dumps(root, root_name)
        if compressed:
            encoded = gzip.compress(encoded, mtime=0)
        backup = None if dry_run else replace_with_backup(path, encoded, original, world, backup_dir)
        return changes, backup


def game_rules(target):
    _, root, _, _ = read_nbt(level_dat_target(target)[1])
    rules = compound_values(compound_values(root)["Data"]).get("GameRules")
    return {} if rules is None else {key: tag.value for key, tag in sorted(rules.value.items())}


def set_game_rule(target, name, value, *, dry_run=False, force=False, backup_dir=None):
    """Set one game rule (stored as a string tag); creates Data.GameRules when absent."""
    world, path = level_dat_target(target)
    with write_guard(world, force or dry_run):
        root_name, root, compressed, original = read_nbt(path)
        data = compound_values(compound_values(root)["Data"])
        if "GameRules" not in data:
            data["GameRules"] = nbt.compound()
        rules = data["GameRules"].value
        old = rules[name].value if name in rules else None
        rules[name] = nbt.Tag(8, str(value))
        encoded = nbt.dumps(root, root_name)
        if compressed:
            encoded = gzip.compress(encoded, mtime=0)
        backup = None if dry_run else replace_with_backup(path, encoded, original, world, backup_dir)
        return old, backup


def edit_entity(world, x, y, z, edits, *, dimension="minecraft:overworld",
                dry_run=False, force=False, backup_dir=None):
    parsed = []
    for edit in edits:
        path, separator, value = edit.partition("=")
        if not separator:
            raise ValueError("--set requires path=<SNBT value>")
        parsed.append((path, snbt.parse(value)))
    # Dry runs only inspect; no session lock acquisition, backups or temp files.
    with write_guard(world, force or dry_run):
        view = World(world, dimension)
        path, region, chunk, entity = view.block_entity(x, y, z)
        original = path.read_bytes()
        # Re-read from the snapshot that will be checked at replacement time.
        region = anvil.Region(original)
        chunk = region.get_chunk(x // 16, z // 16)
        entity = next(item for item in block_entities(chunk[1]) if entity_position(item) == (x, y, z))
        for field, value in parsed:
            snbt.set_path(entity, field, value)
        # Validate the whole modified chunk even on dry runs.
        region.set_chunk(x // 16, z // 16, chunk[1], chunk[0])
        encoded = region.to_bytes()
        backup = None if dry_run else replace_with_backup(path, encoded, original, view.path, backup_dir)
        return entity, backup


def find(world, identifier, *, dimension="minecraft:overworld", limit=100, bounds=None):
    directory = region_directory(world, dimension)
    emitted = 0
    for path, rx, rz in region_files(directory, bounds):
        region = anvil.Region.read(path)
        for slot in sorted(region.records):
            cx, cz = rx * 32 + slot % 32, rz * 32 + slot // 32
            _, root = region.get_chunk(cx, cz)
            for entity in block_entities(root):
                if compound_values(entity).get("id", nbt.Tag(8, "")).value == identifier:
                    x, y, z = entity_position(entity)
                    yield {"kind": "block_entity", "id": identifier, "x": x, "y": y, "z": z}
                    emitted += 1
                    if emitted >= limit:
                        return
            for section in sections(root):
                sy = compound_values(section)["Y"].value
                for index, state in enumerate(section_states(section, root)):
                    if compound_values(state)["Name"].value == identifier:
                        yield {"kind": "block", "id": identifier,
                               "x": cx * 16 + index % 16, "y": sy * 16 + index // 256,
                               "z": cz * 16 + index // 16 % 16,
                               "state": snbt.plain(state)}
                        emitted += 1
                        if emitted >= limit:
                            return


def nonnegative(text):
    value = int(text)
    if value < 0:
        raise argparse.ArgumentTypeError("must be nonnegative")
    return value


def positive(text):
    value = nonnegative(text)
    if value == 0:
        raise argparse.ArgumentTypeError("must be positive")
    return value


def parser():
    result = argparse.ArgumentParser(description=__doc__)
    commands = result.add_subparsers(dest="command", required=True)
    for name in ("info", "rename", "block", "block-entity", "find", "edit-be"):
        command = commands.add_parser(name)
        command.add_argument("world", type=Path)
        if name in ("block", "block-entity", "find", "edit-be"):
            command.add_argument("--dim", default="minecraft:overworld")
        if name in ("block", "block-entity", "edit-be"):
            for axis in ("x", "y", "z"):
                command.add_argument(axis, type=int)
        if name in ("rename", "edit-be"):
            command.add_argument("--force", action="store_true")
            command.add_argument("--backup-dir", type=Path)
        if name == "rename":
            command.add_argument("name")
        if name == "block":
            command.add_argument("--around", type=nonnegative, default=0,
                                 help="cube radius in blocks (default: only the requested position)")
        if name == "block-entity":
            command.add_argument("--json", action="store_true")
        if name == "find":
            command.add_argument("--id", required=True)
            command.add_argument("--limit", type=positive, default=100)
            command.add_argument("--region-bounds", type=int, nargs=4,
                                 metavar=("MIN_RX", "MIN_RZ", "MAX_RX", "MAX_RZ"))
        if name == "edit-be":
            command.add_argument("--set", action="append", required=True, dest="edits")
            command.add_argument("--dry-run", action="store_true")
    command = commands.add_parser("nbt")
    command.add_argument("file", type=Path)

    def write_flags(cmd):
        cmd.add_argument("--force", action="store_true")
        cmd.add_argument("--backup-dir", type=Path)
        cmd.add_argument("--dry-run", action="store_true")

    command = commands.add_parser("gamerule", help="read or write level.dat game rules")
    command.add_argument("world", type=Path)
    command.add_argument("name", nargs="?")
    command.add_argument("value", nargs="?")
    write_flags(command)
    command = commands.add_parser("level-dat", help="get or set any level.dat value by NBT path")
    actions = command.add_subparsers(dest="action", required=True)
    getter = actions.add_parser("get")
    getter.add_argument("world", type=Path, help="world directory or level.dat file")
    getter.add_argument("path", help="e.g. Data.LevelName, Data.GameRules.doDaylightCycle")
    getter.add_argument("--json", action="store_true")
    setter = actions.add_parser("set")
    setter.add_argument("world", type=Path, help="world directory or level.dat file")
    setter.add_argument("path")
    setter.add_argument("value", help="SNBT; the stored tag type is kept (1 sets a byte/int as stored)")
    setter.add_argument("--allow-type-change", action="store_true")
    write_flags(setter)
    command = commands.add_parser("json-set", help="format-preserving edit of one value in a JSON config file")
    command.add_argument("file", type=Path)
    command.add_argument("path", help="dotted path, e.g. edit_permission_mode or a.b[0].c")
    command.add_argument("value", help="JSON value (a non-JSON text is stored as a string)")
    command.add_argument("--string", action="store_true", help="store VALUE as a string even if it parses as JSON")
    command.add_argument("--backup-dir", type=Path)
    command.add_argument("--dry-run", action="store_true")
    command = commands.add_parser("json-get", help="print one value of a JSON config file as written")
    command.add_argument("file", type=Path)
    command.add_argument("path")
    return result


def main(argv=None):
    args = parser().parse_args(argv)
    try:
        if args.command in ("info", "rename", "block", "block-entity", "find", "edit-be", "gamerule") \
                and not args.world.is_dir():
            raise ValueError(f"World directory does not exist: {args.world}")
        if args.command == "info":
            _, root, _, _ = read_nbt(args.world / "level.dat")
            data = compound_values(compound_values(root)["Data"])
            dims = dimensions(args.world)
            counts = {key: sum(1 for _ in region_files(path)) for key, path in dims.items()}
            print(json.dumps({"level_name": data.get("LevelName", nbt.Tag(8, "")).value,
                              "data_version": data.get("DataVersion", nbt.Tag(3, None)).value,
                              "dimensions": counts, "region_count": sum(counts.values())}, indent=2))
        elif args.command == "rename":
            backup = rename_world(args.world, args.name, args.force, args.backup_dir)
            print(f"Renamed world; backup: {backup}")
        elif args.command == "gamerule":
            if args.name is None:
                print(json.dumps(game_rules(args.world), indent=2))
            elif args.value is None:
                rules = game_rules(args.world)
                if args.name not in rules:
                    raise ValueError(f"Game rule {args.name!r} is not set in level.dat")
                print(rules[args.name])
            else:
                old, backup = set_game_rule(args.world, args.name, args.value, dry_run=args.dry_run,
                                            force=args.force, backup_dir=args.backup_dir)
                print(f"{args.name}: {old!r} -> {args.value!r}")
                print("Dry run: no files changed" if args.dry_run else f"Saved; backup: {backup}")
        elif args.command == "level-dat":
            if args.action == "get":
                tag = get_path(read_nbt(level_dat_target(args.world)[1])[1], args.path)
                print(json.dumps(snbt.plain(tag), indent=2) if args.json else snbt.format_tag(tag))
            else:
                changes, backup = edit_level_dat(args.world, [(args.path, args.value, args.value)],
                                                 dry_run=args.dry_run, force=args.force, backup_dir=args.backup_dir,
                                                 allow_type_change=args.allow_type_change)
                for field, old, new in changes:
                    print(f"{field}: {old} -> {new}")
                print("Dry run: no files changed" if args.dry_run else f"Saved; backup: {backup}")
        elif args.command == "json-set":
            old, new = jsonset.json_set(args.file, args.path, args.value, as_string=args.string,
                                        dry_run=args.dry_run, backup_dir=args.backup_dir)
            print(f"{args.path}: {old if old is not None else '(absent)'} -> {new}")
            print("Dry run: no files changed" if args.dry_run else "Saved")
        elif args.command == "json-get":
            print(jsonset.json_get(args.file, args.path))
        elif args.command == "nbt":
            name, root, _, _ = read_nbt(args.file)
            print(f"Root name: {json.dumps(name)}\n{snbt.format_tag(root)}")
        elif args.command == "block":
            view = World(args.world, args.dim)
            radius = args.around
            for y in range(args.y - radius, args.y + radius + 1):
                for z in range(args.z - radius, args.z + radius + 1):
                    for x in range(args.x - radius, args.x + radius + 1):
                        state = view.block(x, y, z)
                        print(json.dumps({"x": x, "y": y, "z": z,
                                          "state": snbt.plain(state) if state else None}))
        elif args.command == "block-entity":
            entity = World(args.world, args.dim).block_entity(args.x, args.y, args.z)[3]
            print(json.dumps(snbt.plain(entity), indent=2) if args.json else snbt.format_tag(entity))
        elif args.command == "find":
            bounds = args.region_bounds
            if bounds and (bounds[0] > bounds[2] or bounds[1] > bounds[3]):
                raise ValueError("Region bounds minima must not exceed maxima")
            for position in find(args.world, args.id, dimension=args.dim, limit=args.limit, bounds=bounds):
                print(json.dumps(position))
        elif args.command == "edit-be":
            entity, backup = edit_entity(args.world, args.x, args.y, args.z, args.edits,
                                         dimension=args.dim, dry_run=args.dry_run,
                                         force=args.force, backup_dir=args.backup_dir)
            print(snbt.format_tag(entity))
            print("Dry run: no files changed" if args.dry_run else f"Saved; backup: {backup}")
        return 0
    except (OSError, ValueError, KeyError, IndexError, TypeError, struct.error, zlib.error,
            EOFError, RecursionError, StopIteration, OverflowError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
