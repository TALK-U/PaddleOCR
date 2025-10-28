#!/usr/bin/env python3
"""Fetch the Yupp site icon and generate Android launcher assets."""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
from dataclasses import dataclass
from html.parser import HTMLParser
from pathlib import Path
from typing import Iterable, List, Optional, Tuple

BASE_URL = "https://yupp.ai/"
USER_AGENT = "YuppIconFetcher/1.0"
FALLBACK_PATHS = [
    "/apple-touch-icon.png",
    "/apple-touch-icon-precomposed.png",
    "/favicon-512x512.png",
    "/favicon-256x256.png",
    "/favicon-196x196.png",
    "/favicon-192x192.png",
    "/favicon-180x180.png",
    "/favicon-152x152.png",
    "/favicon-128.png",
    "/favicon.ico",
]

DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

ADAPTIVE_FOREGROUND_SIZE = 432
DEFAULT_BACKGROUND_COLOR = "#0B1120"

CONTENT_TYPE_EXTENSIONS = {
    "image/png": ".png",
    "image/x-icon": ".ico",
    "image/vnd.microsoft.icon": ".ico",
    "image/svg+xml": ".svg",
    "image/jpeg": ".jpg",
    "image/jpg": ".jpg",
    "image/webp": ".webp",
}


@dataclass
class IconCandidate:
    score: int
    url: str


class IconLinkParser(HTMLParser):
    def __init__(self, base_url: str) -> None:
        super().__init__()
        self._base_url = base_url
        self.icons: List[IconCandidate] = []

    def handle_starttag(self, tag: str, attrs: List[Tuple[str, Optional[str]]]) -> None:
        if tag.lower() != "link":
            return
        attr = {k.lower(): v for k, v in attrs}
        rel = attr.get("rel")
        href = attr.get("href")
        if not rel or not href:
            return
        rel_tokens = {token.strip().lower() for token in rel.split()}
        if not any(token.startswith("apple-touch-icon") for token in rel_tokens):
            return
        size_value = parse_size(attr.get("sizes"))
        resolved = urllib.parse.urljoin(self._base_url, href)
        self.icons.append(IconCandidate(score=size_value, url=resolved))


def parse_size(value: Optional[str]) -> int:
    if not value:
        return 0
    parts = value.lower().split("x")
    if len(parts) != 2:
        return 0
    try:
        width = int(parts[0])
        height = int(parts[1])
    except ValueError:
        return 0
    return width * height


def ensure_command_available(command: str) -> None:
    if shutil.which(command) is None:
        sys.exit(f"Required command '{command}' was not found. Please install ImageMagick before running this script.")


def build_request(url: str) -> urllib.request.Request:
    req = urllib.request.Request(url)
    req.add_header("User-Agent", USER_AGENT)
    return req


def fetch_html(url: str) -> Optional[str]:
    try:
        with urllib.request.urlopen(build_request(url), timeout=20) as response:
            if getattr(response, "status", 200) >= 400:
                return None
            charset = response.headers.get_content_charset() or "utf-8"
            return response.read().decode(charset, errors="ignore")
    except Exception:
        return None


def download_bytes(url: str) -> Optional[Tuple[bytes, Optional[str]]]:
    try:
        with urllib.request.urlopen(build_request(url), timeout=30) as response:
            status = getattr(response, "status", 200)
            if status >= 400:
                return None
            data = response.read()
            content_type = response.headers.get("Content-Type")
            if content_type:
                content_type = content_type.split(";")[0].strip().lower()
            return data, content_type
    except Exception:
        return None


