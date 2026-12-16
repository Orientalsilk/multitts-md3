# MultiTTS MD3 增强版 (v1.8.4 / build 85 · v75)

基于 MultiTTS 宿主（`1.8.3` / `versionCode 84`）打造的开源扩展模块，重构全局 **Material Design 3** 高对比护眼界面（日/夜间双色同步），接入 **10 大云端 AI 语音引擎与兼容协议**，并为 **EdgeV2 / 讯飞配音 / 火山翻译 / 百度在线（bdotts）** 提供绕过宿主全局互斥锁的纯 Java 并发直连通道，集成 **AI 文本人物分析、名字归一化、跨句防乱配与防窜音状态机、全链路超时防卡死调度、流式重采样与防爆音后处理、多音字纠错词库及弱网熔断兜底** 完整闭环。

**Telegram 群组：** [multitts-md](https://t.me/+8dfq3TzJLSMzM2Q1)

## 核心特性

### 1. 全局 Material Design 3 统一界面
- **日 / 夜间护眼高对比与一键切换**：浅色采用冷雾灰衬底（`#E3E9EB`）+ 1dp 描边纯白立体卡片（`#FFFFFF`）+ 矿石青（`#006B6F`）；深色采用深岩灰（`#101415`）+ 深炭灰卡片（`#1A2022`）+ 柔矿青（`#76D1D4`）。软件设置顶栏提供「自动 / 浅色 / 深色」快捷切换胶囊，适配 Android 11–14+ 并支持冷启动主题恢复。
- **全页面视觉与交互一体化**：主界面、侧滑栏、声音池、角色管理（区分**旁白青绿**与**对话暖橙**指示条）、软件设置，以及所有云端/AI 扩展页面与弹窗均统一为同一套 MD3 卡片、输入框与胶囊交互。
- **无打扰更新机制（`AppUpdateChecker`）**：同 `versionCode: 85` 打包，支持随时覆盖升级或回退旧版；启动仅后台静默检查一次并缓存状态，可在「软件设置 → 关于 → 检查软件更新」查看详情并下载安装。

### 2. 10 大云端 AI TTS 引擎与协议
支持多行 API Key 自动轮询（触发 `401` / `403` / `429` / `5xx` 自动顺延下一个 Key），所有下拉模型与音色均附中文用途说明及「自定义模型 ID...」，默认请求超时 `25s`：
- **OpenAI Speech**：支持 `gpt-4o-mini-tts` 等模型与导演指令（`instructions`）。
- **OpenAI 兼容协议**：支持自建或第三方兼容服务（CloneTTS、CosyVoice、GPT-SoVITS、VoxCPM 等），支持一键拉取 `/api/voices` 或 `/v1/voices`。
- **Google Gemini TTS**：支持 `gemini-3.8-flash-tts` / `2.5` 系列，内置 30 个官方预设音色，导演说明写入正文 `### DIRECTOR'S NOTES`。
- **Xiaomi MiMo**：支持标准合成、文字捏音色与参考音频克隆（`mimo-v2.5-tts` 系列）。
- **Fish Audio**：默认 `s3-pro-free`（支持 `s3-pro`、`drama-3`、`s2.1-pro`、`s2-pro`），支持 32 位 `reference_id` 与内置音色列表自动拉取。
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

### 4. 流式重采样、音频后处理、缓存与防卡死调度
- **全链路防卡死与超时兜底（`SynthesisLimiter` + `DirectTtsPipeline`）**：
  - 预合成与后台任务采用有界线程池与带超时的引擎信号量池（`60s` 等待上限），严禁主线程网络 I/O；
  - 宿主 JS 与离线引擎提供首包超时（`10s`/`15s`/`20s`）、停滞超时（`10s`）与总超时（`45s`）保护，超时即中断并触发降级兜底；
  - 停止播放、切章或切书时通过版本号标记立即取消过期预取并关闭连接。
- **流式分帧与重采样（`Pcm16Framer` + `CloudAudioDecoder` + `SonicPcmProcessor`）**：跨网络分片自动拼接奇数字节，避免 16-bit PCM 错位爆音；源采样率与目标采样率不一致时通过连续相位线性重采样保持音调稳定；支持 Sonic 变速不变调与首尾 `4ms` 淡入淡出。
- **全局音频后处理（`AudioPostProcessCallback`，离线 `.so` 与在线/云端引擎通用）**：支持分角色 RMS 自动响度平衡、阈值 `28500` 软限幅防爆音及 `6ms` 防咔哒平滑过渡。
- **统一 PCM 缓存（`CloudPcmCache`）**：`16MB` 内存 LRU + `80MB` 磁盘缓存，按引擎能力归一化 `speed` / `pitch` / `sampleRate` / `style` / `instruction` 缓存键；超长音频触发截断保护时自动跳过落盘，防止半句缓存污染。

### 5. 智能人物分析、名字归一化与跨句防串音
- **AI 书籍人物分析与声音池优化（`BackgroundRoleAnalyzer`）**：支持导入 **TXT（自动识别 UTF-8 / GB18030 / UTF-16）/ EPUB / MD / 剪贴板**，AI 与本地规则混合提取人物；声音池与分配表自动隐藏暂未导入音色的空引擎，未知性别人物按可用男/女声均衡分配，已知性别优先匹配同性别及年龄段音色，直接写入原生 `VoicePair` 分配表。
- **精准名字抓取与名字归一化**：基于有界子句窗口与说话动词精准提取说话人，过滤修饰语、动词尾缀及虚词噪音（同时保护叠字名及含常见字人名）；自动合并别名、尊称与简称到主角色名，避免分配表出现重复条目或音色分裂。
- **边读边静默分析与宿主协同**：可选开启，朗读时后台单线程滑窗扫描（`15s` 冷却限流）并写入锁定分组，与手动角色严格隔离，零阻塞播放；优化与宿主自带配音规则的优先级协同。
- **按书分组与自动跟随阅读器书名（`ReaderBookDetector`）**：支持按当前书名自动分组与跨分组移动，按 `《书名》+人名` 严格隔离不同小说；支持监听开源阅读、微信读书、番茄小说、起点读书等媒体通知自动切书，并硬性屏蔽音乐/视频/聊天软件防误抓。
- **跨句防乱配与防窜音状态机（`DialogueContextTracker`）**：
  - 前后文 `64` 字窗口仅在**唯一命中**时绑定说话人，排除「对/向/跟/给/朝」等受话对象前缀，杜绝角色乱配；手动规则优先于「自动+」；
  - 旁白段恒定保持旁白音色与语速，自动过滤内心独白与短强调引号；
  - 长旁白（≥ 80 字）或章节切换时执行局部状态重置，多句未闭合引号稳定承接当前说话人，多角色连续对话不互相窜音。
- **上下文情绪自适应（`ContextProsodyAnalyzer`）**：识别紧张、悲伤、轻声、欢快、疑问等语气并动态微调语速、音调与情感参数。

### 6. 弱网兜底、安全存储与实用工具
- **弱网/熔断自动降级（`EngineHealthMonitor`）**：主在线引擎连续失败自动进入熔断冷却，无缝降级至同性别本地离线音色或健康备用音色继续朗读。
- **敏感凭据加密存储（`CloudPrefs`）**：使用 AndroidKeyStore（`AES-256-GCM`）加密保存 API Key 与 WebDAV 密码等敏感字段，并向后兼容历史配置。
- **AI 多音字纠错词库（`PolyphonicDictHelper`）**：自动提取易错多音词与生僻人名地名并写入 `replaces.yaml`，朗读时零延迟本地替换，支持一键复制给 Legado。
- **WebDAV 备份与 AI 合成中枢（`TtsDiagnostics`）**：支持 WebDAV 上传恢复与剪贴板导入导出；AI 合成中枢集成「当前在听小说」状态卡片与 `运行概览` 诊断面板（熔断状态、缓存命中率、降级/削波计数与耗时明细）。

## 编译与构建说明

1. 本仓库仅托管云端 AI 语音引擎、并发直连通道与 Material Design 3 界面扩展模块的开源源码。
2. 推送代码至 `main` 分支后，GitHub Actions（`.github/workflows/build.yml`，JDK 17 + Gradle 8.7）会自动执行 `gradle testReleaseUnitTest assembleRelease` 完成单元测试与编译构建。
3. 完整客户端集成与签名仅用于个人自用环境，闭源基础组件及本地合包脚本不随本仓库分发。
