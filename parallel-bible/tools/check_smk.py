"""Lists KJV New Testament verses that tools/smk/ doesn't have yet (and any extra ones)."""
import os, glob
here = os.path.dirname(os.path.abspath(__file__))
kjv = set()
for line in open(os.path.join(here, '..', 'app', 'src', 'main', 'assets', 'bibles', 'kjv.txt'), encoding='utf-8'):
    b, c, v = map(int, line.split('\t', 1)[0].split())
    if b >= 40:
        kjv.add((b, c, v))
have = set()
for f in glob.glob(os.path.join(here, 'smk', '*.txt')):
    for line in open(f, encoding='utf-8'):
        if line.strip():
            have.add(tuple(map(int, line.split('\t', 1)[0].split())))
missing = sorted(kjv - have)
print('have', len(have & kjv), 'of', len(kjv), '; extra', sorted(have - kjv)[:20])
print('missing (first 30):', missing[:30])
