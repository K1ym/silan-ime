#!/usr/bin/env python3
"""Convert pinned upstream lexicon sources into plain-pinyin Rime dict.yaml files.

Inputs (expected in --src):
  wanxiang/{zi,jichu,duoyin,cuoyin,diming,mingren,yiren}.dict.yaml  (CC-BY-4.0)
  thuocl/THUOCL_{IT,chengyu,caijing,law,medical,food}.txt           (MIT)
  aosp/en_US_wordlist.combined.gz                                   (Apache-2.0)
  unicode/emoji-test.txt                                            (Unicode License v3)

Outputs (written to --out):
  silan_pinyin.zi.dict.yaml
  silan_pinyin.base.dict.yaml
  silan_pinyin.ext.dict.yaml
  silan_pinyin.thuocl.dict.yaml
  silan_en.aosp.dict.yaml
  silan_predict_seed.tsv
  silan_emoji.tsv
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

# Next-word prediction seed derived from Wanxiang jichu + zi (CC-BY-4.0).
PREDICT_SEED_PHRASE_TOP_N = 300_000
PREDICT_SEED_MIN_PHRASE_WEIGHT = 500
PREDICT_SEED_MIN_CHAR_WEIGHT = 50_000
PREDICT_SEED_CHAR_WEIGHT_SCALE = 0.05
PREDICT_SEED_MAX_PREFIXES = 12_000
PREDICT_SEED_MAX_NEXT_PER_PREFIX = 8

# Canonical Unicode emoji groups kept in silan_emoji.tsv (Component and skin-tone variants skipped).
EMOJI_GROUPS = (
    "Smileys & Emotion",
    "People & Body",
    "Animals & Nature",
    "Food & Drink",
    "Travel & Places",
    "Activities",
    "Objects",
    "Symbols",
    "Flags",
)
EMOJI_SKIN_TONE_MODIFIERS = frozenset({0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF})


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


def build_prediction_seed(
    jichu_map: dict[tuple[str, str], int],
    zi_map: dict[tuple[str, str], int],
    out_path: Path,
) -> dict[str, int]:
    """Derive a compact next-word seed TSV from Wanxiang compound phrases (CC-BY-4.0)."""
    word_weights: dict[str, int] = {}
    for (w, _), wt in jichu_map.items():
        if is_pure_cjk(w):
            word_weights[w] = word_weights.get(w, 0) + wt

    char_weights: dict[str, int] = {}
    for (w, _), wt in zi_map.items():
        if len(w) == 1 and is_pure_cjk(w):
            char_weights[w] = char_weights.get(w, 0) + wt

    top_phrases = sorted(
        word_weights.items(),
        key=lambda kv: (-kv[1], kv[0]),
    )[:PREDICT_SEED_PHRASE_TOP_N]
    vocab_multi = {
        w: wt for w, wt in top_phrases
        if len(w) >= 2 and wt >= PREDICT_SEED_MIN_PHRASE_WEIGHT
    }
    vocab_char = {
        ch: wt for ch, wt in char_weights.items()
        if wt >= PREDICT_SEED_MIN_CHAR_WEIGHT
    }

    next_map: dict[str, dict[str, int]] = {}
    for phrase, wt in top_phrases:
        length = len(phrase)
        if not (2 <= length <= 5) or wt < PREDICT_SEED_MIN_PHRASE_WEIGHT:
            continue
        best_split: tuple[str, str] | None = None
        best_score = -1.0
        for cut in range(1, length):
            left, right = phrase[:cut], phrase[cut:]
            wl = vocab_char.get(left, 0) if len(left) == 1 else vocab_multi.get(left, 0)
            wr = vocab_char.get(right, 0) if len(right) == 1 else vocab_multi.get(right, 0)
            if wl <= 0 or wr <= 0:
                continue
            nl = wl * (PREDICT_SEED_CHAR_WEIGHT_SCALE if len(left) == 1 else 1.0)
            nr = wr * (PREDICT_SEED_CHAR_WEIGHT_SCALE if len(right) == 1 else 1.0)
            score = nl * nr
            if score > best_score:
                best_score = score
                best_split = (left, right)
        if best_split is None:
            continue
        left, right = best_split
        bucket = next_map.setdefault(left, {})
        bucket[right] = bucket.get(right, 0) + wt

    ranked_prefixes = sorted(
        next_map.items(),
        key=lambda kv: (-sum(kv[1].values()), kv[0]),
    )[:PREDICT_SEED_MAX_PREFIXES]

    total_pairs = 0
    with out_path.open("w", encoding="utf-8", newline="\n") as fh:
        fh.write("# Silan IME next-word prediction seed (UTF-8 TSV: prefix\\tnext1,next2,...)\n")
        fh.write("# Derived from amzxyz/rime-wanxiang-data dicts/{jichu,zi}.dict.yaml (CC-BY-4.0).\n")
        for prefix, continuations in ranked_prefixes:
            top_next = [
                word for word, _ in sorted(
                    continuations.items(),
                    key=lambda kv: (-kv[1], kv[0]),
                )[:PREDICT_SEED_MAX_NEXT_PER_PREFIX]
            ]
            if not top_next:
                continue
            fh.write(f"{prefix}\t{','.join(top_next)}\n")
            total_pairs += len(top_next)

    return {
        "prefixes": len(ranked_prefixes),
        "pairs": total_pairs,
        "bytes": out_path.stat().st_size,
    }


def build_emoji_asset(emoji_test_path: Path, out_path: Path) -> dict[str, object]:
    """Generate compact UTF-8 TSV grouped emoji catalog from Unicode emoji-test.txt (Unicode License v3)."""
    grouped: dict[str, list[str]] = {group: [] for group in EMOJI_GROUPS}
    seen_per_group: dict[str, set[str]] = {group: set() for group in EMOJI_GROUPS}
    current_group: str | None = None

    with emoji_test_path.open("r", encoding="utf-8") as fh:
        for raw_line in fh:
            line = raw_line.strip()
            if line.startswith("# group:"):
                current_group = line.split(":", 1)[1].strip()
                continue
            if not line or line.startswith("#") or ";" not in line:
                continue
            if current_group not in grouped:
                continue
            codepoints_part, rest = line.split(";", 1)
            status = rest.split("#", 1)[0].strip()
            if status != "fully-qualified":
                continue
            cps = [int(token, 16) for token in codepoints_part.strip().split()]
            if not cps or any(cp in EMOJI_SKIN_TONE_MODIFIERS for cp in cps):
                continue
            emoji = "".join(chr(cp) for cp in cps)
            if any(ch.isspace() for ch in emoji):
                continue
            if emoji not in seen_per_group[current_group]:
                seen_per_group[current_group].add(emoji)
                grouped[current_group].append(emoji)

    with out_path.open("w", encoding="utf-8", newline="\n") as fh:
        fh.write("# Silan IME emoji catalog (UTF-8 TSV: group\\temoji1 emoji2 ...)\n")
        fh.write("# Derived from Unicode Emoji 16.0 emoji-test.txt (Unicode License v3, https://www.unicode.org/license.txt).\n")
        fh.write("# Fully-qualified emoji only; Component group and skin-tone variants (U+1F3FB..U+1F3FF) omitted.\n")
        for group in EMOJI_GROUPS:
            items = grouped[group]
            fh.write(f"{group}\t{' '.join(items)}\n")

    return {
        "total": sum(len(v) for v in grouped.values()),
        "groups": {group: len(grouped[group]) for group in EMOJI_GROUPS},
        "bytes": out_path.stat().st_size,
    }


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

    # 6. Next-word prediction seed derived from Wanxiang jichu + zi (CC-BY-4.0)
    stats["predict_seed"] = build_prediction_seed(
        jichu_map=jichu_map,
        zi_map=zi_map,
        out_path=out_dir / "silan_predict_seed.tsv",
    )

    # 7. Compact grouped emoji catalog derived from Unicode emoji-test.txt (Unicode License v3)
    emoji_test_path = src_dir / "unicode" / "emoji-test.txt"
    stats["emoji"] = build_emoji_asset(
        emoji_test_path=emoji_test_path,
        out_path=out_dir / "silan_emoji.tsv",
    )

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
