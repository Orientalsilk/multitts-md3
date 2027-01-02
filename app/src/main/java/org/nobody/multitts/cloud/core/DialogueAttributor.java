package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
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
public class DialogueAttributor {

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
            for (String c : RoleCueVocabulary.FEMALE_CUES) if (cueLine.contains(c)) femaleHits++;
            for (String c : RoleCueVocabulary.MALE_CUES) if (cueLine.contains(c)) maleHits++;
            for (String c : RoleCueVocabulary.CHILD_CUES) if (cueLine.contains(c)) childHits += 2;
            for (String c : RoleCueVocabulary.TEEN_CUES) if (cueLine.contains(c)) teenHits += 2;
            for (String c : RoleCueVocabulary.MIDDLE_CUES) if (cueLine.contains(c)) middleHits += 2;
            for (String c : RoleCueVocabulary.ELDER_CUES) if (cueLine.contains(c)) elderHits += 2;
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
            if (isLikelyName(n) && !org.nobody.multitts.cloud.core.DialogueNamePolicy.isHeaderBlacklisted(n)) {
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
            if (org.nobody.multitts.cloud.core.DialogueNamePolicy.isHeaderBlacklisted(n)) continue;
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
        return org.nobody.multitts.cloud.core.DialogueTextPolicy.stripQuotes(t);
    }

    private static String tail(String s, int n) {
        return org.nobody.multitts.cloud.core.DialogueTextPolicy.tail(s, n);
    }

    private static String head(String s, int n) {
        return org.nobody.multitts.cloud.core.DialogueTextPolicy.head(s, n);
    }

    /** 只留冒号/引号之前的叙述部分。 */
    private static String narrationOnly(String t) {
        return org.nobody.multitts.cloud.core.DialogueTextPolicy.narrationOnly(t);
    }

    private static String stripNameSuffix(String s) {
        return org.nobody.multitts.cloud.core.DialogueTextPolicy.stripNameSuffix(s);
    }

    private static String stripColonNoise(String raw) {
        return org.nobody.multitts.cloud.core.DialogueNamePolicy.stripColonNoise(raw);
    }

    private static boolean isLikelyName(String s) {
        return org.nobody.multitts.cloud.core.DialogueNamePolicy.isLikelyName(s);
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
        if (org.nobody.multitts.cloud.core.DialogueNamePolicy.SURNAME_CHARS.indexOf(s.charAt(0)) < 0) return false;
        return NAME_TAIL_BAD.indexOf(s.charAt(s.length() - 1)) < 0;
    }
}
