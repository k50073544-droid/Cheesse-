#!/usr/bin/env python3
"""Полная разведка билда за один прогон: всё, что может понадобиться.

    recon.py <вход> <каталог-дампов>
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
LINES_CAP = 6000
REF_CAP = 600

ED = bytes.fromhex("302a300506032b6570032100")
P256 = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")
RSA = bytes.fromhex("30820122300d06092a864886f70d01010105000382010f00")

B64RUN = re.compile(rb"[A-Za-z0-9+/]{24,4096}={0,2}")
B64STRICT = re.compile(rb"[A-Za-z0-9+/]{40,4096}={0,2}")
OKPIN = re.compile(rb"(?:sha256|sha1)/[A-Za-z0-9+/]{27,86}={0,2}")
BEG = re.compile(rb"-----BEGIN ([A-Z ]{2,30})-----")
END = re.compile(rb"-----END ([A-Z ]{2,30})-----")
HEX = re.compile(rb"(?<![0-9a-fA-F])[0-9a-fA-F]{64,256}(?![0-9a-fA-F])")
MARK = re.compile(
    rb"(?<![A-Za-z0-9_])(ed25519|Ed25519|ED25519|curve25519|Curve25519|X25519"
    rb"|spki|SPKI|PUBLIC KEY|pinning|pin-set|pin digest|sha256/|sha1/"
    rb"|x509|X509|certificate|Certificate|ssl_pin|tls|TLS|MII)")

DUMP_ALWAYS = (".so", "classes.dex", "classes2.dex", "classes3.dex")
DUMP_NAMES = ("network_security_config.xml", "AndroidManifest.xml",
              "manifest.json", "info.json")

stats = {k: 0 for k in ("spki", "p256", "rsa", "cert", "raw32", "okpin",
                        "pem", "hex", "mark", "ref", "dump")}
sec = {}
lines = 0


def add(s, line):
    global lines
    if lines >= LINES_CAP:
        return
    sec.setdefault(s, []).append(line)
    lines += 1


def asc(b):
    return "".join(chr(c) if 0x20 <= c < 0x7F else "." for c in b)


def ctx(d, i, j, w=64):
    return d[max(0, i - w):j + w]


def save(outdir, name, d):
    os.makedirs(outdir, exist_ok=True)
    with open(os.path.join(outdir, name), "wb") as f:
        f.write(d)
    stats["dump"] += 1


def classify(where, m, der, d, outdir):
    if der[:12] == ED and len(der) == 44:
        stats["spki"] += 1
        add("SPKI", f"[spki-ed25519 #{stats['spki']}] {where} @{m.start()} b64={len(m.group())}")
        add("SPKI", "  key: " + der[12:].hex())
    elif der[:19] == P256 and len(der) == 91:
        stats["p256"] += 1
        add("SPKI", f"[spki-p256 #{stats['p256']}] {where} @{m.start()} b64={len(m.group())}")
        add("SPKI", "  key: " + der[19:].hex())
    elif der[:len(RSA)] == RSA:
        stats["rsa"] += 1
        add("SPKI", f"[spki-rsa #{stats['rsa']}] {where} @{m.start()} der={len(der)}")
    elif der[:2] == b"\x30\x82" and 200 <= len(der) <= 6000:
        stats["cert"] += 1
        add("SPKI", f"[cert-der #{stats['cert']}] {where} @{m.start()} der={len(der)} "
                    f"sha256={hashlib.sha256(der).hexdigest()}")
        add("SPKI", "  текст: " + asc(der[36:260]))
    elif len(der) == 32 and der.strip(b"\0"):
        stats["raw32"] += 1
        add("SPKI", f"[raw32 #{stats['raw32']}] {where} @{m.start()} b64={len(m.group())}")
        add("SPKI", "  key: " + der.hex())
    else:
        return False
    add("SPKI", "  hex: " + ctx(d, m.start(), m.end()).hex())
    add("SPKI", "  txt: " + asc(ctx(d, m.start(), m.end())))
    save(outdir, f"cand{stats['spki'] + stats['p256'] + stats['cert'] + stats['raw32']}.bin",
         ctx(d, m.start(), m.end(), 512))
    return True


def check(where, d, outdir, deep):
    rx = B64RUN if deep else B64STRICT
    for m in rx.finditer(d):
        run = m.group()
        der = b""
        for pad in range(3):
            try:
                der = base64.b64decode(run + b"=" * pad, validate=True)
            except Exception:
                continue
            break
        if der:
            classify(where, m, der, d, outdir)

    for m in OKPIN.finditer(d):
        stats["okpin"] += 1
        add("OKHTTP", f"[pin] {where} @{m.start()}: {m.group().decode('latin-1')}")
        add("OKHTTP", "  txt: " + asc(ctx(d, m.start(), m.end())))

    for label, rx2 in (("begin", BEG), ("end", END)):
        for m in rx2.finditer(d):
            stats["pem"] += 1
            add("PEM", f"[{label}] {where} @{m.start()} {m.group().decode()}")
            add("PEM", "  hex: " + ctx(d, m.start(), m.end()).hex())
            add("PEM", "  txt: " + asc(ctx(d, m.start(), m.end())))

    if deep:
        for m in MARK.finditer(d):
            stats["mark"] += 1
            if stats["mark"] > 400:
                break
            add("СТРОКИ", f"[{m.group().decode('latin-1')}] {where} @{m.start()}")
            add("СТРОКИ", "  txt: " + asc(ctx(d, m.start(), m.end(), 48)))
        for m in HEX.finditer(d):
            stats["hex"] += 1
            if stats["hex"] > 200:
                break
            add("HEX", f"[hex{len(m.group())}] {where} @{m.start()}: {m.group().decode()[:160]}")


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
    add("ELF", f"[sec] {where}: " + ", ".join(f"{nm}:{s}" for nm, f, a, o, s in secs))
    text = [s for s in secs if s[1] & 0x4]
    data = [s for s in secs if s[1] & 0x2 and not s[1] & 0x4]
    if not text or not data:
        return
    spans = sorted((a, a + s, dn, do) for dn, f, a, o, s in data for do in [o])
    starts = [s[0] for s in spans]

    def locate(t):
        lo, hi = 0, len(starts) - 1
        i = -1
        while lo <= hi:
            mid = (lo + hi) // 2
            if starts[mid] <= t:
                i, lo = mid, mid + 1
            else:
                hi = mid - 1
        if i < 0:
            return None
        a, b, dn, do = spans[i]
        return (dn, a, do) if t + 32 <= b else None

    seen = set()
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
            stats["ref"] += 1
            if stats["ref"] > REF_CAP:
                return
            add("ELF", f"[ref] {where} {hit[0]}+0x{rel:x}: {raw.hex()}")


def walk(zf, prefix, outdir, depth=0):
    for info in zf.infolist():
        n = info.filename
        where = f"{prefix}!{n}"
        if n.endswith(".obb"):
            add("ФАЙЛЫ", f"[obb] {where} {info.file_size}")
            continue
        if n.endswith(".apk") and depth < 2:
            try:
                inner = zipfile.ZipFile(io.BytesIO(zf.read(n)))
            except Exception:
                continue
            with inner:
                walk(inner, where, outdir, depth + 1)
            continue
        add("ФАЙЛЫ", f"{where} size={info.file_size} "
                     f"stored={info.compress_type == 0} crc={info.CRC:08x}")
        if info.file_size > FILE_CAP:
            continue
        try:
            d = zf.read(n)
        except Exception:
            continue
        low = n.lower()
        deep = low.endswith((".so", ".dex", ".json", ".xml", ".txt", ".dat", ".sc", ".bin"))
        check(where, d, outdir, deep)
        if low.endswith(".so"):
            check_elf(where, d)
        if low.endswith(DUMP_ALWAYS) or n.endswith(DUMP_NAMES) \
                or low.startswith(("res/xml/", "assets/")) and info.file_size < 300_000:
            save(outdir, where.replace("root!", "").replace("!", "__")
                 .replace("/", "_"), d)


def main():
    src, outdir = sys.argv[1], sys.argv[2]
    with zipfile.ZipFile(src) as z:
        walk(z, "root", outdir)

    print("### СВОДКА")
    print(" ".join(f"{k}={v}" for k, v in stats.items()))
    print("\n### ПОДСКАЗКИ")
    print("spki>0 — пиннинг по ed25519, правим base64 в libapp.so")
    print("okpin>0 — пиннинг OkHttp, правим dex")
    print("cert>0 — пиннится сертификат, нужен свой той же длины")
    for s in ("SPKI", "OKHTTP", "PEM", "СТРОКИ", "HEX", "ELF", "ФАЙЛЫ"):
        print(f"\n### {s}")
        for line in sec.get(s, []):
            print(line)


main()
