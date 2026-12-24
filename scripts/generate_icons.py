#!/usr/bin/env python3
"""Generate launcher icons for the extensions.

The PNG icons are binary and cannot be pushed through the text-only
connector, so they are generated during the build. This lives in Python
because the `java` package is shadowed by the Gradle `java` extension
inside Kotlin DSL build scripts, which breaks java.awt/java.io/java.util
references there.
"""
import os
import struct
import sys
import zlib

ICONS = {
    "yurimoonsub": 0x7C3AED,
    "nijitranslations": 0xDB2777,
    "yurivan": 0x2563EB,
}
SIZE = 192


def chunk(tag, data):
    return (
        struct.pack(">I", len(data))
        + tag
        + data
        + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    )


def make_png(rgb):
    raw = bytearray()
    for y in range(SIZE):
        raw.append(0)
        for x in range(SIZE):
            px = 0xFFFFFF if 56 <= x <= 135 and 56 <= y <= 135 else rgb
            raw += bytes(((px >> 16) & 0xFF, (px >> 8) & 0xFF, px & 0xFF, 0xFF))
    ihdr = struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(bytes(raw)))
        + chunk(b"IEND", b"")
    )


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.getcwd()
    for module, rgb in ICONS.items():
        out = os.path.join(
            root, "src", "ar", module, "res", "mipmap-xxxhdpi", "ic_launcher.png"
        )
        if os.path.exists(out):
            continue
        os.makedirs(os.path.dirname(out), exist_ok=True)
        with open(out, "wb") as f:
            f.write(make_png(rgb))
        print(f"generated {out}")


if __name__ == "__main__":
    main()
