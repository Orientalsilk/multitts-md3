package org.nobody.multitts.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * fix108：AI 锚点整窗角色归属引擎（借鉴 Legado 的思路，但独立实现，不依赖阅读器源码）。
 *
 * 核心约定：
 * 1. 规则先行：已知角色的明确“说道/问道/答道”线索、以及“所谓「XX」二字”这类强调引用直接归旁白，不消耗 AI。
 * 2. AI 只处理不确定的引号台词：每句台词开引号后插 ⟦序号⟧，模型只返回这些序号对应的说话人。
 * 3. 整窗不切句：默认 9000 字/窗、每窗最多 120 个锚点；每窗带前情、后续上下文、上一窗说话人、角色表与书级别名记忆。
 * 4. 可续跑、可只重试失败窗：每个窗完成即持久化；调用失败只记该窗，不影响其他窗；续跑跳过已完成窗。
 * 5. 保守优先：模型没给、给了占位名（我/你/旁白/不确定等）或越界序号一律忽略，交给播放期默认音色，不做本地乱猜。
 */
public final class AnchorCastEngine {

    public static final int WINDOW_CHARS = 9000;
    public static final int MAX_ANCHORS_PER_WINDOW = 120;
    public static final int CONTEXT_CHARS = 320;
    public static final int MAX_PROMPT_ROLES = 160;

    public interface LlmClient {
        String complete(String systemPrompt, String userPrompt) throws Exception;
    }

    public interface Store {
        void save(Job job);
    }

    public interface Listener {
        void onProgress(int done, int total, String message);
        void onFinished(Job job);
        void onError(String message);
        default boolean isCancelled() { return false; }
    }

    public static final class Anchor {
        public final int id;          // 全书从 1 开始的引号序号，跨窗稳定
        public final int start;       // 开引号在原文中的位置
        public final int end;         // 闭引号之后的位置
        public final String quote;    // 引号内文本（不含引号）
        public final String cueBefore;
        public final String cueAfter;
        public String ruleRole = "";  // 规则直接判定出的角色，空表示留给 AI

        Anchor(int id, int start, int end, String quote, String cueBefore, String cueAfter) {
            this.id = id;
            this.start = start;
            this.end = end;
            this.quote = quote == null ? "" : quote;
            this.cueBefore = cueBefore == null ? "" : cueBefore;
            this.cueAfter = cueAfter == null ? "" : cueAfter;
        }
    }

    public static final class Window {
        public final int index;
        public final int start;
        public final int end;
        public final List<Anchor> anchors;
        public final String excerpt;
        public final String contextBefore;
        public final String contextAfter;

        Window(int index, int start, int end, List<Anchor> anchors,
               String excerpt, String contextBefore, String contextAfter) {
            this.index = index;
            this.start = start;
            this.end = end;
            this.anchors = anchors;
            this.excerpt = excerpt;
            this.contextBefore = contextBefore;
            this.contextAfter = contextAfter;
        }
    }

    /** 可 JSON 持久化的任务状态。 */
    public static final class Job {
        public String book = "";
        public String fingerprint = "";
        public int sourceChars = 0;
        public int totalWindows = 0;
        public long updatedAt = 0L;
        public boolean applied = false;
        public int appliedCount = 0;
        public final Map<Integer, String> anchorRoles = new LinkedHashMap<>();
        public final Set<Integer> completedWindows = new LinkedHashSet<>();
        public final Set<Integer> failedWindows = new LinkedHashSet<>();
        public final Map<Integer, String> errors = new LinkedHashMap<>();
        public final Map<String, String> aliases = new LinkedHashMap<>();
        public final List<String> notes = new ArrayList<>();
        public final Map<String, Integer> roleCounts = new LinkedHashMap<>();
        public final Map<String, String> samples = new LinkedHashMap<>();

        public boolean isComplete() {
            return totalWindows > 0 && completedWindows.size() >= totalWindows && failedWindows.isEmpty();
        }