def choose_icon() -> Tuple[bytes, str]:
    html = fetch_html(BASE_URL)
    candidates: List[str] = []
    if html:
        parser = IconLinkParser(BASE_URL)
        parser.feed(html)
        parser.close()
        for candidate in sorted(parser.icons, key=lambda item: item.score, reverse=True):
            candidates.append(candidate.url)
    for path in FALLBACK_PATHS:
        candidates.append(urllib.parse.urljoin(BASE_URL, path))

    seen = set()
    for candidate_url in candidates:
        if candidate_url in seen:
            continue
        seen.add(candidate_url)
        downloaded = download_bytes(candidate_url)
        if downloaded:
            data, content_type = downloaded
            extension = guess_extension(candidate_url, content_type)
            return data, extension
    raise RuntimeError("Failed to download a launcher icon from yupp.ai")


def guess_extension(url: str, content_type: Optional[str]) -> str:
    if content_type and content_type in CONTENT_TYPE_EXTENSIONS:
        return CONTENT_TYPE_EXTENSIONS[content_type]
    parsed = urllib.parse.urlparse(url)
    ext = os.path.splitext(parsed.path)[1].lower()
    if ext:
        return ext
    return ".png"


def write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def convert_image(source: Path, destination: Path, size: Optional[int] = None) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    cmd = ["convert", str(source)]
    if size is not None:
        cmd.extend([
            "-resize",
            f"{size}x{size}",
            "-gravity",
            "center",
            "-extent",
            f"{size}x{size}",
        ])
    cmd.extend(["-background", "none", "-alpha", "on", str(destination)])
    subprocess.run(cmd, check=True)


def to_png(source: Path, destination: Path) -> None:
    cmd = ["convert", str(source)]
    if source.suffix.lower() == ".ico":
        cmd[1] = f"{source}[0]"
    cmd.extend(["-background", "none", "-alpha", "on", str(destination)])
    subprocess.run(cmd, check=True)


def sample_background_color(image: Path) -> str:
    try:
        result = subprocess.check_output(
            [
                "convert",
                str(image),
                "-background",
                "white",
                "-alpha",
                "remove",
                "-alpha",
                "off",
                "-scale",
                "1x1!",
                "-format",
                "%[hex:p{0,0}]",
                "info:-",
            ],
            text=True,
        ).strip()
        if not result:
            return DEFAULT_BACKGROUND_COLOR
        hex_color = result[:6].upper()
        return f"#{hex_color}"
    except Exception:
        return DEFAULT_BACKGROUND_COLOR


def update_background_color(res_dir: Path, color: str) -> None:
    xml_path = res_dir / "values" / "ic_launcher_background.xml"
    xml_path.parent.mkdir(parents=True, exist_ok=True)
    xml_content = (
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
        "<resources>\n"
        f"    <color name=\"ic_launcher_background\">{color}</color>\n"
        "</resources>\n"
    )
    xml_path.write_text(xml_content, encoding="utf-8")


def generate_launcher_assets(res_dir: Path, source_png: Path) -> None:
    drawable_dir = res_dir / "drawable"
    foreground_path = drawable_dir / "ic_launcher_foreground.png"
    convert_image(source_png, foreground_path, size=ADAPTIVE_FOREGROUND_SIZE)

    for density, size in DENSITIES.items():
        mipmap_dir = res_dir / f"mipmap-{density}"
        icon_path = mipmap_dir / "ic_launcher.png"
        round_path = mipmap_dir / "ic_launcher_round.png"
        convert_image(source_png, icon_path, size=size)
        convert_image(source_png, round_path, size=size)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.parse_args()

    ensure_command_available("convert")

    repo_root = Path(__file__).resolve().parents[1]
    res_dir = repo_root / "android" / "app" / "src" / "main" / "res"

    try:
        data, extension = choose_icon()
    except RuntimeError as error:
        sys.exit(str(error))

    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp_path = Path(tmp_dir) / f"icon{extension}"
        write_bytes(tmp_path, data)
        png_path = Path(tmp_dir) / "icon.png"
        to_png(tmp_path, png_path)

        generate_launcher_assets(res_dir, png_path)
        color = sample_background_color(png_path)
        update_background_color(res_dir, color)

    print("Launcher icon assets updated.")


if __name__ == "__main__":
    main()
