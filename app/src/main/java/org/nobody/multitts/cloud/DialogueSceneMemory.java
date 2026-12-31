package org.nobody.multitts.cloud;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * fix134：有界“场景对话记忆”。
 *
 * <p>只保留当前书最近若干轮对话的说话人/受话人摘要，用来：
 * 1) 给本地受话人解析和下一句短应答提供上下文；
 * 2) 给 AI 滑窗提供比“4 行 36 字片段”更完整的结构化近期对话；
 * 3) 给「最近对话」展示“谁 → 谁”。
 *
 * <p>不缓存整本正文，按书 LRU + 每书 24 轮 + 单句 120 字硬上限；换书不会串数据。
 */
public final class DialogueSceneMemory {

    private static final int MAX_BOOKS = 12;
    private static final int MAX_TURNS_PER_BOOK = 24;
    private static final int MAX_TEXT_CHARS = 120;
    private static final int MAX_PROMPT_TURNS = 12;
    private static final int MAX_PROMPT_CHARS = 1000;
    private static final long DEDUP_MS = 2500L;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public static final class Turn {
        public final String book;
        public final String text;
        public final String speaker;
        public final String addressee;
        public final String voice;
        public final String source;
        public final float confidence;
        public final long at;

        Turn(String book, String text, String speaker, String addressee,
             String voice, String source, float confidence, long at) {
            this.book = book == null ? "" : book;
            this.text = text == null ? "" : text;
            this.speaker = speaker == null ? "" : speaker;
            this.addressee = addressee == null ? "" : addressee;
            this.voice = voice == null ? "" : voice;
            this.source = source == null ? "" : source;
            this.confidence = confidence;
            this.at = at;
        }
    }

