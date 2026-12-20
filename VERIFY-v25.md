# v25 验证记录

环境：Linux / JDK 17.0.21.1 / D8 8.7.18 / 底包 `orig.apk`（MultiTTS 1.8.3，versionCode 84，
SHA256 `d3f7736b1bf162829677c0772a344696f8f5940e99f45879aa5e26070d0416af`）。
本环境**无 Android 运行时**，全部结论来自编译、纯 JVM 单测、D8 与整包逐类语义比对。

## 1. 编译

```
javac -nowarn -d /tmp/c25 -cp "<android.jar>:<appcompat/core/activity/collection/annotation>" @srcs
→ 52 个源文件，165 个 class，0 error 0 warning
```
（`R6.*`、`p020c2.*`、`org.nobody.multitts.tts.*` 是编译期 shim，不进 dex。）

## 2. 单测

| 用例 | 结果 | 说明 |
|---|---|---|
| `VoiceQualityFixTest` | **7 / 7 通过** | v23-fix1 为 6/7（纯音 200Hz 被判“活泼”），本版修复 |
| `CustomDictTest`（新增） | **6 / 6 通过** | 块式/行内 tags、`voices:` 嵌套、序列化往返、词典驱动性别年龄、标签切分 |
| `CloudTtsCoreTest` | 145 跑 5 败 | 与 v20 原包同一批失败：依赖 `android.util.Base64`/`Log` 等真实桩，非本补丁引入 |
| `RoleEvaluationGoldTest` | 2 跑 1 败 | 同上，纯 JVM 环境缺 `TextUtils` 真实实现 |

失败项与 v20 基线逐条同名，未新增失败。

## 3. dex

```
D8 --release --min-api 21
classes.dex = 1,092,312 B
```
（v24.1 为 1,070,104 B，增量来自词典序列化、校对页词典行、失败缓存判定、单测可测性改造。）
唯一 warning：`Type R6.h was not found ... desugaring of CloudAiTtsEngine` —— 编译期 shim，预期内。

## 4. 整包重建与逐类比对

```
python3 build.py --base orig.apk --cloud classes.dex \
  --patches patchset25 --res res_patches --sha256 d3f7736b… --out out_v25.apk --no-sign
```

- 期望类 11768 / 实际类 11768（v24.1 为 11753）
- **语义级差异 0**，文本级差异 45（即补丁本身）
- 无签名包 145.5 MB，SHA256 `95061a03b803daacad0c6c432942abcccddc53c06cfcb46aa9e77767b7782d1b`
- 打补丁 25 个（其中新增 3 个），资源覆盖 42 个文件

## 5. 补丁集核对

- 32 → 25：删除 8 个与底包逐字节相同的空补丁（`O6/a`~`O6/g`、`QuickHttpTileService`）。
- `O6/f.smali` 现与底包差异 11 行（4624 → 4635）：`start` 负值钳 0 + `end<start` 跳过。
- 22 个修改类逐个 `diff` 非空；3 个新增类为 `O6/CloudReloadHelper`、`O6/CloudReloadHelper$1`、
  `ui/voicepool/VoiceMetaTabFragment`。

## 6. 未验证项（明确列出）

1. **设备端行为**：装包、点「自动打标」、导入词典、校对页显示、顶栏引擎同步、`O6/f` 崩溃复现路径 —— 均未在真机跑过。
2. **签名**：本环境无 `apksigner`，产物为未签名包；`jarsigner` 只能出 v1 签名，targetSdk 35 在 Android 11+ 会被拒装。
3. **云端计费**：`CloudTtsCoreTest` 里的网络用例走桩，未真实调用各家 API。
