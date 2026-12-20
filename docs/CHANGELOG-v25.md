# v25 变更说明（基于 ux-v23-fix1 + O6/f 崩溃补丁）

本版目标只有两件事：**把“只写了字段没接线”的功能真正跑起来**，**把宿主崩溃与空补丁修对**。
所有改动都可编译、可单测、可重建，编号与 `VERIFY-v25.md` 对应。

---

## 一、自定义词典真正参与运行（此前是死字段）

v23-fix1 的 `CustomVoiceDictStore` 只做了解析和界面展示，`gender/age/name` 三个字段在运行期没有任何消费方；
词典里的 `tags` 也进不了 `VoiceMetaStore`，导致“校对页看不到、改名不生效、顶栏不同步”。

v25 接线：

| 位置 | 改动 | 效果 |
|---|---|---|
| `VoiceAgeGender.resolve` | 在内置 `VoiceNameDict` 之前插入 `CustomVoiceDictStore.lookupCached` | 词典里写的性别/年龄**优先于**内置表与关键词猜测，`source="custom"` |
| 同上 | `ageGroup` 支持 `child/teen/young/middle/elder` 键，也兼容 `儿童/少年/青年/中年/老年` 标签 | 词典两种写法都能命中 |
| `RoleTemplateHelper` 声音池 | 人工 override 之后追加词典覆盖（`sp.gender`、`ageGroup`，名字仅在原为空时补） | 角色分配用它 → 男角色不会再配到女声 |
| `VoiceMetaStore.getOrRecord` | 包装层合并词典标签写回 Meta，`tagSource="dict"` | 校对页、改名、顶栏同步一次性闭环 |
| `ensureLoaded` | 加载词典后批量合并到已有 Meta | 老数据也能被词典纠正，不用手工重打标 |
| `tagSourceRank` | manual 4 > **dict 3** > gemini 2 > acoustic 1 > keyword 0 | 词典结论不会被自动打标覆盖；人工仍可压过词典 |

## 二、自定义词典本身补全

- **真正支持块式列表**：`tags:\n  - 轻快`、`voices:\n  - id: xxx` 以前解析不到（只认行内 `[a, b]`），现在两种都吃。
- **导入改为合并**：以前导入是整文件覆盖；现在按 `id > engine_code > platform:code` 取键，同键新值覆盖、其余保留，并 `serialize()` 回写规范 YAML。
- **新增 `serialize/quote/keyOf/appendListValue`**：导出/回写不再丢字段、不会因 `#`、`:`、`-` 破坏 YAML。
- **导入/清空后立即生效**：导入 → `syncCustomDict` + `applyTaggedAliasesAll`；清空 → `purgeDictTags` 撤销被词典改过的标签。
- **新增单测 `CustomDictTest`（6 例）**：块式 tags、行内 tags、`voices:` 嵌套条目、序列化往返、词典驱动 `female+child` 且 `source=custom`、标签切分。

## 三、自动打标闭环修补

- **纯音误判回归修复**：`analyzePcmTags` 的 `p10/p90` 原来取未剔除八度跳变的 `clean`，200Hz 纯音会被判“活泼”；
  改为先在 `median±35%` 内取 `kept` 再取百分位，`nClean<=0` 回退 0。`VoiceQualityFixTest` 从 6/7 回到 **7/7**。
- **失败缓存清理入口可达**：以前 `targetIds` 永不为空（含 keyword 条目的音色一直在列表里），
  “本轮结束 → 清空失败缓存”分支永远进不去。现在只要“本轮跳过的都是失败缓存、且没有真正无标签的音色”就判定一轮结束。
- **长按「自动打标」**：清空失败缓存 + 清空游标，等价于“从头重试”。
- **跳过词典条目**：自动打标筛选新增跳过 `SRC_DICT`，不会把已经由词典定性过的音色再送 Gemini 计费。
- **校对页卡片**：新增一行 `词典 · 已复核/置信 x · 女 · 儿童 · hint`，避免“只有标签没有依据”。

## 四、宿主层（smali）

- **`O6/f.e()` 崩溃修复**：`start = matcher.start() - 1` 在匹配落在第 0 位时为 `-1`，
  `substring(-1, end)` 抛 `StringIndexOutOfBoundsException`。补丁把负值钳到 0，并在 `end < start` 时 `goto` 跳过本段。
  详见 `host/PATCHES.md §7`。
- **删除 8 个空补丁**：`O6/a`~`O6/g`、`service/QuickHttpTileService` 与底包**逐字节相同**，
  此前“补丁集 32 个”里有 8 个是空文件，实为 24 个（21 修改 + 3 新增）。v25 精简为 **25 个（22 修改 + 3 新增）**，
  并确认 `O6/f` 现在是真改动。
- **一键接入提示改准**：不再承诺“自动补全”，改为“点平台 → 填 Key；模型/音色可从预置下拉里选（已配置的带 ✓）”。

## 五、没有做的事（明确边界）

- 未做设备端 UI 自动化回归：本环境无 Android 运行时，行为结论来自编译 + 单测 + 整包语义比对。
- APK 未签名：本环境没有 `apksigner`，`build.py` 按 `--no-sign` 产出，签名命令见 `readme.md`。
- 预置音色库里仍有少量“标注与实际不符”的条目（例如个别平台把男声标成女声），
  这些只能靠 `词典` 人工覆盖，代码层面不做猜测。
