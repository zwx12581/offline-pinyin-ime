//! Rust prototype of the candidate engine in src/com/zwx/ime/Engine.java
//! (v2.7.36), wired into the Rust-edition APK via JNI (see lib.rs); desktop bin
//! kept for head-to-head benchmarks.
//!
//! Ported: lexicon+bigram load, EXTRA/POLY tables, common-char boost,
//! score() (unigram + collocation + bigram + context rules), fuzzy
//! (z/zh c/ch s/sh + nasal), Viterbi whole-sentence decode (26-key and
//! 9-key), exact/front block, prefix tiers, exact-full words, prefix
//! completions, jianpin (26 + 9), missing-letter correction (single +
//! pair edit, no beam extreme fallback), sentence reorder, symbol-by-name,
//! punctuated variants, single-char fallback.
//! NOT ported (empty/inactive in the TopHit eval, but real product
//! features): personal learning/phrases/user words, governance
//! (pin/demote/ledger), association, English, wubi/stroke, swipe,
//! handwriting, separator/forced-syllable input, top-singles for
//! single-letter input, segmentDisplay/bestPy9 display logic (only a
//! first-syllable approximation for the char fallback).

use crate::tables;
use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::io::{BufRead, BufReader};

pub struct Entry {
    pub word: Box<str>,
    pub syl: Box<[u16]>, // interned syllable ids
    pub wlen: u16,       // word length in chars
    pub score: f64,
}

#[derive(Clone)]
pub struct Cand {
    pub text: String,
    pub consumed: usize,
}

/// Insertion-ordered dedup map, mirroring Java LinkedHashMap<String,Cand>.
#[derive(Default)]
pub struct CandMap {
    pub list: Vec<Cand>,
    seen: HashSet<String>,
}
impl CandMap {
    pub fn put(&mut self, text: &str, consumed: usize) -> bool {
        if self.seen.contains(text) {
            return false;
        }
        self.seen.insert(text.to_string());
        self.list.push(Cand { text: text.to_string(), consumed });
        true
    }
    pub fn len(&self) -> usize {
        self.list.len()
    }
    pub fn contains(&self, text: &str) -> bool {
        self.seen.contains(text)
    }
}

pub fn digit_code(py: &str) -> String {
    let mut sb = String::with_capacity(py.len());
    for c in py.chars() {
        sb.push(match c {
            '\'' => '\'',
            'a'..='c' => '2',
            'd'..='f' => '3',
            'g'..='i' => '4',
            'j'..='l' => '5',
            'm'..='o' => '6',
            'p'..='s' => '7',
            't'..='v' => '8',
            _ => '9',
        });
    }
    sb
}

fn jp_boost(w: &str) -> f64 {
    tables::JP_BOOST.iter().find(|(k, _)| *k == w).map(|(_, v)| *v).unwrap_or(0.0)
}

fn all_han(t: &str) -> bool {
    !t.is_empty() && t.chars().all(|c| ('\u{4e00}'..='\u{9fff}').contains(&c))
}

pub struct Engine {
    entries: Vec<Entry>,
    syl_names: Vec<String>,
    syl_ids: HashMap<String, u16>,
    by_py: BTreeMap<String, Vec<u32>>,
    by_word: HashMap<Box<str>, u32>,
    bigram: HashMap<String, f64>,
    legal: HashSet<&'static str>,
    legal_codes: HashSet<String>,
    common1: HashSet<char>,
    common2: HashSet<char>,
    pub fuzzy_zcs: bool,
    pub fuzzy_nl: bool,
    pub fuzzy_nasal: bool,
    pub fuzzy_fh: bool,
    by_fuzzy: Option<HashMap<String, Vec<u32>>>,
    by_initials: Option<HashMap<String, Vec<u32>>>,
    by_code: Option<BTreeMap<String, Vec<u32>>>,
    by_initials9: Option<HashMap<String, Vec<u32>>>,
    deletion_to_legal: HashMap<String, Vec<String>>,
    deletion2_to_legal: HashMap<String, Vec<String>>,
    code_to_legal: HashMap<String, Vec<String>>,
    // mirrors Java neighborCache / correctionMemo / decodeMemo
    neighbor_cache: RefCell<HashMap<String, Vec<String>>>,
    correction_memo: RefCell<HashMap<String, Option<String>>>,
    decode9_memo: RefCell<HashMap<String, Vec<u32>>>,
}

impl Engine {
    pub fn new() -> Self {
        let legal: HashSet<&'static str> = tables::LEGAL.iter().copied().collect();
        let legal_codes = tables::LEGAL.iter().map(|s| digit_code(s)).collect();
        Engine {
            entries: Vec::new(),
            syl_names: Vec::new(),
            syl_ids: HashMap::new(),
            by_py: BTreeMap::new(),
            by_word: HashMap::new(),
            bigram: HashMap::new(),
            legal,
            legal_codes,
            common1: tables::COMMON1.chars().collect(),
            common2: tables::COMMON2.chars().collect(),
            fuzzy_zcs: true,
            fuzzy_nl: false,
            fuzzy_nasal: true,
            fuzzy_fh: false,
            by_fuzzy: None,
            by_initials: None,
            by_code: None,
            by_initials9: None,
            deletion_to_legal: HashMap::new(),
            deletion2_to_legal: HashMap::new(),
            code_to_legal: HashMap::new(),
            neighbor_cache: RefCell::new(HashMap::new()),
            correction_memo: RefCell::new(HashMap::new()),
            decode9_memo: RefCell::new(HashMap::new()),
        }
    }

    pub fn size(&self) -> usize {
        self.by_word.len()
    }
    pub fn entry_count(&self) -> usize {
        self.entries.len()
    }

    fn intern(&mut self, s: &str) -> u16 {
        if let Some(&id) = self.syl_ids.get(s) {
            return id;
        }
        let id = self.syl_names.len() as u16;
        self.syl_names.push(s.to_string());
        self.syl_ids.insert(s.to_string(), id);
        id
    }
    fn syl_str(&self, id: u16) -> &str {
        &self.syl_names[id as usize]
    }
    fn py_of(&self, e: &Entry) -> String {
        let mut s = String::new();
        for &id in e.syl.iter() {
            s.push_str(self.syl_str(id));
        }
        s
    }
    fn py_len(&self, e: &Entry) -> usize {
        e.syl.iter().map(|&id| self.syl_str(id).len()).sum()
    }
    fn common_boost(&self, e: &Entry) -> f64 {
        if e.wlen != 1 {
            return 0.0;
        }
        let c = e.word.chars().next().unwrap();
        if self.common1.contains(&c) {
            2.4
        } else if self.common2.contains(&c) {
            1.5
        } else {
            -2.2
        }
    }

    pub fn set_fuzzy(&mut self, zcs: bool, nl: bool, nasal: bool, fh: bool) {
        if (self.fuzzy_zcs, self.fuzzy_nl, self.fuzzy_nasal, self.fuzzy_fh) != (zcs, nl, nasal, fh) {
            self.fuzzy_zcs = zcs;
            self.fuzzy_nl = nl;
            self.fuzzy_nasal = nasal;
            self.fuzzy_fh = fh;
            self.by_fuzzy = None;
            self.neighbor_cache.borrow_mut().clear();
            self.correction_memo.borrow_mut().clear();
            self.decode9_memo.borrow_mut().clear();
        }
    }

    pub fn load(&mut self, path: &str) -> std::io::Result<()> {
        let f = std::fs::File::open(path)?;
        self.load_reader(f)
    }

    pub fn load_bytes(&mut self, gz_bytes: &[u8]) -> std::io::Result<()> {
        self.load_reader(std::io::Cursor::new(gz_bytes.to_vec()))
    }

    fn load_reader<R: std::io::Read>(&mut self, src: R) -> std::io::Result<()> {
        let gz = flate2::read::GzDecoder::new(src);
        let r = BufReader::with_capacity(1 << 16, gz);
        for line in r.lines() {
            let line = line?;
            let mut it = line.splitn(3, '\t');
            let (word, syl_str, score) = match (it.next(), it.next(), it.next()) {
                (Some(w), Some(s), Some(sc)) => (w, s, sc),
                _ => continue,
            };
            let syl: Vec<u16> = syl_str.split(' ').map(|s| self.intern(s)).collect();
            let py: String = syl.iter().map(|&id| self.syl_str(id)).collect();
            let idx = self.entries.len() as u32;
            self.entries.push(Entry {
                wlen: word.chars().count() as u16,
                word: word.into(),
                syl: syl.into_boxed_slice(),
                score: score.parse().unwrap_or(0.0),
            });
            self.by_py.entry(py).or_default().push(idx);
            self.by_word.entry(word.into()).or_insert(idx);
        }
        self.add_extra();
        self.add_polyphones();
        // sort each py bucket by score+commonBoost desc (stable, like Java)
        let boosts: Vec<f64> = self.entries.iter().map(|e| e.score + self.common_boost(e)).collect();
        for l in self.by_py.values_mut() {
            l.sort_by(|&a, &b| boosts[b as usize].partial_cmp(&boosts[a as usize]).unwrap());
        }
        self.by_fuzzy = None;
        self.by_initials = None;
        self.by_code = None;
        self.by_initials9 = None;
        Ok(())
    }

