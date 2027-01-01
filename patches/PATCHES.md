# MultiTTS 宿主补丁说明（PATCHES.md）

> 适用基线：MultiTTS **1.8.3 / versionCode 84**
> APK SHA256：`d3f7736b1bf162829677c0772a344696f8f5940e99f45879aa5e26070d0416af`
> 作者已删库、源码遗失，本文件是宿主层改动**唯一**的文字档案。任何一次升级/重建前先读它。

---

## 0. 补丁是怎么打上的

`build.py` 不按文件路径覆盖，而是按 **smali 的 `.class` 描述符**定位：

1. 反编译干净 `orig.apk` 得到工作树；
2. 扫全树建索引 `描述符 → 文件路径`（绕开 apktool 把同名目录改成 `a0.1`、`r4.1` 的问题）；
3. `smali_patches/**/*.smali` 里每个文件，按其 `.class` 找目标：
   - 能找到 → 覆盖原类（**修改**）；
   - 找不到 → 写入 `smali_classes3/<描述符路径>`（**新增类**）；
4. `smali_patches/AndroidManifest.xml` 整文件替换；`res_patches/` 按同名覆盖到 `res/`。

因此：**补丁文件里是什么，产物里就是什么**；不存在"部分生效"。

补丁集共 **25 个 smali**：22 个修改 + 3 个新增（`O6/CloudReloadHelper`、`O6/CloudReloadHelper$1`、`ui/voicepool/VoiceMetaTabFragment`）。

> **v25 更正**：v24 及以前收录的 `O6/a`~`O6/g` 与 `service/QuickHttpTileService` 共 **8 个文件与底包逐字节相同**，属于“收录了但没改”的空补丁——这也是此前所有包其实都没修掉 `O6/f` 崩溃的原因。v25 已删除这 8 个空补丁，并把真正的 `O6/f` 修复写入补丁集（见 §7）。

---

## 1. 核心 Hook（把宿主 TTS 主链路接到 cloud 模块）

### 1.1 `O6/i` —— 引擎工厂：造出 CloudAiTtsEngine
- **改动**：在方法 `load(Ljava/lang/Object;)Ljava/lang/Object;` 里，拿到 `Engine` 后先 `shouldUseCloudEngine(engine)`；为真则 `new CloudAiTtsEngine(Context, Engine, Speaker)` 直接返回（返回类型是 `LR6/h;`，cloud 侧 `implements h`）。
- **原因**：宿主所有在线引擎都走这个工厂，这是云引擎唯一的注入点，同时天然保证 `type == 0` 的本地离线音色不受影响。
- **重新定位**：搜 `Lorg/nobody/multitts/cloud/CloudAiTtsEngine;->shouldUseCloudEngine`；未打补丁时搜同一方法内 `LR6/q;->a(Landroid/app/Service;Lorg/nobody/multitts/tts/speaker/Speaker;)LR6/h;` 的调用点（缓存未命中后 new 引擎那一段）。
- **规模**：+28 / −5。

### 1.2 `R6/i` —— 合成主链：把请求交给 DirectTtsPipeline
- **改动**：两处合成入口
  - `b(Landroid/speech/tts/SynthesisCallback;)LO5/v;`（整段）→ `DirectTtsPipeline.tryHandle(Object, Speaker, SynthesisCallback)`
  - `g(Ljava/lang/String;Landroid/speech/tts/SynthesisCallback;)LO5/v;`（分段）→ `DirectTtsPipeline.tryHandleSegments(Object, List, SynthesisCallback)`
  - 返回 `"__UNHANDLED__"` 表示"我不处理"，继续走宿主原逻辑。
- **原因**：Edge/讯飞/火山/百度四条直连通道要绕过宿主 Cronet 与全局互斥锁，必须在"已经开始合成"这一层截流，且必须能无损回退。
- **重新定位**：搜 `__UNHANDLED__`；未打补丁时搜 `LR6/i;->b(Landroid/speech/tts/SynthesisCallback;)` 方法体开头的 `invoke-virtual {p0}` 序列。
- **规模**：+56 / −0（纯插入）。

### 1.3 `R6/p` —— 段落边界：给后处理一个分割点
- **改动**：`b(LR6/p;LL5/c;Ls5/c;)Ljava/lang/Object;` 中插入 `AudioPostProcessCallback.onHostSegmentBoundary(SynthesisCallback)`。
- **原因**：分角色响度平衡、软限幅、防咔哒需要按"段落"结算，否则整章一次性处理会爆内存、且无法做段落级淡入淡出。
- **重新定位**：搜 `onHostSegmentBoundary`；未打补丁时找 `LR6/p` 里对 `SynthesisCallback` 调用 `done()`/`error()` 的分支。
- **规模**：+4 / −0。

### 1.4 `Z6/o` —— 顶栏引擎排序
- **改动**：`c()V` 中插入 `CloudTtsConfig.applyTopBarSort(List)`。
- **原因**：让云引擎在顶栏按用户配置的顺序出现，而不是追加在末尾。
- **重新定位**：搜 `applyTopBarSort`；未打补丁时找 `Z6/o` 里构造引擎显示列表、准备交给 Spinner/RecyclerView 的那段。
- **规模**：+2 / −0。

### 1.5 `K6/d` —— 引擎列表过滤 + 重载窗口
- **改动**：`d()Ljava/util/ArrayList;` 返回前插入 `HostBridge.filterAvailableEnginePairItems(list)`；`i(Context)`、`j()` 首尾包 `CloudReloadHelper.beginEngineReload()` / `endEngineReload()`。
- **原因**：① 声音池里要隐藏"还没导入音色"的空引擎；② 引擎表批量写库时抑制宿主的中间态刷新，避免读到半截数据导致音色错配。
- **重新定位**：搜 `filterAvailableEnginePairItems`；未打补丁时找 `K6/d->d()` 里 `new ArrayList` 后逐个 `Engine` 填充的循环末尾（`return-object` 前）。
- **规模**：+11 / −0。

### 1.6 `O6/j` —— 角色库：跨句说话人解析与显示名同步
- **改动**：
  - `h(String,String,String)String`（角色→音色查找）前插入 `HostBridge.resolveHostRoleVoice(group, person, fallback)`；
  - `<clinit>` / `j()` 中插入 `HostBridge.syncVoiceItemDisplayNames()`。
- **原因**：宿主原生只按"精确角色名"匹配，中文小说里的别名/尊称/简称会各占一条；cloud 侧做归一化后再回查，并同步显示名，避免同一角色分裂成多个音色。
- **重新定位**：搜 `resolveHostRoleVoice`；未打补丁时找 `O6/j` 里以 `roleGroup`+`personName` 为入参、返回 `String`（voice id）的方法。
- **规模**：+18 / −0。

---

## 2. UI / 服务层

### 2.1 `TTSService` —— 回调包装与取消
- **改动**：`onSynthesizeText(SynthesisRequest, SynthesisCallback)` 里把原始 callback 换成 `AudioPostProcessCallback.wrap(...)`；`onStop()`/`onDestroy()` 里调 `DirectTtsPipeline.cancelAll()`；`onStartCommand`/`onDestroy` 增加 `WakeLock.isHeld()` 判断。
- **原因**：① 所有音频（含离线 `.so`）都要经过统一后处理；② 停止播放时必须立刻掐掉在途网络请求，否则继续下载、继续出声；③ 重复 release 唤醒锁会抛异常导致服务崩溃。
- **规模**：+24 / −12。

