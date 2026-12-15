#!/usr/bin/env python3
# Build pinyin lexicon from jieba dict (MIT) + pypinyin (MIT).
# Output: lexicon.tsv  word \t syllables(space-sep) \t logfreq
import math, re
from pypinyin import lazy_pinyin

rows=[]
seen=set()
with open('jieba_dict.txt',encoding='utf-8') as f:
    for line in f:
        p=line.split()
        if len(p)<2: continue
        w,freq=p[0],int(p[1])
        if not re.fullmatch(r'[\u4e00-\u9fff]{1,6}',w): continue
        if w in seen: continue
        seen.add(w)
        rows.append((w,freq))
rows.sort(key=lambda x:-x[1])
# keep: all single chars + top words total ~140k
keep=[]; singles=0
for w,freq in rows:
    if len(w)==1:
        keep.append((w,freq)); singles+=1
    elif len(keep)<150000 and freq>=3:
        keep.append((w,freq))
total=sum(f for _,f in keep)
out=[]
for w,freq in keep:
    py=lazy_pinyin(w)
    if len(py)!=len(w): continue
    if any(not re.fullmatch(r'[a-z]+',s) for s in py): continue
    out.append((w,' '.join(py),math.log(freq/total)))
with open('lexicon.tsv','w',encoding='utf-8') as f:
    for w,py,lf in out:
        f.write(f"{w}\t{py}\t{lf:.3f}\n")
print('entries',len(out),'singles',singles)
