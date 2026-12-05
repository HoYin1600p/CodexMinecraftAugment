"""Isolated shim entrypoint that pins sys.path[0] to the enclosing CMA repository root."""

from __future__ import annotations

import sys


def _pin_repo_root() -> None:
    # Avoid importing any non-builtin stdlib module before replacing sys.path[0].
    script = __file__
    sep_idx = max(script.rfind("/"), script.rfind("\\"))
    pkg_dir = script[:sep_idx] if sep_idx >= 0 else "."
    parent_idx = max(pkg_dir.rfind("/"), pkg_dir.rfind("\\"))
    repo_root = pkg_dir[:parent_idx] if parent_idx >= 0 else pkg_dir
    if sys.path:
        sys.path[0] = repo_root
    else:
        sys.path.insert(0, repo_root)


_pin_repo_root()

from cma_cli.cli import main  # noqa: E402

if __name__ == "__main__":
    raise SystemExit(main())
