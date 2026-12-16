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

verify_sha256() {
  python3 - "$1" "$2" <<'PY'
import hashlib, pathlib, sys
p, expected = pathlib.Path(sys.argv[1]), sys.argv[2].lower()
if not p.is_file():
    sys.exit(1)
h = hashlib.sha256()
with p.open("rb") as f:
    for chunk in iter(lambda: f.read(1024 * 1024), b""):
        h.update(chunk)
actual = h.hexdigest().lower()
if actual != expected:
    print(f"SHA-256 mismatch for {p.name}: expected={expected} actual={actual}", file=sys.stderr)
    sys.exit(1)
PY
}

# Upstream lexicon & emoji sources cached under third_party/lexicon-src (reused across runs).
WANXIANG_REV=f9aca0d3e2c578fc1d471454d6ff06832f124e55 # amzxyz/rime-wanxiang-data (CC-BY-4.0, dicts/ data only)
THUOCL_REV=a30ce79d895d01ab5132a5c74c29703ff7efb4cc   # thunlp/THUOCL (MIT)
AOSP_LATINIME_REV=127336e9f29d69607eab55982324b210279ae8c5 # AOSP LatinIME en_US_wordlist (Apache-2.0)
EMOJI_VERSION=16.0                                         # Unicode Emoji 16.0 emoji-test.txt (Unicode License v3)
EMOJI_TEST_URL="https://www.unicode.org/Public/emoji/${EMOJI_VERSION}/emoji-test.txt"
EMOJI_TEST_SHA256="24f0c534e86cf142e2496953e8f0e46a3e702392911eddcd29c6cced85139697"

WANXIANG_FILES=(zi.dict.yaml jichu.dict.yaml duoyin.dict.yaml cuoyin.dict.yaml diming.dict.yaml mingren.dict.yaml yiren.dict.yaml)
THUOCL_FILES=(THUOCL_IT.txt THUOCL_chengyu.txt THUOCL_caijing.txt THUOCL_law.txt THUOCL_medical.txt THUOCL_food.txt)

LEX_SRC="$ROOT/third_party/lexicon-src"
LEX_REV="wanxiang=$WANXIANG_REV thuocl=$THUOCL_REV aosp=$AOSP_LATINIME_REV emoji=$EMOJI_VERSION:$EMOJI_TEST_SHA256"
if [[ "$(cat "$LEX_SRC/.rev" 2>/dev/null)" != "$LEX_REV" ]]; then
  rm -rf "$LEX_SRC"
  mkdir -p "$LEX_SRC/wanxiang" "$LEX_SRC/thuocl" "$LEX_SRC/aosp" "$LEX_SRC/unicode"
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
  curl -fsSL --retry 5 "$EMOJI_TEST_URL" -o "$LEX_SRC/unicode/emoji-test.txt"
  verify_sha256 "$LEX_SRC/unicode/emoji-test.txt" "$EMOJI_TEST_SHA256"
  echo "$LEX_REV" > "$LEX_SRC/.rev"
fi

# Generated Silan dictionaries + self-maintained Rime configs/scripts (zero LGPL assets).
D="$ROOT/app/src/main/assets/rime"
mkdir -p "$D"

SCRIPT_HASH=$(python3 -c "import hashlib,pathlib; print(hashlib.sha256(pathlib.Path('$ROOT/scripts/build-lexicon.py').read_bytes()).hexdigest())")
ASSET_REV="lex=$LEX_REV | build-lexicon=$SCRIPT_HASH"

# Rebuild generated dictionaries only when pinned revisions or converter change.
if [[ "$(cat "$D/.rev" 2>/dev/null)" != "$ASSET_REV" ]]; then
  # Clean inside $D without deleting $D itself (may be a cache symlink on Colab).
  find "$D/" -mindepth 1 -maxdepth 1 -delete
  python3 "$ROOT/scripts/build-lexicon.py" --src "$LEX_SRC" --out "$D"
  echo "$ASSET_REV" > "$D/.rev"
fi

cp "$ROOT/app/src/main/rime/"*.yaml "$D/"
shopt -s nullglob
lua_files=("$ROOT/app/src/main/rime/"*.lua)
if (( ${#lua_files[@]} > 0 )); then
  cp "${lua_files[@]}" "$D/"
fi

# Official prebuilt sherpa-onnx static-link-onnxruntime AAR (Apache-2.0 / MIT, 16 KB ELF aligned).
SHERPA_ONNX_VERSION=2.0.4
SHERPA_ONNX_AAR="sherpa-onnx-static-link-onnxruntime-${SHERPA_ONNX_VERSION}.aar"
SHERPA_ONNX_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_ONNX_VERSION}/${SHERPA_ONNX_AAR}"
SHERPA_ONNX_SHA256="0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"

SHERPA_DIR="$ROOT/third_party/sherpa-onnx"
SHERPA_PATH="$SHERPA_DIR/$SHERPA_ONNX_AAR"
mkdir -p "$SHERPA_DIR"

if ! verify_sha256 "$SHERPA_PATH" "$SHERPA_ONNX_SHA256" 2>/dev/null; then
  rm -f "$SHERPA_PATH.tmp"
  curl -fsSL --retry 5 "$SHERPA_ONNX_URL" -o "$SHERPA_PATH.tmp"
  verify_sha256 "$SHERPA_PATH.tmp" "$SHERPA_ONNX_SHA256"
  mv -f "$SHERPA_PATH.tmp" "$SHERPA_PATH"
fi

echo "deps ready"
