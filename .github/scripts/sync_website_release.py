#!/usr/bin/env python3
"""Sync the website and README download links and sizes with the latest GitHub releases."""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.request
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN_TAG = re.compile(r"^v(\d+\.\d+\.\d+)$")
TV_TAG = re.compile(r"^v(\d+\.\d+\.\d+)-tv$")
TEXT_FILES = ("website/index.html", "website/main.js", "README.md", "INSTALL.md")


def fetch_releases() -> list[dict]:
    repo = os.environ["GITHUB_REPOSITORY"]
    api = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "np-website-sync",
    }
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(f"{api}/repos/{repo}/releases?per_page=100", headers=headers)
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def _semver(version: str) -> tuple[int, ...]:
    return tuple(int(part) for part in version.split("."))


def _mb(size: int) -> str:
    return f"{int(size / 1_000_000 + 0.5)} MB"


def _uploaded_assets(release: dict) -> dict[str, dict]:
    return {
        asset["name"]: asset
        for asset in release.get("assets", [])
        if asset.get("state", "uploaded") == "uploaded"
    }


def _expected_main_assets(version: str) -> tuple[str, ...]:
    return (
        f"NP-Desktop-{version}.msi",
        f"np-desktop_{version}_amd64.deb",
        f"np-desktop-{version}-linux-x64.tar.gz",
        f"np-desktop-{version}-x86_64.flatpak",
        f"NewPipe_v{version}.apk",
    )


def _expected_tv_assets(version: str) -> tuple[str, ...]:
    return (f"NewPipe-TV_v{version}.apk", "checksums-tv-apk-sha256.txt")


def _latest_complete(
    releases: list[dict], tag_pattern: re.Pattern[str], expected
) -> tuple[str, dict, dict[str, dict]] | None:
    candidates = []
    for release in releases:
        match = tag_pattern.match(release.get("tag_name", ""))
        if not match or release.get("draft") or release.get("prerelease"):
            continue
        version = match.group(1)
        assets = _uploaded_assets(release)
        if not all(name in assets for name in expected(version)):
            continue
        candidates.append((version, release, assets))
    if not candidates:
        return None
    return max(candidates, key=lambda item: _semver(item[0]))


def _update_versions(text: str, old_main: str, new_main: str, new_tv: str | None) -> str:
    tv_tokens: list[str] = []
    patterns = (
        (r"NewPipe-TV_v\d+\.\d+\.\d+\.apk", lambda: f"NewPipe-TV_v{new_tv}.apk"),
        (r"NewPipe TV v\d+\.\d+\.\d+", lambda: f"NewPipe TV v{new_tv}"),
        (r"v\d+\.\d+\.\d+-tv", lambda: f"v{new_tv}-tv"),
    )
    for pattern, replacement in patterns:
        def stash(match: re.Match[str], replacement=replacement) -> str:
            index = len(tv_tokens)
            tv_tokens.append(replacement() if new_tv else match.group(0))
            return f"@@TV_TOKEN_{index}@@"

        text = re.sub(pattern, stash, text)
    text = text.replace(old_main, new_main)
    for index, token in enumerate(tv_tokens):
        text = text.replace(f"@@TV_TOKEN_{index}@@", token)
    return text


def _update_card_size(html: str, card_id: str, size: str) -> str:
    card = re.compile(
        r'<article\b[^>]*\bid="' + re.escape(card_id) + r'"[^>]*>.*?</article>', re.S
    )
    match = card.search(html)
    if not match:
        raise RuntimeError(f"download card {card_id!r} not found")
    block, count = re.subn(
        r"(<dt>Size</dt><dd>)\d+ MB(</dd>)",
        lambda m: m.group(1) + size + m.group(2),
        match.group(0),
        count=1,
    )
    if count != 1:
        raise RuntimeError(f"size entry for card {card_id!r} not found")
    return html[: match.start()] + block + html[match.end() :]


def _replace_size(text: str, pattern: str, size: str, *, exactly_one: bool = True) -> str:
    updated, count = re.subn(pattern, lambda m: m.group(1) + size, text)
    if exactly_one and count != 1:
        raise RuntimeError(f"expected one match for {pattern!r}, found {count}")
    if not exactly_one and count == 0:
        raise RuntimeError(f"no match for {pattern!r}")
    return updated


def _update_readme_row(text: str, label: str, size: str) -> str:
    pattern = r"(\|\s*" + re.escape(label) + r"\s*\|[^\n]*?\|\s*)\d+ MB(\s*\|)"
    updated, count = re.subn(pattern, lambda m: m.group(1) + size + m.group(2), text)
    if count != 1:
        raise RuntimeError(f"expected one README row for {label!r}, found {count}")
    return updated


