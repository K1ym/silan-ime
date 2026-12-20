#!/usr/bin/env python3
"""Generate a standard Win32 binary .res file containing silan.ico and PerMonitorV2 manifest.

Used when cross-linking silan_ime_server.exe on Linux with lld-link (which natively accepts .res
inputs via its built-in cvtres converter).
"""

from __future__ import annotations

import pathlib
import struct
import sys

RT_ICON = 3
RT_GROUP_ICON = 14
RT_MANIFEST = 24

MANIFEST_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0" xmlns:asmv3="urn:schemas-microsoft-com:asm.v3">
  <assemblyIdentity version="0.1.0.0" processorArchitecture="amd64" name="Silan.Ime.Server" type="win32"/>
  <description>Silan Input Method Server</description>
  <dependency>
    <dependentAssembly>
      <assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.0.0" processorArchitecture="*" publicKeyToken="6595b64144ccf1df" language="*"/>
    </dependentAssembly>
  </dependency>
  <asmv3:application>
    <asmv3:windowsSettings>
      <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true/pm</dpiAware>
      <dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>
    </asmv3:windowsSettings>
  </asmv3:application>
</assembly>
""".encode("utf-8")


def pad4(buf: bytes) -> bytes:
    rem = len(buf) % 4
    return buf if rem == 0 else buf + b"\x00" * (4 - rem)


def encode_res_entry(res_type: int, res_id: int, data: bytes, lang: int = 0x0409) -> bytes:
    # Exact 32-byte Win32 RESOURCEHEADER:
    # DataSize(4), HeaderSize(4), Type(4: 0xFFFF, id), Name(4: 0xFFFF, id),
    # DataVersion(4), MemoryFlags(2), LanguageId(2), Version(4), Characteristics(4).
    header = struct.pack(
        "<IIHHHHIHHII",
        len(data),
        32,
        0xFFFF,
        res_type,
        0xFFFF,
        res_id,
        0,       # DataVersion (u32)
        0x1030,  # MemoryFlags (MOVEABLE | PURE | DISCARDABLE)
        lang,    # LanguageId (en-US)
        0,       # Version (u32)
        0,       # Characteristics (u32)
    )
    assert len(header) == 32
    return header + pad4(data)


def build_res(ico_path: pathlib.Path, out_path: pathlib.Path) -> None:
    ico = ico_path.read_bytes()
    reserved, ico_type, count = struct.unpack_from("<HHH", ico, 0)
    if reserved != 0 or ico_type != 1 or count == 0:
        raise RuntimeError(f"Invalid ICO file: {ico_path}")

    # Empty 32-byte Win32 .res file signature header.
    out = bytearray(
        struct.pack("<IIHHHH I HH II".replace(" ", ""), 0, 32, 0xFFFF, 0, 0xFFFF, 0, 0, 0, 0, 0, 0)
    )
    assert len(out) == 32

    grp = bytearray(struct.pack("<HHH", 0, 1, count))
    for idx in range(count):
        entry_off = 6 + idx * 16
        w, h, color_cnt, res, planes, bit_cnt, bytes_in_res, img_off = struct.unpack_from(
            "<BBBBHHII", ico, entry_off
        )
        icon_id = idx + 1
        img_data = ico[img_off : img_off + bytes_in_res]
        out.extend(encode_res_entry(RT_ICON, icon_id, img_data))
        grp.extend(struct.pack("<BBBBHHIH", w, h, color_cnt, res, planes, bit_cnt, bytes_in_res, icon_id))

    out.extend(encode_res_entry(RT_GROUP_ICON, 1, bytes(grp)))
    out.extend(encode_res_entry(RT_MANIFEST, 1, MANIFEST_XML))

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(bytes(out))
    print(f"[res] wrote {out_path} ({len(out)} bytes, {count} icon frames + PerMonitorV2 manifest)")


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit("Usage: build-win-res.py <silan.ico> <output.res>")
    build_res(pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]))


if __name__ == "__main__":
    main()
