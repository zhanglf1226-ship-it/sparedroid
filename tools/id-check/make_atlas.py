"""Build grayscale templates from a public font on stdin. No device access."""

import io
import struct
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

KEYS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-"


def render(font):
    data = bytearray()
    for key in KEYS:
        image = Image.new("L", (80, 80), 0)
        ImageDraw.Draw(image).text((8, 0), key, font=font, fill=255)
        data.extend(image.tobytes())
    return bytes(data)


if __name__ == "__main__":
    source = io.BytesIO(sys.stdin.buffer.read())
    Path("atlas.bin").write_bytes(render(ImageFont.truetype(source, 48)))

    source.seek(0)
    font = ImageFont.truetype(source, 48)
    with Path("metrics.bin").open("wb") as out:
        for a in KEYS:
            for b in KEYS:
                out.write(struct.pack(">f", font.getlength(a+b) - font.getlength(b)))
