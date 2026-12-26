# -*- coding: utf-8 -*-
"""无我鬼 WuWo Ghost：Blockbench .bbmodel -> GeckoLib 4.2.4 geo / animation / texture + 离线预览 + ASCII 校验。

1.20.59「无我鬼导入新模型」专用转换器。与同目录 wuwen_bbmodel_to_geo.py（无闻鬼线）、
bbmodel_to_geo.py（无视鬼线）并存，**不修改**那两个脚本；本脚本参数化 CLI，不硬编码工程绝对路径。

----------------------------------------------------------------------------
朝向判定（先核对，不盲抄 wuwen 的 Ry180 假设）
----------------------------------------------------------------------------
源 WuWoGui_refined_animated.bbmodel 是 Blockbench modded_entity 工程，**本身就是
「实体正面朝 -Z、角色右在 +X」的规范朝向**（与 GeckoLib 烘焙空间一致），证据：
  * 脸/眼睛在最前：eyes 组 origin z=-6.145、void_inside z=-4.66、hood z=-1.6；
    后脑缝 back_seam origin z=+5.08（正 Z 一侧）；
  * 角色左侧组（left_lapel/left_wing/left_front...）在 +X 一侧，右侧组在 -X（面向 -Z 时
    实体右手边 = +X）；
  * 作者预览脚本 render_bbmodel_textured.py 的「正面」镜头 fwd=(0,-0.015,1.0)，即相机
    放在 -Z 往 +Z 看，看到的是兜帽开口里的青色眼睛。
因此**不做** Ry180 归一化，直接走标准 Blockbench→GeckoLib 烘焙（与 bbmodel_to_geo.py 完全一致，
和 wuwen 脚本里「撤销 Ry180 之后再烘焙」得到的最终公式同款）：
    geo cube.origin  = (-(fx + sx), fy, fz)         （X 轴镜像；GeckoLib BakedModelFactory 再取反回来）
    geo cube.size    = (sx, sy, sz)
    geo cube.pivot   = (-px, py, pz) / rotation = (-rx, -ry, rz)
    geo bone.pivot   = (-px, py, pz) / rotation = (-rx, -ry, rz)
    geo 每面 uv = {uv:[u1,v1], uv_size:[w,h]}，up/down 额外做 180° 翻转（u1,v1 <- u1+w,v1+h；w,h <- -w,-h）
    anim rotation    = (-rx, -ry, rz)              （度；GeckoLib 解析时再取 -(x),-(y),+z）
    anim position    = (-x, y, z)                  （像素；GeckoLib RenderUtils 应用时取 -x,y,z）
    anim scale       = (x, y, z)                   （原样）
—— geo 与动画用同一套地理空间符号（X/Y 取反、Z 保持），即 GeckoLib 4.2.4 源码
（BakedModelFactory.java L143/L168-169、BakedAnimationsAdapter.java L161-163、RenderUtils.java L44）
验证过的映射。若以后拿到的是正面朝 +Z 的 bbmodel，可传 --source-front pos-z，脚本会先按
wuwen 的做法做 Ry180 归一化（点/枢轴/位置 (-x,y,-z)，旋转 (-rx,ry,-rz)，面键 north<->south、
east<->west，up/down UV 四角反转）再走同一烘焙。

贴图：bbmodel 内嵌 wuwogui.png 实际是 512×512 PNG（textures[0].width=512 / uv_width=256，
即 UV 坐标空间 256、像素密度 2×），默认**原样解出（512×512，逐字节保留原始像素，不压缩不改色）**；
geo description.texture_width/height 取 uv 宽高（256/256，= UV 空间），GeckoLib 用
u/texture_width 归一化后采样整张 512 贴图（与无视鬼 256 geo + 1024 png 的先例一致）。
如需 256×256 像素文件可加 --texture-res 256 下采样（默认 0 = 保留原始像素）。

动画：源 6 段（idle 4s loop / move 1.6s loop / attack 1.2s once / cast 2s once /
hurt 0.55s once / death 1.9s once）。smfs GhostEntity 的控制器固定播 idle / walk / attack，
所以输出 7 键（同一份关键帧写多个键，做法同 wuwen）：
    idle   <- idle   (loop)
    walk   <- move   (loop)
    attack <- attack (once)
    move   <- move   (loop，别名)
    cast   <- cast   (once)
    hurt   <- hurt   (once)
    death  <- death  (once)

用法：
  python wuwo_bbmodel_to_geo.py --input WuWoGui_refined_animated.bbmodel \
      --geo  src/main/resources/assets/existence_or_nothingness/geo/wuwo_ghost.geo.json \
      --texture src/main/resources/assets/existence_or_nothingness/textures/entity/wuwo_ghost.png \
      --anim src/main/resources/assets/existence_or_nothingness/animations/wuwo_ghost.animation.json \
      [--identifier geometry.wuwo_ghost] [--source-front neg-z|pos-z] [--texture-res 0|256] \
      [--preview-dir out/previews] [--ascii out/ascii.txt] [--selfcheck out/selfcheck.json] [--no-preview]
"""

import argparse
import base64
import copy
import io
import json
import math
import os
import sys

from PIL import Image

FACES = ["north", "east", "south", "west", "up", "down"]

# 源动画名 -> (输出动画名, 是否循环)。idle/walk/attack 为 smfs 控制器必需三键，其余为原名别名。
ANIM_MAP = [
    ("idle", "idle", True),
    ("move", "walk", True),
    ("attack", "attack", False),
    ("move", "move", True),
    ("cast", "cast", False),
    ("hurt", "hurt", False),
    ("death", "death", False),
]

