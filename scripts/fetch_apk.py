#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Надёжное скачивание XAPK/APK с APKPure.

d.apkpure.com отдаёт 403 обычному curl (Cloudflare + отпечаток TLS),
поэтому качаем через curl_cffi с браузерным отпечатком, перебираем
зеркала и проверяем, что пришёл настоящий zip.

    python3 scripts/fetch_apk.py "<ссылка|имя.пакета>" <куда-сохранить>
"""

import os
import re
import sys
import time

UA = ("Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")

HEADERS = {
    "User-Agent": UA,
    "Accept": "*/*",
    "Accept-Language": "en-US,en;q=0.9",
    "Referer": "https://apkpure.com/",
    "Sec-Fetch-Dest": "empty",
    "Sec-Fetch-Mode": "cors",
    "Sec-Fetch-Site": "same-site",
}

API_HEADERS = {
    "User-Agent": "APKPure/3.20.14 (Aegon)",
    "x-cv": "2",
    "x-sv": "31",
    "x-abis": "arm64-v8a,armeabi-v7a,armeabi",
    "x-gp": "1",
    "Accept": "application/json",
}

HOSTS = ("d.apkpure.net", "d.apkpure.com")
IMPERSONATE = ("chrome124", "chrome120", "chrome110", "safari17_0", None)
MIN_BYTES = 512 * 1024


def get(url, **kw):
    """GET с браузерным отпечатком, если есть curl_cffi."""
    imp = kw.pop("imp", "chrome124")
    if imp is not None:
        try:
            from curl_cffi import requests as creq
            return creq.get(url, impersonate=imp, **kw)
        except ImportError:
            pass
        except Exception:
            pass
    import requests
    return requests.get(url, **kw)


def package_of(url):
    m = re.search(r"/(?:XAPK|APK)/([A-Za-z0-9_.]+)", url, re.I)
    if m:
        return m.group(1)
    m = re.search(r"[?&]package_name=([A-Za-z0-9_.]+)", url)
    return m.group(1) if m else None


def from_api(pkg):
    """Спросить у API прямые ссылки (может не ответить — не критично)."""
    url = ("https://api.pureapk.com/m/v3/cms/app_version"
           f"?hl=en-US&package_name={pkg}")
    try:
        r = get(url, headers=API_HEADERS, timeout=60)
        if r.status_code != 200:
            return []
        found = re.findall(r'https://d\.apkpure\.\w+/b/[^"\\\s,]+', r.text)
        try:
            for v in (r.json().get("data") or {}).get("versions") or []:
                if v.get("download_url"):
                    found.insert(0, v["download_url"])
        except Exception:
            pass
        return found
    except Exception:
        return []


def candidates(arg):
    arg = arg.strip()
    if "://" not in arg:
        out = [f"https://{h}/b/XAPK/{arg}?version=latest" for h in HOSTS]
        out += [f"https://{h}/b/APK/{arg}?version=latest" for h in HOSTS]
        return out
    out = [arg]
    m = re.match(r"https?://([^/]+)(/.*)$", arg)
    if m:
        host, path = m.group(1), m.group(2)
        out += ["https://" + h + path for h in HOSTS if h != host]
    pkg = package_of(arg)
    if pkg:
        out += from_api(pkg)
    return out


def download(url, dest, imp):
    part = dest + ".part"
    r = get(url, headers=HEADERS, timeout=300, stream=True,
            allow_redirects=True, imp=imp)
    try:
        if r.status_code != 200:
            raise RuntimeError(f"HTTP {r.status_code}")
        size = 0
        with open(part, "wb") as f:
            for chunk in r.iter_content(1 << 16):
                if chunk:
                    f.write(chunk)
                    size += len(chunk)
        if size < MIN_BYTES:
            raise RuntimeError(f"подозрительно мало: {size} байт")
        with open(part, "rb") as f:
            if f.read(2) != b"PK":
                raise RuntimeError("пришёл не zip")
        os.replace(part, dest)
        return size
    finally:
        try:
            r.close()
        except Exception:
            pass
        if os.path.exists(part):
            os.remove(part)


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    dest = sys.argv[2]
    os.makedirs(os.path.dirname(dest) or ".", exist_ok=True)

    for url in candidates(sys.argv[1]):
        for imp in IMPERSONATE:
            for attempt in (1, 2):
                print("->", url, f"[{imp or 'plain'}] попытка {attempt}", flush=True)
                try:
                    size = download(url, dest, imp)
                except Exception as e:
                    print("   ", e, flush=True)
                    time.sleep(2 * attempt)
                    continue
                print(f"   готово: {size} байт -> {dest}", flush=True)
                return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
