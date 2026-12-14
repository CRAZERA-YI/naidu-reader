<p align="center">
  <img src="./icon.jpeg" alt="奶读 Icon" width="136" style="border-radius: 28px;" />
</p>

<h1 align="center">奶读 (NaiDu)</h1>

<p align="center">
  一款极致丝滑的 <b>Android &amp; iOS 通用小说阅读器 &amp; 多语种学习阅读器</b>（一键切换纯净通用阅读模式）<br/>
  支持 <b>英 / 日 / 韩 / 德 / 西 / 法 / 葡 / 意 / 俄 / 中</b> 十语种原版阅读与自由互译 · 离线词包按需下载 · <b>内置小雅/超文双音色极速离线 AI 听书</b>（Android 安装包 ~42.2 MB）<br/>
  <b>TXT / Markdown / EPUB</b> 小说式 120fps 左右翻页 · <code>Intl.Segmenter</code> 智能分词双击查词 · 多语原声发音 · SM-2 单词本与随身磨耳朵<br/>
  iOS 端内置 <b>免费 Apple ID 自签 + SideStore 每日自动续签守护中心</b>（无需 MacBook 与付费开发者账号）
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(Kotlin%20%2B%20Compose)-2E5E4E?style=flat-square" alt="Android 8.0+"/>
  <img src="https://img.shields.io/badge/iOS-16.0%2B%20(SwiftUI%20%2B%20SideStore)-007AFF?style=flat-square" alt="iOS 16.0+"/>
  <img src="https://img.shields.io/badge/Languages-10%20Languages%20%2B%20On--Demand%20Offline%20Packs-D9822B?style=flat-square" alt="10 Languages"/>
  <img src="https://img.shields.io/badge/Offline%20AI%20TTS-XiaoYa%20%26%20ChaoWen%20Dual--Engine-6A4C93?style=flat-square" alt="Offline AI TTS"/>
</p>

---

## 核心特性

### 1. 现代化书架、通用阅读与小说式分页
- **现代化极简书架**：采用现代卡片与低饱和视觉排版，支持 **三列封面网格书架**、**自定义子书架分类管理** 以及多维排序（最近阅读 / 最近导入 / 书名 / 阅读进度 / 作者）。
- **纯净通用阅读模式**：支持在设置中一键 **隐藏 / 恢复单词本模块**，瞬间化身纯净通用小说阅读器；关闭单词本后，在阅读正文中 **双击任意句子即可直接从该句开始 AI 听书**。
- **支持格式**：**TXT**（`juniversalchardet` 自动检测 UTF-8 / UTF-16 / GBK / GB18030，智能识别中英文章节与大文件分段）、**Markdown (`.md`)**（标题、引用、粗斜体、代码块、表格、列表、图片渲染与目录生成）、**EPUB 2 & EPUB 3**（解析封面、元信息、真实章节目录 `nav.xhtml` / `toc.ncx` 与内嵌插图）。
- **丝滑 5 种左右翻页动画**：采用双层 GPU 合成横向多栏分页（禁止上下误滑），支持 **覆盖翻页 / 仿真翻页 / 平滑平移 / 淡入淡出 / 无动画** 实时切换，跨章自动无缝衔接。
- **贴心阅读操控**：
  - 单击左侧 30% 上一页、右侧 30% 下一页、中间 40% 呼出菜单；外语学习模式下 **双击单词查词**、纯净阅读模式下 **双击句子直接开听**，互不误触翻页。
  - **硬件音量键翻页**（可自由开关，翻页时自动拦截系统音量弹窗）。
  - **自动翻页**（支持 2–60 秒自定义间隔，运行中自动保持屏幕常亮，查词或呼出菜单时自动暂停计时）。
  - **4 套阅读主题**（羊皮纸 / 纯净白 / 护眼绿 / 柔和夜）+ 实时调节字号、行距、边距、衬线/无衬线/等宽字体。
  - 支持直接从微信 / QQ / 文件管理器选择「用奶读打开」，并内置 3 篇示例文档（MD / EPUB / TXT）开箱体验。

