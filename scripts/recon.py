#!/usr/bin/env python3
"""Полная разведка билда за один прогон.

    recon.py <вход> <каталог-дампов>

Пишет отчёт в stdout (его ловит run_patch.sh в scan.txt) и складывает
интересные файлы в каталог дампов.
"""
import base64
import hashlib
import io
import os
import re
import struct
import sys
import zipfile

FILE_CAP = 200 * 1024 * 1024
LINES_CAP = 4000
REF_CAP = 20

MARKERS = (b"ed25519", b"Ed25519", b"ED25519", b"curve25519", b"Curve25519",
           b"spki", b"SPKI", b"PUBLIC KEY", b"pin-sha256", b"sha256/",
           b"pin-set", b"pin digest", b"pinning", b"MII")

PEM = re.compile(rb"-----BEGIN ([A-Z0-9 ]{2,40})-----(.{0,16000}?)"
                 rb"-----END \1-----", re.S)
B64 = re.compile(rb"[A-Za-z0-9+/]{44,}={0,2}")
HEX64 = re.compile(rb"\b[0-9a-fA-F]{64}\b")

OLD = bytes.fromhex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")
ED25519_SPKI = bytes.fromhex("302a300506032b6570032100")
P256_SPKI = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")

DUMP_NAMES = ("libapp.so", "libsupercell_brawlstars.so", "libg.so",
              "libflitter.so", "network_security_config.xml", "AndroidManifest.xml")

stats = {"pem": 0, "ed": 0, "p256": 0, "old": 0, "hex64": 0, "b64": 0,
         "nsc": 0, "dump": 0}
sec = {}
lines = 0


def add(section, line):
    global lines
    if lines >= LINES_CAP:
        return
    sec.setdefault(section, []).append(line)
    lines += 1


def ascii_of(b):
    return "".join(chr(c) if 0x20 <= c < 0x7F else "." for c in b)


def dump_file(outdir, where, d):
    name = where.replace("root!", "").replace("!", "__").replace("/", "_")
    os.makedirs(outdir, exist_ok=True)
    with open(os.path.join(outdir, name), "wb") as f:
        f.write(d)
    stats["dump"] += 1


def check_pem(where, d, outdir):
    for m in PEM.finditer(d):
        body = re.sub(rb"[^A-Za-z0-9+/=]", b"", m.group(2))
        try:
            der = base64.b64decode(body + b"=" * (-len(body) % 4))
        except Exception:
            der = b""
        stats["pem"] += 1
        add("PEM", f"[pem #{stats['pem']}] {where} @{m.start()} "
                   f"тип={m.group(1).decode()} b64={len(body)} der={len(der)} "
                   f"sha256={hashlib.sha256(der).hexdigest()}")
        add("PEM", "  до:  " + d[max(0, m.start() - 48):m.start()].hex())
        add("PEM", "  после: " + d[m.end():m.end() + 48].hex())
        add("PEM", "  тело: " + body.decode("latin-1"))
        if der:
            add("PEM", "  DER: " + der.hex())
        os.makedirs(outdir, exist_ok=True)
        with open(os.path.join(outdir, f"pem{stats['pem']}.bin"), "wb") as f:
            f.write(d[max(0, m.start() - 256):m.end() + 256])


def check_markers(where, d):
    for mk in MARKERS:
        for m in re.finditer(re.escape(mk), d):
            ctx = d[max(0, m.start() - 64):m.start() + 64]
            add("МАРКЕРЫ", f"[{mk.decode()}] {where} @{m.start()}")
            add("МАРКЕРЫ", "  hex: " + ctx.hex())
            add("МАРКЕРЫ", "  txt: " + ascii_of(ctx))
            break


def check_keys(where, d):
    for label, needle in ((b"OLD-raw", OLD), (b"OLD-hex", OLD.hex().encode()),
                          (b"OLD-b64", base64.b64encode(OLD))):
        c = d.count(needle)
        if c:
            stats["old"] += c
            add("КЛЮЧИ", f"[{label.decode()}] {where}: {c}")
    for label, needle in (("ed25519-der", ED25519_SPKI), ("p256-der", P256_SPKI)):
        for m in re.finditer(re.escape(needle), d):
            stats["ed" if "ed25519" in label else "p256"] += 1
            add("КЛЮЧИ", f"[{label}] {where} @{m.start()}: "
                         f"{d[m.end():m.end() + 65].hex()}")
    for m in HEX64.finditer(d):
        stats["hex64"] += 1
        if stats["hex64"] <= 40:
            add("КЛЮЧИ", f"[hex64] {where} @{m.start()}: "
                         f"{m.group().decode()}")
    for m in B64.finditer(d):
        stats["b64"] += 1
        if stats["b64"] <= 40:
            add("КЛЮЧИ", f"[b64] {where} @{m.start()}: "
                         f"{m.group()[:120].decode('latin-1')}")


