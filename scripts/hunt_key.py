#!/usr/bin/env python3
"""Ищет в libg.so 32-байтовые блобы, на которые ссылается код (ADRP+ADD)."""
import io
import re
import struct
import sys
import zipfile

MAX = 200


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
        out.append((elf[strtab + name:end].decode("latin-1", "replace"), flags, addr, offset, size))
    return out


def sx(v, bits):
    m = 1 << (bits - 1)
    return (v ^ m) - m


def hunt(elf):
    secs = sections(elf)
    if not secs:
        print("не ELF64 — пропуск")
        return
    text = [s for s in secs if s[1] & 0x4]
    data = [s for s in secs if s[1] & 0x2 and not s[1] & 0x4]
    if not text or not data:
        print("нет подходящих секций")
        return

    found = {}
    for nm, flags, addr, offset, size in text:
        for i in range(0, size - 8, 4):
            try:
                a, b = struct.unpack_from("<II", elf, offset + i)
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
            for dn, dflags, daddr, doff, dsize in data:
                if daddr <= tgt and tgt + 32 <= daddr + dsize:
                    found.setdefault((dn, tgt - daddr), tgt)
                    break

    if not found:
        print("ссылок на 32-байтовые блобы нет")
        return
    print(f"кандидатов: {len(found)}")
    for (dn, rel), tgt in list(found.items())[:MAX]:
        for dname, dflags, daddr, doff, dsize in data:
            if dname == dn:
                raw = elf[doff + rel:doff + rel + 32]
                if raw.strip(b"\0"):
                    print(f"[ref] {dn}+0x{rel:x}: {raw.hex()}")
                break


def main():
    with zipfile.ZipFile(sys.argv[1]) as x:
        for n in x.namelist():
            if not n.endswith(".apk"):
                continue
            with zipfile.ZipFile(io.BytesIO(x.read(n))) as a:
                for e in a.namelist():
                    if re.search(r"lib/arm64-v8a/libg\.so$", e):
                        print("== файл:", n, e)
                        hunt(a.read(e))
                        return
    print("libg.so не найден")


main()
