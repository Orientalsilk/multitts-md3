#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
用 F:\\语音包 里的 config.yaml（Speaker.gender, name, desc）校正 MultiTTS 内置音色词典。

原则：
- gender 严格二值 male/female，绝不写入空值；优先读取 config.yaml 的 Speaker.gender（0=female, 1=male），缺失时用名称显式性别，最后才用高置信 seed。
- age 优先读取 config name/desc + seed name 中的明确年龄词/角色词；没有语义线索时，仅在 seed 声学置信度 >= 0.65 时沿用声学年龄；低于阈值且无名称线索的条目删除，避免整批误删。
- tags 限定 10 个标准标签、最多 3 个；去掉与明确语义冲突的标签；清空时按年龄给最小兜底标签。
- 默认 dry-run，不写盘；--apply 才更新 assets/custom_voice_dict_seed.yaml 并自动把 SEED_VERSION +1。

用法：
  python tools/fix_voice_seed.py --pack-root F:\\语音包
  python tools/fix_voice_seed.py --pack-root F:\\语音包 --apply
"""
from __future__ import annotations

import argparse
import glob
import os
import re
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass, field

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_SEED = os.path.join(ROOT, "app", "src", "main", "assets", "custom_voice_dict_seed.yaml")
JAVA_STORE = os.path.join(ROOT, "app", "src", "main", "java", "org", "nobody", "multitts", "cloud", "CustomVoiceDictStore.java")

STD_TAGS = ["低沉", "清亮", "沙哑", "磁性", "温柔", "轻快", "沉稳", "威严", "冷冽", "活泼"]
STD_TAG_SET = set(STD_TAGS)

CHILD_WORDS = [
    "儿童", "童声", "童音", "小童", "男童", "女童", "小男孩", "小女孩", "萌娃", "宝宝", "正太", "萝莉",
    "小孩", "孩童", "萌宝", "婴儿", "幼",
]
TEEN_WORDS = ["少年", "少女", "学妹", "学弟", "学生", "花季", "少男", "少女音"]
YOUNG_WORDS = [
    "青年", "小姐姐", "小哥哥", "年轻", "青春", "姑娘", "小伙", "御姐", "校花", "学姐",
    "学长", "女友", "男友", "少御", "淑女", "侠女", "女侠",
    "姐姐", "妹妹", "邻家", "小哥",
]
MIDDLE_WORDS = [
    "中年", "成熟", "大叔", "阿姨", "熟男", "熟女", "大婶", "叔叔", "大伯", "青叔", "叔音",
]
ELDER_WORDS = [
    "老年", "老人", "老者", "大爷", "老太", "爷爷", "奶奶", "外公", "外婆", "婆婆",
    "姥姥", "姥爷", "苍老", "沧桑", "老成", "老先生", "老夫人",
]
# 角色词只作弱提示；像“旁白/解说/播音/古风”是用途不是年龄，不能直接判年龄
ROLE_ELDER_WORDS = ["国学大师", "老先生", "老夫人"]
ROLE_MIDDLE_WORDS = ["教授", "学者", "评书", "新闻主播"]
SERIOUS_TAG_WORDS = [
    "国学", "大师", "教授", "学者", "先生", "老师", "旁白", "评书", "历史",
    "解说", "新闻", "纪录", "播音",
]
SERIOUS_SCENE_WORDS = [
    "国学", "大师", "教授", "学者", "先生", "老师", "旁白", "评书", "历史", "古风",
    "解说", "新闻", "纪录", "播音", "广播剧", "夜惊魂", "武侠",
]

# 用末字辅助判断性别（只放明确偏向单性的字，避免“云/文/新”等双性字）
FEMALE_NAME_CHARS = set("丽娜婷雅琳琪萱涵蕾薇岚柔甜萌莉倩媛蓉梅芸妮敏燕雪彤芳菲媚嫣婉静怡悦欣妍琦瑶璐婧嫒美黛玲慧秀香玉珍凤花月娥姐妹妈奶婆姨娘姑妃雯莹")
MALE_NAME_CHARS = set("峰松哲登彪翔坤彬强军刚伟磊鹏龙虎斌杰涛毅豪宏轩浩铭阳凯锋飞逸明亮华国建志文武山海江河勇健帅哥叔爸爷弟贤全祥")

TAG_KEYWORDS = {
    "低沉": ["低沉", "浑厚", "厚重", "低音", "雄浑"],
    "清亮": ["清亮", "明亮", "清脆", "清澈", "通透", "清越", "清甜"],
    "沙哑": ["沙哑", "嘶哑", "烟嗓", "沧桑", "苍老", "颗粒"],
    "磁性": ["磁性", "醇厚", "低音炮"],
    "温柔": ["温柔", "柔和", "治愈", "甜美", "软萌", "温婉", "知性", "贴心", "抒情", "淑女"],
    "轻快": ["轻快", "明快", "爽朗", "灵动", "俏皮", "欢快"],
    "沉稳": ["沉稳", "稳重", "儒雅", "端庄", "大气", "叙事", "解说", "纪录", "新闻", "旁白"],
    "威严": ["威严", "霸气", "霸道", "帝王", "将军", "霸总", "严肃"],
    "冷冽": ["冷冽", "清冷", "高冷", "冰冷", "凌厉", "冷峻", "御姐"],
    "活泼": ["活泼", "元气", "开朗", "热情", "搞笑", "搞怪", "可爱", "萌", "童"],
}

MATURE_GROUP = {"沉稳", "威严", "冷冽"}
ENERGETIC_GROUP = {"活泼", "轻快"}

# 少量官方音色/已知音色的名称性别/年龄兜底（只在 config 与名称显式词都缺失时使用）
KNOWN_GENDER_BY_NAME = {
    "云泽": "male", "云希": "male", "云扬": "male", "云健": "male", "云枫": "male",
    "云逸": "male", "云野": "male", "云夏": "male", "云哲": "male", "云杰": "male", "云皓": "male",
    "晓晓": "female", "晓伊": "female", "晓辰": "female", "晓双": "female", "晓墨": "female",
    "晓悠": "female", "晓涵": "female", "晓萱": "female", "晓甄": "female", "晓睿": "female",
    "晓秋": "female", "晓颜": "female",
    "小爱同学": "female", "小爱木棉": "female", "小爱青葱": "male",
}

# 少量官方音色/已知音色的年龄兜底（只在名称/描述无年龄线索且 config 也没有时使用）
KNOWN_AGE_BY_ID = {
    "edgetts_zh-CN-YunxiNeural": "young",
    "edgetts_zh-CN-XiaoxiaoNeural": "young",
    "edgetts_zh-CN-XiaoyiNeural": "young",
    "edgetts_zh-CN-YunjianNeural": "middle",
    "edgetts_zh-CN-YunyangNeural": "middle",
    "edgetts_zh-CN-YunxiaNeural": "child",
    "edgetts_zh-CN-shaanxi-XiaoniNeural": "middle",
    "edgetts_zh-CN-liaoning-XiaobeiNeural": "young",
    "edgetts_zh-TW-HsiaoChenNeural": "young",
    "edgetts_zh-TW-HsiaoYuNeural": "young",
    "edgetts_zh-TW-YunJheNeural": "young",
    "edgetts_zh-HK-HiuMaanNeural": "young",
    "edgetts_zh-HK-HiuGaaiNeural": "middle",
    "edgetts_zh-HK-WanLungNeural": "middle",
    "microsoft_zh-CN-XiaoXiaoNaturalHD": "young",
    "microsoft_zh-CN-YunyiNaturalHD": "young",
    "microsoft_zh-CN-YunxiNeural": "young",
    "microsoft_zh-CN-XiaoxiaoNeural": "young",
    "msctts_jiajia": "young",
    "xiaomi_mitang": "young",
    "xiaomi_moli": "young",
    "xiaomi_qingcong": "young",
}


@dataclass
class Speaker:
    engine: str
    code: str
    name: str = ""
    desc: str = ""
    gender: str = ""
    source_file: str = ""


@dataclass
class Entry:
    lines: list[str]
    fields: dict[str, str] = field(default_factory=dict)

    @property
    def id(self) -> str:
        return self.fields.get("id", "")


def unquote(v: str) -> str:
    v = (v or "").strip()
    if len(v) >= 2 and v[0] == v[-1] and v[0] in "'\"":
        return v[1:-1]
    return v


def parse_configs(pack_root: str):
    speakers: dict[tuple[str, str], list[Speaker]] = defaultdict(list)
    files = sorted(glob.glob(os.path.join(pack_root, "**", "config.yaml"), recursive=True))
    for f in files:
        top = None
        cur = None
        with open(f, encoding="utf-8", errors="ignore") as fh:
            for raw in fh:
                line = raw.rstrip("\n")
                m = re.match(r"^([A-Za-z0-9_\-]+):\s*$", line)
                if m:
                    top = m.group(1)
                    cur = None
                    continue
                if line.strip().startswith("- !!"):
                    cur = Speaker(engine=top or "", code="", source_file=os.path.relpath(f, pack_root))
                    continue
                if cur is None:
                    continue
                m = re.match(r"^\s+([A-Za-z0-9_]+):\s*(.*?)\s*$", line)
                if not m:
                    continue
                k, v = m.group(1), unquote(m.group(2))
                if k == "code":
                    cur.code = v
                    speakers[(cur.engine, cur.code)].append(cur)
                elif k == "name":
                    cur.name = v
                elif k == "desc":
                    if v not in ("", "null", "~", "|-", ">-"):
                        cur.desc = v
                elif k == "gender":
                    if v == "0":
                        cur.gender = "female"
                    elif v == "1":
                        cur.gender = "male"
    # 同一 engine+code 多份 config 且性别冲突 → 视为不可判定
    clean: dict[tuple[str, str], Speaker] = {}
    ambiguous = set()
    for key, rows in speakers.items():
        if not key[1]:
            continue
        valid = [r for r in rows if r.gender in ("male", "female")]
        if not valid:
            continue
        gs = {r.gender for r in valid}
        if len(gs) > 1:
            ambiguous.add(key)
            continue
        # 取信息最全的一条
        r = max(valid, key=lambda x: (bool(x.desc), bool(x.name)))
        clean[key] = r
    for key in ambiguous:
        clean.pop(key, None)
    return clean, len(files), sum(len(v) for v in speakers.values())


def parse_seed(path: str):
    with open(path, encoding="utf-8") as fh:
        lines = fh.read().splitlines()
    header = []
    body = []
    in_voices = False
    for line in lines:
        if not in_voices:
            if line.strip() == "voices:":
                in_voices = True
            else:
                header.append(line)
            continue
        if line.startswith("- id:"):
            body.append([line])
        elif body:
            body[-1].append(line)
    entries = []
    for block in body:
        fields = {}
        m0 = re.match(r"^- id:\s*(.*?)\s*$", block[0])
        if m0:
            fields["id"] = unquote(m0.group(1))
        for line in block[1:]:
            m = re.match(r"^\s+([A-Za-z0-9_]+):\s*(.*?)\s*$", line)
            if m:
                fields[m.group(1)] = unquote(m.group(2))
        entries.append(Entry(lines=block, fields=fields))
    return header, entries


def parse_overrides(path: str) -> dict[str, dict[str, str]]:
    """解析人工复核覆盖表（只含要覆盖的字段）。"""
    if not os.path.isfile(path):
        return {}
    _, entries = parse_seed(path)
    out = {}
    for e in entries:
        if e.id:
            out[e.id] = dict(e.fields)
    return out


def set_field(entry: Entry, key: str, value: str):
    for i, line in enumerate(entry.lines):
        m = re.match(r"^(\s+)([A-Za-z0-9_]+):\s*(.*?)\s*$", line)
        if m and m.group(2) == key:
            entry.lines[i] = f"  {key}: {value}"
            entry.fields[key] = value
            return
    entry.lines.append(f"  {key}: {value}")
    entry.fields[key] = value


def parse_tags(raw: str) -> list[str]:
    s = (raw or "").strip()
    if s.startswith("[") and s.endswith("]"):
        s = s[1:-1]
    out = []
    for part in re.split(r"[,，、;；]+", s):
        t = part.strip()
        if t and t not in out:
            out.append(t)
    return out


def parse_scenes(raw: str) -> list[str]:
    s = (raw or "").strip()
    if s.startswith("[") and s.endswith("]"):
        s = s[1:-1]
    out = []
    for part in re.split(r"[,，、;；/]+", s):
        t = part.strip()
        if t and t not in out:
            out.append(t)
    return out


def gender_from_char(text: str) -> str:
    """名称末字辅助性别（仅用于 config / seed 冲突仲裁或名称无显式性别词时）。"""
    t = (text or "").strip()
    # 去掉常见尾缀，保留名称主体
    t = re.sub(r"[（(].*?[）)]$", "", t)
    t = re.sub(r"[-－—･·|｜].*$", "", t)
    t = re.sub(r"(?:24k|32k|48k|多语言|方言|朗读|播报|旁白|女声|男声|[0-9]+)$", "", t, flags=re.I)
    if not t:
        return ""
    last = t[-1]
    if last in FEMALE_NAME_CHARS and last not in MALE_NAME_CHARS:
        return "female"
    if last in MALE_NAME_CHARS and last not in FEMALE_NAME_CHARS:
        return "male"
    return ""


def gender_from_name(text: str) -> str:
    """名称里的强性别信号；config 存在时只允许这种硬信号推翻 config。"""
    t = text or ""
    if "男女" in t or "中性" in t or "通用" in t:
        return ""
    # config.yaml 的 name 常见格式：xxx 女 | 青年 | 温柔 / xxx 男 | 中年
    if re.search(r"(?:^|[\s|｜·])女(?:$|[\s|｜·])", t):
        return "female"
    if re.search(r"(?:^|[\s|｜·])男(?:$|[\s|｜·])", t):
        return "male"
    female_words = [
        "女声", "女童", "女青年", "女中年", "女老年", "女主", "女配", "女神", "美女",
        "女生", "少女", "学妹", "姐姐", "妹妹", "大姐", "阿姨", "奶奶", "妈妈", "婆婆",
        "姑娘", "丫头", "夫人", "小姐", "女士", "校花", "御姐", "妇女", "淑女", "女孩",
        "邻家妹妹",
    ]
    male_words = [
        "男声", "男童", "男青年", "男中年", "男老年", "男主", "男配", "男神", "帅哥",
        "男生", "学弟", "哥哥", "弟弟", "大叔", "大爷", "爷爷", "爸爸", "叔叔", "先生",
        "小伙", "男友", "学长", "校草", "正太", "男孩", "霸总",
    ]
    f = any(w in t for w in female_words)
    m = any(w in t for w in male_words)
    if f and not m:
        return "female"
    if m and not f:
        return "male"
    # 单个“女/男”在去掉常见组合后用，避免“男女”干扰
    if "女" in t and "男" not in t:
        return "female"
    if "男" in t and "女" not in t:
        return "male"
    return ""


def age_from_text_one(t: str) -> tuple[str, str]:
    t = t or ""
    if not t.strip():
        return "", ""
    for label, words in (
        ("child", CHILD_WORDS),
        ("teen", TEEN_WORDS),
        ("young", YOUNG_WORDS),
        ("middle", MIDDLE_WORDS),
        ("elder", ELDER_WORDS),
    ):
        for w in words:
            if w in t:
                return label, w
    if re.search(r"(?:70s|80s|70后|80后)", t, re.I):
        return "middle", "年代"
    if re.search(r"(?:90s|00后|90后|千禧)", t, re.I):
        return "young", "年代"
    for label, words in (("elder", ROLE_ELDER_WORDS), ("middle", ROLE_MIDDLE_WORDS)):
        for w in words:
            if w in t:
                return label, "角色:" + w
    if "老" in t:
        return "elder", "老"
    return "", ""


def age_from_texts(texts) -> tuple[str, str]:
    """按来源优先级取年龄：config name → config desc → seed name → seed alias。"""
    for t in texts:
        age, src = age_from_text_one(t)
        if age:
            return age, src
    return "", ""


def age_from_text(text: str) -> tuple[str, str]:
    return age_from_text_one(text)


def tagify_text(text: str) -> list[str]:
    out = []
    for tag in STD_TAGS:
        if any(w in text for w in TAG_KEYWORDS[tag]):
            out.append(tag)
    return out


def clean_tags(existing: list[str], name_text: str, age: str, serious: bool) -> list[str]:
    explicit = tagify_text(name_text)
    tags = []
    for t in explicit + existing:
        t = t.strip()
        if t in STD_TAG_SET and t not in tags:
            tags.append(t)
    # 年龄/角色语义约束
    if age in ("middle", "elder") or serious:
        tags = [t for t in tags if t not in ("活泼", "轻快")]
    if age == "elder":
        tags = [t for t in tags if t != "清亮"]
    if age in ("child", "teen"):
        tags = [t for t in tags if t not in ("威严", "低沉", "磁性")]
    # 成熟组 / 活泼组冲突，保留语义优先的一组
    has_mature = any(t in MATURE_GROUP for t in tags)
    has_energetic = any(t in ENERGETIC_GROUP for t in tags)
    if has_mature and has_energetic:
        if age in ("middle", "elder") or serious:
            tags = [t for t in tags if t not in ENERGETIC_GROUP]
        else:
            tags = [t for t in tags if t not in MATURE_GROUP]
    # 老年/成熟角色若被过滤空了，用稳重标签兜底；年轻/童声至少保留一个中性的清亮标签，避免只因标签过滤误删
    if not tags:
        if age == "elder":
            tags = ["沉稳", "磁性", "沙哑"]
        elif age == "middle" or serious:
            tags = ["沉稳", "磁性"]
        else:
            tags = ["清亮"]
    return tags[:3]


def clean_scenes(existing: list[str], name_text: str, age: str, serious: bool) -> list[str]:
    if any(w in name_text for w in ("国学", "历史")):
        return ["国学讲解", "历史人文", "有声书", "旁白"]
    if "夜惊魂" in name_text or "广播剧" in name_text:
        return ["广播剧", "悬疑", "有声书", "角色配音"]
    out = list(existing)
    if age not in ("child", "teen"):
        out = [s for s in out if s not in ("少年角色", "少女角色", "儿童角色")]
    if age in ("young", "middle", "elder"):
        out = [s for s in out if s not in ("儿童内容", "活泼短句")]
    if age in ("middle", "elder") or serious:
        out = [s for s in out if s not in ("动画", "儿童内容", "活泼短句", "短视频")]
    if age == "elder":
        out = [s for s in out if s not in ("短视频", "动画")]
    if not out:
        if age in ("elder", "middle") or serious:
            out = ["旁白", "有声书", "知识讲解"]
        elif age == "child":
            out = ["儿童内容", "动画"]
        else:
            out = ["旁白", "日常对话"]
    return out


def fix(seed_path: str, pack_root: str, version_label: int | None = None):
    configs, cfg_file_count, cfg_speaker_count = parse_configs(pack_root)
    header, entries = parse_seed(seed_path)
    overrides = parse_overrides(os.path.join(ROOT, "tools", "voice_dict_reviewed.yaml"))
    kept: list[Entry] = []
    dropped: list[tuple[str, str]] = []
    stats = Counter()
    changes: list[tuple[str, str, str, str]] = []

    for e in entries:
        eid = e.id
        eng = e.fields.get("engine", "")
        code = e.fields.get("code", "")
        seed_gender = e.fields.get("gender", "")
        seed_age = e.fields.get("age", "")
        seed_tags = parse_tags(e.fields.get("tags", ""))
        conf = float(e.fields.get("confidence", "0") or 0)
        seed_name = e.fields.get("name", "")
        seed_alias = e.fields.get("alias", "")
        sp = configs.get((eng, code))
        cfg_name = sp.name if sp else ""
        cfg_desc = sp.desc if sp else ""
        text_for_gender = " ".join(x for x in (cfg_name, cfg_desc, seed_name, seed_alias) if x)
        text_for_age = " ".join(x for x in (cfg_name, cfg_desc, seed_name, seed_alias) if x)
        name_g = gender_from_name(text_for_gender)

        # 0) 人工复核覆盖表优先，避免被自动规则误改/误删
        ov = overrides.get(eid)
        if ov and ov.get("gender") in ("male", "female") and ov.get("age") in ("child", "teen", "young", "middle", "elder"):
            gender = ov["gender"]
            age = ov["age"]
            tags = parse_tags(ov.get("tags", ""))[:3] or clean_tags(seed_tags, text_for_age, age, True)
            scenes = parse_scenes(ov.get("scenes", "")) or parse_scenes(e.fields.get("scenes", ""))
            set_field(e, "gender", gender)
            set_field(e, "age", age)
            set_field(e, "tags", "[" + ", ".join(tags) + "]")
            if scenes:
                set_field(e, "scenes", "[" + ", ".join(scenes) + "]")
            set_field(e, "reviewed", "true")
            set_field(e, "source", "reviewed")
            if ov.get("hint"):
                set_field(e, "hint", ov["hint"])
            stats["reviewed_override"] += 1
            changes.append((eid, f"{seed_gender}/{seed_age}/{','.join(seed_tags)}",
                            f"{gender}/{age}/{','.join(tags)}"))
            kept.append(e)
            continue

        # 1) gender：config 最高；名称显式性别词与 config 冲突时用名称仲裁（修正少数包填错）
        cfg_g = sp.gender if sp else ""
        if cfg_g:
            if name_g and name_g != cfg_g:
                gender = name_g
                stats["gender_name_over_config"] += 1
            else:
                gender = cfg_g
                if seed_gender != cfg_g:
                    stats["gender_config_fixed"] += 1
        elif name_g:
            gender = name_g
            if seed_gender != name_g:
                stats["gender_name_fixed"] += 1
        else:
            base_name = re.sub(r"[-－—･·|｜].*$", "", seed_name or cfg_name)
            base_name = re.sub(r"(?:24k|32k|48k|多语言|方言|[0-9]+)$", "", base_name, flags=re.I)
            known_g = ""
            for k, v in sorted(KNOWN_GENDER_BY_NAME.items(), key=lambda x: -len(x[0])):
                if base_name.startswith(k):
                    known_g = v
                    break
            known_g = known_g or gender_from_char(seed_name or cfg_name)
            if known_g:
                gender = known_g
                stats["gender_name_char_fixed"] += 1
            elif seed_gender in ("male", "female") and conf >= 0.80:
                gender = seed_gender
                stats["gender_kept_highconf"] += 1
            else:
                dropped.append((eid, "无可靠性别来源"))
                continue

        # 2) age：config name/desc 优先，其次 seed 名称/别名；无名称线索时仅声学高置信度兜底（>=0.65）
        age, age_src = age_from_texts([cfg_name, cfg_desc, seed_name, seed_alias])
        age_origin = "semantic"
        if not age:
            age = KNOWN_AGE_BY_ID.get(eid, "")
            if age:
                age_origin = "known"
                age_src = "known"
        if not age:
            if seed_age in ("child", "teen", "young", "middle", "elder") and conf >= 0.65:
                age = seed_age
                age_origin = "acoustic"
                age_src = f"acoustic({conf:.2f})"
                stats["age_kept_acoustic"] += 1
            else:
                dropped.append((eid, f"无年龄语义线索且声学置信度不足({conf:.2f})"))
                continue
        else:
            stats[f"age_kept_{age_origin}"] += 1
            if seed_age != age:
                stats["age_fixed"] += 1

        # 3) tags
        serious_tag = any(w in text_for_age for w in SERIOUS_TAG_WORDS)
        serious_scene = any(w in text_for_age for w in SERIOUS_SCENE_WORDS)
        existing_tags = parse_tags(e.fields.get("tags", ""))
        tags = clean_tags(existing_tags, text_for_age, age, serious_tag)
        if not tags:
            dropped.append((eid, "没有可靠标签"))
            continue

        # 4) scenes
        existing_scenes = parse_scenes(e.fields.get("scenes", ""))
        scenes = clean_scenes(existing_scenes, text_for_age, age, serious_scene)

        # 写回字段（保持原块结构）
        set_field(e, "gender", gender)
        set_field(e, "age", age)
        set_field(e, "tags", "[" + ", ".join(tags) + "]")
        if scenes:
            set_field(e, "scenes", "[" + ", ".join(scenes) + "]")
        if gender != seed_gender or age != seed_age or existing_tags != tags:
            if age_origin == "acoustic":
                new_source = "config+acoustic" if sp else "name+acoustic"
            elif age_origin == "known":
                new_source = "config+known" if sp else "name+known"
            else:
                new_source = "config+name" if sp else "name+semantic"
            set_field(e, "source", new_source)
            changes.append((eid, f"{seed_gender}/{seed_age}/{','.join(existing_tags)}",
                            f"{gender}/{age}/{','.join(tags)}"))
        kept.append(e)

    # header
    eng_counts = Counter(e.fields.get("engine", "") for e in kept)
    eng_line = ", ".join(f"{k}={v}" for k, v in eng_counts.most_common())
    new_header = [
        f"# MultiTTS 内置音色词典（config 权威性别 + 名称优先/声学高置信兜底 · seed v{version_label or 24}）",
        f"# 共 {len(kept)} 条（原 {len(entries)} 条，删除无法可靠判定 {len(dropped)} 条）",
        f"# 引擎分布: {eng_line}",
        "# 校正规则: gender 取 config.yaml Speaker.gender(0=female,1=male)，冲突时按名称显式性别，缺失时用名称显式性别/高置信 seed；仍无法判定才删除。",
        "# age: config name/desc + 词典名称语义优先；无名称线索时沿用 seed 高置信声学年龄(>=0.65)，低置信且无名称线索才删除。",
    ]
    return new_header, kept, dropped, changes, stats, (cfg_file_count, cfg_speaker_count)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seed", default=DEFAULT_SEED)
    ap.add_argument("--pack-root", default=r"F:\\语音包")
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--show", type=int, default=0, help="打印前 N 条变更/删除样本")
    args = ap.parse_args()

    with open(JAVA_STORE, encoding="utf-8") as fh:
        java_now = fh.read()
    m_now = re.search(r'SEED_VERSION\s*=\s*"(\d+)"', java_now)
    old_ver = int(m_now.group(1)) if m_now else 24
    next_ver = old_ver + 1
    new_header, kept, dropped, changes, stats, cfg_info = fix(args.seed, args.pack_root, next_ver)
    print(f"config: {cfg_info[0]} files, {cfg_info[1]} speakers")
    print(f"seed kept={len(kept)} dropped={len(dropped)} changed={len(changes)}")
    print("stats:", dict(stats))
    print("dropped reasons:")
    for reason, n in Counter(r for _, r in dropped).most_common(20):
        print(f"  {n:4d}  {reason}")
    if args.show:
        print("--- changes sample ---")
        for x in changes[:args.show]:
            print("  ", x)
        print("--- dropped sample ---")
        for x in dropped[:args.show]:
            print("  ", x)
    # 抽查关键条目
    for eid in ("bdetts_guoxuedashi", "xfpeiyin_pangbainvsheng", "bdetts_gu-feng-shi-ren", "bdetts_YCF01"):
        for e in kept:
            if e.id == eid:
                print("CHECK", eid, e.fields.get("gender"), e.fields.get("age"), e.fields.get("tags"), e.fields.get("scenes"))
                break
        else:
            print("CHECK", eid, "DROPPED")

    if args.apply:
        with open(args.seed, "w", encoding="utf-8", newline="\n") as fh:
            fh.write("\n".join(new_header) + "\nvoices:\n")
            for e in kept:
                fh.write("\n".join(e.lines) + "\n")
        print("WROTE", args.seed)
        # bump SEED_VERSION in Java
        if m_now:
            java2 = re.sub(r'SEED_VERSION\s*=\s*"\d+"', f'SEED_VERSION = "{next_ver}"', java_now, count=1)
            with open(JAVA_STORE, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(java2)
            print(f"BUMPED SEED_VERSION {old_ver} -> {next_ver}")
        else:
            print("WARN: SEED_VERSION not found")

    if not kept:
        sys.exit(1)


if __name__ == "__main__":
    main()
