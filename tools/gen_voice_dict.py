#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
「中文TTS发音人名称库.txt」→ VoiceNameDict.java（v2：按「平台 + 代号」建索引）

源格式：平台|拼音|中文名|代号|音色|描述

v2 规则：
- 主索引 = 平台 + 代号；跨平台同名代号（xiaoyan = 讯飞小燕 / 阿里小颜）不再串
- 代号只在「全局唯一」时才允许脱离平台命中；有歧义直接返回空，不猜
- 纯数字代号（海豚配音）跳过：跨平台必撞
- 生成时打印冲突清单，方便核对

用法：
  python gen_voice_dict.py 中文TTS发音人名称库.txt ../../app/src/main/java/org/nobody/multitts/cloud/VoiceNameDict.java
"""
import re
import sys

VOICE_TYPE = {
    "成年女声": ("female", "middle"),
    "成年男声": ("male", "middle"),
    "青年女声": ("female", "young"),
    "青年男声": ("male", "young"),
    "童年女声": ("female", "child"),
    "童年男声": ("male", "child"),
    "少女音": ("female", "teen"),
    "少年男声": ("male", "teen"),
    "少年女声": ("female", "teen"),
    "老年女声": ("female", "elder"),
    "老年男声": ("male", "elder"),
}

TAG_HINTS = [
    ("低沉", ["低沉", "浑厚", "深沉", "厚重", "低音", "大叔", "雄浑"]),
    ("清亮", ["清亮", "明亮", "清脆", "清澈", "通透", "清越"]),
    ("沙哑", ["沙哑", "苍老", "嘶哑", "沧桑", "烟嗓", "评书"]),
    ("磁性", ["磁性", "醇厚", "质感", "播音", "广播", "低音炮"]),
    ("温柔", ["温柔", "轻柔", "柔", "柔和", "治愈", "甜美", "软萌", "温婉", "知性", "亲切", "贴心", "暖"]),
    ("轻快", ["轻快", "明快", "爽朗", "灵动", "俏皮", "欢快"]),
    ("沉稳", ["沉稳", "稳重", "儒雅", "端庄", "大气", "叙事", "解说", "纪录", "新闻"]),
    ("威严", ["威严", "霸气", "霸道", "帝王", "庄严", "刚毅", "豪迈"]),
    ("冷冽", ["冷冽", "清冷", "高冷", "冰冷", "凌厉", "冷峻", "御姐"]),
    ("活泼", ["活泼", "元气", "开朗", "热情", "搞怪", "可爱", "萝莉", "萌", "童"]),
]


# 名称本身中性、但业界公知性别的少量音色，手工钉死，避免"猜"
NAME_GENDER_OVERRIDE = {
    "小颜": "female",   # 阿里 xiaoyan
    "小萌": "female",
    "小北": "female",   # 微软 xiaobei (zh-CN-liaoning-XiaobeiNeural)
    "小新": "male",
}

FEMALE_TOKENS = ("女神", "美女", "女生", "女声", "女主", "女", "妹", "姐", "姨", "婆", "奶", "妈", "娘",
                 "姑", "妃", "夫人", "小姐", "女士", "姑娘", "丫头", "校花", "娇娘")
MALE_TOKENS = ("少爷", "先生", "公子", "王爷", "将军", "男神", "帅哥", "男友", "大叔", "小哥", "学弟",
               "男", "哥", "叔", "爸")
FEMALE_CHARS = set("丽娜婷雅琳琪萱涵蕾薇岚柔甜萌莉倩媛蓉梅芸妮敏燕雪彤芳菲媚嫣婉静怡悦欣妍琦瑶璐婧嫒美黛玲慧秀香玉珍凤花月娥")
MALE_CHARS = set("峰松哲登彪翔坤彬强军刚伟磊鹏龙虎斌杰涛毅豪宏轩浩铭阳凯锋飞逸明亮华国建志文武山海江河勇健帅")
CHILD_WORDS = ("童", "孩", "宝宝", "萝莉", "正太", "萌娃", "幼")
TEEN_WORDS = ("少年", "少女", "学妹", "学弟", "学生")
YOUNG_WORDS = ("青年", "成年", "姑娘", "小姐姐", "小哥哥", "男友", "女友", "少爷", "校花", "大小姐")
MIDDLE_WORDS = ("阿姨", "叔叔", "大伯", "大婶", "熟男", "熟女", "中年", "叔", "姨")
ELDER_WORDS = ("老年", "老人", "老者", "大爷", "老太", "爷爷", "奶奶", "外公", "外婆", "婆婆",
               "姥姥", "姥爷", "阿婆", "老爷子", "老夫人")


def gender_from_id(code):
    """代号里的性别信号（按 _ / - 分词边界匹配，避免 xiaoman 误命中 man）。"""
    c = (code or "").lower()
    if re.search(r"(?:^|[_\-])(female|woman|girl|lady)(?:[_\-]|$)", c):
        return "female"
    if re.search(r"(?:^|[_\-])(male|man|boy|guy)(?:[_\-]|$)", c):
        return "male"
    return ""


def explicit_gender_from_name(name):
    """名称里明确包含性别词时（非末字猜测），优先级高于英文代号。"""
    n = name or ""
    if "男女" in n:
        return ""
    for w in FEMALE_TOKENS:
        if w in n:
            return "female"
    for w in MALE_TOKENS:
        if w in n:
            return "male"
    return ""


def gender_from_name(name, platform=""):
    n = name or ""
    if len(n) == 3 and n.startswith("老"):
        return "male"      # 老李 / 老孙 / 老王
    if n in NAME_GENDER_OVERRIDE:
        return NAME_GENDER_OVERRIDE[n]
    if "男女" in n:
        return ""
    for w in FEMALE_TOKENS:
        if w in n:
            return "female"
    for w in MALE_TOKENS:
        if w in n:
            return "male"
    if platform in ("微软", "Azure", "azure"):
        if n.startswith("晓"):
            return "female"
        if n.startswith("云"):
            return "male"
    # 只看末字：中文名末字性别指向最稳，认不准就留空（宁可未知，也不把女声标成男声）
    if n:
        last = n[-1]
        if last in FEMALE_CHARS and last not in MALE_CHARS:
            return "female"
        if last in MALE_CHARS and last not in FEMALE_CHARS:
            return "male"
    return ""


def infer_age(name):
    n = name or ""
    if n.startswith("老") or n.startswith("阿婆"):
        return "elder"
    if any(w in n for w in CHILD_WORDS):
        return "child"
    if any(w in n for w in ELDER_WORDS):
        return "elder"
    if any(w in n for w in MIDDLE_WORDS):
        return "middle"
    if any(w in n for w in TEEN_WORDS):
        return "teen"
    if any(w in n for w in YOUNG_WORDS):
        return "young"
    return ""


def enrich(code, name, platform, gender, age):
    """vtype 没覆盖到的条目按「代号(词边界) → 名称明确性别词 → 名称/末字」补性别；补出来的值只在原值为空时生效。"""
    if not gender:
        gender = gender_from_id(code) or explicit_gender_from_name(name) or gender_from_name(name, platform)
    if not age:
        age = infer_age(name)
        if not age and gender:
            age = "young"
    return gender, age


def tags_of(*texts):
    blob = " ".join(t for t in texts if t)
    out = []
    for tag, words in TAG_HINTS:
        if any(w in blob for w in words) and tag not in out:
            out.append(tag)
        if len(out) >= 2:
            break
    return ",".join(out)


def main():
    src, dst = sys.argv[1], sys.argv[2]
    rows_by_pc = {}       # "平台|代号" -> (name, gender, age, tags)
    pinyin_by_pc = {}
    by_code = {}          # 代号 -> set of 内容（判歧义）
    conflicts = []

    for raw in open(src, encoding="utf-8"):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        p = [x.strip() for x in line.split("|")]
        if len(p) < 3:
            continue
        platform, pinyin, cn = p[0], p[1], p[2]
        code = p[3] if len(p) > 3 else ""
        vtype = p[4] if len(p) > 4 else ""
        desc = p[5] if len(p) > 5 else ""
        gender, age = VOICE_TYPE.get(vtype, ("", ""))
        gender, age = enrich(code, cn, platform, gender, age)
        tags = tags_of(vtype, desc)
        entry = (cn, gender, age, tags)

        if code:
            key = code.lower()
            pc = platform + "|" + key
            if pc not in rows_by_pc:
                rows_by_pc[pc] = entry
                # 纯数字代号（海豚配音）只进「平台+代号」，不进全局唯一索引：跨平台必撞
                if not re.fullmatch(r"\d+", key):
                    by_code.setdefault(key, set()).add(entry[:3])
        if pinyin:
            pc = platform + "|" + pinyin.lower()
            if pc not in pinyin_by_pc:
                pinyin_by_pc[pc] = entry

    for code, variants in by_code.items():
        if len(variants) > 1:
            conflicts.append((code, variants))

    def esc(s):
        return s.replace("\\", "\\\\").replace('"', '\\"')

    def row(platform, code, e):
        return '"%s|%s|%s|%s|%s|%s"' % (esc(platform), esc(code), esc(e[0]), e[1], e[2], esc(e[3]))

    code_rows = [row(k.split("|", 1)[0], k.split("|", 1)[1], v) for k, v in sorted(rows_by_pc.items())]
    pinyin_rows = [row(k.split("|", 1)[0], k.split("|", 1)[1], v) for k, v in sorted(pinyin_by_pc.items())]

    java = '''package org.nobody.multitts.cloud;

import android.text.TextUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 中文 TTS 发音人名称库（自动生成，勿手改）。
 * 源文件：中文TTS发音人名称库.txt    生成脚本：tools/gen_voice_dict.py
 *
 * 索引是「平台 + 代号」：同一个 xiaoyan 在讯飞是「小燕」、在阿里是「小颜」，
 * 只有落到同一平台才引用。代号全局唯一时才允许脱离平台命中，有歧义一律返回空。
 * 覆盖 %d 个平台代号 + %d 个平台拼音。
 */
public final class VoiceNameDict {

    public static final class Entry {
        public final String platform;
        public final String name;
        public final String gender;   // male / female / ""
        public final String ageGroup; // child / teen / young / middle / elder / ""
        public final String tags;     // 逗号分隔的标准标签

        Entry(String platform, String name, String gender, String ageGroup, String tags) {
            this.platform = platform == null ? "" : platform;
            this.name = name == null ? "" : name;
            this.gender = gender == null ? "" : gender;
            this.ageGroup = ageGroup == null ? "" : ageGroup;
            this.tags = tags == null ? "" : tags;
        }
    }

    private static final String[] RAW = {
%s
    };

    private static final String[] RAW_PINYIN = {
%s
    };

    /** 引擎 id 前缀 -> 名称库里的平台名。 */
    private static final String[][] PREFIX_PLATFORM = {
            {"microsoft_", "微软"}, {"edgetts_", "微软"}, {"azure_", "微软"}, {"ms_", "微软"},
            {"iflytek_", "讯飞"}, {"xf_", "讯飞"},
            {"aliyun_", "阿里"}, {"dashscope_", "阿里"}, {"qwen_", "千问"},
            {"volcengine_", "火山"}, {"volc_", "火山"},
            {"huashan_tts_other:", "火山"}, {"huashan_tts_other_", "火山"}, {"huashan_", "火山"},
            {"doubao_", "豆包"}, {"bdetts_", "豆包"}, {"bdotts_", "豆包"},
            {"tencent_", "腾讯"}, {"baidu_", "百度"}, {"huawei_", "华为"},
            {"minimax_", "MiniMax"}, {"yunzhisheng_", "云知声"}, {"sogou_", "搜狗"},
            {"shengtang_", "商汤"}, {"moyin_", "魔音工坊"}, {"biaobei_", "标贝"},
            {"sibo_", "思必驰"}, {"xiaomi_", "小米"},
            {"haitun_", "海豚配音"}, {"haitun", "海豚配音"}
    };

    private static final Map<String, Entry> BY_PLATFORM_CODE = new HashMap<>();
    private static final Map<String, Entry> BY_CODE_UNIQUE = new HashMap<>();
    private static final Set<String> AMBIGUOUS_CODES = new HashSet<>();
    private static final Map<String, Entry> BY_PLATFORM_PINYIN = new HashMap<>();
    private static final Map<String, Entry> BY_PINYIN_UNIQUE = new HashMap<>();
    private static final Set<String> AMBIGUOUS_PINYIN = new HashSet<>();
    private static volatile boolean sLoaded = false;

    private VoiceNameDict() {}

    private static synchronized void ensureLoaded() {
        if (sLoaded) return;
        sLoaded = true;
        for (String row : RAW) {
            Entry e = parse(row);
            if (e == null) continue;
            String[] k = keyOf(row);
            BY_PLATFORM_CODE.put(k[0] + "|" + k[1], e);
            Entry prev = BY_CODE_UNIQUE.get(k[1]);
            if (prev == null) {
                BY_CODE_UNIQUE.put(k[1], e);
            } else {
                Entry merged = merge(prev, e);
                if (merged == null) {
                    AMBIGUOUS_CODES.add(k[1]);
                    BY_CODE_UNIQUE.remove(k[1]);
                } else {
                    BY_CODE_UNIQUE.put(k[1], merged);
                }
            }
        }
        for (String row : RAW_PINYIN) {
            Entry e = parse(row);
            if (e == null) continue;
            String[] k = keyOf(row);
            BY_PLATFORM_PINYIN.put(k[0] + "|" + k[1], e);
            Entry prev = BY_PINYIN_UNIQUE.get(k[1]);
            if (prev == null) {
                BY_PINYIN_UNIQUE.put(k[1], e);
            } else {
                Entry merged = merge(prev, e);
                if (merged == null) {
                    AMBIGUOUS_PINYIN.add(k[1]);
                    BY_PINYIN_UNIQUE.remove(k[1]);
                } else {
                    BY_PINYIN_UNIQUE.put(k[1], merged);
                }
            }
        }
    }

    /** 合并同代号的多条记录：空字段互相补齐，非空且互斥才算真歧义。 */
    private static Entry merge(Entry a, Entry b) {
        if (!a.name.equals(b.name) && !a.name.isEmpty() && !b.name.isEmpty()) return null;
        String name = a.name.isEmpty() ? b.name : a.name;
        if (!a.gender.isEmpty() && !b.gender.isEmpty() && !a.gender.equals(b.gender)) return null;
        String g = a.gender.isEmpty() ? b.gender : a.gender;
        if (!a.ageGroup.isEmpty() && !b.ageGroup.isEmpty() && !a.ageGroup.equals(b.ageGroup)) return null;
        String age = a.ageGroup.isEmpty() ? b.ageGroup : a.ageGroup;
        String tags = a.tags.isEmpty() ? b.tags : a.tags;
        return new Entry(a.platform.isEmpty() ? b.platform : a.platform, name, g, age, tags);
    }

    private static String[] keyOf(String row) {
        int p1 = row.indexOf('|');
        int p2 = row.indexOf('|', p1 + 1);
        return new String[]{row.substring(0, p1), row.substring(p1 + 1, p2)};
    }

    private static Entry parse(String row) {
        String[] p = row.split("\\\\|", -1);
        if (p.length < 3) return null;
        return new Entry(p[0], p.length > 2 ? p[2] : "", p.length > 3 ? p[3] : "",
                p.length > 4 ? p[4] : "", p.length > 5 ? p[5] : "");
    }

    /** 从引擎 id 前缀判断平台；认不出返回空。 */
    public static String platformOf(String rawId) {
        if (TextUtils.isEmpty(rawId)) return "";
        String s = rawId.toLowerCase(java.util.Locale.ROOT);
        for (String[] pp : PREFIX_PLATFORM) {
            if (s.startsWith(pp[0])) return pp[1];
        }
        return "";
    }

    /**
     * 原始 id / 音色名 -> 名称库条目；命中不了返回 null。
     * 顺序：同平台同代号 -> 全局唯一代号 -> 同平台拼音 -> 全局唯一拼音。
     */
    public static Entry lookup(String rawId) {
        if (TextUtils.isEmpty(rawId)) return null;
        ensureLoaded();
        String platform = platformOf(rawId);
        for (String cand : candidates(rawId)) {
            if (!platform.isEmpty()) {
                Entry e = BY_PLATFORM_CODE.get(platform + "|" + cand);
                if (e != null) return e;
            }
            if (!AMBIGUOUS_CODES.contains(cand)) {
                Entry e = BY_CODE_UNIQUE.get(cand);
                if (e != null) return e;
            }
        }
        for (String cand : candidates(rawId)) {
            String py = cand.replaceAll("[^a-z]", "");
            if (py.isEmpty()) continue;
            if (!platform.isEmpty()) {
                Entry e = BY_PLATFORM_PINYIN.get(platform + "|" + py);
                if (e != null) return e;
            }
            if (!AMBIGUOUS_PINYIN.contains(py)) {
                Entry e = BY_PINYIN_UNIQUE.get(py);
                if (e != null) return e;
            }
        }
        return null;
    }

    /** 生成各种归一化写法：原样、去序号、去前缀、冒号后半段、下划线转横线。 */
    private static java.util.List<String> candidates(String rawId) {
        java.util.List<String> out = new java.util.ArrayList<>(4);
        String s = rawId.trim().toLowerCase(java.util.Locale.ROOT);
        addUnique(out, s);
        int colon = s.lastIndexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        addUnique(out, s);
        String noSeq = s.replaceAll("_\\\\d+$", "");
        addUnique(out, noSeq);
        String noPrefix = noSeq;
        for (String[] pp : PREFIX_PLATFORM) {
            if (noPrefix.startsWith(pp[0])) {
                noPrefix = noPrefix.substring(pp[0].length());
                break;
            }
        }
        // 先剥平台前缀再剥序号：海豚配音的代号本身就是数字（haitun_2），
        // 若先做 _\\d+$ 会把代号吃掉
        String pre = s;
        for (String[] pp : PREFIX_PLATFORM) {
            if (pre.startsWith(pp[0])) {
                pre = pre.substring(pp[0].length());
                break;
            }
        }
        addUnique(out, pre);
        addUnique(out, pre.replace('_', '-'));
        addUnique(out, pre.replace('-', '_'));
        addUnique(out, noPrefix);
        addUnique(out, noPrefix.replace('_', '-'));
        addUnique(out, noPrefix.replace('-', '_'));
        // Edge / Azure 长代号：zh-CN-YunzheNeural -> 去 Neural -> 去 zh-CN- -> yunzhe
        String noNeural = noPrefix.replaceAll("-?neural$", "");
        addUnique(out, noNeural);
        addUnique(out, noNeural.replace('_', '-'));
        String noLocale = noNeural.replaceAll("^[a-z]{2,3}(-[a-z0-9]{2,8})+-", "");
        addUnique(out, noLocale);
        addUnique(out, noLocale.replace('-', '_'));
        return out;
    }

    private static void addUnique(java.util.List<String> list, String v) {
        if (!TextUtils.isEmpty(v) && !list.contains(v)) list.add(v);
    }

    /** 代号能认出中文名时优先用中文名，否则原样返回。 */
    public static String preferChineseName(String rawId, String fallback) {
        Entry e = lookup(rawId);
        if (e != null && !TextUtils.isEmpty(e.name)) return e.name;
        return fallback == null ? "" : fallback;
    }

    public static String tagsOf(String rawId) {
        Entry e = lookup(rawId);
        return e == null ? "" : e.tags;
    }
}
''' % (len(code_rows), len(pinyin_rows),
       ",\n".join("            " + r for r in code_rows),
       ",\n".join("            " + r for r in pinyin_rows))

    with open(dst, "w", encoding="utf-8") as f:
        f.write(java)

    print("平台代号=%d 平台拼音=%d 冲突代号=%d -> %s" % (len(code_rows), len(pinyin_rows), len(conflicts), dst))
    for code, variants in sorted(conflicts)[:20]:
        print("  冲突 %-12s %s" % (code, " / ".join(v[0] for v in variants)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
