#!/usr/bin/env python3
"""Build the optional, separately licensed DBnary visual-sense overlay offline."""
import argparse
import bz2
import collections
import gzip
import hashlib
import json
import re
import runpy
import unicodedata
from pathlib import Path
from urllib.parse import unquote

parser = argparse.ArgumentParser()
for name in ("vocab", "dbnary", "hebrew", "spanish", "base-packs", "reviewed", "output"):
    parser.add_argument(f"--{name}", type=Path, required=True)
args = parser.parse_args()

L={'heb':'he','spa':'es'}
original={l:gzip.decompress((args.base_packs/f'{l}.tsv.gz').read_bytes()) for l in ('he','es')}
old={l:dict(row.split('\t') for row in raw.decode('utf-8').splitlines()) for l,raw in original.items()}
oldBytes=sum(map(len,original.values()))
env=runpy.run_path(str(Path(__file__).with_name('build-expert-prompt-lexicon.py')))
vr,hr,sr=(args.vocab.read_bytes(),args.hebrew.read_bytes(),args.spanish.read_bytes())
def check(raw, expect):
    if hashlib.sha256(raw).hexdigest() != expect:
        raise ValueError("Unexpected pinned input digest")
check(vr,'a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178');check(hr,'fe200c988b381920bf14da5ed86c98768971b22fc53785747b1729f192c7aa88');check(sr,'257534ae13b3c44efe295cac8a99480df9e276d73ab9883fef9941064b6a97d3')
V={k:n for k,n in json.loads(vr).items() if n>=3}
head=re.compile(rb'^eng:([^\s;,]+)')
source=re.compile(rb'dbnary:isTranslationOf\s+eng:([^\s;,]+)')
glossref=re.compile(rb'dbnary:gloss\s+eng:([^\s;,]+)')
lang=re.compile(rb'dbnary:targetLanguage\s+lexvo:(heb|spa)')
form=re.compile(rb'dbnary:writtenForm\s+("(?:[^"\\]|\\.)*")@(?:he|es)')
glossvalue=re.compile(rb'rdf:value\s+("(?:[^"\\]|\\.)*")')
BAN=re.compile(r'\b(?:figurative|metaphorical|slang|idiom|surname|acronym|abbreviation|belief|computer|software|mathematics|finance|financial|legal|idiomatic|symbolic|heraldry|person who|term of abuse)\b',re.I)
CATEGORIES={
 'color': r'\b(?:colou?r|hue|pigment|shade of)\b',
 'botany':r'\b(?:tree|shrub|flowering plant|herbaceous plant|species of plant|plant of the|genus of plants|tropical fruit|edible fruit|fruit of the|species of flower|species of fungus|mushroom)\b',
 'animal':r'\b(?:mammal|bird|insect|reptile|amphibian|crustacean|species of fish|marine fish|species of animal|domesticated animal|species of shellfish|breed of dog|breed of horse|species of spider)\b',
 'material':r'\b(?:mineral|gemstone|precious stone|alloy|metal|fabric|cloth|textile|wood from|hardwood|softwood|ceramic)\b',
 'physical-object':r'\b(?:vessel|container|tool|hand tool|handheld instrument|musical instrument|garment|footwear|part of a vehicle|piece of furniture|item of clothing|protective clothing|receptacle|piece of armor|piece of jewellery|ornament|decorative object|device used to|piece of cutlery)\b',
 'appearance':r'\b(?:shield-shaped|heart-shaped|shaped like|pattern of stripes|having stripes|curved like|with rounded edges|of a pale|of a deep|covered in spots|with jagged|having a rough texture|having a smooth surface|metallic lustre|glossy surface)\b'
}
PATS={k:re.compile(v,re.I) for k,v in CATEGORIES.items()}
forward={l:collections.defaultdict(set) for l in L.values()}
refs={l:collections.defaultdict(set) for l in L.values()}
glosses={}
def block(b):
    if b'dbnary:Gloss' in b and b'rdf:value' in b:
        st=head.search(b); f=glossvalue.search(b)
        if st and f:
            try: g=json.loads(f[1])
            except (ValueError,UnicodeError): return
            if 2<=len(g)<=240 and not BAN.search(g):
                cat=tuple(k for k,rx in PATS.items() if rx.search(g))
                if cat: glosses[st[1]]=(cat,hashlib.sha256(g.encode()).hexdigest())
        return
    if b'dbnary:writtenForm' not in b: return
    m=lang.search(b); sf=source.search(b); wf=form.search(b)
    if not (m and sf and wf): return
    l=L[m[1].decode()]
    lex=unquote(sf[1].decode()).rsplit('__',2)
    if len(lex)!=3 or not lex[2].isdigit(): return
    target=lex[0]
    try:key=env['source_key'](json.loads(wf[1]),l)
    except (ValueError,UnicodeError):return
    if key is None or key in V or key in old[l]:return
    forward[l][key].add(target)
    g=glossref.search(b)
    if target in V and g is not None and lex[1] in ('Noun','Adjective'):
        refs[l][key].add((target,sf[1],g[1]))
