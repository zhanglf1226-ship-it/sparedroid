"""Create synthetic burst inputs for Scan. No access to real contacts or screenshots."""

import hashlib
import io
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

from make_atlas import render

font = ImageFont.truetype("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc", 49, index=2)
target = "Bert2345"
salt = b"0" * 32
token = salt + hashlib.sha256(salt + target.encode()).hexdigest().encode()


def frame(*names):
    image = Image.new("RGB", (1200, 2670), "white")
    draw = ImageDraw.Draw(image)
    draw.text((500, 150), "通讯录", font=font, fill="black")
    for i, name in enumerate(names):
        draw.text((210, 580 + 160 * i), name, font=font, fill="black")
    data = io.BytesIO()
    image.save(data, "PNG")
    return data.getvalue()


def main():
    output = Path("synthetic-bursts")
    output.mkdir(exist_ok=True)
    (output / "atlas.bin").write_bytes(render(font))
    good, changed = frame(target), frame("Bert2346")
    cases = {
        "positive": good * 3,
        "duplicate": frame(target, target) * 3,
        "case": frame(target.lower()) * 3,
        "gap": frame(target + "          abc") * 3,
        "suffix": frame(target + "Z") * 3,
        "lookalike": frame("BertZ345") * 3,
        "middle": good + changed + good,
        "last": good * 2 + changed,
        "truncated": good * 2,
    }
    for name, frames in cases.items():
        (output / (name + ".bin")).write_bytes(token + frames)


if __name__ == "__main__":
    main()