    fn add_extra(&mut self) {
        for row in tables::EXTRA {
            let p: Vec<&str> = row.split(' ').collect();
            let sc: f64 = p[p.len() - 1].parse().unwrap_or(0.0);
            let sy: Vec<u16> = p[1..p.len() - 1].iter().map(|s| self.intern(s)).collect();
            let key: String = sy.iter().map(|&id| self.syl_str(id)).collect();
            let found = self
                .by_py
                .get(&key)
                .and_then(|es| es.iter().copied().find(|&i| &*self.entries[i as usize].word == p[0]));
            if let Some(i) = found {
                if sc > self.entries[i as usize].score {
                    self.entries[i as usize].score = sc;
                }
            } else {
                let idx = self.entries.len() as u32;
                self.entries.push(Entry {
                    wlen: p[0].chars().count() as u16,
                    word: p[0].into(),
                    syl: sy.into_boxed_slice(),
                    score: sc,
                });
                self.by_py.entry(key).or_default().push(idx);
                match self.by_word.get(p[0]) {
                    None => {
                        self.by_word.insert(p[0].into(), idx);
                    }
                    Some(&cur) if sc > self.entries[cur as usize].score => {
                        self.by_word.insert(p[0].into(), idx);
                    }
                    _ => {}
                }
            }
        }
    }

    fn add_polyphones(&mut self) {
        let mut supported: HashSet<String> = HashSet::new();
        for es in self.by_py.values() {
            for &i in es {
                let e = &self.entries[i as usize];
                if e.wlen > 1 && e.syl.len() == e.wlen as usize {
                    for (k, ch) in e.word.chars().enumerate() {
                        supported.insert(format!("{}\u{1}{}", ch, self.syl_str(e.syl[k])));
                    }
                }
            }
        }
        for tok in tables::POLY.split(' ') {
            let mut parts = tok.splitn(2, ':');
            let (ch, readings) = match (parts.next(), parts.next()) {
                (Some(c), Some(r)) if c.chars().count() == 1 => (c, r),
                _ => continue,
            };
            let readings: Vec<&str> = readings.split(',').collect();
            let mut base = f64::NAN;
            for r in &readings {
                if let Some(es) = self.by_py.get(*r) {
                    for &i in es {
                        let e = &self.entries[i as usize];
                        if &*e.word == ch && (base.is_nan() || e.score > base) {
                            base = e.score;
                        }
                    }
                }
            }
            if base.is_nan() {
                continue;
            }
            for (i, r) in readings.iter().enumerate() {
                let have = self
                    .by_py
                    .get(*r)
                    .map(|es| es.iter().any(|&x| &*self.entries[x as usize].word == ch))
                    .unwrap_or(false);
                if have {
                    continue;
                }
                let pen = if supported.contains(&format!("{}\u{1}{}", ch, r)) {
                    0.6 + 0.5 * i as f64
                } else {
                    5.5 + 0.5 * i as f64
                };
                let id = self.intern(r);
                let idx = self.entries.len() as u32;
                self.entries.push(Entry {
                    wlen: 1,
                    word: ch.into(),
                    syl: vec![id].into_boxed_slice(),
                    score: base - pen,
                });
                self.by_py.entry(r.to_string()).or_default().push(idx);
            }
        }
    }

    pub fn load_bigram(&mut self, path: &str) -> std::io::Result<()> {
        let f = std::fs::File::open(path)?;
        self.load_bigram_reader(f)
    }

    pub fn load_bigram_bytes(&mut self, gz_bytes: &[u8]) -> std::io::Result<()> {
        self.load_bigram_reader(std::io::Cursor::new(gz_bytes.to_vec()))
    }

    fn load_bigram_reader<R: std::io::Read>(&mut self, src: R) -> std::io::Result<()> {
        let gz = flate2::read::GzDecoder::new(src);
        let r = BufReader::new(gz);
        for line in r.lines() {
            let line = line?;
            let p: Vec<&str> = line.split('\t').collect();
            if p.len() >= 3 {
                if let Ok(v) = p[2].parse::<f64>() {
                    self.bigram.insert(format!("{}\u{1}{}", p[0], p[1]), v);
                }
            }
        }
        Ok(())
    }

    // ---------- indexes ----------
    fn fuzzy_norm(&self, py: &str) -> String {
        let mut t = py.to_string();
        if self.fuzzy_zcs {
            t = t.replace("zh", "z").replace("ch", "c").replace("sh", "s");
        }
        if self.fuzzy_nasal {
            t = t
                .replace("ing", "in")
                .replace("eng", "en")
                .replace("ang", "an")
                .replace("iang", "ian")
                .replace("uang", "uan");
        }
        if self.fuzzy_nl {
            t = t.replace('l', "n");
        }
        if self.fuzzy_fh {
            t = t.replace('f', "h");
        }
        t
    }
    fn ensure_fuzzy(&mut self) {
        if self.by_fuzzy.is_some() {
            return;
        }
        let mut m: HashMap<String, Vec<u32>> = HashMap::new();
        if self.fuzzy_zcs || self.fuzzy_nl || self.fuzzy_nasal || self.fuzzy_fh {
            for es in self.by_py.values() {
                for &i in es {
                    let py = self.py_of(&self.entries[i as usize]);
                    let n = self.fuzzy_norm(&py);
                    if n != py {
                        m.entry(n).or_default().push(i);
                    }
                }
            }
            let scores: Vec<f64> = self.entries.iter().map(|e| e.score).collect();
            for l in m.values_mut() {
                l.sort_by(|&a, &b| scores[b as usize].partial_cmp(&scores[a as usize]).unwrap());
            }
        }
        self.by_fuzzy = Some(m);
    }
    fn by_word_idxs_sorted(&self) -> Vec<u32> {
        let mut v: Vec<u32> = self.by_word.values().copied().collect();
        v.sort_unstable();
        v
    }
    fn ensure_initials(&mut self) {
        if self.by_initials.is_some() {
            return;
        }
        let mut m: HashMap<String, Vec<u32>> = HashMap::new();
        for i in self.by_word_idxs_sorted() {
            let e = &self.entries[i as usize];
            if e.syl.len() < 2 || e.wlen as usize != e.syl.len() {
                continue;
            }
            let ini: String = e.syl.iter().map(|&id| self.syl_str(id).chars().next().unwrap()).collect();
            m.entry(ini).or_default().push(i);
        }
        let key: Vec<f64> = self.entries.iter().map(|e| e.score + jp_boost(&e.word)).collect();
        for l in m.values_mut() {
            l.sort_by(|&a, &b| key[b as usize].partial_cmp(&key[a as usize]).unwrap());
        }
        self.by_initials = Some(m);
    }
    fn ensure_by_code(&mut self) {
        if self.by_code.is_some() {
            return;
        }
        let mut code: BTreeMap<String, Vec<u32>> = BTreeMap::new();
        for es in self.by_py.values() {
            for &i in es {
                let c = digit_code(&self.py_of(&self.entries[i as usize]));
                code.entry(c).or_default().push(i);
            }
        }
        let boosts: Vec<f64> = self.entries.iter().map(|e| e.score + self.common_boost(e)).collect();
        for l in code.values_mut() {
            l.sort_by(|&a, &b| boosts[b as usize].partial_cmp(&boosts[a as usize]).unwrap());
        }
        let mut ini9: HashMap<String, Vec<u32>> = HashMap::new();
        for i in self.by_word_idxs_sorted() {
            let e = &self.entries[i as usize];
            if e.syl.len() < 2 || e.wlen as usize != e.syl.len() {
                continue;
            }
            let s = e.score + jp_boost(&e.word);
            if e.syl.len() <= 3 && s < -14.0 {
                continue;
            }
            if e.syl.len() == 4 && s < -15.5 {
                continue;
            }
            let c: String = e
                .syl
                .iter()
                .map(|&id| digit_code(&self.syl_str(id)[..1]))
                .collect();
            ini9.entry(c).or_default().push(i);
        }
        let key: Vec<f64> = self.entries.iter().map(|e| e.score + jp_boost(&e.word)).collect();
        for (k, l) in ini9.iter_mut() {
            l.sort_by(|&a, &b| key[b as usize].partial_cmp(&key[a as usize]).unwrap());
            let cap = if k.len() <= 2 { 200 } else if k.len() == 3 { 100 } else { 60 };
            l.truncate(cap);
        }
        self.by_code = Some(code);
        self.by_initials9 = Some(ini9);
    }
    fn build_neighbor_maps(&mut self) {
        if !self.deletion_to_legal.is_empty() {
            return;
        }
        for s in tables::LEGAL {
            self.code_to_legal.entry(digit_code(s)).or_default().push(s.to_string());
            for i in 0..s.len() {
                let d = format!("{}{}", &s[..i], &s[i + 1..]);
                let l = self.deletion_to_legal.entry(d).or_default();
                if !l.iter().any(|x| x == s) {
                    l.push(s.to_string());
                }
                for j in i + 1..s.len() {
                    let d2 = format!("{}{}{}", &s[..i], &s[i + 1..j], &s[j + 1..]);
                    if d2.len() < 2 {
                        continue;
                    }
                    let l2 = self.deletion2_to_legal.entry(d2).or_default();
                    if !l2.iter().any(|x| x == s) {
                        l2.push(s.to_string());
                    }
                }
            }
        }
    }
    pub fn warm_up(&mut self) {
        self.ensure_by_code();
        self.ensure_initials();
        self.ensure_fuzzy();
        self.build_neighbor_maps();
        let _ = self.candidates9("64426", "", 5);
        let _ = self.candidates("nihao", "", 5);
    }
    fn ensure_all(&mut self) {
        self.ensure_by_code();
        self.ensure_initials();
        self.ensure_fuzzy();
        self.build_neighbor_maps();
    }