# 预览镜头：d 为相机视线方向（相机位于 -d）。烘焙空间正面朝 -Z，故 front 的 d=+Z（相机在 -Z）。
VIEW_PRESETS = [
    ("front", (0.0, 0.02, 1.0)),
    ("back", (0.0, 0.02, -1.0)),
    ("left", (1.0, 0.05, 0.0)),
    ("right", (-1.0, 0.05, 0.0)),
    ("three_quarter", (0.62, 0.22, 0.75)),
]


# ============================================================ 基础工具
def vec(v):
    if isinstance(v, str):
        return [float(x) for x in v.replace(",", " ").split()]
    return [float(x) for x in v]


def r5(x):
    v = round(float(x), 5)
    return 0.0 if v == -0.0 else v


def r6(x):
    v = round(float(x), 6)
    return 0.0 if v == -0.0 else v


def mat_identity():
    return [[1.0, 0.0, 0.0, 0.0],
            [0.0, 1.0, 0.0, 0.0],
            [0.0, 0.0, 1.0, 0.0],
            [0.0, 0.0, 0.0, 1.0]]


def mat_mul(a, b):
    out = [[0.0] * 4 for _ in range(4)]
    for i in range(4):
        for j in range(4):
            out[i][j] = sum(a[i][k] * b[k][j] for k in range(4))
    return out


def mat_translate(x, y, z):
    m = mat_identity()
    m[0][3], m[1][3], m[2][3] = x, y, z
    return m


def mat_rot_x(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[1, 0, 0, 0], [0, c, -s, 0], [0, s, c, 0], [0, 0, 0, 1]]


def mat_rot_y(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[c, 0, s, 0], [0, 1, 0, 0], [-s, 0, c, 0], [0, 0, 0, 1]]


