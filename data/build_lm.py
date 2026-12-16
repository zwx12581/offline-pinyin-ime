import bz2,re,math,collections
import jieba
from opencc import OpenCC
cc=OpenCC('t2s')
uni=collections.Counter(); bi=collections.Counter()
for line in bz2.open('cmn.tsv.bz2','rt',encoding='utf-8'):
    p=line.rstrip('\n').split('\t')
    if len(p)<3: continue
    s=cc.convert(p[2])
    words=[w for w in jieba.cut(s) if re.fullmatch(r'[\u4e00-\u9fff]+',w)]
    uni.update(words)
    for a,b in zip(words,words[1:]): bi[(a,b)]+=1
print('uni',len(uni),'bi',len(bi))
# merge into lexicon: boost score by corpus log count
rows=[]
for line in open('lexicon.tsv',encoding='utf-8'):
    w,py,lf=line.rstrip('\n').split('\t'); lf=float(lf)
    c=uni.get(w,0)
    if c: lf+=0.55*math.log1p(c)
    rows.append([w,py,lf])
have={r[0] for r in rows}
# add corpus words missing (spoken phrases) with pinyin
from pypinyin import lazy_pinyin
for w,c in uni.most_common(20000):
    if w not in have and 2<=len(w)<=5 and c>=3:
        py=lazy_pinyin(w)
        if len(py)==len(w):
            rows.append([w,' '.join(py),-8.5+0.55*math.log1p(c)]); have.add(w)
# handcrafted common spoken phrases boost/add
phrases="我的 你的 他的 她的是 是个 想去 再去 跑得 慢慢地 好好地 轻轻地 一遍 再说一遍 不要再 在这里 在家里 去北京 回家了 吃饭了 睡觉了 知道了 没关系 谢谢你 对不起 没问题 可以吗 怎么样 为什么 什么意思 多少钱 在哪里 怎么走 好的 嗯嗯 哈哈 真的吗 太好了 辛苦了 加油 晚安 早安 明天见 再见了 我爱你 喜欢你 想你了".split()
for w in phrases:
    py=' '.join(lazy_pinyin(w))
    found=[r for r in rows if r[0]==w]
    if found: found[0][2]=max(found[0][2],-6.0)
    else: rows.append([w,py,-6.0])
# handcrafted phrases with fixed scores (were only in lexicon2.tsv)
for w,py,lf in [('打个电话','da ge dian hua',-4.0),('请再','qing zai',-4.0),
                ('一起去吧','yi qi qu ba',-5.0)]:
    if not any(r[0]==w and r[1]==py for r in rows):
        rows.append([w,py,lf])
# Single characters: corpus unigram boost makes common singles
# outscore whole words; the shipped lexicon has always carried a
# -3.0 single-char adjustment (undocumented before v2.7.7, found by
# diffing a rebuild against the shipped file). Keep it explicit.
for r in rows:
    if len(r[0])==1: r[2]-=3.0
with open('lexicon2.tsv','w',encoding='utf-8') as f:
    for w,py,lf in rows: f.write(f"{w}\t{py}\t{lf:.3f}\n")
# bigram file: prev \t word \t weight (log conditional-ish), count>=3, top 120k
items=[(a,b,c) for (a,b),c in bi.items() if c>=3]
items.sort(key=lambda x:-x[2])
with open('bigram.tsv','w',encoding='utf-8') as f:
    for a,b,c in items[:120000]:
        f.write(f"{a}\t{b}\t{0.7*math.log1p(c):.3f}\n")
print('lexicon',len(rows),'bigram',min(len(items),120000))
