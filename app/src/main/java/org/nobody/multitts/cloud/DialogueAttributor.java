package org.nobody.multitts.cloud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 对白归属器（纯 Java，无 Android 依赖，可 JVM 单测）。
 *
 * 解决的问题：v27 的 BookRoleScanner 只在“有人名 + 冒号 + 引号”这一种形态下记对话，
 * 于是无冒号的裸对白、带冒号但无引号的 `陈默：…`、以及第一人称的“我”全部丢失，
 * 剩下那点对白又因为 mentions 被主角垄断而全部归到男主身上。
 *
 * 现流程：
 *   1) survey(line)  —— 第一遍：统计第一人称比例、“我叫X”投票、人名频次、cue 形态；
 *   2) beginAttribute();
 *   3) attribute(line) —— 第二遍：按 引号段 / 冒号式 / cue 式 切出对白，逐句归属。
 *
 * 归属优先级（precision 优先，宁可空着也不硬塞）：
 *   本人称“我” → 前文 cue（说/道/问/低声…）→ 后文 cue → 代词（她/他）→ 双人交替 → 放弃。
 */
public final class DialogueAttributor {

    /** 单个角色的归属统计。 */
    public static final class Attr {
        public String name = "";
        public int dialogue = 0;      // 归属到该角色的对白句数
        public int mentions = 0;      // 叙述层提及次数
        public int femaleHits = 0;
        public int maleHits = 0;
        public int childHits = 0;
        public int teenHits = 0;
        public int middleHits = 0;
        public int elderHits = 0;
        public final List<String> samples = new ArrayList<>();

        void addContext(String line) {
            if (line == null || line.isEmpty()) return;
            // 仅看引号外叙述层并剔除角色自身名字，避免“武媚娘”含“娘”误判中年、对话里谈论“她/孩子”污染性别年龄
            String cueLine = stripQuotes(line);
            if (name != null && !name.isEmpty()) cueLine = cueLine.replace(name, "");
            for (String c : BookRoleScanner.FEMALE_CUES) if (cueLine.contains(c)) femaleHits++;
            for (String c : BookRoleScanner.MALE_CUES) if (cueLine.contains(c)) maleHits++;
            for (String c : BookRoleScanner.CHILD_CUES) if (cueLine.contains(c)) childHits += 2;
            for (String c : BookRoleScanner.TEEN_CUES) if (cueLine.contains(c)) teenHits += 2;
            for (String c : BookRoleScanner.MIDDLE_CUES) if (cueLine.contains(c)) middleHits += 2;
            for (String c : BookRoleScanner.ELDER_CUES) if (cueLine.contains(c)) elderHits += 2;
            if (samples.size() < 6) {
                String s = line.trim();
                if (s.length() > 72) s = s.substring(0, 72) + "…";
                if (s.length() >= 6 && !samples.contains(s)) samples.add(s);
            }
        }
    }

    /** 全书归属报告。 */
    public static final class Report {
        public final Map<String, Attr> byName = new LinkedHashMap<>();
        public int dialogueTotal = 0;    // 识别到的对白句数
        public int attributed = 0;       // 成功归属的句数
        public int quoteDialogue = 0;    // 引号式
        public int colonDialogue = 0;    // 冒号式（无引号）
        public int bareDialogue = 0;     // “X说，…” 式（无冒号）
        public int firstPersonQuotes = 0;// 引号内含“我”的句数
        public int povAttributed = 0;    // 其中归属到 POV 的句数
        public boolean firstPerson = false;
        public String povName = "";
        public int totalLines = 0;
        public double firstPersonRatio = 0d;

        public double attributionRate() {
            return dialogueTotal <= 0 ? 0d : (attributed * 1d / dialogueTotal);
        }
    }

    private static final char[] OPEN_QUOTES = {'“', '「', '『', '"', '＂'};
    private static final char[] CLOSE_QUOTES = {'”', '」', '』', '"', '＂'};

    /** cue 词，长词在前，保证“低声道”不被“道”抢先。 */
    private static final String[] CUES = ChineseSpeechCue.CUES;

    /** 所有 cue 编成一个正则：一次扫描代替 80 次 indexOf，长词优先保证"低声道"不被"道"抢。 */
    private static final java.util.regex.Pattern CUE_PATTERN = buildCuePattern();