### 2. 十语种智能分词查词 & 按需离线词包 & 多语原声发音
- **十语种全栈覆盖**：支持 **英语 (`EN`)、日语 (`JA`)、韩语 (`KO`)、德语 (`DE`)、西班牙语 (`ES`)、法语 (`FR`)、葡萄牙语 (`PT`)、意大利语 (`IT`)、俄语 (`RU`)、简体中文 (`ZH`)**：
  - 导入书籍时 `< 0.4ms` 自动识别原文语种；阅读顶栏支持一键切换 **「原文语种 → 目标译入语种」**（支持任意两门语种双向互译）。
  - WebView 内置 **`Intl.Segmenter` 原生无空格日/汉分词**（完美兼容日语 `<ruby>` 振假名排版）、法/意 `l'/d'/qu'` 省音智能切分，以及 **`4.5ms` 帧预算时间切片渐进式生词高亮**，万字长章保持满帧 120fps 零掉帧。
  - 内置 **10 语种形态学词形还原引擎**：日语五段/一段/サ变/形容词活用（如 `食べました → 食べる`）、韩语 30+ 助词剥离与 `~하다` 用言还原（如 `도서관에서 → 도서관`）、德语变音复数与第二分词、西/法/葡/意动词变位、俄语词格还原。
- **精简一体化打包 + 按需下载离线词典包 (`.zdb`)**：
  - 正式版 APK 经 R8 混淆压缩与 ART Baseline Profile 优化后约 **~42.2 MB**，开箱即内置 **41,106 词条 + 33,867 词形还原** ECDICT 英汉/汉英离线词库及 **小雅 / 超文双音色极速离线 AI 语音引擎**。
  - 日、韩、德、西、法、葡、意、俄 8 大语种离线词包（每包约 1.5–2.2 MB，含 2.8 万–3.1 万高频词条、日语假名读音与 JLPT 标签、韩语汉字词溯源及活用词形表）支持在设置或阅读器内 **按需一键下载 / 随时卸载**（四镜像自动容错：Gitee Raw → jsDelivr CDN → GitHub Raw → GitHub Release），亦支持从本地导入自定义 `.zdb / .db` 词库。
- **长按划句互译 & AI 语境语法精讲**：内置有道多语词典 + 有道双向互译（含双跳桥接）+ MyMemory + Google 自动容错，并支持选配 **DeepSeek / 通义千问 / OpenAI** 等兼容接口获取针对日韩助词活用与欧洲语种变位的语境精讲。
- **多语种纯正原声发音**：支持英（美/英双音）、日、韩、德、西、法、葡、俄等语种纯正音频播报并自动缓存到本地（上限 50MB），断网未缓存时自动切换对应语种系统离线 TTS。

### 3. 单词本 2.0 & 多模式记忆复习系统
- **完整单词详情页 & 多原句溯源**：复用完整词典内容（美/英双音、柯林斯双解、搭配词族）；在多本书/多章节反复遇到同一生词时自动累计 **遇词次数** 并追加多条阅读原句，支持点击原句 **一键回跳原书对应章节**。
- **速览遮罩（红膜自测）& 高效管理**：列表一键切换「遮中文 / 遮英文」速刷自测；支持按状态（待复习 / 顽固词 / 星标 / 已掌握）、**来源书籍 / 自定义分组 / 考纲级别**多维筛选与 6 种排序；长按进入批量管理；支持 **粘贴/文件批量导入词表**（离线词库自动补全）及导出 **CSV（Excel / Anki）** 与 **Markdown**。
- **5 大主动复习模式**（支持按待复习 / 顽固词 / 星标 / 指定书籍 / 全部定制范围与词量）：
  1. **记忆卡片（SM-2 遗忘曲线）**：美/英双发音 + 可遮挡阅读原句 + 四档动态间隔评分。
  2. **释义四选一**：快速检验词义辨析。
  3. **拼写默写**：听真人发音 + 看释义/挖空原句拼写，支持提示字母与逐字红绿纠错比对。
  4. **听音辨义**：隐藏拼写盲听美/英发音选义，同步练听力反射。
  5. **原句填空（Cloze）**：直接拿读过的书里真实原句挖空目标词完形训练。