### 2.2 `ForwardService` —— 通知发送容错
- **改动**：`onStartCommand` 中通知发送包 `try/catch RuntimeException`；`b()`/`onDestroy()` 增加 `WakeLock.isHeld()`。
- **原因**：Android 13+ 无通知权限时 `notify()` 会抛异常；转发服务是常驻的，崩一次就再也不会自启。
- **规模**：+12 / −5。

### 2.3 `SettingActivity$a` —— 注入三个设置入口
- **改动**：`S(String)`（偏好页构建）里 `addPreferencesFromResource` 之后插入 `AppUpdateChecker.bindSettingPreferences(...)` 与 `bindDisclaimerPreference(...)`，新增 `cloud_webdav_backup`、`cloud_polyphonic_dict`、`cloud_check_update` 三项。
- **原因**：cloud 模块的 WebDAV 备份、多音字词库、检查更新没有独立设置页，挂在宿主设置里最省事，也不用改布局资源。
- **规模**：+38 / −0。

### 2.4 `MainActivity` —— 主题、侧滑栏、刷新、版本号
- **改动**（均在 `onCreate`，另有 `onOptionsItemSelected`、`t(String)` 小改）：
  - 开头 `CloudThemeHelper.applySavedNightMode(this)`；
  - `CloudReloadHelper.attachAutoReload(this)`（回前台时按脏标记刷新）；
  - 侧滑栏交给 `CloudDrawerHelper.setupDrawer(this, drawer)`；
  - 退出前 `Z6/o.d()` 刷新宿主全局配置；
  - **关于页版本号改为读 `PackageManager.getPackageInfo()` 的 `versionName` / `versionCode`**（原补丁写死 `"1.8.4"` + `0x55`(85)）。
- **原因**：前三项是 MD3 与自动刷新的接入点；最后一项是本次修正——写死版本会让"关于页 85 / 系统 84"打架，以后每次发版都要手改 smali。
- **规模**：+20 / −2。
- **维护提示**：改完 `apktool.yml` 的 `versionCode/versionName`（或构建时传 `--version-code/--version-name`），关于页会自动跟随，不要再改 smali。

### 2.5 `EngineActivity` —— 云引擎入口
- **改动**：`onCreate` 开头直接 `startActivity(CloudEngineActivity)` + `finish()` + `return`。
- **原因**：宿主的"引擎管理"页功能被 cloud 版完全覆盖，直接用新页面替代，避免两套 UI 并存。
- **规模**：+12 / −0。

### 2.6 `VoicePoolActivity` —— 菜单项
- **改动**：`onCreate` 菜单标题数组由 2 项扩为 3 项，新增 `"音色元数据校对"`。
- **规模**：+3 / −1。

### 2.7 `g7/a` —— 声音池 ViewPager 增加"音色元数据"页签
- **改动**：`w(I)Lg0/s;`（按 position 造 Fragment）里 `e()` 返回值由 2 改为 3，position == 2 时返回 `VoiceMetaTabFragment`。
- **规模**：+13 / −2。

### 2.8 `g7/c` —— 分组头/前缀 UI 交给 cloud
- **改动**：构造器注入 `BookAssignUiHelper.initGroups(...)`；`g(String,String)`、`n(...)`、`o(...)` 改为调用 `BookAssignUiHelper` 的 `bindHeaderView` / `createHeaderView` / `bindItemPrefixView` / `filterGroups` / `getItemViewType`。
- **原因**：书籍分组列表要显示"按书分组 + 角色前缀"，宿主原生 Adapter 不支持多类型 item，只能整体接管。
- **规模**：+69 / −69（就地替换）。

### 2.9 `VoiceMetaTabFragment` ★新增类
- **改动**：全新 Fragment，宿主原本没有。
- **原因**：承载"音色元数据校对"页签。
- **注意**：这是**宿主包名下的新类**，不属于 `cloud/`；曾经的旧补丁集漏了它，导致从干净底包重建后点开该页签必崩（`NoClassDefFoundError`）。已收录。

---

## 3. 稳定性 / 兼容性修补（与 cloud 功能无关，但必须保留）

| 类 | 方法 | 改了什么 | 为什么 |
|---|---|---|---|
| `F6/l` | `<init>(Context,Engine,Speaker)`、`c()`、`release()` | 参数数组取值前判 `String.isEmpty()`；`c()` 删两行无用指令 | 宿主原代码对空字符串直接 `charAt(0)`，引擎 `param` 为空时**必崩** |
| `G6/b` | `e(Lk5/c;)Lk5/g;` | `Double.parseDouble` 包 `try/catch Throwable` | 配置里的数值被写成非数字时崩在播放路径上 |
| `M6/a` | `a(Speaker)` | `Speaker.param` 为空则不拼 `new File(...)` | 空 param 会生成 `new File(null,null)` → NPE |
| `Q6/c` | `K(Context)` 等 4 处 `return` 前 | `CloudReloadHelper.beginSpeakerReload()` / `endSpeakerReload(bool)` | 音色批量保存时抑制宿主中间态刷新，防"读一半" |
| `R6/a` | `e()` | 改为 `synchronized`，池已 `isShutdown()` 时重建 | 宿主线程池被关闭一次后，`e()` 永远返回死池，之后所有合成静默失败 |
| `r4/b` | `cancel()`、`d(...)` | 取消时调 `SpeechSynthesizer.StopSpeakingAsync()`；合成失败分支修正跳转 | 微软 HD 库取消后不释放，再次合成会卡死 |
| `O6/h` | `onRemoval(...)` | **仅反编译格式差异**（`.registers`↔`.locals`、标签重命名），无语义改动 | 可保留也可删除，不影响产物 |

---

## 4. 非 smali 补丁

**`smali_patches/AndroidManifest.xml`**（整文件替换）相对官方只多：

- 权限：`android.permission.REQUEST_INSTALL_PACKAGES`（应用内更新下载后安装）
- 组件：`cloud.ui.CloudEngineActivity`（exported=false）、`cloud.ui.AiRoleAnalyzerActivity`、`cloud.ui.CloudHelpActivity`、`cloud.ReaderBookNotificationService`（`exported=true` + `BIND_NOTIFICATION_LISTENER_SERVICE`）

**`res_patches/`（42 个文件）**：全部是**同名覆盖**——`layout/`、`layout-v22/`、`drawable/`、`values/`、`values-night/`、`values-v23/`、`xml/`。因为文件名不变，资源 ID 稳定，不需要改 `public.xml`。

---

## 5. 以后怎么加新 hook（照这个流程）

1. 在 `cloud/` 里加一个**静态、无状态**的入口方法（参考 `DirectTtsPipeline.tryHandle`，返回 `"__UNHANDLED__"` 以支持回退）——**优先在 cloud 里加能力，而不是改宿主**。
2. 确实必须改宿主时：反编译底座 → 定位方法 → 只做"插入调用"，不改原指令、不删原分支。
3. 把改过的类整文件放进 `smali_patches/`（保持原目录结构），新类放同包路径。
4. 跑一次 `build.py`，**必须看到 `逐类比对：0 差异 ✓`**；出现差异说明补丁与产物不一致，别发版。
5. 在本文件追加一节：改了什么 / 为什么 / 怎么重新定位。

## 6. 已知边界

