#!/usr/bin/env python3
# Rime-ice （雾凇拼音） lexicon merge — SEPARATE rimeice branch only.
# Source: https://github.com/iDvel/rime-ice cn_dicts/8105,base,ext
# License: GPL-3.0 (see LICENSE-GPL-3.0.txt + NOTICE-rimeice.md).
# The merged lexicon data file is distributed under GPL-3.0;
# app code remains MIT. User explicitly consented 2026-12-16 to
# processing these dictionary text files.
#
# Merge policy (documented, measured):
# - current v2.7.7 lexicon kept verbatim (proven ranking);
# - add rime-ice entries not already present (word+pinyin):
#   8105: all; base: weight>=1000; ext: word length<=3
#   (ext weights are all the default 100 = no frequency info;
#    full 894k import would blow up phone heap/load time).
# - weight -> logfreq calibrated on 109,797 overlapping entries:
#   logfreq = log(weight) - 22.76 (median offset).
# - drop entries whose syllables are not all legal toneless
#   syllables, syllable count != char count, or non-CJK words.
import math, re, sys

LEGAL = set("""a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao se sei sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo""".split())
OFFSET = 22.76
SRC = sys.argv[1] if len(sys.argv) > 1 else '/tmp/rime-ice/cn_dicts'

cur = []
have = set()
with open('lexicon.tsv', encoding='utf-8') as f:
    for line in f:
        p = line.rstrip('\n').split('\t')
        if len(p) == 3:
            cur.append(line.rstrip('\n'))
            have.add((p[0], p[1]))

added = {'8105': 0, 'base': 0, 'ext': 0}
out = list(cur)
for fn, cond in [('8105', lambda w, word: True),
                 ('base', lambda w, word: w >= 1000),
                 ('ext', lambda w, word: len(word) <= 3)]:
    with open(f'{SRC}/{fn}.dict.yaml', encoding='utf-8') as f:
        for line in f:
            if line.startswith('#'):
                continue
            p = line.rstrip('\n').split('\t')
            if len(p) < 3:
                continue
            word, py = p[0], p[1]
            try:
                w = int(p[2])
            except ValueError:
                continue
            if w <= 0 or not cond(w, word):
                continue
            if not re.fullmatch(r'[一-鿿]{1,8}', word):
                continue
            syl = py.split(' ')
            if len(syl) != len(word) or any(s not in LEGAL for s in syl):
                continue
            if (word, py) in have:
                continue
            have.add((word, py))
            lf = math.log(w) - OFFSET
            out.append(f"{word}\t{py}\t{lf:.3f}")
            added[fn] += 1

with open('lexicon-rimeice.tsv', 'w', encoding='utf-8') as f:
    f.write('\n'.join(out) + '\n')
print('current', len(cur), 'added', added, 'merged', len(out))
