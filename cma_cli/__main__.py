"""Module entrypoint for `python -m cma_cli`."""

import sys

from .cli import main

if __name__ == "__main__":
    sys.exit(main())