- 基底冻结在 1.8.3/84：**不能升级宿主本体**，只能打补丁。上游 bug、厂商 TTS 协议变更，都只能在 `cloud/` 里兜。
- 反射访问的宿主混淆符号（`O6.j`、`Q6.c`、`R6.i`、`Z6.o`、`K6.d` 等）与这份底座**一对一绑定**；只要始终从同一份 `orig.apk` 出发就不会漂移。
- `HostBridge.verifyHostContract()` 只校验"类是否存在"，不校验方法签名；改完宿主建议手动抽查本次动过的方法。


---

## 7. 崩溃修复：`O6/f.e()` 的 `StringIndexOutOfBoundsException`

### 7.1 病灶

宿主 `O6/f.e(String, O6/e)` 用正则逐段切分文本时：

```smali
sub-int/2addr v12, v5        # start = matcher.start() - 1
...
invoke-virtual {v11}, Ljava/util/regex/Matcher;->end()I   # end
move-result v13
invoke-virtual {v4, v12, v13}, Ljava/lang/String;->substring(II)Ljava/lang/String;
```

`v5` 恒为 `1`（`P6/d.b = 5` 时该分支唯一取值），所以匹配落在字符串第 0 位时 `start = -1`，
`substring(-1, end)` 直接抛 `StringIndexOutOfBoundsException`。含“开头即命中”的文本（表情、标点前缀、
某些角色标记）就会闪退。

### 7.2 修复

在 `sub-int/2addr v12, v5` 之后把负值钳到 0，并在 `end < start` 时跳过本次 `substring`：

```smali
if-gez v12, :cond_o6f_start_ok
const/4 v12, 0x0
:cond_o6f_start_ok
...
if-ge v13, v12, :cond_o6f_end_ok
goto :goto_4
:cond_o6f_end_ok
```

- **规模**：+11 行（4624 → 4635）。
- **安全性**：该区间无 try/catch 异常表；新增标签与寄存器 `v12/v13` 不与既有标签冲突；
  `goto :goto_4` 是循环头，语义等同“本轮丢弃、继续下一段”。
- **重新定位**：搜 `:cond_o6f_start_ok`；未打补丁时搜
  `O6/f;->e(Ljava/lang/String;LO6/e;)Landroid/util/Pair;` 里 `Matcher;->end()I` 之后紧跟
  `String;->substring(II)` 的位置。

### 7.3 验证

并入后整包重建：11,768 类、语义级差异 0；`O6/f` 是补丁集里 22 个“真实修改”之一（与底包 diff 非空）。

## 8. fix28：重载崩溃 / 数据丢失（新增 3 个宿主 hook）

| 类 | 方法 | 插入的调用 | 为什么 |
|---|---|---|---|
| `h7/e` | `k()` | `setRejectedExecutionHandler(new AsyncFallbackHandler())`（在 `sput-object a` 之前） | 该池是 `max=5 + SynchronousQueue + AbortPolicy`，满即抛 `RejectedExecutionException`；「重载数据」在 UI 线程提交且不捕获 → 线程直接崩 |
| `N6/a` | `e()`（重载数据） | 入口 `ReloadSafety.beforeReload()` | 解压前把 `voice/` 改名 `voice.mtbak`、`config.yaml` 复制 `.mtbak`，崩了能回滚 |
| `N6/a` | `f()` | `ThreadPoolExecutor.execute(r)` → `PoolGuard.submit(pool, r)`（fix29） | 不依赖池上 handler 是否装上：池满就地起守护线程，UI 线程永不抛 |
| `TTSService` | `onCreate()` | `super.onCreate()` 之后 `ReloadSafety.heal()` | 冷启动自愈：配置 0 字节 / voice 残缺 → 用 `.mtbak` 还原 |

**怎么重新定位**：`N6.a.e()` 是 `static void` 无参、`.locals 15`，第一条 `.line 1` 后全是解密字符串；
`f()` 在文件尾部，`invoke-static {}, Lh7/e;->k()` 后紧跟 `invoke-virtual {..}, ThreadPoolExecutor;->execute(Ljava/lang/Runnable;)V`。
`h7.e.k()` 里 5 线程池构造后紧跟 `sput-object v1, Lh7/e;->a`，hook 就插在这条之前。
**验证方式**：`java -jar tools/apktool.jar b <含这 3 个类的工程>` 必须成功，且 `strings classes3.dex | grep AsyncFallbackHandler` 有命中。

`AndroidManifest.xml`：撤回 fix18 给 `TTSService` 加的 `BIND_TTS_ENGINE` 权限——该权限是 signature|privileged，
第三方朗读 App 不持有，声明在 service 上会让它们 bind 直接被拒，与底包保持一致。

### 附：fix30 启动兜底 provider（清单一行，不依赖 smali 补丁）

```xml
<provider android:authorities="org.nobody.multitts.bootguard" android:exported="false"
          android:name="org.nobody.multitts.cloud.BootGuard"/>
```

系统在 `Application.onCreate` 之前实例化全部 provider，所以 App 一启动就会跑
`PoolGuard.ensure()`（把 `h7.e.k()` 的池换成带拒单兜底的 handler）与 `ReloadSafety.heal()`（回滚上次崩掉的重载）。
这条路径与 smali 补丁互不影响：补丁没打进去也照样生效。

### 附：fix31 怎么用诊断页判断兜底是否生效

打开「实时合成诊断」，最上面会出现一条：

```
启动兜底 · 线程池 · handler=AsyncFallbackHandler   [OK]
```

- `handler=AsyncFallbackHandler` → 兜底已装上，重载不会再抛 `RejectedExecutionException`；
- `handler=AbortPolicy` 或 `取不到:ClassNotFoundException` → 兜底没装上，
  说明这个 APK 里的 `BootGuard`/`PoolGuard` 不是最新那份（回到 `verify_build.py` 核对产物）。

---

## 9. fix32（校对页卡死）：本轮没有宿主 smali 改动

fix32 只改云端 Java（`VoiceMetaStore` 列表增量渲染 + 新增 `MainThreadWatchdog`），
`smali_patches/` 与 `AndroidManifest.xml` 与 fix31 **完全一致**，照旧整目录覆盖即可，无需重新挑文件。

装完后判读：

- 停在「音色元数据校对」页，上下猛滑、连按「刷新 / 一键归位 / 自动打标 / 切换过滤」，
  应始终跟手、不再弹「MultiTTS 没有响应」；
- 万一还卡：`/sdcard/Android/data/org.nobody.multitts/files/stall/mainstall_*.log`
  （或 App 私有目录同路径）里会有主线程栈，同时在「实时合成诊断」里有一条 `主线程卡顿`。
  把那个 log 发我，这次是真的能定位到行。

## 10. fix33（voice 目录被清空）：同样没有宿主 smali 改动

`smali_patches/` 与清单继续与 fix31 一致。本轮只改云端 Java（`ReloadSafety` / `PoolGuard`）。

装完后判读：

- 「实时合成诊断」里出现 `重载数据 · 自愈 · 已回滚 voice (0 -> N)` → 备份救回来了，音色目录已还原；
- 出现 `重载数据 · 备份 · voice.mtbak=true…` 但 self-heal 没触发 → 说明重载这次真跑完了，备份被正常清理；
- 手动核对：`files/voice` 里文件数应等于你原来那份，`files/voice.mtbak` 成功重载后会被删掉。

