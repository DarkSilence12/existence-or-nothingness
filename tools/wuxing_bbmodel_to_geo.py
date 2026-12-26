# -*- coding: utf-8 -*-
"""无形鬼 · 墨影 V3（WuXingGui Ink V3）：Blockbench .bbmodel -> GeckoLib 4.2.4 geo / animation / texture
+ 离线带贴图渲染预览 + ASCII 轮廓校验 + selfcheck。

1.20.60「无形鬼导入新模型」专用转换器。与同目录 wuwo_bbmodel_to_geo.py（无我鬼线 1.20.59）、
wuwen_bbmodel_to_geo.py（无闻鬼线）、bbmodel_to_geo.py（无视鬼线）并存，**不修改**那三个脚本；
本脚本参数化 CLI，不硬编码工程绝对路径。

----------------------------------------------------------------------------
朝向判定（先实测核对，不照抄作者 README 的 Java 口径）
----------------------------------------------------------------------------
源 WuxingGui-Ink-V3.bbmodel 是 Blockbench free（meta.model_format="free"，format_version 4.10）
工程，坐标系实测：
  * +Y 朝上：脚底最低元素 y=1.4281 px、头顶最高 y=47.6554 px（1 px = 1/16 格）；
    作者 README 的「向下 +Y、地面 y=1.5」是其 **Java 版生物模型局部坐标**（Y 向下），
    与 bbmodel 的 +Y 向上恰好互为 X 轴 180° 翻转下的同一模型；
  * 正面 = +Z：眼睛/泪痕/面部元素全在 +Z 最外层（gaze 组 origin z=+6.11，
    cold_eye/glare/eye_core/wet_light z≈6.1~6.4），背后拖着的一整片墨丝/墨絮
    （wisp_00..23 / drift_28..42）全在 -Z（z 最远到 -13.3）；角色自己的右手
    R_arm/R_hand 在 -X（面朝 +Z、Y 向上时右手 = -X，与「L_arm 在 +X」一致）。
  * 结论：bake 前必须做 Ry180 归一化（与 wuwen 脚本「撤销 Ry180 回 canonical」同一套公式，
    与 wuwo 的 --source-front pos-z 分支同款）。本脚本默认 --source-front pos-z。

两步变换（与 wuwo 的 pos-z 分支、wuwen 原脚本完全一致）：
  1) 归一化（Ry180，正面改回 -Z）：
       点/枢轴/位置 : (x, y, z) -> (-x, y, -z)
       Euler 旋转   : (rx, ry, rz) -> (-rx, ry, -rz)
       面 UV 键     : north<->south、east<->west 互换；up/down 键不变但 UV 四角反转
                      [u1,v1,u2,v2] -> [u2,v2,u1,v1]
  2) 标准 Blockbench->GeckoLib 烘焙（GeckoLib 4.2.4 只读 cube.uv 对象 UVFaces，每面 {uv, uv_size}）：
       geo cube.origin = (-(fx+sx), fy, fz)；cube.pivot = (-px, py, pz)；cube.rotation = (-rx, -ry, rz)
       geo bone.pivot  = (-px, py, pz)；bone.rotation = (-rx, -ry, rz)
       geo 每面 uv = {uv:[u1,v1], uv_size:[w,h]}，up/down 额外 180° 翻转（u1,v1 <- u1+w,v1+h；w,h <- -w,-h）
       anim rotation = (-rx, -ry, rz)（度）；anim position = (-x, y, z)（像素）；anim scale 原样
  两步合并后「BB 原始值 -> geo/anim JSON」净效果：
       cube/bone 位置/枢轴 (x, y, -z)；cube/bone 旋转 (rx, -ry, -rz)；
       anim position (x, y, -z)；anim rotation (rx, -ry, -rz)；scale 不变。

----------------------------------------------------------------------------
尺寸与落地（shape 归一化）
----------------------------------------------------------------------------
  * 作者原尺寸：bbmodel 高 46.23 px ≈ 2.89 格（脚底 1.43 px → 头顶 47.66 px），宽 2.36 格
    （两臂下垂 + 身后墨絮摊开：x -17.59..20.12 = 37.7 px；z -13.29..6.42 = 19.7 px）。
    既有三鬼参考：wuwo 3.03 格、wuwen/wushi 类似——2.89 格落在「2.8~3.2 格」的建议区间，
    故 --scale 默认 1.0（不缩放）。
  * 落地：作者给定的地面平面是 y=1.5 px（README「地面位于 y = 1.5」）；bbmodel 最低元素
    y=1.4281 px（比地面低 0.07 px），故默认 --ground-y 1.5：所有几何 Y 坐标整体下移 1.5 px，
    地面平面落在 K 空间 y=0（脚底最低点 y≈-0.0045 格，贴地）。骨骼 pivot / cube origin / from,to
    同一平移；动画 position 是位移增量（相对量），只做 scale，不做 ground 平移。
  * 可选 --scale S（默认 1.0）：同时缩放几何与动画 position 通道；--ground-y 0 可关闭落地平移。

----------------------------------------------------------------------------
贴图
----------------------------------------------------------------------------
内嵌 1024×1024 PNG（81,315? 见 selfcheck 实测；与 Java/wuxinggui.png 逐字节相同）默认原样解出
（--texture-res 0，不压缩不改色）。**整张贴图 alpha 全 255（无透明/无半透明像素）**，
所以 Java 侧 isTranslucent=false（cutout 即可）。geo description.texture_width/height = 1024
（= uv_width/uv_height）。

----------------------------------------------------------------------------
动画（源 5 段：idle 4s loop / glide 2s loop / slash 2s once / grasp 2s once / recoil 1s once）
----------------------------------------------------------------------------
smfs GhostEntity 控制器固定播 idle / walk / attack，输出 7 键（同一份关键帧写多个键，同 wuwo 做法）：
    idle   <- idle   (loop true,  4.0s)
    walk   <- glide  (loop true,  2.0s)
    attack <- slash  (loop false, 2.0s)   横扫作为主攻击
    glide  <- glide  (loop true,  2.0s，别名)
    slash  <- slash  (loop false, 2.0s，别名)
    grasp  <- grasp  (loop false, 2.0s，别名)
    recoil <- recoil (loop false, 1.0s，别名)
源：animations[].animators 是 {bone_uuid: {name, keyframes:[{channel,time,data_points:[{x,y,z}],interpolation}]}}，
187 骨全量、单 data_point、linear 插值、rotation_global=false、quaternion_interpolation=false。

用法：
  python wuxing_bbmodel_to_geo.py --input WuxingGui-Ink-V3.bbmodel \
      --geo  src/main/resources/assets/existence_or_nothingness/geo/wuxing_ghost.geo.json \
      --texture src/main/resources/assets/existence_or_nothingness/textures/entity/wuxing_ghost.png \
      --anim src/main/resources/assets/existence_or_nothingness/animations/wuxing_ghost.animation.json \
      [--identifier geometry.wuxing_ghost] [--source-front pos-z|neg-z] [--ground-y 1.5] [--scale 1.0] \
      [--texture-res 0] [--preview-dir out/previews] [--ascii out/ascii.txt] \
      [--selfcheck out/selfcheck.json] [--no-preview]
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
    ("glide", "walk", True),
    ("slash", "attack", False),
    ("glide", "glide", True),
    ("slash", "slash", False),
    ("grasp", "grasp", False),
    ("recoil", "recoil", False),
]

# 预览镜头：d 为相机视线方向（相机位于 -d）。烘焙空间正面朝 -Z，故 front 的 d=+Z（相机在 -Z）。
VIEW_PRESETS = [
    ("front", (0.0, 0.02, 1.0)),
    ("back", (0.0, 0.02, -1.0)),
    ("left", (1.0, 0.05, 0.0)),     # 相机在 -X 看 +X：看到实体右侧（实体右在 +X? 相机在 -X 看到的是 -X 一侧）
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


def iter_keyframes(av):
    """兼容 Blockbench 各版本的 keyframes 形态：list（4.x）或 {uuid: kf} dict（更老）。"""
    kfs = av.get("keyframes") or []
    if isinstance(kfs, dict):
        return list(kfs.values())
    return list(kfs)


# ============================================================ 1) 朝向归一化（--source-front pos-z 时启用）
def norm_point(p):
    """Ry180 点变换（平移不影响方向，这里只取线性部分）。"""
    return [-float(p[0]), float(p[1]), -float(p[2])]


def norm_rot(r):
    """Ry180 对 Euler(XYZ) 的共轭：(-rx, ry, -rz)。"""
    return [-float(r[0]), float(r[1]), -float(r[2])]


def reverse_uv(uv):
    """up/down 面 UV 四角反转 180°：[u1,v1,u2,v2] -> [u2,v2,u1,v1]。"""
    u1, v1, u2, v2 = uv
    return [u2, v2, u1, v1]


def normalize_bbmodel_posz(data):
    """深拷贝并把「正面朝 +Z」的源模归一化回 canonical（正面 -Z）。outliner 里的 group、动画一起转。"""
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
        animators = anim.get("animators", {})
        it = animators.values() if isinstance(animators, dict) else animators
        for av in it:
            for kf in iter_keyframes(av):
                ch = kf.get("channel")
                for dp in kf.get("data_points", []):
                    if ch == "rotation":
                        dp["x"], dp["y"], dp["z"] = norm_rot([dp["x"], dp["y"], dp["z"]])
                    elif ch == "position":
                        dp["x"], dp["y"], dp["z"] = norm_point([dp["x"], dp["y"], dp["z"]])
    return d


# ============================================================ 1b) 落地平移 + 统一缩放
def apply_ground_and_scale(data, ground_y, scale):
    """就地修改：几何（element from/to/origin、outliner group origin）先下移 ground_y 再乘 scale。
    动画 position（位移增量）只乘 scale；rotation / scale 通道不动。"""
    gy = float(ground_y)
    sc = float(scale)

    def adj_pt(p):
        return [float(p[0]) * sc, (float(p[1]) - gy) * sc, float(p[2]) * sc]

    def fix_group(n):
        if not isinstance(n, dict):
            return
        if "origin" in n:
            n["origin"] = adj_pt(n["origin"])
        for c in n.get("children", []):
            fix_group(c)

    for g in data.get("outliner", []):
        fix_group(g)

    for el in data.get("elements", []):
        el["from"] = adj_pt(el["from"])
        el["to"] = adj_pt(el["to"])
        if "origin" in el:
            el["origin"] = adj_pt(el["origin"])

    if abs(sc - 1.0) > 1e-12:
        for anim in data.get("animations", []):
            animators = anim.get("animators", {})
            it = animators.values() if isinstance(animators, dict) else animators
            for av in it:
                for kf in iter_keyframes(av):
                    if kf.get("channel") == "position":
                        for dp in kf.get("data_points", []):
                            dp["x"] = float(dp["x"]) * sc
                            dp["y"] = float(dp["y"]) * sc
                            dp["z"] = float(dp["z"]) * sc
    return data


# ============================================================ 2) outliner 树 -> 骨骼层级
def build_hierarchy(data):
    """返回 (groups_by_uuid, parent_of, child_groups, elements_of, order, orphan_elements)。"""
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


# ============================================================ 3) 标准 geo 转换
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
            # Blockbench 对 top/bottom 面做了 180° UV 翻转（与 wuwo / wuwen / wushi 脚本一致）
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
def convert_animations(data, name_by_uuid, geo_bone_names, scale=1.0):
    """返回 (anim_json, stats)。animators: {bone_uuid: {name, keyframes:[...]}}；keyframes 为 list。"""
    src_by_name = {a["name"]: a for a in data.get("animations", [])}
    out_anims = {}
    stats = {"per_anim": {}, "missing_bones": [], "keyframes": 0, "channels": {},
             "multi_dp": [], "loop_mismatch": [], "dup_times": []}

    sc = float(scale)

    for src_name, out_name, loop in ANIM_MAP:
        src = src_by_name.get(src_name)
        if src is None:
            stats["missing_bones"].append(f"缺源动画 {src_name}")
            continue
        if (src.get("loop") == "loop") != bool(loop):
            stats["loop_mismatch"].append(f"{src_name}->{out_name}: src.loop={src.get('loop')} out.loop={loop}")
        animators = src.get("animators", {})
        items = animators.items() if isinstance(animators, dict) else [(None, a) for a in animators]
        bones_out = {}
        n_kf = 0
        src_animators = 0
        hit_bones = set()
        for auid, av in items:
            src_animators += 1
            bone_name = av.get("name") or name_by_uuid.get(auid)
            if bone_name not in geo_bone_names:
                stats["missing_bones"].append(f"{src_name}: animator {auid}->{bone_name} 不在 geo")
                continue
            channels = {}
            for kf in iter_keyframes(av):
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
                # 归一化已在 normalize_bbmodel_posz 完成；这里做标准 X 烘焙 + 缩放
                if ch == "rotation":
                    vals = [-vals[0], -vals[1], vals[2]]
                elif ch == "position":
                    vals = [-vals[0] * sc, vals[1] * sc, vals[2] * sc]
                elif ch == "scale":
                    vals = [vals[0], vals[1], vals[2]]
                t = r6(kf.get("time", 0.0))
                m = channels.setdefault(ch, {})
                if t in m:
                    stats["dup_times"].append(f"{src_name}/{bone_name}/{ch}@{t}")
                m[t] = [r5(v) for v in vals]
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
            "animators": src_animators,
            "bones": len(bones_out), "hit_rate": f"{len(bones_out)}/{src_animators}",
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
    # 二分查找区间
    lo, hi = 0, len(times) - 1
    while hi - lo > 1:
        mid = (lo + hi) // 2
        if times[mid] <= t:
            lo = mid
        else:
            hi = mid
    t0, t1 = times[lo], times[hi]
    f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
    return [vals[lo][k] + (vals[hi][k] - vals[lo][k]) * f for k in range(len(vals[lo]))]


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


def render_view(geo, tex, anims, anim_name, t, view_dir, size=(560, 760), margin=22):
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

    # (动画, 时间秒, 标签)
    extras = [
        ("walk", 0.3, "walk_t030"),
        ("walk", 1.0, "walk_t100"),
        ("attack", 0.5, "attack_t050"),
        ("attack", 0.75, "attack_t075"),
        ("attack", 1.0, "attack_t100"),
        ("grasp", 0.5, "grasp_t050"),
        ("grasp", 0.8, "grasp_t080"),
        ("grasp", 1.1, "grasp_t110"),
        ("recoil", 0.3, "recoil_t030"),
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
    """把几何体投影成 ASCII 占用图。axis='front'：相机在 -Z 看 +Z（屏幕右 = -X），'side'：相机在 -X 看 +X。"""
    mats = _bone_world_matrices(geo, anims, anim_name, t)
    bones = geo["minecraft:geometry"][0]["bones"]
    allp = []
    for b in bones:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            allp.extend(_cube_world_corners(cube, bm))
    if axis == "front":
        xs = [-p[0] for p in allp]
        ys = [p[1] for p in allp]
    else:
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
            c0, r1 = cell(x0, y0)
            c1, r0 = cell(x1, y1)
            for r in range(min(r0, r1), max(r0, r1) + 1):
                for c in range(min(c0, c1), max(c0, c1) + 1):
                    grid[r][c] = "#"
    text = "\n".join("".join(row).rstrip() for row in grid)
    return text, (minx, maxx, miny, maxy)


# ============================================================ 8) 自检
def k_bbox(geo, anims, anim_name, t):
    mats = _bone_world_matrices(geo, anims, anim_name, t)
    lo = [1e9, 1e9, 1e9]
    hi = [-1e9, -1e9, -1e9]
    for b in geo["minecraft:geometry"][0]["bones"]:
        bm = mats[b["name"]]
        for cube in b.get("cubes", []):
            for p in _cube_world_corners(cube, bm):
                for k in range(3):
                    lo[k] = min(lo[k], p[k])
                    hi[k] = max(hi[k], p[k])
    return lo, hi


def self_check(raw_data, data, geo, anim_json, tex_img, raw_tex_size, hier, ground_y=0.0, scale=1.0):
    rep = {}
    rep["meta_model_format"] = raw_data.get("meta", {}).get("model_format")
    rep["resolution"] = raw_data.get("resolution")
    rep["n_elements"] = len(raw_data.get("elements", []))
    rep["n_outliner_groups"] = len(hier["groups"])
    rep["n_geo_bones"] = len(geo["minecraft:geometry"][0]["bones"])
    rep["n_geo_cubes"] = sum(len(b.get("cubes", [])) for b in geo["minecraft:geometry"][0]["bones"])
    rep["orphan_elements"] = hier["orphan_elements"]
    rep["ground_y_px"] = ground_y
    rep["scale"] = scale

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
    rep["n_bones_with_rotation"] = len(rep["bones_with_rotation"])
    rep["n_cubes_with_rotation"] = sum(1 for b in geo["minecraft:geometry"][0]["bones"]
                                        for c in b.get("cubes", []) if c.get("rotation"))
    # 骨层级最大深度
    by_name = {b["name"]: b for b in geo["minecraft:geometry"][0]["bones"]}

    def depth(n):
        d = 0
        b = by_name.get(n)
        while b and b.get("parent"):
            d += 1
            b = by_name.get(b["parent"])
        return d
    rep["max_bone_depth"] = max((depth(n) for n in names), default=0)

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
    rep["geo_texture_space"] = [tw, th]

    # 贴图
    if tex_img is not None:
        rgba = tex_img.convert("RGBA")
        rep["texture_raw_size_from_bbmodel"] = raw_tex_size
        rep["texture_written_size"] = list(rgba.size)
        rep["texture_mode"] = tex_img.mode
        alpha = rgba.getchannel("A")
        hist = alpha.histogram()
        rep["alpha"] = {"transparent_lt16": sum(hist[:16]), "semi_16_239": sum(hist[16:240]),
                        "opaque_ge240": sum(hist[240:]), "binary": sum(hist[16:240]) == 0,
                        "all_opaque": hist[255] == sum(hist)}

    # K 空间（实体实际渲染空间）rest 包围盒（方块单位 = 像素/16）
    lo, hi = k_bbox(geo, anim_json, "idle", 0.0)
    rep["k_space_bbox_blocks_idle_t0"] = {"min": [r5(v) for v in lo], "max": [r5(v) for v in hi],
                                          "size": [r5(hi[k] - lo[k]) for k in range(3)]}

    def bone_center_k(bone_name, mats):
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

    mats0 = _bone_world_matrices(geo, anim_json, "idle", 0.0)
    rep["k_center_gaze"] = bone_center_k("gaze", mats0)
    # 墨丝（wisp_*）总体中心：应该在背后（+Z）
    acc = [0.0, 0.0, 0.0]
    n = 0
    for b in geo["minecraft:geometry"][0]["bones"]:
        if b["name"].startswith("wisp_"):
            for cube in b.get("cubes", []):
                for p in _cube_world_corners(cube, mats0[b["name"]]):
                    for k in range(3):
                        acc[k] += p[k]
                    n += 1
    rep["k_center_wisp_trail"] = [round(acc[k] / max(n, 1), 4) for k in range(3)] if n else None
    rep["front_faces_minus_z"] = (rep["k_center_gaze"] is not None and rep["k_center_wisp_trail"] is not None
                                  and rep["k_center_gaze"][2] < 0 < rep["k_center_wisp_trail"][2])
    # 几个关键姿势的包围盒（查动作有没有散架/飞走）
    poses = {}
    for an, t in (("idle", 2.0), ("walk", 1.0), ("attack", 0.75), ("attack", 1.0), ("grasp", 0.8), ("recoil", 0.3)):
        l2, h2 = k_bbox(geo, anim_json, an, t)
        poses[f"{an}@{t}"] = {"min": [r5(v) for v in l2], "max": [r5(v) for v in h2],
                              "size": [r5(h2[k] - l2[k]) for k in range(3)]}
    rep["k_space_bbox_pose_samples"] = poses

    rep["animations"] = {k: {"loop": v["loop"], "length": v["animation_length"],
                             "bones": len(v["bones"]),
                             "keyframes": sum(len(c) for b in v["bones"].values() for c in b.values())}
                         for k, v in anim_json["animations"].items()}
    # 每动画骨骼数校验：源 animators 数量 vs geo 骨数
    rep["geo_bone_names_sample"] = names[:12]
    rep["root_bones"] = [b["name"] for b in geo["minecraft:geometry"][0]["bones"] if not b.get("parent")]
    return rep


# ============================================================ main
def main():
    ap = argparse.ArgumentParser(description="Wuxing bbmodel -> GeckoLib geo/anim/texture + preview + ascii")
    ap.add_argument("--input", required=True, help="WuxingGui-Ink-V3.bbmodel 路径")
    ap.add_argument("--geo", required=True, help="输出 geo json 路径")
    ap.add_argument("--texture", required=True, help="输出贴图 png 路径")
    ap.add_argument("--anim", required=True, help="输出动画 json 路径")
    ap.add_argument("--identifier", default="geometry.wuxing_ghost")
    ap.add_argument("--source-front", choices=["neg-z", "pos-z"], default="pos-z",
                    help="源 bbmodel 正面朝向（默认 pos-z：本模的眼睛/脸在 +Z，墨丝拖在 -Z → 需 Ry180 归一化）")
    ap.add_argument("--ground-y", type=float, default=1.5,
                    help="源 bbmodel 地面平面 Y（px）；几何整体下移该值使地面落到 y=0。0=不移动")
    ap.add_argument("--scale", type=float, default=1.0, help="统一缩放（默认 1.0：原尺寸高约 2.89 格已合适）")
    ap.add_argument("--texture-res", type=int, default=0,
                    help="0=原样保留内嵌贴图像素（本模 1024×1024）；N=下采样到 N×N")
    ap.add_argument("--preview-dir", default=None)
    ap.add_argument("--ascii", default=None, help="ASCII 轮廓校验输出 txt 路径")
    ap.add_argument("--selfcheck", default=None)
    ap.add_argument("--no-preview", action="store_true")
    args = ap.parse_args()

    with open(args.input, "r", encoding="utf-8") as fh:
        raw = json.load(fh)

    data = normalize_bbmodel_posz(raw) if args.source_front == "pos-z" else copy.deepcopy(raw)
    apply_ground_and_scale(data, args.ground_y, args.scale)
    geo, hier = build_geo(data, args.identifier)
    tex_img, raw_tex_size = extract_texture(data, args.texture, args.texture_res)
    geo_bone_names = {b["name"] for b in geo["minecraft:geometry"][0]["bones"]}
    anim_json, anim_stats = convert_animations(data, hier["name_by_uuid"], geo_bone_names, args.scale)

    os.makedirs(os.path.dirname(os.path.abspath(args.geo)), exist_ok=True)
    with open(args.geo, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(geo, fh, ensure_ascii=False, separators=(",", ":"))
        fh.write("\n")

    os.makedirs(os.path.dirname(os.path.abspath(args.anim)), exist_ok=True)
    with open(args.anim, "w", encoding="utf-8", newline="\n") as fh:
        # 关键帧很多（187 骨 × 5 段 = 2.9 万+，含别名 4 万+）：用紧凑写法控制体积
        json.dump(anim_json, fh, ensure_ascii=False, separators=(",", ":"))
        fh.write("\n")

    rep = self_check(raw, data, geo, anim_json, tex_img, raw_tex_size, hier,
                     ground_y=args.ground_y, scale=args.scale)
    rep["anim_stats"] = anim_stats

    front_txt, fr = ascii_view(geo, anim_json, "idle", 0.0, "front")
    side_txt, sr = ascii_view(geo, anim_json, "idle", 0.0, "side")
    atk_txt, _ = ascii_view(geo, anim_json, "attack", 0.75, "front")
    ascii_doc = (
        "=== WuXingGhost (Ink V3) geo ASCII silhouette (front: camera at -Z looking +Z; screen-right = -X) idle t=0 ===\n"
        + front_txt + "\n\n"
        "=== side (camera at -X looking +X; screen-right = +Z) idle t=0 ===\n" + side_txt + "\n\n"
        "=== front, attack(slash) t=0.75s ===\n" + atk_txt + "\n"
    )
    print(ascii_doc)
    if args.ascii:
        os.makedirs(os.path.dirname(os.path.abspath(args.ascii)), exist_ok=True)
        with open(args.ascii, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(ascii_doc)

    print("=== self-check ===")
    rep_short = dict(rep)
    print(json.dumps(rep_short, ensure_ascii=False, indent=2))

    if args.selfcheck:
        os.makedirs(os.path.dirname(os.path.abspath(args.selfcheck)), exist_ok=True)
        with open(args.selfcheck, "w", encoding="utf-8", newline="\n") as fh:
            json.dump(rep, fh, ensure_ascii=False, indent=2)

    if not args.no_preview and args.preview_dir:
        import time
        t0 = time.time()
        shots = render_shots(geo, tex_img, anim_json, args.preview_dir)
        print("=== previews (%d, %.1fs) ===" % (len(shots), time.time() - t0))
        for s in shots:
            print(s)

    print("=== done ===")
    print("geo:", args.geo, os.path.getsize(args.geo))
    print("tex:", args.texture, os.path.getsize(args.texture))
    print("anim:", args.anim, os.path.getsize(args.anim))


if __name__ == "__main__":
    main()