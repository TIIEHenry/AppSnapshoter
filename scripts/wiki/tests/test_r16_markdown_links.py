"""markdown_links keeps parsing after an unclosed '['.

These tests are not run by the r16 landing.
"""

from __future__ import annotations

import importlib.util
import json
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "wiki.py"
SPEC = importlib.util.spec_from_file_location("project_wiki_r16_links", SCRIPT)
wiki = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = wiki
assert SPEC.loader is not None
SPEC.loader.exec_module(wiki)


def targets(text: str, path: str = "docs/other.md") -> list[str]:
    return [link.target for link in wiki.markdown_links(text, path)]


class MarkdownLinkTests(unittest.TestCase):
    def test_ordinary_links_unchanged(self):
        text = (
            "见 [甲](a.md) 和 ![图](b.png)。\n\n"
            "[跨行\n标签](d.md)\n\n"
            "[乙][id]\n\n"
            "[id]: c.md\n"
        )
        self.assertEqual(targets(text, "docs/n.md"), ["a.md", "b.png", "d.md", "c.md"])

    def test_unclosed_bracket_does_not_hide_later_link(self):
        text = "下标范围 [0, n) 之内。\n\n[旧页](old.md)\n"
        self.assertEqual(targets(text), ["old.md"])

    def test_bracket_split_across_paragraphs_keeps_middle_link(self):
        text = "段一 [x\n\n段二 [中](mid.md) 还在。\n\n段三 y]\n"
        self.assertEqual(targets(text), ["mid.md"])

    def test_code_span_brackets_do_not_hide_the_next_link(self):
        text = "代码 `[0, n)` 不算。\n\n[页](page.md)\n"
        self.assertEqual(targets(text), ["page.md"])


class UnclosedBracketCheckTests(unittest.TestCase):
    def test_broken_link_after_unclosed_bracket_is_reported(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            write_wiki(
                root,
                {
                    "docs/INDEX.md": "# 索引\n",
                    "docs/other.md": "下标范围 [0, n) 之内。\n\n[缺失](missing.md)\n",
                },
            )
            findings = wiki.check(load_wiki(root))
            broken = [item for item in findings if item.rule == "broken-link"]
            self.assertTrue(any(item.key == "missing.md" for item in broken), broken)


class UnclosedBracketArchiveTests(unittest.TestCase):
    def test_incoming_link_is_previewed_and_rewritten(self):
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw)
            write_wiki(
                root,
                {
                    "docs/INDEX.md": "# 索引\n\n[其他](other.md)\n",
                    "docs/old.md": "# 旧页\n\n将要归档。\n",
                    "docs/other.md": "下标范围 [0, n) 之内。\n\n见 [旧页](old.md)。\n",
                },
            )
            project = load_wiki(root)
            plan = wiki.archive_plan(project, "docs/old.md")
            incoming = [item for item in plan["affected"] if item["path"] == "docs/other.md"]
            self.assertEqual(len(incoming), 1, plan["affected"])
            self.assertEqual(incoming[0]["target"], "old.md")
            self.assertEqual(incoming[0]["direction"], "incoming")
            self.assertEqual(incoming[0]["suggested_target"], "../archive/docs/old.md")
            result = wiki.archive_apply(project, "docs/old.md", plan["plan_sha256"], None)
            self.assertIn("rewrote links in docs/other.md", result["writes"])
            rewritten = (root / "docs/other.md").read_text(encoding="utf-8")
            self.assertIn("](../archive/docs/old.md)", rewritten)
            self.assertTrue((root / "archive/docs/old.md").is_file())


def write_wiki(root: Path, pages: dict[str, str]) -> None:
    config = {
        "version": 1,
        "roots": [
            {"path": "docs", "role": "knowledge"},
            {"path": "archive", "role": "archive"},
        ],
        "archive_root": "archive",
        "entrypoints": ["docs/INDEX.md"],
    }
    pages = {"docs/wiki.json": json.dumps(config), **pages}
    for path, text in pages.items():
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")


def load_wiki(root: Path):
    return wiki.Wiki(wiki.Snapshot(root), "docs/wiki.json")


if __name__ == "__main__":
    unittest.main()
