# -*- coding: utf-8 -*-
"""无闻鬼 Wuwen Ghost：Blockbench .bbmodel -> GeckoLib 4.2.4 geo / animation / texture + 离线预览。

M 线独立子任务（M2_无闻鬼）专用转换器。与同目录 bbmodel_to_geo.py（wushi 线）并存，
**不修改**该文件；本脚本参数化 CLI，不硬编码任何工程绝对路径。

----------------------------------------------------------------------------
朝向推导（详见 D:\\AI\\存在与虚无\\M2_无闻鬼\\M2_报告.md）
----------------------------------------------------------------------------
源 Wuwen_Original.bbmodel 是「canonical 原模」整体绕 Y 转 180°、并把脚下原点移到模型
下方后的动画工程，因此源模正面朝 +Z（无口面 z≈4.7、闭缝在最前）。未旋转的 Java 原版
物品模型 wuwen_gui.json（246 elements，同一张 512² 贴图）是 canonical 朝向：正面朝 -Z。
数值反推两者关系（对包围盒与具体 cube 均验证吻合）：

    x_bb = 8 - x_jv,  y_bb = y_jv + 16,  z_bb = 8 - z_jv
即 BB = T(0,16,0) · Ry(180°) · T(8,0,8)。

转换分两步，均在本脚本内完成：
  1) 归一化回 canonical 帧（撤销 Ry180，平移不影响方向）：
       点/原点/枢轴: (x,y,z) -> (-x, y, -z)
       Euler 旋转共轭 Ry180: (rx,ry,rz) -> (-rx, ry, -rz)
       面 UV 键: north<->south、east<->west 仅换键；up/down 键不变但 UV 四角反转
                [u1,v1,u2,v2] -> [u2,v2,u1,v1]（Ry180 使顶面/底面 UV 转 180°）
  2) 标准 Blockbench->GeckoLib 烘焙（与 bbmodel_to_geo.py 完全一致，GeckoLib 4.2.4
     的 Cube 解析器只读 cube.uv（对象=UVFaces，每面 {uv,uv_size}），不读标准 Bedrock
     的 cube.faces；smfs ghost.geo.json 与 wushi_ghost.geo.json 均为此格式）：
       geo origin = (-tx, fy, fz)；geo pivot = (-px, py, pz)
       geo rotation = (-rx, -ry, rz)
       每面 uv={uv:[u1,v1], uv_size:[u2-u1, v2-v1]}，up/down 额外做 180° 翻转
       （u1,v1 <- u1+w,v1+h；w,h <- -w,-h）。

两步合并后的「BB 原始值 -> 最终 geo/anim JSON」直接映射（便于核对）：
       cube/bone 位置/枢轴 : (x, y, -z)
       cube/bone 旋转(度)  : (rx, -ry, -rz)
       动画 position(像素) : (x, y, -z)
       动画 rotation(度)   : (rx, -ry, -rz)
       scale 不变（本模无 scale 通道）。

GeckoLib 实体渲染路径是 GeoEntityRenderer（extends EntityRenderer，**不是**
LivingEntityRenderer），applyRotations 只做 bodyYaw 的 Y 旋转，整条路径没有
scale(-1,-1,1)（已读 GeckoLib 4.2.4 源码 + smfs 字节码双重确认）。因此烘焙空间约定为
「模型正面朝 -Z、角色右在 +X」，预览器严格按 BakedModelFactory/RenderUtils/GeoQuad
复刻，**不做**旧预览器里的 flip。

动画：源 5 段 24fps（帧/24=秒）。输出 7 键以同时满足 smfs GhostEntity 控制器固定播放的
idle/walk/attack 与保留原名：
       idle   <- idle   (loop)
       walk   <- glide  (loop)
       attack <- sweep  (once)
       glide  <- glide  (loop，别名)
       sweep  <- sweep  (once，别名)
       hush   <- hush   (once，双手封耳)
       recoil <- recoil (once，受击)

用法：
  python wuwen_bbmodel_to_geo.py --input Wuwen_Original.bbmodel \
      --geo  out/geo/wuwen_ghost.geo.json \
      --texture out/textures/entity/wuwen_ghost.png \
      --anim out/animations/wuwen_ghost.animation.json \
      [--identifier geometry.wuwen_ghost] \
      [--preview-dir out/previews] [--selfcheck out/selfcheck.json] [--no-preview]
"""

import argparse
import base64
import copy
import json
import math
import os
import sys

