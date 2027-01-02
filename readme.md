# MultiTTS MD3 增强版 (v1.8.4 / build 85 · v79)

<p align="left">
  <img src="https://img.shields.io/badge/UI-Material%20Design%203-006B6F?style=flat-square" alt="Material Design 3">
  <img src="https://img.shields.io/badge/Android-minSdk%2021-2E7D32?style=flat-square" alt="Android minSdk 21">
  <a href="https://github.com/Orientalsilk/multitts-md3/releases"><img src="https://img.shields.io/github/v/release/Orientalsilk/multitts-md3?style=flat-square&label=release&color=006B6F" alt="Latest release"></a>
</p>

基于 MultiTTS 宿主（`1.8.3` / `versionCode 84`）打造的开源扩展模块，重构全局 **Material Design 3** 高对比护眼界面（日/夜间双色同步），接入 **10 大云端 AI 语音引擎与兼容协议**，并为 **EdgeV2 / 讯飞配音 / 火山翻译 / 百度在线（bdotts）** 提供绕过宿主全局互斥锁的纯 Java 并发直连通道，集成 **全本本地人物预扫、对白归属器（`DialogueAttributor`）、自定义 YAML/ZIP 音色词典与 `groups` 分组、外部书本人物表互通（`book_roles.yaml` / `.json` / `.zip`）、AI 文本人物分析、跨句防乱配与防窜音状态机、全链路超时防卡死调度、流式重采样与防爆音后处理、多音字纠错词库及弱网熔断兜底** 完整闭环。

