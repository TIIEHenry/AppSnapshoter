"""message_trailers keeps Docs-Reviewed across a verbose commit message.

These tests build a temporary Git repository. They are not run by the r16 landing.
"""

from __future__ import annotations

import importlib.util
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "wiki.py"
SPEC = importlib.util.spec_from_file_location("project_wiki_under_test", SCRIPT)
wiki = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = wiki
assert SPEC.loader is not None
SPEC.loader.exec_module(wiki)


DIFF = """diff --git a/docs/x.md b/docs/x.md
index 1111111..2222222 100644
--- a/docs/x.md
+++ b/docs/x.md
@@ -1 +1 @@
-old
+new
"""


def init_repo(root: Path, comment_char: str | None = None) -> None:
    subprocess.run(["git", "init", "-q"], cwd=root, check=True)
    if comment_char is not None:
        subprocess.run(["git", "config", "core.commentChar", comment_char], cwd=root, check=True)


def write_message(root: Path, text: str) -> Path:
    path = root / "COMMIT_EDITMSG"
    path.write_text(text, encoding="utf-8")
    return path


class MessageTrailerTests(unittest.TestCase):
    def values(self, root: Path, text: str) -> list[str]:
        found = wiki.message_trailers(root, str(write_message(root, text)))
        return [item.strip() for item in found]

    def test_verbose_diff_keeps_docs_reviewed(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            init_repo(root)
            text = (
                "fix docs\n\n"
                "Explain the change.\n\n"
                "Docs-Reviewed: provider 理由\n\n"
                "# Please enter the commit message\n"
                "# ------------------------ >8 ------------------------\n"
                "# Do not modify or remove the line above.\n"
                + DIFF
            )
            self.assertEqual(self.values(root, text), ["provider 理由"])

    def test_custom_comment_char(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            init_repo(root, ";")
            text = (
                "fix docs\n\n"
                "正文里有 # 井号，但不是注释。\n\n"
                "Docs-Reviewed: provider 理由\n\n"
                "; Please enter the commit message\n"
                "; ------------------------ >8 ------------------------\n"
                "; Do not modify or remove the line above.\n"
                + DIFF
            )
            self.assertEqual(self.values(root, text), ["provider 理由"])

    def test_plain_message_unchanged(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            init_repo(root)
            text = "fix docs\n\nDocs-Reviewed: provider 理由\n"
            self.assertEqual(self.values(root, text), ["provider 理由"])


if __name__ == "__main__":
    unittest.main()
