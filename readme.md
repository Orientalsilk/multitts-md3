# MultiTTS Ultimate Kit — v72_fix25_ProEngine

基于 **v72** 长期稳定架构，已完成全链路听感、连接复用、会话隔离、缓存一致性与 UI 生命周期加固。

## fix6–fix25 核心演进摘要

- **音频听感与防爆音**：新增段界 `12ms` 静音垫片与 `6ms` 首尾淡入淡出（含直通模式与 EdgeV2 解码路径），消除旁白与对话切换时的杂音/爆音。
- **微软离线 HD 降延迟**：改用流式启播通道并支持即时中断取消，消除每次合成/试听固定 3–5 秒整句等待。
- **云端连接与超时治理**：修复 Fish Audio / Gemini 正常结束误断连问题，收紧建连与读取超时，防止弱网卡死 40+ 秒。
- **缓存统一收口**：`CloudPcmCache` 上限对齐至 `8MB`，下线引擎内部 `<=240` 字旧文件缓存，统一键规则。
- **对话状态会话隔离**：孤儿音色仅替换当前句不回写宿主池；试听、章节切换及停播 `cancel()` 时自动重置 `DialogueContextTracker`，防止跨书串音。
- **UI 生命周期加固**：为全模块弹窗、异步回调、进度框与菜单补齐 `isFinishing()` / `isDestroyed()` 安全保护。
- **破音与流式卡顿治理（fix21）**：后处理新增单块峰值上限保护（最大增益 `1.35x`、`TARGET_RMS 3200`、EQ `+1.0dB`）消除削波破音；在线 JS 增加 `8s` 流式无数据看门狗并收紧总上限。
- **消除电流刺啦声（fix22）**：后处理增益改为逐采样线性平滑渐变（消除块间台阶跳变），并修正切换说话人时跳过 `12ms` 段界静音垫片的时序问题。
- **修复 Edge 语速/音高/音量滑块映射错位（fix23）**：修正管线读取宿主语速（`d`）、音高（`c` 归一到 `0~100` 刻度）与音量（`e`）的映射错位，补齐 Edge SSML `<prosody volume>` 透传与对应缓存键区分，并同步修正降级路径的临时参数保存/恢复。
- **常驻防撞顶余量保护（fix24）**：将峰值余量保护（`24000` 目标峰值 + `23500` 软限幅）与 `6ms` 启播淡入改为对 16-bit PCM 常驻生效（独立于 3 个音质开关），避免 MiMo 等高电平引擎在关闭增强开关时撞顶系统硬限幅器产生过载刺啦声。
- **进一步留足系统混音余量（fix25）**：将常驻峰值保护从 `24000` 微调至 `18500`（软限幅阈值 `18000`），给设备底层音效与系统混音留足安全余量，消除高音瞬态擦顶削波。

## 本版修改清单与目的

### 1. 编译修复 — `EdgeFreeTtsClient.java`
- **修改**：`SSLSocketFactory.getDefault().createSocket(rawSocket, …)` 改为  
  `((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(rawSocket, HOST, PORT, true)`
- **目的**：`getDefault()` 声明类型是 `SocketFactory`，没有四参数重载；强转后才能通过编译（fix4 引入 rawSocket 升级时漏掉的强转）。

### 2. 长旁白不再清空同批角色状态 — `DialogueContextTracker.java`
- **修改**：新增 `resetSceneAlternation()`；长旁白 / 章节切换只清 `sSpeakerA/B`、`sLastDialogueSpeaker`、`RECENT_SPEAKERS`、`sQuoteCarry*`，**不再**调用会清空 `SEG_ROLE_HINTS` / `TRANSIENT_ROLE_VOICES` 的全量 `reset()`。
- **目的**：同页长旁白切场后，前面对话已写入的角色 hint 与临时音色仍有效，避免退回「对话」默认音色。

### 3. 显式音色优先于短引号/内心戏 — `DialogueContextTracker.java`
- **修改**：将 `!ignoreExplicit && explicitSpk != null` 整段（映射、`recordActiveSpeaker`、未闭合引号延续、`incExplicitEPreserved`）提前到 `isInnerThoughtCue` / `isLikelyEmphasisQuote` 之前。
- **目的**：宿主已写入的 `RoleRule`（`!c && e`）不被短引号过滤抹成旁白。

### 4. 人名误删保护 — `DialogueContextTracker.java` + `BackgroundRoleAnalyzer.java`
- **修改**：
  - `ADVERB_TAIL` 拆成多字短语 + 单字尾巴；单字仅在剥离后仍 ≥2 字时才剥（保 `苏笑笑`，兼保 `萧炎冷笑说道`）。
  - `cleanTransientCandidate` 去掉名字逐字 `OBJECT_MARKERS` 扫描，改为前位介词判断（放行 `向问天/和珅/令狐冲`）。
  - 性别兜底排除 `其他/他人/他们`。
  - `BackgroundRoleAnalyzer.isValidRoleName`：叠字名豁免 + `keepsPrepCharSurname`。
