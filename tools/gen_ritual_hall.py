# -*- coding: utf-8 -*-
"""
生成「四相堂」结构模板 NBT。

19 x 7 x 19：四面各开一门，中央黑棺，四根石柱顶各一盏灵魂灯笼。
y=0 地板，y=1..5 墙，y=6 天花板（中央 5x5 透光）。

注意：1.20.1 的结构模板目录是 `structures`（复数），写成 `structure` 会导致
模板永远加载不到，jigsaw 放置时卡死区块生成。

用法：python tools/gen_ritual_hall.py
"""

import gzip
import os
import struct
import sys

SIZE_X, SIZE_Y, SIZE_Z = 19, 7, 19
DATA_VERSION = 3465  # 1.20.1

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "src", "main", "resources", "data",
                   "existence_or_nothingness", "structures", "ritual_hall.nbt")


# ----------------------------------------------------------------------
# 极简 NBT 写入
# ----------------------------------------------------------------------

TAG_END, TAG_BYTE, TAG_SHORT, TAG_INT, TAG_LONG = 0, 1, 2, 3, 4
TAG_FLOAT, TAG_DOUBLE, TAG_BYTE_ARRAY, TAG_STRING = 5, 6, 7, 8
TAG_LIST, TAG_COMPOUND, TAG_INT_ARRAY, TAG_LONG_ARRAY = 9, 10, 11, 12


def _name(name):
    raw = name.encode("utf-8")
    return struct.pack(">H", len(raw)) + raw


def write_payload(out, tag_id, value):
    if tag_id == TAG_BYTE:
        out.extend(struct.pack(">b", value))
    elif tag_id == TAG_SHORT:
        out.extend(struct.pack(">h", value))
    elif tag_id == TAG_INT:
        out.extend(struct.pack(">i", value))
    elif tag_id == TAG_LONG:
        out.extend(struct.pack(">q", value))
    elif tag_id == TAG_FLOAT:
        out.extend(struct.pack(">f", value))
    elif tag_id == TAG_DOUBLE:
        out.extend(struct.pack(">d", value))
    elif tag_id == TAG_STRING:
        raw = value.encode("utf-8")
        out.extend(struct.pack(">H", len(raw)))
        out.extend(raw)
    elif tag_id == TAG_LIST:
        item_type, items = value
        out.extend(struct.pack(">b", item_type))
        out.extend(struct.pack(">i", len(items)))
        for item in items:
            write_payload(out, item_type, item)
    elif tag_id == TAG_COMPOUND:
        for key, (sub_id, sub_value) in value.items():
            write_tag(out, sub_id, key, sub_value)
        # TAG_End 只有 1 个字节的 00，**不能**再跟名字长度。
        # 多写两个 00 会让父 Compound 提前读到 TAG_End 就收尾：
        # palette 只读到前几项、blocks 整段丢失，模板变成 0 方块，
        # /place 于是什么都不放（但命令照样报“已生成结构”）。
        out.extend(struct.pack(">b", TAG_END))
    elif tag_id == TAG_INT_ARRAY:
        out.extend(struct.pack(">i", len(value)))
        for item in value:
            out.extend(struct.pack(">i", item))
    else:
        raise ValueError("unsupported tag %d" % tag_id)


def write_tag(out, tag_id, name, value):
    out.extend(struct.pack(">b", tag_id))
    out.extend(_name(name))
    write_payload(out, tag_id, value)


def write_root(fields):
    out = bytearray()
    out.extend(struct.pack(">b", TAG_COMPOUND))
    out.extend(_name(""))
    write_payload(out, TAG_COMPOUND, fields)
    return bytes(out)


# ----------------------------------------------------------------------
# 方块
# ----------------------------------------------------------------------

PALETTE = [
    {"Name": "minecraft:air"},
    {"Name": "minecraft:polished_blackstone"},
    {"Name": "minecraft:deepslate_tiles"},
    {"Name": "minecraft:chiseled_deepslate"},
    {"Name": "minecraft:polished_blackstone_bricks"},
    {"Name": "minecraft:cracked_polished_blackstone_bricks"},
    {"Name": "minecraft:blackstone"},
    {"Name": "minecraft:deepslate_bricks"},
    {"Name": "minecraft:soul_lantern",
     "Properties": {"hanging": "false", "waterlogged": "false"}},
    {"Name": "minecraft:soul_torch"},
    {"Name": "smfs:ghost_coffin",
     "Properties": {"facing": "south", "open": "false", "occupied": "false"}},
    {"Name": "minecraft:soul_soil"},
]
IDX = {item["Name"]: i for i, item in enumerate(PALETTE)}

