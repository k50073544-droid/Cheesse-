#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Патч ключа в APK/XAPK с сохранением сжатия и выравниванием.

    patch_apk.py --scan  <вход>
    patch_apk.py <ключ 64hex> <вход> <префикс выхода>
"""
import io
import os
import re
import shutil
import subprocess
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import patch_libg as L

STALE = re.compile(r"^META-INF/(MANIFEST\.MF|.*\.(SF|RSA|DSA|EC))$", re.I)


def zipalign():
    p = os.environ.get("ZIPALIGN")
    if p and os.path.isfile(p):
        return p
    for root in (os.environ.get("ANDROID_SDK_ROOT"), os.environ.get("ANDROID_HOME")):
        if not root:
            continue
        for dp, _, fn in os.walk(root):
            if "zipalign" in fn:
                return os.path.join(dp, "zipalign")
    return shutil.which("zipalign")


def align(path):
    zl = zipalign()
    if not zl:
        print("  zipalign не найден")
        return
    tmp = path + ".z"
    for flags in (["-f", "-p", "-P", "16384", "4"], ["-f", "-p", "-P", "16", "4"], ["-f", "-p", "4"]):
        r = subprocess.run([zl] + flags + [path, tmp], capture_output=True)
        if r.returncode == 0 and os.path.isfile(tmp):
            os.replace(tmp, path)
            return
    print("  выравнивание не удалось")


def patch_apk_bytes(data, key, expect=L.EXPECT):
    zin = zipfile.ZipFile(io.BytesIO(data))
    buf = io.BytesIO()
    total = 0
    with zipfile.ZipFile(buf, "w") as zout:
        for info in zin.infolist():
            if STALE.match(info.filename):
                continue
            raw = zin.read(info.filename)
            if info.filename.endswith("libg.so"):
                raw, k = L.patch_bytes(raw, key, expect)
                if k:
                    print(f"  {info.filename}: замен {k}")
                total += k
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            zout.writestr(zi, raw)
    return buf.getvalue(), total


def verify(path, key):
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith("libg.so"):
                d = z.read(n)
                for off in L.blocks(d):
                    if L.deobf(d[off:off + L.OBF]) != key:
                        return False
    return True


def scan(path):
    with zipfile.ZipFile(path) as z:
        def walk(zf, prefix, depth=0):
            for info in zf.infolist():
                n = info.filename
                if n.lower().endswith(".apk") and depth < 2:
                    try:
                        inner = zipfile.ZipFile(io.BytesIO(zf.read(n)))
                    except Exception as e:
                        print(f"[!] {prefix}!{n}: {e}")
                        continue
                    walk(inner, f"{prefix}!{n}", depth + 1)
                    inner.close()
                elif n.endswith("libg.so"):
                    d = zf.read(n)
                    print(f"LIB {prefix}!{n} {len(d)}")
                    for off in L.blocks(d):
                        k = L.deobf(d[off:off + L.OBF])
                        print(f"KEY {k.hex()} {prefix}!{n}@{off}"
                              + (" MATCH" if k == L.EXPECT else ""))
                    if L.EXPECT in d:
                        print(f"PLAIN {L.EXPECT.hex()} {prefix}!{n}")
        walk(z, "root")
    return 0


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--scan":
        return scan(sys.argv[2])

    if len(sys.argv) != 4:
        print(__doc__)
        return 2
    key = sys.argv[1].strip()
    if not re.fullmatch(r"[0-9a-fA-F]{64}", key):
        print("ключ должен быть 64 hex")
        return 2
    new = bytes.fromhex(key)

    exp = L.EXPECT
    g = os.environ.get("GAMEKEY", "").strip()
    if re.fullmatch(r"[0-9a-fA-F]{64}", g):
        exp = bytes.fromhex(g)

    src, base = sys.argv[2], sys.argv[3]
    if not os.path.isfile(src) or not zipfile.is_zipfile(src):
        print("вход не zip:", src)
        return 2

    with zipfile.ZipFile(src) as zin:
        names = zin.namelist()
        bundle = any(n.lower().endswith(".apk") for n in names)
        total = 0

        if bundle:
            outdir = base + ".x"
            for n in names:
                p = os.path.join(outdir, n)
                os.makedirs(os.path.dirname(p) or outdir, exist_ok=True)
                data = zin.read(n)
                if n.lower().endswith(".apk"):
                    data, k = patch_apk_bytes(data, new, exp)
                    total += k
                    with open(p, "wb") as f:
                        f.write(data)
                    align(p)
                else:
                    with open(p, "wb") as f:
                        f.write(data)
            if total == 0:
                print("ВНИМАНИЕ: ключ не найден")
                return 3
            for n in names:
                if n.lower().endswith(".apk") and not verify(os.path.join(outdir, n), new):
                    print(f"самопроверка провалена: {n}")
                    return 4
        else:
            data, total = patch_apk_bytes(open(src, "rb").read(), new, exp)
            if total == 0:
                print("ВНИМАНИЕ: ключ не найден")
                return 3
            out = base + ".apk"
            with open(out, "wb") as f:
                f.write(data)
            align(out)
            if not verify(out, new):
                print("самопроверка провалена")
                return 4

    print(f"всего замен: {total}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
