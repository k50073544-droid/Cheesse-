#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Патч серверного ключа в libg.so.

Ключ лежит обфусцированным блоком 128 байт, сразу за блоком маркер
1A D5 00 00 00 00 00 00. Деобфускация обратима:
    A=obf[2i], B=obf[2i+1], D=obf[63-2i], E=obf[63-i]
    v = (B ^ D) | (D ^ A); key = rol16(v, 11-(i&7)) ^ E
При A=D получается v = B ^ D, поэтому обфускация строится напрямую.

    patch_libg.py --scan     <libg.so>
    patch_libg.py --patch    <ключ 64hex> <libg.so> [--expect <hex>]
    patch_libg.py --selftest
"""
import os
import re
import sys

# Встроенный ключ игры: нужен только как метка для --scan и как запасной
# вариант поиска. В CI перебивается GAMEKEY, найденным из самого APK.
EXPECT_HEX = "e05fd00bf3adc01ffc700c092008341cf12800c7e319a5f589a3b00ebf11a800"
MARK = bytes.fromhex("1AD5000000000000")
OBF = 128


def hex32(s):
    """64 hex -> 32 байта. Терпит мусор и нечётную длину."""
    s = re.sub(r"[^0-9a-fA-F]", "", s or "")
    if len(s) % 2:
        s += "0"
    if len(s) != 64:
        raise ValueError(f"нужно 64 hex, пришло {len(s)}: {s}")
    return bytes.fromhex(s)


EXPECT = hex32(EXPECT_HEX)


def rol16(v, s):
    return ((v << s) | (v >> (16 - s))) & 0xFFFF


def ror16(v, s):
    return ((v >> s) | (v << (16 - s))) & 0xFFFF


def deobf(blob):
    w = [blob[2 * i] | (blob[2 * i + 1] << 8) for i in range(64)]
    out = bytearray(32)
    for i in range(16):
        v16 = w[63 - 2 * i]
        v17 = ((w[2 * i + 1] ^ v16) | (v16 ^ w[2 * i])) & 0xFFFF
        c = rol16(v17, 11 - (i & 7)) ^ w[63 - i]
        out[2 * i] = c & 0xFF
        out[2 * i + 1] = (c >> 8) & 0xFF
    return bytes(out)


def obf(key, rnd=os.urandom):
    if len(key) != 32:
        raise ValueError("ключ должен быть 32 байта")
    w = [0] * 64
    e = [int.from_bytes(rnd(2), "little") for _ in range(16)]
    for i in range(16):
        w[63 - i] = e[i]
    d = [e[2 * i] for i in range(8)] + [int.from_bytes(rnd(2), "little") for _ in range(8)]
    for i in range(16):
        w[63 - 2 * i] = d[i]
    for i in range(16):
        c = key[2 * i] | (key[2 * i + 1] << 8)
        w[2 * i] = d[i]
        w[2 * i + 1] = ror16(c ^ e[i], 11 - (i & 7)) ^ d[i]
    w[32] = 0
    return bytes(b for x in w for b in (x & 0xFF, x >> 8))


def blocks(d):
    out, i = [], 0
    while True:
        i = d.find(MARK, i)
        if i < 0:
            return out
        if i >= OBF:
            out.append(i - OBF)
        i += 1


def check_version(data, expect=EXPECT):
    """True, если разметка совпадает с проверенной: ключ нашёлся либо
    открытым текстом, либо в блоке на ожидаемом месте. Иначе патчить
    вслепую опасно — на новой версии смещения могут быть другими."""
    if not expect:
        return True
    if expect in data:
        return True
    for off in blocks(data):
        if deobf(data[off:off + OBF]) == expect:
            return True
    return False


def patch_bytes(data, key, expect=EXPECT):
    """Патч в памяти. Возвращает (новые байты, число замен)."""
    d = bytearray(data)
    new = obf(key)
    hit = 0
    for off in blocks(bytes(d)):
        d[off:off + OBF] = new
        hit += 1
    if expect and len(expect) == 32:
        for m in re.finditer(re.escape(expect), bytes(d)):
            d[m.start():m.start() + 32] = key
            hit += 1
    return bytes(d), hit


def scan(path):
    d = open(path, "rb").read()
    print(f"файл: {path} ({len(d)} байт)")
    for m in re.finditer(re.escape(EXPECT), d):
        print(f"PLAIN {EXPECT.hex()} @{m.start()}")
    bs = blocks(d)
    if not bs:
        print("маркер не найден")
        return 1
    for off in bs:
        k = deobf(d[off:off + OBF])
        print(f"KEY {k.hex()} @{off}" + (" MATCH" if k == EXPECT else ""))
    return 0


def patch(key, path, expect=EXPECT):
    src = open(path, "rb").read()
    out, hit = patch_bytes(src, key, expect)
    if not hit:
        print("нечего патчить")
        return 3
    for off in blocks(out):
        if deobf(out[off:off + OBF]) != key:
            print(f"самопроверка провалена @{off}")
            return 4
    open(path, "wb").write(out)
    print(f"замен: {hit}, самопроверка пройдена")
    return 0


def selftest():
    assert len(EXPECT) == 32, f"EXPECT {len(EXPECT)} байт"
    for _ in range(300):
        k = os.urandom(32)
        assert deobf(obf(k)) == k
        assert deobf(obf(k)) != k + b"\0"
    k = os.urandom(32)
    assert check_version(obf(k) + MARK, k)
    assert not check_version(obf(k) + MARK, EXPECT)
    assert check_version(k + MARK, k)
    print("roundtrip 300/300 ок, guard ок")
    print("EXPECT:", EXPECT.hex(), f"({len(EXPECT)} байт)")
    return 0


def main():
    a = sys.argv[1:]
    if a[:1] == ["--selftest"]:
        return selftest()
    if a[:1] == ["--scan"] and len(a) == 2:
        return scan(a[1])
    if a[:1] == ["--patch"] and len(a) >= 3:
        exp = EXPECT
        if "--expect" in a:
            exp = hex32(a[a.index("--expect") + 1])
        return patch(hex32(a[1]), a[2], exp)
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