from PIL import Image

FACES = ["north", "east", "south", "west", "up", "down"]

# 源动画名 -> (输出动画名, 是否循环)。idle/walk/attack 为 smfs 控制器必需三键。
ANIM_MAP = [
    ("idle", "idle", True),
    ("glide", "walk", True),
    ("sweep", "attack", False),
    ("glide", "glide", True),
    ("sweep", "sweep", False),
    ("hush", "hush", False),
    ("recoil", "recoil", False),
]

# 预览镜头：d 为相机视线方向（相机位于 -d）。烘焙空间正面朝 -Z，故 front 的 d=+Z。
VIEW_PRESETS = [
    ("front", (0.0, 0.02, 1.0)),
    ("back", (0.0, 0.02, -1.0)),
    ("left", (1.0, 0.05, 0.0)),    # 相机在 -X，看角色左侧（角色右在 +X）
    ("right", (-1.0, 0.05, 0.0)),  # 相机在 +X，看角色右侧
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


# ============================================================ 1) 朝向归一化（撤销 Ry180）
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


def normalize_bbmodel(data):
    """深拷贝并把源模从「正面 +Z」归一化回 canonical（正面 -Z）。"""
    d = copy.deepcopy(data)

    # ---- groups（骨骼）
    for g in d.get("groups", []):
        if "origin" in g:
            g["origin"] = norm_point(g["origin"])
        if g.get("rotation"):
            g["rotation"] = norm_rot(g["rotation"])

    # ---- elements（cube）
    for el in d.get("elements", []):
        frm, to = vec(el["from"]), vec(el["to"])
        c1, c2 = norm_point(frm), norm_point(to)
        # Ry180 后 min/max 重算（x/z 符号翻转）
        el["from"] = [min(c1[i], c2[i]) for i in range(3)]
        el["to"] = [max(c1[i], c2[i]) for i in range(3)]
        if "origin" in el:
            el["origin"] = norm_point(el["origin"])
        if el.get("rotation"):
            el["rotation"] = norm_rot(el["rotation"])

        # ---- 面 UV：换键 + up/down 反转
        old_faces = el.get("faces", {})
        new_faces = {}
        key_swap = {"north": "south", "south": "north",
                    "east": "west", "west": "east"}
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

    # ---- animations（关键帧通道）
    for anim in d.get("animations", []):
        for _uid, av in anim.get("animators", {}).items():
            for kf in av.get("keyframes", []):
                ch = kf.get("channel")
                for dp in kf.get("data_points", []):
                    if ch == "rotation":
                        dp["x"], dp["y"], dp["z"] = norm_rot([dp["x"], dp["y"], dp["z"]])
                    elif ch == "position":
                        dp["x"], dp["y"], dp["z"] = norm_point([dp["x"], dp["y"], dp["z"]])
                    # scale 不变
    return d


# ============================================================ 2) outliner 树 -> 骨骼层级
def build_hierarchy(data):
    """返回 (groups_by_uuid, parent_of, children_groups, elements_of_group, order)。

    本文件 outliner 是 {uuid,isOpen,children} 的纯 UUID 树（根节点 uuid=Root），
    骨数据在顶层 groups 数组；叶子字符串是 element UUID。
    """
    groups = {g["uuid"]: g for g in data.get("groups", [])}
    parent_of = {}
    child_groups = {u: [] for u in groups}
    elements_of = {u: [] for u in groups}
    order = []  # DFS 顺序（父先于子）

    def walk(node, parent_uid):
        if isinstance(node, str):
            # element 叶子，挂到当前最近的 group
            if parent_uid is not None:
                elements_of[parent_uid].append(node)
            return
        uid = node.get("uuid")
        cur = parent_uid
        if uid in groups:
            cur = uid
            parent_of[uid] = parent_uid
            if parent_uid is not None:
                child_groups[parent_uid].append(uid)
            order.append(uid)
        for ch in node.get("children", []):
            walk(ch, cur)

    for root in data.get("outliner", []):
        walk(root, None)

    # 兜底：outliner 未覆盖的 group（理论上没有）
    for uid in groups:
        if uid not in parent_of:
            parent_of[uid] = None
            order.append(uid)
    return groups, parent_of, child_groups, elements_of, order


# ============================================================ 3) 标准 geo 转换（同 bbmodel_to_geo.py）
def cube_from_element(el):
    """canonical bbmodel element -> GeckoLib cube（X 轴烘焙 + per-face uv/uv_size）。"""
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


def build_geo(norm_data, identifier):
    groups, parent_of, child_groups, elements_of, order = build_hierarchy(norm_data)
    elements = {e["uuid"]: e for e in norm_data.get("elements", [])}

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

    # 从根（parent=None）DFS，保证父先于子；兜底发射任何未从根到达的 group
    roots = [u for u in order if parent_of.get(u) is None]
    for r in roots:
        emit(r)
    for uid in order:
        if uid not in emitted:
            emit(uid)

    # visible_bounds（仅裁剪提示，不影响渲染）
    xs, ys, zs = [], [], []
    for e in norm_data.get("elements", []):
        frm, to = vec(e["from"]), vec(e["to"])
        xs += [frm[0], to[0]]
        ys += [frm[1], to[1]]
        zs += [frm[2], to[2]]
    minx, maxx, miny, maxy, minz, maxz = min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)
    span_x, span_z = maxx - minx, maxz - minz
    tw = int(norm_data.get("resolution", {}).get("width", 512))
    th = int(norm_data.get("resolution", {}).get("height", 512))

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
    return geo, {
        "groups": groups, "parent_of": parent_of, "child_groups": child_groups,
        "elements_of": elements_of, "order": order, "name_by_uuid": name_by_uuid,
        "bounds": (minx, maxx, miny, maxy, minz, maxz),
    }