- **随身磨耳朵（单词电台）**：支持设置每词重复遍数、停顿秒数、英美发音交替与连读原句，适合通勤/睡前听词巩固。
- **学习统计与阅读器双向联动**：今日目标进度条与连续打卡天数（Streak）、掌握度分布条、**近 28 天学习热力图**、**未来 7 天 SM-2 复习负载预测**、顽固词榜；阅读正文中自动按掌握度**分级标亮**生词（待复习/顽固词醒目提示，已掌握词自动隐藏不打扰），目录抽屉内置「本书生词」实时联动；若仅作为通用小说阅读器，可在设置中随时隐藏整个单词本模块。

### 4. 番茄小说式内置 AI 听书 & 底部「音色工坊」声音克隆
- **默认内置双音色极速离线 AI 语音**：
  - 安装包默认内嵌轻量 22kHz INT8 离线神经语音 **小雅（女声）** 与 **超文（男声）**，针对中文长篇小说优化紧凑自然断句与高倍速不吞字，开箱零配置；也支持在听书面板一键切换系统零延迟离线语音，或按需下载 Matcha / Kokoro 82M 等旗舰扩展语音包。
- **双工并行全时预加载引擎**：
  - 多核设备自动启用 `4+3` 线程双会话并行推理，支持看书空闲静默预加载、暂停续缓存、全章及下一章前 20 句自动预合成，结合 `180 MB` 磁盘 PCM 缓存、`2s` 抗抖动音频缓冲与实时「已预载 N 句」状态指示。
- **零遮挡沉浸听书 + 退出小说不断播**：
  - 支持从菜单、底栏多入口一键 **「从当前页开始听」**，并在纯净模式下支持 **双击正文任意句子直接起听**。
  - 阅读页内提供零遮挡底部迷你条、角落气泡与半屏控制面板，支持 **`0.5x ~ 2.5x` 调速**、定时关闭、实时逐句荧光高亮与自动翻页/跨章。
  - **退出小说页不中断朗读**：离开阅读页后自动转入后台持续朗读并支持跨章续播，主界面底部展示 **全局听书迷你条**，随时暂停、切换上/下一句、一键回跳正文或关闭。
- **主界面底部「🎙️ 音色工坊」**：
  - **麦克风录音 / 导入音频生成专属音色**：录制 6~15 秒人声或导入 `.wav / .mp3 / .m4a`，自动静音裁剪并提取 **256 维声纹向量（`.bin`）与完整音色包（`.nvp`）**，支持一键导出分享。
  - **全格式离线 ONNX 模型与端侧零样本真克隆**：内置 Sherpa-ONNX C++ 原生引擎，支持导入用户自备 `.onnx`、`voices.bin`、`.zip / .tar.bz2` 语音包，也可按需一键下载 **ZipVoice / Pocket-TTS（100% 手机纯离线零样本克隆）**、**Kokoro-82M 多语旗舰**、**Piper 20MB 超轻量** 等开源模型；同时兼容局域网电脑 **GPT-SoVITS (`.pth`) / 云端 CosyVoice2** 零样本克隆接口，并在仓库附带 [`tools/naidu_tts_maker.py`](./tools/naidu_tts_maker.py) 桌面端生成脚本。

---

## 项目结构

