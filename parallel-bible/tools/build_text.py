"""Joins tools/<id>/<NN>.txt (one file per book) into app/src/main/assets/bibles/<id>.txt and reports coverage.
Run: python3 -I tools/build_text.py clt"""
import os, sys, glob
here = os.path.dirname(os.path.abspath(__file__))
tid = sys.argv[1]
assets = os.path.join(here, '..', 'app', 'src', 'main', 'assets', 'bibles')
rows, seen = [], set()
for f in glob.glob(os.path.join(here, tid, '[0-9]*.txt')):
    for line in open(f, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip(): continue
        ref, text = line.split('\t', 1)
        k = tuple(map(int, ref.split()))
        if k in seen: sys.exit('duplicate verse %s' % (k,))
        seen.add(k); rows.append(k + (text.strip(),))
rows.sort()
with open(os.path.join(assets, tid + '.txt'), 'w', encoding='utf-8') as f:
    for b, c, v, t in rows: f.write('%d %d %d\t%s\n' % (b, c, v, t))
src = set()
for name in ('wlc', 'sblgnt'):
    for line in open(os.path.join(assets, name + '.txt'), encoding='utf-8'):
        src.add(tuple(map(int, line.split('\t', 1)[0].split())))
books = {k[0] for k in seen}
want = {k for k in src if k[0] in books}
print(len(rows), 'verses; missing in started books:', sorted(want - seen)[:20], 'not in source:', sorted(seen - src)[:20])
