#!/usr/bin/env python3
"""Convert pinned upstream lexicon sources into plain-pinyin Rime dict.yaml files.

Inputs (expected in --src):
  wanxiang/{zi,jichu,duoyin,cuoyin,diming,mingren,yiren}.dict.yaml  (CC-BY-4.0)
  thuocl/THUOCL_{IT,chengyu,caijing,law,medical,food}.txt           (MIT)
  aosp/en_US_wordlist.combined.gz                                   (Apache-2.0)

Outputs (written to --out):
  silan_pinyin.zi.dict.yaml
  silan_pinyin.base.dict.yaml
  silan_pinyin.ext.dict.yaml
  silan_pinyin.thuocl.dict.yaml
  silan_en.aosp.dict.yaml
"""

from __future__ import annotations

import argparse
import gzip
import json
import re
import unicodedata
from pathlib import Path

TONE_MAP = str.maketrans(
    {
        "ā": "a", "á": "a", "ǎ": "a", "à": "a",
        "ō": "o", "ó": "o", "ǒ": "o", "ò": "o",
        "ē": "e", "é": "e", "ě": "e", "è": "e",
        "ī": "i", "í": "i", "ǐ": "i", "ì": "i",
        "ū": "u", "ú": "u", "ǔ": "u", "ù": "u",
        "ǖ": "v", "ǘ": "v", "ǚ": "v", "ǜ": "v", "ü": "v",
        "ń": "n", "ň": "n", "ǹ": "n",
        "ḿ": "m",
        "ê": "e",
    }
)

VALID_SYLLABLE_RE = re.compile(r"^[a-z]+$")
ASCII_ALPHA_RE = re.compile(r"^[A-Za-z]{2,}$")

# Thresholds chosen to balance candidate accuracy, APK size, and first-launch Rime deploy speed.
JICHU_TOP_N = 400_000
DIMING_MIN_WEIGHT = 15  # Drops uncounted weight=10 hamlet/village tail while keeping cities/counties/towns.
THUOCL_FILES = (
    "THUOCL_IT.txt",
    "THUOCL_chengyu.txt",
    "THUOCL_caijing.txt",
    "THUOCL_law.txt",
    "THUOCL_medical.txt",
    "THUOCL_food.txt",
)
THUOCL_FALLBACK_MIN_DF = 50
THUOCL_CHAR_DOMINANCE = 0.85
EN_TOP_N = 40_000


def strip_tone(raw_pinyin: str) -> str | None:
    parts: list[str] = []
    for tok in raw_pinyin.strip().split():
        # Strip optional auxiliary code suffix (e.g. "ni;r") if present.
        tok = tok.split(";", 1)[0]
        tok = unicodedata.normalize("NFC", tok).lower().translate(TONE_MAP)
        tok = "".join(
            ch for ch in unicodedata.normalize("NFD", tok) if unicodedata.category(ch) != "Mn"
        )
        if not VALID_SYLLABLE_RE.match(tok):
            return None
        parts.append(tok)
    return " ".join(parts) if parts else None


def load_wanxiang_dict(path: Path) -> dict[tuple[str, str], int]:
    """Read a Wanxiang dict.yaml, strip tones/aux codes, and sum weights on merged keys."""
    merged: dict[tuple[str, str], int] = {}
    in_body = False
    with path.open("r", encoding="utf-8") as fh:
        for line in fh:
            line = line.rstrip("\r\n")
            if not in_body:
                if line == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            cols = line.split("\t")
            if len(cols) < 2:
                continue
            word = cols[0].strip()
            if not word:
                continue
            py = strip_tone(cols[1])
            if not py:
                continue
            weight = int(cols[2]) if len(cols) >= 3 and cols[2].strip().isdigit() else 1
            key = (word, py)
            merged[key] = merged.get(key, 0) + weight
    return merged


def write_rime_dict(
    out_path: Path,
    name: str,
    header_comment: str,
    entries: list[tuple[str, str, int]],
) -> int:
    with out_path.open("w", encoding="utf-8", newline="\n") as fh:
        fh.write("# Rime dictionary\n")
        fh.write("# encoding: utf-8\n")
        for line in header_comment.strip().splitlines():
            fh.write(f"# {line}\n")
        fh.write("---\n")
        fh.write(f"name: {name}\n")
        fh.write('version: "1.0"\n')
        fh.write("sort: by_weight\n")
        fh.write("...\n")
        for word, code, weight in entries:
            fh.write(f"{word}\t{code}\t{weight}\n")
    return out_path.stat().st_size


def is_pure_cjk(word: str) -> bool:
    return bool(word) and all("\u4e00" <= ch <= "\u9fff" for ch in word)