def _apply_sizes(
    rel: str,
    text: str,
    main_assets: dict[str, dict],
    tv_assets: dict[str, dict],
    version: str,
    tv_version: str | None,
) -> str:
    def size_of(assets: dict[str, dict], name: str) -> str | None:
        return _mb(assets[name]["size"]) if name in assets else None

    win = size_of(main_assets, f"NP-Desktop-{version}.msi")
    deb = size_of(main_assets, f"np-desktop_{version}_amd64.deb")
    portable = size_of(main_assets, f"np-desktop-{version}-linux-x64.tar.gz")
    flatpak = size_of(main_assets, f"np-desktop-{version}-x86_64.flatpak")
    android = size_of(main_assets, f"NewPipe_v{version}.apk")
    tv = (
        size_of(tv_assets, f"NewPipe-TV_v{tv_version}.apk")
        if tv_version is not None
        else None
    )

    if rel == "website/index.html":
        if win:
            text = _update_card_size(text, "windows", win)
            text = _replace_size(text, r"(MSI installer · )\d+ MB", win, exactly_one=False)
            text = _replace_size(
                text, r'(<span class="btn-meta" id="recommended-meta">)\d+ MB', win
            )
        if deb:
            text = _update_card_size(text, "debian", deb)
        if portable:
            text = _update_card_size(text, "portable", portable)
        if flatpak:
            text = _update_card_size(text, "flatpak", flatpak)
        if android:
            text = _update_card_size(text, "android", android)
        if tv:
            text = _update_card_size(text, "android-tv", tv)
    elif rel == "website/main.js":
        if win:
            text = _replace_size(text, r'(meta: ")\d+ MB(?= · x64")', win)
            text = _replace_size(text, r"(MSI installer · )\d+ MB", win)
        if deb:
            text = _replace_size(text, r'(meta: ")\d+ MB(?= · amd64")', deb)
            text = _replace_size(text, r"(DEB package · )\d+ MB", deb)
        if android:
            text = _replace_size(text, r'(meta: ")\d+ MB(?= · universal")', android)
            text = _replace_size(text, r"(APK · )\d+ MB", android)
    elif rel == "README.md":
        if win:
            text = _update_readme_row(text, "Windows 10/11 (x64)", win)
        if deb:
            text = _update_readme_row(text, "Debian / Ubuntu (amd64)", deb)
        if portable:
            text = _update_readme_row(text, "Portable Linux (x64)", portable)
        if flatpak:
            text = _update_readme_row(text, "Flatpak bundle (x64)", flatpak)
        if android:
            text = _update_readme_row(text, "Android (phone / tablet)", android)
        if tv:
            text = _update_readme_row(text, "Android TV", tv)
    return text


def apply_releases(releases: list[dict], root: Path = ROOT) -> list[str]:
    main = _latest_complete(releases, MAIN_TAG, _expected_main_assets)
    if not main:
        raise RuntimeError("no complete published main release found (expected vX.Y.Z)")
    version, main_release, main_assets = main
    tv = _latest_complete(releases, TV_TAG, _expected_tv_assets)
    tv_version = tv[0] if tv else None
    tv_assets = tv[2] if tv else {}

    paths = {rel: root / rel for rel in TEXT_FILES}
    originals = {rel: path.read_text(encoding="utf-8") for rel, path in paths.items()}

    match = re.search(r'version:\s*"(\d+\.\d+\.\d+)"', originals["website/main.js"])
    if not match:
        raise RuntimeError("could not find current version in website/main.js")
    old_version = match.group(1)

    changed: list[str] = []
    for rel, path in paths.items():
        updated = _update_versions(originals[rel], old_version, version, tv_version)
        updated = _apply_sizes(
            rel, updated, main_assets, tv_assets, version, tv_version
        )
        if updated != originals[rel]:
            path.write_text(updated, encoding="utf-8")
            changed.append(rel)

    if changed:
        sitemap_path = root / "website/sitemap.xml"
        sitemap = sitemap_path.read_text(encoding="utf-8")
        updated_sitemap = re.sub(
            r"<lastmod>[^<]+</lastmod>", f"<lastmod>{date.today().isoformat()}</lastmod>", sitemap
        )
        if updated_sitemap != sitemap:
            sitemap_path.write_text(updated_sitemap, encoding="utf-8")
            changed.append("website/sitemap.xml")

    print(f"main release: {main_release['tag_name']} ({version})")
    if tv:
        print(f"tv release: {tv[1]['tag_name']} ({tv_version})")
    else:
        print("tv release: none")
    print("updated: " + ", ".join(changed) if changed else "website already in sync")
    return changed


def main() -> int:
    apply_releases(fetch_releases())
    return 0


if __name__ == "__main__":
    sys.exit(main())