COFFIN = (9, 2, 9)
PILLARS = [(5, 5), (13, 5), (5, 13), (13, 13)]
LAMPS = [(x, 5, z) for x, z in PILLARS]


def build_blocks():
    blocks = {}

    def put(x, y, z, name):
        if 0 <= x < SIZE_X and 0 <= y < SIZE_Y and 0 <= z < SIZE_Z:
            blocks[(x, y, z)] = name

    # 地板：抛光黑石，中央 7x7 深板岩瓦
    for x in range(SIZE_X):
        for z in range(SIZE_Z):
            put(x, 0, z, "minecraft:polished_blackstone")
    for x in range(6, 13):
        for z in range(6, 13):
            put(x, 0, z, "minecraft:deepslate_tiles")
    # 十字甬道：四门直通中央
    for i in range(SIZE_X):
        put(i, 0, 9, "minecraft:chiseled_deepslate")
        put(9, 0, i, "minecraft:chiseled_deepslate")

    # 四面墙（y=1..5），四角錾制
    for y in range(1, 6):
        for x in range(SIZE_X):
            for z in range(SIZE_Z):
                edge = x in (0, SIZE_X - 1) or z in (0, SIZE_Z - 1)
                if not edge:
                    continue
                corner = x in (0, SIZE_X - 1) and z in (0, SIZE_Z - 1)
                put(x, y, z, "minecraft:chiseled_deepslate" if corner
                    else "minecraft:polished_blackstone_bricks")

    # 墙角做旧
    for x, z in [(1, 1), (17, 1), (1, 17), (17, 17), (3, 18), (18, 3),
                 (0, 14), (14, 0), (4, 0), (18, 15), (9, 18)]:
        put(x, 1, z, "minecraft:cracked_polished_blackstone_bricks")
        put(x, 2, z, "minecraft:cracked_polished_blackstone_bricks")

    # 四门：三格高 + 门框
    for (x, z) in [(9, 0), (9, 18), (0, 9), (18, 9)]:
        for y in range(1, 4):
            put(x, y, z, "minecraft:air")
    for x in (8, 10):
        for y in range(1, 4):
            put(x, y, 0, "minecraft:chiseled_deepslate")
            put(x, y, 18, "minecraft:chiseled_deepslate")
    for z in (8, 10):
        for y in range(1, 4):
            put(0, y, z, "minecraft:chiseled_deepslate")
            put(18, y, z, "minecraft:chiseled_deepslate")
    for (x, y, z) in [(9, 4, 0), (9, 4, 18), (0, 4, 9), (18, 4, 9)]:
        put(x, y, z, "minecraft:chiseled_deepslate")

    # 天花板，中央 5x5 透光
    for x in range(SIZE_X):
        for z in range(SIZE_Z):
            put(x, 6, z, "minecraft:deepslate_bricks")
    for x in range(7, 12):
        for z in range(7, 12):
            put(x, 6, z, "minecraft:air")

    # 中央地台 + 空黑棺
    for x in range(8, 11):
        for z in range(8, 11):
            put(x, 1, z, "minecraft:polished_blackstone")
    put(*COFFIN, "smfs:ghost_coffin")

    # 四根石柱，柱顶灵魂灯笼
    for cx, cz in PILLARS:
        for y in range(1, 5):
            put(cx, y, cz, "minecraft:blackstone")
        put(cx, 5, cz, "minecraft:soul_lantern")

    # 四门内侧的灵魂火把
    for (x, y, z) in [(9, 2, 1), (9, 2, 17), (1, 2, 9), (17, 2, 9)]:
        put(x, y, z, "minecraft:soul_torch")

    # 棺台四角灵魂土
    for (x, z) in [(8, 8), (10, 8), (8, 10), (10, 10)]:
        put(x, 2, z, "minecraft:soul_soil")

    return blocks


