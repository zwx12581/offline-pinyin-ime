#!/usr/bin/env python3
# Build pinyin lexicon from jieba dict (MIT) + pypinyin (MIT).
# Output: lexicon.tsv  word \t syllables(space-sep) \t logfreq
#
# v2.7.7 field bug: single characters carried only ONE reading
# (弹 only dan, never tan), so 弹出来 could not be typed even
# though 导弹 could. Fix: every single character gets ALL its
# readings (pypinyin heteronym, filtered to the 406 legal toneless
# syllables), alternate readings penalised by their order in the
# reading list so the common reading still ranks first. The index
# is by pinyin (Map<pinyin, List<char>> in Engine), so no reading
# overwrites another. Common words the frequency cap dropped
# (组词 freq 3, 弹出, 词库, 微信...) are supplemented explicitly
# with hand-checked pinyin (lazy_pinyin would read 弹出 as dan).
import math, re
from pypinyin import lazy_pinyin, pinyin, Style

# 406 legal toneless syllables (same table as Engine.LEGAL)
LEGAL = set("""a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo sa sai san sang sao se sei sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo""".split())

# Common words dropped by the frequency cap / missing from jieba.
# word -> (syllables, pseudo-frequency). Pinyin hand-checked for
# polyphonic characters (弹 tan, 长 chang, 重 chong).
SUPPLEMENT = {
    "组词": ("zu ci", 3000), "造句": ("zao ju", 3000),
    "弹出": ("tan chu", 4000), "弹出来": ("tan chu lai", 3000),
    "词库": ("ci ku", 3000), "字库": ("zi ku", 2000),
    "微信": ("wei xin", 20000), "支付宝": ("zhi fu bao", 8000),
    "抖音": ("dou yin", 8000), "长按": ("chang an", 3000),
    "打团": ("da tuan", 2000), "开黑": ("kai hei", 2000),
    "上分": ("shang fen", 2000), "吃鸡": ("chi ji", 3000),
    "原神": ("yuan shen", 4000), "热词": ("re ci", 2000),
    "字频": ("zi pin", 1000), "词频": ("ci pin", 1000),
    "选字": ("xuan zi", 2000), "重选": ("chong xuan", 2000),
    "高亮": ("gao liang", 3000), "候选词": ("hou xuan ci", 2000),
    "候选字": ("hou xuan zi", 2000), "验证码": ("yan zheng ma", 6000),
    "扫码": ("sao ma", 4000), "收货": ("shou huo", 4000),
    "邮箱": ("you xiang", 6000), "后缀": ("hou zhui", 2000),
    "集合了": ("ji he le", 2000), "谢谢了": ("xie xie le", 2000),
    "撤退了": ("che tui le", 2000), "导弹": ("dao dan", 4000),
    "单字": ("dan zi", 2000), "多音字": ("duo yin zi", 2000),
    "候选": ("hou xuan", 4000), "联想": ("lian xiang", 4000),
    "输入法": ("shu ru fa", 6000), "错别字": ("cuo bie zi", 3000),
    "常用字": ("chang yong zi", 3000), "整句": ("zheng ju", 2000),
    "排序": ("pai xu", 3000), "左侧": ("zuo ce", 2000),
    "删除": ("shan chu", 6000), "拼音": ("pin yin", 6000),
    "隐私": ("yin si", 4000), "校长": ("xiao zhang", 4000),
    "超市": ("chao shi", 6000), "嗲": ("dia", 3000), "嗲声嗲气": ("dia sheng dia qi", 2000),
    # long proper nouns >6 chars dropped by the length cap
    # (common-word audit 2026-12-16: top-20k missing were all these)
    "中华人民共和国": ("zhong hua ren min gong he guo", 9000),
    "全国人民代表大会": ("quan guo ren min dai biao da hui", 9000),
    "全国人大常委会": ("quan guo ren da chang wei hui", 6000),
    "最高人民检察院": ("zui gao ren min jian cha yuan", 3000),
    "最高人民法院": ("zui gao ren min fa yuan", 3000),
    "中国人民解放军": ("zhong guo ren min jie fang jun", 3000),
    "第二次世界大战": ("di er ci shi jie da zhan", 3000),
    "第一次世界大战": ("di yi ci shi jie da zhan", 3000),
    "中央军事委员会": ("zhong yang jun shi wei yuan hui", 2000),
    "联合国教科文组织": ("lian he guo jiao ke wen zu zhi", 2000),
    "中国人民政治协商会议": ("zhong guo ren min zheng zhi xie shang hui yi", 2000),
    "上海证券交易所": ("shang hai zheng quan jiao yi suo", 2000),
    "澳门特别行政区": ("ao men te bie xing zheng qu", 2000),
    "香港特别行政区": ("xiang gang te bie xing zheng qu", 2000),
    "中共中央政治局": ("zhong gong zhong yang zheng zhi ju", 2000),
    "抗日民族统一战线": ("kang ri min zu tong yi zhan xian", 1500),
    "马克思列宁主义": ("ma ke si lie ning zhu yi", 1500),
    "新民主主义革命": ("xin min zhu zhu yi ge ming", 1500),
    "人民英雄纪念碑": ("ren min ying xiong ji nian bei", 1500),
    "中华人民共和国宪法": ("zhong hua ren min gong he guo xian fa", 2000),
    "中华人民共和国国务院": ("zhong hua ren min gong he guo guo wu yuan", 2000),
}

