#!/usr/bin/env python3
"""Fetch pinned Silan lexicon sources, build Rime dictionaries, and pre-deploy for Windows.

Mirrors the pinned upstream revisions from scripts/fetch-deps.sh (zero LGPL assets)
and overlays windows/rime/default.custom.yaml for desktop candidate paging and all 3 schemas.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

WANXIANG_REV = "f9aca0d3e2c578fc1d471454d6ff06832f124e55"
THUOCL_REV = "a30ce79d895d01ab5132a5c74c29703ff7efb4cc"
AOSP_LATINIME_REV = "127336e9f29d69607eab55982324b210279ae8c5"
EMOJI_VERSION = "16.0"
EMOJI_TEST_URL = f"https://www.unicode.org/Public/emoji/{EMOJI_VERSION}/emoji-test.txt"
EMOJI_TEST_SHA256 = "24f0c534e86cf142e2496953e8f0e46a3e702392911eddcd29c6cced85139697"

WANXIANG_FILES = (
    "zi.dict.yaml",
    "jichu.dict.yaml",
    "duoyin.dict.yaml",
    "cuoyin.dict.yaml",
    "diming.dict.yaml",
    "mingren.dict.yaml",
    "yiren.dict.yaml",
)
THUOCL_FILES = (
    "THUOCL_IT.txt",
    "THUOCL_chengyu.txt",
    "THUOCL_caijing.txt",
    "THUOCL_law.txt",
    "THUOCL_medical.txt",
    "THUOCL_food.txt",
)

LEX_REV = f"wanxiang={WANXIANG_REV} thuocl={THUOCL_REV} aosp={AOSP_LATINIME_REV} emoji={EMOJI_VERSION}:{EMOJI_TEST_SHA256}"


def download_bytes(url: str, retries: int = 5) -> bytes:
    last_err: Exception | None = None
    for attempt in range(1, retries + 1):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "silan-ime-windows-builder/1.0"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                return resp.read()
        except Exception as exc:  # noqa: BLE001
            last_err = exc
            if attempt < retries:
                time.sleep(2 * attempt)
    raise RuntimeError(f"Failed to download {url} after {retries} tries: {last_err}")


def sha256_hex(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def ensure_lexicon_sources(lex_src: Path) -> None:
    rev_file = lex_src / ".rev"
    if rev_file.is_file() and rev_file.read_text(encoding="utf-8").strip() == LEX_REV:
        print(f"[lexicon] reusing cached sources at {lex_src}")
        return

    if lex_src.exists():
        shutil.rmtree(lex_src)
    for sub in ("wanxiang", "thuocl", "aosp", "unicode"):
        (lex_src / sub).mkdir(parents=True, exist_ok=True)

    for fname in WANXIANG_FILES:
        url = f"https://raw.githubusercontent.com/amzxyz/rime-wanxiang-data/{WANXIANG_REV}/dicts/{fname}"
        print(f"[lexicon] fetching {fname}")
        (lex_src / "wanxiang" / fname).write_bytes(download_bytes(url))

    for fname in THUOCL_FILES:
        url = f"https://raw.githubusercontent.com/thunlp/THUOCL/{THUOCL_REV}/data/{fname}"
        print(f"[lexicon] fetching {fname}")
        (lex_src / "thuocl" / fname).write_bytes(download_bytes(url))

    aosp_url = (
        f"https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/"
        f"{AOSP_LATINIME_REV}/dictionaries/en_US_wordlist.combined.gz?format=TEXT"
    )
    print("[lexicon] fetching AOSP en_US_wordlist.combined.gz")
    aosp_b64 = download_bytes(aosp_url)
    (lex_src / "aosp" / "en_US_wordlist.combined.gz").write_bytes(base64.b64decode(aosp_b64))

    print("[lexicon] fetching Unicode emoji-test.txt")
    emoji_path = lex_src / "unicode" / "emoji-test.txt"
    emoji_path.write_bytes(download_bytes(EMOJI_TEST_URL))
    actual = sha256_hex(emoji_path)
    if actual != EMOJI_TEST_SHA256:
        raise RuntimeError(f"emoji-test.txt SHA-256 mismatch: expected={EMOJI_TEST_SHA256} actual={actual}")

    rev_file.write_text(LEX_REV + "\n", encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description="Build & pre-deploy Silan Rime data for Windows.")
    parser.add_argument("--repo-root", type=Path, required=True)
    parser.add_argument("--lex-src", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--deployer", type=Path, default=None, help="Path to rime_deployer.exe")
    args = parser.parse_args()

    repo_root = args.repo_root.resolve()
    lex_src = args.lex_src.resolve()
    out_dir = args.out.resolve()

    ensure_lexicon_sources(lex_src)

    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    build_lexicon = repo_root / "scripts" / "build-lexicon.py"
    print(f"[lexicon] running {build_lexicon}")
    subprocess.run(
        [sys.executable, str(build_lexicon), "--src", str(lex_src), "--out", str(out_dir)],
        check=True,
    )

    rime_src = repo_root / "app" / "src" / "main" / "rime"
    for pattern in ("*.yaml", "*.lua"):
        for f in sorted(rime_src.glob(pattern)):
            shutil.copy2(f, out_dir / f.name)

    win_custom = repo_root / "windows" / "rime" / "default.custom.yaml"
    if win_custom.is_file():
        shutil.copy2(win_custom, out_dir / "default.custom.yaml")

    if args.deployer is not None:
        deployer = args.deployer.resolve()
        build_dir = out_dir / "build"
        build_dir.mkdir(parents=True, exist_ok=True)
        print(f"[rime] running {deployer} --build {out_dir}")
        subprocess.run(
            [str(deployer), "--build", str(out_dir), str(out_dir), str(build_dir)],
            check=True,
            cwd=str(deployer.parent),
        )
        # Keep shared data clean of transient user files created by deployer.
        for transient in ("installation.yaml", "user.yaml"):
            p = out_dir / transient
            if p.is_file():
                p.unlink()

        required_bins = (
            "silan_pinyin.table.bin",
            "silan_pinyin.prism.bin",
            "silan_pinyin_fuzzy.prism.bin",
            "silan_shuangpin_xiaohe.prism.bin",
            "silan_en.table.bin",
        )
        missing = [name for name in required_bins if not (build_dir / name).is_file()]
        if missing:
            present = sorted(p.name for p in build_dir.iterdir())
            raise RuntimeError(f"Missing prebuilt Rime binaries: {missing}; present={present}")
        print(f"[rime] prebuilt binaries verified ({len(list(build_dir.iterdir()))} files in build/)")


if __name__ == "__main__":
    main()
