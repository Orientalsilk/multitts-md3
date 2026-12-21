# MultiTTS MD3 增强版 (v1.8.4 / build 85 · v76 修订版)

基于 MultiTTS 宿主（`1.8.3` / `versionCode 84`）打造的开源扩展模块，重构全局 **Material Design 3** 高对比护眼界面（日/夜间双色同步），接入 **10 大云端 AI 语音引擎与兼容协议**，并为 **EdgeV2 / 讯飞配音 / 火山翻译 / 百度在线（bdotts）** 提供绕过宿主全局互斥锁的纯 Java 并发直连通道，集成 **全本本地人物预扫、对白归属器（`DialogueAttributor`）、自定义 YAML/ZIP 音色词典与 `groups` 分组、外部书本人物表互通（`book_roles.yaml` / `.json` / `.zip`）、AI 文本人物分析、跨句防乱配与防窜音状态机、全链路超时防卡死调度、流式重采样与防爆音后处理、多音字纠错词库及弱网熔断兜底** 完整闭环。

**Telegram 群组：** [multitts-md](https://t.me/+8dfq3TzJLSMzM2Q1)

### v76 修订版关键变化（本次，版本号未升）
- **角色名清洗**：写入前统一剔除 `* ? + [ ] ( ) { } ^ $ \ |` 等正则元字符与括号注释（`张三（女）`→`张三`），彻底避免宿主 `O6.d.c` 把名字当正则编译时抛 `PatternSyntaxException` 让整批规则失效。
- **历史坏规则自动修复**（`HostRoleDoctor`）：启动时体检 `O6.d.k` 与 `filesDir/roles.yaml`，坏正则改写成 `Pattern.quote(name)`，原文件先备份 `roles.yaml.bak`。
- **按书隔离成为默认**：导入人物表 / 全本分析默认只写当前书的分配表，重扫同一本书会先清旧绑定；全局角色管理只在明确确认时写入，并提示条数。
- **双人交替对不再被旁白冲掉**：原来「旁白超过 80 字就清空 A/B」，中文小说一段旁白常常上百字，导致第二槽位长期为空；改为「超长旁白（400 字）或出现次日/三天后这类时间跳跃」才断开。
- **多人旁白取最近主语**：句首 A、引号前 B 同时出现时，取离引号最近的 B，而不是直接弃权。
- **提及宾语不抢话**：「想起 / 提到 / 说起 / 问起 X」里的 X 不再被当成说话人。
- **称呼反推更准**：只在句首 12 字内、称呼后紧跟停顿标点时成立；`大叔我在这经营…` 这类自称句直接判定为说话人本人。
- **二次读取失败不再假装成功**：扫描需要读两遍，第二遍打不开时明确报错，而不是"分析完成但一句没标"。
- **版本串单一来源**：设置页「检查软件更新」不再写死 `当前版本 v75`，版本号统一由 `AppUpdateChecker` 从安装包读取。
- **诊断页可追溯**：新增「最近 20 句归属（谁说的、依据什么）」与角色库体检结果。

## 核心特性

### 1. 全局 Material Design 3 统一界面
- **日 / 夜间护眼高对比与一键切换**：浅色冷雾灰衬底（`#E3E9EB`）+ 1dp 描边纯白卡片（`#FFFFFF`）+ 矿石青（`#006B6F`）；深色深岩灰（`#101415`）+ 深炭灰卡片（`#1A2022`）+ 柔矿青（`#76D1D4`）。软件设置顶栏提供「自动 / 浅色 / 深色」快捷切换胶囊，支持冷启动主题恢复。
- **全页面视觉与交互一体化**：主界面、侧滑栏、声音池、音色元数据校对、角色管理（区分**旁白青绿**与**对话暖橙**指示条）、软件设置及所有扩展弹窗均统一为 MD3 样式。
- **无打扰更新机制（`AppUpdateChecker`）**：`PATCH_VERSION` / `PATCH_LABEL` 自动驱动设置页与帮助页版本展示（当前 **`v76`**，修订版不升版本号）；启动仅静默检查一次并缓存状态，可在「软件设置 → 关于 → 检查软件更新」查看详情并下载安装。

### 2. 自定义音色词典（YAML / ZIP）与自动打标优化
- **文件选择器直导（零宿主 smali 改动）**：在 **声音池 → 音色元数据校对 → YAML词典 → 从文件导入 (.yaml / .zip)** 直接选择 `.yaml` / `.yml` 或包含词典的 `.zip`（自动按优先级检索并限制单文件/单条目大小）。
- **自定义角色分组 `groups`**：除了 `gender`、`age`、`tags`、`base_group`（同源防串音组），现支持可选字段 `groups`（兼容 `group` / `role_group` / `role` / `bucket`），自动归一化简称（如 `男主`→`男性主角`、`女主`→`女性主角`、`女中年`→`女性中年`、`男老年`→`男性老年`、`儿童`、`旁白`），支持单音色挂多分组并在校对卡片展示。
- **非云端音色自动跳过探针**：`VoiceProbeSampler.isProbeableCloudVoice()` 在发起试听前预筛，避免 `microsoft_*` / `edgetts_*` / `huoshan_*` / `bdetts_*` / `bytedance_*` 等非云端音色白占 `maxProbe = 12` 配额或误报 `采样失败`。

### 3. 全本图书人物预扫、对白归属与外部人物表互通
- **全本流式预扫（`BookRoleScanner`）**：在 **YAML词典 → 导入图书分析人物 (.txt / .epub)** 流式逐行读取 TXT（自动识别 UTF-8 BOM / UTF-8 / GB18030）与 EPUB（`ZipInputStream` 逐章剥离 HTML 标签），支持超大网文低内存扫描并实时显示字数/章节/候选进度。
- **高精度对白归属器（`DialogueAttributor`）**：两遍式解析（`survey` + `attribute`），覆盖**引号式、行首冒号无引号式、裸 cue 式**三种网文形态；严格限制 `povName` 仅在确认第一人称时启用，显式前/后文 cue 优先级高于引号内「我」，避免第一人称配角台词与第三人称自我介绍劫持全局；内置副词/连词/数量词/群体称谓/动作叠词拒词与过滤规则。
- **外部书本人物表互通（`book_roles.yaml` / `.json` / `.zip`）**：与外部精校工具（如 `qubxdeal`）共用同一协议，支持 `name`、`aliases`（自动拼入正则如 `(?:贾蓉|中年妇女|娘)`）、`role_tier`、`gender`、`age`、`group`、`tags`、`voice`，默认写入**本书分配表**（`VoicePair`，键为 `《书名》+人名`，按书隔离，同名角色跨书互不覆盖）；需要全局生效时可勾选「同时写全局角色管理」，此时才写 `O6.d.k` 与 `filesDir/roles.yaml`（复用 `RoleTemplateHelper.loadAllSpeakers` 并确保同一音色）。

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

### 6. 流式重采样、音频后处理、缓存与安全工具
- **全链路防卡死与超时兜底**：`SynthesisLimiter` 有界线程池与信号量池、首包/停滞/总超时保护、切章切书立即取消预取。
- **流式分帧与音频后处理**：`Pcm16Framer` 奇数字节拼接、连续相位线性重采样、`SonicPcmProcessor` 变速不变调、`AudioPostProcessCallback` 响度平衡与阈值 `28500` 软限幅。
- **统一 PCM 缓存（`CloudPcmCache`）**：`16MB` 内存 LRU + `80MB` 磁盘缓存（`v76` 缓存键版本隔离）。
- **跨句防串音与按书隔离**：`DialogueContextTracker`、`ReaderBookDetector`、`ContextProsodyAnalyzer`、`EngineHealthMonitor` 弱网熔断降级、`CloudPrefs`（AndroidKeyStore `AES-256-GCM`）、`PolyphonicDictHelper` 多音字纠错、`WebDAV` 备份与 `TtsDiagnostics` 诊断面板。

## 编译与构建说明

1. 本仓库仅托管云端 AI 语音引擎、并发直连通道与 Material Design 3 界面扩展模块的开源源码。
2. 推送代码至 `main` 分支后，GitHub Actions（`.github/workflows/build.yml`，JDK 17 + Gradle 8.7）会自动执行 `:app:testReleaseUnitTest assembleRelease`（仓库内含 `app/src/test/java/android/text/TextUtils.java` 纯 JVM 单测桩，零 BOM）。
3. 完整客户端集成与签名仅用于个人自用环境，闭源基础组件及本地合包脚本不随本仓库分发。