    private static final LinkedHashMap<String, ArrayDeque<Turn>> BOOKS =
            new LinkedHashMap<String, ArrayDeque<Turn>>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ArrayDeque<Turn>> eldest) {
                    return size() > MAX_BOOKS;
                }
            };
    /** AI/人工给出的受话人先钉住，下一笔 noteSegment 消费，避免改写所有调用点签名。 */
    private static final Map<String, String> PINNED_ADDRESSEE =
            Collections.synchronizedMap(new LinkedHashMap<String, String>());

    private DialogueSceneMemory() {}

    private static String normBook(String book) {
        return book == null ? "" : book.trim();
    }

    private static String normText(String text) {
        return text == null ? "" : WHITESPACE.matcher(text).replaceAll("").trim();
    }

    private static String clipText(String text) {
        String t = text == null ? "" : text.replace('\n', ' ').trim();
        if (t.length() > MAX_TEXT_CHARS) t = t.substring(0, MAX_TEXT_CHARS) + "…";
        return t;
    }

    private static String pinKey(String book, String text) {
        return normBook(book) + "\u0000" + normText(text);
    }

    public static void pinAddressee(String book, String text, String addressee) {
        String a = addressee == null ? "" : addressee.trim();
        String t = normText(text);
        if (t.isEmpty() || a.isEmpty()) return;
        PINNED_ADDRESSEE.put(pinKey(book, text), a);
        if (PINNED_ADDRESSEE.size() > 80) {
            synchronized (PINNED_ADDRESSEE) {
                Iterator<String> it = PINNED_ADDRESSEE.keySet().iterator();
                while (it.hasNext() && PINNED_ADDRESSEE.size() > 60) {
                    it.next();
                    it.remove();
                }
            }
        }
    }

    public static String consumePinnedAddressee(String book, String text) {
        String t = normText(text);
        if (t.isEmpty()) return "";
        String v = PINNED_ADDRESSEE.remove(pinKey(book, text));
        return v == null ? "" : v;
    }

    public static void record(String book, String text, String speaker, String addressee,
                              String voice, String source, float confidence) {
        String b = normBook(book);
        String txt = clipText(text);
        String spk = stripPrefix(speaker);
        if (txt.isEmpty()) return;
        String addr = stripPrefix(addressee);
        if (!addr.isEmpty() && addr.equals(spk)) addr = "";
        long now = System.currentTimeMillis();
        synchronized (BOOKS) {
            ArrayDeque<Turn> deque = BOOKS.get(b);
            if (deque == null) {
                deque = new ArrayDeque<>();
                BOOKS.put(b, deque);
            }
            Turn head = deque.peekFirst();
            if (head != null && now - head.at < DEDUP_MS
                    && head.text.equals(txt) && head.speaker.equals(spk)) {
                return;
            }
            deque.addFirst(new Turn(b, txt, spk, addr, stripPrefix(voice), source, confidence, now));
            while (deque.size() > MAX_TURNS_PER_BOOK) deque.removeLast();
        }
    }

    public static void record(String book, String text, String speaker, String addressee, String voice) {
        record(book, text, speaker, addressee, voice, "local", 0.7f);
    }

    public static Turn lastTurn(String book) {
        String b = normBook(book);
        synchronized (BOOKS) {
            ArrayDeque<Turn> deque = BOOKS.get(b);
            return deque == null ? null : deque.peekFirst();
        }
    }

    /** 返回按发生时间正序排列的最近对话（最多 limit 条）。 */
    public static List<Turn> recent(String book, int limit) {
        String b = normBook(book);
        int max = limit <= 0 ? MAX_TURNS_PER_BOOK : Math.min(limit, MAX_TURNS_PER_BOOK);
        List<Turn> out = new ArrayList<>();
        synchronized (BOOKS) {
            ArrayDeque<Turn> deque = BOOKS.get(b);
            if (deque != null) {
                for (Turn t : deque) {
                    if (t != null) out.add(t);
                    if (out.size() >= max) break;
                }
            }
        }
        Collections.reverse(out);
        return out;
    }

    public static String lastAddresseeFor(String book, String excludeSpeaker) {
        Turn t = lastTurn(book);
        if (t == null) return "";
        String ex = stripPrefix(excludeSpeaker);
        if (!t.addressee.isEmpty() && !t.addressee.equals(ex)) return t.addressee;
        if (!t.speaker.isEmpty() && !t.speaker.equals(ex)) return t.speaker;
        Turn prev = previousTurn(book);
        if (prev != null && !prev.addressee.isEmpty() && !prev.addressee.equals(ex)) return prev.addressee;
        return "";
    }

    private static Turn previousTurn(String book) {
        String b = normBook(book);
        synchronized (BOOKS) {
            ArrayDeque<Turn> deque = BOOKS.get(b);
            if (deque == null) return null;
            boolean first = true;
            for (Turn t : deque) {
                if (first) { first = false; continue; }
                return t;
            }
        }
        return null;
    }

    public static String lastSpeaker(String book, String excludeSpeaker) {
        Turn t = lastTurn(book);
        if (t == null) return "";
        String ex = stripPrefix(excludeSpeaker);
        if (!t.speaker.isEmpty() && !t.speaker.equals(ex)) return t.speaker;
        Turn prev = previousTurn(book);
        if (prev != null && !prev.speaker.isEmpty() && !prev.speaker.equals(ex)) return prev.speaker;
        return "";
    }

    /**
     * 本地受话人解析（不依赖 AI）：
     * 1) 句首称呼「张三，……」；
     * 2) 方向/对象介词「对/向/朝/看着/告诉/问/叫……张三」；
     * 3) 无显式线索时：短回复默认回给上一句说话人，否则沿用上一句受话人。
     */
    public static String resolveAddressee(String text, String speaker, Collection<String> knownRoles,
                                          String fallbackPrevSpeaker, String fallbackPrevAddressee) {
        String spk = stripPrefix(speaker);
        String body = stripLeadingQuotes(text);
        if (!body.isEmpty() && knownRoles != null) {
            List<String> roles = new ArrayList<>(knownRoles.size());
            for (String r : knownRoles) {
                String pure = stripPrefix(r);
                if (pure.length() >= 2 && !pure.equals(spk) && !roles.contains(pure)) roles.add(pure);
            }
            // 长名优先，避免「李四」抢先命中「李四娘」
            Collections.sort(roles, (a, b) -> Integer.compare(b.length(), a.length()));
            String direct = findDirectAddress(body, spk, roles);
            if (!direct.isEmpty()) return direct;
            String targeted = findTargetAddress(body, spk, roles);
            if (!targeted.isEmpty()) return targeted;
        }
        String prevSpk = stripPrefix(fallbackPrevSpeaker);
        if (!prevSpk.isEmpty() && !prevSpk.equals(spk)) return prevSpk;
        String prevAddr = stripPrefix(fallbackPrevAddressee);
        if (!prevAddr.isEmpty() && !prevAddr.equals(spk)) return prevAddr;
        return "";
    }

    public static String resolveAddressee(String text, String speaker, Collection<String> knownRoles) {
        return resolveAddressee(text, speaker, knownRoles, "", "");
    }

    private static String findDirectAddress(String body, String speaker, List<String> roles) {
        String t = body.trim();
        while (!t.isEmpty() && (t.charAt(0) == '“' || t.charAt(0) == '”' || t.charAt(0) == '"'
                || t.charAt(0) == '「' || t.charAt(0) == '」' || t.charAt(0) == '『' || t.charAt(0) == '』'
                || t.charAt(0) == '＂')) {
            t = t.substring(1).trim();
        }
        for (String role : roles) {
            if (t.startsWith(role) && t.length() > role.length()) {
                char c = t.charAt(role.length());
                if ("，,：:！!？?、".indexOf(c) >= 0) return role;
                if (t.startsWith("啊", role.length()) || t.startsWith("呀", role.length())
                        || t.startsWith("哪", role.length())) {
                    return role;
                }
            }
            // 「好你个张三！」「你这张三！」这类句首呼喝
            if (t.startsWith("好你个" + role) || t.startsWith("你这" + role)) return role;
        }
        return "";
    }

    private static String findTargetAddress(String body, String speaker, List<String> roles) {
        String best = "";
        int bestPos = Integer.MAX_VALUE;
        for (String role : roles) {
            int from = 0;
            while (true) {
                int idx = body.indexOf(role, from);
                if (idx < 0) break;
                from = idx + role.length();
                String pre = body.substring(Math.max(0, idx - 10), idx);
                if (endsWithAddressLead(pre)) {
                    if (idx < bestPos) {
                        bestPos = idx;
                        best = role;
                    }
                    break;
                }
            }
        }
        return best;
    }

    private static boolean endsWithAddressLead(String pre) {
        if (pre == null || pre.isEmpty()) return false;
        String s = WHITESPACE.matcher(pre).replaceAll("");
        String[] leads = {
                "对着", "向着", "朝着", "冲着", "看着", "望着", "盯着", "冲着",
                "告诉", "通知", "提醒", "询问", "问", "叫", "喊", "吩咐", "嘱咐", "叮嘱",
                "命令", "请", "找", "对", "向", "朝", "冲", "给", "跟", "与", "拉", "扶", "拍"
        };
        for (String lead : leads) {
            if (s.endsWith(lead)) return true;
            // 「对着张三」「对着他的张三」等少量修饰
            if (s.endsWith(lead + "着") || s.endsWith(lead + "了")) return true;
        }
        return false;
    }

    public static String formatForPrompt(String book, int maxTurns, int maxChars) {
        List<Turn> turns = recent(book, Math.min(maxTurns <= 0 ? MAX_PROMPT_TURNS : maxTurns, MAX_TURNS_PER_BOOK));
        if (turns.isEmpty()) return "";
        int budget = maxChars <= 0 ? MAX_PROMPT_CHARS : maxChars;
        List<String> lines = new ArrayList<>();
        int used = 0;
        for (int i = turns.size() - 1; i >= 0; i--) {
            Turn t = turns.get(i);
            if (t == null || t.text.isEmpty()) continue;
            String role = t.speaker.isEmpty() ? "未知" : t.speaker;
            if (!t.addressee.isEmpty()) role = role + "→" + t.addressee;
            String line = role + "：" + t.text;
            if (line.length() > 140) line = line.substring(0, 140) + "…";
            if (used + line.length() + 1 > budget && !lines.isEmpty()) break;
            lines.add(0, line);
            used += line.length() + 1;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    public static void clearBook(String book) {
        String b = normBook(book);
        synchronized (BOOKS) {
            BOOKS.remove(b);
        }
    }

    public static void clearAll() {
        synchronized (BOOKS) {
            BOOKS.clear();
        }
        PINNED_ADDRESSEE.clear();
    }

    private static String stripLeadingQuotes(String text) {
        if (text == null) return "";
        String t = text.trim();
        while (!t.isEmpty() && ("“”\"「」『』＂".indexOf(t.charAt(0)) >= 0)) {
            t = t.substring(1).trim();
        }
        return t;
    }

    private static String stripPrefix(String role) {
        return DialogueContextTracker.stripBookPrefix(role == null ? "" : role);
    }
}