## 11. fix39（顶栏引擎名）：纯云端 Java，宿主 smali / 清单零改动

`smali_patches/` 与 `AndroidManifest.xml` 与 fix31 完全一致，整目录覆盖即可。

本轮把「微软语音 / Edge接口 从哪来」查到了底：**数据库 engine 表的 name 列**，不是 yaml。
顶栏 chip 走 `K6.d.d()` → `PairItem(Engine.name, Engine.code)`，`Engine` 来自 `K6.d.c()` →
`engineDao().d()`；yaml 只在「重载数据」时逐条 upsert 进表，**从不删多余行**。

装完后判读（「实时合成诊断」里搜 `顶栏引擎 · 名字权威`）：

- `引擎表 N 行 · yaml M 个 · 幽灵行 0 · 未导入 0 · 改名冲突 0` → 表和 yaml 已对齐，顶栏不会再跳名；
- `幽灵行 [ms=微软语音, …]` → 这些 code 只存在于库里、yaml 没有；顶栏里它们若没音色会被自动隐藏，
  想彻底清掉就在引擎页对它们「删除」（不会误删有音色的引擎）；
- `改名冲突 3 · 已按 yaml 改回 3 行` → 就是原来跳名的那几个，已经按 yaml 名字写回表了。

## 12. fix40（重载不再搬 voice/）：纯云端 Java，宿主 smali / 清单零改动

`smali_patches/` 与 `AndroidManifest.xml` 与 fix31 完全一致，整目录覆盖即可。

改动就一处核心：`ReloadSafety.snapshot()` 里 `voice.renameTo(voice.mtbak)` **整段删除**。
`files/voice/` 在重载全程原地保留，只把 7 个小 yaml 复制成 `.mtbak`。

装完后判读（「实时合成诊断」）：

- `重载数据 · 备份 · voice 原地保留 · 快照 N 个 · config.yaml.mtbak=true` → 新版在不搬 voice 的前提下备份了配置；
- `重载数据 · voice 核对 · 快照 N 个 · 现在 N 个 · 没少文件` → 重载没让任何文件消失；
  若出现「少了 K 个 […]」→ 那就是宿主真删了文件，把这条发我，名单会直接指到具体文件；
- `顶栏引擎 · 库内引擎 · N 行 [code=name, …]` → 数据库 engine 表实际内容；
- `顶栏引擎 · yaml 扫描 · config.yaml: 13 个 […] | engines.bak.yaml: 8 个 [microsoft=微软语音, edgetts=Edge接口] …`
  → 这条能一次定死那 8 个老名字来自哪个文件。

## 13. fix41（合并那版 reloadsafety）：纯云端 Java，宿主 smali / 清单零改动

与 fix40 相比只多一层：`voice/.mtbak_yamls/` 备份 voice 内部的 yaml + `healRoot` 还原；
`files/voice/` 依旧原地不动，绝不 rename。

装完后判读（「实时合成诊断」）：

- `重载数据 · 备份 · voice 原地保留 · 快照 N 个 · voice 内 yaml=? 个 · config.yaml.mtbak=true`
  - **`voice 内 yaml=0 个`** → yaml 不在 voice/ 里，"搬走 voice 导致读不到 engines.yaml"这条就不成立，
    那就看「顶栏引擎 · yaml 扫描」里哪个文件带着那 8 条老名字；
  - **`voice 内 yaml>0 个`** → 说法成立，`.mtbak_yamls` 已经在替你兜住 voice 内的 yaml。
- `重载数据 · voice 核对 · 快照 N 个 · 现在 N 个 · 没少文件` → 重载没让任何音色文件消失。

## 14. fix42（自动打标永远更新 0 个）：纯云端 Java，宿主 smali / 清单零改动

根因：`cloud:<引擎 code>` 是**引擎级**声音池条目，候选筛选认为"可采样"，
但采样时拿带前缀的原串去比 `sp.id/sp.code`（永远不等），取 speaker 失败又静默返回 null。
于是同一批条目每轮都失败、都留在待办里。

装完后判读：点「自动打标」，toast 应该变成

- `打标完成：更新 N 个（关键词 / Gemini / 声学 …）` —— N>0 说明采样通了；
- 若仍失败，会直接写明 `采样失败 K（speaker_null×…, synth_empty×…）`：
  `speaker_null` = 该引擎库里真没有这条 speaker；`synth_empty` = 云端返回空音频（key/额度/网络）；
  `non_cloud` = 该音色本来就不在采样范围内。

---

## 15. fix43（自动打标永远无效 —— 原生音色根本没进采样候选）

**根因**：`probeableCloudIds()` 只放行云端引擎，`probe()` 对非云端一律 `non_cloud` 直接返回。
但用户 271 条"待确认"几乎全是宿主原生音色（`xfpeiyin_*`、火山翻译、小米语音、字节跳动、Edge、MS、BD），
它们不是云端类型 → 永远进不了候选、永远采不到样。云端那 6 条 `pcm_short` 只是表象。

**改动**（`DirectTtsPipeline.java` / `VoiceProbeSampler.java` / `VoiceMetaStore.java`）：

1. 新增 `DirectTtsPipeline.canProbeDirect(engine, speaker)` 与
   `probePcmBlocking(ctx, engine, speaker, text, timeoutMs)`：复用已有 Java 直连客户端
   （`EdgeFreeTtsClient` / `XfPeiyinTtsClient` / `VolcTranslateTtsClient` / `BdoTtsClient`），
   客户端本来就 `sink.onPcmAvailable(allPcm, …)` 吐 **PCM16**，直接收流即成，无需解码；
   8s 超时 + `cancel()`，失败原因写 `DirectTtsPipeline.probeError`。
2. `VoiceProbeSampler.probe()` 增加"内置直连"分支：非云端但 `canProbeDirect` 成立 → 直采 PCM16，
   按 23k/24k 截 1.5s 返回 `Sample`；`probeableCloudIds()` 同步放行这批音色。
3. 云端失败文案由 `pcm_short` 改为 `bad_audio(字节数)`，并把原始响应前 16 字节可打印头写进诊断
   （`打标 · 采样 · <音色> / <引擎> · 云端响应 NB head=…`），JSON 报错体一眼可辨。
4. 每次打标上限 12 → 24 条，预算 120s → 180s。

**装完后判读**：点「自动打标」，`讯飞配音/火山翻译/Edge/MS/小米/字节` 的音色应开始出 `关键词` 或 `声学` 标签；
若仍失败，toast 会直接写 `direct:timeout` / `direct:HTTP 401` / `bad_audio(123B)` 这类可定位原因。

---

## 16. fix44（打标音色词典根本没接进链路）

**核对结果（先摆事实）**：`custom_voice_dict_v11.yaml` 共 **840 条**，覆盖 bdetts 777 / msctts 25 / sougou 18 /
bytedance 12 / xiaomi 4 / microsoft 4，**xfpeiyin 0 条**。而待确认的 271 条几乎全是 `xfpeiyin_*`。

**两个真 bug**：

1. `CustomVoiceDictStore.ensureLoaded()` 只读 `files/custom_voice_dict.yaml`，文件不存在就直接 `loaded=true` 返回 →
   `byId` 全空 → `lookupCached()` 永远 null → 关键词命中 0 条。这份文件必须手动「YAML词典 → 导入」才有。
