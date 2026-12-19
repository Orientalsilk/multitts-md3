# MultiTTS MD3 Cloud ux-v24.1：修掉的上游缺陷 + 字典 v7 合入

基线：`multitts-md3-release-ux-v20.zip`（工程结构、Gradle 配置、资源原样）。本包修的是 **v20 里本来就有的 bug**，不是新功能带来的。

每条都给「现象 / 根因（文件:位置）/ 改法 / 怎么证明」。

---

## 1. 微软 / Edge 音色几乎全部查不到字典

**现象**：`microsoft_zh-CN-YunzheNeural`、`zh-CN-XiaotongNeural` 这类代号，在音色校对页永远显示「性别未知 · 年龄未知」，落进「通用」桶，角色分配时被排除。等于 Edge 那几十个音色全部降级。

**根因**：`VoiceNameDict.lookup()` 的候选归一化只做了「去前缀 / 去序号 / 下划线↔横线」，而字典键是短代号（`yunzhe`、`xiaotong`）。长代号 `zh-cn-yunzheneneural` 一个都命中不了 —— 只有少数恰好存了全称的条目能中，所以以前看起来「偶尔能认出来」。

**改法**（`tools/gen_voice_dict.py` 里的 `candidates()` 模板，重生成即生效）：候选里再加两级 —— 去 `Neural` 后缀、再去 BCP-47 语言/地区前缀。`zh-CN-YunzheNeural → zh-cn-yunzhe → yunzhe` 命中。地名版 `zh-CN-Liaoning-YunbiaoNeural` 因为原键存在，仍走全称精确命中，不受影响。

**证明**：`VoiceQualityFixTest.dictionaryGenderBackfilledConservatively` 断言 `zh-CN-YunzheNeural → 云哲 / male`、`zh-CN-XiaotongNeural → female`。

---

## 2. 字典三成条目没有性别和年龄

**现象**：474 个平台代号里 **154 个（32%）** 性别、年龄都是空。补全模板时这些音色只能进「通用」，角色分配永远轮不到它们 —— 用户看到的就是「待确认 87 条」。

**根因**：生成脚本只认 `音色` 列（`成年女声 / 青年男声 …` 这 11 个枚举），txt 里该列为空的行就直接输出空值，没有任何兜底。

**改法**：`enrich()` 按「代号 → 名称 → 末字」三级保守推断：
1. 代号里的 `female/woman/girl`、`male/man/boy/guy`（`zh_male_ruyaqingnian` 这种一眼可判）；
2. 名称里的强词（女/男/姐/哥/姨/叔/少爷/先生/女神/男神/学妹/男友…）；
3. 微软 `晓*`→女、`云*`→男；中文名**只看末字**（末字性别指向最稳）；
4. 少量公知音色手工钉死（小颜=女、小北=男…）。

认不出就继续留空 —— 宁可「未知」，也不把女声标成男声。年龄按童/少年/青年/中年/老年词表推断，判出性别但没年龄词的默认青年。

**结果**：无性别条目 **154 → 43（32% → 9%）**，无年龄 **154 → 41**；新增值全部经过抽样回看（`亮嗓萌仔` 按代号判男而不是被「萌」字带成女、`儒雅青年` 判男、`甜茶/ryan` 保持未知）。

**证明**：`dictionaryGenderBackfilledConservatively` + 上表抽样。

---

## 3. 「少年」被当成男性

**现象**：`少年音`、`少年感` 这类女声很常见（女声少年音是网文朗读的主力），被标成 `male` 后，所有女性角色在硬约束里把它排掉，男角色反而可能分到它。

**根因**：`VoiceAgeGender.MALE_WORDS` 里直接放了 `"少年"`。`少年` 在中文里是**年龄段**，不是性别。

**改法**：`少年` 从性别词表移除（保留 `少男`），只留在 `ageFromText` 的 `AGE_TEEN`。

**证明**：`teenIsNotMale` 断言 `少年音 → age=teen, gender=""`，`少男音 → male`。