# ============================================================ 4) 贴图导出
def extract_texture(data, out_path):
    textures = data.get("textures") or []
    if not textures:
        raise RuntimeError("bbmodel 内无 textures")
    src = textures[0]["source"]
    raw = base64.b64decode(src.split(",", 1)[1])
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as fh:
        fh.write(raw)
    img = Image.open(out_path)
    return img


# ============================================================ 5) 动画转换
def convert_animations(norm_data, name_by_uuid, geo_bone_names):
    """返回 (anim_json, stats)。"""
    src_by_name = {a["name"]: a for a in norm_data.get("animations", [])}
    out_anims = {}
    stats = {"per_anim": {}, "missing_bones": [], "keyframes": 0, "channels": {}}

    for src_name, out_name, loop in ANIM_MAP:
        src = src_by_name.get(src_name)
        if src is None:
            stats["missing_bones"].append(f"缺源动画 {src_name}")
            continue
        bones_out = {}
        n_kf = 0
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
                    # 本模全部单 data_point；若出现多值（pre/post），取首值并记录
                    stats.setdefault("multi_dp", []).append(f"{src_name}/{bone_name}/{ch}@{kf.get('time')}")
                dp = dps[0]
                vals = [float(dp["x"]), float(dp["y"]), float(dp["z"])]
                # 归一化已在 normalize_bbmodel 完成（rotation 共轭 / position Ry180）。
                # 这里再做标准 X 烘焙：rotation (-x,-y,z)；position (-x,y,z)；scale 不变。
                if ch == "rotation":
                    vals = [-vals[0], -vals[1], vals[2]]
                elif ch == "position":
                    vals = [-vals[0], vals[1], vals[2]]
                t = r6(kf.get("time", 0.0))
                channels.setdefault(ch, {})[t] = [r5(v) for v in vals]
                n_kf += 1
                stats["channels"][ch] = stats["channels"].get(ch, 0) + 1
            if channels:
                bones_out[bone_name] = channels
        length = r6(src.get("length", 0.0))
        out_anims[out_name] = {
            "loop": bool(loop),
            "animation_length": length,
            "bones": bones_out,
        }
        stats["per_anim"][out_name] = {
            "source": src_name, "loop": loop, "length": length,
            "bones": len(bones_out), "keyframes": n_kf,
        }
        stats["keyframes"] += n_kf

    anim_json = {"format_version": "1.8.0", "animations": out_anims}
    return anim_json, stats