```text
app/src/main/
├── assets/
│   ├── builtin_piper_zh/           # 内置小雅 / 超文 22kHz INT8 语音模型、词表与 FST 规则
│   ├── dictionary.zdb              # 压缩后的 41,106 词条 + 33,867 词形还原离线 SQLite 词库
│   └── samples/                    # 内置示例文档（MD / TXT / EPUB）
├── java/com/lingoreader/app/
│   ├── data/
│   │   ├── db/                     # AppDatabaseHelper (SQLite: 书籍、自定义子书架、生词本、词典缓存、学习日志)
│   │   ├── model/                  # 数据模型与枚举定义
│   │   ├── prefs/                  # DataStore 设置持久化
│   │   ├── repository/             # BookRepository & VocabRepository
│   │   └── sm2/                    # Sm2Scheduler 遗忘曲线 & StudyStatsCalculator 学习统计
│   ├── parser/                     # TxtParser, MarkdownParser, EpubParser
│   ├── translation/                # OfflineDictionary, OnlineTranslator, TranslationService, TtsManager
│   ├── tts/                        # SherpaOnnxEngine 双工推理、NovelAudiobookPlayer、VoiceStudioManager、录音与音频处理
│   └── ui/
│       ├── bookshelf/              # 现代化三列书架、自定义子书架、多维排序、导入与进度续读
│       ├── reader/                 # 分页 WebView 引擎、5 种翻页动画、双击查词/起听、FanqieAudiobookOverlay
│       ├── vocab/                  # 单词本、单词详情页、统计热力图、5 模式复习、随身磨耳朵
│       ├── tts/                    # 音色工坊（VoiceStudioScreen：录音/导入克隆与模型包管理）
│       ├── settings/               # 排版翻页、纯净阅读开关、真人发音、在线与 AI 翻译配置
│       └── theme/                  # Material 3 暖纸色现代主题
└── res/                            # 奶读图标与资源文件
```

---

## 本地构建与运行

### 环境要求
- **JDK 17**
- **Android SDK**（`compileSdk 34` / `minSdk 26` / Android 8.0+）
- **Gradle 8.7**（或直接使用 Android Studio Koala 及以上版本打开）

### 快速构建步骤

1. 克隆仓库并在项目根目录创建 `local.properties`，配置本机 Android SDK 路径：
   ```properties
   sdk.dir=/path/to/your/Android/Sdk
   ```
2. 使用 Android Studio 打开项目点击 Run，或在命令行执行：
   ```bash
   # Linux / macOS
   gradle assembleDebug testDebugUnitTest

   # Windows (PowerShell)
   $env:JAVA_HOME = "D:\Program Files\Java\jdk-17"
   $env:ANDROID_HOME = "C:\Users\a\Android"
   gradle assembleDebug testDebugUnitTest
   ```
3. 编译生成的安装包位于：
   ```text
   app/build/outputs/apk/debug/app-debug.apk
   ```
4. 通过 ADB 安装正式优化版 APK 到手机或模拟器：
   ```bash
   gradle assembleRelease
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

---

## iOS 版构建、免费自签与自动续签（无需 MacBook）

- **云端自动打包**：仓库已配置 [`.github/workflows/ios-build.yml`](./.github/workflows/ios-build.yml)，每次推送自动在 GitHub Actions (`macos-latest`) 编译生成未签名安装包 **`NaiDu-iOS-v*.ipa`** 并上传至 [GitHub Releases](https://github.com/CRAZERA-YI/naidu-reader/releases)。
- **SideStore 官方自动续签源地址**（在 SideStore → Sources 中添加）：
  ```text
  https://raw.githubusercontent.com/CRAZERA-YI/naidu-reader/main/sidestore-source.json
  ```
- **完整图文安装与「每日连 Wi-Fi 静默自动续签」配置步骤**：详见 **[docs/IOS_SIDESTORE_GUIDE.md](./docs/IOS_SIDESTORE_GUIDE.md)**。

---

## 开源致谢

- **离线语音推理与声音生态**：端侧离线 TTS 推理基于 [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0），并参考整合了 Piper / Matcha / Kokoro 等开源语音模型生态。
- **离线基础词库与多语词包数据**：整理自开源项目 [skywind3000/ECDICT](https://github.com/skywind3000/ECDICT)（MIT）、[facebookresearch/MUSE](https://github.com/facebookresearch/MUSE)（MIT）、[open-anki-jlpt-decks / JMdict](https://github.com/jamsinclair/open-anki-jlpt-decks)（MIT / CC-BY-SA）与 [kengdic](https://github.com/garfieldnate/kengdic)（MPL / CC-BY-SA）。
- TXT 字符集自动检测基于 [juniversalchardet](https://code.google.com/archive/p/juniversalchardet/)。