- **目的**：真实人名不被副词尾巴或介词字误杀。

### 5. 超长音频截断不写缓存 — `DirectTtsPipeline.java` + `CloudAiTtsEngine.java`
- **修改**：`bos` / `cacheTee` / `offTee` / `cacheRaw` 四处增加 `overflowed`/`cacheTruncated`；超 `MAX_CACHEABLE_PCM_BYTES`（或 2MB raw）后停止写入，且 **不** `CloudPcmCache.put` / `writeCacheAudio`；预取溢出时 `res.pcm = null` 回退主流程完整流式。
- **目的**：避免半句音频落盘后二次播放从中间断开。

### 6. 音频后处理奇数字节与立体声 — `AudioPostProcessCallback.java`
- **修改**：`pendingByte`/`hasPendingByte` 跨包拼 16-bit 采样；立体声左右独立 `dcPrevX/Y`；`done()`/`error()` 丢弃残留字节；低频 EQ 保持 0 dB（不增厚发闷）。
- **目的**：消除丢采样爆音与立体声 DC 串扰。

### 7. Gemini 3.8 指令与缓存键 — `CloudAiTtsEngine.java` + `DirectTtsPipeline.java`
- **修改**：`gemini-3.8-flash-tts` 导演说明写入正文 `### DIRECTOR'S NOTES`，不再写无效的 `speech_metadata.style`；`cacheKeySpeed`/`cacheKeyPitch` 按引擎能力归一化（Gemini 固定 speed/pitch；Fish/OpenAI/智谱固定 pitch），内外缓存键共用规则。
- **目的**：指令真正生效；调速/调调后不会误命中旧缓存。

### 8. 配额/鉴权误判收紧 — `CloudAiTtsEngine.java` + `readme`
- **修改**：`isQuotaOrAuthError` 去掉裸 `"401"` / `"exceeded"`；用 `hasHttpStatus` + `quota exceeded` / `rate limit` / `invalid_api_key` 等精确短语；readme 熔断描述统一为 **3 次 / 20 秒**。
- **目的**：不把 `deadline exceeded` 或请求号里的数字当成欠费/鉴权失败。

### 9. 自 v72_fix4 保留（参考包未覆盖）
- Edge 6s 建连 + 总超时、预取取消关 socket。
- 混排中的内置语音异常时自动降级至本地离线音色，并确保回退音色按目标角色准确生效。
- fix3 音质：低频不增厚（0 dB @ 160Hz）、presence/de-esser 参数。

### 10. 测试
- 同步参考包 `CloudTtsCoreTest.java`（配额判定、缓存键、角色名等断言）。

---

# MultiTTS MD3 增强版 (v1.8.4 / build 85 · v70)

在 MultiTTS 原版基础上，重构了全局 **Material Design 3** 护眼高对比界面（日/夜间双色同步），接入 **9 家云端 AI 语音引擎 + OpenAI 兼容协议 + 本地/第三方 HTTP 直连**，并补全了 **AI 文本人物分析、静默后台入表、多音字纠错词库、上下文情绪调速、广播级音质美化与弱网本地兜底** 完整闭环。