def build_english_entries(aosp_gz: Path) -> list[tuple[str, str, int]]:
    best_by_word: dict[str, int] = {}
    with gzip.open(aosp_gz, "rt", encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line.startswith("word="):
                continue
            fields: dict[str, str] = {}
            for item in line.split(","):
                if "=" in item:
                    k, v = item.split("=", 1)
                    fields[k] = v
            word = fields.get("word", "")
            flags = fields.get("flags", "")
            if not ASCII_ALPHA_RE.match(word):
                continue
            if "possibly_offensive" in flags or "not_a_word" in flags:
                continue
            freq_str = fields.get("f", "0")
            freq = int(freq_str) if freq_str.isdigit() else 0
            if freq <= 0:
                continue
            prev = best_by_word.get(word)
            if prev is None or freq > prev:
                best_by_word[word] = freq

    ranked = sorted(best_by_word.items(), key=lambda kv: (-kv[1], kv[0].lower(), kv[0]))[:EN_TOP_N]
    return [(word, word.lower(), freq) for word, freq in ranked]


def build_all(src_dir: Path, out_dir: Path) -> dict[str, object]:
    out_dir.mkdir(parents=True, exist_ok=True)
    wx_dir = src_dir / "wanxiang"
    thu_dir = src_dir / "thuocl"
    aosp_gz = src_dir / "aosp" / "en_US_wordlist.combined.gz"

    stats: dict[str, object] = {}

    # 1. Single characters (full Wanxiang zi.dict.yaml)
    zi_map = load_wanxiang_dict(wx_dir / "zi.dict.yaml")
    zi_entries = sorted(
        ((w, py, wt) for (w, py), wt in zi_map.items()),
        key=lambda x: (-x[2], x[1], x[0]),
    )
    zi_bytes = write_rime_dict(
        out_dir / "silan_pinyin.zi.dict.yaml",
        "silan_pinyin.zi",
        "Derived from amzxyz/rime-wanxiang-data dicts/zi.dict.yaml (CC-BY-4.0).\n"
        "Modifications: stripped tone marks and merged duplicate (char, pinyin) weights.",
        zi_entries,
    )
    stats["zi"] = {"entries": len(zi_entries), "bytes": zi_bytes}

    # Dominant single-character reading index for unambiguous THUOCL fallback.
    char_readings: dict[str, list[tuple[int, str]]] = {}
    for (w, py), wt in zi_map.items():
        if len(w) == 1:
            char_readings.setdefault(w, []).append((wt, py))
    dominant_py: dict[str, str] = {}
    for ch, items in char_readings.items():
        items.sort(reverse=True)
        total = sum(wt for wt, _ in items)
        if total > 0 and items[0][0] / total >= THUOCL_CHAR_DOMINANCE:
            dominant_py[ch] = items[0][1]

    # 2. Core phrases (pruned Wanxiang jichu.dict.yaml, top JICHU_TOP_N by weight)
    jichu_map = load_wanxiang_dict(wx_dir / "jichu.dict.yaml")
    jichu_sorted = sorted(
        ((w, py, wt) for (w, py), wt in jichu_map.items()),
        key=lambda x: (-x[2], x[0], x[1]),
    )
    base_entries = jichu_sorted[:JICHU_TOP_N]
    base_min_weight = base_entries[-1][2] if base_entries else 0
    base_bytes = write_rime_dict(
        out_dir / "silan_pinyin.base.dict.yaml",
        "silan_pinyin.base",
        f"Derived from amzxyz/rime-wanxiang-data dicts/jichu.dict.yaml (CC-BY-4.0).\n"
        f"Modifications: stripped tone marks, kept top {JICHU_TOP_N:,} entries by frequency "
        f"(weight >= {base_min_weight}) out of {len(jichu_sorted):,}.",
        base_entries,
    )
    stats["base"] = {
        "raw_entries": len(jichu_sorted),
        "entries": len(base_entries),
        "min_weight": base_min_weight,
        "bytes": base_bytes,
    }

    # Index of full jichu by word for exact polyphone lookup when supplementing THUOCL.
    jichu_by_word: dict[str, tuple[str, int]] = {}
    for w, py, wt in jichu_sorted:
        jichu_by_word.setdefault(w, (py, wt))

    # 3. Wanxiang extension tables (duoyin + cuoyin + diming(wt>=15) + mingren + yiren)
    base_pairs = {(w, py) for w, py, _ in base_entries}
    covered_words = {w for w, _, _ in base_entries}
    ext_merged: dict[tuple[str, str], int] = {}
    ext_breakdown: dict[str, int] = {}

    for fname, min_wt, keep_even_if_in_base in (
        ("duoyin.dict.yaml", 1, True),
        ("cuoyin.dict.yaml", 1, True),
        ("diming.dict.yaml", DIMING_MIN_WEIGHT, False),
        ("mingren.dict.yaml", 1, False),
        ("yiren.dict.yaml", 1, False),
    ):
        tbl = load_wanxiang_dict(wx_dir / fname)
        kept = 0
        for (w, py), wt in tbl.items():
            if wt < min_wt:
                continue
            if not keep_even_if_in_base and (w, py) in base_pairs:
                continue
            prev = ext_merged.get((w, py))
            if prev is None or wt > prev:
                ext_merged[(w, py)] = wt
            covered_words.add(w)
            kept += 1
        ext_breakdown[fname] = kept

    ext_entries = sorted(
        ((w, py, wt) for (w, py), wt in ext_merged.items()),
        key=lambda x: (-x[2], x[0], x[1]),
    )
    ext_bytes = write_rime_dict(
        out_dir / "silan_pinyin.ext.dict.yaml",
        "silan_pinyin.ext",
        "Derived from amzxyz/rime-wanxiang-data dicts/{duoyin,cuoyin,diming,mingren,yiren}.dict.yaml (CC-BY-4.0).\n"
        f"Modifications: stripped tone marks and 4th-column notes; pruned diming to weight >= {DIMING_MIN_WEIGHT}; deduplicated against base.",
        ext_entries,
    )
    stats["ext"] = {"entries": len(ext_entries), "bytes": ext_bytes, "breakdown": ext_breakdown}

    # 4. THUOCL domain supplement (MIT words, Wanxiang pinyin lookup + unambiguous char fallback)
    thu_merged: dict[tuple[str, str], int] = {}
    thu_from_wx_py = 0
    thu_from_zi_py = 0
    for fname in THUOCL_FILES:
        fpath = thu_dir / fname
        with fpath.open("r", encoding="utf-8") as fh:
            for line in fh:
                parts = line.strip().split()
                if len(parts) < 2:
                    continue
                word = parts[0]
                if not is_pure_cjk(word) or not (2 <= len(word) <= 8):
                    continue
                if word in covered_words:
                    continue
                df = int(parts[1]) if parts[1].isdigit() else 0
                if word in jichu_by_word:
                    py, wx_wt = jichu_by_word[word]
                    wt = max(100, min(400, wx_wt))
                    key = (word, py)
                    if key not in thu_merged or wt > thu_merged[key]:
                        thu_merged[key] = wt
                    thu_from_wx_py += 1
                elif df >= THUOCL_FALLBACK_MIN_DF:
                    pys = [dominant_py.get(ch) for ch in word]
                    if all(pys):
                        py = " ".join(p for p in pys if p is not None)
                        wt = max(50, min(250, df // 50))
                        key = (word, py)
                        if key not in thu_merged or wt > thu_merged[key]:
                            thu_merged[key] = wt
                        thu_from_zi_py += 1

    thu_entries = sorted(
        ((w, py, wt) for (w, py), wt in thu_merged.items()),
        key=lambda x: (-x[2], x[0], x[1]),
    )
    thu_bytes = write_rime_dict(
        out_dir / "silan_pinyin.thuocl.dict.yaml",
        "silan_pinyin.thuocl",
        "Derived from thunlp/THUOCL (MIT) domain wordlists (IT, chengyu, caijing, law, medical, food).\n"
        "Pinyin readings resolved via Wanxiang (CC-BY-4.0) full phrase table or unambiguous single-char readings.",
        thu_entries,
    )
    stats["thuocl"] = {
        "entries": len(thu_entries),
        "from_wanxiang_py": thu_from_wx_py,
        "from_unambig_zi_py": thu_from_zi_py,
        "bytes": thu_bytes,
    }

    # 5. AOSP LatinIME English wordlist (Apache-2.0)
    en_entries = build_english_entries(aosp_gz)
    en_bytes = write_rime_dict(
        out_dir / "silan_en.aosp.dict.yaml",
        "silan_en.aosp",
        f"Derived from AOSP platform/packages/inputmethods/LatinIME en_US_wordlist.combined.gz (Apache-2.0).\n"
        f"Modifications: extracted top {EN_TOP_N:,} alphabetic non-offensive words (len >= 2) with AOSP frequencies.",
        en_entries,
    )
    stats["en_aosp"] = {
        "entries": len(en_entries),
        "min_freq": en_entries[-1][2] if en_entries else 0,
        "bytes": en_bytes,
    }

    return stats


def main() -> None:
    parser = argparse.ArgumentParser(description="Build Silan IME Rime dictionaries.")
    parser.add_argument("--src", type=Path, required=True, help="Directory holding downloaded upstream sources")
    parser.add_argument("--out", type=Path, required=True, help="Output directory for generated .dict.yaml files")
    parser.add_argument("--stats", type=Path, help="Optional JSON path to write build stats")
    args = parser.parse_args()

    stats = build_all(args.src, args.out)
    summary = json.dumps(stats, ensure_ascii=False, indent=2)
    print(summary)
    if args.stats:
        args.stats.write_text(summary + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
