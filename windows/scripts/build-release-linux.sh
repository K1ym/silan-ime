#!/usr/bin/env bash
# Cross-compile and package Silan IME Windows x64 (MSVC static CRT) release on Linux.
# Uses official Microsoft MSVC CRT + Windows SDK libs via xwin + rustup's bundled lld-link,
# official rime/librime v1.19.0 Windows x64 rime.dll, and Silan zero-LGPL dictionaries.
set -euo pipefail

VERSION="${1:-0.1.0}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CACHE="${SILAN_WIN_CACHE:-$HOME/.cache/silan-win-build}"
XWIN_SDK="$CACHE/xwin-sdk"
LLD_LINK="$(rustc --print sysroot)/lib/rustlib/$(rustc -vV | awk '/host:/ {print $2}')/bin/rust-lld"

if [[ ! -x "$LLD_LINK" ]]; then
  echo "ERROR: bundled lld-link not found at $LLD_LINK" >&2
  exit 1
fi
if [[ ! -d "$XWIN_SDK/crt/lib/x86_64" || ! -d "$XWIN_SDK/sdk/lib/um/x86_64" ]]; then
  echo "ERROR: xwin SDK not found at $XWIN_SDK" >&2
  exit 1
fi
if [[ ! -f "$CACHE/librime-extract/dist/lib/rime.dll" ]]; then
  echo "ERROR: rime.dll not found at $CACHE/librime-extract/dist/lib/rime.dll" >&2
  exit 1
fi

echo "[1/6] Generating Win32 icon + PerMonitorV2 manifest .res..."
RES_FILE="$CACHE/silan_ime_server.res"
python3 "$ROOT/windows/scripts/build-win-res.py" "$ROOT/windows/assets/silan.ico" "$RES_FILE"

echo "[2/6] Building x86_64-pc-windows-msvc release binaries (static CRT)..."
export CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER="$LLD_LINK"
export SILAN_WIN_RES_FILE="$RES_FILE"
export RUSTFLAGS="-C target-feature=+crt-static -L native=$XWIN_SDK/crt/lib/x86_64 -L native=$XWIN_SDK/sdk/lib/um/x86_64 -L native=$XWIN_SDK/sdk/lib/ucrt/x86_64"

(cd "$ROOT/windows" && cargo build --release --workspace --target x86_64-pc-windows-msvc)

TSF_DLL="$ROOT/windows/target/x86_64-pc-windows-msvc/release/silan_tsf.dll"
SERVER_EXE="$ROOT/windows/target/x86_64-pc-windows-msvc/release/silan_ime_server.exe"

echo "[3/6] Verifying PE32+ x64 TSF COM exports..."
python3 "$ROOT/windows/scripts/verify-tsf-exports.py" "$TSF_DLL"

echo "[4/6] Ensuring Silan Rime dictionaries..."
if [[ ! -f "$ROOT/windows/dist/rime_data/silan_pinyin.base.dict.yaml" ]]; then
  python3 "$ROOT/windows/scripts/build-windows-rime-data.py" \
    --repo-root "$ROOT" \
    --lex-src "$CACHE/lexicon-src" \
    --out "$ROOT/windows/dist/rime_data"
fi

echo "[5/6] Staging release directory..."
STAGE="$ROOT/windows/dist/stage"
REL="$ROOT/windows/dist/release"
rm -rf "$STAGE" "$REL"
mkdir -p "$STAGE" "$REL"

cp "$TSF_DLL" "$STAGE/silan_tsf.dll"
cp "$SERVER_EXE" "$STAGE/silan_ime_server.exe"
cp "$CACHE/librime-extract/dist/lib/rime.dll" "$STAGE/rime.dll"
cp "$ROOT/windows/assets/silan.ico" "$STAGE/silan.ico"
cp "$ROOT/windows/README.md" "$STAGE/README.md"
cp "$ROOT/windows/installer/register-tip-user.ps1" "$STAGE/register-tip-user.ps1"
cp "$ROOT/windows/installer/install.bat" "$STAGE/install.bat"
cp "$ROOT/windows/installer/uninstall.bat" "$STAGE/uninstall.bat"
cp "$ROOT/windows/installer/install-portable.bat" "$STAGE/install-portable.bat"
cp "$ROOT/windows/installer/uninstall-portable.bat" "$STAGE/uninstall-portable.bat"
cp -r "$ROOT/windows/dist/rime_data" "$STAGE/rime_data"

echo "[6/6] Packaging SilanIME-v${VERSION}-win64.zip & SHA256SUMS.txt..."
ZIP_PATH="$REL/SilanIME-v${VERSION}-win64.zip"
python3 - "$STAGE" "$ZIP_PATH" <<'PY'
import pathlib, sys, zipfile
stage = pathlib.Path(sys.argv[1])
out = pathlib.Path(sys.argv[2])
with zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
    for p in sorted(stage.rglob("*")):
        if p.is_file():
            zf.write(p, p.relative_to(stage))
print(f"[zip] wrote {out} ({out.stat().st_size:,} bytes)")
PY

(cd "$REL" && sha256sum "SilanIME-v${VERSION}-win64.zip" > SHA256SUMS.txt && cat SHA256SUMS.txt)
echo "DONE: $REL"
