import json
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as z:
    for n in ("manifest.json", "info.json"):
        if n in z.namelist():
            try:
                d = json.loads(z.read(n))
            except Exception:
                continue
            print(n, d.get("package_name"), d.get("version_name"), d.get("version_code"))
