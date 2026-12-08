"""Builds assets/bibles/wlc.txt (Hebrew OT) and sblgnt.txt (Greek NT) in the app's format.

Sources, downloaded first:
  /tmp/src/wlc/<Book>.xml  Westminster Leningrad Codex (public domain) from
      https://github.com/openscriptures/morphhb (wlc/). Its <note>KJV:..</note> marks map
      Hebrew verse numbers to the KJV's, so rows line up with the English.
  /tmp/src/gnt/<Book>.txt  SBL Greek New Testament (CC BY 4.0, SBL and Logos Bible Software) from
      https://github.com/LogosBible/SBLGNT (data/sblgnt/text/).
Run: python3 -I convert_orig.py OUTPUT_DIR
"""
import os, re, sys, xml.etree.ElementTree as ET
OUT = sys.argv[1]
OT = "Gen Exod Lev Num Deut Josh Judg Ruth 1Sam 2Sam 1Kgs 2Kgs 1Chr 2Chr Ezra Neh Esth Job Ps Prov Eccl Song Isa Jer Lam Ezek Dan Hos Joel Amos Obad Jonah Mic Nah Hab Zeph Hag Zech Mal".split()
NT = "Matt Mark Luke John Acts Rom 1Cor 2Cor Gal Eph Phil Col 1Thess 2Thess 1Tim 2Tim Titus Phlm Heb Jas 1Pet 2Pet 1John 2John 3John Jude Rev".split()
NS = '{http://www.bibletechnologies.net/2003/OSIS/namespace}'

def verse_parts(v):
    """[(kjv_ref_or_None, text)] -- a KJV note inside a verse starts a new part."""
    parts = [[None, []]]
    def walk(e):
        tag = e.tag.replace(NS, '')
        if tag == 'note':
            if e.text and e.text.startswith('KJV:'):
                parts.append([ref(e.text[4:].split('!')[0]), []])
            return
        if tag == 'w':
            parts[-1][1].append(('w', ''.join(e.itertext()).replace('/', '')))
        elif tag == 'seg':
            if e.get('type') in ('x-maqqef', 'x-sof-pasuq', 'x-paseq'):
                parts[-1][1].append(('p', e.text or ''))
        else:
            for c in e: walk(c)
    for c in v: walk(c)
    out = []
    for k, toks in parts:
        s = ''
        for t, x in toks:
            if t == 'w' and s and not s.endswith('\u05be'):
                s += ' '
            elif t == 'p' and x == '\u05c0':
                s += ' '
            s += x
        if s.strip(): out.append((k, s.strip()))
    return out

def ref(osis):
    b, c, v = osis.split('.')
    return OT.index(b) + 1, int(c), int(v)

rows = {}
for bk in OT:
    root = ET.parse(f'/tmp/src/wlc/{bk}.xml').getroot()
    parts = []
    for v in root.iter(NS + 'verse'):
        own = ref(v.get('osisID'))
        parts += [(own, k, t) for k, t in verse_parts(v)]
    claimed = {k for _, k, _ in parts if k}
    pending = []
    for own, kjv, text in parts:
        target = kjv or (None if own in claimed else own)
        if target is None:          # e.g. a psalm title: join it to the next part
            pending.append(text); continue
        rows.setdefault(target, []).extend(pending + [text]); pending = []
    assert not pending, bk
with open(os.path.join(OUT, 'wlc.txt'), 'w', encoding='utf-8') as f:
    for k in sorted(rows):
        f.write('%d %d %d\t%s\n' % (k + (' '.join(rows[k]),)))
print('wlc', len(rows))

# SBLGNT verse numbers that differ from the KJV's: fold them into the KJV rows.
MOVE = {('3John', 1, 15): ('append', 64, 1, 14),   # KJV 3 John 1:14 holds both
        ('Rev', 12, 18): ('prepend', 66, 13, 1),   # "and he stood on the sand" opens KJV 13:1
        ('2Cor', 13, 13): ('to', 47, 13, 14)}      # SBL 13:12 is KJV 13:12-13; split below
gnt = {}
for i, bk in enumerate(NT):
    for line in open(f'/tmp/src/gnt/{bk}.txt', encoding='utf-8'):
        m = re.match(r'(\S+) (\d+):(\d+)\t(.*)', line)
        if not m: continue
        t = re.sub('[\u2e00-\u2e0f]', '', m.group(4))   # apparatus signs
        t = re.sub(r'(?<=\s)\d(?=\w)|^\d(?=\w)', '', t)   # stray variant-unit numbers (1 Cor 12:10, 2 Cor 7:12)
        t = re.sub(r'\s+', ' ', t).strip()
        c, v = int(m.group(2)), int(m.group(3))
        how = MOVE.get((bk, c, v))
        if how:
            k = how[1:]
            if how[0] == 'append': gnt[k] = gnt[k] + ' ' + t
            elif how[0] == 'prepend': gnt[k] = t + ' ' + gnt.get(k, '') if k in gnt else t
            else: gnt[k] = t
            continue
        k = (40 + i, c, v)
        if k in gnt and (bk, c, v) == ('Rev', 13, 1): gnt[k] = gnt[k] + ' ' + t
        else: gnt[k] = t
a, b = gnt[(47, 13, 12)].split('. ', 1)
gnt[(47, 13, 12)], gnt[(47, 13, 13)] = a + '.', b
with open(os.path.join(OUT, 'sblgnt.txt'), 'w', encoding='utf-8') as f:
    for k in sorted(gnt):
        f.write('%d %d %d\t%s\n' % (k + (gnt[k],)))
print('sblgnt', len(gnt))
