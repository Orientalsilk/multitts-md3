基于 MultiTTS 官方 `1.8.3 (84)` 进行现代化重构与深度稳定性修复，集成了 **Material Design 3** 统一界面、**8 大云端 AI TTS**、**自定义 HTTP TTS**、**离线高清语音包增强**以及**并发调度与底层崩溃修复**。

## 核心优化清单（相比官方 v1.8.3 原版）

### 1. 界面与版本升级（Material Design 3）
- **版本升级**：版本号升级至 `v1.8.4 (85)`。
- **MD3 主题重构**：重写引擎管理页（`CloudEngineActivity`）与配置弹窗（`AddCloudEngineBottomSheet`），采用 Sage 鼠尾草绿 MD3 配色，完整适配日间 / 深色模式与状态栏/导航栏沉浸着色。
- **三分组与便捷工具**：引擎页划分为「云端 AI TTS / HTTP 协议 TTS（按版本分组）/ 内置离线引擎（只读）」；菜单支持**自定义试听文本、运行统计与磁盘缓存清理、孤立克隆音频清理、剪贴板 JSON 备份恢复**。

### 2. 离线引擎与原生库（`.so`）增强
- **升级微软语音 `.so` 原生库**：提升微软离线引擎的稳定性与兼容性。
- **支持 HD 高清语音包**：适配高清音色包打包与加载（`make_hd_apk.py`），离线听感更清晰。
- **修复百度 24k 音色问题**：解决官方原版在百度 24k 语音上的播放与采样率兼容异常。

### 3. 原生集成 8 大云端 AI TTS + 音色克隆
- **支持 8 家主流云端语音**：
  - **OpenAI Speech**
  - **Google Gemini TTS**（内置 30 个官方音色与导演指令）
  - **Xiaomi MiMo**（标准流式、声音克隆、音色设计与情绪风格预设）
  - **Fish Audio**（支持 `s2.1-pro-free` 等模型与语速调节）
  - **Microsoft Azure Speech**（SSML 语速 / 音高 / 情感风格）
  - **阿里云百炼 DashScope**（Qwen3 TTS 流式 + 一键上传音频复刻 `qwen-voice-enrollment`）
  - **Amazon Polly**（AWS SigV4 签名）
  - **火山引擎 Volcengine**（情绪与语速 / 音高调节）
- **克隆音频外置存储与自动迁移**：MiMo 声音克隆参考音频存入应用私有目录（`cloud_file:` 引用），自动迁移旧版超大数据库记录，避免数据库读写卡顿与 ANR。

### 4. 并发调度、长段流式与解码加固
- **双层限流与长段并发预合成**：`SynthesisLimiter` 按 `厂商 + API Key` 哈希共享 1~8 路并发配额防止 `429`；超过 115 字的长段落自动分句，通过 6 线程预合成池并发拉取、按序流式送入播放。
- **磁盘缓存与流式重试**：内置 120 条 LRU 磁盘缓存（`.tmp` 原子写入防并发读坏）；支持 3 次重试与 `429 Retry-After` 退避；`activeConns` 跟踪所有在途请求，切段或停止朗读时全部立即断开。
- **解码器防卡死**：`MediaCodec` 解码加全局串行锁与 12 秒防死循环超时，防止损坏音频拖垮合成队列。

### 5. 修复官方原版高危底层 Bug
- **修复 `R6/a` HTTP 基类竞态崩溃与单线程瓶颈**：移除无锁 `AtomicInteger` 引用计数，改为 `synchronized` 懒加载 **4 并发线程池**（空闲 60 秒自动回收），彻底解决并发切换空指针、重复释放瘫痪及无界队列卡死在单线程的问题（惠及 14 个共用该线程池的引擎）。
- **修复 `F6/l` HTTP TTS 引擎竞态与越界**：修复 `RequestObject` JS 引擎并发初始化/误销毁竞态，以及 `speaker.param` 含空段时 `charAt(0)` 越界崩溃。
- **修复后台服务 `WakeLock` 闪退**：为 `TTSService` 与 `ForwardService` 的 `onDestroy()` 补充 `WakeLock.isHeld()` 校验，消除 `WakeLock under-locked` 崩溃。

## 构建说明

1. **编译 Cloud MD3 模块**：推送本仓库代码触发 GitHub Actions（`Build Cloud MD3 DEX`），从产物下载 `app-release-unsigned.apk` 放到本地工作目录。
2. **本地合包与签名**：将配套 `smali_patches` 与 `build_all.ps1` 同步到本地反编译目录后运行：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\build_all.ps1