def mat_rot_z(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[c, -s, 0, 0], [s, c, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


def transform(m, p):
    x, y, z = p
    return [
        m[0][0] * x + m[0][1] * y + m[0][2] * z + m[0][3],
        m[1][0] * x + m[1][1] * y + m[1][2] * z + m[1][3],
        m[2][0] * x + m[2][1] * y + m[2][2] * z + m[2][3],
    ]


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def norm(a):
    l = math.sqrt(dot(a, a)) or 1.0
    return (a[0] / l, a[1] / l, a[2] / l)


# ============================================================ 1) 朝向归一化（仅 --source-front pos-z 时启用）
def norm_point(p):
    """Ry180 点变换（平移不影响方向，这里只取线性部分）。"""
    return [-float(p[0]), float(p[1]), -float(p[2])]


def norm_rot(r):
    """Ry180 对 Euler(XYZ, Rz·Ry·Rx) 的共轭：(-rx, ry, -rz)。"""
    return [-float(r[0]), float(r[1]), -float(r[2])]


def reverse_uv(uv):
    """up/down 面 UV 四角反转 180°：[u1,v1,u2,v2] -> [u2,v2,u1,v1]。"""
    u1, v1, u2, v2 = uv
    return [u2, v2, u1, v1]


def normalize_bbmodel_posz(data):
    """深拷贝并把「正面朝 +Z」的源模归一化回 canonical（正面 -Z）。outliner 里的 group 一起转。"""
    d = copy.deepcopy(data)

    def fix_group(n):
        if not isinstance(n, dict):
            return
        if "origin" in n:
            n["origin"] = norm_point(n["origin"])
        if n.get("rotation"):
            n["rotation"] = norm_rot(n["rotation"])
        for c in n.get("children", []):
            fix_group(c)

    for g in d.get("outliner", []):
        fix_group(g)

    for el in d.get("elements", []):
        frm, to = vec(el["from"]), vec(el["to"])
        c1, c2 = norm_point(frm), norm_point(to)
        el["from"] = [min(c1[i], c2[i]) for i in range(3)]
        el["to"] = [max(c1[i], c2[i]) for i in range(3)]
        if "origin" in el:
            el["origin"] = norm_point(el["origin"])
        if el.get("rotation"):
            el["rotation"] = norm_rot(el["rotation"])
        old_faces = el.get("faces", {})
        new_faces = {}
        key_swap = {"north": "south", "south": "north", "east": "west", "west": "east"}
        for new_face, old_face in key_swap.items():
            if old_face in old_faces:
                f = copy.deepcopy(old_faces[old_face])
                f["uv"] = list(f["uv"])
                new_faces[new_face] = f
        for face in ("up", "down"):
            if face in old_faces:
                f = copy.deepcopy(old_faces[face])
                f["uv"] = reverse_uv(f["uv"])
                new_faces[face] = f
        el["faces"] = new_faces

    for anim in d.get("animations", []):
        for _uid, av in anim.get("animators", {}).items():
            for kf in av.get("keyframes", []):
                ch = kf.get("channel")
                for dp in kf.get("data_points", []):
                    if ch == "rotation":
                        dp["x"], dp["y"], dp["z"] = norm_rot([dp["x"], dp["y"], dp["z"]])
                    elif ch == "position":
                        dp["x"], dp["y"], dp["z"] = norm_point([dp["x"], dp["y"], dp["z"]])
    return d


# ============================================================ 2) outliner 树 -> 骨骼层级
def build_hierarchy(data):
    """返回 (groups_by_uuid, parent_of, child_groups, elements_of, order, orphan_elements)。

    本文件没有顶层 groups 数组，骨数据就是 outliner 里的 dict 节点：
    {name, origin, rotation, uuid, children:[dict|element-uuid-str]}。
    """
    groups = {}
    parent_of = {}
    child_groups = {}
    elements_of = {}
    order = []
    orphan = []

    def walk(node, parent_uid):
        if isinstance(node, str):
            if parent_uid is not None:
                elements_of.setdefault(parent_uid, []).append(node)
            else:
                orphan.append(node)
            return
        uid = node["uuid"]
        groups[uid] = node
        parent_of[uid] = parent_uid
        if parent_uid is not None:
            child_groups.setdefault(parent_uid, []).append(uid)
        order.append(uid)
        for ch in node.get("children", []):
            walk(ch, uid)

    for root in data.get("outliner", []):
        walk(root, None)
    return groups, parent_of, child_groups, elements_of, order, orphan


# ============================================================ 3) 标准 geo 转换（同 bbmodel_to_geo.py 的 X 轴烘焙）
def cube_from_element(el):
    frm, to = vec(el["from"]), vec(el["to"])
    fx, fy, fz = [min(frm[i], to[i]) for i in range(3)]
    size = [abs(to[i] - frm[i]) for i in range(3)]
    origin = [-(fx + size[0]), fy, fz]
    cube = {"origin": [r5(v) for v in origin], "size": [r5(v) for v in size]}
    inflate = float(el.get("inflate") or 0.0)
    if inflate:
        cube["inflate"] = r5(inflate)
    rot = vec(el.get("rotation", [0, 0, 0]))
    if any(abs(v) > 1e-6 for v in rot):
        px, py, pz = vec(el.get("origin", [0, 0, 0]))
        cube["pivot"] = [r5(-px), r5(py), r5(pz)]
        cube["rotation"] = [r5(-rot[0]), r5(-rot[1]), r5(rot[2])]
    uv = {}
    for face in FACES:
        f = el.get("faces", {}).get(face)
        if not f:
            continue
        u1, v1, u2, v2 = f["uv"]
        w, h = u2 - u1, v2 - v1
        if face in ("up", "down"):
            # Blockbench 对 top/bottom 面做了 180° UV 翻转（与旧脚本一致）
            u1, v1 = u1 + w, v1 + h
            w, h = -w, -h
        uv[face] = {"uv": [r5(u1), r5(v1)], "uv_size": [r5(w), r5(h)]}
    cube["uv"] = uv
    return cube


def uv_space(data):
    """geo.description 的 texture_width/height = UV 坐标空间大小（= Blockbench 的 uv_width/uv_height）。"""
    tex = (data.get("textures") or [{}])[0]
    res = data.get("resolution") or {}
    tw = tex.get("uv_width") or res.get("width") or 16
    th = tex.get("uv_height") or res.get("height") or 16
    return int(tw), int(th)


def build_geo(data, identifier):
    groups, parent_of, child_groups, elements_of, order, orphan = build_hierarchy(data)
    elements = {e["uuid"]: e for e in data.get("elements", [])}

    bones = []
    name_by_uuid = {u: g["name"] for u, g in groups.items()}
    emitted = set()

    def emit(uid):
        if uid in emitted:
            return
        emitted.add(uid)
        g = groups[uid]
        bone = {"name": g["name"]}
        pu = parent_of.get(uid)
        if pu:
            bone["parent"] = name_by_uuid[pu]
        pivot = vec(g.get("origin", [0, 0, 0]))
        bone["pivot"] = [r5(-pivot[0]), r5(pivot[1]), r5(pivot[2])]
        rot = vec(g.get("rotation", [0, 0, 0]))
        if any(abs(v) > 1e-6 for v in rot):
            bone["rotation"] = [r5(-rot[0]), r5(-rot[1]), r5(rot[2])]
        cubes = []
        for eu in elements_of.get(uid, []):
            if eu in elements:
                cubes.append(cube_from_element(elements[eu]))
        if cubes:
            bone["cubes"] = cubes
        bones.append(bone)
        for cu in child_groups.get(uid, []):
            emit(cu)

    roots = [u for u in order if parent_of.get(u) is None]
    for r in roots:
        emit(r)
    for uid in order:
        if uid not in emitted:
            emit(uid)

    # visible_bounds（仅裁剪提示，不影响渲染）
    xs, ys, zs = [], [], []
    for e in data.get("elements", []):
        frm, to = vec(e["from"]), vec(e["to"])
        xs += [frm[0], to[0]]
        ys += [frm[1], to[1]]
        zs += [frm[2], to[2]]
    minx, maxx, miny, maxy, minz, maxz = min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)
    span_x, span_z = maxx - minx, maxz - minz
    tw, th = uv_space(data)

    geo = {
        "format_version": "1.12.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": identifier,
                "texture_width": tw,
                "texture_height": th,
                "visible_bounds_width": r5(max(span_x, span_z) / 16.0 + 1.0),
                "visible_bounds_height": r5((maxy - miny) / 16.0 + 0.5),
                "visible_bounds_offset": [0.0, r5((maxy - miny) / 32.0 + miny / 16.0), 0.0],
            },
            "bones": bones,
        }],
    }
    hier = {
        "groups": groups, "parent_of": parent_of, "child_groups": child_groups,
        "elements_of": elements_of, "order": order, "name_by_uuid": name_by_uuid,
        "orphan_elements": orphan,
        "bounds": (minx, maxx, miny, maxy, minz, maxz),
    }
    return geo, hier


# ============================================================ 4) 贴图导出
def extract_texture(data, out_path, target_res=0):
    """解出内嵌贴图原样写出；target_res>0 时下采样到 target_res（不需要就别开）。"""
    textures = data.get("textures") or []
    if not textures:
        raise RuntimeError("bbmodel 内无 textures")
    src = textures[0]["source"]
    raw = base64.b64decode(src.split(",", 1)[1])
    img = Image.open(io.BytesIO(raw))
    img.load()
    raw_size = list(img.size)
    if target_res and img.size[0] != target_res:
        img_out = img.convert("RGBA").resize((target_res, target_res), Image.Resampling.LANCZOS)
        buf = io.BytesIO()
        img_out.save(buf, format="PNG")
        raw = buf.getvalue()
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as fh:
        fh.write(raw)
    out = Image.open(out_path)
    out.load()
    return out, raw_size


