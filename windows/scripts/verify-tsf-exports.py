#!/usr/bin/env python3
"""Verify that silan_tsf.dll is a valid x64 PE32+ DLL exporting all 4 required COM entrypoints."""

from __future__ import annotations

import pathlib
import struct
import sys

REQUIRED_EXPORTS = {
    "DllGetClassObject",
    "DllCanUnloadNow",
    "DllRegisterServer",
    "DllUnregisterServer",
}


def verify_exports(dll_path: pathlib.Path) -> set[str]:
    data = dll_path.read_bytes()
    if data[:2] != b"MZ":
        raise RuntimeError(f"{dll_path} does not start with MZ header")

    pe_off = struct.unpack_from("<I", data, 0x3C)[0]
    if data[pe_off : pe_off + 4] != b"PE\0\0":
        raise RuntimeError(f"{dll_path} missing PE signature")

    num_sec = struct.unpack_from("<H", data, pe_off + 6)[0]
    opt_size = struct.unpack_from("<H", data, pe_off + 20)[0]
    opt_off = pe_off + 24
    magic = struct.unpack_from("<H", data, opt_off)[0]
    if magic != 0x20B:
        raise RuntimeError(f"Expected PE32+ (x64, 0x20b), got {hex(magic)}")

    exp_rva, _exp_size = struct.unpack_from("<II", data, opt_off + 112)
    if exp_rva == 0:
        raise RuntimeError("DLL has no export directory")

    sec_off = opt_off + opt_size
    sections: list[tuple[int, int, int]] = []
    for i in range(num_sec):
        o = sec_off + i * 40
        vsize, va, rsize, roff = struct.unpack_from("<IIII", data, o + 8)
        sections.append((va, max(vsize, rsize), roff))

    def rva_to_off(rva: int) -> int:
        for va, sz, roff in sections:
            if va <= rva < va + sz:
                return roff + (rva - va)
        raise RuntimeError(f"Unmapped RVA {hex(rva)}")

    eoff = rva_to_off(exp_rva)
    num_names = struct.unpack_from("<I", data, eoff + 24)[0]
    names_rva = struct.unpack_from("<I", data, eoff + 32)[0]
    names_off = rva_to_off(names_rva)

    exports: set[str] = set()
    for i in range(num_names):
        nrva = struct.unpack_from("<I", data, names_off + i * 4)[0]
        noff = rva_to_off(nrva)
        end = data.index(b"\0", noff)
        exports.add(data[noff:end].decode("ascii"))
    return exports


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit("Usage: verify-tsf-exports.py <path-to-silan_tsf.dll>")
    dll_path = pathlib.Path(sys.argv[1])
    exports = verify_exports(dll_path)
    print(f"[verify] {dll_path.name} exports: {sorted(exports)}")
    missing = REQUIRED_EXPORTS - exports
    if missing:
        sys.exit(f"Missing required TSF COM exports: {sorted(missing)}")
    print("[verify] all 4 TSF COM entrypoints present")


if __name__ == "__main__":
    main()
