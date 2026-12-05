#!/usr/bin/env python3
"""Read or set a Minecraft world's display name (level.dat Data.LevelName). Standard library only.

    nbt_level_name.py <world dir | level.dat> <new name>     set the name
    nbt_level_name.py --get <world dir | level.dat>          print the name

level.dat is gzip-compressed big-endian NBT. The file is parsed into a lossless tree (numbers and arrays are
kept as their raw bytes), only the Data.LevelName string is replaced, and the tree is written back, so every other
tag survives byte for byte. Strings use Java's modified UTF-8 (NUL as C0 80, supplementary characters as two
3-byte surrogates).
"""

from __future__ import annotations

import gzip
import struct
import sys
from pathlib import Path

TAG_END, TAG_BYTE, TAG_SHORT, TAG_INT, TAG_LONG, TAG_FLOAT, TAG_DOUBLE = 0, 1, 2, 3, 4, 5, 6
TAG_BYTE_ARRAY, TAG_STRING, TAG_LIST, TAG_COMPOUND, TAG_INT_ARRAY, TAG_LONG_ARRAY = 7, 8, 9, 10, 11, 12

_FIXED_SIZE = {TAG_BYTE: 1, TAG_SHORT: 2, TAG_INT: 4, TAG_LONG: 8, TAG_FLOAT: 4, TAG_DOUBLE: 8}
_ARRAY_ITEM = {TAG_BYTE_ARRAY: 1, TAG_INT_ARRAY: 4, TAG_LONG_ARRAY: 8}


class NbtError(ValueError):
    """The data is not valid level.dat NBT."""


def encode_mutf8(text: str) -> bytes:
    out = bytearray()
    units = text.encode("utf-16-be", "surrogatepass")
    for i in range(0, len(units), 2):
        unit = (units[i] << 8) | units[i + 1]
        if unit == 0:
            out += b"\xc0\x80"
        elif unit < 0x80:
            out.append(unit)
        elif unit < 0x800:
            out += bytes([0xC0 | (unit >> 6), 0x80 | (unit & 0x3F)])
        else:
            out += bytes([0xE0 | (unit >> 12), 0x80 | ((unit >> 6) & 0x3F), 0x80 | (unit & 0x3F)])
    if len(out) > 0xFFFF:
        raise NbtError("name is longer than 65535 bytes")
    return bytes(out)


def decode_mutf8(data: bytes) -> str:
    units = []
    i = 0
    while i < len(data):
        b = data[i]
        if b < 0x80:
            units.append(b)
            i += 1
        elif b & 0xE0 == 0xC0 and i + 1 < len(data):
            units.append(((b & 0x1F) << 6) | (data[i + 1] & 0x3F))
            i += 2
        elif b & 0xF0 == 0xE0 and i + 2 < len(data):
            units.append(((b & 0x0F) << 12) | ((data[i + 1] & 0x3F) << 6) | (data[i + 2] & 0x3F))
            i += 3
        else:
            raise NbtError("invalid modified UTF-8")
    raw = b"".join(struct.pack(">H", u) for u in units)
    return raw.decode("utf-16-be", "surrogatepass")


class _Reader:
    def __init__(self, data: bytes) -> None:
        self.data = data
        self.pos = 0

    def take(self, count: int) -> bytes:
        if count < 0 or self.pos + count > len(self.data):
            raise NbtError("unexpected end of NBT data")
        chunk = self.data[self.pos:self.pos + count]
        self.pos += count
        return chunk

    def u8(self) -> int:
        return self.take(1)[0]

    def u16(self) -> int:
        return struct.unpack(">H", self.take(2))[0]

    def i32(self) -> int:
        return struct.unpack(">i", self.take(4))[0]