---

## 4. 年龄词表缺口：成年、阿姨、叔叔、小姐姐、姥爷…

**现象**：`成年男声`、`隔壁叔叔`、`小姐姐`、`姥爷` 全部 `age=未知`，归组只能靠 DB 里手填的值，没填就进「通用」。

**根因**：`ageFromText` 只覆盖 儿童/老年/中年/少年/青年 五组最基础词，`ageFromLabel` 里有的 `成年/adult` 反而没同步过来，两套判定不一致。

**改法**：补齐 `成年/成人/adult`→青年、`阿姨/叔叔/大伯/大婶/婶/姨/舅舅`→中年、`姥姥/姥爷/阿婆/老爷子/老夫人`→老年、`孩童/儿童音`→儿童、`姑娘/小姐姐/小哥哥`→青年；`ageFromText` 与 `ageFromLabel` 取词对齐。

**证明**：`ageWordsCovered` 五条断言。

---

## 5. 纯音 / 单音被标成「活泼」

**现象**：试听一段平稳的长音（或音色本身是单音哼鸣），标签出来是「活泼」，进而被写进别名「XX · 活泼」。

**根因**：`VoiceTimbreAnalyzer.analyzePcmTags` 用自相关取 F0，但自相关在周期的**整数倍**上都会接近满分。帧与帧之间在 1×/2×/0.5× 之间跳，`stdF` 被撑到 48 以上，正好越过「活泼」阈值。上一版只修了「温柔」误判，这一族没修干净。

**改法**：先取 F0 中位数，剔除偏离中位数 ±35% 的帧（八度跳变），再用剩下的帧算均值/标准差；一帧都不剩时退回中位数。阈值不动。

**证明**：`pureToneIsNotTaggedLively`（200Hz）、`pureToneHighPitchStaysStable`（320Hz）断言不含「活泼/轻快」；白噪声仍判「沙哑」，静音仍返回空。

---

## 6. 别名把名称里已有的标签再拼一遍

**现象**：音色名已经是 `女老年-沉稳`，再点「特征命名」变成 `女老年-沉稳 · 沉稳`。

**根因**：`VoiceMetaStore.buildTaggedAlias` 只剥离旧的 ` · ` 后缀，不看名称本身已经带了哪些标签。

**改法**：拼接前把名称空格压平，标签若已被名称包含就跳过；两个标签全被包含时别名就等于原名，不再产生 ` · `。

**证明**：`aliasDoesNotRepeatExistingTag` 四条断言（含幂等：对已带后缀的名字再算一次，结果不变）。

---

## 与 v20 / v23 的差异

- 新增 3 个类：`VoiceAgeGender`、`VoiceNameDict`（重新生成）、`VoiceProbeSampler`
- 改动 5 个类：`VoiceTimbreAnalyzer`、`CloudAiTtsEngine`、`VoiceMetaStore`、`RoleTemplateHelper`、`BackgroundRoleAnalyzer`（v23 的功能 + 本次 6 个修复）
- 新增测试：`VoiceQualityFixTest`（6 例，纯 JVM，可离线跑）
- `docs/中文TTS发音人名称库.txt`：并入微软 zh-TW / zh-HK 六条
- `tools/gen_voice_dict.py`：新增推断与长代号归一化（**改字典只改 txt，然后重跑它**）

## 构建

```
./gradlew :app:assembleRelease
```

无新增依赖、无资源改动、无 manifest 改动。

## 测试

`javac` 全量 0 error。`VoiceQualityFixTest` 6/6 通过。

`CloudTtsCoreTest` 145 跑 5 失败、`RoleEvaluationGoldTest` 2 跑 1 失败 —— 这 6 例依赖 `org.json` / `SharedPreferences` / `TextUtils` 的真实实现，纯 JVM 桩环境里必然失败（v20 原包同样失败，与本次改动无关）。要它们真正跑起来，Gradle 侧需要 `testOptions.unitTests.returnDefaultValues = true` 且把 `org.json:json` 放进 `testImplementation`，或直接上 Robolectric；这是测试环境的事，我没有替你改 build.gradle。

