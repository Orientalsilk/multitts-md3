# ux-v23/v24 注入验证报告

底包：`multitts_orig.apk`（151,736,991 B）
SHA256：`d3f7736b1bf162829677c0772a344696f8f5940e99f45879aa5e26070d0416af`
cloud 源码：`multitts-md3-release-ux-v24.zip`（51 个 java，`org/nobody/multitts/cloud/**`）
构建脚本：`build.py`（本次新增 `.dex` / `.jar` 直读，见 §5）

## 1. 结论

| 检查项 | 结果 |
| --- | --- |
| javac 编译（android.jar p35 + appcompat 1.7.0 + core 1.13.1） | 0 error，141 个顶层 class |
| D8 出 dex（min-api 21，release） | 成功，1 个 classes.dex / 1,023,808 B |
| cloud 类数 | 157 顶层 + 431 内部类 = 588 |
| 与底包重复类 | **0** |
| cloud → 宿主 符号（字段/方法签名） | 字段 0 处不匹配，方法 0 处不匹配 |
| 反射目标（`Class.forName`） | 26 个，24 个在 APK/框架内；2 个见 §4，均有降级 |
| 完整重建（底包 + 32 补丁 + 42 资源 + v23 cloud） | 成功，类数 11753 / 11753 |
| 重建后逐类语义比对 | **0 差异** |
| classes3.dex 方法数 | 45,583 / 65,536（余量 19,952，未触 64K） |
| 跨 dex 重复类 | 0 |
| 产物未解析符号 vs 底包 | 35 / 35，**新增 0** |
| 宿主补丁 → cloud 的 24 处调用 | 24 / 24 解析得到 |

产物（未签名）：`out_v23_dex.apk` 145.5 MB，sha256 `495e71d40ba9f5fd764721eb986f08e96f3340202b1cd66bfa815c8833532b62`
同一套输入走「dex→apktool 壳反编译→smali」和「直接 apktool 反编译 APK」两条路，类数与差异统计完全一致（包 sha 因 apktool 时间戳不同而不同，属正常）。

## 2. cloud 到底动了宿主什么

cloud 代码直连宿主只有 4 个类（其余全走反射，正因为宿主是混淆名）：

```
Lorg/nobody/multitts/tts/engine/Engine;     字段 8 个、方法 2 个，逐个对得上
Lorg/nobody/multitts/tts/speaker/Speaker;   字段 16 个、方法 6 个，逐个对得上
Landroidx/appcompat/widget/Toolbar;         随包存在
Ljava/util/function/Consumer;                框架类（API 24+，minSdk 21 下 D8 已 desugar）
```

关键点：`Engine` 在底包里比编译期 shim 多一个 `count:I`，`Speaker` 字段顺序与 shim 不同 —— 都不影响，因为 dex 的字段/方法引用是「类名 + 名字 + 签名」符号解析，不是偏移量；实测 0 处签名不匹配。

## 3. 新增三类是否真的进包

重建后 `classes3.dex` 内确认存在：

- `Lorg/nobody/multitts/cloud/VoiceAgeGender;`
- `Lorg/nobody/multitts/cloud/VoiceNameDict;`（1747 行字典，随包编译，无外部文件依赖）
- `Lorg/nobody/multitts/cloud/VoiceProbeSampler;`
- `Lorg/nobody/multitts/cloud/VoiceTimbreAnalyzer;`
- `Lorg/nobody/multitts/cloud/VoiceMetaStore;` 等原有 cloud 类
- 宿主侧补丁类 `Lorg/nobody/multitts/ui/voicepool/VoiceMetaTabFragment;`、`LO6/CloudReloadHelper;` 亦在（来自 smali_patches，不是 cloud）

## 4. 两个「缺类」不是问题

- `android.app.ActivityThread`：Android 隐藏 API，android.jar 里没有但真机必有，调用点用 `Class.forName` 取 `currentActivityThread`/`currentApplication`，包在 try/catch 内。
- `androidx.appcompat.app.AppCompatDelegate`：底包 R8 把它裁掉了（`androidx/appcompat/` 只剩 30 个类，无 `app` 子包）。`CloudThemeHelper` 已有三级降级：先试未混淆名 → 从宿主 `AppCompatActivity` 父类里取混淆后的 delegate → 直接改 `sDefaultNightMode` 字段。属既有设计，不是本次引入。

## 5. build.py 新增：直接吃 dex

之前只接受 `.apk` 或 smali 目录，也就是每次得先手工把 `classes.dex` 套个壳反编译。现在：

```powershell
# Windows / Linux / macOS 同一条命令
python build.py --base orig.apk --cloud app\build\intermediates\javac\release\classes `
                --patches smali_patches --res res_patches `
                --version-code 85 --version-name 1.8.4-md3 -o out.apk
```

`--cloud` 现在接受：

| 输入 | 处理 |
| --- | --- |
| `.dex` | 用底包的 `AndroidManifest.xml` + `resources.arsc` 套壳，apktool 反编译成 smali |
| `.jar` | 先 D8（`D8_JAR` 指向 r8.jar）转 dex，再同上 |
| `.apk` | 直接 apktool 反编译 |
| smali 目录 | 直接读 |

本次验证用的正是 `.dex` 直读路径，产物与 apk 路径逐类一致。

## 6. 没验到的部分（别当已验）

1. **没上真机**：环境里没有设备/模拟器，所以「装进去能不能启动、TTS 能不能出声、顶栏是否刷新」只是静态闭合，不是运行验证。
2. **没签名**：产物是 unsigned，V1/V2 签名与 zipalign 在你本地做；我没法替代 apksigner。
3. **网络路径没跑**：Gemini 试听、火山/讯飞/Edge 直连都依赖 Key 与外网，静态检查只覆盖符号和字节码。
4. **43 处文本级差异**：build.py 的逐类比对里属于 smali 文本重排/静态值写法差异，语义比对为 0；历史上同样存在，不是 v23 引入。
