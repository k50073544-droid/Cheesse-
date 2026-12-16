const OLD = '5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047';
const NEW = File.readAllText('/data/local/tmp/pubkey.hex').trim();
const B = [];
for (let i = 0; i < 64; i += 2) B.push(parseInt(NEW.substr(i, 2), 16));
function go() {
  const m = Process.enumerateModules().find(x => /libg\.so/.test(x.name));
  if (!m) return setTimeout(go, 200);
  for (const r of Process.enumerateRanges('r--')) {
    Memory.scan(r.base, r.size, OLD, { onMatch(a) {
      Memory.protect(a, 32, 'rw-'); a.writeByteArray(B); console.log('patched ' + a);
    }});
  }
}
go();
