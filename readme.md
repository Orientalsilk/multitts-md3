# MultiTTS MD3 增强版 (v1.8.4 / build 85 · v73)

基于 MultiTTS 宿主（`1.8.3` / `versionCode 84`）打造的开源扩展模块，重构全局 **Material Design 3** 高对比护眼界面（日/夜间双色同步），接入 **10 大云端 AI 语音引擎与兼容协议**，并为 **EdgeV2 / 讯飞配音 / 火山翻译 / 百度在线（bdotts）** 提供绕过宿主全局互斥锁的纯 Java 并发直连通道，集成 **AI 文本人物分析、跨句防串音状态机、流式重采样与防爆音后处理、多音字纠错词库及弱网熔断兜底** 完整闭环。

**Telegram 群组：** [multitts-md](https://t.me/+8dfq3TzJLSMzM2Q1)

---

## 核心特性

### 1. 全局 Material Design 3 统一界面
- **日 / 夜间护眼高对比规范**：浅色采用冷雾灰衬底（`#E3E9EB`）+ 1dp 描边纯白立体卡片（`#FFFFFF`）+ 矿石青（`#006B6F`）；深色采用深岩灰（`#101415`）+ 深炭灰卡片（`#1A2022`）+ 柔矿青（`#76D1D4`）。
- **全页面视觉与交互一体化**：主界面、侧滑栏、声音池、角色管理（区分**旁白青绿**与**对话暖橙**指示条）、软件设置，以及所有云端/AI 扩展页面与弹窗均统一为同一套 MD3 卡片与胶囊交互。
- **无打扰更新机制（`AppUpdateChecker`）**：同 `versionCode: 85` 打包，支持随时覆盖升级或回退旧版；启动仅后台静默检查一次并缓存状态，可在「软件设置 → 关于 → 检查软件更新」查看详情并下载安装。

### 2. 10 大云端 AI TTS 引擎与协议
支持多行 API Key 自动轮询（触发 `401` / `403` / `429` / `5xx` 自动顺延下一个 Key），所有下拉模型与音色均附中文用途说明及「自定义模型 ID...」，默认请求超时 `25s`：
- **OpenAI Speech**：支持 `gpt-4o-mini-tts` 等模型与导演指令（`instructions`）。
- **OpenAI 兼容协议**：支持自建或第三方兼容服务（CloneTTS、CosyVoice、GPT-SoVITS、VoxCPM 等），支持一键拉取 `/api/voices` 或 `/v1/voices`。
- **Google Gemini TTS**：支持 `gemini-3.8-flash-tts` / `2.5` 系列，内置 30 个官方预设音色，导演说明写入正文 `### DIRECTOR'S NOTES`。
- **Xiaomi MiMo**：支持标准合成、文字捏音色与参考音频克隆（`mimo-v2.5-tts` 系列）。
- **Fish Audio**：默认 `s3-pro-free`（支持 `s3-pro`、`drama-3`、`s2.1-pro`、`s2-pro`），支持 32 位 `reference_id`。
- **Microsoft Azure Speech**：完整支持 SSML、语速/音高/音量控制与情感 `style`。
- **阿里云百炼 DashScope**：支持 `qwen3-tts-flash` 系列及一键上传音频复刻。
- **Amazon Polly**：完整支持 AWS SigV4 签名与神经网络音色。
- **Volcengine Speech（火山引擎）**：支持火山语音合成接口与流式音色。
- **智谱 GLM-TTS**：接入 `open.bigmodel.cn/api/paas/v4`（`glm-tts`，内置 `tongtong` 等音色）。

### 3. 内置在线引擎纯 Java 并发直连通道（`DirectBuiltInTtsClient`）
绕过宿主 Cronet 与 `riObj` 全局互斥锁，支持与本地离线引擎并行预合成与流式解码（**绝不拦截本地离线 `type == 0` 音色**）：
- **EdgeV2（`EdgeFreeTtsClient`）**：直连微软 Edge 在线接口，自动换算语速、音高与音量（`<prosody volume>`），按参数区分缓存键，支持预取取消即关 socket。
- **讯飞配音（`XfPeiyinTtsClient`）**：纯 Java 实现 AES/ECB/PKCS5Padding 签名与 `/synth` 合成，自动按句切分（单段上限 `200` 字，保留闭合引号与可发音字符校验）并流式解码。
- **火山翻译（`VolcTranslateTtsClient`）**：纯 Java 并发直连 `crx/tts/v1` 与 `web/tts/v1` 通道，与离线字节跳动 `.so` 音色完全隔离。
- **百度在线 TTS（`BdoTtsClient` / `bdotts`）**：纯 Java 并发直连 `wss://tts.baidu.com/ws/sdktts` WebSocket 与 LVTV 二进制帧解析，自动按句切分并发合成与流式解码，完全脱离宿主 JS/Cronet 队列。

### 4. 流式重采样、音频后处理与缓存一致性
- **流式分帧与重采样（`Pcm16Framer` + `CloudAudioDecoder` + `SonicPcmProcessor`）**：
  - 跨网络分片自动拼接奇数字节，避免 16-bit PCM 错位爆音；
  - 当源采样率与目标采样率不一致时，通过连续相位线性重采样保持音调稳定；
  - 首帧 `4ms` 淡入与结束 `4ms` 淡出，消除流式启播/收尾咔哒声；支持 Sonic 变速不变调处理。
- **全局音频后处理（`AudioPostProcessCallback`，离线 `.so` 与在线/云端引擎通用）**：
  - **分角色 RMS 自动响度平衡**：按说话人缓存平滑增益，逐采样线性渐变，消除块间台阶跳变与音量忽大忽小；
  - **软限幅防爆音**：阈值 `28500` 软压缩留足系统混音余量，消除高电平瞬态削波与电流刺啦声；
  - **6ms 防咔哒淡入淡出与软限幅**：启停与切人平滑过渡，防止削波破音。
- **统一 PCM 缓存（`CloudPcmCache`）**：`16MB` 内存 LRU + `80MB` 磁盘缓存，按引擎能力归一化 `speed` / `pitch` / `sampleRate` / `style` / `instruction` 缓存键；超长音频触发截断保护时自动跳过落盘，防止半句缓存污染。

### 5. 智能人物分析与跨句防串音
- **AI 书籍人物分析（`BackgroundRoleAnalyzer`）**：支持导入 **TXT（自动识别 UTF-8 / GB18030 / UTF-16）/ EPUB / MD / 剪贴板**，AI 与本地规则混合提取人物、合并别名、识别性别与年龄段（未知性别人物不强制寻找中性音色，按可用男声/女声音色均衡分配），按已启用声音池分配；已知性别优先匹配同性别音色，直接写入原生 `VoicePair` 分配表。
- **边读边静默分析**：可选开启，朗读时后台单线程滑窗扫描新出场人物并自动入表，零阻塞播放。
- **按书分组与自动跟随阅读器书名（`ReaderBookDetector`）**：按 `《书名》+人名` 严格隔离不同小说的角色分配；支持监听开源阅读、微信读书、番茄小说、起点读书等媒体通知自动切书，并硬性屏蔽音乐/视频/聊天软件防误抓。
- **跨句对话状态机（`DialogueContextTracker`）**：
  - 显式 `RoleRule` 优先于短引号/内心戏过滤，不被误抹成旁白；
  - 自动过滤表强调的双引号与内心独白，维护活跃对话记忆；
  - 遇到长旁白或切场时执行局部状态重置（`resetSceneAlternation()`），保留同页已建立的角色音色提示；
  - 保护叠字名及带介词/副词常见字的人名不被误删。
- **上下文情绪与分角色微调**：`ContextProsodyAnalyzer` 识别紧张、悲伤、轻声、欢快、疑问等语气并微调参数；`RoleProsodyManager` 支持按角色/音色独立设置语速偏移、音调偏移与句尾额外停顿。

### 6. 弱网兜底、安全存储与实用工具
- **弱网/熔断自动降级（`EngineHealthMonitor`）**：主在线引擎连续失败自动进入熔断冷却，无缝降级至同性别本地离线音色或健康备用音色继续朗读。
- **敏感凭据加密存储（`CloudPrefs`）**：使用 AndroidKeyStore（`AES-256-GCM`）加密保存 API Key 与 WebDAV 密码等敏感字段，并向后兼容历史配置。
- **AI 多音字纠错词库（`PolyphonicDictHelper`）**：自动提取易错多音词与生僻人名地名并写入 `replaces.yaml`，朗读时零延迟本地替换，支持一键复制给 Legado。
- **WebDAV 备份与实时诊断**：`CloudBackupManager` 支持 WebDAV 上传恢复与剪贴板导入导出；`TtsDiagnostics` 记录最近合成流水（原文预览、命中角色/音色、实际引擎、降级状态、耗时），便于快速排查外部阅读器配合问题。

---

## 编译与构建说明

1. 本仓库仅托管云端 AI 语音引擎、并发直连通道与 Material Design 3 界面扩展模块的开源源码。
2. 推送代码至 `main` 分支后，GitHub Actions（`.github/workflows/build.yml`，JDK 17 + Gradle 8.7）会自动执行 `gradle testReleaseUnitTest assembleRelease` 完成单元测试与编译构建。
3. 完整客户端集成与签名仅用于个人自用环境，闭源基础组件及本地合包脚本不随本仓库分发。
