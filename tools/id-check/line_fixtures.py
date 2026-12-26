"""Generate synthetic grayscale rows using the supplied public Roboto font."""
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

for index, (text, size) in enumerate([
    ("Test1234", 48), ("Test1234", 52), ("test1234", 48), ("Test1234z", 48),
    ("TestI234", 48), ("Test1234        X", 48), ("Test1234", 43), ("Test1234", 56),
]):
    image = Image.new("L", (1200, 100), 0)
    font = ImageFont.truetype(sys.argv[1], size)
    ImageDraw.Draw(image).text((210, 0), text, font=font, fill=255)
    Path(f"row{index}").write_bytes(image.tobytes())