# ============================================================ 5) 动画转换
def convert_animations(data, name_by_uuid, geo_bone_names):
    """返回 (anim_json, stats)。"""
    src_by_name = {a["name"]: a for a in data.get("animations", [])}
    out_anims = {}
    stats = {"per_anim": {}, "missing_bones": [], "keyframes": 0, "channels": {},
             "multi_dp": [], "loop_mismatch": []}

    for src_name, out_name, loop in ANIM_MAP:
        src = src_by_name.get(src_name)
        if src is None:
            stats["missing_bones"].append(f"缺源动画 {src_name}")
            continue
        if (src.get("loop") == "loop") != bool(loop):
            stats["loop_mismatch"].append(f"{src_name}->{out_name}: src.loop={src.get('loop')} out.loop={loop}")
        bones_out = {}
        n_kf = 0
        hit_bones = set()
        for auid, av in src.get("animators", {}).items():
            bone_name = av.get("name") or name_by_uuid.get(auid)
            if bone_name not in geo_bone_names:
                stats["missing_bones"].append(f"{src_name}: animator {auid}->{bone_name} 不在 geo")
                continue
            channels = {}
            for kf in av.get("keyframes", []):
                ch = kf.get("channel")
                if ch not in ("rotation", "position", "scale"):
                    continue
                dps = kf.get("data_points") or []
                if not dps:
                    continue
                if len(dps) > 1:
                    stats["multi_dp"].append(f"{src_name}/{bone_name}/{ch}@{kf.get('time')}")
                dp = dps[0]
                vals = [float(dp["x"]), float(dp["y"]), float(dp["z"])]
                # 标准 X 烘焙（geo 空间）：rotation (-x,-y,z)；position (-x,y,z)；scale 不变
                if ch == "rotation":
                    vals = [-vals[0], -vals[1], vals[2]]
                elif ch == "position":
                    vals = [-vals[0], vals[1], vals[2]]
                t = r6(kf.get("time", 0.0))
                channels.setdefault(ch, {})[t] = [r5(v) for v in vals]
                n_kf += 1
                stats["channels"][ch] = stats["channels"].get(ch, 0) + 1
                hit_bones.add(bone_name)
            if channels:
                bones_out[bone_name] = {ch: {str(t): arr for t, arr in sorted(m.items())}
                                        for ch, m in channels.items()}
        length = r6(src.get("length", 0.0))
        out_anims[out_name] = {
            "loop": bool(loop),
            "animation_length": length,
            "bones": bones_out,
        }
        stats["per_anim"][out_name] = {
            "source": src_name, "loop": loop, "length": length,
            "animators": len(src.get("animators", {})),
            "bones": len(bones_out), "hit_rate": f"{len(bones_out)}/{len(src.get('animators', {}))}",
            "keyframes": n_kf,
        }
        stats["keyframes"] += n_kf

    anim_json = {"format_version": "1.8.0", "animations": out_anims}
    return anim_json, stats


# ============================================================ 6) 离线预览（严格复刻 GeckoLib 烘焙，无 flip）
# GeckoLib VertexSet 8 角点顺序（BakedModelFactory$Builtin$VertexSet）
QUAD_IDX = {
    "west":  [3, 2, 0, 1],
    "east":  [4, 5, 7, 6],
    "north": [2, 4, 6, 0],
    "south": [5, 3, 1, 7],
    "up":    [3, 5, 4, 2],
    "down":  [0, 6, 7, 1],
}


def _bone_world_matrices(geo, anims, anim_name, t):
    bones = geo["minecraft:geometry"][0]["bones"]
    by_name = {b["name"]: b for b in bones}
    if isinstance(anims, dict) and "animations" in anims and anim_name not in anims:
        anims = anims["animations"]
    anim = (anims or {}).get(anim_name)
    mats = {}

    def sample(bone_name, channel):
        if not anim:
            return None
        ch = anim.get("bones", {}).get(bone_name, {}).get(channel)
        if not ch:
            return None
        return sample_channel(ch, t, anim.get("loop", False), anim.get("animation_length", 0.0),
                              channel)

    def get(name):
        if name in mats:
            return mats[name]
        b = by_name[name]
        parent = b.get("parent")
        pm = get(parent) if parent and parent in by_name else mat_identity()

        px, py, pz = b.get("pivot", [0, 0, 0])
        P = (-px / 16.0, py / 16.0, pz / 16.0)
        r = b.get("rotation", [0, 0, 0])
        ar = sample(name, "rotation") or [0, 0, 0]
        ap = sample(name, "position") or [0, 0, 0]
        as_ = sample(name, "scale")
        # 烘焙 K 空间 Euler：rest (-rx,-ry,rz) + 动画 delta (-ax,-ay,az)
        rx = math.radians(-r[0] - ar[0])
        ry = math.radians(-r[1] - ar[1])
        rz = math.radians(r[2] + ar[2])
        A = (-ap[0] / 16.0, ap[1] / 16.0, ap[2] / 16.0)

        m = mat_mul(pm, mat_translate(*A))
        m = mat_mul(m, mat_translate(*P))
        m = mat_mul(m, mat_rot_z(math.degrees(rz)))
        m = mat_mul(m, mat_rot_y(math.degrees(ry)))
        m = mat_mul(m, mat_rot_x(math.degrees(rx)))
        if as_ is not None:
            sx, sy, sz = as_
            sm = mat_identity()
            sm[0][0], sm[1][1], sm[2][2] = sx, sy, sz
            m = mat_mul(m, sm)
        m = mat_mul(m, mat_translate(-P[0], -P[1], -P[2]))
        mats[name] = m
        return m

    for b in bones:
        get(b["name"])
    return mats