rows = []
seen = set()
with open('jieba_dict.txt', encoding='utf-8') as f:
    for line in f:
        p = line.split()
        if len(p) < 2:
            continue
        w, freq = p[0], int(p[1])
        if not re.fullmatch(r'[\u4e00-\u9fff]{1,6}', w):
            continue
        if w in seen:
            continue
        seen.add(w)
        rows.append((w, freq))
rows.sort(key=lambda x: -x[1])
# keep: all single chars + top words total ~150k
keep = []
singles = 0
for w, freq in rows:
    if len(w) == 1:
        keep.append((w, freq))
        singles += 1
    elif len(keep) < 150000 and freq >= 3:
        keep.append((w, freq))
total = sum(f for _, f in keep)
# Readings actually used inside multi-character words （弹 tan in
# 弹出, 的 di in 目的) are real common readings; readings no word
# uses （但 tan) are rare and must not outrank common same-sound
# characters just because the character itself is common.
supported = set()
for w, freq in keep:
    if len(w) < 2:
        continue
    py = lazy_pinyin(w)
    if len(py) == len(w):
        for ch, r in zip(w, py):
            supported.add((ch, r))
for w, (py, freq) in SUPPLEMENT.items():
    for ch, r in zip(w, py.split()):
        supported.add((ch, r))
out = []
have = set()
for w, freq in keep:
    py = lazy_pinyin(w)
    if len(py) != len(w):
        continue
    if any(not re.fullmatch(r'[a-z]+', s) for s in py):
        continue
    lf = math.log(freq / total)
    out.append((w, ' '.join(py), lf))
    have.add((w, ' '.join(py)))
    if len(w) == 1:
        # ALL readings of this character, not just the primary one
        readings = list(dict.fromkeys(
            pinyin(w, heteronym=True, style=Style.NORMAL)[0]))
        readings = [r for r in readings if r in LEGAL]
        for i, r in enumerate(readings):
            if r == py[0] or (w, r) in have:
                continue
            # alternate reading penalised by list order; much more
            # when no word uses that reading (rare reading of a
            # common character, e.g. 但 tan must not beat 谈)
            pen = (0.6 + 0.5 * i) if (w, r) in supported else (5.5 + 0.5 * i)
            out.append((w, r, lf - pen))
            have.add((w, r))
for w, (py, freq) in SUPPLEMENT.items():
    if (w, py) in have:
        continue
    out.append((w, py, math.log(freq / total)))
    have.add((w, py))
with open('lexicon.tsv', 'w', encoding='utf-8') as f:
    for w, py, lf in out:
        f.write(f"{w}\t{py}\t{lf:.3f}\n")
print('entries', len(out), 'singles', singles)
