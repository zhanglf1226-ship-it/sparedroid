"""Generate only synthetic, 1200 x 2670 profile frames. No device access."""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUTPUT = Path("payload")
FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"


def render(name, account, size, colour, dark, negative=False):
    background, foreground = ("black", "white") if dark else ("white", "black")
    image = Image.new("RGB", (1200, 2670), background)
    draw = ImageDraw.Draw(image)

    def font(points):
        return ImageFont.truetype(FONT, points, index=2)

    draw.text((600, 190), "个人信息", font=font(54), anchor="mm", fill=foreground)
    labels = ["头像", "名字", "拍一拍", "昵称" if negative else "ID", "我的二维码", "更多信息"]
    for index, label in enumerate(labels):
        draw.text((60, 430 + index * 178), label, font=font(48), anchor="lm", fill=foreground)
    draw.text((1080, 964), account, font=font(size), anchor="rm", fill=colour)
    image.save(OUTPUT / f"{name}.png")


if __name__ == "__main__":
    OUTPUT.mkdir(exist_ok=True)
    for case in ("mock", "negative", "dark"):
        render(case, "sample_test123", 43, "#888888", case == "dark", case == "negative")

    first = ["mix0I1l8", "abcde_00001", "id_testAbC", "alpha12345"]
    second = ["Xyz1_808", "ocrL1I0", "case_s37", "abc000888", "hexzC2345", "id_11gnW"]
    with (OUTPUT / "synthetic.tsv").open("w", encoding="ascii") as expected:
        for index in range(24):
            for group, account, size, colour in [
                ("first", "sample_test123" if index < 12 else first[index % 4],
                 [32, 38, 44, 50][index % 4], ["#555555", "#aaaaaa", "#808080"][index // 8]),
                ("second", second[index % 6], [33, 39, 46, 48][index % 4],
                 ["#737373", "#a1a1a1", "#8a8a8a"][index // 8]),
            ]:
                name = f"{group}{index}"
                render(name, account, size, colour, bool(index % 2))
                print(name, account, sep="\t", file=expected)
