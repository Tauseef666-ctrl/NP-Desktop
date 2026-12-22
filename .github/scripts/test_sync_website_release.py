#!/usr/bin/env python3
"""Self-check for sync_website_release.py against copies of the real site files."""
from __future__ import annotations

import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import sync_website_release as sync

ROOT = sync.ROOT


def release(tag: str, files: dict[str, int]) -> dict:
    return {
        "tag_name": tag,
        "draft": False,
        "prerelease": False,
        "assets": [
            {"name": name, "size": size, "state": "uploaded"} for name, size in files.items()
        ],
    }


def main_files(version: str, base: int = 10_000_000) -> dict[str, int]:
    return {
        f"NP-Desktop-{version}.msi": base,
        f"np-desktop_{version}_amd64.deb": base + 1_000_000,
        f"np-desktop-{version}-linux-x64.tar.gz": base + 2_000_000,
        f"np-desktop-{version}-x86_64.flatpak": base + 3_000_000,
        f"NewPipe_v{version}.apk": base + 4_000_000,
    }


def tv_files(version: str, size: int = 20_000_000) -> dict[str, int]:
    return {
        f"NewPipe-TV_v{version}.apk": size,
        "checksums-tv-apk-sha256.txt": 89,
    }


class SyncTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        shutil.copytree(ROOT / "website", self.root / "website")
        for name in ("README.md", "INSTALL.md"):
            shutil.copy2(ROOT / name, self.root / name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def read(self, rel: str) -> str:
        return (self.root / rel).read_text(encoding="utf-8")

    def test_current_releases_are_in_sync(self) -> None:
        text = self.read("website/main.js")
        current = sync.re.search(r'version:\s*"(\d+\.\d+\.\d+)"', text).group(1)
        main_assets = {
            f"NP-Desktop-{current}.msi": 222_389_427,
            f"np-desktop_{current}_amd64.deb": 190_749_422,
            f"np-desktop-{current}-linux-x64.tar.gz": 214_085_361,
            f"np-desktop-{current}-x86_64.flatpak": 185_739_456,
            f"NewPipe_v{current}.apk": 17_224_864,
        }
        releases = [
            release(f"v{current}", main_assets),
            release(f"v{current}-tv", tv_files(current, size=16_746_084)),
        ]
        self.assertEqual(sync.apply_releases(releases, self.root), [])

    def test_future_release_updates_main_and_tv(self) -> None:
        releases = [
            release("v0.26.0", main_files("0.26.0")),
            release("v0.27.0", main_files("0.27.0", base=30_000_000)),
            release("v0.26.0-tv", tv_files("0.26.0")),
            release("v0.27.0-tv", tv_files("0.27.0", size=25_000_000)),
        ]
        changed = sync.apply_releases(releases, self.root)
        self.assertIn("website/index.html", changed)
        index = self.read("website/index.html")
        for text in (
            'version: "0.27.0"',
        ):
            self.assertIn(text, self.read("website/main.js"))
        self.assertIn("NP Desktop 0.27.0", index)
        self.assertIn("releases/download/v0.27.0/NP-Desktop-0.27.0.msi", index)
        self.assertIn("releases/download/v0.27.0/NewPipe_v0.27.0.apk", index)
        self.assertIn("releases/download/v0.27.0-tv/NewPipe-TV_v0.27.0.apk", index)
        self.assertIn("NewPipe TV v0.27.0 release", index)
        self.assertNotIn("0.26.0", index)
        self.assertNotIn("0.26.0", self.read("website/main.js"))
        self.assertNotIn("0.26.0", self.read("README.md"))
        self.assertIn("<dt>Size</dt><dd>30 MB</dd>", index)
        self.assertIn("<dt>Size</dt><dd>25 MB</dd>", index)
        self.assertIn("| Android TV |", self.read("README.md"))
        self.assertIn("| 30 MB |", self.read("README.md"))
        self.assertIn("| 25 MB |", self.read("README.md"))
        self.assertNotIn("@@TV_TOKEN", index + self.read("website/main.js"))
        self.assertEqual(sync.apply_releases(releases, self.root), [])

    def test_missing_new_tv_release_keeps_tv_version(self) -> None:
        releases = [
            release("v0.26.0", main_files("0.26.0")),
            release("v0.27.0", main_files("0.27.0")),
            release("v0.26.0-tv", tv_files("0.26.0")),
        ]
        sync.apply_releases(releases, self.root)
        index = self.read("website/index.html")
        self.assertIn("releases/download/v0.27.0/NewPipe_v0.27.0.apk", index)
        self.assertIn("releases/download/v0.26.0-tv/NewPipe-TV_v0.26.0.apk", index)
        self.assertIn("NewPipe TV v0.26.0 release", index)

    def test_incomplete_release_is_ignored(self) -> None:
        partial = main_files("0.28.0")
        partial.pop("NewPipe_v0.28.0.apk")
        releases = [
            release("v0.27.0", main_files("0.27.0")),
            release("v0.28.0", partial),
            release("v0.27.0-tv", tv_files("0.27.0")),
        ]
        sync.apply_releases(releases, self.root)
        self.assertIn('version: "0.27.0"', self.read("website/main.js"))
        self.assertIn("releases/download/v0.27.0/NP-Desktop-0.27.0.msi", self.read("website/index.html"))


if __name__ == "__main__":
    unittest.main()