---

## 7. 字典升到 v7（新增豆包 145 条 / 海豚配音 429 条）

你用新版 txt 替换后，我又在这个包上补了三处，否则新数据白给：

**7.1 海豚配音的纯数字代号被整条丢弃**
生成器原规则「纯数字代号跳过」本意是怕跨平台撞号（`2` 在阿里也叫 2），但代码把**平台索引也一起跳过了**，导致 429 条海豚配音只剩拼音可用。改成：纯数字代号仍然不进「全局唯一索引」，但正常写入「平台|代号」，配合 `haitun_` 前缀落到「海豚配音」。
结果：平台代号 581 → **1037**，`haitun_2 → 宇祥-多情感 / male / middle`。

**7.2 「去序号」把数字代号吃掉了**
`candidates()` 里 `_\d+$` 是为了把 `voice_1` 归一成 `voice`，但 `haitun_2` 会被削成 `haitun`，永远查不到。改成**先剥平台前缀、再剥序号**，并保留原串候选。
结果：`haitun_2 / haitun_5` 都能命中；`xf_xiaoyan`、`aliyun_xiaoyan`、裸 `xiaoyan`→MISS 的既有语义不变。

**7.3 豆包离线音色接上前缀**
`bdetts_` / `bdotts_` 加入平台前缀映射 → `豆包`；`bdetts_multi_female_tuanzi_v3_uranus_bigtts → 团子 / female`，`doubao_multi_female_zhixingnv_v3_uranus_bigtts → 知性女声 / female / 温柔`。

**7.4 v7 里丢了 6 条微软繁中**
`zh-TW/zh-HK` 那 6 条（曉臻/曉雨/曉佳/曉曼/雲龍/雲哲）在 v7 中消失，已按 Azure 官方音色回填到 `docs/中文TTS发音人名称库.txt` 末尾（带 `# === ux 补充` 注释，方便你下次合并）。

**现状**：1037 平台代号 / 1164 拼音，仅 55 条（5%）仍无性别 —— 全部是「可爱笑笑、潇湘侠客、贝壳、小溪」这类真中性名，按「宁缺毋滥」保持未知。

---

## 补充修复（字典校对与自动打标游标闭环）

- **字典生成器（`tools/gen_voice_dict.py`）**：
  - 代号性别匹配改为词边界正则 `(?:^|[_-])(female|woman|girl|lady)(?:[_-]|$)` / `(?:^|[_-])(male|man|boy|guy)(?:[_-]|$)`，避免 `shiexiaoman` 误命中 `man`。
  - 推断优先级保持 **代号(词边界) → 名称明确性别词 → 名称末字**，防止营销名推翻 `zh_female_*` 等硬信号。
  - 修正微软 `小北`（`zh-CN-liaoning-XiaobeiNeural`）硬编码性别为 `female`。
  - `温柔` 标签词表补充 `轻柔`、`柔`（海豚配音 `10` 宇希-多情感补出 `温柔,沉稳`）。
- **发音人名称库（`docs/中文TTS发音人名称库.txt`）**：
  - 讯飞 `vixx`（小新）补标 `童年男声`，重新生成 `VoiceNameDict.java`（1037 平台代号 / 1164 拼音）。
- **自动打标（`VoiceMetaStore.java`、`VoiceTimbreAnalyzer.java`）**：
  - 筛选跳过 `SRC_MANUAL`、`SRC_GEMINI`、`SRC_ACOUSTIC` 及已探测无结果缓存（`probedEmpty`）。
  - `lastProbeCursor` 改为在 `probe()` 完成后写入，避免途中被杀导致跳过该音色；一轮全部探完后自动清空失败缓存并提示重试。
  - 新增 `VoiceMetaStore.setAutoTagsIfChanged()`，仅在标签或来源实际变化时计入 `updated` / 命中统计，消除关键词条目重复虚高。