2. `VoiceMetaStore.tagBtn` 的候选集先过 `probeableCloudIds()`，777 条 bdetts 采不到样 → 全被排除，
   **词典命中进不了打标清单**。

**改动**：

- 新增 `BuiltinVoiceDict`：词典 gzip+base64 内嵌（压缩 17.5KB / base64 23KB），无用户词典时自动解出并落盘
  到 `files/custom_voice_dict.yaml`；用户自己的文件仍优先；JVM 下退回 `java.util.Base64` 以便单测。
- `lookupCached()` 三级容错：去尾部 `_数字` → 拆 `engine_code` 再去尾缀 → 中文名（去 `(推)`、取显示名尾部 2~4 字）。
- `tagBtn` 候选集 = 可采样 ∪ 词典命中；词典命中直接出标签、不占采样配额。
- toast 追加 `词典内置840条/本批命中N`。

**判读**：装完点「自动打标」，toast 应出现 `关键词 N`（N>0）——那 N 条就是词典直接打上的，一次采样都不需要。
`讯飞配音` 那 271 条仍需靠 fix43 的直连采样，因为词典里没有它们的条目。

---

## 17. fix45（打标 = 引擎 + 唯一 id 的词典核对）

**用户判断是对的**：打标第一步就是核对「引擎 + 唯一 id」，引擎显示名叫什么都无关；不该先把采样当必经环节。

**改动**：

- 新增 `VoiceDictReconcile`：逐条 `id → engine+code → 唯一 code → 中文名尾部` 四级匹配，查不到就用引擎里真实
  speaker 的 `gender` + `VoiceAgeGender` 年龄 + 当前分组**自动补一条进词典**（内存生效 + 落盘
  `files/custom_voice_dict_auto.yaml`）。
- `CustomVoiceDictStore`：新增 `byCode` 唯一索引、`addAutoEntry()`、`flushAuto()`。
- `VoiceMetaStore`：新增 `SRC_DICT`（「词典确认」）与 `setDictMetaIfChanged()`，只覆盖 guess/空，不碰人工已校。
- toast：`更新 X 条（标签 N：关键词/Gemini/声学；词典核对 M）· 词典内置840条/本批命中K/核对写回M`。

**边界（说清楚，不糊）**：核对能给的是**性别 / 年龄 / 分组 / 引擎归属**；10 个声色标签（低沉/清亮/沙哑…）
名字里没写就只能靠听，也就是 fix43 的直连采样。这两条现在是并行的，谁也不挡谁。

---

## 18. fix46（CI 单测挂掉的真正原因）

`BuiltinDictTest.testDecodesAllEntries` 在 GitHub Actions 失败、本机通过，差别就在
`testOptions.unitTests.returnDefaultValues = true`：Gradle 单测里 `android.jar` 的桩方法**返回 null 而不是抛异常**，
`android.util.Base64.decode()` 返回 null → `ByteArrayInputStream(null)` NPE 被吞 → 解出空串。

修法（`BuiltinVoiceDict.yaml()`）：先 `java.util.Base64.getMimeDecoder().decode(...)`，解不出再退回
`android.util.Base64`，两者都拿不到就返回空串。已用「自建空桩 `android.util.Base64` 返回 null」的环境复现验证：
`len=135081 entries=840 OK`。

---

## 19. fix47（词典落盘位置 + 统计刷新）

**词典到底在哪**：

- 内置词典 `BuiltinVoiceDict` 编译进 dex（gzip+base64），不是文件；`ensureLoaded()` 时才落盘点。
- 用户词典 `custom_voice_dict.yaml`、自动补全 `custom_voice_dict_auto.yaml`。
- 旧版写 `getFilesDir()` = `/data/user/0/org.nobody.multitts/files/`（**内部私有，资源管理器看不到**）；
  宿主的 `config.yaml` / `engines.yaml` 在 `externalFilesDir` = `Android/data/org.nobody.multitts/files/`，两者不是同一目录。

**fix47 改动**：

- `CustomVoiceDictStore.dictDir()/pickDir()/dictFile()`：统一落 `externalFilesDir`，拿不到才退回内部；
  读取按 external → 内部兼容。
- 校对页计数：待确认 = `guess` 且无标签；新增「已打标」；`renderRef` 前 `flushIfDirty()+ensureLoaded()`；
  打标完成回调先落盘再重算。

---

## 20. fix48（内置 vs external 两份词典）

**结论**：留内置（dex 内嵌 840 条，唯一默认数据源，~17.6KB gzip，不占 files 缓存），external 只存**用户差异**。

- `ensureLoaded`：内置层永远常驻，不再整份 dump 到 external。
- `isBuiltinMirror`：旧版 dump 出来的镜像文件（≥90% 键值同内置）直接忽略并记诊断。
- `dropBuiltinDuplicates`：导入时剔除与内置一致的条目，文件只留真差异。
- `clear()`：清空用户层后自动回到内置层。
- toast：`词典内置840+用户N/本批命中K`。

---

## 21. fix49（内置词典的引擎归属有错）

用户核实：`bdetts_lingguanshan` 其实是**讯飞配音「关山」**（池子 `xfpeiyin_guanshan_1`），火山若干音色也被归到 bdetts 下。

**原则**：引擎归属**以宿主池子为唯一权威**，词典只提供性别/年龄/标签；词典自己的 engine 字段仅供参考。

- `codeFuzzyMatch()`：词典 `lingguanshan` ↔ 池子 `guanshan`，尾部互相包含且**唯一**命中才认，多命中放弃。
- `VoiceDictReconcile`：每条比对宿主 engine 与词典声明，不一致计 `engineConflicts`，并把正确 engine 写入
  `custom_voice_dict_auto.yaml` 覆盖旧值。
- 诊断：`核对 N · 词典命中 M · 自动补全 K · 引擎纠偏 C · 写回 W`。

**边界**：顶栏有哪些引擎由宿主 engine 表 / config.yaml 决定，与词典无关；13→8 是 ReloadSafety/引擎表那条线。


---

## 22. fix50（词典定稿 759 条，dex base64 → assets）

- `app/src/main/assets/custom_voice_dict_seed.yaml`：校正后的 759 条（按 21 个官方包 + 实装 config.yaml 逐条核对）。
- `BuiltinVoiceDict`：删掉 dex 内嵌 gzip+base64，改 `setOpener(ctx.getAssets()::open)` 读 assets；读不到返回空串。
- `CustomVoiceDictStore`：`SEED_VERSION=12`；`ensureLoaded/refreshIfChanged` 注入 opener；文案 840 → 759。
- `BuiltinDictTest`：读 assets 文件断言 759 条 + opener 内容与文件一致。
- `verify_build.py`：新增「assets 种子 759 条」检查项。
- `build.py`：新增 `--assets`（默认 `app/src/main/assets`），第 [3/6] 步把 assets 整棵同步进 APK；
  没有 assets 就警告并提示会被 verify 拦住（否则 dex 已无 base64 兜底，词典为空）。

**边界**：讯飞配音 225 位、火山翻译 243 位按用户决定不补录；删除的 79 条是官方所有包里都查不到的剧场/旧版音色。


## fix52 / fix53 改动补充

