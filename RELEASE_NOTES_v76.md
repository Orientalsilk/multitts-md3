V75-V76

本次更新与修复内容

• **自定义音色词典支持文件导入与分组（`CustomVoiceDictStore` / `VoiceMetaStore` / `CloudEngineActivity`）**：
  在「声音池 → 音色元数据校对 → YAML词典」新增「从文件导入 (.yaml / .zip)」，零宿主改动复用系统文件选择器；新增可选 `groups` 字段（兼容 `group` / `role_group` / `role` / `bucket`），支持 `男主`、`女主`、`女性青年/中年/老年`、`男性青年/中年/老年`、`儿童`、`旁白` 等简称自动归一化及单音色多分组展示。
• **全本图书人物本地预扫与外部人物表互通（`BookRoleScanner`）**：
  新增「导入图书分析人物 (.txt / .epub)」流式全本扫描（自动识别 UTF-8 BOM / UTF-8 / GB18030 与 EPUB 章节），提取主要人物并一键写入宿主 `O6.d.k` 与 `roles.yaml`；新增「导入书本人物表 (.yaml / .json / .zip)」，支持与外部工具（如 `qubxdeal`）共用 `book_roles` 协议，自动将 `aliases` 拼入匹配正则，并修复此前 `loadSpeakersForMatch` 反射错误字段导致误报「未检测到本地可用音色」的问题。
• **对白归属器升级与真书假人名过滤（`DialogueAttributor`）**：
  新增两遍式 `DialogueAttributor`（支持引号式、行首冒号无引号式、裸 cue 式对白）；修复第一人称配角台词与第三人称自我介绍劫持 `povName` 的问题（`firstPerson` 严格守卫 + 显式 cue 优先于引号内「我」）；补充真书常见副词/连词/数量词/动作叠词过滤（如 `聪明`、`居然`、`只有`、`点点头`、`一口气`、`三个`、`群臣` 等）。
• **自动打标非云端音色预筛（`VoiceProbeSampler` / `VoiceTimbreAnalyzer`）**：
  接入 `isProbeableCloudVoice()` 在探针前跳过 `microsoft_*` / `edgetts_*` / `huoshan_*` / `bdetts_*` / `bytedance_*` 等非云端音色，不再消耗 `maxProbe = 12` 配额或误报 `采样失败 12`。
• **构建与稳定性修复**：
  修复 `CustomVoiceDictStore` 缺失 `LinkedHashSet` 导入、`\s` 正则转义、`normalizeAge` 误判（`成年→young`、`老铁/老师` 不再判老年）；修复 `BookRoleScanner.applyRolesToHost` 内存库与 `roles.yaml` 绑定不同音色的问题及异常吞没；附带无 BOM 的 `TextUtils.java` 单测桩；同步升级 `AppUpdateChecker` (`v76`)、`CloudPcmCache` 缓存键 (`v76|`) 与软件内使用帮助说明。