def check_nsc(where, d):
    if b"pin-set" in d or b"pin digest" in d:
        stats["nsc"] += 1
        add("NSC", f"[pin-set] {where}")
        add("NSC", "  txt: " + ascii_of(d[:1200]))


def elf_sections(elf):
    if elf[:4] != b"\x7fELF" or elf[4] != 2:
        return []
    try:
        shoff, = struct.unpack_from("<Q", elf, 0x28)
        shentsize, shnum, shstrndx = struct.unpack_from("<HHH", elf, 0x3A)
    except struct.error:
        return []
    if not shoff or not shnum or shnum > 4096:
        return []
    hdrs = []
    for i in range(shnum):
        try:
            hdrs.append(struct.unpack_from("<IIQQQQ", elf, shoff + i * shentsize))
        except struct.error:
            break
    if shstrndx >= len(hdrs):
        return []
    strtab = hdrs[shstrndx][4]
    out = []
    for name, stype, flags, addr, offset, size in hdrs:
        end = elf.find(b"\0", strtab + name)
        out.append((elf[strtab + name:end].decode("latin-1", "replace"),
                    flags, addr, offset, size))
    return out


def sx(v, bits):
    m = 1 << (bits - 1)
    return (v ^ m) - m


def check_elf(where, elf):
    secs = elf_sections(elf)
    if not secs:
        return
    add("ELF", f"[sec] {where}: " + ", ".join(
        f"{nm}:{s}" for nm, f, a, o, s in secs))
    text = [s for s in secs if s[1] & 0x4]
    data = [s for s in secs if s[1] & 0x2 and not s[1] & 0x4]
    if not text or not data:
        return
    spans = sorted((a, a + s, dn, do) for dn, f, a, o, s in data for do in [o])
    starts = [s[0] for s in spans]

    def locate(t):
        i = -1
        for j, s in enumerate(starts):
            if s > t:
                break
            i = j
        if i < 0:
            return None
        a, b, dn, do = spans[i]
        return (dn, a, do) if t + 32 <= b else None

    seen, hits = set(), 0
    for nm, f, addr, off, size in text:
        for i in range(0, max(0, size - 8), 4):
            try:
                a, b = struct.unpack_from("<II", elf, off + i)
            except struct.error:
                break
            if (a & 0x9F000000) != 0x90000000 or (b & 0xFF800000) != 0x91000000:
                continue
            if ((b >> 5) & 0x1F) != (b & 0x1F):
                continue
            imm = sx((((a >> 5) & 0x7FFFF) << 2) | ((a >> 29) & 0x3), 21) << 12
            tgt = ((addr + i) & ~0xFFF) + imm + ((b >> 10) & 0xFFF)
            hit = locate(tgt)
            if not hit or tgt in seen:
                continue
            seen.add(tgt)
            rel = tgt - hit[1]
            raw = elf[hit[2] + rel:hit[2] + rel + 32]
            if not raw.strip(b"\0") or all(0x20 <= c < 0x7F for c in raw):
                continue
            add("ELF", f"[ref] {where} {hit[0]}+0x{rel:x}: {raw.hex()}")
            hits += 1
            if hits >= REF_CAP:
                break
        if hits >= REF_CAP:
            break


def walk(zf, prefix, outdir, depth=0):
    for info in zf.infolist():
        n = info.filename
        where = f"{prefix}!{n}"
        if n.endswith(".obb"):
            continue
        if n.endswith(".apk") and depth < 2:
            try:
                inner = zipfile.ZipFile(io.BytesIO(zf.read(n)))
            except Exception:
                continue
            with inner:
                walk(inner, where, outdir, depth + 1)
            continue
        if info.file_size > FILE_CAP:
            add("ФАЙЛЫ", f"[skip] {where} {info.file_size}")
            continue
        try:
            d = zf.read(n)
        except Exception:
            continue
        check_pem(where, d, outdir)
        check_markers(where, d)
        check_keys(where, d)
        check_nsc(where, d)
        if n.endswith(".so"):
            check_elf(where, d)
        if any(n.endswith(x) for x in DUMP_NAMES):
            dump_file(outdir, where, d)


def main():
    src, outdir = sys.argv[1], sys.argv[2]
    with zipfile.ZipFile(src) as z:
        for info in z.infolist():
            add("ФАЙЛЫ", f"[top] {info.filename} {info.file_size} "
                         f"stored={info.compress_type == 0}")
        walk(z, "root", outdir)

    print("### СВОДКА")
    print(f"pem={stats['pem']} ed25519_der={stats['ed']} p256_der={stats['p256']} "
          f"old={stats['old']} nsc={stats['nsc']} hex64={stats['hex64']} "
          f"b64={stats['b64']} dumps={stats['dump']}")
    for section in ("PEM", "NSC", "МАРКЕРЫ", "КЛЮЧИ", "ELF", "ФАЙЛЫ"):
        print(f"\n### {section}")
        for line in sec.get(section, []):
            print(line)


main()