        public int assignedAnchors() {
            return anchorRoles.size();
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("book", book);
                o.put("fingerprint", fingerprint);
                o.put("sourceChars", sourceChars);
                o.put("totalWindows", totalWindows);
                o.put("updatedAt", updatedAt);
                o.put("applied", applied);
                o.put("appliedCount", appliedCount);
                JSONObject ar = new JSONObject();
                for (Map.Entry<Integer, String> e : anchorRoles.entrySet()) ar.put(String.valueOf(e.getKey()), e.getValue());
                o.put("anchorRoles", ar);
                o.put("completedWindows", intArray(completedWindows));
                o.put("failedWindows", intArray(failedWindows));
                JSONObject er = new JSONObject();
                for (Map.Entry<Integer, String> e : errors.entrySet()) er.put(String.valueOf(e.getKey()), e.getValue());
                o.put("errors", er);
                JSONObject al = new JSONObject();
                for (Map.Entry<String, String> e : aliases.entrySet()) al.put(e.getKey(), e.getValue());
                o.put("aliases", al);
                o.put("notes", new JSONArray(notes));
                JSONObject rc = new JSONObject();
                for (Map.Entry<String, Integer> e : roleCounts.entrySet()) rc.put(e.getKey(), e.getValue());
                o.put("roleCounts", rc);
                JSONObject sp = new JSONObject();
                for (Map.Entry<String, String> e : samples.entrySet()) sp.put(e.getKey(), e.getValue());
                o.put("samples", sp);
            } catch (Throwable ignored) {}
            return o;
        }

