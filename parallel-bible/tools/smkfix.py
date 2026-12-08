"""Replaces SMK verses. Input lines on stdin: 'book chapter verse<TAB>new text'."""
import sys, os
here = os.path.dirname(os.path.abspath(__file__))
fixes = {}
for line in sys.stdin:
    if line.strip():
        k, t = line.rstrip('\n').split('\t', 1); fixes[k] = t
byfile = {}
for k in fixes: byfile.setdefault(k.split()[0], []).append(k)
for b, ks in byfile.items():
    p = os.path.join(here, 'smk', '%s.txt' % b)
    lines = open(p, encoding='utf-8').read().split('\n')
    done = set()
    for i, l in enumerate(lines):
        k = l.split('\t', 1)[0]
        if k in fixes: lines[i] = k + '\t' + fixes[k]; done.add(k)
    missing = set(ks) - done
    if missing: sys.exit('not found: %s' % sorted(missing))
    open(p, 'w', encoding='utf-8').write('\n'.join(lines))
    print(b, len(done), 'fixed')
