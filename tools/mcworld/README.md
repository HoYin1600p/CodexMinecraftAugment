# Offline Minecraft Java world tool

Python 3.11+ and the standard library are sufficient. Run from this repository,
or copy the entire `mcworld` directory into another project's tools directory.
No packages, game installation, or server connection are needed.

```text
python -B tools/mcworld/mcworld.py info /path/to/world
python -B tools/mcworld/mcworld.py rename /path/to/world "My new world name"
python -B tools/mcworld/mcworld.py block /path/to/world -17 64 32 --around 1
python -B tools/mcworld/mcworld.py block /path/to/world 0 64 0 --dim minecraft:the_nether
python -B tools/mcworld/mcworld.py block-entity /path/to/world 10 64 20 --json
python -B tools/mcworld/mcworld.py find /path/to/world --id minecraft:chest --limit 20
python -B tools/mcworld/mcworld.py find /path/to/world --id minecraft:oak_log --region-bounds -1 -1 1 1
python -B tools/mcworld/mcworld.py edit-be /path/to/world 10 64 20 --set 'Items[0].count=12' --dry-run
python -B tools/mcworld/mcworld.py edit-be /path/to/world 10 64 20 --set 'Items[0].count=12' --backup-dir /path/to/backups
python -B tools/mcworld/mcworld.py nbt /path/to/world/level.dat
```

```text
python -B tools/mcworld/mcworld.py gamerule /path/to/world                        # list every rule in level.dat
python -B tools/mcworld/mcworld.py gamerule /path/to/world doDaylightCycle        # read one
python -B tools/mcworld/mcworld.py gamerule /path/to/world doDaylightCycle false  # write (creates the rule if absent)
python -B tools/mcworld/mcworld.py level-dat get /path/to/world Data.LevelName
python -B tools/mcworld/mcworld.py level-dat set /path/to/world Data.SpawnX 100 --dry-run
python -B tools/mcworld/mcworld.py json-set config/mod/settings.json edit_permission_mode strict
python -B tools/mcworld/mcworld.py json-get config/mod/settings.json nested.list[0].name
```

Examples use POSIX/PowerShell quoting; adapt quotes for your shell. NBT field
names and numeric types vary by game version: inspect the entity first. Older
item stacks may use `Items[0].Count` with a byte value such as `12b`.

`info` reports the level name, data version, dimensions with saved region
directories, and region counts as JSON. All coordinate commands accept `--dim`
(default `minecraft:overworld`). Both `dimensions/<namespace>/<dimension>/region`
and `region`, `DIM-1/region`, `DIM1/region` are detected, including custom
namespaced dimension paths. Two populated layouts for the same dimension are
refused as ambiguous. Dimensions without saved region directories are omitted.

`block` outputs one JSON record per position, with the state name and properties.
`--around N` includes the cube of radius N in blocks. A missing chunk yields a
null state; an absent section within a stored chunk yields air. `find` searches
stored chunks in the selected dimension for both block IDs and block entity IDs,
outputting JSON lines with coordinates and kind. `--region-bounds` takes inclusive
region coordinates `MIN_RX MIN_RZ MAX_RX MAX_RZ` (one region covers 512×512 blocks),
and `--limit` defaults to 100 positive results. No matches is a successful empty
result. JSON output omits NBT numeric type information; SNBT-like output retains
suffixes and array types, but cannot express an empty list's element type.

`--set` may be repeated; all edits are validated before writing. Supported SNBT
values include compounds, homogeneous lists, quoted/unquoted strings, booleans,
numbers with `b`, `s`, `L`, `f`, `d` suffixes, and `[B; 1b]`, `[I; 1]`, `[L; 1L]`
arrays. Bare integers are TAG_Int and bare decimals are TAG_Double. Paths use
`field.child[0]`; bracketed double-quoted keys such as `["key.with.dots"]` address
literal names. New final compound fields can be added, but intermediate parents
must exist. List/array replacements must retain their element type. No wildcard
paths, deletions, or entity creation are provided.

`gamerule` stores rules as string tags (what 1.18.2 uses) and creates `Data.GameRules` when missing.
`level-dat get|set` take a world directory or a `level.dat` file and an NBT path from the root
(`Data.GameRules.x`, `Data.Player.Pos[0]`). `set` keeps the stored tag type: `1` on a byte stays a byte,
`2` on a double becomes `2.0d`, any text on an existing string is stored as that string, and an out-of-range
number or a real type change (for example a string to an int) is refused unless `--allow-type-change`.
All three accept `--dry-run`, `--force` and `--backup-dir`, like `rename`.

`json-set FILE PATH VALUE` edits one value of a JSON config file and leaves every other byte alone: key order,
indentation, line endings, BOM and `//` or `/* */` comments. VALUE is JSON (`strict` is not valid JSON, so it is
stored as the string "strict"; use `--string` to force a string for `7`). A missing last key is appended to its
object in the style of the previous member; a missing parent is an error. The result is re-parsed and compared
before the file is replaced atomically; `--backup-dir` keeps a timestamped copy, `--dry-run` writes nothing. Paths
use the same syntax as `--set` (`a.b[0].c`, `["key.with.dots"]`; `a.b.0` also works for arrays). `json-get` prints
a value as written.

Only `rename`, `edit-be`, `gamerule`, `level-dat set` and `json-set` write files. Close the game before editing (never run these against a running game's world).
When `session.lock` exists, writes attempt to acquire the OS lock used by Java
and hold it through replacement. A locked or inaccessible file refuses the
write; `--force` bypasses this check. Stale lock files are accepted. This is a
best-effort guard, especially for old game versions or network filesystems;
it does not substitute for closing the game. Dry runs do not change files,
create backups, or acquire the session lock.

Every write saves the exact original bytes in a timestamped `.bak` file under
the sibling directory `<world-name>.backups`, retaining the changed file's
relative directory. `--backup-dir` overrides this backup root. Backup creation
and full serialization precede atomic replacement in the original directory.
To restore, close the game and copy the desired backup over its original file.
`rename` preserves whether `level.dat` is gzip-compressed; gzip header bytes may
change. `edit-be` preserves untouched chunk records and their timestamps and
recompresses only the edited chunk using zlib.

Region gzip, zlib, and raw compression are supported. External `.mcc` chunks,
LZ4 regions, and pre-1.13 numeric block palettes are explicitly unsupported.
Flattened legacy palettes support both pre-1.16 continuous bit packing and
modern padded packing, selected using the chunk's DataVersion. Generic NBT
printing supports gzip or raw files, all tag types, and Java modified UTF-8.

```text
python -B -m unittest discover -s tools/tests -p 'test_mcworld*.py'
```

Credit: the typed NBT and Anvil foundation was adapted from the proven
`BuildScape-26.2/scripts/showcase/nbt.py` and `anvil.py` modules.
