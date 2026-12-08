"""Turns the source Bible files into the app's assets/bibles/<id>.txt (one verse per line: "book chapter verse<TAB>text").

Sources (all public domain), downloaded into SRC first:
  KJV.json, ASV.json, YLT.json, BBE.json, Webster.json  from https://github.com/scrollmapper/bible_databases (formats/json)
  eng-web.usfx.xml, eng-bsb.usfx.xml, eng-darby.zefania.xml  from https://github.com/seven1m/open-bibles
Run: python3 convert.py OUTPUT_DIR
"""
import json, re, sys, os, xml.etree.ElementTree as ET
SRC='/tmp/dl'; OUT=sys.argv[1]; os.makedirs(OUT,exist_ok=True)
CODES="GEN EXO LEV NUM DEU JOS JDG RUT 1SA 2SA 1KI 2KI 1CH 2CH EZR NEH EST JOB PSA PRO ECC SNG ISA JER LAM EZK DAN HOS JOL AMO OBA JON MIC NAM HAB ZEP HAG ZEC MAL MAT MRK LUK JHN ACT ROM 1CO 2CO GAL EPH PHP COL 1TH 2TH 1TI 2TI TIT PHM HEB JAS 1PE 2PE 1JN 2JN 3JN JUD REV".split()
def clean(t, strip_brackets=False):
    t=t.replace('¶','').replace('﻿','')
    if strip_brackets: t=re.sub(r'[\[\]]','',t)
    t=re.sub(r'\s+',' ',t).strip()
    t=re.sub(r'\s+([,.;:!?])',r'\1',t)
    return t
def write(name, verses):
    verses.sort(key=lambda r:(r[0],r[1],r[2]))
    with open(os.path.join(OUT,name+'.txt'),'w',encoding='utf-8') as f:
        n=0
        for b,c,v,t in verses:
            if not t: continue
            f.write(f"{b} {c} {v}\t{t}\n"); n+=1
    print(name,n)
def from_scroll(t, name, sb=False):
    d=json.load(open(f'{SRC}/{t}.json'))
    out=[]
    for bi,bk in enumerate(d['books'][:66]):
        for c in bk['chapters']:
            for v in c['verses']:
                out.append((bi+1,c['chapter'],v['verse'],clean(v['text'],sb)))
    write(name,out)
SKIP={'f','x','fe','s','h','toc','id','rem','ide','periph','ms','mt','sts','cl','ca','va','vp','fig','table','imt','is','ip'}
def from_usfx(fn, name):
    root=ET.parse(f'{SRC}/{fn}').getroot()
    out=[]
    for book in root.iter('book'):
        code=book.get('id')
        if code not in CODES: continue
        bn=CODES.index(code)+1
        st={'c':0,'v':None,'buf':[]}
        def flush():
            if st['v'] is not None:
                out.append((bn,st['c'],st['v'],clean(''.join(st['buf']))))
            st['v']=None; st['buf']=[]
        def walk(el):
            tag=el.tag
            if tag=='c': flush(); st['c']=int(el.get('id'))
            elif tag=='v':
                flush(); vid=re.match(r'\d+',el.get('id')).group(); st['v']=int(vid)
            elif tag=='ve': flush()
            elif tag=='p' and el.get('sfm') in SKIP: pass
            elif tag in SKIP: pass
            else:
                if el.text and st['v'] is not None: st['buf'].append(el.text)
                for ch in el:
                    walk(ch)
                    if ch.tail and st['v'] is not None: st['buf'].append(ch.tail)
                return
            # skipped / marker element: still keep its tail via parent
        walk(book); flush()
    # merge duplicates (verse split by paragraphs w/o ve)
    m={}
    for b,c,v,t in out:
        k=(b,c,v); m[k]=(m[k]+' '+t).strip() if k in m else t
    write(name,[(k[0],k[1],k[2],clean(t)) for k,t in m.items()])
def from_zef(fn,name):
    root=ET.parse(f'{SRC}/{fn}').getroot(); out=[]
    for b in root.iter('BIBLEBOOK'):
        bn=int(b.get('bnumber'))
        if bn>66: continue
        for c in b.iter('CHAPTER'):
            for v in c.iter('VERS'):
                out.append((bn,int(c.get('cnumber')),int(v.get('vnumber')),clean(re.sub(r'[{}]','',''.join(v.itertext())))))
    write(name,out)
from_scroll('KJV','kjv',True)
from_scroll('ASV','asv',True)
from_scroll('YLT','ylt')
from_scroll('BBE','bbe')
from_scroll('Webster','webster',True)
from_usfx('eng-web.usfx.xml','web')
from_usfx('eng-bsb.usfx.xml','bsb')
from_zef('eng-darby.zefania.xml','darby')
