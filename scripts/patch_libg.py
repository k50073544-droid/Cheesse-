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

EXPECT = bytes.fromhex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")
MARK = bytes.fromhex("1AD5000000000000")
OBF = 128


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


def patch_bytes(data, key, expect=EXPECT):
    """Патч в памяти. Возвращает (новые байты, число замен)."""
    d = bytearray(data)
    new = obf(key)
    hit = 0
    for off in blocks(bytes(d)):
        d[off:off + OBF] = new
        hit += 1
    if expect:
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
    for _ in range(300):
        k = os.urandom(32)
        assert deobf(obf(k)) == k
    v59 = bytes.fromhex(
        "47FF1E97C3C79C5B26AACF464EC7034B4CE4FFAD21BA29F25D0C7C65BE244E7E32E0BA1D6C65F067"
        "9C9C48E155BA02D577FED286D314E70206770663DE9773ACDCE07397161506779753E7141054D2FE67"
        "C002BA40EC489CAF52F06555A7BAE013FD4E240AA67C0CFBAF29BA1DE8FFE4885703C74EB4CFAABA34"
        "9CC73AFA1EFF")
    k = deobf(v59)
    assert deobf(obf(k)) == k
    print("roundtrip 300/300 ок")
    print("ключ из примера:", k.hex())
    print("ожидался:", EXPECT.hex(), "| совпало" if k == EXPECT else "| НЕ совпало")
    return 0


def main():
    a = sys.argv[1:]
    if a[:1] == ["--selftest"]:
        return selftest()
    if a[:1] == ["--scan"] and len(a) == 2:
        return scan(a[1])
    if a[:1] == ["--patch"] and len(a) >= 3:
        exp = None
        if "--expect" in a:
            exp = bytes.fromhex(a[a.index("--expect") + 1])
        return patch(bytes.fromhex(a[1]), a[2], exp)
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