    // ---------- scoring ----------
    fn context_rule(&self, prev: &str, w: &str) -> f64 {
        let last = prev.chars().last().unwrap();
        let has = |set: &str| set.contains(last);
        if w == "的" && has("我你他她它这那谁好大小新旧") {
            return 1.6;
        }
        if w == "地" && has("慢慢快好好轻轻悄悄渐渐") {
            return 4.5;
        }
        if w == "得" && has("跑走说做看听写打吃喝玩累忙") {
            return 3.0;
        }
        if w == "再" && has("不没别要想会能请") {
            return 3.4;
        }
        if w == "在" && has("不没别") {
            return -2.0;
        }
        if w == "在" && has("正现存放坐站躺") {
            return 1.2;
        }
        if w == "她" && has("女姐妹妈婆姨") {
            return 2.0;
        }
        if w == "它" && has("猫狗鸟鱼车书手机电脑") {
            return 1.5;
        }
        if w == "是" && has("他她它这那我你谁") {
            return 3.5;
        }
        if w == "叫" && has("你他她我请") {
            return 2.5;
        }
        if w == "啊" && has("么呢吧呀谁哪") {
            return 3.4;
        }
        if w == "吗" && last == '么' {
            return -1.5;
        }
        if w == "呢" && last == '么' {
            return 1.2;
        }
        if w == "菜" && last == '买' {
            return 2.0;
        }
        if w == "糖" && last == '吃' {
            return 2.0;
        }
        if w == "歌" && last == '唱' {
            return 2.0;
        }
        if w == "车" && has("上开坐骑") {
            return 1.8;
        }
        if w == "饭" && has("吃做") {
            return 1.6;
        }
        if w == "觉" && last == '睡' {
            return 2.0;
        }
        if w == "门" && has("开关出进") {
            return 1.4;
        }
        if w.chars().count() == 1 && "啊呀呢吧啦嘛".contains(w) && prev.chars().count() >= 2 {
            return 2.6;
        }
        if w == "饿" && has("很太好") {
            return 3.0;
        }
        0.0
    }

    fn score(&self, e: &Entry, prev: &str) -> f64 {
        let mut s = e.score + self.common_boost(e);
        if !prev.is_empty() {
            let prev_chars: Vec<char> = prev.chars().collect();
            let mut ctx = 0.0;
            for k in (1..=3.min(prev_chars.len())).rev() {
                let combo: String = prev_chars[prev_chars.len() - k..].iter().collect::<String>() + &e.word;
                if self.by_word.contains_key(combo.as_str()) {
                    ctx += 3.2 + 0.6 * k as f64;
                    break;
                }
            }
            let mut best_bg = 0.0f64;
            for k in 1..=4.min(prev_chars.len()) {
                let tail: String = prev_chars[prev_chars.len() - k..].iter().collect();
                if let Some(&bg) = self.bigram.get(&format!("{}\u{1}{}", tail, e.word)) {
                    if bg > best_bg {
                        best_bg = bg;
                    }
                }
            }
            ctx += best_bg.min(4.8);
            s += ctx.min(9.5) + self.context_rule(prev, &e.word);
        }
        s += 1.3 * (e.wlen as f64 - 1.0);
        s
    }

    // ---------- decode ----------
    /// exact entries + fuzzy entries (flagged), like Java spanEntries.
    fn span_entries(&self, span: &str) -> Vec<(u32, bool)> {
        let exact = self.by_py.get(span);
        let fz = self
            .by_fuzzy
            .as_ref()
            .and_then(|m| m.get(&self.fuzzy_norm(span)));
        match (exact, fz) {
            (None, None) => Vec::new(),
            (Some(es), None) => es.iter().map(|&i| (i, false)).collect(),
            (None, Some(fs)) => fs.iter().map(|&i| (i, true)).collect(),
            (Some(es), Some(fs)) => {
                let mut out: Vec<(u32, bool)> = es.iter().map(|&i| (i, false)).collect();
                for &i in fs {
                    if !es.contains(&i) {
                        out.push((i, true));
                    }
                }
                out
            }
        }
    }

