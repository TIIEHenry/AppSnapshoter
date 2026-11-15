"""doctor warns when the Git index records the hooks as 100644.

The test uses a temporary repository. It is not run by the r16 landing.
"""

from __future__ import annotations

import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "wiki.py"
SPEC = importlib.util.spec_from_file_location("project_wiki_r16_hooks", SCRIPT)
wiki = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = wiki
assert SPEC.loader is not None
SPEC.loader.exec_module(wiki)


HOOKS = (
    "scripts/wiki/hooks/pre-commit",
    "scripts/wiki/hooks/commit-msg",
)


class HookIndexModeTests(unittest.TestCase):
    def test_index_mode_100644_warns_until_chmod_plus_x(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            config = {
                "version": 1,
                "roots": [{"path": "docs", "role": "knowledge"}],
                "entrypoints": ["docs/INDEX.md"],
            }
            index = root / "docs/INDEX.md"
            index.parent.mkdir(parents=True)
            index.write_text("# 索引\n", encoding="utf-8")
            (root / "docs/wiki.json").write_text(json.dumps(config), encoding="utf-8")
            for path in HOOKS:
                hook = root / path
                hook.parent.mkdir(parents=True, exist_ok=True)
                hook.write_text("#!/bin/sh\n", encoding="utf-8")
                hook.chmod(0o644)
            subprocess.run(["git", "add", "--", *HOOKS], cwd=root, check=True)
            subprocess.run(["git", "update-index", "--chmod=-x", "--", *HOOKS], cwd=root, check=True)
            project = wiki.Wiki(wiki.Snapshot(root), "docs/wiki.json")
            warned = index_mode_findings(wiki.doctor_report(project))
            self.assertEqual({item["path"] for item in warned}, set(HOOKS))
            self.assertTrue(all("100644" in item["message"] for item in warned), warned)
            subprocess.run(["git", "update-index", "--chmod=+x", "--", *HOOKS], cwd=root, check=True)
            self.assertEqual(index_mode_findings(wiki.doctor_report(project)), [])


def index_mode_findings(report: dict) -> list[dict]:
    return [item for item in report["findings"] if item["rule"] == "hook-index-mode"]


if __name__ == "__main__":
    unittest.main()