def sample_channel(keys, t, loop, length, channel="rotation"):
    items = sorted((float(k), v) for k, v in keys.items())
    if not items:
        return None if channel == "scale" else [0.0, 0.0, 0.0]
    times = [x[0] for x in items]
    vals = [x[1] for x in items]
    if loop and length and length > 0:
        t = t % length
    if t <= times[0]:
        return list(vals[0])
    if t >= times[-1]:
        return list(vals[-1])
    for i in range(len(times) - 1):
        t0, t1 = times[i], times[i + 1]
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            return [vals[i][k] + (vals[i + 1][k] - vals[i][k]) * f for k in range(len(vals[i]))]
    return list(vals[-1])


def _cube_world_corners(cube, bone_mat):
    ox, oy, oz = cube["origin"]
    sx, sy, sz = cube["size"]
    # BakedModelFactory.constructCube: K 空间 origin = (-(ox+sx), oy, oz)/16
    OX = -(ox + sx) / 16.0
    OY = oy / 16.0
    OZ = oz / 16.0
    infl = float(cube.get("inflate") or 0.0) / 16.0
    SX, SY, SZ = sx / 16.0, sy / 16.0, sz / 16.0
    corners = [
        (OX, OY, OZ), (OX, OY, OZ + SZ), (OX, OY + SY, OZ), (OX, OY + SY, OZ + SZ),
        (OX + SX, OY + SY, OZ), (OX + SX, OY + SY, OZ + SZ),
        (OX + SX, OY, OZ), (OX + SX, OY, OZ + SZ),
    ]
    if infl:
        cx, cy, cz = OX + SX / 2.0, OY + SY / 2.0, OZ + SZ / 2.0
        corners = [(cx + (p[0] - cx) * 1.0 + (0 if p[0] > cx else -infl) + (0 if p[0] < cx else infl),
                   cy + (p[1] - cy) * 1.0 + (0 if p[1] > cy else -infl) + (0 if p[1] < cy else infl),
                   cz + (p[2] - cz) * 1.0 + (0 if p[2] > cz else -infl) + (0 if p[2] < cz else infl))
                   for p in corners]
    cp = cube.get("pivot")
    cr = cube.get("rotation")
    mc = mat_identity()
    if cp and cr and any(abs(v) > 1e-6 for v in cr):
        cpx, cpy, cpz = cp
        CP = (-cpx / 16.0, cpy / 16.0, cpz / 16.0)
        rx = math.radians(-cr[0]); ry = math.radians(-cr[1]); rz = math.radians(cr[2])
        mc = mat_mul(mc, mat_translate(*CP))
        mc = mat_mul(mc, mat_rot_z(math.degrees(rz)))
        mc = mat_mul(mc, mat_rot_y(math.degrees(ry)))
        mc = mat_mul(mc, mat_rot_x(math.degrees(rx)))
        mc = mat_mul(mc, mat_translate(-CP[0], -CP[1], -CP[2]))
    return [transform(bone_mat, transform(mc, c)) for c in corners]


def _affine_coeffs(src, dst):
    (x0, y0), (x1, y1), (x2, y2) = dst
    (u0, v0), (u1, v1), (u2, v2) = src
    det = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(det) < 1e-9:
        return None
    a = ((u1 - u0) * (y2 - y0) - (u2 - u0) * (y1 - y0)) / det
    b = ((x1 - x0) * (u2 - u0) - (x2 - x0) * (u1 - u0)) / det
    c = u0 - a * x0 - b * y0
    d = ((v1 - v0) * (y2 - y0) - (v2 - v0) * (y1 - y0)) / det
    e = ((x1 - x0) * (v2 - v0) - (x2 - x0) * (v1 - v0)) / det
    f = v0 - d * x0 - e * y0
    return (a, b, c, d, e, f)


