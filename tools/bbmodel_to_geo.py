# -*- coding: utf-8 -*-
"""bbmodel -> GeckoLib geo.json + PNG texture + preview.

用于「存在与虚无」：把 Blockbench 的 .bbmodel（modded_entity / box_uv）
转换成 GeckoLib 4 能直接读取的 Bedrock geometry（per-face UV 形式，
与本体 smfs 的 geo 文件同款）。

用法：
    python bbmodel_to_geo.py <in.bbmodel> <out.geo.json> <out.png> [--preview out.png]

预览图按 GeckoLib 的坐标换算（BakedModelFactory.Builtin + RenderUtils）
外加原版 LivingEntityRenderer 的 scale(-1,-1,1) 还原，用来确认骨骼旋转
方向是否正确。
"""

import base64
import json
import math
import os
import sys

from PIL import Image, ImageDraw

FACES = ["north", "east", "south", "west", "up", "down"]


def vec(v):
    if isinstance(v, str):
        return [float(x) for x in v.replace(",", " ").split()]
    return [float(x) for x in v]


def r5(x):
    v = round(float(x), 5)
    return 0.0 if v == -0.0 else v


# ---------------------------------------------------------------- matrices
def mat_identity():
    return [[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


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


# ---------------------------------------------------------------- convert
def cube_from_element(el):
    """按 Blockbench bedrock.js#compileCube 的规则转换（X 轴镜像）。"""
    frm, to = vec(el["from"]), vec(el["to"])
    fx, fy, fz = [min(frm[i], to[i]) for i in range(3)]
    size = [abs(to[i] - frm[i]) for i in range(3)]
    # template.origin[0] = -(origin[0] + size[0])
    origin = [-(fx + size[0]), fy, fz]
    cube = {"origin": [r5(v) for v in origin], "size": [r5(v) for v in size]}
    inflate = float(el.get("inflate") or 0.0)
    if inflate:
        cube["inflate"] = r5(inflate)
    rot = vec(el.get("rotation", [0, 0, 0]))
    if any(abs(v) > 1e-6 for v in rot):
        # 立方体自身的 pivot 同样需要 X 轴取反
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
            # Blockbench 对 top/bottom 面做了 180° UV 翻转
            u1, v1 = u1 + w, v1 + h
            w, h = -w, -h
        uv[face] = {
            "uv": [r5(u1), r5(v1)],
            "uv_size": [r5(w), r5(h)],
        }
    cube["uv"] = uv
    return cube


def build_bones(data):
    elements = {e["uuid"]: e for e in data.get("elements", [])}
    bones = []

    def walk(nodes, parent_name):
        for node in nodes:
            if isinstance(node, str):
                # 根级裸元素：挂到同名的隐式骨骼上
                el = elements[node]
                bone = {"name": el.get("name", "part"), "pivot": [0, 0, 0], "cubes": []}
                if parent_name:
                    bone["parent"] = parent_name
                bone["cubes"].append(cube_from_element(el))
                bones.append(bone)
                continue

            bone = {"name": node["name"]}
            if parent_name:
                bone["parent"] = parent_name
            pivot = vec(node.get("origin", [0, 0, 0]))
            # Blockbench: bone.pivot[0] *= -1
            bone["pivot"] = [r5(-pivot[0]), r5(pivot[1]), r5(pivot[2])]
            rot = vec(node.get("rotation", [0, 0, 0]))
            if any(abs(v) > 1e-6 for v in rot):
                # Blockbench: 只有 X/Y 取反，Z 保持
                bone["rotation"] = [r5(-rot[0]), r5(-rot[1]), r5(rot[2])]
            bone["cubes"] = []
            bones.append(bone)

            for child in node.get("children", []):
                if isinstance(child, str):
                    bone["cubes"].append(cube_from_element(elements[child]))
                else:
                    walk([child], node["name"])

    walk(data.get("outliner", []), None)

    # 去掉空骨骼里没用的 cubes 键，保持干净
    for bone in bones:
        if not bone["cubes"]:
            bone.pop("cubes")
    return bones


def bounds_of(data):
    xs, ys, zs = [], [], []
    for el in data.get("elements", []):
        frm, to = vec(el["from"]), vec(el["to"])
        xs += [frm[0], to[0]]
        ys += [frm[1], to[1]]
        zs += [frm[2], to[2]]
    return min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)


def convert(bb_path, geo_path, tex_path):
    with open(bb_path, "r", encoding="utf-8") as fh:
        data = json.load(fh)

    res = data.get("resolution", {"width": 256, "height": 256})
    tw, th = int(res.get("width", 256)), int(res.get("height", 256))

    min_x, max_x, min_y, max_y, min_z, max_z = bounds_of(data)
    bones = build_bones(data)

    geo = {
        "format_version": "1.12.0",
        "minecraft:geometry": [
            {
                "description": {
                    "identifier": "geometry.wushi_ghost",
                    "texture_width": tw,
                    "texture_height": th,
                    "visible_bounds_width": r5((max_x - min_x) / 16 + 1),
                    "visible_bounds_height": r5((max_y - min_y) / 16 + 0.5),
                    "visible_bounds_offset": [0, r5((max_y - min_y) / 32 + min_y / 16), 0],
                },
                "bones": bones,
            }
        ],
    }

    os.makedirs(os.path.dirname(geo_path), exist_ok=True)
    with open(geo_path, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(geo, fh, ensure_ascii=False, indent="\t")
        fh.write("\n")

    # 贴图
    textures = data.get("textures") or []
    if textures:
        src = textures[0]["source"]
        raw = base64.b64decode(src.split(",", 1)[1])
        os.makedirs(os.path.dirname(tex_path), exist_ok=True)
        with open(tex_path, "wb") as fh:
            fh.write(raw)

    return geo, len(bones), sum(len(b.get("cubes", [])) for b in bones)


# ---------------------------------------------------------------- preview
def bone_matrices(geo):
    """GeckoLib 内部空间下的骨骼世界矩阵（纯 X 轴镜像）。"""
    bones = geo["minecraft:geometry"][0]["bones"]
    by_name = {b["name"]: b for b in bones}
    mats = {}

    def get(name):
        if name in mats:
            return mats[name]
        b = by_name[name]
        parent = b.get("parent")
        pm = get(parent) if parent and parent in by_name else mat_identity()
        px, py, pz = b.get("pivot", [0, 0, 0])
        # BakedModelFactory.Builtin#constructBone
        gp = (-px / 16.0, py / 16.0, pz / 16.0)
        rot = b.get("rotation", [0, 0, 0])
        rx, ry, rz = -rot[0], -rot[1], rot[2]
        m = mat_mul(pm, mat_translate(*gp))
        m = mat_mul(m, mat_rot_z(rz))
        m = mat_mul(m, mat_rot_y(ry))
        m = mat_mul(m, mat_rot_x(rx))
        m = mat_mul(m, mat_translate(-gp[0], -gp[1], -gp[2]))
        mats[name] = m
        return m

    for b in bones:
        get(b["name"])
    return bones, mats


def cube_corners(cube, matrix, flip=True):
    ox, oy, oz = cube["origin"]
    sx, sy, sz = cube["size"]
    infl = cube.get("inflate", 0.0)
    # BakedModelFactory.Builtin#constructCube
    x0 = -(ox + sx) / 16.0
    x1 = x0 + sx / 16.0
    y0 = oy / 16.0
    y1 = y0 + sy / 16.0
    z0 = oz / 16.0
    z1 = z0 + sz / 16.0
    e = infl / 16.0
    x0, x1, y0, y1, z0, z1 = x0 - e, x1 + e, y0 - e, y1 + e, z0 - e, z1 + e
    pts = [
        (x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
        (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1),
    ]
    out = []
    for p in pts:
        q = transform(matrix, p)
        if flip:
            # vanilla LivingEntityRenderer: poseStack.scale(-1, -1, 1)
            q = (-q[0], -q[1], q[2])
        out.append(q)
    return out


FACE_IDX = {
    "north": (0, 1, 2, 3),
    "south": (5, 4, 7, 6),
    "east": (1, 5, 6, 2),
    "west": (4, 0, 3, 7),
    "up": (3, 2, 6, 7),
    "down": (4, 5, 1, 0),
}


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def norm(a):
    l = math.sqrt(dot(a, a)) or 1.0
    return (a[0] / l, a[1] / l, a[2] / l)


def render_view(geo, tex, view_dir, size=(560, 760), margin=30):
    bones, mats = bone_matrices(geo)
    d = norm(view_dir)
    up = (0, 1, 0)
    right = norm(cross(d, up))
    up2 = cross(right, d)

    quads = []
    for b in bones:
        m = mats[b["name"]]
        for cube in b.get("cubes", []):
            pts = cube_corners(cube, m)
            center = [sum(pts[i][k] for i in range(8)) / 8 for k in range(3)]
            for face, idx in FACE_IDX.items():
                f = cube["uv"].get(face)
                if not f:
                    continue
                poly = [pts[i] for i in idx]
                n = norm(cross(sub(poly[1], poly[0]), sub(poly[2], poly[0])))
                fc = [sum(p[k] for p in poly) / 4 for k in range(3)]
                outward = sub(tuple(fc), tuple(center))
                if dot(n, outward) < 0:
                    n = (-n[0], -n[1], -n[2])
                if dot(n, d) > -0.02:
                    continue
                depth = sum(dot(p, d) for p in poly) / 4
                u1, v1 = f["uv"]
                du, dv = f["uv_size"]
                sample = sample_uv(tex, u1, v1, du, dv, geo)
                shade = 0.62 + 0.38 * abs(dot(n, norm((-0.35, 0.75, -0.55))))
                color = tuple(min(255, int(c * shade)) for c in sample)
                quads.append((depth, poly, color, right, up2, d))

    # 取包围盒
    allp = [p for q in quads for p in q[1]]
    xs = [dot(p, right) for p in allp]
    ys = [dot(p, up2) for p in allp]
    minx, maxx, miny, maxy = min(xs), max(xs), min(ys), max(ys)
    w, h = size
    scale = min((w - 2 * margin) / max(maxx - minx, 1e-3), (h - 2 * margin) / max(maxy - miny, 1e-3))

    img = Image.new("RGBA", size, (24, 26, 30, 255))
    draw = ImageDraw.Draw(img)

    def project(p):
        sx = (dot(p, right) - (minx + maxx) / 2) * scale + w / 2
        sy = -(dot(p, up2) - (miny + maxy) / 2) * scale + h / 2
        return (sx, sy)

    for depth, poly, color, *_ in sorted(quads, key=lambda q: -q[0]):
        pts = [project(p) for p in poly]
        draw.polygon(pts, fill=color + (255,))

    return img


def sample_uv(tex, u, v, du, dv, geo):
    desc = geo["minecraft:geometry"][0]["description"]
    tw, th = desc["texture_width"], desc["texture_height"]
    W, H = tex.size
    u0, u1 = sorted((u, u + du))
    v0, v1 = sorted((v, v + dv))
    px0 = max(0, min(W - 1, int(u0 / tw * W)))
    px1 = max(0, min(W - 1, int(u1 / tw * W)))
    py0 = max(0, min(H - 1, int(v0 / th * H)))
    py1 = max(0, min(H - 1, int(v1 / th * H)))
    if px1 < px0:
        px0, px1 = px1, px0
    if py1 < py0:
        py0, py1 = py1, py0
    px1 = max(px1, px0)
    py1 = max(py1, py0)
    crop = tex.crop((px0, py0, px1 + 1, py1 + 1)).convert("RGBA")
    # 跳过透明像素
    total = [0, 0, 0]
    n = 0
    for r, g, b, a in crop.getdata():
        if a > 24:
            total[0] += r
            total[1] += g
            total[2] += b
            n += 1
    if n == 0:
        return (90, 30, 30)
    return tuple(int(c / n) for c in total)


def preview(geo_path, tex_path, out_path):
    geo = json.load(open(geo_path, encoding="utf-8"))
    tex = Image.open(tex_path).convert("RGBA")
    views = [
        ((0, 0.02, -1), "front"),
        ((0.62, 0.22, -0.75), "3/4"),
        ((-1, 0.05, 0), "side"),
    ]
    imgs = [render_view(geo, tex, d) for d, _ in views]
    w = sum(i.width for i in imgs)
    h = max(i.height for i in imgs)
    canvas = Image.new("RGBA", (w, h), (20, 22, 26, 255))
    x = 0
    for im in imgs:
        canvas.paste(im, (x, 0))
        x += im.width
    canvas.save(out_path)
    return out_path


if __name__ == "__main__":
    if len(sys.argv) < 4:
        print(__doc__)
        sys.exit(1)
    bb, geo_out, tex_out = sys.argv[1], sys.argv[2], sys.argv[3]
    geo, nbones, ncubes = convert(bb, geo_out, tex_out)
    print(f"geo: {geo_out}  bones={nbones} cubes={ncubes}")
    print(f"tex: {tex_out}")
    if "--preview" in sys.argv:
        idx = sys.argv.index("--preview")
        out = sys.argv[idx + 1]
        preview(geo_out, tex_out, out)
        print(f"preview: {out}")