**Telegram 群组：** [multitts-md](https://t.me/+8dfq3TzJLSMzM2Q1)

## 核心特性（v70）

### 1. 全局 Material Design 3 统一界面

* **日 / 夜间护眼高对比规范**：浅色采用冷雾灰衬底（`#E3E9EB`）+ 1dp 描边纯白立体卡片（`#FFFFFF`）+ 矿石青（`#006B6F`）；深色采用深岩灰（`#101415`）+ 深炭灰卡片（`#1A2022`）+ 柔矿青（`#76D1D4`）。

* **视觉与交互一体化**：主界面、侧滑栏、声音池、角色管理（区分**旁白青绿**与**对话暖橙**指示条）、软件设置，以及所有云端/AI 扩展页面与弹窗均统一为同一套 MD3 卡片与胶囊交互。

* **无打扰更新机制**：同 `versionCode: 85` 打包，支持随时覆盖升级或回退旧版；设置页「检查软件更新」静默检测 Release。

### 2. 9 家云端 AI TTS 引擎 + EdgeV2 + HTTP 直连

支持多行 API Key 自动轮询（触发 `401`/`403`/`429`/`5xx` 自动顺延下一个 Key），所有下拉模型与音色均附中文用途说明及「自定义模型 ID...」：

* **智谱 GLM-TTS**（新增）：接入官方 `open.bigmodel.cn/api/paas/v4/audio/speech`（`glm-tts`，内置 `tongtong`、`xiaochen`、`chuichui`、`jam`、`kazi`、`douji`、`luodo` 等音色），并自动向 AI 人物/多音字分析复用 `glm-4.7-flash` 免费文本模型。

* **OpenAI / OpenAI 兼容协议**：支持 `gpt-4o-mini-tts` 导演指令，独立兼容分组支持 CloneTTS、CosyVoice、GPT-SoVITS、VoxCPM 等（支持一键拉取 `/api/voices` 或 `/v1/voices`）。

* **Google Gemini TTS**：内置 30 个官方预设音色与导演指令控制（`gemini-3.8-flash-tts` / `2.5` 系列）。

* **Xiaomi MiMo**：支持标准合成、文字捏音色、参考音频克隆（`mimo-v2.5-tts` 系列）。

* **Fish Audio**：默认 `s3-pro-free`（支持 `s3-pro`、`drama-3`、`s2.1-pro`、`s2-pro`），支持 32 位 `reference_id`。

* **阿里云百炼 DashScope**：支持 `qwen-audio-3.1-tts-flash/plus` 一键上传音频复刻及 `qwen3-tts-flash` 系列。

* **微软 Azure / Amazon Polly / 火山引擎**：完整支持 SSML、AWS SigV4 签名与情感 `style` 控制。

* **内置 EdgeV2 与普通 HTTP 直连**：自动换算语速/音调、解析 WAV 采样率并支持本地单并发保护；含 `<js>` 或 `POST` 的规则保留走宿主原生管线。

### 3. 智能人物分析与跨句防串音

* **AI 书籍人物分析**：支持导入 **TXT（自动识别 UTF-8 / GB18030 / UTF-16）/ EPUB / MD / 剪贴板**，AI 与本地规则混合提取人物、合并别名与性别年龄，按已启用声音池均衡分配并严格同性别兜底，直接写入原生 `VoicePair` 分配表。

* **边读边静默分析**（可选开启）：朗读时在后台单线程滑窗扫描新出场人物并自动入表，零阻塞当前播放。

* **跨句对话状态机（`DialogueContextTracker`）**：

  * 自动过滤表强调的双引号（如 `“九转金身诀”`）与内心独白（如 `心想：` / `暗道：`），还原为旁白朗读；

  * 维护双人/多人活跃对话记忆，遇到章节分隔或长旁白（`>80` 字）自动清空防串音；

  * 前文出现 `XXX说道：` 且原生未命中时，自动反查原生角色分配表精准绑定音色。

### 4. 广播级音质美化、弱网兜底与实时诊断

* **全局音频后处理（本地与在线引擎通用）**：

  * **去直流偏置（DC Blocker）+ 首帧 4ms 淡入**：消除离线与在线音色切换时的咔哒声；

  * **快攻慢放 AGC 限幅**：带噪声门限的音量自动拉齐，消除呼吸抽吸感；

  * **三段清澈播音 EQ**：低频温润（`+1.2dB @ 160Hz`）+ 人声临场提亮（`+2.2dB @ 2800Hz` 消除发闷）+ 齿音柔化（`-2.0dB @ 5200Hz`）；

  * **自然呼吸停顿**：句末/省略号/逗号自动补齐短静音。

* **上下文情绪与语速自适应（`ContextProsodyAnalyzer`）**：本地零延迟识别紧张、悲伤、轻声、欢快、疑问语气，动态微调语速/音调并联动云端导演指令。

* **分角色独立微调（`RoleProsodyManager`）**：支持按角色名或音色名独立调节语速偏移（`-30~+30`）、音调偏移（`-20~+20`）与句尾额外停顿（`0~400ms`）。

* **弱网/熔断自动降级（不断流）**：主在线引擎连续失败 2 次进入 20 秒熔断冷却，并自动无缝降级至同性别本地离线音色或健康备用音色继续朗读。

* **实时合成诊断日志（`TtsDiagnostics`）**：记录最近 50 条合成流水（原文预览、命中角色/音色、实际引擎、降级状态、耗时），方便快速排查外部阅读器配合问题。

### 5. 实用工具（统一整合在「软件设置 → 关于」）

* **AI 模型与服务配置**：人物分析、多音字词库与云端三方共用，支持一键引用已配云端引擎（含智谱、Gemini、通义、MiMo、DeepSeek 等）与多 Key 轮询测试。

* **AI 多音字纠错词库**：自动提取易错多音词/生僻人名地名并写入 `replaces.yaml`（朗读时零延迟本地替换），支持一键复制给 Legado。

* **WebDAV 与全量备份**：支持坚果云 / Alist 等 WebDAV 上传恢复或剪贴板导入导出。

## 编译与构建说明

1. 本仓库仅托管云端 AI 语音引擎与 Material Design 3 界面扩展模块的开源源码。
2. 推送代码后可通过 GitHub Actions（`gradle testReleaseUnitTest assembleRelease`）自动完成扩展模块的单元测试与编译构建。
3. 完整客户端集成与签名仅用于个人自用环境，闭源基础组件及本地合包脚本不随本仓库分发。