def render_view(geo, tex, anims, anim_name, t, view_dir, size=(620, 820), margin=28):
    from PIL import ImageDraw, ImageChops
    d = norm(view_dir)
    up = (0.0, 1.0, 0.0)
    right = norm(cross(d, up))
    up2 = cross(right, d)

    mats = _bone_world_matrices(geo, anims, anim_name, t)
    bones = geo["minecraft:geometry"][0]["bones"]
    desc = geo["minecraft:geometry"][0]["description"]
    tw = float(desc["texture_width"])
    th = float(desc["texture_height"])
    # UV 空间 -> 贴图像素（贴图可以是 UV 空间的 2 倍密度，如 256 UV / 512 px）
    kx = tex.size[0] / tw
    ky = tex.size[1] / th

    quads = []
    for b in bones:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            pts = _cube_world_corners(cube, bm)
            center = [sum(p[i] for p in pts) / 8.0 for i in range(3)]
            for face, idxs in QUAD_IDX.items():
                f = cube.get("uv", {}).get(face)
                if not f:
                    continue
                poly = [pts[i] for i in idxs]
                n = norm(cross(sub(poly[1], poly[0]), sub(poly[2], poly[0])))
                fc = [sum(p[k] for p in poly) / 4.0 for k in range(3)]
                outward = sub(tuple(fc), tuple(center))
                if dot(n, outward) < 0:
                    n = (-n[0], -n[1], -n[2])
                if dot(n, d) > -0.02:  # 背面剔除
                    continue
                depth = sum(dot(p, d) for p in poly) / 4.0

                u, v = f["uv"]
                w, h = f["uv_size"]
                U0, V0, U1, V1 = u * kx, v * ky, (u + w) * kx, (v + h) * ky
                # GeoQuad 顶点 UV 分配：v0(U1,V0) v1(U0,V0) v2(U0,V1) v3(U1,V1)
                tuv = [(U1, V0), (U0, V0), (U0, V1), (U1, V1)]
                quads.append((depth, poly, tuv, n))

    allp = [p for q in quads for p in q[1]]
    if not allp:
        return Image.new("RGBA", size, (24, 26, 30, 255))
    xs = [dot(p, right) for p in allp]
    ys = [dot(p, up2) for p in allp]
    minx, maxx, miny, maxy = min(xs), max(xs), min(ys), max(ys)
    W, H = size
    scale = min((W - 2 * margin) / max(maxx - minx, 1e-3),
                (H - 2 * margin) / max(maxy - miny, 1e-3))

    def project(p):
        sx = (dot(p, right) - (minx + maxx) / 2.0) * scale + W / 2.0
        sy = -(dot(p, up2) - (miny + maxy) / 2.0) * scale + H / 2.0
        return (sx, sy)

    canvas = Image.new("RGBA", size, (24, 26, 30, 255))
    light = norm((-0.35, 0.75, -0.55))
    tex_rgba = tex.convert("RGBA")

    for depth, poly, tuv, n in sorted(quads, key=lambda q: -q[0]):
        sp = [project(p) for p in poly]
        xs2 = [p[0] for p in sp]
        ys2 = [p[1] for p in sp]
        bx0, by0 = min(xs2), min(ys2)
        bx1, by1 = max(xs2), max(ys2)
        bw, bh = max(1, int(bx1 - bx0) + 1), max(1, int(by1 - by0) + 1)
        local = [(x - bx0, y - by0) for x, y in sp]

        coeff = _affine_coeffs(tuv[:3], local[:3])
        if coeff is None:
            continue
        patch = tex_rgba.transform((bw, bh), Image.Transform.AFFINE, coeff,
                                   resample=Image.Resampling.BILINEAR)
        mask = Image.new("L", (bw, bh), 0)
        ImageDraw.Draw(mask).polygon(local, fill=255)
        alpha = ImageChops.multiply(patch.getchannel("A"), mask)

        shade = 0.78 + 0.22 * max(0.0, dot(n, light))
        rgb = patch.convert("RGB")
        if shade < 0.999:
            gray = Image.new("RGB", (bw, bh), (int(255 * shade),) * 3)
            rgb = ImageChops.multiply(rgb, gray)
        canvas.paste(rgb, (int(bx0), int(by0)), alpha)

    return canvas