    private static java.util.regex.Pattern buildCuePattern() {
        java.util.List<String> list = new java.util.ArrayList<>();
        for (String c : CUES) if (c != null && !c.isEmpty()) list.add(c);
        list.sort((a, b) -> b.length() - a.length());
        StringBuilder sb = new StringBuilder("(?:");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('|');
            sb.append(java.util.regex.Pattern.quote(list.get(i)));
        }
        return java.util.regex.Pattern.compile(sb.append(')').toString());
    }

    /** 冒号前缀黑名单：目录、书信、名单、属性行不是对白。 */
    private static final Set<String> HEADER_BLACKLIST = new HashSet<>();
    /** 绝不会是人名的常见词。 */
    private static final Set<String> NON_NAMES = new HashSet<>();
    /** 叙述性动词，用于拒掉 “知道他” 这类误抽。 */
    private static final Set<String> NAME_TAIL_REJECT = new HashSet<>();

    static {
        Collections.addAll(HEADER_BLACKLIST,
                "时间", "地点", "备注", "注", "说明", "电话", "手机", "地址", "作者", "简介", "内容",
                "标题", "目录", "序", "序言", "前言", "后记", "章节", "正文", "本章", "上架", "公告",
                "状态", "属性", "等级", "任务", "奖励", "提示", "系统", "评分", "价格", "数量", "合计",
                "姓名", "性别", "年龄", "身份", "职业", "门派", "境界", "功法", "技能", "装备", "物品",
                "类型", "来源", "目标", "结果", "原因", "问题", "答案", "注意", "警告", "声明", "版权");

        Collections.addAll(NON_NAMES,
                "他们", "她们", "我们", "你们", "咱们", "大家", "众人", "所有人", "二人", "三人", "两人",
                "一人", "自己", "对方", "此人", "那人", "这人", "有人", "没人", "别人", "旁人",
                "此时", "此刻", "当下", "随后", "于是", "因此", "不过", "但是", "然后", "接着",
                "这个", "那个", "这种", "那种", "这样", "那样", "心中", "心里", "脸上", "眼中",
                "声音", "语气", "神色", "表情", "目光", "身子", "手里", "身上", "一切", "所有",
                "什么", "怎么", "为什么", "如何", "哪里", "这里", "那里", "一边", "一边儿",
                "聪明", "居然", "竟然", "果然", "突然", "忽然", "只有", "只是", "只要", "也就",
                "也是", "也没", "没有", "也没有", "还没", "还没没", "还是", "还有", "还是", "都是",
                "也都", "其实", "本来", "原来", "当然", "虽然", "如果", "因为", "所以", "而且",
                "已经", "一直", "一起", "一下", "一点", "一口气", "一阵", "一番", "一些", "一点儿",
                "三个", "两个", "一个", "四个", "五个", "几个", "多少", "群臣", "众人", "大臣",
                "文武", "百官", "百姓", "众人", "大家", "满朝", "皇帝", "陛下", "殿下", "臣等",
                "就叫", "就是", "就算", "就算了", "就算有", "点点头", "摇摇头", "叹口气", "摆摆手",
                "眨眨眼", "皱皱眉", "撇撇嘴", "笑一笑", "说一声", "问一句", "乱骂客",
                "想要", "要是", "直接", "可以", "试图", "如实", "或者", "足以", "睁眼", "多嘴",
                "俗话", "说来", "贺礼", "明知", "谁知", "早知", "才知", "要知", "好说", "按理",
                "确切", "好奇", "开口", "在怎么", "哇哇大", "带着疑", "明知故", "按理来", "好说歹",
                "倒是", "总是", "若是", "怕是", "像是", "本是", "原是", "或是", "便是", "才是",
                "仍是", "竟是", "连忙", "赶紧", "立刻", "马上", "随即", "继续", "准备", "打算",
                "决定", "开始", "终于", "仿佛", "似乎", "好像", "应该", "必须", "需要", "能够",
                "愿意", "希望", "明白", "理解", "觉得", "感觉", "认为", "以为", "听说", "记得",
                "忘记", "发现", "看到", "看见", "听到", "听见", "问道", "说道", "笑道", "答道", "喊道");

        Collections.addAll(NAME_TAIL_REJECT,
                "低声", "轻声", "大声", "小声", "冷声", "沉声", "柔声", "厉声", "高声", "冷笑",
                "苦笑", "淡笑", "微笑", "忽然", "突然", "连忙", "急忙", "赶紧", "缓缓", "慢慢",
                "轻轻", "淡淡", "冷冷", "平静", "沉默", "顿了", "顿了顿", "点头", "摇头", "叹气",
                "抬眼", "抬头", "低头", "回头", "转身", "开口", "接着", "随即", "随后", "一边");
        Collections.addAll(NAME_TAIL_REJECT,
                "知道", "不知", "难道", "味道", "街道", "知道", "说道", "叫道", "问道", "答道",
                "听说", "说明", "说话", "回答", "问题", "学问", "学问家");
    }

    /**
     * 常见姓氏（去掉了"山/谷/车/白/向/古"这类会和普通名词撞车的单字）。
     * 用于识别"全书只出现一次、进不了 top80 词典、但形态就是人名"的配角，
     * 例如只说过一句话的「苏晴冷笑：“我才不管你。”」。
     */
    private static final String SURNAME_CHARS =
            "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜谢邹喻柏窦章"
            + "苏潘葛范彭鲁韦马苗方俞任袁柳鲍史唐费薛雷贺倪汤罗毕郝邬安乐傅齐康伍余顾孟"
            + "黄穆萧尹姚邵汪祁毛狄米贝臧伏成戴宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路"
            + "江童颜郭梅盛林钟徐邱骆高夏蔡田樊胡凌霍虞柯管卢莫房裘解应宗丁宣邓郁单杭洪包"
            + "诸左石崔龚程邢裴陆荣翁荀羊惠甄曲封储靳段富巫乌焦巴牧侯秋仲伊宫宁仇栾暴甘厉"
            + "戎祖武符刘景詹龙叶幸司黎怀蒲鄂索赖卓屠蒙池乔闻党翟谭贡劳姬申扶冉雍桑桂牛寿"
            + "边燕浦尚温庄晏柴瞿阎慕连茹艾鱼容易廖终居衡步耿满匡寇欧利隆师巩聂晁勾融冷简"
            + "饶曾沙鞠丰巢关荆红游盖桓";

    /**
     * 名字末字是这些字，说明抓到的是动作/方位/副词，不是人名（"蔑地""不由""白天""苏家"）。
     * 注意别把 明/华/强/伟/军/杰/刚/峰/波/涛/磊/超/亮/辉/宁/静/勇/艳/丽/敏/燕/玲/芳/秀/英/红/梅 放进来。
     */
    private static final String NAME_TAIL_BAD =
            "地得的道说笑问喊叫叹喝冷沉轻淡柔厉大小缓慢忽猛顿骤连赶急忙正微略极更又便就才却竟倒"
            + "也还再都只很太常已将把被让给对朝向冲着过了们家时人事话声气色光影手脚身心头面口眼眉"
            + "脸衣刀剑枪马车门窗桌椅床天日月年夜晚晨早间中里外上下前后左右树草河船桥墙屋房店院街楼";

    private static final Pattern POV_NAME_PATTERNS = Pattern.compile(
            "(?:我叫|我的名字叫|我名叫)([\\u4e00-\\u9fa5]{2,3})");
    private static final Pattern POV_SELF_INTRO = Pattern.compile(
            "^我是([\\u4e00-\\u9fa5]{2,3})(?=[，。！？、,.!?\\s]|$)");

    /** 冒号式对话必须出现在行首或句末标点之后；逗号后面的“抬起眼：”是叙述，不是说话人。 */
    private static final Pattern COLON_NAME = Pattern.compile(
            "(?<![\\u4e00-\\u9fa5，,、；;：:])([\\u4e00-\\u9fa5]{2,4})[：:]");

    /** 只取紧贴 cue 的 2~3 字且左侧不是汉字，避免“苏晴推门进来，低声说”抽成“苏晴推门”。 */
    private static final Pattern BARE_SPEECH = Pattern.compile(
            "(?<![\\u4e00-\\u9fa5])([\\u4e00-\\u9fa5]{2,3})(?=低声道|沉声道|冷声道|说道|笑道|哼道|问道|答道|喊道|说|道|问|答|喊|叫|嚷)");

    private static final Pattern CUE_NAME = Pattern.compile(
            "(?<![\\u4e00-\\u9fa5])([\\u4e00-\\u9fa5]{2,3})"
                    + "(?:的声音|的声音从[\\u4e00-\\u9fa5]{0,6}|的声音在[\\u4e00-\\u9fa5]{0,6})?"
                    + "(低声道|沉声道|冷声道|轻声说|小声说|笑着说|苦笑道|开口道|回答说|反问道|问道|答道|喊道|笑道|哼道|说道|说|道|问|答|喊|叫|传来|响起)");

    private final String bookName;
    private final Map<String, Integer> nameFreq = new HashMap<>();
    private final Map<String, Integer> povVotes = new HashMap<>();
    private final Set<String> knownNames = new LinkedHashSet<>();
    private final Map<String, Attr> attrs = new LinkedHashMap<>();

    private int totalLines = 0;
    private int meLines = 0;
    private int narrationMeLines = 0;
    private int meInQuote = 0;
    private int quotedSpans = 0;

    private boolean firstPerson = false;
    private String povName = "";

    private final StringBuilder pending = new StringBuilder();
    private String lastSpeaker = "";
    private String lastLastSpeaker = "";
    private int narrationSinceDialogue = 99;
    private Pattern mentionPattern;
    private boolean attributing = false;

    private final Report report = new Report();

    /** 逐句归属回调，方便调试与离线评估；不设置则零开销。 */
    public interface Trace {
        void onDialogue(String speaker, String line);
    }

    private Trace trace;

    public void setTrace(Trace t) {
        this.trace = t;
    }

    public DialogueAttributor(String bookName) {
        this.bookName = bookName == null ? "" : bookName.trim();
    }

    // ---------------------------------------------------------------- 第一遍

    public void survey(String line) {
        if (line == null) return;
        String t = line.trim();
        if (t.isEmpty()) return;
        totalLines++;
        if (t.startsWith("我")) meLines++;
        if (stripQuotes(t).indexOf('我') >= 0) narrationMeLines++;

        // POV 只从“叙述层”投票：冒号前是人名的、以及引号里的，都是别人说的话
        String narr = narrationOnly(t);

        // “我叫X / 我的名字叫X”
        Matcher pm = POV_NAME_PATTERNS.matcher(narr);
        while (pm.find()) {
            String n = pm.group(1);
            if (isLikelyName(n)) povVotes.merge(n, 1, Integer::sum);
        }
        if (narr.startsWith("我")) {
            Matcher sm = POV_SELF_INTRO.matcher(narr);
            if (sm.find()) {
                String n = sm.group(1);
                if (isLikelyName(n)) povVotes.merge(n, 1, Integer::sum);
            }
        }

        // 引号内是否有“我”
        List<int[]> spans = quoteSpans(t);
        for (int[] sp : spans) {
            String inner = t.substring(sp[0], sp[1]);
            if (inner.indexOf('我') >= 0) meInQuote++;
        }
        quotedSpans += spans.size();

        // 冒号式人名
        Matcher cm = COLON_NAME.matcher(t);
        while (cm.find()) {
            String n = stripColonNoise(cm.group(1));
            if (isLikelyName(n) && !HEADER_BLACKLIST.contains(n)) {
                nameFreq.merge(n, 2, Integer::sum);
            }
        }
        // cue 式人名：只看引号外，避免把对白里的“他说”算进来
        String noQuote = stripQuotes(t);
        Matcher um = CUE_NAME.matcher(noQuote);
        while (um.find()) {
            String cue = um.group(2);
            if (!cueOk(noQuote, um.start(2), cue)) continue;
            String n = stripColonNoise(um.group(1));
            if (isLikelyName(n)) nameFreq.merge(n, 1, Integer::sum);
        }
    }

    // ---------------------------------------------------------------- 第二遍

    public void beginAttribute() {
        attributing = true;
        double ratio = totalLines <= 0 ? 0d : (meLines * 1d / totalLines);
        report.totalLines = totalLines;
        report.firstPersonRatio = ratio;
        report.firstPersonQuotes = meInQuote;

        // 第一人称判定：以“我”开头的行占比 + 引号内“我”的密度
        double quoteMe = quotedSpans <= 0 ? 0d : (meInQuote * 1d / quotedSpans);
        double narrationMe = totalLines <= 0 ? 0d : (narrationMeLines * 1d / totalLines);
        boolean hasPov = !povVotes.isEmpty();
        // 只认“叙述层”的证据：引号里出现“我”是角色在说话，不能拿来判全书视角
        if (totalLines < 20) {
            // 样本太少时比例不可靠：只认“过半行以我开头”这种硬证据
            firstPerson = ratio >= 0.50d || (hasPov && narrationMe >= 0.15d);
        } else {
            firstPerson = ratio >= 0.25d
                    || (hasPov && narrationMe >= 0.15d)
                    || narrationMe >= 0.45d;
        }
        report.firstPerson = firstPerson;

        if (firstPerson && !povVotes.isEmpty()) {
            String best = "";
            int bestN = -1;
            for (Map.Entry<String, Integer> e : povVotes.entrySet()) {
                if (e.getValue() > bestN) {
                    best = e.getKey();
                    bestN = e.getValue();
                }
            }
            povName = best;
        } else {
            // 第三人称里有人自我介绍“我是X”不代表全书是他视角，绝不劫持别人的“我”
            povName = "";
        }
        report.povName = povName;
        if (!povName.isEmpty()) {
            nameFreq.merge(povName, 50, Integer::sum);
        }

        // 合并带前导连词/介词或尾部残缺动词的变体（如 当秦寿/而秦寿/可秦寿/秦寿知/秦寿来/秦寿所 → 秦寿）
        List<String> allKeys = new ArrayList<>(nameFreq.keySet());
        for (String k : allKeys) {
            if (k.length() < 3) continue;
            Integer cnt = nameFreq.get(k);
            if (cnt == null) continue;
            String tail = k.substring(1);
            String head = k.substring(0, k.length() - 1);
            if ("当而可但却于因与和把被让对向给跟为在再又则也还便就".indexOf(k.charAt(0)) >= 0
                    && nameFreq.containsKey(tail)) {
                nameFreq.merge(tail, cnt, Integer::sum);
                nameFreq.remove(k);
            } else if ("知询来所说答问道喊叫笑地着疑故歹".indexOf(k.charAt(k.length() - 1)) >= 0
                    && nameFreq.containsKey(head)) {
                nameFreq.merge(head, cnt, Integer::sum);
                nameFreq.remove(k);
            }
        }

        // 只保留高频名，控制匹配成本
        List<Map.Entry<String, Integer>> list = new ArrayList<>(nameFreq.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int cap = Math.min(list.size(), 80);
        StringBuilder alt = new StringBuilder();
        for (int i = 0; i < cap; i++) {
            String n = list.get(i).getKey();
            if (n.length() < 2) continue;
            knownNames.add(n);
            if (alt.length() > 0) alt.append('|');
            alt.append(Pattern.quote(n));
        }
        if (alt.length() > 0) {
            mentionPattern = Pattern.compile(alt.toString());
        }
    }

    public void attribute(String line) {
        if (!attributing || line == null) return;
        String t = line.trim();
        if (t.isEmpty()) return;

        boolean got = false;
        got |= attributeQuotes(t);
        got |= attributeColons(t);
        got |= attributeBareCue(t);

        if (got) {
            pending.setLength(0);
            narrationSinceDialogue = 0;
        } else {
            narrationSinceDialogue++;
            // 叙述段落缓存，供下一句对白回看（跨行说话人）
            if (pending.length() > 0) pending.append(' ');
            pending.append(t);
            if (pending.length() > 240) {
                pending.delete(0, pending.length() - 240);
            }
        }
        countMentions(t);
    }

    public Report report() {
        report.byName.clear();
        report.byName.putAll(attrs);
        return report;
    }

    // ---------------------------------------------------------------- 对白切分与归属

    private boolean attributeQuotes(String t) {
        List<int[]> spans = quoteSpans(t);
        if (spans.isEmpty()) return false;
        boolean any = false;
        for (int[] sp : spans) {
            String inner = t.substring(sp[0], sp[1]).trim();
            if (inner.length() < 1) continue;
            report.dialogueTotal++;
            report.quoteDialogue++;

            String before = t.substring(0, Math.max(0, sp[0] - 1));
            String after = t.substring(Math.min(t.length(), sp[1] + 1));
            // 注意别在 pending 后面补空格：末句判定会被空格截断，导致跨行说话人失效
            String ctxBefore = (pending.length() > 0 ? pending.toString() : "") + tail(before, 48);

            String who = resolve(inner, ctxBefore, head(after, 24));
            if (who == null || who.isEmpty()) {
                continue;
            }
            if (inner.indexOf('我') >= 0 && !povName.isEmpty()) report.povAttributed++;
            report.attributed++;
            Attr a = attr(who);
            a.dialogue++;
            a.addContext(t);
            pushSpeaker(who);
            if (trace != null) trace.onDialogue(who, t);
            any = true;
        }
        return any;
    }

    private boolean attributeColons(String t) {
        Matcher m = COLON_NAME.matcher(t);
        List<int[]> hits = new ArrayList<>();
        while (m.find()) {
            String n = stripColonNoise(m.group(1));
            if (!isLikelyName(n)) continue;
            if (HEADER_BLACKLIST.contains(n)) continue;
            if (!knownNames.contains(n) && !looksLikeRealName(n)) continue;
            hits.add(new int[]{m.start(), m.end()});
        }
        if (hits.isEmpty()) return false;

        String noQuote = stripQuotes(t);
        boolean any = false;
        for (int i = 0; i < hits.size(); i++) {
            int bodyStart = hits.get(i)[1];
            int bodyEnd = (i + 1 < hits.size()) ? hits.get(i + 1)[0] : t.length();
            if (bodyEnd <= bodyStart) continue;
            String body = t.substring(bodyStart, bodyEnd).trim();
            if (body.length() < 2) continue;
            // 引号已经把这段当对白处理过，别重复计数
            if (noQuote.length() != t.length()) {
                int q = t.indexOf('“', bodyStart);
                int q2 = t.indexOf('「', bodyStart);
                if ((q >= 0 && q < bodyEnd) || (q2 >= 0 && q2 < bodyEnd)) continue;
            }
            String who = stripColonNoise(t.substring(hits.get(i)[0], hits.get(i)[1] - 1));
            if (who.isEmpty() || !knownNames.contains(who)) continue;
            report.dialogueTotal++;
            report.colonDialogue++;
            report.attributed++;
            Attr a = attr(who);
            a.dialogue++;
            a.addContext(t);
            pushSpeaker(who);
            if (trace != null) trace.onDialogue(who, t);
            any = true;
        }
        return any;
    }

    /** “秦寿说，我不去。”这类无冒号、无引号的形态。 */
    private boolean attributeBareCue(String t) {
        if (t.indexOf('“') >= 0 || t.indexOf('「') >= 0 || t.indexOf('：') >= 0 || t.indexOf(':') >= 0) {
            return false;
        }
        Matcher m = BARE_SPEECH.matcher(t);
        boolean any = false;
        while (m.find()) {
            String n = stripColonNoise(m.group(1));
            if (!isLikelyName(n) || !knownNames.contains(n)) continue;
            int end = m.end();
            // cue 后必须还有正文（含标点或文字），且不是句尾
            String rest = t.substring(Math.min(t.length(), end));
            if (rest.trim().length() < 2) continue;
            if (rest.trim().length() > 60) continue;
            report.dialogueTotal++;
            report.bareDialogue++;
            report.attributed++;
            Attr a = attr(n);
            a.dialogue++;
            a.addContext(t);
            pushSpeaker(n);
            if (trace != null) trace.onDialogue(n, t);
            any = true;
        }
        return any;
    }

    private String resolve(String inner, String ctxBefore, String ctxAfter) {
        // 1) 引号后紧跟“我喊/我说/我答”——最强的第一人称说话标记
        if (!povName.isEmpty() && speaksAsPov(ctxAfter)) return povName;

        // 2) 前文显式 cue：苏晴冷笑：“…” 必须优先于引号里的“我”
        String n = nameBeforeLastCue(ctxBefore);
        if (n != null) return n;

        // 2.1) 前文 cue 紧邻的代词：她冷笑道：“…” / 他低声道：“…”
        n = pronounNearCue(ctxBefore, true);
        if (n != null) return n;

        // 2.2) 冒号直引：“苏晴冷笑：”这类动作尾不在 cue 词表里（冷笑/撇嘴/翻白眼…），
        //      冒号前就是说话人，别掉到第 4 步被第一人称 POV 抢走。
        n = nameBeforeQuoteColon(ctxBefore);
        if (n != null) return n;

        // 3) 后文 cue：“……”秦寿说
        n = nameBeforeFirstCue(ctxAfter);
        if (n != null) return n;

        // 3.1) 后文 cue 紧邻的代词：“……”他低声道。
        n = pronounNearCue(ctxAfter, false);
        if (n != null) return n;

        // 4) 引号里的“我”：只有在全书确认第一人称、且上面都没找到说话人时才归 POV
        if (inner.indexOf('我') >= 0 && !povName.isEmpty()) return povName;

        // 5) 跨行叙述：没 cue，但叙述里只出现一个人名（“秦寿把烟按灭。\n‘坐吧。’”）
        n = soleMentionedName(ctxBefore);
        if (n != null) return n;

        // 6) 代词
        n = pronounToName(ctxBefore);
        if (n != null) return n;

        // 7) A-B-A 交替
        return alternation();
    }

    /** 找最右一个“有效 cue”的区间；知道/听说/小说/难道 这类不算。 */
    private static int[] lastCueSpan(String ctx) {
        int bestEnd = -1;
        int bestLen = 0;
        int bestPos = -1;
        java.util.regex.Matcher m = CUE_PATTERN.matcher(ctx);
        int from = 0;
        while (m.find(from)) {
            String cue = m.group();
            if (!cueOk(ctx, m.start(), cue)) {
                from = m.start() + 1;      // 这一处不成立，从下一个字继续找，避免漏掉"说起道"这类重叠写法
                continue;
            }
            if (m.end() > bestEnd || (m.end() == bestEnd && cue.length() > bestLen)) {
                bestEnd = m.end();
                bestLen = cue.length();
                bestPos = m.start();
            }
            from = m.end();
        }
        return bestEnd < 0 ? null : new int[]{bestPos, bestEnd};
    }

    private static boolean cueOk(String ctx, int p, String cue) {
        if (p <= 0) return true;
        char prev = ctx.charAt(p - 1);
        if ("道".equals(cue) && "知味街频难".indexOf(prev) >= 0) return false;
        if ("说".equals(cue) && "听小演解传来所".indexOf(prev) >= 0) return false;
        if ("问".equals(cue) && "学询疑质故反责诘过".indexOf(prev) >= 0) return false;
        if ("叫".equals(cue) && "名大尖嚎".indexOf(prev) >= 0) return false;
        if ("喊".equals(cue) && "叫大呼呐".indexOf(prev) >= 0) return false;
        return true;
    }

    private static boolean speaksAsPov(String ctxAfter) {
        if (ctxAfter == null) return false;
        String h = ctxAfter.trim();
        if (h.length() < 2) return false;
        String head = h.substring(0, Math.min(6, h.length()));
        if (!head.startsWith("我")) {
            // 允许 “，我喊” 这种前导标点
            int i = 0;
            while (i < head.length() && "，,。、！？：:；; ".indexOf(head.charAt(i)) >= 0) i++;
            if (i >= head.length() || head.charAt(i) != '我') return false;
            head = head.substring(i);
        }
        return head.matches("我(?:说|道|喊|问|答|叫|笑道|低声道|嚷|回答|反问).*");
    }

    /**
     * 冒号直引：{@code 苏晴冷笑：“…”}。
     * 冒号紧贴引号时，冒号前那句话的人就是说话人；动作尾（冷笑/撇嘴/挑眉）不必在 cue 词表里。
     * 只在句内找：先认已知人名，再认句首「姓氏 + 1~2 字」的形态人名，都找不到才放弃（不猜）。
     */
    private String nameBeforeQuoteColon(String ctx) {
        if (ctx == null || ctx.isEmpty()) return null;
        String t = ctx.trim();
        if (t.isEmpty()) return null;
        char last = t.charAt(t.length() - 1);
        if (last != '：' && last != ':') return null;
        String body = t.substring(0, t.length() - 1);
        int start = 0;
        for (int i = body.length() - 2; i >= 0; i--) {
            char c = body.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n' || c == '…') {
                start = i + 1;
                break;
            }
        }
        String seg = body.substring(start).trim();
        if (seg.length() < 2) return null;
        String known = nearestKnownName(seg);
        if (known != null) return known;
        for (int len = 3; len >= 2; len--) {
            if (seg.length() < len) continue;
            String cand = seg.substring(0, len);
            if (looksLikeRealName(cand)) return cand;
        }
        return null;
    }

    private String nameBeforeLastCue(String ctx) {
        if (ctx == null || ctx.isEmpty()) return null;
        int[] span = lastCueSpan(ctx);
        if (span == null) return null;
        int cut = span[0];
        String tight = longestNameEndingAt(ctx, cut);
        if (tight != null) return tight;
        int from = Math.max(0, cut - 24);
        // “秦寿把茶杯一放，低声道”——名字离 cue 还有几个字，取最近的人名
        return nearestKnownName(ctx.substring(from, cut));
    }

    private String nameBeforeFirstCue(String ctx) {
        int pos = firstCuePos(ctx);
        if (pos < 0) return null;
        String n = longestNameEndingAt(ctx.substring(0, pos), pos);
        if (n != null) return n;
        // “苏晴冷笑。”——名字和 cue 之间还夹着“冷”，退化成窗口内唯一人名
        return uniqueKnownName(ctx.substring(0, Math.min(pos + 1, ctx.length())));
    }

    private String uniqueKnownName(String window) {
        if (window == null || window.isEmpty()) return null;
        String w = window.length() > 12 ? window.substring(0, 12) : window;
        String hit = null;
        for (String n : knownNames) {
            if (!w.contains(n)) continue;
            if (hit != null && !hit.equals(n)) return null;
            hit = n;
        }
        return hit;
    }

    private static int firstCuePos(String ctx) {
        if (ctx == null || ctx.isEmpty()) return -1;
        int bestPos = Integer.MAX_VALUE;
        java.util.regex.Matcher m = CUE_PATTERN.matcher(ctx);
        int from = 0;
        while (m.find(from)) {
            String cue = m.group();
            if (!cueOk(ctx, m.start(), cue)) {
                from = m.start() + 1;
                continue;
            }
            if (m.start() < bestPos) bestPos = m.start();
            if (bestPos == 0) break;
            from = m.end();
        }
        return bestPos == Integer.MAX_VALUE ? -1 : bestPos;
    }

    /** cue 紧邻的代词（她冷笑道 / 他低声道）→ 按性别挑一个已知角色。 */
    private String pronounNearCue(String ctx, boolean beforeCue) {
        if (ctx == null || ctx.isEmpty()) return null;
        String win;
        if (beforeCue) {
            int[] span = lastCueSpan(ctx);
            if (span == null) return null;
            win = ctx.substring(Math.max(0, span[0] - 6), span[0]);
        } else {
            int pos = firstCuePos(ctx);
            if (pos < 0) return null;
            win = ctx.substring(0, pos);
        }
        return pronounToName(win);
    }

    private String longestNameEndingAt(String s, int pos) {
        if (s == null || pos <= 0) return null;
        int from = Math.max(0, pos - 14);
        String window = s.substring(from, Math.min(s.length(), pos));
        for (int len = 4; len >= 2; len--) {
            if (window.length() < len) continue;
            String cand = window.substring(window.length() - len);
            if (knownNames.contains(cand)) return cand;
        }
        // 未在词典里但形态像人名（“张叔说”）
        for (int len = 3; len >= 2; len--) {
            if (window.length() < len) continue;
            String cand = window.substring(window.length() - len);
            if (looksLikeRealName(cand)) return cand;
        }
        return null;
    }

    private String pronounToName(String ctx) {
        if (ctx == null || ctx.isEmpty()) return null;
        String tail = tail(ctx, 8);
        boolean she = tail.indexOf('她') >= 0;
        boolean he = tail.indexOf('他') >= 0;
        if (!she && !he) return null;
        String best = null;
        int bestScore = -1;
        for (String n : knownNames) {
            Attr a = attrs.get(n);
            int female = a == null ? 0 : a.femaleHits;
            int male = a == null ? 0 : a.maleHits;
            if (she && female <= male) continue;
            if (he && male <= female) continue;
            int score = a == null ? 0 : a.dialogue;
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    /**
     * A-B-A 交替：只在“上一句也是对白、中间旁白没点名、上一句之前还有另一个说话人”时生效。
     * 比“全书前二名”靠谱得多——不会因为主角总出现就把第三个人的台词塞给主角。
     */
    private String alternation() {
        if (lastSpeaker == null || lastSpeaker.isEmpty()) return null;
        if (lastLastSpeaker == null || lastLastSpeaker.isEmpty()) return null;
        if (lastLastSpeaker.equals(lastSpeaker)) return null;
        if (narrationSinceDialogue > 2) return null;
        // 旁白里点了别人的名字，说明换人了，别猜
        if (pendingHasName()) return null;
        Attr prev = attrs.get(lastLastSpeaker);
        if (prev == null || prev.dialogue < 1) return null;
        return lastLastSpeaker;
    }

    private boolean pendingHasName() {
        if (pending.length() == 0) return false;
        String win = pending.length() > 120 ? pending.substring(pending.length() - 120) : pending.toString();
        for (String n : knownNames) {
            if (win.contains(n)) return true;
        }
        return false;
    }

    /** 取窗口里离末尾最近的已知人名；多人并存时返回 null（不猜）。 */
    private String nearestKnownName(String window) {
        if (window == null || window.isEmpty()) return null;
        String best = null;
        int bestPos = -1;
        for (String n : knownNames) {
            int p = window.lastIndexOf(n);
            if (p > bestPos) {
                bestPos = p;
                best = n;
            } else if (p == bestPos && p >= 0 && n.length() > (best == null ? 0 : best.length())) {
                best = n;
            }
        }
        return best;
    }

    /**
     * 只看叙述窗口的“最后一句”：只提到一个人名时才返回它。
     * 不能看整段——第一人称书里前面几句提到过主角，会把别人说的对白也吸过去。
     */
    private String soleMentionedName(String window) {
        if (window == null || window.isEmpty()) return null;
        String last = window.trim();
        // 去掉结尾标点后，再往前找上一个句末标点，取最后一句
        int end = last.length();
        while (end > 0 && "。！？…\n".indexOf(last.charAt(end - 1)) >= 0) end--;
        int start = 0;
        for (int i = end - 1; i >= 0; i--) {
            char c = last.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '…' || c == '\n') {
                start = i + 1;
                break;
            }
        }
        last = last.substring(start, end).trim();
        if (last.length() < 2) return null;
        Set<String> found = new LinkedHashSet<>();
        for (String n : knownNames) {
            if (last.contains(n)) found.add(n);
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private void pushSpeaker(String who) {
        if (who == null || who.isEmpty()) return;
        if (!who.equals(lastSpeaker)) {
            lastLastSpeaker = lastSpeaker;
            lastSpeaker = who;
        }
    }

    private void countMentions(String t) {
        if (mentionPattern == null) return;
        String noQuote = stripQuotes(t);
        Matcher m = mentionPattern.matcher(noQuote);
        Set<String> hit = new HashSet<>();
        while (m.find()) hit.add(m.group());
        for (String n : hit) attr(n).mentions++;
    }

    private Attr attr(String name) {
        Attr a = attrs.get(name);
        if (a == null) {
            a = new Attr();
            a.name = name;
            attrs.put(name, a);
        }
        return a;
    }

    // ---------------------------------------------------------------- 工具

    private List<int[]> quoteSpans(String t) {
        List<int[]> out = new ArrayList<>();
        int i = 0;
        while (i < t.length()) {
            int open = -1;
            char oc = 0;
            for (int k = 0; k < OPEN_QUOTES.length; k++) {
                if (t.charAt(i) == OPEN_QUOTES[k]) {
                    open = i;
                    oc = OPEN_QUOTES[k];
                    break;
                }
            }
            if (open < 0) {
                i++;
                continue;
            }
            char cc = CLOSE_QUOTES[indexOfOpen(oc)];
            int close = t.indexOf(cc, open + 1);
            if (close < 0) {
                out.add(new int[]{open + 1, t.length()});
                break;
            }
            out.add(new int[]{open + 1, close});
            i = close + 1;
        }
        return out;
    }

    private static int indexOfOpen(char c) {
        for (int i = 0; i < OPEN_QUOTES.length; i++) {
            if (OPEN_QUOTES[i] == c) return i;
        }
        return 0;
    }

    private static String stripQuotes(String t) {
        StringBuilder sb = new StringBuilder(t.length());
        int i = 0;
        while (i < t.length()) {
            int k = -1;
            for (int j = 0; j < OPEN_QUOTES.length; j++) {
                if (t.charAt(i) == OPEN_QUOTES[j]) {
                    k = j;
                    break;
                }
            }
            if (k < 0) {
                sb.append(t.charAt(i));
                i++;
                continue;
            }
            char cc = CLOSE_QUOTES[k];
            int close = t.indexOf(cc, i + 1);
            i = (close < 0) ? t.length() : close + 1;
        }
        return sb.toString();
    }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    private static String head(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** “苏晴冷笑：”“贾蓉冷笑道：”里的说话动作不是人名，得削掉再判。 */
    private static final String[] NAME_SUFFIXES = {
            "冷笑", "苦笑", "讥笑", "嗤笑", "哼笑", "笑道", "笑着", "笑问",
            "冷声", "低声", "轻声", "大声", "高声", "沉声", "柔声", "厉声",
            "开口", "回答", "反问", "接着", "续道", "又说", "忙问",
            "说", "道", "问", "答", "喊", "叫", "嚷", "笑"
    };

    /** 只留冒号/引号之前的叙述部分。 */
    private static String narrationOnly(String t) {
        int cut = t.length();
        for (char c : new char[]{'：', ':', '“', '「', '『', '"', '＂'}) {
            int p = t.indexOf(c);
            if (p >= 0 && p < cut) cut = p;
        }
        return t.substring(0, cut);
    }

    private static String stripNameSuffix(String s) {
        String n = s;
        boolean changed = true;
        while (changed) {
            changed = false;
            if (n.length() <= 2) break;
            for (String suf : NAME_SUFFIXES) {
                if (n.endsWith(suf) && n.length() - suf.length() >= 2) {
                    n = n.substring(0, n.length() - suf.length());
                    changed = true;
                    break;
                }
            }
        }
        return n;
    }

    private static String stripColonNoise(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        String[] prefixes = {"听到", "听见", "看到", "看见", "却是", "只是", "正是", "对着"};
        for (String p : prefixes) {
            if (s.startsWith(p) && s.length() - p.length() >= 2) s = s.substring(p.length());
        }
        while (s.length() > 2 && "对向让被把和与见听看".indexOf(s.charAt(0)) >= 0) {
            s = s.substring(1);
        }
        while (s.length() >= 3 && "当而可但却于因跟替给为再又则也还便就".indexOf(s.charAt(0)) >= 0
                && SURNAME_CHARS.indexOf(s.charAt(1)) >= 0) {
            s = s.substring(1);
        }
        return stripNameSuffix(s);
    }

    private static boolean isLikelyName(String s) {
        if (s == null) return false;
        String n = s.trim();
        if (n.length() < 2 || n.length() > 4) return false;
        if (NON_NAMES.contains(n) || HEADER_BLACKLIST.contains(n)) return false;
        if (NAME_TAIL_REJECT.contains(n)) return false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c < 0x4E00 || c > 0x9FFF) return false;
        }
        if (n.endsWith("的") || n.endsWith("了") || n.endsWith("着") || n.endsWith("过")
                || n.endsWith("地") || n.contains("着")) return false;
        char cl = n.charAt(n.length() - 1);
        if ("里外上下中前后边间处口询疑故歹".indexOf(cl) >= 0) return false;
        if (n.length() >= 3 && "知来所大".indexOf(cl) >= 0) return false;
        char c0 = n.charAt(0);
        if (c0 == '我' || c0 == '你' || c0 == '他' || c0 == '她' || c0 == '咱' || c0 == '俺') return false;
        if (n.length() >= 3 && "当而可在".indexOf(c0) >= 0) return false;
        if (n.contains("不") || n.contains("没") || n.contains("也") || n.contains("只")
                || n.contains("很") || n.contains("太") || n.contains("都") || n.contains("更")
                || n.contains("最") || n.contains("竟") || n.contains("然")) return false;
        if (n.contains("是")) return false;
        if (n.length() >= 2 && (n.startsWith("一") || n.startsWith("两") || n.startsWith("三")
                || n.startsWith("四") || n.startsWith("五") || n.startsWith("六")
                || n.startsWith("七") || n.startsWith("八") || n.startsWith("九")
                || n.startsWith("十") || n.startsWith("几") || n.startsWith("每")
                || n.startsWith("就") || n.startsWith("还") || n.startsWith("又")
                || n.startsWith("再") || n.startsWith("刚"))) return false;
        if (n.length() == 3 && (n.charAt(0) == n.charAt(1) || n.charAt(1) == n.charAt(2))
                && ("点摇摆眨皱撇冷轻低快慢看想听笑说问".indexOf(n.charAt(0)) >= 0
                    || n.endsWith("头") || n.endsWith("手") || n.endsWith("眼") || n.endsWith("眉"))) return false;
        if (n.endsWith("个") || n.endsWith("气") || n.endsWith("次") || n.endsWith("回")
                || n.endsWith("声") || n.endsWith("句") || n.endsWith("下") || n.endsWith("阵")) return false;
        return true;
    }

    /**
     * "形态像人名"：不能拿 knownNames 来判，否则这个函数永远等于"已知"，下面 longestNameEndingAt 的
     * 兜底分支就成了死代码——只出现一次的新配角（苏晴）永远认不出来，台词会被第 4 步的第一人称 POV 抢走。
     * 规则改成：形态合法 + 以常见姓氏开头 + 末字不是动作/方位/副词。
     */
    private boolean looksLikeRealName(String s) {
        if (!isLikelyName(s)) return false;
        if (knownNames.contains(s)) return true;
        if (s == null || s.length() < 2) return false;
        if (SURNAME_CHARS.indexOf(s.charAt(0)) < 0) return false;
        return NAME_TAIL_BAD.indexOf(s.charAt(s.length() - 1)) < 0;
    }
}
