"""Packs the PC codecs, plugins and iPod bodies, and makes the exe's resource script.
Usage: pack.py <installed .rockbox> <skins folder> <icon.ico> <output folder> <strip command> <version>"""
import os, shutil, struct, subprocess, sys, zlib
src, skins, ico, out, strip, version = sys.argv[1:7]
CODE = ('.rock', '.codec', '.ovl')
files = [('skins/' + n, os.path.join(skins, n)) for n in sorted(os.listdir(skins))]
for top in ('codecs', 'rocks'):
    for d, dirs, names in os.walk(os.path.join(src, top)):
        dirs.sort()
        for n in sorted(names):
            p = os.path.join(d, n)
            files.append((os.path.relpath(p, src).replace(os.sep, '/'), p))
tmp = os.path.join(out, 'stripped')
shutil.rmtree(tmp, ignore_errors=True)
os.makedirs(tmp)
code = []
for i, (name, p) in enumerate(files):
    if name.endswith(CODE):
        t = os.path.join(tmp, str(i))
        shutil.copy(p, t)
        code.append(t)
        files[i] = (name, t)
subprocess.check_call([strip, '-s', *code])
raw = bytearray()
for name, p in files:
    data = open(p, 'rb').read()
    n = name.encode()
    raw += struct.pack('<II', len(n), len(data)) + n + data
raw = bytes(raw)
with open(os.path.join(out, 'payload.bin'), 'wb') as f:
    f.write(struct.pack('<II', len(raw), zlib.crc32(raw)) + zlib.compress(raw, 9))
v = version.replace('.', ',') + ',0,0'
with open(os.path.join(out, 'rockboxpc.rc'), 'w') as f:
    f.write(f'''1 ICON "{ico}"
100 RCDATA "{out}/payload.bin"
1 VERSIONINFO
FILEVERSION {v}
PRODUCTVERSION {v}
BEGIN
 BLOCK "StringFileInfo"
 BEGIN
  BLOCK "040904B0"
  BEGIN
   VALUE "FileDescription", "RockboxPC, plays an iPod with Rockbox on a PC"
   VALUE "ProductName", "RockboxPC"
   VALUE "FileVersion", "{version}"
   VALUE "ProductVersion", "{version}"
   VALUE "LegalCopyright", "Rockbox contributors, GPL v2 or later"
  END
 END
 BLOCK "VarFileInfo"
 BEGIN
  VALUE "Translation", 0x409, 1200
 END
END
''')
print(len(files), 'files,', len(raw) >> 20, 'MB unpacked')
