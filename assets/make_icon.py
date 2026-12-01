"""Draws the CouchPad icon (same design as the Android launcher icon) into couchpad.ico.

Pure Python, no image libraries: each size is rasterised with 4x4 supersampling,
saved as a PNG and packed into one .ico. Run:  python make_icon.py
"""
import struct
import zlib
from pathlib import Path

BLUE, WHITE, GREEN, RED = (0x2F, 0x80, 0xED), (255, 255, 255), (0x30, 0xA4, 0x6C), (0xE5, 0x48, 0x4D)


def in_rrect(x, y, x0, y0, x1, y1, r):
    if not (x0 <= x <= x1 and y0 <= y <= y1):
        return False
    cx = min(max(x, x0 + r), x1 - r)
    cy = min(max(y, y0 + r), y1 - r)
    return (x - cx) ** 2 + (y - cy) ** 2 <= r * r


def shade(x, y):
    """Colour at a point of the 108x108 design, or None for transparent."""
    if not in_rrect(x, y, 4, 4, 104, 104, 20):
        return None
    if (x - 38) ** 2 + (y - 58) ** 2 <= 81:
        return BLUE
    if (x - 72) ** 2 + (y - 64) ** 2 <= 36:
        return GREEN
    if (x - 80) ** 2 + (y - 52) ** 2 <= 25:
        return RED
    if in_rrect(x, y, 16, 36, 92, 80, 14):
        return WHITE
    return BLUE


def render(size, ss=4):
    rows = []
    k = 108 / size
    for py in range(size):
        row = bytearray([0])  # PNG filter: none
        for px in range(size):
            acc = [0, 0, 0, 0]
            for sy in range(ss):
                for sx in range(ss):
                    c = shade((px + (sx + 0.5) / ss) * k, (py + (sy + 0.5) / ss) * k)
                    if c:
                        acc[0] += c[0]; acc[1] += c[1]; acc[2] += c[2]; acc[3] += 1
            n = acc[3]
            row += bytes([acc[0] // n, acc[1] // n, acc[2] // n, 255 * n // (ss * ss)] if n else [0, 0, 0, 0])
        rows.append(bytes(row))

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(b"".join(rows), 9)) + chunk(b"IEND", b"")


def main():
    sizes = [16, 24, 32, 48, 64, 128, 256]
    pngs = [render(s) for s in sizes]
    out = bytearray(struct.pack("<HHH", 0, 1, len(sizes)))
    offset = 6 + 16 * len(sizes)
    for s, png in zip(sizes, pngs):
        out += struct.pack("<BBBBHHII", s % 256, s % 256, 0, 0, 1, 32, len(png), offset)
        offset += len(png)
    for png in pngs:
        out += png
    target = Path(__file__).with_name("couchpad.ico")
    target.write_bytes(out)
    print("wrote", target, len(out), "bytes")


if __name__ == "__main__":
    main()