# ============================================================ 6) 自检
def self_check(raw_data, norm_data, geo, anim_json, tex_img, hier):
    rep = {}
    rep["meta_model_format"] = raw_data.get("meta", {}).get("model_format")
    rep["resolution"] = raw_data.get("resolution")
    rep["n_elements"] = len(raw_data.get("elements", []))
    rep["n_groups"] = len(raw_data.get("groups", []))
    rep["n_geo_bones"] = len(geo["minecraft:geometry"][0]["bones"])
    rep["n_geo_cubes"] = sum(len(b.get("cubes", [])) for b in geo["minecraft:geometry"][0]["bones"])

    # outliner 覆盖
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

    # 骨名唯一 + 父引用合法
    names = [b["name"] for b in geo["minecraft:geometry"][0]["bones"]]
    rep["duplicate_bone_names"] = sorted({n for n in names if names.count(n) > 1})
    name_set = set(names)
    rep["bad_parent_refs"] = [b["name"] for b in geo["minecraft:geometry"][0]["bones"]
                              if b.get("parent") and b["parent"] not in name_set]

    # 动画骨名全部存在
    geo_names = set(names)
    bad = []
    for an, av in anim_json["animations"].items():
        for bn in av["bones"]:
            if bn not in geo_names:
                bad.append(f"{an}:{bn}")
    rep["anim_bones_missing_in_geo"] = bad

    # UV 界内
    tw = geo["minecraft:geometry"][0]["description"]["texture_width"]
    th = geo["minecraft:geometry"][0]["description"]["texture_height"]
    oob = []
    for b in geo["minecraft:geometry"][0]["bones"]:
        for c in b.get("cubes", []):
            for face, f in c.get("uv", {}).items():
                u, v = f["uv"]
                w, h = f["uv_size"]
                # 允许负 uv_size（up/down 翻转），用区间端点判断
                us = (u, u + w)
                vs = (v, v + h)
                if min(us) < -0.01 or max(us) > tw + 0.01 or min(vs) < -0.01 or max(vs) > th + 0.01:
                    oob.append((b["name"], face, f))
    rep["uv_out_of_bounds"] = oob[:10]
    rep["uv_oob_count"] = len(oob)

    # 贴图 alpha
    if tex_img is not None:
        rgba = tex_img.convert("RGBA")
        rep["texture_size"] = list(rgba.size)
        alpha = rgba.getchannel("A")
        hist = alpha.histogram()
        transparent = sum(hist[:16])
        semi = sum(hist[16:240])
        opaque = sum(hist[240:])
        rep["alpha"] = {"transparent": transparent, "semi": semi, "opaque": opaque,
                        "binary": semi == 0}
    rep["animations"] = {k: {"loop": v["loop"], "length": v["animation_length"],
                             "bones": len(v["bones"])} for k, v in anim_json["animations"].items()}
    return rep


# ============================================================ 7) 离线纹理预览（严格复刻 GeckoLib 烘焙，无 flip）
# GeckoLib VertexSet 8 角点顺序（BakedModelFactory$Builtin$VertexSet）
# 0 bottomLeftBack  1 bottomRightBack  2 topLeftBack  3 topRightBack
# 4 topLeftFront    5 topRightFront    6 bottomLeftFront 7 bottomRightFront
QUAD_IDX = {
    "west":  [3, 2, 0, 1],
    "east":  [4, 5, 7, 6],
    "north": [2, 4, 6, 0],
    "south": [5, 3, 1, 7],
    "up":    [3, 5, 4, 2],
    "down":  [0, 6, 7, 1],
}
# GeoQuad.build(mirror=false)：v0->(u1,v0) v1->(u0,v0) v2->(u0,v1) v3->(u1,v1)
# 这里用纹理像素坐标，u0=u,v0=v,u1=u+w,v1=v+h


def _bone_world_matrices(geo, anims, anim_name, t):
    bones = geo["minecraft:geometry"][0]["bones"]
    by_name = {b["name"]: b for b in bones}
    # 兼容传入完整 anim_json（含顶层 animations）或直接的 animations 字典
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
        return sample_channel(ch, t, anim.get("loop", False), anim.get("animation_length", 0.0))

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
        m = mat_mul(m, mat_translate(-P[0], -P[1], -P[2]))
        mats[name] = m
        return m

    for b in bones:
        get(b["name"])
    return mats


def sample_channel(keys, t, loop, length):
    items = sorted((float(k), v) for k, v in keys.items())
    if not items:
        return [0.0, 0.0, 0.0]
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
            return [vals[i][k] + (vals[i + 1][k] - vals[i][k]) * f for k in range(3)]
    return list(vals[-1])


