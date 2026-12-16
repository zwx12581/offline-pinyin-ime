# 离线拼音输入法 (Offline Pinyin IME)

安卓拼音输入法，**全部本地离线**：打字内容不上传、不联网（联网开关默认关闭，开启也仅后台更新模型）。
为解决主流输入法「首选同音错字、热词抢第一、隐私不可控」而做。

当前版本：**v2.3.3**（versionCode 14，arm64-v8a，minSdk 26 / Android 8+）

![截图占位](docs/screenshot.png)
<!-- TODO: 真机截图后替换 docs/screenshot.png -->

## 功能

### 核心联想
- 拼音整句解码：拼音格 Viterbi + 词频（15 万词库）+ bigram 上下文语言模型 + 功能词规则（的/地/得、在/再、他/她/它）
- 排序权重：**个人选词记忆（最高）> 上下文语言模型 > 基础词频 > 联网热词（权重封顶，永不抢第一）**
- 模糊音：平翘舌 zh/z·ch/c·sh/s、n/l、前后鼻音 in/ing·en/eng·an/ang、f/h（设置页可开关）
- 拼音纠错（字母错位自动纠）、简拼/首字母（如 `bjdx` → 北京大学）、中英混输（英文候选自动出现）
- 滑行输入（26 键滑动成词，中文拼音+英文）、候选展开页

### 键盘与输入方式
- 26 键 / 9 键九宫格一键切换；符号键盘；数字键盘；**计算器键盘**（算式出结果上屏）
- 手写：离线笔画模板匹配（3,996 常用字内置）；停笔 2 秒自动上屏首选字（设置可关、可调 0.5–4 秒），停笔期间可点候选行改选
- 语音：sherpa-onnx + **SenseVoiceSmall** int8 模型内置，完全离线，带标点
- 空格键左右滑移光标；退格长按连删、左滑批量删整句
- **长按浮窗选字（百度式）**：9键长按任意键，左上方弹出圆角浮窗（该键数字+大小写字母，如 2 键为 2/a/b/c/A/B/C），手指不松开左滑逐个高亮、右滑返回，松手上屏，下滑取消；26键长按字母键浮窗为数字+带音调拼音/符号（如 e 键 3/#/ē/é/ě/è）
- 游戏键盘模式（紧凑布局 + 快捷喊话短语）
- 皮肤仿经典布局配色（自绘素材）：浅色 / 深色 / 跟随系统
- 按键音效可关；震动强度滑杆可调；键盘高度滑杆可调（70%–140%，9键/26键生效，记住设置）

### 工具
- 剪贴板历史（本地保存、长按删除、一键清空）
- 快捷短语/常用语（自定义添加，一键上屏）
- Emoji 表情面板
- 个人词库备份导出/导入（本地文件：选词记忆+短语+设置）

### 隐私与安全
- **智能联想为纯本地模型**：本地二元语言模型+词库+个人学习都在手机上计算，不需要联网；输入内容、使用习惯、隐私绝不上传
- **联网开关默认关闭**，关闭时零网络请求；开启需手动确认，仅用于后台更新模型/词库（SHA-256 校验、失败回滚、可选仅 WiFi）
- **密码框自动切英文键盘**：不联想、不记录、不学习
- **本地密码库**：像浏览器密码管理器，Android Keystore AES-256-GCM 加密、指纹/锁屏密码解锁后查看/修改/删除，可从键盘一键填充；只存本机、绝不联网同步、绝不明文存储
- 无广告、无统计 SDK

## 安装

1. 从 [Releases](../../releases) 下载 `offline-pinyin-ime.apk`（约 175MB，大头是离线语音模型）
2. 传到手机点击安装（允许未知来源）
3. 打开「离线拼音输入法」→「1. 启用输入法」在系统设置打开开关 →「2. 切换到本输入法」选中
4. 语音：在 App 里授予录音权限
5. 键盘底栏：符号 / 123 / 空格（拼音，长按语音）/ 中英 / 换行；候选栏左侧显示拼音串、右侧 ∨ 展开候选；工具栏：手写 / 语音 / 9键⇄26键 / 剪贴板 / 短语 / 表情 / 计算 / 游戏 / 密码库

覆盖安装升级保留个人词库与设置（同签名）。

## 构建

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
- **MakeMeAHanzi** 笔画数据 — LGPL / Arphic 字体数据条款。https://github.com/skishore/makemeahanzi
- **Noto Sans CJK SC**（子集内置，约 2.8MB）— SIL Open Font License 1.1，
  许可证全文见 APK 内 assets/FONT-LICENSE.txt。https://github.com/notofonts/noto-cjk
- 皮肤与图标为自绘，未使用任何第三方输入法素材或商标。

## 许可证

本项目源码以 MIT License 发布，见 [LICENSE](LICENSE)。第三方组件遵循各自许可证（见上）。

## 已知局限

- 手写为笔画模板匹配（非神经网络），连笔/笔顺乱时识别率有限
- 9 键整句解码弱于 26 键
- 仅 arm64-v8a
- 个别同音整句仍可能错，手动选词一次后本地记忆会纠正

## 雾凇词库版（rimeice 分支，v2.7.8-rimeice 预发布）

单独分支构建，不影响 master 现版。词库在现版基础上合并雾凇拼音
rime-ice（8105/base/ext 筛选新增约 23.2 万条，共 387,248 条）。
词库数据按 GPL-3.0 分发，来源与协议声明见 `NOTICE-rimeice.md`
与 `LICENSE-GPL-3.0.txt`；App 代码仍为 MIT。
包名为 `com.zwx.ime.rimeice`、应用名「离线拼音·雾凇」，可与现版
（`com.zwx.ime`）双装共存，各自在系统设置里启用、切换；两版数据
（个人词库/设置/密码库）互不共享。雾凇版不走在线模型更新，
词库随安装包更新。
