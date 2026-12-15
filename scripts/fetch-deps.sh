#!/usr/bin/env bash
# Fetches the prebuilt librime static libraries and builds the Rime data the app ships.
# Every upstream revision is pinned; bump revisions below on purpose.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)

PREBUILT_REV=3f987c60ae1485a7b2a2cf7db301726af4700f29 # fcitx5-android/prebuilt, NDK 28.0.13004108
ABIS=(arm64-v8a x86_64)
LIBS=(librime glog leveldb lua marisa opencc yaml-cpp boost)

P="$ROOT/third_party/prebuilt"
if [[ "$(cat "$P/.rev" 2>/dev/null)" != "$PREBUILT_REV" || ! -f "$P/librime/${ABIS[0]}/lib/librime.a" ]]; then
  rm -rf "$P"
  git init -q "$P"
  git -C "$P" remote add origin https://github.com/fcitx5-android/prebuilt.git
  patterns=()
  # No leading slash: Git Bash would rewrite "/x/" into a Windows path.
  for l in "${LIBS[@]}"; do for a in "${ABIS[@]}"; do patterns+=("$l/$a/"); done; done
  git -C "$P" sparse-checkout set --no-cone "${patterns[@]}"
  git -C "$P" fetch -q --depth 1 --filter=blob:none origin "$PREBUILT_REV"
  git -C "$P" checkout -q FETCH_HEAD
  [[ -f "$P/librime/${ABIS[0]}/lib/librime.a" ]] || { echo "prebuilt checkout is empty" >&2; exit 1; }
  echo "$PREBUILT_REV" > "$P/.rev"
fi

# Upstream lexicon sources cached under third_party/lexicon-src (reused across runs).
WANXIANG_REV=f9aca0d3e2c578fc1d471454d6ff06832f124e55 # amzxyz/rime-wanxiang-data (CC-BY-4.0, dicts/ data only)
THUOCL_REV=a30ce79d895d01ab5132a5c74c29703ff7efb4cc   # thunlp/THUOCL (MIT)
AOSP_LATINIME_REV=127336e9f29d69607eab55982324b210279ae8c5 # AOSP LatinIME en_US_wordlist (Apache-2.0)

WANXIANG_FILES=(zi.dict.yaml jichu.dict.yaml duoyin.dict.yaml cuoyin.dict.yaml diming.dict.yaml mingren.dict.yaml yiren.dict.yaml)
THUOCL_FILES=(THUOCL_IT.txt THUOCL_chengyu.txt THUOCL_caijing.txt THUOCL_law.txt THUOCL_medical.txt THUOCL_food.txt)

LEX_SRC="$ROOT/third_party/lexicon-src"
LEX_REV="wanxiang=$WANXIANG_REV thuocl=$THUOCL_REV aosp=$AOSP_LATINIME_REV"
if [[ "$(cat "$LEX_SRC/.rev" 2>/dev/null)" != "$LEX_REV" ]]; then
  rm -rf "$LEX_SRC"
  mkdir -p "$LEX_SRC/wanxiang" "$LEX_SRC/thuocl" "$LEX_SRC/aosp"
  for f in "${WANXIANG_FILES[@]}"; do
    curl -fsSL --retry 5 "https://raw.githubusercontent.com/amzxyz/rime-wanxiang-data/$WANXIANG_REV/dicts/$f" -o "$LEX_SRC/wanxiang/$f"
  done
  for f in "${THUOCL_FILES[@]}"; do
    curl -fsSL --retry 5 "https://raw.githubusercontent.com/thunlp/THUOCL/$THUOCL_REV/data/$f" -o "$LEX_SRC/thuocl/$f"
  done
  # android.googlesource.com serves raw blobs base64-encoded with ?format=TEXT.
  curl -fsSL --retry 5 \
    "https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/$AOSP_LATINIME_REV/dictionaries/en_US_wordlist.combined.gz?format=TEXT" \
    | base64 -d > "$LEX_SRC/aosp/en_US_wordlist.combined.gz"
  echo "$LEX_REV" > "$LEX_SRC/.rev"
fi

# Rime base data (LGPL-3.0, replaceable asset files) + generated Silan dictionaries.
D="$ROOT/app/src/main/assets/rime"
mkdir -p "$D"
DATA=(
  "rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b default.yaml"
  "rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b key_bindings.yaml"
  "rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b punctuation.yaml"
  "rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b symbols.yaml"
  "rime-essay aacf6d4b09294574231b56630584b62707c5aa27 essay.txt"
)

SCRIPT_HASH=$(python3 -c "import hashlib,pathlib; print(hashlib.sha256(pathlib.Path('$ROOT/scripts/build-lexicon.py').read_bytes()).hexdigest())")
ASSET_REV="${DATA[*]} | $LEX_REV | build-lexicon=$SCRIPT_HASH"

# Re-download / rebuild generated assets only when pinned revisions or converter change.
if [[ "$(cat "$D/.rev" 2>/dev/null)" != "$ASSET_REV" ]]; then
  # Clean inside $D without deleting $D itself (may be a cache symlink on Colab).
  find "$D/" -mindepth 1 -maxdepth 1 -delete
  for entry in "${DATA[@]}"; do
    read -r repo rev file <<<"$entry"
    curl -fsSL --retry 5 "https://raw.githubusercontent.com/rime/$repo/$rev/$file" -o "$D/$file"
  done
  python3 "$ROOT/scripts/build-lexicon.py" --src "$LEX_SRC" --out "$D"
  echo "$ASSET_REV" > "$D/.rev"
fi

cp "$ROOT/app/src/main/rime/"*.yaml "$D/"
echo "deps ready"