**Telegram 群组：** [multitts-md](https://t.me/+8dfq3TzJLSMzM2Q1)

## 📸 界面预览

<p align="center"><sub>以下截图取自 Android 真机 v79 界面（已裁去手机顶部状态栏，浅色 / 深色主题）；重点展示本 fork 新增的 MD3 界面、声音池搜索 / 双维标签 / 分组折叠与音色元数据校对。</sub></p>

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/multitts-home.jpg" alt="MultiTTS 浅色首页" width="100%"><br>
      <sub><b>浅色首页 · 中文短标签 Tab</b><br>音量 / 语速调节胶囊与音色卡片</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/multitts-voice-pool.jpg" alt="MultiTTS 声音池" width="100%"><br>
      <sub><b>声音池 · 搜索 + 角色 / 平台标签 + 分组折叠</b><br>按角色与平台双维筛选，分组显示数量并可折叠，音色副行统一标明具体引擎</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/multitts-voice-pool-dark.jpg" alt="MultiTTS 深色声音池" width="100%"><br>
      <sub><b>深色模式 · 深岩灰 + 柔矿青</b><br>与浅色主题同步的 MD3 高对比界面，筛选标签与分组折叠保持一致</sub>
    </td>
  </tr>
</table>

## 核心特性

### 1. 全局 Material Design 3 统一界面
- **日 / 夜间护眼高对比与一键切换**：浅色冷雾灰衬底（`#E3E9EB`）+ 1dp 描边纯白卡片（`#FFFFFF`）+ 矿石青（`#006B6F`）；深色深岩灰（`#101415`）+ 深炭灰卡片（`#1A2022`）+ 柔矿青（`#76D1D4`）。软件设置顶栏提供「自动 / 浅色 / 深色」快捷切换胶囊，支持冷启动主题恢复。
- **全页面视觉与交互一体化**：主界面、侧滑栏、声音池、音色元数据校对、角色管理（区分**旁白青绿**与**对话暖橙**指示条）、软件设置及所有扩展弹窗均统一为 MD3 样式。
- **无打扰更新机制（`AppUpdateChecker`）**：`PATCH_VERSION` / `PATCH_LABEL` 自动驱动侧栏、设置页「关于 → 检查软件更新」与帮助页版本展示（当前 **`v79 (内核 1.8.4/85)`**，与 GitHub Release Tag `MultiTTS-v79` 对齐）；启动仅静默检查一次并缓存状态，支持同 `versionCode(85)` 覆盖升级与回退。

### 2. 自定义音色词典（YAML / ZIP）与自动打标优化
- **文件选择器直导（零宿主 smali 改动）**：在 **声音池 → 音色元数据校对 → YAML词典 → 从文件导入 (.yaml / .zip)** 直接选择 `.yaml` / `.yml` 或包含词典的 `.zip`（自动按优先级检索并限制单文件/单条目大小）。
- **自定义角色分组 `groups`**：除了 `gender`、`age`、`tags`、`base_group`（同源防串音组），现支持可选字段 `groups`（兼容 `group` / `role_group` / `role` / `bucket`），自动归一化简称（如 `男主`→`男性主角`、`女主`→`女性主角`、`女中年`→`女性中年`、`男老年`→`男性老年`、`儿童`、`旁白`），支持单音色挂多分组并在校对卡片展示。
- **非云端音色自动跳过探针**：`VoiceProbeSampler.isProbeableCloudVoice()` 在发起试听前预筛，避免 `microsoft_*` / `edgetts_*` / `huoshan_*` / `bdetts_*` / `bytedance_*` 等非云端音色白占 `maxProbe = 12` 配额或误报 `采样失败`。

<p align="center">
  <img src="docs/screenshots/multitts-metadata.jpg" alt="MultiTTS 音色元数据校对" width="46%"><br>
  <sub><b>音色元数据校对</b> · 错桶 / 已打标 / 人工已校计数与卡片式校对</sub>
</p>

### 3. 全本图书人物预扫、对白归属与外部人物表互通
- **全本流式预扫（`BookRoleScanner`）**：在 **YAML词典 → 导入图书分析人物 (.txt / .epub)** 流式逐行读取 TXT（自动识别 UTF-8 BOM / UTF-8 / GB18030）与 EPUB（`ZipInputStream` 逐章剥离 HTML 标签），支持超大网文低内存扫描并实时显示字数/章节/候选进度。
- **高精度对白归属器（`DialogueAttributor`）**：两遍式解析（`survey` + `attribute`），覆盖**引号式、行首冒号无引号式、裸 cue 式**三种网文形态；严格限制 `povName` 仅在确认第一人称时启用，显式前/后文 cue 优先级高于引号内「我」，避免第一人称配角台词与第三人称自我介绍劫持全局；内置副词/连词/数量词/群体称谓/动作叠词拒词与过滤规则。
- **外部书本人物表互通（`book_roles.yaml` / `.json` / `.zip`）**：与外部精校工具（如 `qubxdeal`）共用同一协议，支持 `name`、`aliases`（自动拼入正则如 `(?:贾蓉|中年妇女|娘)`）、`role_tier`、`gender`、`age`、`group`、`tags`、`voice`，一键写入宿主 `O6.d.k` 与 `filesDir/roles.yaml`（复用 `RoleTemplateHelper.loadAllSpeakers` 并确保内存库与 YAML 绑定同一音色）。

### 4. 10 大云端 AI TTS 引擎与协议
支持多行 API Key 自动轮询（触发 `401` / `403` / `429` / `5xx` 自动顺延），所有下拉模型与音色附中文用途说明与「自定义模型 ID...」：
- **OpenAI Speech** / **OpenAI 兼容协议**（CloneTTS、CosyVoice、GPT-SoVITS、VoxCPM 等）
- **Google Gemini TTS**（`gemini-3.8-flash-tts` / `2.5` 系列）
- **Xiaomi MiMo**（`mimo-v2.5-tts` 系列）
- **Fish Audio**（`s3-pro-free` / `s3-pro` / `drama-3` / `s2.1-pro` / `s2-pro`）
- **Microsoft Azure Speech**
- **阿里云百炼 DashScope**（`qwen3-tts-flash` 系列）
- **Amazon Polly**
- **Volcengine Speech（火山引擎）**
- **智谱 GLM-TTS**

### 5. 内置在线引擎纯 Java 并发直连通道（`DirectBuiltInTtsClient`）
绕过宿主 Cronet 与全局互斥锁，与本地离线 `.so` 引擎完全隔离：
- **EdgeV2（`EdgeFreeTtsClient`）**
- **讯飞配音（`XfPeiyinTtsClient`）**
- **火山翻译（`VolcTranslateTtsClient`）**
- **百度在线 TTS（`BdoTtsClient` / `bdotts`）**

### 6. 内置离线引擎直连接管（fix105）
以下四家宿主内置离线引擎（`type == 0`）已并入 `DirectTtsPipeline` 直连链路，不再整段交还宿主原生管线；段落通过宿主引擎桥直接接收 PCM，统一接入标点韵律、角色语速/音调、分句停顿、原生 PCM 缓存、响度后处理、离线严格预取与诊断：
- **微软离线嵌入式（`ms` / `microsoft`）**
- **字节跳动离线（`bytedance`）**
- **小米语音（`xiaomi` / `星河`）**，含小米星河起播防咔哒处理
- **百度离线（`bdetts`）**

其它本地引擎（`local` / `sherpa` / `vits` / `espeak` / `ekho` 等）与微信读书（`weread`）仍走宿主原生路径。

### 7. 流式重采样、音频后处理、缓存与安全工具
- **全链路防卡死与超时兜底**：`SynthesisLimiter` 有界线程池与信号量池、首包/停滞/总超时保护、切章切书立即取消预取。
- **流式分帧与音频后处理**：`Pcm16Framer` 奇数字节拼接、连续相位线性重采样、`SonicPcmProcessor` 变速不变调、`AudioPostProcessCallback` 响度平衡与阈值 `28500` 软限幅。
- **统一 PCM 缓存（`CloudPcmCache`）**：`16MB` 内存 LRU + `80MB` 磁盘缓存（`v76` 缓存键版本隔离）。
- **跨句防串音与按书隔离**：`DialogueContextTracker`、`ReaderBookDetector`、`ContextProsodyAnalyzer`、`EngineHealthMonitor` 弱网熔断降级、`CloudPrefs`（AndroidKeyStore `AES-256-GCM`）、`PolyphonicDictHelper` 多音字纠错、`WebDAV` 备份与 `TtsDiagnostics` 诊断面板。

### 8. 声音池与平台命名统一（v79）
- **统一平台口径（`VoicePlatformNaming`）**：收束为单一 `PlatformSpec` 表，与 [legado-with-MD3](https://github.com/Orientalsilk/legado-with-MD3) 共用 `platform-naming-contract.tsv` 契约，修正 `bdetts`（百度离线）/ `bdotts`（百度在线）/ `bytedance`（字节离线）/ `mstrans`（微软翻译）等历史错标与别名双重前缀。
- **首页与声音池 UI 优化**：首页顶部 Tab 统一为中文短标签（`VoiceTabLabels` 复用 `VoicePlatformNaming`），`layout/` 与 `layout-v22/` 同步单行省略与水平渐变；声音池移除冗余顶部搜索图标，标签/芯片直接读取宿主 `md3_*` 具象色值（修复洋红解析与深浅模式对比度）。
- **兼容性与稳定性加固**：`VoicePoolUiHelper` 改用 `WeakReference` 消除视图泄漏，避免 API 24/26 独占 API（兼容 `minSdk 21`）；`VoicePoolFilter` 规范化说话人副行逗号空格与连续逗号。

## 编译与构建说明

1. 本仓库仅托管云端 AI 语音引擎、并发直连通道与 Material Design 3 界面扩展模块的开源源码。
2. 推送代码至 `main` 分支后，GitHub Actions（`.github/workflows/build.yml`，JDK 17 + Gradle 8.7）会自动执行 `:app:testReleaseUnitTest assembleRelease`（仓库内含 `app/src/test/java/android/text/TextUtils.java` 纯 JVM 单测桩，零 BOM）。
3. 完整客户端集成与签名仅用于个人自用环境，闭源基础组件及本地合包脚本不随本仓库分发。