def _read_payload(r: _Reader, tag: int):
    if tag in _FIXED_SIZE:
        return r.take(_FIXED_SIZE[tag])
    if tag in _ARRAY_ITEM:
        length = r.i32()
        return struct.pack(">i", length) + r.take(max(length, 0) * _ARRAY_ITEM[tag])
    if tag == TAG_STRING:
        return r.take(r.u16())
    if tag == TAG_LIST:
        item_tag = r.u8()
        count = r.i32()
        if count > 0 and item_tag == TAG_END:
            raise NbtError("list of TAG_End")
        return (item_tag, [_read_payload(r, item_tag) for _ in range(max(count, 0))])
    if tag == TAG_COMPOUND:
        entries = []
        while True:
            child = r.u8()
            if child == TAG_END:
                return entries
            name = r.take(r.u16())
            entries.append((child, name, _read_payload(r, child)))
    raise NbtError(f"unknown tag type {tag}")


def _write_payload(out: bytearray, tag: int, value) -> None:
    if tag in _FIXED_SIZE or tag in _ARRAY_ITEM:
        out += value
    elif tag == TAG_STRING:
        out += struct.pack(">H", len(value)) + value
    elif tag == TAG_LIST:
        item_tag, items = value
        out += struct.pack(">Bi", item_tag, len(items))
        for item in items:
            _write_payload(out, item_tag, item)
    elif tag == TAG_COMPOUND:
        for child, name, payload in value:
            out += struct.pack(">BH", child, len(name)) + name
            _write_payload(out, child, payload)
        out.append(TAG_END)
    else:
        raise NbtError(f"unknown tag type {tag}")


def loads(data: bytes):
    """Parse uncompressed NBT. Returns (root name bytes, list of compound entries)."""
    r = _Reader(data)
    if r.u8() != TAG_COMPOUND:
        raise NbtError("root tag is not a compound")
    name = r.take(r.u16())
    return name, _read_payload(r, TAG_COMPOUND)


def dumps(root_name: bytes, entries) -> bytes:
    out = bytearray()
    out += struct.pack(">BH", TAG_COMPOUND, len(root_name)) + root_name
    _write_payload(out, TAG_COMPOUND, entries)
    return bytes(out)


def _find(entries, name: bytes, tag: int):
    for index, (child, child_name, _payload) in enumerate(entries):
        if child_name == name and child == tag:
            return index
    return -1


def set_level_name(entries, new_name: str) -> None:
    data_index = _find(entries, b"Data", TAG_COMPOUND)
    if data_index < 0:
        raise NbtError("level.dat has no Data compound")
    data_entries = entries[data_index][2]
    encoded = encode_mutf8(new_name)
    name_index = _find(data_entries, b"LevelName", TAG_STRING)
    if name_index < 0:
        data_entries.append((TAG_STRING, b"LevelName", encoded))
    else:
        data_entries[name_index] = (TAG_STRING, b"LevelName", encoded)


def get_level_name(entries) -> str | None:
    data_index = _find(entries, b"Data", TAG_COMPOUND)
    if data_index < 0:
        return None
    name_index = _find(entries[data_index][2], b"LevelName", TAG_STRING)
    if name_index < 0:
        return None
    return decode_mutf8(entries[data_index][2][name_index][2])


def _level_dat(path: Path) -> Path:
    return path / "level.dat" if path.is_dir() else path


def rename_world(path: Path, new_name: str) -> Path:
    if not new_name:
        raise NbtError("the new name is empty")
    level = _level_dat(path)
    root_name, entries = loads(gzip.decompress(level.read_bytes()))
    set_level_name(entries, new_name)
    level.write_bytes(gzip.compress(dumps(root_name, entries), mtime=0))
    return level


def read_world_name(path: Path) -> str | None:
    _root, entries = loads(gzip.decompress(_level_dat(path).read_bytes()))
    return get_level_name(entries)


def main(argv: list[str]) -> int:
    try:
        if len(argv) == 2 and argv[0] == "--get":
            print(read_world_name(Path(argv[1])) or "")
            return 0
        if len(argv) == 2 and not argv[0].startswith("--"):
            level = rename_world(Path(argv[0]), argv[1])
            print(f"renamed {level.parent.name} -> {argv[1]}")
            return 0
    except (OSError, NbtError, gzip.BadGzipFile, EOFError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
