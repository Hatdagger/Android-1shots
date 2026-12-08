"""Joins tools/smk/<NN>.txt (one file per book) into app/src/main/assets/bibles/smk.txt in Bible order."""
import os, sys, glob
here = os.path.dirname(os.path.abspath(__file__))
rows = []
for f in glob.glob(os.path.join(here, 'smk', '*.txt')):
    for line in open(f, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip():
            continue
        ref, text = line.split('\t', 1)
        b, c, v = map(int, ref.split())
        rows.append((b, c, v, text.strip()))
rows.sort()
seen = set()
for r in rows:
    k = r[:3]
    if k in seen:
        sys.exit('duplicate verse %s' % (k,))
    seen.add(k)
out = os.path.join(here, '..', 'app', 'src', 'main', 'assets', 'bibles', 'smk.txt')
with open(out, 'w', encoding='utf-8') as f:
    for b, c, v, t in rows:
        f.write('%d %d %d\t%s\n' % (b, c, v, t))
print(len(rows), 'verses')
