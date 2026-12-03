# MultiTTS MD3 魔改版 (v1.8.4 / build 85)

在 MultiTTS 原版 `1.8.3` 基础上，加入了 **Material Design 3 界面**、**8 家云端 AI 语音引擎**、**OpenAI 兼容协议**，以及**本地/第三方 HTTP 引擎直连通道**，并修掉了原版不少后台崩溃、配置丢失和重载闪烁问题。
<strong>Telegram 群组：</strong> <a href="https://t.me/+8dfq3TzJLSMzM2Q1" rel="nofollow">multitts-md</a></br>

## 主要改了什么

### 1. 新界面与交互
- 引擎管理页对齐 MultiTTS 原生浅色/深色质感，**云端 AI 引擎、OpenAI 兼容协议、HTTP 引擎、本地离线引擎**分区紧凑展示。
- 同一来源的 HTTP 引擎自动折叠成一组，支持直接展开查看和编辑。
- 单独加了**「音色」管理页**，支持多音色挂载、独立试听（含 WAV 采样率自动同步）、自定义试听文本（可测长段落并发）。
- **一键拉取服务端音色**：HTTP 与 OpenAI 兼容分组支持「拉取音色」，自动识别 `/api/voices` 或 `/v1/voices` 返回的音色列表并多选一键导入。
- **无闪烁重载**：单击顶栏「重载数据」改为局部列表刷新，去掉整页重建带来的闪屏问题。
- **完整备份/恢复**：右上角菜单支持剪贴板一键备份/恢复所有云端与 HTTP 引擎（含 `header`、`note` 及音色音频参数），并可查看请求次数、缓存命中率、平均耗时和清理磁盘缓存。

### 2. 接入 8 家云端 AI TTS 引擎 + OpenAI 兼容协议
不用自己写复杂的 HTTP 脚本，填好 Key 和模型就能直接用：
- **OpenAI（官方及中转）**：支持 `gpt-4o-mini-tts` 等模型和音色指令。
- **OpenAI 兼容协议（自建/第三方）**：独立分组，适合 CloneTTS、CosyVoice、GPT-SoVITS 等自建服务，默认留空不强塞官方预设音色，支持批量拉取音色。
- **Google Gemini**：内置 30 个官方预设音色 + 语气指令。
- **小米 MiMo**：支持标准流式、音色设计、以及本地选 MP3/WAV 做声音克隆；中文文件名会自动转成合法英文数字代号，不影响原版音色编辑弹窗保存。
- **Fish Audio**：支持填 32 位 `reference_id`，预设模型更新为 `s2.1-pro-free`、`s2.1-pro`、`s2-pro`、`s1`。
- **微软 Azure**：支持 SSML 语速、音调与情感 `style`。
- **阿里云百炼 DashScope**：接入最新 `voice-enrollment` 音色复刻接口（`create_voice` + `query_voice` 轮询）与 `qwen-audio-3.1-tts-flash`/`plus`（`SpeechSynthesizer`），按所选模型动态切换上传复刻/合成界面，默认音色 `longanhuan_v3.1`。
- **Amazon Polly**：支持 AWS SigV4 签名。
- **火山引擎**：支持 `volcano_tts` / `volcano_mega` 与情感风格。

### 3. 本地 / 第三方 HTTP 引擎直连与音频一致性
- **普通 HTTP 直连通道**：不含 `<js>`、`@js:` 或 `POST` body 的普通 HTTP GET 引擎（如 CloneTTS `/api/tts`）与云端引擎统一走 `CloudAiTtsEngine` 直连管道：
  - 默认 **30 秒读取超时**，解决本地模型推理慢导致原生 5 秒 `504` 超时的问题。
  - **顶栏语速自动换算**：自动把 MultiTTS 顶栏滑块默认值 `50` 换算为 `1.00x`，解决直传 `speed=50.0` 导致语速飞快、音调偏高的问题。
  - **双占位符兼容**：同时兼容 `{{voiceCode}}` 与 `{{voice}}`，批量导入与新建音色自动补全 `{{voiceCode}}`。
  - **本地单并发保护**：`127.0.0.1` / `localhost` 自动限制单并发请求，避免本地推理服务过载。
  - **保留复杂脚本兼容**：含 `<js>` 或 `POST` 的 Legado 规则仍保留走原生 `RequestObject` 引擎。
- **首句快出声 + 后台预合成**：长段落自动拆句，第一句切短先请求，后面几句并发提前合成，减少翻页和切章等待。
- **修掉变声与重复**：自动解析 16-bit PCM / 32-bit IEEE float WAV 头采样率并同步到系统播放采样率，避免被 MultiTTS 原生音频管线二次变速变调。
- **快速切段不串音**：给每次朗读加了独立代次编号，阅读里点停或快速切下一段时，上一句没跑完的网络任务会立刻作废。
- **弱网自动重连 + 本地缓存**：遇到 Keep-Alive 断连、超时或 `429` 限流会自动退避重试；常用短句自动缓存到本机。

### 4. 修掉原版一批暗病 & 体积瘦身
- 修复没有离线语音包时重启或「重新载入配置」把云端/HTTP 引擎清掉的问题。
- 修复删除引擎后因缓存未清理导致的“复活”问题，同步清理 Room、内存缓存与 `engines.yaml`。
- 自动修复旧版克隆音色因中文/空格文件名导致「代号不合法」无法编辑保存的问题，打开一次引擎管理页即可自动迁移。
- 修复 `TTSService` / `ForwardService` 退出时未持有锁却强行释放 `WakeLock` 导致的闪退。
- 修复原版静态线程池单线程排队和并发竞争问题。
- 打包脚本改用压缩存储 18 个微软 HD `.so` 库，成品 APK 从约 `192 MB` 降到约 `153 MB`。

## 怎么编译和打包

1. `GitHub_CloudMD3_Project` 推送到 GitHub，通过 Actions 自动编译出 `app-release-unsigned.apk`（只包含云端和 UI 模块）。
2. 把编译产物放到本地目录后运行 `build_all.ps1`：
   - 反编译并合并 `smali_patches` 与云端模块到 `classes3.dex`
   - 调用 `make_hd_apk.py` 注入微软 HD 语音库并执行对齐和 v1/v2/v3 签名
3. 成品输出在 `out\MultiTTS_1.8.4_MD3_release.apk`，直接用 `adb install -r out\MultiTTS_1.8.4_MD3_release.apk` 覆盖安装即可。

自用，所以打包必须原材料不在这里
