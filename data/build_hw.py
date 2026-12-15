import json,gzip
# common chars by lexicon freq
freq={}
for line in open('lexicon.tsv',encoding='utf-8'):
    w,py,lf=line.rstrip('\n').split('\t')
    if len(w)==1: freq[w]=float(lf)
common=set(sorted(freq,key=lambda c:-freq[c])[:4500])
out=[]
for line in open('graphics.txt',encoding='utf-8'):
    d=json.loads(line); ch=d['character']
    if ch not in common: continue
    strokes=[]
    for med in d['medians']:
        pts=[f"{int(x/10.24)},{int((900-y)/9.0)}" for x,y in med]  # normalize ~0-100
        # downsample to <=12 pts
        if len(pts)>12:
            step=(len(pts)-1)/11
            pts=[pts[round(i*step)] for i in range(12)]
        strokes.append(' '.join(pts))
    out.append(ch+'\t'+'|'.join(strokes))
with gzip.open('../app/assets/handwriting.tsv.gz','wt',encoding='utf-8') as f:
    f.write('\n'.join(out))
print('hw chars',len(out))
