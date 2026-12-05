"""Typed SNBT values and explicit compound/list paths, without dependencies."""

import json
import math
import re

try:
    from . import nbt
except ImportError:
    import nbt


def plain(tag):
    """Return JSON-compatible values (JSON does not preserve numeric tag types)."""
    if tag.type == 10:
        return {key: plain(value) for key, value in tag.value.items()}
    if tag.type == 9:
        return [plain(value) for value in tag.value]
    if tag.type == 7:
        return [value if value < 128 else value - 256 for value in tag.value]
    return tag.value


def format_tag(tag, indent=0):
    """Pretty, typed SNBT-like output, including empty lists and arrays."""
    kind, value = tag.type, tag.value
    if kind == 10:
        if not value:
            return "{}"
        pad = "  " * (indent + 1)
        return "{\n" + ",\n".join(
            pad + json.dumps(key, ensure_ascii=True) + ": " + format_tag(child, indent + 1)
            for key, child in value.items()) + "\n" + "  " * indent + "}"
    if kind == 9:
        return "[" + ", ".join(format_tag(child, indent) for child in value) + "]"
    if kind in (7, 11, 12):
        prefix, suffix = {7: ("B", "b"), 11: ("I", ""), 12: ("L", "L")}[kind]
        return "[" + prefix + "; " + ", ".join(str(item) + suffix for item in plain(tag)) + "]"
    if kind == 8:
        return json.dumps(value, ensure_ascii=True)
    if kind == 0:
        return "END"
    return str(value) + {1: "b", 2: "s", 3: "", 4: "L", 5: "f", 6: "d"}[kind]


class Parser:
    def __init__(self, text):
        self.text, self.pos = text, 0

    def space(self):
        while self.pos < len(self.text) and self.text[self.pos].isspace():
            self.pos += 1

    def peek(self):
        self.space()
        return self.text[self.pos:self.pos + 1]

    def expect(self, token):
        if self.peek() != token:
            raise ValueError(f"Expected {token!r} at SNBT offset {self.pos}")
        self.pos += 1

    def string(self, key=False):
        self.space()
        if self.peek() == '"':
            value, length = json.JSONDecoder().raw_decode(self.text[self.pos:])
            self.pos += length
            return value
        if self.peek() == "'":
            self.pos += 1
            out = []
            while self.pos < len(self.text):
                char = self.text[self.pos]
                self.pos += 1
                if char == "'":
                    return "".join(out)
                if char == "\\":
                    if self.pos >= len(self.text) or self.text[self.pos] not in "'\\":
                        raise ValueError("Single-quoted SNBT accepts only escaped quote/backslash")
                    char = self.text[self.pos]
                    self.pos += 1
                out.append(char)
            raise ValueError("Unterminated SNBT string")
        start = self.pos
        delimiters = ":,{}[];" if key else ",{}[];"
        while self.pos < len(self.text):
            char = self.text[self.pos]
            if char.isspace() or char in delimiters:
                break
            self.pos += 1
        if self.pos == start:
            raise ValueError(f"Expected SNBT token at offset {start}")
        return self.text[start:self.pos]

    def value(self, depth=0):
        if depth > 128:
            raise ValueError("SNBT nesting exceeds 128")
        char = self.peek()
        if char == "{":
            self.pos += 1
            values = {}
            while self.peek() != "}":
                key = self.string(key=True)
                self.expect(":")
                if key in values:
                    raise ValueError(f"Duplicate SNBT key {key!r}")
                values[key] = self.value(depth + 1)
                if self.peek() != ",":
                    break
                self.pos += 1
                if self.peek() == "}":
                    raise ValueError("Trailing SNBT comma")
            self.expect("}")
            return nbt.Tag(10, values)
        if char == "[":
            self.pos += 1
            self.space()
            array = re.match(r"([BIL]);", self.text[self.pos:], re.I)
            kind = {"B": 7, "I": 11, "L": 12}[array[1].upper()] if array else 9
            if array:
                self.pos += 2
            values = []
            while self.peek() != "]":
                values.append(self.value(depth + 1))
                if self.peek() != ",":
                    break
                self.pos += 1
                if self.peek() == "]":
                    raise ValueError("Trailing SNBT comma")
            self.expect("]")
            if kind == 9:
                element = values[0].type if values else 0
                if any(child.type != element for child in values):
                    raise ValueError("SNBT lists must be homogeneous")
                return nbt.Tag(9, values, element)
            element = {7: 1, 11: 3, 12: 4}[kind]
            if any(child.type != element for child in values):
                raise ValueError("Typed SNBT array has the wrong numeric types")
            # Validate before converting signed byte values to their raw bytes;
            # otherwise masking would silently turn 128b into -128b.
            for child in values:
                nbt.dumps(child)
            payload = [child.value for child in values]
            return nbt.Tag(kind, bytes(item & 255 for item in payload) if kind == 7 else payload)
        if char in ('"', "'"):
            return nbt.Tag(8, self.string())
        token = self.string()
        if token.lower() in ("true", "false"):
            return nbt.Tag(1, int(token.lower() == "true"))
        integer = re.fullmatch(r"([+-]?\d+)([bBsSlL]?)", token)
        if integer:
            return nbt.Tag({"": 3, "b": 1, "s": 2, "l": 4}[integer[2].lower()], int(integer[1]))
        floating = re.fullmatch(
            r"([+-]?(?:(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?|nan|inf))([fFdD]?)", token, re.I)
        if floating:
            value = float(floating[1])
            if not math.isfinite(value):
                raise ValueError("Non-finite SNBT numbers are not supported for edits")
            return nbt.Tag(5 if floating[2].lower() == "f" else 6, value)
        return nbt.Tag(8, token)