def _cube_world_corners(cube, bone_mat):
    ox, oy, oz = cube["origin"]
    sx, sy, sz = cube["size"]
    # constructCube: origin K = (-(ox+sx)/16, oy/16, oz/16)
    OX = -(ox + sx) / 16.0
    OY = oy / 16.0
    OZ = oz / 16.0
    SX, SY, SZ = sx / 16.0, sy / 16.0, sz / 16.0
    corners = [
        (OX, OY, OZ), (OX, OY, OZ + SZ), (OX, OY + SY, OZ), (OX, OY + SY, OZ + SZ),
        (OX + SX, OY + SY, OZ), (OX + SX, OY + SY, OZ + SZ),
        (OX + SX, OY, OZ), (OX + SX, OY, OZ + SZ),
    ]
    # cube 自身枢轴旋转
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
    """求仿射 map：dst 局部坐标 -> src 纹理像素坐标（PIL AFFINE 逆变换系数）。

    src/dst 各 3 个对应点（dst 为 bbox 局部屏幕坐标）。返回 (a,b,c,d,e,f)：
    src_x = a*dst_x + b*dst_y + c ; src_y = d*dst_x + e*dst_y + f
    """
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
    tw = geo["minecraft:geometry"][0]["description"]["texture_width"]
    th = geo["minecraft:geometry"][0]["description"]["texture_height"]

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
                U0, V0, U1, V1 = u, v, u + w, v + h
                # GeoQuad 顶点 UV 分配（像素）：v0(U1,V0) v1(U0,V0) v2(U0,V1) v3(U1,V1)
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
        patch = tex.transform((bw, bh), Image.Transform.AFFINE, coeff,
                              resample=Image.Resampling.BILINEAR)
        # 多边形遮罩（限制到该面）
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

    # idle 第 0 帧：四视图 + 3/4
    for vname, vd in VIEW_PRESETS:
        img = render_view(geo, tex, anims, "idle", 0.0, vd)
        save(img, f"idle_f000_{vname}.png")

    # 代表性动画帧（时间=帧/24）
    extras = [
        ("sweep", 22, "sweep_f022"),
        ("hush", 33, "hush_f033"),
        ("hush", 27, "hush_f027_peak"),
        ("recoil", 8, "recoil_f008"),
    ]
    for anim, frame, tag in extras:
        t = frame / 24.0
        save(render_view(geo, tex, anims, anim, t, (0.0, 0.02, 1.0)), f"{tag}_front.png")
        save(render_view(geo, tex, anims, anim, t, (0.62, 0.22, 0.75)), f"{tag}_34.png")

    # 接触表：idle 五视图横排
    idle_imgs = [Image.open(os.path.join(out_dir, f"idle_f000_{v}.png")) for v, _ in VIEW_PRESETS]
    h = max(i.height for i in idle_imgs)
    sheet = Image.new("RGBA", (sum(i.width for i in idle_imgs), h), (20, 22, 26, 255))
    x = 0
    for im in idle_imgs:
        sheet.paste(im, (x, 0))
        x += im.width
    sheet.save(os.path.join(out_dir, "contact_idle_views.png"))
    shots.append(os.path.join(out_dir, "contact_idle_views.png"))
    return shots


# ============================================================ main
def main():
    ap = argparse.ArgumentParser(description="Wuwen bbmodel -> GeckoLib geo/anim/texture + preview")
    ap.add_argument("--input", required=True, help="Wuwen_Original.bbmodel 路径")
    ap.add_argument("--geo", required=True, help="输出 geo json 路径")
    ap.add_argument("--texture", required=True, help="输出贴图 png 路径")
    ap.add_argument("--anim", required=True, help="输出动画 json 路径")
    ap.add_argument("--identifier", default="geometry.wuwen_ghost")
    ap.add_argument("--preview-dir", default=None)
    ap.add_argument("--selfcheck", default=None)
    ap.add_argument("--no-preview", action="store_true")
    args = ap.parse_args()

    with open(args.input, "r", encoding="utf-8") as fh:
        raw = json.load(fh)

    norm = normalize_bbmodel(raw)
    geo, hier = build_geo(norm, args.identifier)
    tex_img = extract_texture(raw, args.texture)
    anim_json, anim_stats = convert_animations(norm, hier["name_by_uuid"],
                                                {b["name"] for b in geo["minecraft:geometry"][0]["bones"]})

    os.makedirs(os.path.dirname(os.path.abspath(args.geo)), exist_ok=True)
    with open(args.geo, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(geo, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")

    os.makedirs(os.path.dirname(os.path.abspath(args.anim)), exist_ok=True)
    with open(args.anim, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(anim_json, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")

    rep = self_check(raw, norm, geo, anim_json, tex_img, hier)
    rep["anim_stats"] = anim_stats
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
