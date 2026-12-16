#!/usr/bin/env python3
"""Подмена публичного ключа в APK/XAPK."""
import os
import re
import sys
import zipfile

OLD = bytes.fromhex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")


def main():
    if len(sys.argv) != 4:
        print("использование: patch_apk.py <ключ 64 hex> <вход> <префикс выхода>")
        return 2
    key = sys.argv[1].strip()
    if not re.fullmatch(r"[0-9a-fA-F]{64}", key):
        print(f"ключ должен быть 64 hex-символа, получено {len(key)}")
        return 2
    new = bytes.fromhex(key)
    src, base = sys.argv[2], sys.argv[3]

    if not os.path.isfile(src):
        print("нет входного файла:", src)
        return 2

    def patch(b):
        return b.replace(OLD, new), b.count(OLD)

    with zipfile.ZipFile(src) as zin:
        names = zin.namelist()
        if any(n.endswith(".apk") for n in names):
            outdir = base + ".x"
            total = 0
            for n in names:
                data = zin.read(n)
                if n.endswith(".apk"):
                    data, k = patch(data)
                    total += k
                p = os.path.join(outdir, n)
                os.makedirs(os.path.dirname(p) or outdir, exist_ok=True)
                with open(p, "wb") as f:
                    f.write(data)
            print(f"пропатчено вхождений: {total} (xapk)")
        else:
            data, total = patch(open(src, "rb").read())
            with open(base + ".apk", "wb") as f:
                f.write(data)
            print(f"пропатчено вхождений: {total} (apk)")

    if total == 0:
        print("ВНИМАНИЕ: старый ключ не найден — игра обновилась, нужен новый OLD")
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
