#!/usr/bin/env python3
"""Поиск кандидатов на 32-байтовый ключ пиннинга во всех .so.

Печатает маркеры (ed25519, pin, spki…), ADRP+ADD-ссылки на 32-байтовые блобы,
ссылки из R_AARCH64_RELATIVE и сводку по секциям.
"""
import bisect
import io
import re
import struct
import sys
import zipfile

MAX = 240
BIG = 150 * 1024 * 1024

MARKERS = (b"ed25519", b"Ed25519", b"ED25519", b"curve25519", b"Curve25519",
           b"spki", b"SPKI", b"PUBLIC KEY", b"-----BEGIN", b"pin-sha256",
           b"sha256/", b"certificate", b"Certificate", b"x509", b"X509",
           b"ssl_pin", b"pinning")

lines = 0


def say(s):
    global lines
    if lines >= MAX:
        return False
    print(s)
    lines += 1
    return True


def sections(elf):
    if elf[:4] != b"\x7fELF" or elf[4] != 2:
        return []
    shoff, = struct.unpack_from("<Q", elf, 0x28)
    shentsize, shnum, shstrndx = struct.unpack_from("<HHH", elf, 0x3A)
    if not shoff or not shnum or shnum > 4096:
        return []
    hdrs = []
    for i in range(shnum):
        try:
            v = struct.unpack_from("<IIQQQQ", elf, shoff + i * shentsize)
        except struct.error:
            break
        hdrs.append(v)
    if shstrndx >= len(hdrs):
        return []
    strtab = hdrs[shstrndx][4]
    out = []
    for name, stype, flags, addr, offset, size in hdrs:
        end = elf.find(b"\0", strtab + name)
        nm = elf[strtab + name:end].decode("latin-1", "replace")
        out.append((nm, flags, addr, offset, size))
    return out


def sx(v, bits):
    m = 1 << (bits - 1)
    return (v ^ m) - m


def dump(elf, label, dname, daddr, doff, tgt):
    rel = tgt - daddr
    raw = elf[doff + rel:doff + rel + 32]
    if not raw.strip(b"\0"):
        return
    say(f"[{label}] {dname}+0x{rel:x}: {raw.hex()}")
    say("    ctx: " + elf[doff + max(0, rel - 16):doff + rel + 48].hex())


def hunt(elf, tag):
    secs = sections(elf)
    if not secs:
        say(f"{tag}: не ELF64")
        return
    say(f"== {tag}: " + ", ".join(
        f"{nm}({s})" for nm, f, a, o, s in secs
        if nm.startswith((".text", ".rodata", ".data", ".rela"))))

    for m in re.finditer(rb"[\x20-\x7e]{4,}", elf):
        s = m.group()
        if any(k in s for k in MARKERS):
            if not say(f"[str] {tag} @{m.start()}: {s[:80].decode('latin-1')}"):
                return
            if not say("    ctx: " + elf[max(0, m.start() - 24):m.end() + 48].hex()):
                return

    text = [s for s in secs if s[1] & 0x4]
    data = [s for s in secs if s[1] & 0x2 and not s[1] & 0x4]
    if not data:
        say(f"{tag}: нет data-секций")
        return

    ranges = sorted((a, a + s, dn, do) for dn, f, a, o, s in data
                    for do in [o])
    starts = [r[0] for r in ranges]

    def locate(tgt):
        i = bisect.bisect_right(starts, tgt) - 1
        if i < 0:
            return None
        a, b, dn, do = ranges[i]
        return (dn, a, do) if tgt + 32 <= b else None

    seen = set()
    for nm, flags, addr, off, size in text:
        for i in range(0, max(0, size - 8), 4):
            try:
                a, b = struct.unpack_from("<II", elf, off + i)
            except struct.error:
                break
            if (a & 0x9F000000) != 0x90000000:
                continue
            if (b & 0xFF800000) != 0x91000000:
                continue
            if ((b >> 5) & 0x1F) != (b & 0x1F):
                continue
            pc = addr + i
            imm = sx((((a >> 5) & 0x7FFFF) << 2) | ((a >> 29) & 0x3), 21) << 12
            tgt = (pc & ~0xFFF) + imm + ((b >> 10) & 0xFFF)
            hit = locate(tgt)
            if not hit or tgt in seen:
                continue
            seen.add(tgt)
            dump(elf, "ref", hit[0], hit[1], hit[2], tgt)

    n = 0
    for nm, flags, addr, off, size in secs:
        if nm not in (".rela.dyn", ".rela.plt"):
            continue
        for i in range(0, max(0, size - 23), 24):
            try:
                r_off, r_info, r_add = struct.unpack_from("<QQq", elf, off + i)
            except struct.error:
                break
            if (r_info & 0xFFFFFFFF) != 1027:
                continue
            hit = locate(r_add)
            if not hit or r_add in seen:
                continue
            seen.add(r_add)
            n += 1
            if n > 40:
                break
            dump(elf, "rel", hit[0], hit[1], hit[2], r_add)


def main():
    path = sys.argv[1]
    any_so = False
    with zipfile.ZipFile(path) as x:
        for n in x.namelist():
            if not n.endswith(".apk"):
                continue
            try:
                inner = zipfile.ZipFile(io.BytesIO(x.read(n)))
            except Exception:
                continue
            for e in inner.namelist():
                if not re.search(r"lib/[^/]+/[^/]+\.so$", e):
                    continue
                any_so = True
                try:
                    if inner.getinfo(e).file_size > BIG:
                        say(f"== {n}!{e}: слишком большой, пропуск")
                        continue
                    elf = inner.read(e)
                except Exception:
                    continue
                hunt(elf, f"{n}!{e}")
                if lines >= MAX:
                    print("... обрезано")
                    return
    if not any_so:
        say("ни одного .so не найдено")


main()
