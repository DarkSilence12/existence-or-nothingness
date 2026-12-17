# -*- coding: utf-8 -*-
"""
把 ritual_hall.nbt 画成指定 y 层的切面图，方便肉眼检查结构。

默认画 y=2（墙层：四门、四柱、黑棺都在这一层），
另外把 y=5 的四盏灵魂灯笼叠上去。
"""

import os
import sys

from PIL import Image, ImageDraw

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from nbt_dump import load  # noqa: E402  读取器只保留一份，避免两套实现各错各的

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NBT = os.path.join(ROOT, "src", "main", "resources", "data",
                   "existence_or_nothingness", "structures", "ritual_hall.nbt")
OUT = os.path.join(ROOT, "..", ".tmp_ritual_preview.png")

COLORS = {
    "minecraft:air": (248, 248, 250),
    "minecraft:polished_blackstone": (43, 43, 47),
    "minecraft:deepslate_tiles": (58, 58, 64),
    "minecraft:chiseled_deepslate": (96, 96, 104),
    "minecraft:polished_blackstone_bricks": (56, 56, 60),
    "minecraft:cracked_polished_blackstone_bricks": (44, 44, 48),
    "minecraft:blackstone": (30, 30, 32),
    "minecraft:deepslate_bricks": (70, 70, 76),
    "minecraft:soul_lantern": (90, 200, 200),
    "minecraft:soul_torch": (79, 195, 195),
    "smfs:ghost_coffin": (140, 70, 180),
    "minecraft:soul_soil": (90, 70, 50),
}


def main():
    layer = int(sys.argv[1]) if len(sys.argv) > 1 else 2
    root, _ = load(NBT)
    size = root["size"]
    names = [item["Name"] for item in root["palette"]]

    cells = {}
    lamps = {}
    for block in root["blocks"]:
        name = names[block["state"]]
        x, y, z = block["pos"]
        if y == layer:
            cells[(x, z)] = name
        if name == "minecraft:soul_lantern":
            lamps[(x, z)] = name

    cell = 32
    image = Image.new("RGB", (size[0] * cell, size[2] * cell), (248, 248, 250))
    draw = ImageDraw.Draw(image)
    for x in range(size[0]):
        for z in range(size[2]):
            name = cells.get((x, z), "minecraft:air")
            color = COLORS.get(name, (255, 0, 255))
            left, upper = x * cell, z * cell
            draw.rectangle([left, upper, left + cell - 1, upper + cell - 1], fill=color)
    for (x, z), name in lamps.items():
        left, upper = x * cell, z * cell
        draw.rectangle([left + 2, upper + 2, left + cell - 3, upper + cell - 3],
                       fill=COLORS[name])
        draw.rectangle([left + 6, upper + 6, left + cell - 7, upper + cell - 7],
                       outline=(255, 255, 255))

    image.save(OUT)
    print("写出", OUT, "y=%d" % layer, image.size)


if __name__ == "__main__":
    sys.exit(main())