sha=hashlib.sha256()
tail=b''
dec=bz2.BZ2Decompressor()
read=0
with args.dbnary.open('rb') as source_file:
    while chunk:=source_file.read(262144):
        read+=len(chunk)
        sha.update(chunk)
        groups=(tail+dec.decompress(chunk)).split(b'\n\n')
        tail=groups.pop()
        for group in groups:
            block(group)
if tail:
    block(tail)
if not (dec.eof and not dec.unused_data and read==219196426
        and sha.hexdigest()=='747e6fcae089fe102a595ae5497dc444810239d500af708572433203be5abeed'):
    raise SystemExit('Unexpected DBnary archive digest; no output generated')
def canonical(t):
    if not t:return None
    p=t.split()
    return p[1] if len(p)==2 and p[0] in ('a','an','the') else t
result={};stats={}
reviewed={l:{} for l in L.values()}
for line in args.reviewed.read_text(encoding='utf-8').splitlines():
    if not line or line.startswith('#'):
        continue
    locale, key, target = line.split('\t')
    if locale not in reviewed or key in reviewed[locale]:
        raise ValueError('Invalid or duplicate reviewed overlay row')
    reviewed[locale][key] = target

for l,raw in [('he',hr),('es',sr)]:
    evidence=collections.defaultdict(set)
    stats[l]=collections.Counter()
    candidates={}
    for key,x in forward[l].items():
        if len(x)!=1:continue
        t=next(iter(x))
        if t not in V:continue
        stats[l]['exact_unique_forward']+=1
        senses=refs[l].get(key,set())
        good={r for r in senses if r[-1] in glosses}
        if len(senses)!=1 or len(good)!=1:continue
        candidates[key]=next(iter(good))
    stats[l]['explicit_single_visual_gloss']=len(candidates)
    for ln in raw.decode().splitlines():
        head,sep,info=ln.partition('\t')
        if not sep or not any(info.startswith(f'<i>{kind}</i>') for kind in env['PARTS']):continue
        ks={env['source_key'](x,l) for x in head.split('|')}&candidates.keys()
        if not ks:continue
        gg={canonical(env['bare_gloss'](s)) for s in env['SENSES'].findall(info)}
        for k in ks:evidence[k].update(gg-{None})
    out={}
    for key,(t,sf,g) in candidates.items():
        if evidence[key]-{t}:
            stats[l]['reverse_competing_rejected']+=1
            continue
        if not evidence[key]:stats[l]['accepted_without_affirmative_reverse']+=1
        else:stats[l]['accepted_with_reciprocal_reverse']+=1
        if key in old[l] or key in V or t not in V:
            raise ValueError('Invalid exact alias or replacement')
        if any(unicodedata.category(c).startswith('C') for c in key+t):
            raise ValueError('Unexpected control character')
        if len(key)+len(t)+1>160:
            raise ValueError('Android line limit exceeded')
        cat,digest=glosses[g]
        out[key]=[t,sf.decode(),g.decode(),'+'.join(cat),digest]
    if any(key not in out or out[key][0] != target for key, target in reviewed[l].items()):
        raise ValueError(f'Reviewed {l} alias no longer matches pinned source')
    stats[l]['eligible_before_review']=len(out)
    out={key: fields for key, fields in out.items() if key in reviewed[l]}
    stats[l]['new_aliases']=len(out)
    stats[l]['new_exact_targets']=len({v[0] for v in out.values()}-set(old[l].values()))
    stats[l]['decoded_bytes']=sum(len((k+'\t'+v[0]+'\n').encode()) for k,v in out.items())
    if len(out)+len(old[l])>40000:
        raise ValueError('Android entry budget exceeded')
    result[l]=dict(sorted(out.items()))
if oldBytes+sum(v['decoded_bytes'] for v in stats.values())>2000000:
    raise ValueError('Decoded overlay size exceeds 2 MB')
print(json.dumps(stats, ensure_ascii=False, sort_keys=True))
args.output.mkdir(parents=True, exist_ok=True)
for locale, rows in result.items():
    asset = ''.join(f'{key}\t{values[0]}\n' for key, values in rows.items())
    (args.output/f'dbnary-{locale}.tsv').write_bytes(asset.encode('utf-8'))
manifest = json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2) + '\n'
(args.output/'dbnary-visual-manifest.json').write_bytes(manifest.encode('utf-8'))
