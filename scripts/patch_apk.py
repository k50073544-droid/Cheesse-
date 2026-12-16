import sys, zipfile, os

OLD = bytes.fromhex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")
NEW = bytes.fromhex(sys.argv[1])
src, base = sys.argv[2], sys.argv[3]


def patch(b):
    return b.replace(OLD, NEW), b.count(OLD)


zin = zipfile.ZipFile(src)
names = zin.namelist()
bundle = any(n.endswith(".apk") for n in names)
total = 0

if bundle:
    outdir = base + ".x"
    for n in names:
        data = zin.read(n)
        if n.endswith(".apk"):
            data, k = patch(data)
            total += k
        p = os.path.join(outdir, n)
        os.makedirs(os.path.dirname(p) or outdir, exist_ok=True)
        with open(p, "wb") as f:
            f.write(data)
else:
    data, total = patch(open(src, "rb").read())
    with open(base + ".apk", "wb") as f:
        f.write(data)

print("patched", total)
sys.exit(0 if total else 1)
