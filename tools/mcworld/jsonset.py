"""Format-preserving edits of one value in a JSON config file (stdlib only).

Only the bytes of the changed value are replaced (or one member inserted); key order, indentation, line
endings, BOM and comments (// and /* */) stay as they were. Used by `mcworld.py json-set` / `json-get`.
"""

import json
import os
import re
import shutil
import tempfile
from datetime import datetime, timezone
from pathlib import Path

try:
    from . import snbt
except ImportError:  # python -B tools/mcworld/mcworld.py ...
    import snbt


class Node:
    def __init__(self, kind, start, end):
        self.kind, self.start, self.end = kind, start, end
        self.members = []  # object: (key, key_start, key_end, value_node); array: (index, None, None, node)
        self.open = start


class Scanner:
    """Tolerant JSON scanner that records the span of every value."""

    def __init__(self, text):
        self.t, self.i = text, 0

    def skip(self):
        t = self.t
        while self.i < len(t):
            if t[self.i] in " \t\r\n":
                self.i += 1
            elif t.startswith("//", self.i):
                j = t.find("\n", self.i)
                self.i = len(t) if j < 0 else j + 1
            elif t.startswith("/*", self.i):
                j = t.find("*/", self.i + 2)
                if j < 0:
                    raise ValueError("Unterminated comment")
                self.i = j + 2
            else:
                break

    def string(self):
        m = re.compile(r'"(?:[^"\\]|\\.)*"', re.S).match(self.t, self.i)
        if not m:
            raise ValueError(f"Bad string at offset {self.i}")
        self.i = m.end()
        return json.loads(m.group(0))

    def value(self):
        self.skip()
        t, start = self.t, self.i
        if self.i >= len(t):
            raise ValueError("Unexpected end of JSON")
        c = t[self.i]
        if c == "{":
            node = Node("object", start, start)
            self.i += 1
            while True:
                self.skip()
                if t[self.i] == "}":
                    self.i += 1
                    break
                ks = self.i
                key = self.string()
                ke = self.i
                self.skip()
                if t[self.i] != ":":
                    raise ValueError(f"Expected ':' at offset {self.i}")
                self.i += 1
                node.members.append((key, ks, ke, self.value()))
                self.skip()
                if t[self.i] == ",":
                    self.i += 1
                elif t[self.i] != "}":
                    raise ValueError(f"Expected ',' or '}}' at offset {self.i}")
            node.end = self.i
            return node
        if c == "[":
            node = Node("array", start, start)
            self.i += 1
            while True:
                self.skip()
                if t[self.i] == "]":
                    self.i += 1
                    break
                node.members.append((len(node.members), None, None, self.value()))
                self.skip()
                if t[self.i] == ",":
                    self.i += 1
                elif t[self.i] != "]":
                    raise ValueError(f"Expected ',' or ']' at offset {self.i}")
            node.end = self.i
            return node
        if c == '"':
            self.string()
            return Node("scalar", start, self.i)
        m = re.compile(r"[^,\]}\s/]+").match(t, self.i)
        if not m:
            raise ValueError(f"Bad value at offset {self.i}")
        self.i = m.end()
        return Node("scalar", start, self.i)


def parse_tree(text):
    s = Scanner(text)
    root = s.value()
    s.skip()
    if s.i != len(text):
        raise ValueError(f"Trailing data at offset {s.i}")
    return root


def find(root, parts):
    """Return (node, None) for an existing value, or (parent, key) when only the last key is missing."""
    node = root
    for n, key in enumerate(parts):
        last = n == len(parts) - 1
        nxt = None
        if node.kind == "object":
            name = str(key)
            nxt = next((m[3] for m in node.members if m[0] == name), None)
            if nxt is None:
                if last:
                    return node, name
                raise ValueError(f"Missing intermediate key {name!r}")
        elif node.kind == "array":
            idx = int(key) if str(key).isdigit() else None
            if idx is None or idx >= len(node.members):
                raise ValueError(f"Array index {key!r} out of range")
            nxt = node.members[idx][3]
        else:
            raise ValueError(f"Cannot descend into a scalar at {key!r}")
        node = nxt
    return node, None


def encode_value(text, as_string=False):
    if as_string:
        return json.dumps(text, ensure_ascii=False)
    try:
        return json.dumps(json.loads(text), ensure_ascii=False, separators=(", ", ": "))
    except ValueError:
        return json.dumps(text, ensure_ascii=False)


def _nl(text):
    return "\r\n" if "\r\n" in text else "\n"


def edit_text(text, path, value_text, as_string=False):
    """Return (new_text, old_value_text_or_None)."""
    parts = snbt.path_parts(path)
    root = parse_tree(text)
    node, missing = find(root, parts)
    new = encode_value(value_text, as_string)
    if missing is None:
        old = text[node.start:node.end]
        return text[:node.start] + new + text[node.end:], old
    parent, key = node, missing
    if parent.kind != "object":
        raise ValueError("Can only add a key to an object")
    kj = json.dumps(key, ensure_ascii=False)
    nl = _nl(text)
    if parent.members:
        k, ks, ke, vnode = parent.members[-1]
        ls = text.rfind("\n", 0, ks) + 1
        prefix = text[ls:ks]
        sep = text[ke:vnode.start]
        sep = sep if sep.strip() == ":" or sep.replace(" ", "") == ":" else ": "
        if prefix.strip() == "":
            ins = "," + nl + prefix + kj + sep + new
        else:
            ins = ", " + kj + sep + new
        return text[:vnode.end] + ins + text[vnode.end:], None
    ls = text.rfind("\n", 0, parent.start) + 1
    indent = re.match(r"[ \t]*", text[ls:]).group(0)
    body = "{" + nl + indent + "  " + kj + ": " + new + nl + indent + "}"
    return text[:parent.start] + body + text[parent.end:], None


def get_value(path_text, path):
    root = parse_tree(path_text)
    node, missing = find(root, snbt.path_parts(path))
    if missing is not None:
        raise ValueError(f"Path not found: {path!r}")
    return path_text[node.start:node.end]


def read_file(path):
    raw = Path(path).read_bytes()
    bom = raw.startswith(b"\xef\xbb\xbf")
    return raw[3:].decode("utf-8") if bom else raw.decode("utf-8"), bom, raw


def json_get(file, path):
    text, _, _ = read_file(file)
    return get_value(text, path)


def json_set(file, path, value_text, *, as_string=False, dry_run=False, backup_dir=None):
    """Edit one value; returns (old_text_or_None, new_text_written). Verifies the result before replacing."""
    text, bom, raw = read_file(file)
    new_text, old = edit_text(text, path, value_text, as_string)
    check = get_value(new_text, path)
    if check != encode_value(value_text, as_string):
        raise ValueError("Verification failed: the edited file does not hold the requested value")
    if dry_run:
        return old, check
    file = Path(file)
    if backup_dir:
        Path(backup_dir).mkdir(parents=True, exist_ok=True)
        stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
        shutil.copy2(file, Path(backup_dir) / (file.name + "." + stamp + ".bak"))
    data = (b"\xef\xbb\xbf" if bom else b"") + new_text.encode("utf-8")
    if file.read_bytes() != raw:
        raise ValueError(f"File changed during the edit: {file}; retry")
    fd, tmp = tempfile.mkstemp(prefix=file.name + ".", suffix=".tmp", dir=file.parent)
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(data)
        shutil.copystat(file, tmp)
        os.replace(tmp, file)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
    return old, check
