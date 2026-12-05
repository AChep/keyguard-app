#!/usr/bin/env python3
"""Test Keyguard's Android autofill on live login pages in several browsers.

The guide is integration/autofillSites/README.md.
"""

from __future__ import annotations

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "integration" / "autofillSites"))

from harness.cli import main  # noqa: E402

if __name__ == "__main__":
    sys.exit(main())
