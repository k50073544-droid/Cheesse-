#!/usr/bin/env python3
"""Подмена публичного ключа в APK/XAPK.

    patch_apk.py <ключ 64 hex> <вход> <префикс выхода>
    patch_apk.py --scan <вход>
"""
import base64
import io
import os
import re
import sys
import zipfile

OLD = bytes.fromhex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")

ED25519_SPKI = bytes.fromhex("302a300506032b6570032100")
P256_SPKI = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")
ED25519_SPKI_B64 = base64.b64encode(ED25519_SPKI)

MAXLINES = 400


def patch_blob(blob, new):
    total = 0
    old_der = ED25519_SPKI + OLD
    new_der = ED25519_SPKI + new
    pairs = [
        (OLD, new),
        (OLD.hex().encode(), new.hex().encode()),
        (OLD.hex().upper().encode(), new.hex().upper().encode()),
        (base64.b64encode(OLD), base64.b64encode(new)),
        (base64.b64encode(old_der), base64.b64encode(new_der)),
    ]
    for a, b in pairs:
        c = blob.count(a)
        if c:
            total += c
            blob = blob.replace(a, b)

    i = 0
    while True:
        i = blob.find(ED25519_SPKI, i)
        if i < 0:
            break
        s = i + len(ED25519_SPKI)
        if blob[s:s + 32] != new:
            blob = blob[:s] + new + blob[s + 32:]
            total += 1
        i = s + 32
    return blob, total


# ---------- диагностика ----------

def hit(out, line):
    if len(out) < MAXLINES:
        out.append(line)


def scan_bytes(where, d, out):
    for label, needle in (
        ("OLD-raw", OLD),
        ("OLD-hex", OLD.hex().encode()),
        ("OLD-hexU", OLD.hex().upper().encode()),
        ("OLD-b64", base64.b64encode(OLD)),
    ):
        c = d.count(needle)
        if c:
            hit(out, f"[{label}] {where}: {c}")
    for m in re.finditer(re.escape(ED25519_SPKI), d):
        s = m.end()
        hit(out, f"[ed25519-spki] {where} @{m.start()}: {d[s:s + 32].hex()}")
        hit(out, f"    ctx {where} @{m.start()}: "
                 f"{d[max(0, m.start() - 12):s + 44].hex()}")
    for m in re.finditer(re.escape(P256_SPKI), d):
        hit(out, f"[p256-spki] {where} @{m.start()}: {d[m.end():m.end() + 65].hex()}")
    for m in re.finditer(re.escape(ED25519_SPKI_B64), d):
        raw = d[m.start():m.start() + 60]
        try:
            dec = base64.b64decode(raw + b"=" * (-len(raw) % 4))
        except Exception:
            continue
        if len(dec) >= 44:
            hit(out, f"[ed25519-spki-b64] {where} @{m.start()}: {dec[12:44].hex()}")


def scan_zip(zf, prefix, out, depth=0):
    for info in zf.infolist():
        n = info.filename
        where = f"{prefix}!{n}"
        low = n.lower()

        if low.endswith(".apk") and depth < 2:
            try:
                inner = zipfile.ZipFile(io.BytesIO(zf.read(n)))
            except Exception as e:
                hit(out, f"[!apk] {where}: не открылся ({e})")
                continue
            with inner:
                for e in inner.infolist():
                    if e.filename.startswith("lib/"):
                        hit(out, f"[lib] {where}!{e.filename} size={e.file_size} "
                                 f"stored={e.compress_type == 0}")
                scan_zip(inner, where, out, depth + 1)
            continue

        if low.endswith((".so", ".dex", ".json", ".txt", ".bin", ".dat", ".xml")) \
                or info.file_size < 2_000_000:
            try:
                d = zf.read(n)
            except Exception:
                continue
            scan_bytes(where, d, out)


def scan(path):
    out = []
    with zipfile.ZipFile(path) as z:
        hit(out, f"файл: {path}")
        for info in z.infolist():
            if info.filename.endswith((".apk", ".obb", ".json", ".txt", ".bin")):
                hit(out, f"[top] {info.filename} size={info.file_size} "
                         f"stored={info.compress_type == 0}")
        scan_zip(z, "root", out)
    print("\n".join(out) if out else "ничего не найдено")
    return 0


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--scan":
        return scan(sys.argv[2])

    if len(sys.argv) != 4:
        print(__doc__)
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

    with zipfile.ZipFile(src) as zin:
        names = zin.namelist()
        is_bundle = any(n.endswith(".apk") for n in names)
        outdir = base + ".x"
        total = 0
        for n in names:
            data = zin.read(n)
            if is_bundle:
                if n.endswith(".apk"):
                    data, k = patch_blob(data, new)
                    if k:
                        print(f"  {n}: {k}")
                    total += k
            else:
                data, k = patch_blob(data, new)
                total += k
            p = os.path.join(outdir, n) if is_bundle else base + ".apk"
            os.makedirs(os.path.dirname(p) or outdir, exist_ok=True)
            with open(p, "wb") as f:
                f.write(data)

    print(f"всего замен: {total}")
    if total == 0:
        print("ВНИМАНИЕ: ключ не найден ни в одной форме")
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