        public static Job fromJson(JSONObject o) {
            Job j = new Job();
            if (o == null) return j;
            j.book = o.optString("book", "");
            j.fingerprint = o.optString("fingerprint", "");
            j.sourceChars = o.optInt("sourceChars", 0);
            j.totalWindows = o.optInt("totalWindows", 0);
            j.updatedAt = o.optLong("updatedAt", 0L);
            j.applied = o.optBoolean("applied", false);
            j.appliedCount = o.optInt("appliedCount", 0);
            JSONObject ar = o.optJSONObject("anchorRoles");
            if (ar != null) {
                java.util.Iterator<String> it = ar.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    try { j.anchorRoles.put(Integer.parseInt(k), ar.optString(k, "")); } catch (Throwable ignored) {}
                }
            }
            JSONArray cw = o.optJSONArray("completedWindows");
            if (cw != null) for (int i = 0; i < cw.length(); i++) j.completedWindows.add(cw.optInt(i));
            JSONArray fw = o.optJSONArray("failedWindows");
            if (fw != null) for (int i = 0; i < fw.length(); i++) j.failedWindows.add(fw.optInt(i));
            JSONObject er = o.optJSONObject("errors");
            if (er != null) {
                java.util.Iterator<String> it = er.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    try { j.errors.put(Integer.parseInt(k), er.optString(k, "")); } catch (Throwable ignored) {}
                }
            }
            JSONObject al = o.optJSONObject("aliases");
            if (al != null) {
                java.util.Iterator<String> it = al.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = al.optString(k, "");
                    if (!k.isEmpty() && !v.isEmpty()) j.aliases.put(k, v);
                }
            }
            JSONArray nt = o.optJSONArray("notes");
            if (nt != null) for (int i = 0; i < nt.length(); i++) {
                String n = nt.optString(i, "");
                if (!n.isEmpty()) j.notes.add(n);
            }
            JSONObject rc = o.optJSONObject("roleCounts");
            if (rc != null) {
                java.util.Iterator<String> it = rc.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    j.roleCounts.put(k, rc.optInt(k, 0));
                }
            }
            JSONObject sp = o.optJSONObject("samples");
            if (sp != null) {
                java.util.Iterator<String> it = sp.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    j.samples.put(k, sp.optString(k, ""));
                }
            }
            return j;
        }

        private static JSONArray intArray(Set<Integer> set) {
            JSONArray a = new JSONArray();
            List<Integer> sorted = new ArrayList<>(set);
            Collections.sort(sorted);
            for (Integer v : sorted) a.put(v);
            return a;
        }
    }

    private static final Pattern QUOTE_PATTERN = Pattern.compile("[“「]([^”」\\n]{1,600})[”」]");
    private static final Pattern SENTENCE_BREAK = Pattern.compile("[。！？!?；;\\n]");
    private static final Set<String> PLACEHOLDER_NAMES = new LinkedHashSet<>(Arrays.asList(
            "我", "你", "您", "他", "她", "它", "我们", "你们", "他们", "她们",
            "未知", "不确定", "不知道", "旁白", "叙述者", "叙述", "作者", "读者",
            "某人", "这个人", "那个人", "对方", "说话人", "角色", "人物", "谁",
            "null", "none", "unknown", "narrator", "?", "？", "？？", "……", "…"
    ));
    private static final Set<String> OBJECT_MARKERS = new LinkedHashSet<>(Arrays.asList(
            "向", "对", "冲", "着", "给", "跟", "同", "与", "和", "问", "请", "叫", "让",
            "被", "把", "将", "替", "从", "找", "看", "盯", "望", "拉", "扶", "抱", "拍", "朝", "为"
    ));
    private static final String SPEECH_VERBS =
            "说道|说|道|问道|问|答道|答|回答|喊道|喊|叫道|叫|喝道|喝|笑道|笑|怒道|怒|骂道|骂|叹道|叹|"
                    + "低声道|低声|沉声道|沉声|轻声道|轻声|冷冷道|冷冷|冷声道|冷声|开口道|开口|"
                    + "喃喃道|喃喃|嘟囔|嘀咕|自言自语|惊呼|大吼|咆哮|反问|追问|接口|接过话|附和|补充";
    private static final Pattern EMPHASIS_AFTER = Pattern.compile("^[，,。；;\\s]*(?:二字|两个字|四个字|几个字|这个词|这句话|这几个字|这番话|这个词儿)");
    /** perf177：角色名规范化常被每句调用，预编译书名前缀、引号与空白正则。 */
    private static final Pattern BOOK_PREFIX_STRIP = Pattern.compile("^[《【\\[][^》】\\]]{0,60}[》】\\]]\\s*[+＋]\\s*");
    private static final Pattern EDGE_QUOTES = Pattern.compile("^[\"'“”‘’「」]+|[\"'“”‘’「」]+$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            return null;
        }
    });

    private AnchorCastEngine() {}

    public static String fingerprint(String text) {
        String s = text == null ? "" : text;
        try {
            MessageDigest md = SHA256.get();
            if (md == null) md = MessageDigest.getInstance("SHA-256");
            md.reset();
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            int n = Math.min(12, d.length);
            char[] out = new char[n * 2];
            for (int i = 0; i < n; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = HEX_DIGITS[v >>> 4];
                out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return s.length() + "-" + new String(out);
        } catch (Throwable t) {
            return s.length() + "-" + Integer.toHexString(s.hashCode());
        }
    }

    /** 解析全文为带稳定序号的引号锚点窗。纯文本、确定性，续跑/重试时重建结果完全一致。 */
    public static List<Window> buildWindows(String text) {
        List<Window> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        List<Anchor> anchors = new ArrayList<>();
        Matcher m = QUOTE_PATTERN.matcher(text);
        int idx = 0;
        while (m.find()) {
            idx++;
            String quote = m.group(1) == null ? "" : m.group(1).trim();
            if (quote.isEmpty()) {
                // 空引号仍保留序号语义？不保留：空引号不产生锚点，之后序号从下一句算
                idx--;
                continue;
            }
            String before = text.substring(Math.max(0, m.start() - 100), m.start());
            int b = lastBreak(before);
            String cueBefore = before.substring(b).trim();
            if (cueBefore.length() > 80) cueBefore = cueBefore.substring(cueBefore.length() - 80);
            String after = text.substring(m.end(), Math.min(text.length(), m.end() + 100));
            int e = firstBreak(after);
            String cueAfter = after.substring(0, e).trim();
            if (cueAfter.length() > 80) cueAfter = cueAfter.substring(0, 80);
            anchors.add(new Anchor(idx, m.start(), m.end(), quote, cueBefore, cueAfter));
        }
        if (anchors.isEmpty()) return out;

        int pos = 0;
        int i = 0;
        int windowIndex = 0;
        while (i < anchors.size()) {
            List<Anchor> group = new ArrayList<>();
            int windowStart = pos;
            int lastEnd = windowStart;
            while (i < anchors.size()) {
                Anchor a = anchors.get(i);
                boolean full = !group.isEmpty()
                        && (a.end - windowStart > WINDOW_CHARS || group.size() >= MAX_ANCHORS_PER_WINDOW);
                if (full) break;
                if (group.isEmpty() && a.end - windowStart > WINDOW_CHARS) {
                    // 第一句台词前有超长旁白时，别把整段旁白都塞进同一窗；截到台词前 600 字，剩余作前情
                    windowStart = Math.max(windowStart, a.start - 600);
                }
                group.add(a);
                lastEnd = a.end;
                i++;
            }
            int end = lastEnd;
            if (i < anchors.size()) {
                // 把本窗末尾的叙述带进来一点，但不越过下一句台词，避免下一窗开头只剩台词没有主语
                int limit = Math.min(anchors.get(i).start, text.length());
                end = Math.min(limit, extendToSentenceEnd(text, end, 180));
                if (end <= lastEnd) end = lastEnd;
            } else {
                end = text.length();
            }
            if (end < windowStart) end = Math.min(text.length(), windowStart);
            String excerpt = buildExcerpt(text, windowStart, end, group);
            String ctxBefore = windowStart <= 0 ? "" : text.substring(Math.max(0, windowStart - CONTEXT_CHARS), windowStart).trim();
            String ctxAfter = end >= text.length() ? "" : text.substring(end, Math.min(text.length(), end + CONTEXT_CHARS)).trim();
            out.add(new Window(windowIndex, windowStart, end, group, excerpt, ctxBefore, ctxAfter));
            pos = end;
            windowIndex++;
            if (out.size() >= 2000) break; // 极端超长文本保护，正常小说远达不到
        }
        return out;
    }

    private static int lastBreak(String s) {
        int best = 0;
        Matcher m = SENTENCE_BREAK.matcher(s);
        while (m.find()) best = m.end();
        return best;
    }

    private static int firstBreak(String s) {
        Matcher m = SENTENCE_BREAK.matcher(s);
        if (m.find()) return m.end();
        return s.length();
    }

    private static int extendToSentenceEnd(String text, int from, int maxExtra) {
        int limit = Math.min(text.length(), from + maxExtra);
        for (int i = from; i < limit; i++) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n') return i + 1;
        }
        return limit;
    }

    private static String buildExcerpt(String text, int start, int end, List<Anchor> anchors) {
        StringBuilder sb = new StringBuilder();
        int cursor = start;
        for (Anchor a : anchors) {
            if (a.start < cursor || a.end > end) continue;
            sb.append(text, cursor, a.start + 1); // 包含开引号
            sb.append('⟦').append(a.id).append('⟧');
            sb.append(text, a.start + 1, a.end);
            cursor = a.end;
        }
        sb.append(text, cursor, end);
        return sb.toString();
    }

    /** 在调用 AI 前用确定性规则先处理明确线索；返回本窗还需 AI 的锚点序号。 */
    public static List<Integer> prepareRules(Job job, Window window, List<String> knownRoles) {
        Map<String, String> alias = job.aliases;
        Set<String> names = new LinkedHashSet<>();
        if (knownRoles != null) for (String r : knownRoles) addNameAndAliases(names, r, alias);
        for (String r : job.roleCounts.keySet()) addNameAndAliases(names, r, alias);
        for (String a : alias.keySet()) if (!a.trim().isEmpty()) names.add(a.trim());
        List<String> sortedNames = new ArrayList<>(names);
        Collections.sort(sortedNames, (a, b) -> Integer.compare(b.length(), a.length()));

        List<Integer> pending = new ArrayList<>();
        for (Anchor a : window.anchors) {
            if (job.anchorRoles.containsKey(a.id)) continue;
            if (a.ruleRole == null || a.ruleRole.isEmpty()) {
                String r = ruleAssign(a, sortedNames, alias);
                if (!r.isEmpty()) a.ruleRole = r;
            }
            if (!a.ruleRole.isEmpty()) {
                job.anchorRoles.put(a.id, a.ruleRole);
            } else {
                pending.add(a.id);
            }
        }
        return pending;
    }

    private static void addNameAndAliases(Set<String> out, String canonical, Map<String, String> alias) {
        String c = canonicalName(canonical, alias);
        if (isPlaceholder(c)) return;
        if (c.length() >= 2) out.add(c);
        for (Map.Entry<String, String> e : alias.entrySet()) {
            if (c.equals(canonicalName(e.getValue(), alias))) {
                String al = e.getKey() == null ? "" : e.getKey().trim();
                if (al.length() >= 2 && !isPlaceholder(al)) out.add(al);
            }
        }
    }

    static String ruleAssign(Anchor a, List<String> knownNames, Map<String, String> aliases) {
        if (a == null) return "";
        if (EMPHASIS_AFTER.matcher(a.cueAfter).find()) return "旁白";
        String before = a.cueBefore == null ? "" : a.cueBefore;
        String after = a.cueAfter == null ? "" : a.cueAfter;
        for (String name : knownNames) {
            if (name == null || name.length() < 2) continue;
            String q = Pattern.quote(name);
            // 1) 前置叙述：钱老爷子沉声说道 / 钱羽馨：...（排除“对钱羽馨说道”这种受话人）
            Matcher mb = Pattern.compile(q + "(?:[^，。！？；\\n]{0,5}?)(?:" + SPEECH_VERBS + "|[:：])").matcher(before);
            while (mb.find()) {
                int at = mb.start();
                if (!isObjectPosition(before, at)) {
                    return canonicalName(name, aliases);
                }
            }
            // 2) 后置叙述：“……”钱羽馨说道。
            Matcher ma = Pattern.compile("^[\\s，,。；;]*" + q + "(?:[^，。！？；\\n]{0,4}?)(?:" + SPEECH_VERBS + "|[：:])").matcher(after);
            if (ma.find()) {
                return canonicalName(name, aliases);
            }
        }
        return "";
    }

    private static boolean isObjectPosition(String before, int nameStart) {
        int i = nameStart - 1;
        while (i >= 0 && Character.isWhitespace(before.charAt(i))) i--;
        if (i < 0) return false;
        String ch = String.valueOf(before.charAt(i));
        return OBJECT_MARKERS.contains(ch);
    }

    public static String canonicalName(String raw, Map<String, String> aliases) {
        String n = normalizeRoleName(raw);
        if (n.isEmpty() || isPlaceholder(n)) return "";
        if (aliases == null || aliases.isEmpty()) return n;
        Set<String> seen = new LinkedHashSet<>();
        String cur = n;
        while (seen.add(cur)) {
            String next = aliases.get(cur);
            if (next == null) next = aliases.get("__book__|" + cur);
            if (next == null || next.trim().isEmpty()) break;
            String nn = normalizeRoleName(next);
            if (nn.isEmpty() || isPlaceholder(nn) || seen.contains(nn)) break;
            cur = nn;
        }
        return cur;
    }

    public static String normalizeRoleName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = BOOK_PREFIX_STRIP.matcher(s).replaceFirst("");
        int p = Math.max(s.lastIndexOf('+'), s.lastIndexOf('＋'));
        if (p > 0 && p < s.length() - 1) {
            String tail = s.substring(p + 1).trim();
            if (!tail.isEmpty()) s = tail;
        }
        s = EDGE_QUOTES.matcher(s).replaceAll("").trim();
        s = WHITESPACE.matcher(s).replaceAll("");
        if (s.length() > 16) s = s.substring(0, 16);
        return s;
    }

    public static boolean isPlaceholder(String name) {
        if (name == null) return true;
        String n = name.trim();
        if (n.isEmpty()) return true;
        if (PLACEHOLDER_NAMES.contains(n) || PLACEHOLDER_NAMES.contains(n.toLowerCase(Locale.ROOT))) return true;
        return n.startsWith("对话") || n.startsWith("第一人称") || n.contains("未知") || n.contains("不确定");
    }

    public static String systemPrompt() {
        return "你是中文小说多角色配音的「角色归属」引擎。你的唯一任务是判断每句引号台词是谁说的。\n"
                + "必须遵守：\n"
                + "1. 叙述行为是首要证据：谁在说话、哭笑、停顿、动作，比称呼和代词更可靠。\n"
                + "2. 连续两句引号大多不是同一个人，通常是对话交替；不要因为相邻就默认同一人。\n"
                + "3. 台词里出现的名字多半是受话人，不是说话人。\n"
                + "4. 第一人称「我」是说话人；不要用「我/你/他/她/大家」当角色名。\n"
                + "5. 已有角色和别名优先沿用主名；称谓（爹/娘/师父/陛下）先按已有角色匹配，不能直接当新名字。\n"
                + "6. 无名的次要角色用叙述给出的稳定身份称谓（如：掌柜、侍卫甲），全书统一，别安到主角头上。\n"
                + "7. 人群齐声（众人、百姓、士兵们）按身份群体建档。\n"
                + "8. 短句、语气词、惊呼、非语言声响也是台词，照常分配；章末悬念可结合下一窗开头追认。\n"
                + "9. 拿不准就留空或给最可能者，允许漏分，绝不允许硬凑一个不相关的人。\n"
                + "10. 只输出 JSON，不要 Markdown，不要解释。格式：\n"
                + "{\"assignments\":[{\"i\":12,\"name\":\"角色名\"}],\"memory\":{\"aliases\":{\"小名\":\"主名\"},\"notes\":[\"本书稳定信息\"]}}";
    }

    public static String userPrompt(Job job, Window w, List<Integer> pendingIds, List<String> knownRoles) {
        StringBuilder sb = new StringBuilder();
        sb.append("【本书】").append(job.book == null ? "" : job.book).append("\n");
        if (knownRoles != null && !knownRoles.isEmpty()) {
            sb.append("【已有角色】");
            int start = Math.max(0, knownRoles.size() - MAX_PROMPT_ROLES);
            for (int i = start; i < knownRoles.size(); i++) {
                if (i > start) sb.append("、");
                sb.append(knownRoles.get(i));
            }
            sb.append("\n");
        }
        if (!job.aliases.isEmpty()) {
            sb.append("【书级别名记忆】");
            int c = 0;
            for (Map.Entry<String, String> e : job.aliases.entrySet()) {
                if (c >= 60) break;
                if (c > 0) sb.append("；");
                sb.append(e.getKey()).append("→").append(e.getValue());
                c++;
            }
            sb.append("\n");
        }
        if (!job.notes.isEmpty()) {
            sb.append("【本书稳定信息】");
            int from = Math.max(0, job.notes.size() - 8);
            for (int i = from; i < job.notes.size(); i++) sb.append("· ").append(job.notes.get(i)).append(" ");
            sb.append("\n");
        }
        List<String> prev = recentSpeakers(job, w.index, 12);
        if (!prev.isEmpty()) {
            sb.append("【上一窗末尾说话人】");
            for (int i = 0; i < prev.size(); i++) {
                if (i > 0) sb.append(" / ");
                sb.append(prev.get(i));
            }
            sb.append("\n");
        }
        if (w.contextBefore != null && !w.contextBefore.isEmpty()) {
            sb.append(w.index == 0 ? "【开场前文】" : "【紧邻前文】").append(w.contextBefore).append("\n");
        }
        sb.append("【正文窗口（⟦序号⟧ 是待判断台词的锚点）】\n").append(w.excerpt).append("\n");
        if (w.contextAfter != null && !w.contextAfter.isEmpty()) {
            sb.append("【下一窗开头（可用于追认章末悬念）】").append(w.contextAfter).append("\n");
        }
        sb.append("【本窗只需判断这些锚点】");
        for (int i = 0; i < pendingIds.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(pendingIds.get(i));
        }
        sb.append("\n只返回这些序号；不要改旁白，不要输出未列出的序号。若产生新的别名/稳定人物关系，可写入 memory。");
        return sb.toString();
    }

    private static List<String> recentSpeakers(Job job, int windowIndex, int limit) {
        List<String> all = new ArrayList<>();
        try {
            List<Integer> keys = new ArrayList<>(job.anchorRoles.keySet());
            Collections.sort(keys);
            for (Integer k : keys) {
                String r = job.anchorRoles.get(k);
                if (!r.isEmpty() && !"旁白".equals(r)) all.add(r);
            }
        } catch (Throwable ignored) {}
        int from = Math.max(0, all.size() - limit);
        return new ArrayList<>(all.subList(from, all.size()));
    }

    /** 解析并应用模型返回；返回本窗接受的分配数量。 */
    public static int parseAndApply(Job job, Window w, List<Integer> pendingIds, String raw) {
        if (raw == null || raw.trim().isEmpty()) throw new IllegalArgumentException("AI 返回为空");
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceFirst("^```[a-zA-Z]*\\s*", "");
            int end = cleaned.lastIndexOf("```");
            if (end >= 0) cleaned = cleaned.substring(0, end).trim();
        }
        int l = cleaned.indexOf('{');
        int r = cleaned.lastIndexOf('}');
        if (l < 0 || r <= l) throw new IllegalArgumentException("AI 返回不是 JSON");
        JSONObject root;
        try {
            root = new JSONObject(cleaned.substring(l, r + 1));
        } catch (Throwable t) {
            throw new IllegalArgumentException("AI JSON 解析失败");
        }
        JSONObject mem = root.optJSONObject("memory");
        if (mem != null) {
            JSONObject al = mem.optJSONObject("aliases");
            if (al != null) {
                java.util.Iterator<String> it = al.keys();
                while (it.hasNext()) {
                    String alias = it.next();
                    String main = al.optString(alias, "");
                    mergeAlias(job, alias, main);
                }
            }
            JSONArray notes = mem.optJSONArray("notes");
            if (notes != null) {
                for (int i = 0; i < notes.length(); i++) {
                    String n = notes.optString(i, "").trim();
                    if (n.length() >= 2 && n.length() <= 120 && !job.notes.contains(n)) {
                        job.notes.add(n);
                    }
                }
                while (job.notes.size() > 24) job.notes.remove(0);
            }
        }
        JSONArray arr = root.optJSONArray("assignments");
        if (arr == null) throw new IllegalArgumentException("AI 返回缺少 assignments");
        Set<Integer> allowed = new LinkedHashSet<>(pendingIds);
        int accepted = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            int id = o.optInt("i", o.optInt("id", -1));
            if (id < 0 || !allowed.contains(id)) continue;
            String rawName = o.optString("name", o.optString("role", ""));
            String canonical = canonicalName(rawName, job.aliases);
            if (canonical.isEmpty() || isPlaceholder(canonical) || canonical.length() > 16) continue;
            job.anchorRoles.put(id, canonical);
            accepted++;
        }
        return accepted;
    }

    static void mergeAlias(Job job, String rawAlias, String rawMain) {
        String alias = normalizeRoleName(rawAlias);
        String main = canonicalName(rawMain, job.aliases);
        if (alias.isEmpty() || main.isEmpty() || isPlaceholder(alias) || isPlaceholder(main)) return;
        if (alias.equals(main) || alias.length() < 2) return;
        // 防止 A→B、B→A 成环
        String cur = main;
        Set<String> seen = new LinkedHashSet<>();
        while (seen.add(cur)) {
            if (cur.equals(alias)) return;
            String next = job.aliases.get(cur);
            if (next == null || next.isEmpty()) break;
            cur = next;
        }
        String prev = job.aliases.get(alias);
        if (!main.equals(prev)) job.aliases.put(alias, main);
        // 把原本指向 alias 的旧别名一起收到主名下面
        for (Map.Entry<String, String> e : new ArrayList<>(job.aliases.entrySet())) {
            if (alias.equals(e.getValue())) job.aliases.put(e.getKey(), main);
        }
    }

    /**
     * 执行任务。retryOnlyFailed=true 时只重试上次失败窗；否则处理所有未完成窗（含失败窗）。
     */
    public static Job run(Job job, String source, List<Window> windows, LlmClient client, Store store,
                          Listener listener, boolean retryOnlyFailed, List<String> knownRoles) {
        if (job == null) throw new IllegalArgumentException("job 为空");
        if (windows == null) windows = buildWindows(source);
        job.totalWindows = windows.size();
        job.sourceChars = source == null ? 0 : source.length();
        if (job.fingerprint.isEmpty()) job.fingerprint = fingerprint(source);
        int total = windows.size();
        List<Integer> targets = new ArrayList<>();
        if (retryOnlyFailed) {
            targets.addAll(job.failedWindows);
        } else {
            for (Window w : windows) {
                if (!job.completedWindows.contains(w.index)) targets.add(w.index);
            }
        }
        Collections.sort(targets);
        int done = 0;
        for (Integer wi : targets) {
            if (listener != null && listener.isCancelled()) {
                job.updatedAt = System.currentTimeMillis();
                if (store != null) store.save(job);
                if (listener != null) listener.onError("已停止，可稍后继续");
                return job;
            }
            if (wi == null || wi < 0 || wi >= windows.size()) continue;
            Window w = windows.get(wi);
            try {
                List<Integer> pending = prepareRules(job, w, knownRoles);
                if (pending.isEmpty()) {
                    job.completedWindows.add(w.index);
                    job.failedWindows.remove(w.index);
                    job.errors.remove(w.index);
                    done++;
                    job.updatedAt = System.currentTimeMillis();
                    if (store != null) store.save(job);
                    if (listener != null) listener.onProgress(done, targets.size(), "第 " + (w.index + 1) + "/" + total + " 窗：全部由规则确定");
                    continue;
                }
                String sys = systemPrompt();
                String usr = userPrompt(job, w, pending, knownRoles);
                String resp = client.complete(sys, usr);
                int accepted = parseAndApply(job, w, pending, resp);
                job.completedWindows.add(w.index);
                job.failedWindows.remove(w.index);
                job.errors.remove(w.index);
                done++;
                refreshStats(job, windows, source);
                job.updatedAt = System.currentTimeMillis();
                if (store != null) store.save(job);
                if (listener != null) {
                    listener.onProgress(done, targets.size(), "第 " + (w.index + 1) + "/" + total
                            + " 窗：归属 " + accepted + " 句（" + job.assignedAnchors() + " 句累计）");
                }
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                if (msg.length() > 160) msg = msg.substring(0, 160);
                job.failedWindows.add(w.index);
                job.errors.put(w.index, msg);
                done++;
                job.updatedAt = System.currentTimeMillis();
                if (store != null) store.save(job);
                if (listener != null) {
                    listener.onProgress(done, targets.size(), "第 " + (w.index + 1) + "/" + total + " 窗失败：" + msg);
                }
            }
        }
        refreshStats(job, windows, source);
        job.updatedAt = System.currentTimeMillis();
        if (store != null) store.save(job);
        if (listener != null) listener.onFinished(job);
        return job;
    }

    public static void refreshStats(Job job, List<Window> windows, String source) {
        job.roleCounts.clear();
        job.samples.clear();
        if (windows == null) return;
        for (Window w : windows) {
            for (Anchor a : w.anchors) {
                String r = job.anchorRoles.get(a.id);
                if (r == null || r.isEmpty()) continue;
                job.roleCounts.put(r, job.roleCounts.getOrDefault(r, 0) + 1);
                if (!job.samples.containsKey(r)) {
                    String q = a.quote;
                    if (q.length() > 36) q = q.substring(0, 36) + "…";
                    job.samples.put(r, q);
                }
            }
        }
    }

    public static List<String> sortedRolesByCount(Job job) {
        List<String> roles = new ArrayList<>();
        for (String r : job.roleCounts.keySet()) {
            if ("旁白".equals(r)) continue;
            roles.add(r);
        }
        Collections.sort(roles, (a, b) -> Integer.compare(
                job.roleCounts.getOrDefault(b, 0), job.roleCounts.getOrDefault(a, 0)));
        return roles;
    }
}