### fix52（已装机验证通过）
- **Fish Audio 采样率向上兼容**：`CloudAiTtsEngine.java:1851` 由硬编码 `24000` 改为按 `speaker.sampleRate` 向上取值（`44100` / `32000` / `24000`），与导入默认值 `44100` 对齐，保留高音质。
- **静音消音修复 + 诊断增强**：`DirectTtsPipeline.java:567` 将 `resolveVolumeScale()` 中 `speaker.volume >= 0.0f` 改为 `> 0.0f`，防止音色库默认 `0.0f` 把 PCM 全乘静音；并在增强管线日志备注追加 `增益=%.2f sr=%d`。
- **人物表预扫与性别年龄判定修复**：`DialogueAttributor.java` 的 `survey()` 接入 `cueOk()` 并扩充复合词屏蔽、`NON_NAMES` 与 `isLikelyName()`；`stripColonNoise()` 扩充前导连词/介词剥离；`beginAttribute()` 合并前导/尾缀残缺变体；`Attr.addContext()` 先剥引号并剔除角色自身名字；`BookRoleScanner.MIDDLE_CUES` 移除单字 `"娘"` 改为多字词。
- **清幽灵缓存 + 采样 WAV 解码 + 原子备份**：`VoiceProbeSampler.java` 先走 WAV 解析再退回压缩解码并新增 `findExistingIds()`；`VoiceMetaStore.java` 新增 `pruneOrphans()` 与「清幽灵」按钮；`ReloadSafety.java` 改为 `.mtbak_tmp → FD.sync → renameTo`；`AudioPostProcessCallback.java` 补 18ms 升余弦淡入（`fadeInEnabled = (ctx != null)` 保护单测）。

### fix53（工程与文档收尾）
- **`build.py`**：新增 `--allow-partial-so`（默认仍严格校验 `REQUIRED_SOS` 全齐）；当 `--lib-dir` 路径不存在时输出 `[WARN]` 明确提示当前目录问题，不再静默跳过。
- **`VoiceProbeSampler.java`**：移除重复的私有 `stripIndexSuffix`，统一调用 `CustomVoiceDictStore.stripIndexSuffix` 单一实现。
- **`patches/verify_build.py`**：新增 `findExistingIds`、`pruneOrphans` 两项 DEX 校验，以及 `lib/arm64-v8a/*.so` 数量与 `libbd_etts.so` 存在性校验。

## 23. fix105（四家宿主内置离线引擎走直连内置）
- `DirectTtsPipeline.java`：新增 `isHostBridgeOfflineEngine`（微软离线/字节跳动 type0/小米语音/百度离线）；`tryHandle` 与 `tryHandleSegments` 放行；`SegmentPrep.useOfflineBridge` 走既有宿主引擎桥（`riObj.c(rp, bridge)`）+ 缓存/韵律/停顿/诊断；其余引擎路径不变。
- `OfflineBridgeRoutingTest.java`：4 例路由归属测试。全量 336 tests 全绿。

## 24. fix106（性能 + 角色匹配）
- `DirectTtsPipeline.java`：新增宿主桥反射缓存 `HostBridgeRefs`；`HOST_JS_MAX_THREADS` 4→6。
- `DialogueContextTracker.java`：新增 `splitQuotedNarration` / `splitQuotedSpeechSegments`，旁白内引号台词拆段参与角色匹配。
- 测试：`QuotedDialogueSplitTest` 8 例；全量 344 tests 全绿。


## 25. fix107（角色归属修复 + 小米起播平滑 + 入口合并）
- `DialogueContextTracker.java`：`findKnownRoleBeforeSpeechVerb`、`looksLikeElderToDaughter`、`resolveElderRoleFromContext`、`speakerCueConflict`；引号台词兜底保持对话；`recordActiveSpeakerStrong` 重建残留配对；测试辅助入口。
- `DirectTtsPipeline.java`：`isXiaomiVoiceSpeaker`、`OfflinePcmOnsetSmoother` 接入离线直通 PCM 消费（10ms 零静音 + 24ms 淡入，写入缓存）；`resolveGenericDialoguePoolIndex` 固定通用对话兜底音。
- `OfflinePcmOnsetSmoother.java`：新增小米离线起播防咔哒平滑器。
- `VoiceMetaStore.java`：删除 YAML 词典弹窗重复一键入池项；`submitOneClickPoolAdd` 合并唯一入口与防连点；工具条前置「一键归入声音池 / 角色与配音 / 听串纠错」。
- `TtsDiagnostics.java` / `CloudDrawerHelper.java`：新增 `showCorrectionDialog` 直入口；侧边栏更名「角色与配音分配」置顶并新增「听串了？角色纠错」。
- 测试：`RoleAttributionFix107Test` 6 例、`OfflinePcmOnsetSmootherTest` 3 例；全量 354 tests 全绿。


## 26. fix108（角色与配音中心 + 整窗锚点 AI 归属）

**新增类**

- `cloud/AnchorCastEngine.java`：引号台词锚点与规则前置归属、分窗、提示词、响应校验、别名归并。
- `cloud/AnchorCastStore.java`：任务与书级别名持久化（prefs `anchor_cast_jobs_v1` / `anchor_cast_memory_v1`），任务原文存 `files/anchor_cast/source_<hex(hashCode)>_<len>.txt`。
- `cloud/AnchorCastRunner.java`：单例后台运行、进度/停止/最近错误、`applyJobToBook`。
- `cloud/RoleCastingStore.java`：角色卡片数据、选音色列表、绑定/清除、自动补全。
- `cloud/VoicePreviewPlayer.java`：试听采样播放与首尾淡入淡出。
- `cloud/ui/RoleStudioActivity.java`：角色与配音中心（`TAB_ROLE=0/TAB_FIX=1/TAB_AI=2/TAB_POOL=3`，`EXTRA_TAB="tab"`）。

**修改类与接口变化**

- `BookHealthChecker.setBookVoice` 改为 `public`（供 `AnchorCastRunner` 复用绑定写入）。
- `DialogueContextTracker`：新增 `getAliasesForRole(Context, book, mainRole)`。
- `TtsDiagnostics`：新增 `buildRoleHitSummary()` / `topRoleHitSources(int)` / `startRoleCorrection(Activity, RecentSegment, Runnable)`；纠错保存支持 `onSaved` 回调。
- `VoiceProbeSampler`：新增 `probe(Context, voiceId, text, maxProbeMs)` 重载。
- `VoiceMetaStore`：删除单独“听串纠错”入口；新增声音池搜索框与“按分组查看”；内嵌在中心时“角色与配音”直接切页签。
- `ui/AiRoleAnalyzerActivity`：标题改「AI 角色识别与配音」；新增 `cbAnchorMode` 默认勾选、「停止」；`runAnchorAnalysis` / `applyAnchorJob` 接入整窗锚点任务。
- `ui/CloudDrawerHelper`：只保留单个「角色与配音」入口，且清理旧 ID `ID_ROLE_FIX`。
- `AppUpdateChecker.bindSettingPreferences`：人物分析设置改为打开 `RoleStudioActivity`。
- `app/src/main/AndroidManifest.xml` 与 `patches/smali_patches/AndroidManifest.xml`：注册 `RoleStudioActivity`。

**测试**

- `AnchorCastFix108Test` 13 例、`VoicePreviewFix108Test` 2 例；全量 369 tests 全绿。


## 27. fix109（离线音色试听兜底）