def check_lamps():
    """四个象限各一盏、水平距离 <= 8，和仪式判定保持一致。"""
    cx, cz = COFFIN[0], COFFIN[2]
    quadrants = set()
    for x, _, z in LAMPS:
        dx, dz = x - cx, z - cz
        if abs(dx) > 8 or abs(dz) > 8:
            raise SystemExit("灯笼太远：(%d,%d)" % (x, z))
        quadrants.add((dx > 0, dz > 0))
    if len(quadrants) != 4:
        raise SystemExit("四个灯笼没有覆盖四个象限")
    print("灯笼校验通过：四象限各一盏，均在内 8 格。")


def verify(path, expected_blocks):
    """写完后按 NBT 规范再读一遍。

    MC 的读取器碰到「TAG_End 后面多写了名字长度」时会提前收尾，
    模板 quietly 变成 0 方块——/place 照样报成功，但世界里什么都不出现。
    所以这里必须做一次真正的往返校验，不能只看文件写没写出来。
    """
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from nbt_dump import load

    root, _ = load(path)
    for key in ("DataVersion", "size", "palette", "blocks", "entities"):
        if key not in root:
            raise SystemExit("校验失败：缺少 %s（NBT 结构被提前截断）" % key)
    if root["size"] != [SIZE_X, SIZE_Y, SIZE_Z]:
        raise SystemExit("校验失败：size=%s" % (root["size"],))

    palette = root["palette"]
    for i, entry in enumerate(palette):
        if not entry.get("Name"):
            raise SystemExit("校验失败：palette[%d] 没有 Name：%s" % (i, entry))

    blocks = root["blocks"]
    if len(blocks) != expected_blocks:
        raise SystemExit("校验失败：blocks=%d，应为 %d" % (len(blocks), expected_blocks))
    for block in blocks:
        x, y, z = block["pos"]
        if not (0 <= x < SIZE_X and 0 <= y < SIZE_Y and 0 <= z < SIZE_Z):
            raise SystemExit("校验失败：方块越界 %s" % (block["pos"],))
        if not (0 <= block["state"] < len(palette)):
            raise SystemExit("校验失败：state 越界 %s" % (block["state"],))
    if any(entry.get("Name") == "smfs:ghost_coffin" for entry in palette) is False:
        raise SystemExit("校验失败：调色板里没有黑棺")
    print("往返校验通过：%d 方块 / %d 调色板 / size %s"
          % (len(blocks), len(palette), root["size"]))


def main():
    check_lamps()
    blocks = build_blocks()

    palette_nbt = []
    for item in PALETTE:
        fields = {}
        if "Properties" in item:
            fields["Properties"] = (TAG_COMPOUND, {
                k: (TAG_STRING, v) for k, v in item["Properties"].items()
            })
        if "nbt" in item:
            fields["nbt"] = (TAG_COMPOUND, {
                k: (TAG_STRING, v) for k, v in item["nbt"].items()
            })
        fields["Name"] = (TAG_STRING, item["Name"])
        palette_nbt.append(fields)

    block_list = []
    for (x, y, z), name in sorted(blocks.items()):
        block_list.append({
            # 1.20.1 的 pos 是 TAG_List（int 列表），不是 TAG_Int_Array；
            # 写成 IntArray 会读成空，所有方块堆到原点。
            "pos": (TAG_LIST, (TAG_INT, [x, y, z])),
            "state": (TAG_INT, IDX[name]),
        })

    root = {
        "DataVersion": (TAG_INT, DATA_VERSION),
        # 同理：size 也是 TAG_List（int 列表）。写成 IntArray 会让
        # readNbt 拿到空列表，模板尺寸变成 0x0x0。
        "size": (TAG_LIST, (TAG_INT, [SIZE_X, SIZE_Y, SIZE_Z])),
        "palette": (TAG_LIST, (TAG_COMPOUND, palette_nbt)),
        "blocks": (TAG_LIST, (TAG_COMPOUND, block_list)),
        "entities": (TAG_LIST, (TAG_END, [])),
    }

    data = write_root(root)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with gzip.GzipFile(OUT, "wb", mtime=0) as fh:
        fh.write(data)
    print("写出 %s（%d 方块，%d 调色板）" % (OUT, len(block_list), len(palette_nbt)))
    print("黑棺 %s，灯笼 %s" % (COFFIN, LAMPS))
    verify(OUT, len(block_list))


if __name__ == "__main__":
    sys.exit(main())
