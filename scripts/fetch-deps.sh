#!/usr/bin/env bash
# Fetches the prebuilt librime static libraries and the Rime data the app ships.
# Both are pinned; bump the revisions below on purpose.
set -euo pipefail
# Git Bash on Windows would rewrite the "/lib/abi/" sparse patterns into Windows paths.
export MSYS_NO_PATHCONV=1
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
  for l in "${LIBS[@]}"; do for a in "${ABIS[@]}"; do patterns+=("/$l/$a/"); done; done
  git -C "$P" sparse-checkout set --no-cone "${patterns[@]}"
  git -C "$P" fetch -q --depth 1 --filter=blob:none origin "$PREBUILT_REV"
  git -C "$P" checkout -q FETCH_HEAD
  [[ -f "$P/librime/${ABIS[0]}/lib/librime.a" ]] || { echo "prebuilt checkout is empty" >&2; exit 1; }
  echo "$PREBUILT_REV" > "$P/.rev"
fi

# Rime data (LGPL-3.0 / Apache-2.0, see each repo), copied into the APK as assets.
D="$ROOT/app/src/main/assets/rime"
mkdir -p "$D"
fetch() { curl -fsSL --retry 3 "https://raw.githubusercontent.com/rime/$1/$2/$3" -o "$D/$3"; }
fetch rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b default.yaml
fetch rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b key_bindings.yaml
fetch rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b punctuation.yaml
fetch rime-prelude cdda3e9a58eb8e980004c69daecd7692df48c02b symbols.yaml
fetch rime-essay aacf6d4b09294574231b56630584b62707c5aa27 essay.txt
fetch rime-pinyin-simp 0c6861ef7420ee780270ca6d993d18d4101049d0 pinyin_simp.schema.yaml
fetch rime-pinyin-simp 0c6861ef7420ee780270ca6d993d18d4101049d0 pinyin_simp.dict.yaml
fetch rime-stroke 1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48 stroke.schema.yaml
fetch rime-stroke 1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48 stroke.dict.yaml
cp "$ROOT/app/src/main/rime/"*.yaml "$D/"
echo "deps ready"