- 新增 `cloud/HostTtsPreview.java`：`static synchronized synthesize(Context, voiceId, text, maxProbeMs)`，通过 `android.speech.tts.TextToSpeech`（engine = `ctx.getPackageName()`）绑定本应用 `TTSService`，按 speaker id 匹配 `Voice`，`synthesizeToFile` 到 cache 临时 WAV，经 `CloudAiTtsEngine.tryParseWavToPcm16Mono`（失败再走 `decodeCompressedAudioToPcm`）转 PCM16，按试听时长截断后返回 `VoiceProbeSampler.Sample`；临时文件与 TextToSpeech 连接在 finally 释放。
- `VoicePreviewPlayer.play`：`VoiceProbeSampler.probe` 返回 `non_cloud` 或 `direct:*` 时改调 `HostTtsPreview.synthesize`，成功则走原有首尾淡入淡出播放；`friendlyError` 增加 `host:*` 文案。其余云端/直连内置/在线引擎路径不变。
- 测试：全量 369 tests 全绿；离线试听依赖真机系统绑定，无纯 JVM 用例。


## 28. fix110（审计修复：声音池/主角槽 + 监听器弱引用与状态收尾）

- `cloud/RoleCastingStore.java`
  - 新增 `pickVoiceIdFromPool(...)`：只在传入的声音池内挑音色，先排除 `used`，调用 `BackgroundRoleAnalyzer.pickBalancedVoice`；年龄无候选放宽年龄重试；池耗尽只复用池内音色；无匹配性别返回空，绝不回退全量 speakers。
  - 新增 `markLeadGenderIfProtagonist(...)`：已有有效绑定命中男性主角/女性主角分组时登记该性别主角槽已占用。
  - `autoBindMissing`：改读 `BackgroundRoleAnalyzer.loadPoolVoices`；池空直接返回；已有有效绑定计入 `used/usage` 与主角占用；缺失角色按性别/年龄/特征走 `pickVoiceIdFromPool`，同性别首个缺失角色优先主角槽。
- `cloud/AnchorCastRunner.java`
  - 新增 `activeListener`（`WeakReference<AnchorCastEngine.Listener>`）与 `public static detachListener(Listener)`。
  - `applyJobToBook`：改用声音池内分配，已有有效绑定保留并计入占用；按台词数排序首个非旁白角色为 `isTop`，缺失角色走 `pickVoiceIdFromPool`；声音池为空时逐角色记提示不分配；删除 `fallbackPick` 与全量 `RoleTemplateHelper` 选音。
  - `start`：listener 以弱引用传递，`onProgress` 投递前校验当前任务并判空；终态回调改到 `finally { worker=null; RUNNING.set(false); }` 之后在主线程执行且只对当前任务回调；`worker.start()` 失败清理并通知错误。
- `cloud/ui/RoleStudioActivity.java`
  - `onDestroy()` 增加 `AnchorCastRunner.detachListener(runnerListener)`。
- `cloud/ui/AiRoleAnalyzerActivity.java`
  - 新增 `anchorListener` 字段持有监听器；回调判 `isFinishing() || isDestroyed()`；终态清字段；`onDestroy()` 解绑；`start` 失败解绑并隐藏停止按钮。

**测试**

- 新增 `RolePoolFix110Test` 3 例；按 Gradle 同序 classpath 编译通过；全量 372 tests 全绿。


## 29. fix111（角色归属优先级 + 试听语速音量 + 音色名去引擎前缀）

- `cloud/DialogueContextTracker.java`
  - AI 滑动窗口调度移到 `splitQuotedSpeechSegments` / `splitUnquotedDialogues` 之后。
  - `ensureVoicePairCache`：activeBook 为空时同名角色跨书音色冲突弃权；宿主非正则角色规则不再覆盖已存在的 VoicePair 角色。
  - `lookupPureRoleVoiceReadOnly`：先查 `sVoicePairByPureName`，再回落 `matchHostRuleVoice`；新增 `lookupVoicePairVoiceOnly`。
  - 显式宿主音色分支：本书对明确角色有绑定时覆盖宿主全局音色；`keepHostVoice` 仅在无本书绑定时保留宿主音色。
  - `recordRoleAliases`：拒绝代词与抽象称谓作为别名。
- `cloud/DirectTtsPipeline.java`
  - 新增 `probeProsodyFor(ctx, engine, speaker)`：按 0~100 口径以 50 为基准，叠音色 speed/pitch/volume 与引擎增益；`probePcmBlocking` 改用该参数（修掉误传 1.0f 导致的讯飞/火山/Edge/BDo 试听音速音量异常）。
- `cloud/RoleCastingStore.java`
  - 新增 `cleanVoiceDisplayName` / `engineLabelFor`；`RoleRow`、`VoiceOption` 增加 `engineLabel`；列表/选音色展示统一去 `引擎•` 前缀并把引擎放到元信息行。
- `cloud/ui/RoleStudioActivity.java`
  - 角色卡片副标题按 `引擎 · 分组 · 性别/年龄` 展示，搜索覆盖 `engineLabel`。

**测试**

- 新增 `RolePreviewAndDisplayFix111Test` 2 例；Gradle 同序 classpath 编译通过；全量 374 tests 全绿。

## 30. fix112（内置抽象模板清掉宽泛正则 + 上下文纠正宿主误匹配）

- `cloud/RoleTemplateHelper.java`
  - 新增 `findBuiltinTemplate` / `isBuiltinTemplateName` / `isBuiltinTemplateBroadRegex`。
  - `syncMissingRolesToHost`：内置抽象模板写宿主时 regex 置空，宿主自编译为字面角色名，不再写宽泛句正则。
  - `completeRolesYaml`：内置模板写 `regex: ""`；`completeTemplates` 开头触发 `HostRoleDoctor.ensureHealthy`。
- `cloud/HostRoleDoctor.java`
  - `repairLiveRules`：识别旧版内置模板宽正则，清空后调用 `O6.d.c` 重编译并 `O6.d.d()` / `O6.d.k()`。
  - `repairPersistedRolesYaml`：同步将内置模板的旧宽正则改为 `regex: ""`，不修内置模板的合法空值。
- `cloud/DialogueContextTracker.java`
  - 显式宿主角色分支：上下文明确指向另一个已绑定/临时角色时，优先按上下文纠正，防止宿主正则把旁白提及误判为说话人。
- 测试：新增 `org.nobody.multitts.cloud.RoleTemplateRegexFix112Test` 2 例；全量 376 tests 全绿。

## 31. fix113（角色试听照抄宿主顶栏协议 + 直连采样率/兜底收口）

- `cloud/HostTtsPreview.java`
  - 新增 `PreviewParams`、`buildPreviewParams(hostVoiceName, locale, stamp)`、`matchesVoiceId(hostName, requested)`。
  - `synthesize` 按宿主 `B0.Z.b` 协议写 Bundle：`forceUse=true`、`voiceName`/`voice`、`rate=300`、`pitch=100`、`volume=50.0f`、`language/country` ISO3、`utteranceId=sample#..`；仍保留 `setVoice` 兼容。
  - `matchesVoiceId` 仅容忍单层 `_数字` 池子序号，不误剥音色码末尾数字；支持 `:`/`/` 前缀。
- `cloud/DirectTtsPipeline.java`
  - `probePcmBlocking` 的 `DirectSink.getTargetSampleRate` 固定返回 24000，并记录 `onStart` 实际采样率到 `lastProbeSampleRate`。