def render_shots(geo, tex, anims, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    shots = []

    def save(img, name):
        path = os.path.join(out_dir, name)
        img.save(path)
        shots.append(path)
        return path

    for vname, vd in VIEW_PRESETS:
        img = render_view(geo, tex, anims, "idle", 0.0, vd)
        save(img, f"idle_f000_{vname}.png")

    extras = [
        ("walk", 0.4, "walk_t040"),
        ("attack", 0.5, "attack_t050"),
        ("attack", 0.7, "attack_t070"),
        ("cast", 0.9, "cast_t090"),
        ("hurt", 0.2, "hurt_t020"),
        ("death", 1.5, "death_t150"),
    ]
    for anim, t, tag in extras:
        save(render_view(geo, tex, anims, anim, t, (0.0, 0.02, 1.0)), f"{tag}_front.png")
        save(render_view(geo, tex, anims, anim, t, (0.62, 0.22, 0.75)), f"{tag}_34.png")

    idle_imgs = [Image.open(os.path.join(out_dir, f"idle_f000_{v}.png")) for v, _ in VIEW_PRESETS]
    h = max(i.height for i in idle_imgs)
    sheet = Image.new("RGBA", (sum(i.width for i in idle_imgs), h), (20, 22, 26, 255))
    x = 0
    for im in idle_imgs:
        sheet.paste(im, (x, 0))
        x += im.width
    sheet.save(os.path.join(out_dir, "contact_idle_views.png"))
    shots.append(os.path.join(out_dir, "contact_idle_views.png"))

    # 动画帧汇总 sheet（每段一张：front | 34）
    rows = []
    for anim, t, tag in extras:
        a = Image.open(os.path.join(out_dir, f"{tag}_front.png"))
        b = Image.open(os.path.join(out_dir, f"{tag}_34.png"))
        rows.append((a, b))
    w = max(a.width + b.width for a, b in rows)
    hh = sum(max(a.height, b.height) for a, b in rows)
    anim_sheet = Image.new("RGBA", (w, hh), (20, 22, 26, 255))
    y = 0
    for a, b in rows:
        anim_sheet.paste(a, (0, y))
        anim_sheet.paste(b, (a.width, y))
        y += max(a.height, b.height)
    anim_sheet.save(os.path.join(out_dir, "contact_animations.png"))
    shots.append(os.path.join(out_dir, "contact_animations.png"))
    return shots


# ============================================================ 7) ASCII 轮廓校验
def ascii_view(geo, anims, anim_name, t, axis, cols=72, rows=44):
    """把几何体投影成 ASCII 占用图。axis='front'：相机在 -Z 看 +Z（列=K 空间 -x..+x 的屏幕投影），
    axis='side'：相机在 -X 看 +X（列=K 空间 z）。返回 (text, bbox)。"""
    mats = _bone_world_matrices(geo, anims, anim_name, t)
    bones = geo["minecraft:geometry"][0]["bones"]
    allp = []
    for b in bones:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            allp.extend(_cube_world_corners(cube, bm))
    if axis == "front":
        # 相机在 -Z：屏幕右 = -X，屏幕上是 +Y
        xs = [-p[0] for p in allp]
        ys = [p[1] for p in allp]
    else:
        # 相机在 -X：屏幕右 = +Z（看向 +X 时），屏幕上是 +Y
        xs = [p[2] for p in allp]
        ys = [p[1] for p in allp]
    minx, maxx, miny, maxy = min(xs), max(xs), min(ys), max(ys)
    grid = [[" "] * cols for _ in range(rows)]

    def cell(x, y):
        cx = int((x - minx) / max(maxx - minx, 1e-6) * (cols - 1))
        cy = int((maxy - y) / max(maxy - miny, 1e-6) * (rows - 1))
        return max(0, min(cols - 1, cx)), max(0, min(rows - 1, cy))

    for b in bones:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            pts = _cube_world_corners(cube, bm)
            if axis == "front":
                px = [-p[0] for p in pts]
                py = [p[1] for p in pts]
            else:
                px = [p[2] for p in pts]
                py = [p[1] for p in pts]
            x0, x1 = min(px), max(px)
            y0, y1 = min(py), max(py)
            # 该 cube 的投影矩形覆盖到的所有格子全部填满（确定性，无采样空洞）
            c0, r1 = cell(x0, y0)
            c1, r0 = cell(x1, y1)
            for r in range(min(r0, r1), max(r0, r1) + 1):
                for c in range(min(c0, c1), max(c0, c1) + 1):
                    grid[r][c] = "#"
    text = "\n".join("".join(row).rstrip() for row in grid)
    return text, (minx, maxx, miny, maxy)


# ============================================================ 8) 自检
def self_check(raw_data, data, geo, anim_json, tex_img, raw_tex_size, hier):
    rep = {}
    rep["meta_model_format"] = raw_data.get("meta", {}).get("model_format")
    rep["resolution"] = raw_data.get("resolution")
    rep["n_elements"] = len(raw_data.get("elements", []))
    rep["n_outliner_groups"] = len(hier["groups"])
    rep["n_geo_bones"] = len(geo["minecraft:geometry"][0]["bones"])
    rep["n_geo_cubes"] = sum(len(b.get("cubes", [])) for b in geo["minecraft:geometry"][0]["bones"])
    rep["orphan_elements"] = hier["orphan_elements"]

    referenced_elements = set()
    referenced_groups = set()

    def walk(nodes):
        for n in nodes:
            if isinstance(n, str):
                referenced_elements.add(n)
            elif isinstance(n, dict):
                if n.get("uuid") in hier["groups"]:
                    referenced_groups.add(n["uuid"])
                walk(n.get("children", []))
    walk(raw_data.get("outliner", []))
    all_el = {e["uuid"] for e in raw_data.get("elements", [])}
    all_grp = set(hier["groups"].keys())
    rep["elements_referenced"] = len(referenced_elements)
    rep["elements_missing_in_outliner"] = sorted(all_el - referenced_elements)
    rep["elements_extra_in_outliner"] = sorted(referenced_elements - all_el)
    rep["groups_referenced"] = len(referenced_groups)
    rep["groups_missing_in_outliner"] = sorted(all_grp - referenced_groups)

    names = [b["name"] for b in geo["minecraft:geometry"][0]["bones"]]
    rep["duplicate_bone_names"] = sorted({n for n in names if names.count(n) > 1})
    name_set = set(names)
    rep["bad_parent_refs"] = [b["name"] for b in geo["minecraft:geometry"][0]["bones"]
                              if b.get("parent") and b["parent"] not in name_set]
    rep["bones_with_rotation"] = [b["name"] for b in geo["minecraft:geometry"][0]["bones"]
                                  if b.get("rotation")]

    geo_names = set(names)
    bad = []
    for an, av in anim_json["animations"].items():
        for bn in av["bones"]:
            if bn not in geo_names:
                bad.append(f"{an}:{bn}")
    rep["anim_bones_missing_in_geo"] = bad

    # UV 界内
    desc = geo["minecraft:geometry"][0]["description"]
    tw = desc["texture_width"]
    th = desc["texture_height"]
    oob = []
    for b in geo["minecraft:geometry"][0]["bones"]:
        for c in b.get("cubes", []):
            for face, f in c.get("uv", {}).items():
                u, v = f["uv"]
                w, h = f["uv_size"]
                us = (u, u + w)
                vs = (v, v + h)
                if min(us) < -0.01 or max(us) > tw + 0.01 or min(vs) < -0.01 or max(vs) > th + 0.01:
                    oob.append((b["name"], face, f))
    rep["uv_oob_count"] = len(oob)
    rep["uv_out_of_bounds_head"] = oob[:8]

    # 贴图
    if tex_img is not None:
        rgba = tex_img.convert("RGBA")
        rep["texture_raw_size_from_bbmodel"] = raw_tex_size
        rep["texture_written_size"] = list(rgba.size)
        alpha = rgba.getchannel("A")
        hist = alpha.histogram()
        rep["alpha"] = {"transparent_lt16": sum(hist[:16]), "semi_16_239": sum(hist[16:240]),
                        "opaque_ge240": sum(hist[240:]), "binary": sum(hist[16:240]) == 0}

    # K 空间（实体实际渲染空间）rest 包围盒（方块单位 = 像素/16）
    mats = _bone_world_matrices(geo, anim_json, "idle", 0.0)
    lo = [1e9, 1e9, 1e9]
    hi = [-1e9, -1e9, -1e9]
    for b in geo["minecraft:geometry"][0]["bones"]:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            for p in _cube_world_corners(cube, bm):
                for k in range(3):
                    lo[k] = min(lo[k], p[k])
                    hi[k] = max(hi[k], p[k])
    rep["k_space_bbox_blocks"] = {"min": [r5(v) for v in lo], "max": [r5(v) for v in hi],
                                  "size": [r5(hi[k] - lo[k]) for k in range(3)]}
    # 面朝哪边：眼睛（eyes 组 cube 的平均 z）与背缝（back_seam）在 K 空间的位置
    by_name = {b["name"]: b for b in geo["minecraft:geometry"][0]["bones"]}

    def bone_center_k(bone_name):
        b = by_name.get(bone_name)
        if not b:
            return None
        acc = [0.0, 0.0, 0.0]
        n = 0
        for cube in b.get("cubes", []):
            for p in _cube_world_corners(cube, mats[bone_name]):
                for k in range(3):
                    acc[k] += p[k]
                n += 1
        return [round(acc[k] / max(n, 1), 4) for k in range(3)]
    rep["k_center_eyes"] = bone_center_k("eyes")
    rep["k_center_back_seam"] = bone_center_k("back_seam")
    rep["front_faces_minus_z"] = (rep["k_center_eyes"] is not None and rep["k_center_back_seam"] is not None
                                  and rep["k_center_eyes"][2] < rep["k_center_back_seam"][2])

    rep["animations"] = {k: {"loop": v["loop"], "length": v["animation_length"],
                             "bones": len(v["bones"])} for k, v in anim_json["animations"].items()}
    return rep


# ============================================================ main
def main():
    ap = argparse.ArgumentParser(description="Wuwo bbmodel -> GeckoLib geo/anim/texture + preview + ascii")
    ap.add_argument("--input", required=True, help="WuWoGui_*.bbmodel 路径")
    ap.add_argument("--geo", required=True, help="输出 geo json 路径")
    ap.add_argument("--texture", required=True, help="输出贴图 png 路径")
    ap.add_argument("--anim", required=True, help="输出动画 json 路径")
    ap.add_argument("--identifier", default="geometry.wuwo_ghost")
    ap.add_argument("--source-front", choices=["neg-z", "pos-z"], default="neg-z",
                    help="源 bbmodel 正面朝向（默认 neg-z：本模的眼睛/兜帽都在 -Z 一侧）")
    ap.add_argument("--texture-res", type=int, default=0,
                    help="0=原样保留内嵌贴图像素（本模 512×512）；256=下采样到 256×256")
    ap.add_argument("--preview-dir", default=None)
    ap.add_argument("--ascii", default=None, help="ASCII 轮廓校验输出 txt 路径")
    ap.add_argument("--selfcheck", default=None)
    ap.add_argument("--no-preview", action="store_true")
    args = ap.parse_args()

    with open(args.input, "r", encoding="utf-8") as fh:
        raw = json.load(fh)

    data = raw if args.source_front == "neg-z" else normalize_bbmodel_posz(raw)
    geo, hier = build_geo(data, args.identifier)
    tex_img, raw_tex_size = extract_texture(data, args.texture, args.texture_res)
    geo_bone_names = {b["name"] for b in geo["minecraft:geometry"][0]["bones"]}
    anim_json, anim_stats = convert_animations(data, hier["name_by_uuid"], geo_bone_names)

    os.makedirs(os.path.dirname(os.path.abspath(args.geo)), exist_ok=True)
    with open(args.geo, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(geo, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")

    os.makedirs(os.path.dirname(os.path.abspath(args.anim)), exist_ok=True)
    with open(args.anim, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(anim_json, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")

    rep = self_check(raw, data, geo, anim_json, tex_img, raw_tex_size, hier)
    rep["anim_stats"] = anim_stats

    # ASCII 轮廓：rest（idle t=0）正面 + 侧面，attack t=0.5 正面
    front_txt, fr = ascii_view(geo, anim_json, "idle", 0.0, "front")
    side_txt, sr = ascii_view(geo, anim_json, "idle", 0.0, "side")
    atk_txt, _ = ascii_view(geo, anim_json, "attack", 0.5, "front")
    ascii_doc = (
        "=== WuWoGhost geo ASCII silhouette (front: camera at -Z looking +Z; screen-right = -X) idle t=0 ===\n"
        + front_txt + "\n\n"
        "=== side (camera at -X looking +X; screen-right = +Z) idle t=0 ===\n" + side_txt + "\n\n"
        "=== front, attack t=0.5s ===\n" + atk_txt + "\n"
    )
    print(ascii_doc)
    if args.ascii:
        os.makedirs(os.path.dirname(os.path.abspath(args.ascii)), exist_ok=True)
        with open(args.ascii, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(ascii_doc)

    print("=== self-check ===")
    print(json.dumps(rep, ensure_ascii=False, indent=2))

    if args.selfcheck:
        os.makedirs(os.path.dirname(os.path.abspath(args.selfcheck)), exist_ok=True)
        with open(args.selfcheck, "w", encoding="utf-8", newline="\n") as fh:
            json.dump(rep, fh, ensure_ascii=False, indent=2)

    if not args.no_preview and args.preview_dir:
        shots = render_shots(geo, tex_img, anim_json, args.preview_dir)
        print("=== previews ===")
        for s in shots:
            print(s)

    print("=== done ===")
    print("geo:", args.geo)
    print("tex:", args.texture)
    print("anim:", args.anim)


if __name__ == "__main__":
    main()