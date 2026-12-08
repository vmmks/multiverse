#!/usr/bin/env python3
"""Writes a 192x192 solid PNG (test icon for CI): make-icon.py out.png"""
import struct, sys, zlib
w = h = 192
raw = b"".join(b"\x00" + bytes([0x1D, 0x9E, 0x75, 0xFF]) * w for _ in range(h))
def chunk(t, d):
    return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
open(sys.argv[1], "wb").write(png)
