# v76 修订版 技术变更清单（版本号未升）

基线：`multitts-md3-release-v76.zip`（cloud 60 个 java，其中 cloud 包 44 个）。
所有改动都在 **App 侧（cloud 模块）** 与 **资源补丁**，未新增宿主 smali 钩子，可直接用 `deliver/build.py` 复现。

## 1. 新增类

| 文件 | 作用 |
|---|---|
| `cloud/RoleNameSanitizer.java` | 角色名清洗：剔除正则元字符与括号注释，`Pattern.quote` 生成安全正则，`isCompilableRegex` / `repairRegex` |
| `cloud/HostRoleDoctor.java` | 角色库体检：修复 `O6.d.k` 里的空/坏 regex，修复 `filesDir/roles.yaml`（先备份 `.bak`），10 分钟节流 |

## 2. 逐条对应（用户清单 8 条）

| # | 需求 | 实现位置 | 做法 |
|---|---|---|---|
| 1 | 角色名正则元字符清洗 | `RoleNameSanitizer` + `BookRoleScanner.normalizeName/buildRegex` + `HostRoleDoctor` | 写入前清洗；已有坏规则启动自愈；`buildRegex` 统一走 `Pattern.quote` |
| 2 | 导入默认写分配表（按书隔离） | `BookRoleScanner.applyRolesToHost(ctx, roles, bookName, alsoGlobal)` | 默认写 `VoicePair`（`《书名》+人名`）+ 角色内存缓存；先 `deleteBookVoicePairs` 清旧绑定；全局角色管理改为显式二次确认 |
| 3 | 双人交替对第二槽位为空 | `DialogueContextTracker.isSceneBreakNarration` | 原来 `>80 字旁白` 就 `resetSceneAlternation()`；改为 `>=400 字` 或 `>=80 字且出现时间跳跃词` |
| 4 | 多人旁白取靠后主语 | `resolveSingleSpeakerFromContext` | 记录每个候选到引号的距离，取最近的；距离差 ≤3 才弃权 |
| 5 | 排除"想起/提到/说起/问起 X" | `isMentionObject` + 两处 before 命中判定 | 名字前 4 字内是心理/提及动词则不作为说话人 |
| 6 | 称呼反推 + 自称例外 | `resolveAddressedRoleFromText` | 只认句首 12 字内 + 称呼后停顿标点；`名字+我/咱/俺/本` 直接判为说话人本人 |
| 7 | 统一版本号与链接 | `AppUpdateChecker.PATCH_LABEL`、`res_patches/xml/root_preferences.xml` | 设置页不再写死 `v75`；显示时去掉 `-md3` 后缀；README 与帮助页文案同步 |
| 8 | 宿主分拣（方案 A/B） | 未做 | 本轮只做 App 侧；`O6.e` 枚举与 `O6.f.a` 返回 `Pair(原文, 规则)` 已核对，留待下一轮 |

## 3. 清单外补的

| 项 | 位置 | 说明 |
|---|---|---|
| 二次读取 0 行守卫 | `scanTxt` / `scanEpub` | 第二遍读不到内容时明确报错，不再"分析完成但 0 句" |
| 同书重扫先清旧绑定 | `applyRolesToHost` | `HostBridge.deleteBookVoicePairs` |
| 死正则清理 | `BookRoleScanner` | 删掉从未被引用的 `PAT_SPEAKER_BEFORE_QUOTE/AFTER_QUOTE` |
| 规则条数提醒 | `applyRolesToHost` | 全局规则 >30 条时在结果里提示只留通用模板 |
| 归属可观测 | `DialogueContextTracker.noteDecision/getRecentDecisions` + `TtsDiagnostics.buildReport` | 诊断页输出最近 20 句"给了谁、依据什么" |
| 书名清洗 | `BookRoleScanner.cleanBookTitle` | 去掉 `（精校版）`/`【完本】`/`_作者：xxx` 等下载站后缀 |
| 导入前确认书名 | `promptImportBookRoles` + `CloudEngineActivity` | 先问"导入到哪本书"，再选"只写本书 / 本书+全局" |
| 中文文案 | 各处对话框 / Toast / 帮助页 | 统一"分配表（按书）""全局角色管理"说法，给出条数与跳过原因 |

## 4. 兼容性

- `VoicePair` 的 `person` 键格式沿用 v76 的 `《书名》+人名`，`HostBridge.resolveHostRoleVoice` 无需改动。
- 未打宿主钩子的环境：`applyRolesToHost` 仍然写 `VoicePair`，但宿主 `O6.j.h` 不认识 `《》` 前缀，会回落到原生性别/年龄选音；因此这个修订版必须搭配同版本宿主补丁（本包已含 `patchset`）。
- `hostRoleDoctor` 只在 `HostBridge.reloadHostCaches()` 里按 10 分钟节流触发，失败静默，不影响朗读。

## 5. fix24（「最近 20 句」准确性）

| 现象 | 位置 | 处理 |
|---|---|---|
| 最近 20 句停在一小时前 | `DirectTtsPipeline` 全离线分支 + `DialogueContextTracker.notePlayedSegment` | 交宿主前也记一笔，同一句 5s 去重 |
| 列表显示「《书名》+人名」 | `RecentSegment.label()` + `stripBookPrefix()` | 剥前缀 + 加 [HH:mm] 时间戳 + 未归属显式化 |
| 角色名带书名键导致匹配不上 | `BackgroundRoleAnalyzer.cleanAndNormalizeRoleName` | 清洗前先剥「《书名》+」/「xxx+」前缀 |
| 成语冒充角色名 | `TtsDiagnostics.openCorrectionFlow` | 不在角色表里的标签加「（角色表里没有这个名）」提示 |

## 6. fix25（群戏交替）

| 现象 | 位置 | 处理 |
|---|---|---|
| 群戏里对白一律落默认音色 | `DialogueContextTracker.shouldAbstainAlternation` 三参重载 | 3~5 人但 A/B 都确认时仍交替；6 人以上才弃权 |
| 不知道是没命中还是主动放弃 | 同上 + `recordRoleHitSource` | 命中/弃权分 4 类打点（弃权带原因） |

## 7. fix26（对白块级补位）

| 现象 | 位置 | 处理 |
|---|---|---|
| 没提示词的对白全部落池子轮转 | `DialogueContextTracker.fillDialogueRuns` + `planDialogueRunFill` | 块级交替补位；块内 1~2 人必补，3 人以上不碰 |
| 每句之间都夹旁白，块永远只有 1 句 | 同上 | 块定义允许跨 1 段 ≤60 字旁白 |
| 提示词在句尾时锚点方向反了 | `planDialogueRunFill(..., anchorAtTail)` | 块尾锚点从后往前补 |

## 8. fix27（评审 4 Bug + 共享音色）

| 现象 | 位置 | 处理 |
|---|---|---|
| 短旁白后那句对话被整块漏掉 | `fillDialogueRunsCore` 块收集 | 先收 `cursor+1` 再跨步；短旁白可连续跨，章名/长旁白断开 |
| 被否决的宿主说话人被当已确认 | 同上 | 读 e 前先看 `c`（ignoreExplicit） |
| 补位句纠正时没有上文 | 同上 `noteSegment` | 传块内前一段原文做 prevText |
| 块尾锚点跨块泄漏 | 同上 `tailAnchor` | 只对本批第一块生效 |
| 两人共用一个音色时交替切错人 | `voiceRoleIsUnique` | 只有唯一对应才放行，日志也不再串名 |