- `cloud/VoiceProbeSampler.java`
  - 直连分支截取 PCM 改用 `DirectTtsPipeline.lastProbeSampleRate`（默认 24000）。
  - `findSpeaker` 复用 `HostTtsPreview.matchesVoiceId` 做 speaker id 匹配，杜绝 `_112` 被误剥。
- `cloud/VoicePreviewPlayer.java`
  - 新增 `shouldFallbackToHost`：`non_cloud`、`speaker_null`、`direct:`、`direct_short:` 都回落宿主 TTS 试听。
- 测试：新增 `org.nobody.multitts.cloud.PreviewProtocolFix113Test` 4 例；全量 380 tests 全绿。

## 32. fix114（音色元数据标引擎/试听/删除 + 粘贴人物介绍自动提取）

- `cloud/VoiceMetaStore.java`
  - 新增 `engineLabelOf(voiceId, displayName)`，音色元数据卡片/搜索/旧弹窗显示引擎名。
  - 音色元数据卡片新增「试听」「删除」按钮；`deleteVoiceFromPoolAndMeta` 清理 `O6.j.f/g`、SQLite `VoiceItem` 行、元数据缓存和失败缓存并刷新宿主缓存。
- `cloud/ClipboardRoleImporter.java`
  - `parse` 支持 AI 人物介绍：`- 名字：描述`、分组标题跳过、多名字行拆分、括号关系备注处理；`inferGenderFromText` / 关系人名提示推断性别、年龄、主角配角。
  - 保留原有 `名字 性别/属性`、`名字（性别）` 格式。
- `cloud/ui/AiRoleAnalyzerActivity.java`
  - 「粘贴补人名」提示文案更新为支持直接粘贴 AI 人物介绍。
- 测试：新增 `org.nobody.multitts.cloud.RolePasteFix114Test` 4 例；全量 384 tests 全绿。

## 33. fix115（魏玉串名根因 + HostTtsPreview 并发/临时文件 + 监听器强引用 + 去重）

- `cloud/DialogueContextTracker.java`
  - `roleNameForVoiceFromMap()`：命中 preferredRole 才返回；否则仅 names.size()==1 才返回唯一候选，多候选返回空，禁止共用音色瞎贴未出场角色。
- `cloud/HostTtsPreview.java`
  - `synthesize()` 改为 `ReentrantLock` + `AtomicLong REQUEST_SEQ` 可取消串行；`awaitLatch()` 分片等待检查请求序号；新请求 stop 旧 TTS；`setError()` 只允许当前请求写 `lastError`；WAV 在 `finally` 删除。
- `cloud/VoicePreviewPlayer.java`
  - 友好提示补充 `host:host_busy` / `host:superseded`。
- `cloud/AnchorCastRunner.java`
  - `activeListener` 改为强引用 `AnchorCastEngine.Listener`，终态回调/启动失败/detachListener 清空；移除 WeakReference。
- `cloud/RoleCastingStore.java`
  - 引擎标识去掉 `baidu || bdotts` 中不可达的 `bdotts` 分支。
- `cloud/VoiceMetaStore.java`
  - `engineLabelOf()` 统一委托 `RoleCastingStore.engineLabelFor()`，删除重复前缀映射。
- 测试：`VoiceRoleDedupTest` 新增共用音色未命中不猜角色的回归用例；全量 385 tests 全绿。


## 34. fix116（离线同引擎降级 + 双人自配对 + 第一人称性别线索 + 宿主可用性解耦）

- `cloud/DialogueContextTracker.java`
  - `recordActiveSpeakerInternal()` 清理历史 `A==B`，`spk==A` 时保持单 A 位不再生成自配对；`inferNextSpeaker()` 对 A==B 返回 null。
  - 新增 `inferSelfGenderCue()` / `voiceMatchesSelfGenderCue()` / `resolveRoleForSelfGenderCue()` / `suggestDialogueFallbackVoice()`；`speakerCueConflict()` 增加通用男女第一人称冲突；`enhanceSegments()` 在 AI 缓存前优先应用确定性自称性别线索。
  - `resolveMappedVoiceForRole()` 改用 `HostBridge.isVoiceAvailable()`，不再只依赖 `Q6.b`。
- `cloud/DirectTtsPipeline.java`
  - 新增 `sameEngineFamily()`；`findFallbackSpeaker` / `findFallbackCandidates` / `findOfflineSpeakerFromDb` 跳过主引擎同 family 的降级候选。
  - 通用对话兜底先调用 `DialogueContextTracker.suggestDialogueFallbackVoice()`，有本书候选时不再落入宿主全局对话池。
- `cloud/HostBridge.java`
  - 新增 `isVoiceAvailable(Context, String)`：`Q6.b.b` 查不到时回退 `O6.j.f/g` 内存声音池。
- 文档：新增 `宿主解耦分析.md`、更新 `本轮改动说明.md`。
- 测试：新增 `org.nobody.multitts.cloud.Fix116DialogueOfflineTest` 5 例；全量 390 tests 全绿。

## fix121
- `c7/a`：编辑弹窗 onShow 调用 `BookAssignUiHelper.applyEditGroupText`，按书分组条目回填声线角色标签，避免抽象角色空框。
- `g7/e`：确认保存调用 `BookAssignUiHelper.resolveEditGroupOnSave`，按书分组条目保留 `《书名》` 前缀，避免掉出原书。

## fix122
- `c7/a`：`applyEditGroupText` 调用描述符修正为 `Landroid/widget/TextView;`，修复真机角色编辑点开即崩。

## UI 声音池：引擎副行 + 顶部搜索 + 角色/引擎筛选（cloud/ui/VoicePoolUiHelper）
- `cloud/ui/VoicePoolUiHelper.java`（新增）：
  - `bindVoiceRow`：读取 `VoiceItem.value`（以及已带「平台 · 音色名」前缀的旧 name），在条目副行 `voice_item_engine` 显示具体引擎名（bdetts/bdotts/小米语音/讯飞配音/Google Gemini 等）；标题自动剥离重复平台前缀，底层 YAML 字段不改。
  - `filterVoiceItems`：替换宿主声音池搜索过滤，搜索覆盖音色名、声音池、引擎中文标签与平台键（NFKC + 去空白），并叠加角色/引擎 chips 筛选。
  - `attachFragmentView`：在 `g7/l` 的 `fragment_recycler` RecyclerView 上方插入搜索框与两排横滑筛选 chips（角色、引擎），带空态与一键清空；`g7/l` 其余 tab 不受影响。
- `g7/l`：`w(...)` 设置 RecyclerView 后调用 `VoicePoolUiHelper.attachFragmentView(root, this)`（第二参数传 Fragment 用于从字段 `Y` 取合并适配器）。
- `b7/h`：`n(...)` 声音池条目绑定后调用 `VoicePoolUiHelper.bindVoiceRow(holder, voiceItem)`；`g(...)` 声音池分支的宿主过滤调用替换为 `VoicePoolUiHelper.filterVoiceItems(query, source, out)`。
- `res_patches/layout/item_vocie_pool.xml`、`res_patches/layout-v22/item_vocie_pool.xml`：卡片高度 62→70dp，音色名下方新增 `voice_item_engine` 11sp 副行（maxLines=1，省略号）。
- 约束：不改 voice_pool.yaml 字段与已有同步/备份格式；引擎名仅展示层推导，未知引擎隐藏副行不猜测。
