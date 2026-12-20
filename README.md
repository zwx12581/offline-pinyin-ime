# 离线拼音输入法 · Offline Pinyin IME

**完全离线 · 保护隐私 · 本地存储 · 输入不上云**

安卓拼音输入法，全部本地离线运行：打字内容、使用习惯、密码都不外传、不上传。
为解决主流输入法「首选同音错字、热词抢第一、隐私不可控」而做。
*An offline Android pinyin input method (IME) with privacy-first local storage — your typing never leaves your phone.*

[![Latest Release](https://img.shields.io/github/v/release/zwx12581/offline-pinyin-ime)](https://github.com/zwx12581/offline-pinyin-ime/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## ⬇️ 下载 Download

| 版本 | 说明 | 下载 |
|---|---|---|
| **标准版** `com.zwx.ime` | MIT 许可，词库精简，联网仅更新词库/模型（不带输入内容） | [Releases 下载](../../releases/latest) |
| **雾凇版** `com.zwx.ime.rimeice` | 合并雾凇拼音 rime-ice 大词库（约 38.7 万条），词库 GPL-3.0 | [Releases 下载](../../releases)（带 `-rimeice` 后缀） |
| **Rust引擎版** `com.zwx.ime.rust` | 雾凇词库 + Rust 原生候选引擎（核心解码/排序在原生库，个人学习与候选治理与雾凇版一致） | [Releases 下载](../../releases)（带 `-rust` 后缀） |

三版可多装共存，数据互不共享。覆盖安装升级保留个人词库与设置（同签名）。
系统要求：Android 8+（minSdk 26），arm64-v8a。安装包约 180MB，大头是离线语音模型。

## 界面示意 UI Preview

> 以下为按应用实际布局与配色渲染的界面示意图。

| 九宫格 9-key | 26 键 | 漏字母纠错 | 保护隐私 · 本地存储 |
|---|---|---|---|
| ![九宫格](docs/screenshots/nine-key.png) | ![26键](docs/screenshots/twenty-six-key.png) | ![漏字母纠错](docs/screenshots/typo-correction.png) | ![隐私本地存储](docs/screenshots/privacy-local.png) |

![键盘皮肤](docs/screenshots/skins.png)

*键盘皮肤（界面示意）：经典白 / 深空黑 / 护眼米 / 清新蓝 / 少女粉 / 石墨灰，设置里换，重启不丢；默认跟随系统深/浅色。*

## ✨ 功能 Features

### 核心联想
- **整句联想首选优先**：拼音格 Viterbi 解码 + 词频 + bigram 上下文语言模型 + 功能词规则（的/地/得、在/再、他/她/它）
- **排序权重**：个人选词记忆（本地学习，最高）> 上下文语言模型 > 基础词频 > 联网热词（权重封顶，永不抢第一）
- **漏字母整句纠错**：打字漏掉一个字母（如 `woxangni`），后台按整句意思预测更正，首选显示「我想你」；打对的句子不误改
- **九宫格简拼**：常用短语/整句简拼（如 `996` → 谢谢你），单指九宫格快打优化
- 模糊音（平翘舌、n/l、前后鼻音、f/h，设置可开关）、拼音纠错、简拼/首字母（如 `bjdx` → 北京大学）、中英混输
- **英文联想（abc 开关）**：26 键底栏 `abc` 键切换英文单词联想，设置落盘保存，重启手机仍保持，直到手动改回
- 滑行输入（26 键）、候选展开页、个人短语学习与前缀预测（纯本地）

### 键盘与输入方式
- **6 款键盘皮肤**：经典白、深空黑（OLED 省电）、护眼米、清新蓝、少女粉、石墨灰，设置里带色块预览切换，永久保存；也可跟随系统深/浅色；**长按回车键（800ms，带进度填充防误触）或点候选栏 ⚙ 打开设置中心**
- **9 键九宫格 / 26 键**一键切换，经典布局配色（自绘素材）；符号 / 数字 / **计算器键盘**
- **手写**：离线笔画模板匹配（3,996 常用字）；停笔自动上屏首选（可关、可调时）
- **离线语音**：sherpa-onnx + SenseVoiceSmall int8 模型内置，完全离线，带标点
- **五笔 86 / 笔画**输入
- 长按浮窗选字（9 键长按滑选数字/大小写字母；26 键长按选数字/带调拼音/符号）
- 空格滑移光标、退格长按连删、左滑批量删；键盘弹出与拼音/候选行即时显示优化
- 浅色 / 深色 / 跟随系统；按键音、震动强度、键盘高度（70%–140%）可调并记住
- 游戏键盘模式（紧凑布局 + 快捷喊话短语）

### 工具
- 剪贴板历史（本地保存、长按删除、一键清空）
- 快捷短语/常用语、Emoji 表情面板
- 个人词库备份导出/导入（本地文件）

## 🔒 保护隐私 · 本地存储 Privacy & Local Storage

- **输入不上云**：智能联想是纯本地模型——词库、语言模型、个人学习都在手机上计算；输入内容、使用习惯、隐私绝不上传
- **本地存储**：个人词库、选词记忆、短语、剪贴板、设置全部存在本机，不同步、不外传
- **联网边界**：联网仅用于后台更新词库/模型，请求不携带任何输入内容、个人词库或使用习惯（SHA-256 校验、失败回滚）；雾凇版不走在线更新
- **密码框保护**：自动切英文键盘，不联想、不记录、不学习
- **本地密码库**：Android Keystore AES-256-GCM 加密、指纹/锁屏解锁查看填充，只存本机、绝不联网同步、绝不明文存储
- **无广告、无统计 SDK**

## 安装 Install

1. 从 [Releases](../../releases) 下载 APK（标准版或雾凇版）
2. 传到手机点击安装（允许未知来源）
3. 打开应用 →「1. 启用输入法」在系统设置打开开关 →「2. 切换到本输入法」选中
4. 语音：在应用里授予录音权限
5. 键盘底栏：符号 / 123 / 空格（长按语音）/ 中英 / 换行；工具栏：手写 / 语音 / 9键⇄26键 / 剪贴板 / 短语 / 表情 / 计算 / 游戏 / 密码库

## 常见问题 FAQ

**真的完全离线吗？**
打字、联想、纠错、手写、语音识别全部在本机运行。仅词库/模型更新会联网，且不发送任何输入内容；不需要可以不开。

**和百度/搜狗输入法有什么不同？**
首选词按整句语义和你的本地记忆排序，热词不抢第一；没有广告和云端画像；个人数据只存本地。

**九宫格好用吗？**
为单指九宫格优化：简拼整句、漏键纠错、拼音行逐键即时显示、左侧音节栏点选。

**两个版本选哪个？**
日常用标准版即可；想要更大词库选雾凇版；想试原生引擎选 Rust引擎版（与雾凇版同词库同功能，候选计算走 Rust 原生库，加载失败自动回退内置引擎）。三版可同时装、随时切换，数据互不共享。

## 构建 Build

```bash
# 需要 JDK 17 + Android SDK 34（build-tools 34.0.0），路径见 build.sh 中 tools/ 约定
./build.sh
```

说明：
- 语音模型 `app/assets/sensevoice.int8.onnx`（229MB）与 sherpa-onnx 原生库**不进 git 历史**。
  获取：SenseVoiceSmall int8 ONNX 见 sherpa-onnx 模型发布（k2-fsa/sherpa-onnx releases，
  `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`），解压后将 `model.int8.onnx`
  放为 `app/assets/sensevoice.int8.onnx`、`tokens.txt` 放 `app/assets/`；
  原生库 `libsherpa-onnx-jni.so`/`libonnxruntime.so`（arm64-v8a）放 `app/lib/arm64-v8a/`。
  也可以直接下载 Release 的 APK 使用，无需自己构建。
- 签名：`build.sh` 首次构建自动生成本地 `keystore.jks`（已在 .gitignore，**切勿提交签名私钥**）。
- 词库/语言模型/手写数据生成脚本在 `data/`（build_lexicon.py / build_lm.py / build_hw.py）。

## 第三方声明 / Third-party notices

- **SenseVoiceSmall by FunAudioLLM / Alibaba Group** — 语音识别模型权重，
  FunASR Model License v1.1（允许商用/分发，须署名并保留模型名）。
  模型卡：https://huggingface.co/FunAudioLLM/SenseVoiceSmall
  许可证：https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE
- **sherpa-onnx**（k2-fsa）— Apache License 2.0。https://github.com/k2-fsa/sherpa-onnx
- **jieba** 词库 — MIT License。https://github.com/fxsjy/jieba
- **pypinyin** 多音字读音数据 — MIT License。https://github.com/mozillazg/python-pinyin
- **Tatoeba** 中文例句语料（bigram 训练）— CC-BY 2.0 FR。https://tatoeba.org
- **rime-wubi 五笔86码表**（rime/rime-wubi）— LGPL-3.0。https://github.com/rime/rime-wubi
- **rime-ice 雾凇拼音词库**（雾凇版）— GPL-3.0，声明见 `NOTICE-rimeice.md` 与 `LICENSE-GPL-3.0.txt`（rimeice 分支）。https://github.com/iDvel/rime-ice
- **MakeMeAHanzi** 笔画数据 — LGPL / Arphic 字体数据条款。https://github.com/skishore/makemeahanzi
- **Noto Sans CJK SC**（子集内置，约 2.8MB）— SIL Open Font License 1.1，
  许可证全文见 APK 内 assets/FONT-LICENSE.txt。https://github.com/notofonts/noto-cjk
- 皮肤与图标为自绘，未使用任何第三方输入法素材或商标。

## 许可证 License

本项目源码以 MIT License 发布，见 [LICENSE](LICENSE)。雾凇版词库数据按 GPL-3.0 分发；其余第三方组件遵循各自许可证（见上）。

## 已知局限

- 手写为笔画模板匹配（非神经网络），连笔/笔顺乱时识别率有限
- 仅 arm64-v8a
- 个别同音整句仍可能错，手动选词一次后本地记忆会纠正

---

**关键词 Keywords**：离线输入法 · 拼音输入法 · 九宫格输入法 · 26键 · 保护隐私 · 本地存储 · 输入不上云 · 整句联想 · 漏字母纠错 · 离线语音 · 手写输入 · 五笔 · 安卓输入法 · offline pinyin IME · Android input method · privacy keyboard · local storage · Chinese keyboard · nine-key · T9 · speech recognition