    fn decode_best(&self, py: &str, prev: &str) -> Vec<u32> {
        let n = py.len();
        if n == 0 {
            return Vec::new();
        }
        let mut dp = vec![-1e18f64; n + 1];
        dp[0] = 0.0;
        let mut back = vec![0usize; n + 1];
        let mut bw = vec![u32::MAX; n + 1];
        let mut ctx: Vec<String> = vec![String::new(); n + 1];
        ctx[0] = prev.to_string();
        for i in 0..n {
            if dp[i] <= -1e17 {
                continue;
            }
            for j in i + 1..=(n.min(i + 24)) {
                let es = self.span_entries(&py[i..j]);
                for &(idx, fuzzy) in es.iter().take(24) {
                    let e = &self.entries[idx as usize];
                    let sc = dp[i] + self.score(e, &ctx[i]) - 4.2 - 0.25 * e.syl.len() as f64
                        - if self.py_len(e) == 1 { 2.6 } else { 0.0 }
                        - if fuzzy { 5.5 } else { 0.0 };
                    if sc > dp[j] {
                        dp[j] = sc;
                        back[j] = i;
                        bw[j] = idx;
                        ctx[j] = format!("{}{}", ctx[i], e.word);
                    }
                }
            }
        }
        if dp[n] <= -1e17 {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut j = n;
        while j > 0 {
            out.push(bw[j]);
            j = back[j];
        }
        out.reverse();
        out
    }

    fn decode_best9(&self, code: &str, prev: &str) -> Vec<u32> {
        let memo_key = format!("{}\u{1}{}", code, prev);
        if let Some(v) = self.decode9_memo.borrow().get(&memo_key) {
            return v.clone();
        }
        let r = self.decode_best9_uncached(code, prev);
        let mut memo = self.decode9_memo.borrow_mut();
        if memo.len() > 128 {
            memo.clear();
        }
        memo.insert(memo_key, r.clone());
        r
    }
    fn decode_best9_uncached(&self, code: &str, prev: &str) -> Vec<u32> {
        let n = code.len();
        if n == 0 {
            return Vec::new();
        }
        let by_code = self.by_code.as_ref().unwrap();
        let single = self.legal_codes.contains(code);
        let mut dp = vec![-1e18f64; n + 1];
        dp[0] = 0.0;
        let mut back = vec![0usize; n + 1];
        let mut bw = vec![u32::MAX; n + 1];
        let mut ctx: Vec<String> = vec![String::new(); n + 1];
        ctx[0] = prev.to_string();
        for i in 0..n {
            if dp[i] <= -1e17 {
                continue;
            }
            for j in i + 1..=(n.min(i + 24)) {
                if single && !(i == 0 && j == n) {
                    continue;
                }
                let es = match by_code.get(&code[i..j]) {
                    Some(es) => es,
                    None => continue,
                };
                for &idx in es.iter().take(24) {
                    let e = &self.entries[idx as usize];
                    if single && e.syl.len() != 1 {
                        continue;
                    }
                    let sc = dp[i] + self.score(e, &ctx[i]) - 13.0 - e.syl.len() as f64
                        - if self.py_len(e) == 1 { 2.6 } else { 0.0 }
                        + if i == 0 && j == n { jp_boost(&e.word) } else { 0.0 };
                    if sc > dp[j] {
                        dp[j] = sc;
                        back[j] = i;
                        bw[j] = idx;
                        ctx[j] = format!("{}{}", ctx[i], e.word);
                    }
                }
            }
        }
        if dp[n] <= -1e17 {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut j = n;
        while j > 0 {
            out.push(bw[j]);
            j = back[j];
        }
        out.reverse();
        out
    }

    fn jianpin9(&self, code: &str, prev: &str) -> Vec<u32> {
        let l = match self.by_initials9.as_ref().and_then(|m| m.get(code)) {
            Some(l) if !l.is_empty() => l,
            _ => return Vec::new(),
        };
        let take = if code.len() <= 2 { 100 } else if code.len() == 3 { 60 } else { 40 };
        let mut out: Vec<u32> = l.iter().take(take).copied().collect();
        out.sort_by(|&a, &b| {
            self.jianpin_score9(&self.entries[b as usize], prev, code)
                .partial_cmp(&self.jianpin_score9(&self.entries[a as usize], prev, code))
                .unwrap()
        });
        out
    }
    fn jianpin_score9(&self, e: &Entry, prev: &str, code: &str) -> f64 {
        let pen = 1.8
            + if self.legal_codes.contains(code) { 4.8 } else { 0.0 }
            + (code.len() as f64 - 3.0).max(0.0) * 1.2;
        self.score(e, prev) + jp_boost(&e.word) - 0.7 * (e.wlen as f64 - 1.0) - pen
    }
    fn jianpin_reserve_ok(&self, code: &str, e: &Entry) -> bool {
        if self.legal_codes.contains(code) && code.len() >= 3 {
            return false;
        }
        e.score + jp_boost(&e.word) >= -8.8
    }

    fn syllables_of(&self, text: &str) -> Option<Vec<String>> {
        if !all_han(text) {
            return None;
        }
        if let Some(&i) = self.by_word.get(text) {
            let e = &self.entries[i as usize];
            if e.syl.len() == text.chars().count() {
                return Some(e.syl.iter().map(|&id| self.syl_str(id).to_string()).collect());
            }
        }
        let mut out = Vec::new();
        for ch in text.chars() {
            let s = ch.to_string();
            let &i = self.by_word.get(s.as_str())?;
            let e = &self.entries[i as usize];
            if e.syl.len() != 1 {
                return None;
            }
            out.push(self.syl_str(e.syl[0]).to_string());
        }
        Some(out)
    }

    /// frontBlock/exactMatch with no personal phrases (eval state).
    fn front_block(&self, key: &str, nine: bool, decode: Option<&str>) -> Vec<String> {
        let exact = self.exact_match(key, nine, decode);
        let mut out = Vec::new();
        if let Some(x) = &exact {
            out.push(x.clone());
        }
        if let Some(d) = decode {
            if exact.as_deref() != Some(d) && out.len() < 5 {
                out.push(d.to_string());
            }
        }
        out
    }
    fn exact_match(&self, key: &str, nine: bool, decode: Option<&str>) -> Option<String> {
        let jianpin_key = !nine && key.len() <= 3 && !self.legal.contains(key);
        if let Some(d) = decode {
            if !d.is_empty() && !jianpin_key {
                if let Some(syl) = self.syllables_of(d) {
                    let py: String = syl.concat();
                    if if nine { digit_code(&py) == key } else { py == key } {
                        return Some(d.to_string());
                    }
                    let mut acc = String::new();
                    for (i, sy) in syl.iter().enumerate() {
                        acc.push_str(sy);
                        if if nine { digit_code(&acc) == key } else { acc == key } {
                            return Some(d.chars().take(i + 1).collect());
                        }
                        if acc.len() > key.len() && !nine {
                            break;
                        }
                    }
                }
            }
        }
        if key.len() == 1 {
            return None; // topSingles not ported
        }
        if if nine { self.legal_codes.contains(key) } else { self.legal.contains(key) } {
            return decode.map(|d| d.to_string());
        }
        if key.len() > 3 {
            return None;
        }
        let cand: Vec<u32> = if nine {
            self.jianpin9(key, "")
        } else {
            self.by_initials
                .as_ref()
                .and_then(|m| m.get(key))
                .map(|l| l.iter().take(40).copied().collect())
                .unwrap_or_default()
        };
        let mut best: Option<u32> = None;
        let mut bs = -1e18;
        for i in cand {
            let e = &self.entries[i as usize];
            if e.wlen > 4 {
                continue;
            }
            let sc = self.score(e, "") + jp_boost(&e.word);
            if sc > bs {
                bs = sc;
                best = Some(i);
            }
        }
        match best {
            Some(i) => Some(self.entries[i as usize].word.to_string()),
            None => decode.map(|d| d.to_string()),
        }
    }

    // ---------- punctuation / symbols ----------
    fn sentence_punct(&self, t: &str) -> &'static str {
        if t.is_empty() || !all_han(t) {
            return "";
        }
        let n = t.chars().count();
        for q in ["吗", "呢", "么", "嘛"] {
            if t.ends_with(q) {
                return if n >= 3 { "？" } else { "" };
            }
        }
        for q in ["为什么", "怎么", "什么", "谁", "哪里", "哪儿", "哪个", "哪位",
                  "是不是", "有没有", "能不能", "好不好", "对不对", "行不行", "要不要",
                  "会不会", "可不可以", "难道", "何时", "多少", "几岁", "几点", "几个", "几次"] {
            if t.contains(q) {
                return if n >= 4 { "？" } else { "" };
            }
        }
        for x in ["太好了", "太棒了", "真好", "好极了", "恭喜", "加油", "救命"] {
            if n >= 3 && t.contains(x) {
                return "！";
            }
        }
        if n < 4 {
            return "";
        }
        for x in ["谢谢", "一定要", "千万", "快点", "别", "不要", "不许", "生日快乐", "新年快乐", "欢迎"] {
            if t.contains(x) {
                return "！";
            }
        }
        if t.ends_with('啊') || t.ends_with('呀') || t.ends_with('哇') || t.ends_with('啦') {
            return "！";
        }
        if (t.starts_with('太') || t.starts_with('真') || t.starts_with('好')) && t.ends_with('了') {
            return "！";
        }
        if t.starts_with("快") || t.starts_with("请勿") {
            return "！";
        }
        "。"
    }
    fn punct_variant(&self, t: &str) -> Option<String> {
        let p = self.sentence_punct(t);
        if p.is_empty() { None } else { Some(format!("{}{}", t, p)) }
    }

    fn symbol_matches(&self, key: &str, nine: bool, exact: bool) -> Vec<&'static [&'static str; 4]> {
        if key.len() < 2 {
            return Vec::new();
        }
        if !exact && key.len() < if nine { 2 } else { 3 } {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for x in tables::SYMBOLS {
            let ini = x[3];
            let mut hit = if nine {
                let ini9 = digit_code(ini);
                let full9 = digit_code(x[1]);
                if exact {
                    (key.len() >= 3 && key == ini9) || key == full9
                } else if key.len() < 4 {
                    key == ini9
                } else {
                    ini9.starts_with(key) || full9.starts_with(key)
                }
            } else if exact {
                key == ini || key == x[1]
            } else {
                ini.starts_with(key) || x[1].starts_with(key)
            };
            if hit
                && if nine { self.legal_codes.contains(key) } else { self.legal.contains(key) }
                && !(if nine { key == digit_code(x[1]) } else { key == x[1] })
            {
                hit = false;
            }
            if hit && seen.insert(x[2]) {
                out.push(x);
                if !exact && out.len() >= 3 {
                    break;
                }
            }
        }
        out
    }
    fn insert_exact_symbols(
        &self,
        cand: &mut CandMap,
        pairs: &[&[&str; 4]],
        consumed: usize,
        key: &str,
        nine: bool,
    ) -> bool {
        if pairs.is_empty() {
            return true;
        }
        let mut names: Vec<&str> = Vec::new();
        let mut syms: Vec<&str> = Vec::new();
        let mut promote = false;
        for x in pairs {
            let full = if nine { key == digit_code(x[1]) } else { key == x[1] };
            if full || x[3].len() >= 3 {
                promote = true;
            }
            if !names.contains(&x[0]) {
                names.push(x[0]);
            }
            if !syms.contains(&x[2]) {
                syms.push(x[2]);
            }
        }
        let rest = std::mem::take(&mut cand.list);
        cand.seen.clear();
        if nine && promote && !rest.is_empty() && !names.contains(&rest[0].text.as_str()) {
            let first_score = self
                .by_word
                .get(rest[0].text.as_str())
                .map(|&i| self.entries[i as usize].score)
                .unwrap_or(-99.0);
            let name_score = names
                .iter()
                .filter_map(|n| self.by_word.get(*n))
                .map(|&i| self.entries[i as usize].score)
                .fold(-99.0f64, f64::max);
            if first_score - name_score > 4.0 {
                promote = false;
            }
        }
        if promote || rest.is_empty() {
            for n in &names {
                cand.put(n, consumed);
            }
            for s in &syms {
                cand.put(s, consumed);
            }
            for c in rest {
                cand.put(&c.text, c.consumed);
            }
        } else {
            let mut it = rest.into_iter();
            let first = it.next().unwrap();
            cand.put(&first.text, first.consumed);
            for s in &syms {
                cand.put(s, consumed);
            }
            for c in it {
                cand.put(&c.text, c.consumed);
            }
        }
        true
    }
    fn append_symbols(&self, cand: &mut CandMap, pairs: &[&[&str; 4]], consumed: usize) -> bool {
        if pairs.is_empty() {
            return true;
        }
        if cand.len() == 0 {
            return false;
        }
        for x in pairs {
            cand.put(x[2], consumed);
        }
        true
    }

    // ---------- correction ----------
    fn segment_legal(&self, py: &str) -> Option<Vec<String>> {
        let n = py.len();
        if n == 0 {
            return Some(Vec::new());
        }
        let mut dp = vec![1e18f64; n + 1];
        dp[0] = 0.0;
        let mut back = vec![0usize; n + 1];
        for i in 0..n {
            if dp[i] > 1e17 {
                continue;
            }
            for j in i + 1..=(n.min(i + 6)) {
                if !self.legal.contains(&py[i..j]) {
                    continue;
                }
                let c = -((j - i) as f64).powi(2);
                if dp[i] + c < dp[j] {
                    dp[j] = dp[i] + c;
                    back[j] = i;
                }
            }
        }
        if dp[n] > 1e17 {
            return None;
        }
        let mut out = Vec::new();
        let mut j = n;
        while j > 0 {
            out.push(py[back[j]..j].to_string());
            j = back[j];
        }
        out.reverse();
        Some(out)
    }
    fn segment_units_with_illegal(&self, py: &str) -> Vec<Vec<String>> {
        let mut sets = Vec::new();
        let mut seen = HashSet::new();
        let n = py.len();
        for i in 0..n {
            for j in i + 1..=(n.min(i + 5)) {
                let chunk = &py[i..j];
                if self.legal.contains(chunk) {
                    continue;
                }
                let (pre, suf) = match (self.segment_legal(&py[..i]), self.segment_legal(&py[j..])) {
                    (Some(p), Some(s)) => (p, s),
                    _ => continue,
                };
                let mut units = pre;
                units.push(chunk.to_string());
                units.extend(suf);
                if seen.insert(units.join("'")) {
                    sets.push(units);
                }
            }
        }
        if sets.is_empty() {
            sets.push(vec![py.to_string()]);
        }
        sets
    }
    fn segment_units_damaged(&self, py: &str) -> Vec<Vec<String>> {
        let mut sets = Vec::new();
        let mut seen = HashSet::new();
        let n = py.len();
        for i in 0..n {
            for j in i + 2..=(n.min(i + 4)) {
                let (pre, suf) = match (self.segment_legal(&py[..i]), self.segment_legal(&py[j..])) {
                    (Some(p), Some(s)) => (p, s),
                    _ => continue,
                };
                let mut units = pre;
                units.push(py[i..j].to_string());
                units.extend(suf);
                if seen.insert(units.join("'")) {
                    sets.push(units);
                }
            }
        }
        sets
    }
    fn syllable_best(&self, syl: &str) -> f64 {
        self.by_py
            .get(syl)
            .and_then(|es| es.first())
            .map(|&i| self.entries[i as usize].score)
            .unwrap_or(-99.0)
    }
    fn insertion_neighbors(&self, unit: &str, nine: bool) -> Vec<String> {
        let key = format!("{}{}", if nine { "9" } else { "26" }, unit);
        if let Some(v) = self.neighbor_cache.borrow().get(&key) {
            return v.clone();
        }
        let v = self.insertion_neighbors_uncached(unit, nine);
        self.neighbor_cache.borrow_mut().insert(key, v.clone());
        v
    }
    fn insertion_neighbors_uncached(&self, unit: &str, nine: bool) -> Vec<String> {
        let mut out: Vec<String> = Vec::new();
        let mut seen = HashSet::new();
        let mut push = |s: &String, out: &mut Vec<String>| {
            if seen.insert(s.clone()) {
                out.push(s.clone());
            }
        };
        if !nine {
            if let Some(l) = self.deletion_to_legal.get(unit) {
                for s in l {
                    push(s, &mut out);
                }
            }
            if let Some(l) = self.deletion2_to_legal.get(unit) {
                for s in l {
                    push(s, &mut out);
                }
            }
        } else {
            let code = digit_code(unit);
            for i in 0..=code.len() {
                for d in '2'..='9' {
                    let c1 = format!("{}{}{}", &code[..i], d, &code[i..]);
                    if let Some(l) = self.code_to_legal.get(&c1) {
                        for s in l {
                            push(s, &mut out);
                        }
                    }
                    for j in i..=c1.len() {
                        for d2 in '2'..='9' {
                            let c2 = format!("{}{}{}", &c1[..j], d2, &c1[j..]);
                            if let Some(l) = self.code_to_legal.get(&c2) {
                                for s in l {
                                    push(s, &mut out);
                                }
                            }
                        }
                    }
                }
            }
        }
        out.retain(|s| s != unit);
        out.sort_by(|a, b| self.syllable_best(b).partial_cmp(&self.syllable_best(a)).unwrap());
        out.truncate(24);
        out
    }
    fn score_syllable_seq(&self, syls: &[String], prev: &str) -> Option<(String, f64)> {
        let n = syls.len();
        let mut dp = vec![-1e18f64; n + 1];
        dp[0] = 0.0;
        let mut back = vec![0usize; n + 1];
        let mut bw = vec![u32::MAX; n + 1];
        let mut ctx: Vec<String> = vec![String::new(); n + 1];
        ctx[0] = prev.to_string();
        for i in 0..n {
            if dp[i] <= -1e17 {
                continue;
            }
            let mut joined = String::new();
            for k in 1..=(4.min(n - i)) {
                joined.push_str(&syls[i + k - 1]);
                let es = match self.by_py.get(&joined) {
                    Some(es) => es,
                    None => continue,
                };
                for &idx in es.iter().take(24) {
                    let e = &self.entries[idx as usize];
                    if e.syl.len() != k {
                        continue;
                    }
                    if !(0..k).all(|m| self.syl_str(e.syl[m]) == syls[i + m]) {
                        continue;
                    }
                    let sc = dp[i] + self.score(e, &ctx[i]) - 4.2 - 0.25 * e.syl.len() as f64
                        - if self.py_len(e) == 1 { 2.6 } else { 0.0 };
                    if sc > dp[i + k] {
                        dp[i + k] = sc;
                        back[i + k] = i;
                        bw[i + k] = idx;
                        ctx[i + k] = format!("{}{}", ctx[i], e.word);
                    }
                }
            }
        }
        if dp[n] <= -1e17 {
            return None;
        }
        let mut words = Vec::new();
        let mut j = n;
        while j > 0 {
            words.push(self.entries[bw[j] as usize].word.to_string());
            j = back[j];
        }
        words.reverse();
        Some((words.concat(), dp[n]))
    }
    fn corrected_one(
        &self,
        units: &[String],
        prev: &str,
        nine: bool,
        orig: Option<&str>,
        allow_pair: bool,
    ) -> Option<(String, f64)> {
        if units.is_empty() || units.len() > 16 {
            return None;
        }
        let has_illegal = units.iter().any(|u| !self.legal.contains(u.as_str()));
        if units.len() == 1 && !(has_illegal && units[0].len() >= 4) {
            return None;
        }
        let mut orig_score = -1e17;
        if !has_illegal {
            if let Some((_, sc)) = self.score_syllable_seq(units, prev) {
                orig_score = sc;
            }
            if orig_score / units.len() as f64 > -3.3 {
                return None;
            }
        }
        let mut best: Option<(String, f64)> = None;
        let mut pos_best = vec![-1e17f64; units.len()];
        for i in 0..units.len() {
            for nb in self.insertion_neighbors(&units[i], nine) {
                let mut seq = units.to_vec();
                seq[i] = nb;
                if let Some((text, sc)) = self.score_syllable_seq(&seq, prev) {
                    if sc > pos_best[i] {
                        pos_best[i] = sc;
                    }
                    if Some(text.as_str()) == orig {
                        continue;
                    }
                    if best.as_ref().map(|(_, bs)| sc > *bs).unwrap_or(true) {
                        best = Some((text, sc));
                    }
                }
            }
        }
        if allow_pair && units.len() >= 4 {
            let mut order: Vec<usize> = (0..units.len()).collect();
            order.sort_by(|&a, &b| pos_best[b].partial_cmp(&pos_best[a]).unwrap());
            let np = order.len().min(4);
            for a in 0..np {
                for b in a + 1..np {
                    let (i, j) = (order[a], order[b]);
                    let ni = self.insertion_neighbors(&units[i], nine);
                    let nj = self.insertion_neighbors(&units[j], nine);
                    for x in ni.iter().take(8) {
                        for y in nj.iter().take(8) {
                            let mut seq = units.to_vec();
                            seq[i] = x.clone();
                            seq[j] = y.clone();
                            if let Some((text, sc)) = self.score_syllable_seq(&seq, prev) {
                                if Some(text.as_str()) == orig {
                                    continue;
                                }
                                if best.as_ref().map(|(_, bs)| sc > *bs).unwrap_or(true) {
                                    best = Some((text, sc));
                                }
                            }
                        }
                    }
                }
            }
        }
        let (text, sc) = best?;
        if has_illegal {
            if sc / units.len() as f64 > -14.0 {
                Some((text, sc))
            } else {
                None
            }
        } else if sc > orig_score {
            Some((text, sc))
        } else {
            None
        }
    }
    fn corrected_sentence(
        &self,
        unit_sets: &[Vec<String>],
        prev: &str,
        nine: bool,
        orig: Option<&str>,
    ) -> Option<String> {
        let key = format!(
            "{}|{}|{}",
            nine,
            prev,
            unit_sets.iter().map(|u| u.join("'")).collect::<Vec<_>>().join(";")
        );
        if let Some(v) = self.correction_memo.borrow().get(&key) {
            return v.clone();
        }
        let r = self.corrected_sentence_inner(unit_sets, prev, nine, orig);
        let mut memo = self.correction_memo.borrow_mut();
        if memo.len() > 64 {
            memo.clear();
        }
        memo.insert(key, r.clone());
        r
    }
    fn corrected_sentence_inner(
        &self,
        unit_sets: &[Vec<String>],
        prev: &str,
        nine: bool,
        orig: Option<&str>,
    ) -> Option<String> {
        if unit_sets.is_empty() {
            return None;
        }
        let first = &unit_sets[0];
        let first_legal = first.iter().all(|u| self.legal.contains(u.as_str()));
        let mut orig_score = -1e17;
        if first_legal && first.len() > 1 {
            if let Some((_, sc)) = self.score_syllable_seq(first, prev) {
                orig_score = sc;
                if orig_score / first.len() as f64 > -3.3 {
                    return None; // fluent: never correct (beam fallback not ported)
                }
            }
        }
        let mut best: Option<(String, f64)> = None;
        let mut set_score = vec![-1e17f64; unit_sets.len()];
        for (si, units) in unit_sets.iter().enumerate() {
            if let Some((text, sc)) = self.corrected_one(units, prev, nine, orig, false) {
                set_score[si] = sc;
                if best.as_ref().map(|(_, bs)| sc > *bs).unwrap_or(true) {
                    best = Some((text, sc));
                }
            }
        }
        let mut so: Vec<usize> = (0..unit_sets.len()).collect();
        so.sort_by(|&a, &b| set_score[b].partial_cmp(&set_score[a]).unwrap());
        for &t in so.iter().take(3) {
            if let Some((text, sc)) = self.corrected_one(&unit_sets[t], prev, nine, orig, true) {
                if best.as_ref().map(|(_, bs)| sc > *bs).unwrap_or(true) {
                    best = Some((text, sc));
                }
            }
        }
        let (text, sc) = best?;
        if orig_score > -1e16 && sc <= orig_score {
            return None;
        }
        Some(text)
    }
    fn insert_corrected(
        &self,
        cand: &mut CandMap,
        fixed: Option<String>,
        consumed: usize,
        decode_text: Option<&str>,
        after_exact: bool,
    ) {
        let fixed = match fixed {
            Some(f) if !cand.contains(&f) => f,
            _ => return,
        };
        let rest = std::mem::take(&mut cand.list);
        cand.seen.clear();
        let mut placed = false;
        for c in rest {
            if !placed && !after_exact && Some(c.text.as_str()) == decode_text {
                cand.put(&fixed, consumed);
                placed = true;
            }
            cand.put(&c.text, c.consumed);
            if !placed && after_exact && Some(c.text.as_str()) == decode_text {
                cand.put(&fixed, consumed);
                placed = true;
            }
        }
        if !placed {
            let rest = std::mem::take(&mut cand.list);
            cand.seen.clear();
            cand.put(&fixed, consumed);
            for c in rest {
                cand.put(&c.text, c.consumed);
            }
        }
    }

    // ---------- candidate assembly ----------
    fn syls_of_entries(&self, entries: &[u32]) -> Vec<String> {
        let mut out = Vec::new();
        for &i in entries {
            for &id in self.entries[i as usize].syl.iter() {
                out.push(self.syl_str(id).to_string());
            }
        }
        out
    }
    fn add_prefix_tiers(
        &self,
        cand: &mut CandMap,
        input: &str,
        prev: &str,
        nine: bool,
        syls: &[String],
        whole: &[u32],
    ) {
        if syls.len() < 3 {
            return;
        }
        let sum: usize = syls.iter().map(|s| s.len()).sum();
        if sum != input.len() {
            return;
        }
        let n = syls.len();
        let mut ks: Vec<usize> = vec![(n + 1) / 2, 3, 2, 1];
        ks.sort_unstable_by(|a, b| b.cmp(a));
        ks.dedup();
        for k in ks {
            if k < 1 || k >= n {
                continue;
            }
            let len: usize = syls[..k].iter().map(|s| s.len()).sum();
            if !whole.is_empty() {
                let mut sb = String::new();
                let mut need = k;
                let mut ok = true;
                for &i in whole {
                    if need == 0 {
                        break;
                    }
                    let e = &self.entries[i as usize];
                    if e.wlen as usize != e.syl.len() {
                        ok = false;
                        break;
                    }
                    let take = need.min(e.syl.len());
                    sb.extend(e.word.chars().take(take));
                    need -= take;
                }
                if ok && need == 0 && !sb.is_empty() {
                    cand.put(&sb, len);
                    continue;
                }
            }
            let pre = &input[..len];
            let dec = if nine { self.decode_best9(pre, prev) } else { self.decode_best(pre, prev) };
            if dec.is_empty() {
                continue;
            }
            let mut sb = String::new();
            let mut covered = 0;
            for &i in &dec {
                let e = &self.entries[i as usize];
                sb.push_str(&e.word);
                covered += self.py_len(e);
            }
            if covered != len || sb.is_empty() {
                continue;
            }
            cand.put(&sb, len);
        }
    }
    fn add_exact_full_words(&self, cand: &mut CandMap, input: &str, prev: &str, nine: bool) {
        if if nine { self.legal_codes.contains(input) } else { self.legal.contains(input) } {
            return;
        }
        let es = if nine {
            self.by_code.as_ref().and_then(|m| m.get(input))
        } else {
            self.by_py.get(input)
        };
        let es = match es {
            Some(es) if !es.is_empty() => es,
            _ => return,
        };
        let mut exact: Vec<u32> = es
            .iter()
            .copied()
            .filter(|&i| {
                let e = &self.entries[i as usize];
                e.syl.len() >= 2 && e.wlen as usize == e.syl.len()
            })
            .collect();
        exact.sort_by(|&a, &b| {
            self.score(&self.entries[b as usize], prev)
                .partial_cmp(&self.score(&self.entries[a as usize], prev))
                .unwrap()
        });
        for &i in exact.iter().take(6) {
            cand.put(&self.entries[i as usize].word.clone(), input.len());
        }
    }
    fn reorder_sentence(
        &self,
        out: Vec<Cand>,
        best_e: &[u32],
        decode_text: Option<&str>,
        full_len: usize,
        corrected: Option<&str>,
    ) -> Vec<Cand> {
        let decode_text = match decode_text {
            Some(d) if out.len() >= 2 && best_e.len() >= 2 => d,
            _ => return out,
        };
        let syl: usize = best_e.iter().map(|&i| self.entries[i as usize].syl.len()).sum();
        if syl < 4 {
            return out;
        }
        let mut chunk = String::new();
        let (mut chunk_len, mut chunk_syl) = (0usize, 0usize);
        for &i in best_e {
            if chunk_syl >= 2 {
                break;
            }
            let e = &self.entries[i as usize];
            chunk.push_str(&e.word);
            chunk_syl += e.syl.len();
            chunk_len += self.py_len(e);
        }
        if chunk_len >= full_len {
            return out;
        }
        if let Some(c) = corrected {
            if c != decode_text && !c.starts_with(&chunk) {
                return out;
            }
        }
        let first = &self.entries[best_e[0] as usize];
        let first_len = self.py_len(first);
        let first_syl_len = self.syl_str(first.syl[0]).len();
        let (mut whole, mut rest) = (Vec::new(), Vec::new());
        for c in out {
            let core = c.text.trim_end_matches(['。', '！', '？', '；', '…']);
            let is_whole = c.consumed >= full_len && core.chars().count() >= 4 && all_han(core);
            if is_whole {
                whole.push(c);
            } else {
                rest.push(c);
            }
        }
        if whole.is_empty() {
            return {
                let mut v = rest;
                v.extend(whole);
                v
            };
        }
        let mut res = CandMap::default();
        res.put(&chunk, chunk_len);
        if &*first.word != chunk {
            res.put(&first.word.clone(), first_len);
        }
        let first_char: String = decode_text.chars().take(1).collect();
        res.put(&first_char, first_syl_len);
        let mut alt = 0;
        for c in &rest {
            if alt >= 3 {
                break;
            }
            if c.consumed == first_len || c.consumed == first_syl_len || c.consumed == chunk_len {
                if res.put(&c.text, c.consumed) {
                    alt += 1;
                }
            }
        }
        for c in &whole {
            res.put(&c.text, c.consumed);
        }
        for c in &rest {
            res.put(&c.text, c.consumed);
        }
        res.list
    }
    fn chars_for_syllable(&self, syl: &str, limit: usize) -> Vec<String> {
        let es = match self.by_py.get(syl) {
            Some(es) => es,
            None => return Vec::new(),
        };
        let mut singles: Vec<u32> = es
            .iter()
            .copied()
            .filter(|&i| {
                let e = &self.entries[i as usize];
                e.syl.len() == 1 && e.wlen == 1
            })
            .collect();
        singles.sort_by(|&a, &b| {
            self.score(&self.entries[b as usize], "")
                .partial_cmp(&self.score(&self.entries[a as usize], ""))
                .unwrap()
        });
        let mut out: Vec<String> = Vec::new();
        for i in singles {
            let w = self.entries[i as usize].word.to_string();
            if !out.contains(&w) {
                out.push(w);
                if out.len() >= limit {
                    break;
                }
            }
        }
        out
    }
    /// Approximation of segmentDisplay/bestPy9 first syllable (fallback only).
    fn first_syl(&self, input: &str, best: &[u32], nine: bool) -> Option<String> {
        if let Some(&i) = best.first() {
            return Some(self.syl_str(self.entries[i as usize].syl[0]).to_string());
        }
        if nine {
            let jp = self.jianpin9(input, "");
            if let Some(&i) = jp.first() {
                return Some(self.syl_str(self.entries[i as usize].syl[0]).to_string());
            }
            return None;
        }
        for len in (1..=input.len().min(6)).rev() {
            if self.legal.contains(&input[..len]) {
                return Some(input[..len].to_string());
            }
        }
        None
    }

    pub fn candidates(&mut self, py: &str, prev: &str, limit: usize) -> Vec<Cand> {
        self.ensure_all();
        self.candidates_inner(py, prev, limit)
    }
    fn candidates_inner(&self, py: &str, prev: &str, limit: usize) -> Vec<Cand> {
        if py.is_empty() {
            return Vec::new();
        }
        let best_e = self.decode_best(py, prev);
        let mut decode_text: Option<String> = if best_e.is_empty() {
            None
        } else {
            Some(best_e.iter().map(|&i| &*self.entries[i as usize].word).collect())
        };
        let mut decode_consumed = py.len();
        if best_e.is_empty() && py.len() > 2 {
            for cut in (1..py.len()).rev() {
                let pre = self.decode_best(&py[..cut], prev);
                if pre.is_empty() {
                    continue;
                }
                let head: String = pre.iter().map(|&i| &*self.entries[i as usize].word).collect();
                let tail = &py[cut..];
                let mut comp: Option<u32> = None;
                let mut comp_score = -1e18;
                let mut scanned = 0;
                for (k, es) in self.by_py.range(tail.to_string()..) {
                    if !k.starts_with(tail) {
                        break;
                    }
                    let e = &self.entries[es[0] as usize];
                    let sc = self.score(e, &format!("{}{}", prev, head));
                    if sc > comp_score {
                        comp_score = sc;
                        comp = Some(es[0]);
                    }
                    scanned += 1;
                    if scanned > 300 {
                        break;
                    }
                }
                match comp {
                    Some(i) => decode_text = Some(format!("{}{}", head, self.entries[i as usize].word)),
                    None => {
                        decode_text = Some(head);
                        decode_consumed = cut;
                    }
                }
                break;
            }
        }
        let exact_syms = self.symbol_matches(py, false, true);
        let prefix_syms = self.symbol_matches(py, false, false);
        let mut cand = CandMap::default();
        for t in self.front_block(py, false, decode_text.as_deref()) {
            let cons = if Some(t.as_str()) == decode_text.as_deref() { decode_consumed } else { py.len() };
            cand.put(&t, cons);
            if let Some(pv) = self.punct_variant(&t) {
                cand.put(&pv, cons);
            }
        }
        let mut corrected26: Option<String> = None;
        if (4..=40).contains(&py.len()) && !self.legal.contains(py) {
            let junk = best_e.is_empty()
                || self.syls_of_entries(&best_e).iter().any(|s| !self.legal.contains(s.as_str()));
            let units = if junk {
                self.segment_units_with_illegal(py)
            } else {
                let mut u = vec![self.syls_of_entries(&best_e)];
                u.extend(self.segment_units_damaged(py));
                u
            };
            corrected26 = self.corrected_sentence(&units, prev, false, decode_text.as_deref());
            self.insert_corrected(
                &mut cand,
                corrected26.clone(),
                py.len(),
                decode_text.as_deref(),
                self.by_py.contains_key(py),
            );
        }
        self.add_exact_full_words(&mut cand, py, prev, false);
        let exact_sym_placed = self.insert_exact_symbols(&mut cand, &exact_syms, py.len(), py, false);
        let prefix_sym_placed = self.append_symbols(&mut cand, &prefix_syms, py.len());
        let tier_syls = if best_e.is_empty() {
            self.segment_legal(py).unwrap_or_else(|| vec![py.to_string()])
        } else {
            self.syls_of_entries(&best_e)
        };
        self.add_prefix_tiers(&mut cand, py, prev, false, &tier_syls, &best_e);
        // scored first-word / prefix / jianpin alternatives
        let mut scored: Vec<(String, f64, usize)> = Vec::new();
        for j in 1..=py.len().min(40) {
            let es = match self.by_py.get(&py[..j]) {
                Some(es) => es,
                None => continue,
            };
            let full = j == py.len();
            for &i in es.iter().take(if full { 80 } else { 8 }) {
                let e = &self.entries[i as usize];
                let part_pen = if full {
                    0.0
                } else if self.legal.contains(py) {
                    -10.0 - 0.5 * (py.len() - j) as f64
                } else {
                    -1.5 - 0.1 * (py.len() - j) as f64
                };
                let s = self.score(e, prev) - 0.4 * (e.wlen as f64 - 1.0) + part_pen
                    + if full && self.legal.contains(py) && e.syl.len() == 1 && e.wlen == 1 { 1.2 } else { 0.0 };
                scored.push((e.word.to_string(), s, j));
            }
        }
        let prefix_penalty = if self.legal.contains(py) { 14.0 } else { 5.0 };
        if py.len() >= 2 {
            let mut added = 0;
            for (k, es) in self.by_py.range(py.to_string()..) {
                if !k.starts_with(py) {
                    break;
                }
                if k.len() > py.len() {
                    let e = &self.entries[es[0] as usize];
                    scored.push((e.word.to_string(), self.score(e, prev) - prefix_penalty, py.len()));
                    added += 1;
                    if added > 400 {
                        break;
                    }
                }
            }
        }
        if py.len() >= 2 && !self.legal.contains(py) {
            if let Some(ini) = self.by_initials.as_ref().and_then(|m| m.get(py)) {
                for &i in ini.iter().take(40) {
                    let e = &self.entries[i as usize];
                    scored.push((e.word.to_string(), self.score(e, prev) + jp_boost(&e.word) - 3.6, py.len()));
                }
            }
        }
        scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap());
        for (w, _, cons) in scored {
            cand.put(&w, cons);
            if cand.len() >= limit {
                break;
            }
        }
        if py.len() >= 3 && best_e.is_empty() {
            'outer: for v in corrections(py) {
                let cb = self.decode_best(&v, prev);
                if !cb.is_empty() {
                    let joined: String = cb.iter().map(|&i| &*self.entries[i as usize].word).collect();
                    cand.put(&joined, py.len());
                    break 'outer;
                }
            }
        }
        if let Some(fs) = self.first_syl(py, &best_e, false) {
            if self.legal.contains(fs.as_str()) {
                for ch in self.chars_for_syllable(&fs, 300) {
                    cand.put(&ch, fs.len());
                }
            }
        }
        if !exact_sym_placed {
            self.insert_exact_symbols(&mut cand, &exact_syms, py.len(), py, false);
        }
        if !prefix_sym_placed && !self.append_symbols(&mut cand, &prefix_syms, py.len()) {
            for x in &prefix_syms {
                cand.put(x[2], py.len());
            }
        }
        let out = self.reorder_sentence(cand.list, &best_e, decode_text.as_deref(), py.len(), corrected26.as_deref());
        let cap = (limit + 4).max(320);
        out.into_iter().take(cap).collect()
    }

    pub fn candidates9(&mut self, code: &str, prev: &str, limit: usize) -> Vec<Cand> {
        self.ensure_all();
        self.candidates9_inner(code, prev, limit)
    }
    fn candidates9_inner(&self, code: &str, prev: &str, limit: usize) -> Vec<Cand> {
        if code.is_empty() {
            return Vec::new();
        }
        let best = self.decode_best9(code, prev);
        let jp = if code.len() >= 2 { self.jianpin9(code, prev) } else { Vec::new() };
        let decode_text: Option<String> = if best.is_empty() {
            None
        } else {
            Some(best.iter().map(|&i| &*self.entries[i as usize].word).collect())
        };
        let exact_syms = self.symbol_matches(code, true, true);
        let prefix_syms = self.symbol_matches(code, true, false);
        let mut cand = CandMap::default();
        for t in self.front_block(code, true, decode_text.as_deref()) {
            cand.put(&t, code.len());
            if let Some(pv) = self.punct_variant(&t) {
                cand.put(&pv, code.len());
            }
        }
        let mut corrected9: Option<String> = None;
        if (6..=40).contains(&code.len()) && !self.legal_codes.contains(code) && !best.is_empty() {
            let base = self.syls_of_entries(&best);
            let mut units = vec![base.clone()];
            for i in 0..base.len() {
                for k in 2..=3 {
                    if i + k <= base.len() {
                        let mut u: Vec<String> = base[..i].to_vec();
                        u.push(base[i..i + k].concat());
                        u.extend(base[i + k..].iter().cloned());
                        units.push(u);
                    }
                }
            }
            corrected9 = self.corrected_sentence(&units, prev, true, decode_text.as_deref());
            let has_code = self.by_code.as_ref().map(|m| m.contains_key(code)).unwrap_or(false);
            self.insert_corrected(&mut cand, corrected9.clone(), code.len(), decode_text.as_deref(), has_code);
        }
        self.add_exact_full_words(&mut cand, code, prev, true);
        if best.is_empty() || code.len() <= 3 {
            let mut reserved = 0;
            for &i in &jp {
                if reserved >= 3 {
                    break;
                }
                let e = &self.entries[i as usize];
                if !self.jianpin_reserve_ok(code, e) {
                    continue;
                }
                if cand.put(&e.word.clone(), code.len()) {
                    reserved += 1;
                }
            }
        }
        let exact_sym_placed = self.insert_exact_symbols(&mut cand, &exact_syms, code.len(), code, true);
        let prefix_sym_placed = self.append_symbols(&mut cand, &prefix_syms, code.len());
        if best.is_empty() && code.len() > 2 {
            for cut in (1..code.len()).rev() {
                let pre = self.decode_best9(&code[..cut], prev);
                if pre.is_empty() {
                    continue;
                }
                let sb: String = pre.iter().map(|&i| &*self.entries[i as usize].word).collect();
                let tail = &code[cut..];
                let mut assoc: Vec<(String, f64)> = Vec::new();
                if let Some(by_code) = self.by_code.as_ref() {
                    for (k, es) in by_code.range(tail.to_string()..) {
                        if !k.starts_with(tail) {
                            break;
                        }
                        if k.len() > tail.len() {
                            let e = &self.entries[es[0] as usize];
                            assoc.push((e.word.to_string(), self.score(e, &format!("{}{}", prev, sb))));
                            if assoc.len() > 300 {
                                break;
                            }
                        }
                    }
                }
                assoc.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap());
                for (w, _) in assoc {
                    cand.put(&format!("{}{}", sb, w), code.len());
                    if cand.len() >= 8 {
                        break;
                    }
                }
                if cand.len() == 0 {
                    cand.put(&sb, cut);
                }
                break;
            }
        }
        let tier_syls = self.syls_of_entries(&best);
        self.add_prefix_tiers(&mut cand, code, prev, true, &tier_syls, &best);
        let mut scored: Vec<(String, f64, usize)> = Vec::new();
        if let Some(by_code) = self.by_code.as_ref() {
            for j in 1..=code.len().min(24) {
                let es = match by_code.get(&code[..j]) {
                    Some(es) => es,
                    None => continue,
                };
                let full = j == code.len();
                for &i in es.iter().take(if full { 80 } else { 8 }) {
                    let e = &self.entries[i as usize];
                    let part_pen = if full {
                        0.0
                    } else if self.legal_codes.contains(code) {
                        -10.0 - 0.5 * (code.len() - j) as f64
                    } else {
                        -1.5 - 0.1 * (code.len() - j) as f64
                    };
                    let s = self.score(e, prev) - 0.4 * (e.wlen as f64 - 1.0) + part_pen
                        + if full && self.legal_codes.contains(code) && e.syl.len() == 1 && e.wlen == 1 {
                            1.2
                        } else {
                            0.0
                        };
                    scored.push((e.word.to_string(), s, j));
                }
            }
        }
        for &i in &jp {
            let e = &self.entries[i as usize];
            scored.push((e.word.to_string(), self.jianpin_score9(e, prev, code), code.len()));
        }
        if best.is_empty() {
            let mut added = 0;
            if let Some(by_code) = self.by_code.as_ref() {
                for (k, es) in by_code.range(code.to_string()..) {
                    if !k.starts_with(code) {
                        break;
                    }
                    if k.len() > code.len() {
                        let e = &self.entries[es[0] as usize];
                        scored.push((e.word.to_string(), self.score(e, prev) - 5.5, code.len()));
                        added += 1;
                        if added > 300 {
                            break;
                        }
                    }
                }
            }
        }
        scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap());
        for (w, _, cons) in scored {
            cand.put(&w, cons);
            if cand.len() >= limit {
                break;
            }
        }
        if let Some(fs) = self.first_syl(code, &best, true) {
            if self.legal.contains(fs.as_str()) {
                for ch in self.chars_for_syllable(&fs, 300) {
                    cand.put(&ch, fs.len());
                }
            }
        }
        if !exact_sym_placed {
            self.insert_exact_symbols(&mut cand, &exact_syms, code.len(), code, true);
        }
        if !prefix_sym_placed && !self.append_symbols(&mut cand, &prefix_syms, code.len()) {
            for x in &prefix_syms {
                cand.put(x[2], code.len());
            }
        }
        let out = self.reorder_sentence(cand.list, &best, decode_text.as_deref(), code.len(), corrected9.as_deref());
        let cap = (limit + 4).max(320);
        out.into_iter().take(cap).collect()
    }
}

fn corrections(py: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let b = py.as_bytes();
    for i in 0..b.len().saturating_sub(1) {
        let mut c = b.to_vec();
        c.swap(i, i + 1);
        let s = String::from_utf8(c).unwrap();
        if !out.contains(&s) {
            out.push(s);
        }
    }
    for i in 0..b.len() {
        let s = format!("{}{}", &py[..i], &py[i + 1..]);
        if !out.contains(&s) {
            out.push(s);
        }
    }
    out.retain(|s| s != py);
    out
}