def parse(text):
    parser = Parser(text)
    result = parser.value()
    if parser.peek():
        raise ValueError(f"Trailing SNBT at offset {parser.pos}")
    # Range-check every numeric value before any world file is touched.
    nbt.dumps(result)
    return result


def path_parts(path):
    """foo.bar[0], or [\"key.with.dots\"] for literal compound keys."""
    parts, pos = [], 0
    need_key = True
    while pos < len(path):
        if path[pos] == "[":
            pos += 1
            if pos < len(path) and path[pos] == '"':
                key, length = json.JSONDecoder().raw_decode(path[pos:])
                pos += length
            else:
                match = re.match(r"\d+", path[pos:])
                if not match:
                    raise ValueError("Path brackets need a list index or a double-quoted key")
                key = int(match[0])
                pos += len(match[0])
            if pos >= len(path) or path[pos] != "]":
                raise ValueError("Unclosed path bracket")
            pos += 1
        elif need_key:
            match = re.match(r"[^.\[\]]+", path[pos:])
            if not match:
                raise ValueError("Expected compound key in path")
            key = match[0]
            pos += len(key)
        else:
            raise ValueError("Expected dot or bracket in path")
        parts.append(key)
        need_key = False
        if pos < len(path) and path[pos] == ".":
            pos += 1
            need_key = True
            if pos == len(path):
                raise ValueError("Trailing dot in path")
    if not parts:
        raise ValueError("Empty edit path")
    return parts


def set_path(root, path, value):
    parts = path_parts(path)
    node = root
    for key in parts[:-1]:
        if node.type == 10 and isinstance(key, str) and key in node.value:
            node = node.value[key]
        elif node.type == 9 and isinstance(key, int) and key < len(node.value):
            node = node.value[key]
        else:
            raise ValueError(f"Missing or incompatible intermediate path in {path!r}")
    key = parts[-1]
    if node.type == 10 and isinstance(key, str):
        node.value[key] = value
    elif node.type == 9 and isinstance(key, int) and key < len(node.value):
        if value.type != node.element_type:
            raise ValueError("Replacement must retain the list element type")
        node.value[key] = value
    elif node.type in (7, 11, 12) and isinstance(key, int) and key < len(node.value):
        if value.type != {7: 1, 11: 3, 12: 4}[node.type]:
            raise ValueError("Replacement must retain the array element type")
        if node.type == 7:
            data = bytearray(node.value)
            data[key] = value.value & 255
            node.value = bytes(data)
        else:
            node.value[key] = value.value
    else:
        raise ValueError(f"Incompatible or out-of-range edit path {path!r}")
