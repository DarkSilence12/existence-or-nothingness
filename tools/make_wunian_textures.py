# -*- coding: utf-8 -*-
"""生成无念鬼的物品图标与实体贴图（一次性素材脚本，不参与构建）。

【已弃用 · 1.20.63】无念鬼实体贴图已改为独立模型原模贴图（Wunian-Eclipse.bbmodel 内嵌 1024×1024 PNG，
逐字节解出，见 tools/wunian_bbmodel_to_geo.py → textures/entity/wunian_ghost.png）。
本脚本的实体贴图分支不再使用（再跑会覆盖掉新贴图），仅保留作历史记录；物品图标部分仍旧。
"""
import os
from PIL import Image, ImageEnhance

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..'))
ASSETS = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'existence_or_nothingness')
SMFS_GHOST = os.path.join(ROOT, '..', '.tmp_smfs', 'jarx2', 'assets', 'smfs', 'textures', 'entity', 'ghost.png')


def item_icon():
    src = os.path.join(ASSETS, 'textures', 'item', 'wuwen_ghost.png')
    im = Image.open(src).convert('RGBA')
    px = im.load()
    # 旧调色板 -> 无念鬼的灰紫白骨调色板
    mapping = {
        (198, 212, 234, 255): (228, 226, 236, 255),   # 高光：骨白
        (108, 124, 150, 255): (146, 140, 158, 255),   # 主色：灰紫
        (76, 88, 110, 255): (100, 94, 116, 255),      # 暗部
        (26, 30, 42, 255): (34, 26, 42, 255),         # 深紫黑
        (8, 10, 16, 255): (12, 8, 16, 255),           # 描边
    }
    for y in range(im.height):
        for x in range(im.width):
            px[x, y] = mapping.get(px[x, y], px[x, y])
    # 一道斜着划开脸的黑痕：断念
    slash = [(3, 12), (4, 11), (5, 10), (6, 9), (7, 8), (8, 7), (9, 6), (10, 5), (11, 4)]
    for x, y in slash:
        px[x, y] = (12, 8, 16, 255)
    for x, y in [(4, 12), (5, 11), (6, 10), (7, 9), (8, 8), (9, 7), (10, 6)]:
        if px[x, y][3] != 0:
            px[x, y] = (52, 40, 62, 255)
    out = os.path.join(ASSETS, 'textures', 'item', 'wunian_ghost.png')
    im.save(out)
    print('item ->', out, im.size)


def entity_texture():
    if not os.path.exists(SMFS_GHOST):
        print('skip entity texture: base ghost.png not found:', SMFS_GHOST)
        return
    im = Image.open(SMFS_GHOST).convert('RGBA')
    r, g, b, a = im.split()
    # 去色后压向冷灰紫，保留结构细节
    gray = Image.merge('RGB', (r, g, b)).convert('L').convert('RGB')
    tint = Image.new('RGB', im.size, (208, 202, 226))
    tinted = Image.blend(gray, tint, 0.55)
    tinted = ImageEnhance.Brightness(tinted).enhance(0.88)
    out_im = tinted.convert('RGBA')
    out_im.putalpha(a)
    dst_dir = os.path.join(ASSETS, 'textures', 'entity')
    os.makedirs(dst_dir, exist_ok=True)
    out = os.path.join(dst_dir, 'wunian_ghost.png')
    out_im.save(out)
    print('entity ->', out, im.size)


if __name__ == '__main__':
    item_icon()
    entity_texture()
