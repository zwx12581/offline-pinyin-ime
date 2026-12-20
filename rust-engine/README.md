# rust-engine（Rust引擎版原生候选引擎）

Java `Engine.java`（v2.7.36）候选引擎的 Rust 实现，`rust` 分支通过 JNI
（`src/lib.rs` + `src/com/zwx/ime/RustEngine.java`）接入 APK：核心解码与
候选排序走原生库，个人学习/短语/候选治理在 Java 层叠加，失败回退 Java。
桌面 bin 仍可同测试集对比。

## 已移植
词库/bigram 加载、EXTRA/POLY 表、常用字加成、score()（词频+搭配+bigram+
上下文规则）、模糊音（zh/z、ch/c、sh/s、前后鼻音）、26键/9键 Viterbi 整句
解码、front block/精确匹配、前缀分层、精确全词、前缀补全、简拼（26+9）、
漏字母纠错（单改+双改，无 beam 极端兜底）、整句重排、符号名、标点变体、
单字兜底、neighbor/correction/decode9 三个缓存。
常量表（LEGAL/COMMON/EXTRA/POLY/SYMBOLS/JP_BOOST）由 `gen_tables.py`
从 Engine.java 自动抽取到 `src/tables.rs`，保证与 Java 逐字一致。

## 未移植（由 Java 层保留/叠加，功能不缺失）
个人学习/个人短语/自造词、候选治理（置顶/降权/纠错账本）、联想、英文、
五笔/笔画、滑行、手写、分隔符/强制音节、segmentDisplay/bestPy9 显示逻辑。

## 复现
```sh
python3 gen_tables.py
cargo build --release
./target/release/rust-engine ../app/assets/lexicon.tsv.gz ../app/assets/bigram.tsv.gz bench/cases.tsv 30
# Java 对照（仓库根目录）：
javac -encoding UTF-8 -d /tmp/rtest src/com/zwx/ime/Engine.java rust-engine/bench/Bench.java
java -Dfile.encoding=UTF-8 -cp /tmp/rtest Bench app/assets/lexicon.tsv.gz app/assets/bigram.tsv.gz rust-engine/bench/cases.tsv 30
```
`bench/cases.tsv` 为 data/TopHitTest.java 的 69 例固定集（程序抽取）。
QUERY = 69 例重复 30 轮；PREFIX = 292 个互不重复的逐键前缀各查一次。
