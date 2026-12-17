# -*- coding: utf-8 -*-
"""极简 NBT 读取器：把结构模板 NBT 打印成可读摘要。

用法：python tools/nbt_dump.py <file.nbt> [--blocks N]
"""

import gzip
import struct
import sys


class Reader:
    def __init__(self, data):
        self.d = data
        self.i = 0

    def u1(self):
        v = self.d[self.i]
        self.i += 1
        return v

    def i1(self):
        v = struct.unpack_from(">b", self.d, self.i)[0]
        self.i += 1
        return v

    def i2(self):
        v = struct.unpack_from(">h", self.d, self.i)[0]
        self.i += 2
        return v

    def i4(self):
        v = struct.unpack_from(">i", self.d, self.i)[0]
        self.i += 4
        return v

    def i8(self):
        v = struct.unpack_from(">q", self.d, self.i)[0]
        self.i += 8
        return v

    def f4(self):
        v = struct.unpack_from(">f", self.d, self.i)[0]
        self.i += 4
        return v

    def f8(self):
        v = struct.unpack_from(">d", self.d, self.i)[0]
        self.i += 8
        return v

    def name(self):
        n = struct.unpack_from(">H", self.d, self.i)[0]
        self.i += 2
        raw = self.d[self.i:self.i + n]
        self.i += n
        return raw.decode("utf-8", "replace")

    def payload(self, t):
        if t == 0:
            return None
        if t == 1:
            return self.i1()
        if t == 2:
            return self.i2()
        if t == 3:
            return self.i4()
        if t == 4:
            return self.i8()
        if t == 5:
            return self.f4()
        if t == 6:
            return self.f8()
        if t == 7:
            n = self.i4()
            raw = self.d[self.i:self.i + n]
            self.i += n
            return list(raw)
        if t == 8:
            return self.name()
        if t == 9:
            it = self.u1()
            n = self.i4()
            return [self.payload(it) for _ in range(n)]
        if t == 10:
            out = {}
            while True:
                tt = self.u1()
                if tt == 0:
                    return out
                k = self.name()
                out[k] = self.payload(tt)
        if t == 11:
            n = self.i4()
            v = list(struct.unpack_from(">%di" % n, self.d, self.i))
            self.i += 4 * n
            return v
        if t == 12:
            n = self.i4()
            v = list(struct.unpack_from(">%dq" % n, self.d, self.i))
            self.i += 8 * n
            return v
        raise ValueError("unknown tag %d at %d" % (t, self.i))


def load(path):
    with open(path, "rb") as fh:
        head = fh.read(2)
        fh.seek(0)
        data = gzip.decompress(fh.read()) if head == b"\x1f\x8b" else fh.read()
    r = Reader(data)
    t = r.u1()
    assert t == 10, t
    r.name()
    return r.payload(10), len(data)


def main(argv):
    path = argv[1]
    limit = 20
    if "--blocks" in argv:
        limit = int(argv[argv.index("--blocks") + 1])
    root, raw_len = load(path)
    print("文件 %s（解压 %d 字节）" % (path, raw_len))
    print("顶层键：%s" % list(root.keys()))
    print("DataVersion=%s size=%s" % (root.get("DataVersion"), root.get("size")))
    palette = root.get("palette") or []
    print("palette %d 项：" % len(palette))
    for i, entry in enumerate(palette):
        print("  [%d] %s" % (i, entry))
    blocks = root.get("blocks") or []
    print("blocks %d 项（显示前 %d）：" % (len(blocks), limit))
    for b in blocks[:limit]:
        print("  %s" % (b,))
    ents = root.get("entities")
    print("entities：%s" % (ents,))


if __name__ == "__main__":
    main(sys.argv)
