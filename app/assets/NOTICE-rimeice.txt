# 雾凇词库版声明（rimeice 分支 / v2.7.8-rimeice 预发布）

本分支在现版 v2.7.7 基础上单独构建，**不影响 master 现版**。

## 词库来源与协议

- 新增词条来自雾凇拼音 rime-ice：https://github.com/iDvel/rime-ice
  （commit a324536，cn_dicts/8105.dict.yaml、base.dict.yaml、ext.dict.yaml）
- rime-ice 词库协议：**GPL-3.0**，许可证全文见 `LICENSE-GPL-3.0.txt`
- 合并后的词库数据文件（`data/lexicon-rimeice.tsv` 及打包的
  `app/assets/lexicon.tsv.gz`）按 **GPL-3.0** 分发；本 App 代码本身
  仍为 MIT（见 `LICENSE`）。APK 整体分发时须遵守 GPL-3.0 对词库
  部分的要求（保留本声明与许可证、提供对应源码）。
- 用户于 2026-12-16 明确同意处理上述词典文本文件。

## 合并方式（data/build_lexicon_rimeice.py）

- 现版 v2.7.7 词库原样保留（排序已验证）；
- 新增 rime-ice 中现版没有的词条：8105 全部、base 权重≥1000、
  ext 词长≤3（ext 权重全为默认值 100、无词频信息；全量 89 万条
  导入会撑爆手机内存与启动时间，故筛选）；
- 权重转 logfreq 按 109,797 条重叠词条校准：
  `logfreq = log(weight) - 22.76`；
- 拼音音节不合法、音节数≠字数、非汉字词条丢弃。
- 结果：155,343 → 387,248 条（新增 8105:632 / base:158,185 /
  ext:73,088）。
