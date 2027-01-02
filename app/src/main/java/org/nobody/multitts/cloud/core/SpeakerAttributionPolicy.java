package org.nobody.multitts.cloud.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * 滑动窗口 AI 说话人/受话人归因的纯策略：段落哈希、宽松 JSON 解析、角色白名单与提示词。
 */
public final class SpeakerAttributionPolicy {

    public static final String LABEL_SELF = "我";
    public static final String LABEL_NARRATOR = "旁白";
    public static final String LABEL_UNCERTAIN = "不确定";

    private static final int PREV_HASH_CHARS = 96;
    private static final int PLAIN_FALLBACK_MIN_CHARS = 10;

    private static final Pattern LOOSE_INDEXED_OBJECT =
            Pattern.compile("\"(\\d+)\"\\s*:\\s*\\{([^{}]*)\\}");
    private static final Pattern LOOSE_INDEXED_STRING =
            Pattern.compile("\"(\\d+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern LOOSE_FIELD =
            Pattern.compile("\"(speaker|addressee|confidence)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern PUNCTUATION =
            Pattern.compile("[\\p{Punct}“”‘’「」『』，。！？、；：…—\\-·\\s]");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final ThreadLocal<MessageDigest> SHA1 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (Exception e) {
            return null;
        }
    });

    private SpeakerAttributionPolicy() {
    }

    public static class Attribution {
        public final String speaker;
        public final String addressee;
        public final String confidence;

        public Attribution(String speaker, String addressee, String confidence) {
            this.speaker = speaker == null ? "" : speaker.trim();
            this.addressee = addressee == null ? "" : addressee.trim();
            String c = confidence == null ? "" : confidence.trim().toLowerCase(Locale.ROOT);
            if (!"high".equals(c) && !"medium".equals(c) && !"low".equals(c)) c = "medium";
            this.confidence = c;
        }

        public boolean isEmpty() {
            return speaker.isEmpty();
        }
    }

    public static String paragraphHash(String text) {
        if (text == null) return "";
        String norm = WHITESPACE.matcher(text).replaceAll("").trim();
        if (norm.isEmpty()) return "";
        try {
            MessageDigest md = SHA1.get();
            if (md == null) md = MessageDigest.getInstance("SHA-1");
            md.reset();
            byte[] dig = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[Math.min(10, dig.length) * 2];
            for (int i = 0; i < out.length / 2; i++) {
                int v = dig[i] & 0xFF;
                out[i * 2] = HEX_DIGITS[v >>> 4];
                out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(out);
        } catch (Throwable ignored) {
            return Integer.toHexString(norm.hashCode());
        }
    }

    public static String contextParagraphHash(String prevText, String curText) {
        String curNorm = curText == null ? "" : WHITESPACE.matcher(curText).replaceAll("").trim();
        if (curNorm.isEmpty()) return "";
        String prevNorm = prevText == null ? "" : WHITESPACE.matcher(prevText).replaceAll("").trim();
        String bare = PUNCTUATION.matcher(curNorm).replaceAll("");
        if (prevNorm.isEmpty() && bare.length() <= 4) return "";
        if (prevNorm.length() > PREV_HASH_CHARS) {
            prevNorm = prevNorm.substring(prevNorm.length() - PREV_HASH_CHARS);
        }
        return paragraphHash(prevNorm + "\n" + curNorm);
    }

    public static String plainFallbackHash(String paraText) {
        if (paraText == null) return "";
        String norm = WHITESPACE.matcher(paraText).replaceAll("").trim();
        if (norm.length() < PLAIN_FALLBACK_MIN_CHARS) return "";
        return "plain:" + paragraphHash(norm);
    }

    public static String formatShortError(Throwable t) {
        if (t == null) return "未知";
        String msg = t.getMessage();
        String cls = t.getClass().getSimpleName();
        if (msg == null || msg.trim().isEmpty()) return cls;
        String clean = msg.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.length() > 48) clean = clean.substring(0, 48) + "…";
        return cls + "(" + clean + ")";
    }

    public static String buildSystemPrompt(boolean isFirstPerson) {
        String speakerDomain = isFirstPerson
                ? "本段/前情候选角色名、\"我\"、\"旁白\"、\"不确定\""
                : "本段/前情候选角色名、\"旁白\"、\"不确定\"";
        String addresseeDomain = isFirstPerson
                ? "本段/前情候选角色名、\"我\"、\"不确定\""
                : "本段/前情候选角色名、\"不确定\"";
        String example = isFirstPerson
                ? "{\"2\":{\"speaker\":\"张三\",\"addressee\":\"我\",\"confidence\":\"high\"},\"4\":{\"speaker\":\"我\",\"addressee\":\"张三\",\"confidence\":\"medium\"},\"6\":{\"speaker\":\"旁白\",\"addressee\":\"不确定\",\"confidence\":\"high\"},\"7\":{\"speaker\":\"不确定\",\"addressee\":\"不确定\",\"confidence\":\"low\"}}"
                : "{\"2\":{\"speaker\":\"张三\",\"addressee\":\"李四\",\"confidence\":\"high\"},\"4\":{\"speaker\":\"李四\",\"addressee\":\"张三\",\"confidence\":\"medium\"},\"6\":{\"speaker\":\"旁白\",\"addressee\":\"不确定\",\"confidence\":\"high\"},\"7\":{\"speaker\":\"不确定\",\"addressee\":\"不确定\",\"confidence\":\"low\"}}";
        StringBuilder sb = new StringBuilder();
        sb.append("你是小说对白说话人与受话人归因器。仅输出紧凑单行 JSON 对象，严禁 Markdown、代码块或任何解释。\n")
                .append("键为待判行的编号字符串；值为对象 {\"speaker\":\"说话人\",\"addressee\":\"受话人\",\"confidence\":\"high|medium|low\"}。\n")
                .append("speaker 仅限：").append(speakerDomain).append("。\n")
                .append("addressee 仅限：").append(addresseeDomain).append("，且必须与 speaker 不同（自言自语填 speaker 或 \"不确定\"）；无法判断填 \"不确定\"。\n")
                .append("示例：").append(example).append("\n")
                .append("按以下顺序判定每一行（命中即定，勿发散）：\n")
                .append("1. 非对白引号：引号内仅作强调、术语、外号、书名或概念引用（非人物开口/内心独白）→ speaker=\"旁白\"，addressee=\"不确定\"。\n")
                .append("2. 叙述行动作归属：同时看引号前与引号后的叙述行，锁定发出「说/问/笑/喝/动作」的施事者；被问、被看、被拉住的受话人不是说话人，而是受话人的强候选。\n")
                .append("3. 称呼排除与受话人提取：台词句首/句中呼唤的姓名、昵称、头衔通常是听者而非说话人（如「X小姐，此人…」绝非 X小姐 所说，且 addressee 优先是 X小姐）；引号内「某/某人」等谦称自指通常是说话人自称。\n")
                .append("4. 受话人判定：结合「对/向/朝/看着/告诉/问/叫/喊+对象」、前一句提问者、近期对话记忆（谁→谁）判断；一句对白可以同时有说话人与受话人，答句的说话人通常就是上一句的受话人，答句的受话人通常就是上一句的说话人。\n")
                .append("5. 无标签连续对白：连续多段引号且中间无叙述行时，默认不是同一人，优先按问答呼应、语气承接与「你/您」指向交替归属；短应答、单字惊叫同样按此判定，勿因短而漏标。\n")
                .append("6. 安全出口：群体齐声/泛指起哄、或未在候选/前情中出现的角色，一律标 \"不确定\"，严禁硬猜。\n");
        if (isFirstPerson) {
            sb.append("7. 第一人称视角下，\"我\"固定指叙述者本人；他人台词里自称的\"我\"按叙述归属写对方角色名。");
        } else {
            sb.append("7. 第三人称视角下严禁输出\"我\"\"你\"\"她\"等代词，无法确定具体角色名时输出\"不确定\"。");
        }
        return sb.toString();
    }

    public static Map<Integer, String> parseAttributionJson(String rawResponse, Set<String> knownRoles, boolean isFirstPerson) {
        Map<Integer, String> out = new TreeMap<>();
        Map<Integer, Attribution> full = parseAttributionObjects(rawResponse, knownRoles, isFirstPerson);
        for (Map.Entry<Integer, Attribution> e : full.entrySet()) {
            if (e.getValue() != null && !e.getValue().speaker.isEmpty()) {
                out.put(e.getKey(), e.getValue().speaker);
            }
        }
        return out;
    }

    public static Map<Integer, Attribution> parseAttributionObjects(String rawResponse, Set<String> knownRoles,
                                                                    boolean isFirstPerson) {
        Map<Integer, Attribution> out = new TreeMap<>();
        if (rawResponse == null || rawResponse.trim().isEmpty()) return out;
        String text = rawResponse.trim();
        int l = text.indexOf('{');
        int r = text.lastIndexOf('}');
        if (l >= 0 && r > l) {
            String jsonStr = text.substring(l, r + 1);
            try {
                JSONObject obj = new JSONObject(jsonStr);
                Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    int idx;
                    try {
                        idx = Integer.parseInt(k.trim());
                    } catch (NumberFormatException ignored) {
                        continue;
                    }
                    Object rawVal = obj.opt(k);
                    String speaker = "";
                    String addressee = "";
                    String confidence = "medium";
                    if (rawVal instanceof JSONObject) {
                        JSONObject o = (JSONObject) rawVal;
                        speaker = safeOpt(o, "speaker");
                        addressee = safeOpt(o, "addressee");
                        confidence = safeOpt(o, "confidence").toLowerCase(Locale.ROOT);
                    } else if (rawVal instanceof String) {
                        speaker = ((String) rawVal).trim();
                    } else {
                        continue;
                    }
                    putIfAllowed(out, idx, speaker, addressee, confidence, knownRoles, isFirstPerson);
                }
            } catch (Throwable ignored) {}
        }
        if (!out.isEmpty()) return out;

        Matcher im = LOOSE_INDEXED_OBJECT.matcher(text);
        while (im.find()) {
            int idx;
            try {
                idx = Integer.parseInt(im.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            Map<String, String> fields = parseLooseFields(im.group(2));
            putIfAllowed(out, idx, fields.get("speaker"), fields.get("addressee"),
                    fields.get("confidence"), knownRoles, isFirstPerson);
        }
        if (out.isEmpty()) {
            Matcher sm = LOOSE_INDEXED_STRING.matcher(text);
            while (sm.find()) {
                int idx;
                try {
                    idx = Integer.parseInt(sm.group(1));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                putIfAllowed(out, idx, sm.group(2), "", "medium", knownRoles, isFirstPerson);
            }
        }
        if (out.isEmpty()) {
            int arrayStart = text.indexOf('[');
            int arrayEnd = text.lastIndexOf(']');
            if (arrayStart >= 0 && arrayEnd > arrayStart) {
                int idx = 0;
                int pos = arrayStart + 1;
                while (pos < arrayEnd) {
                    int ob = text.indexOf('{', pos);
                    if (ob < 0 || ob >= arrayEnd) break;
                    int oe = text.indexOf('}', ob + 1);
                    if (oe < 0 || oe > arrayEnd) break;
                    String body = text.substring(ob + 1, oe);
                    Map<String, String> fields = parseLooseFields(body);
                    putIfAllowed(out, idx, fields.get("speaker"), fields.get("addressee"),
                            fields.get("confidence"), knownRoles, isFirstPerson);
                    idx++;
                    pos = oe + 1;
                }
            }
        }
        return out;
    }

    private static Map<String, String> parseLooseFields(String body) {
        Map<String, String> fields = new HashMap<>();
        if (body == null) return fields;
        Matcher fm = LOOSE_FIELD.matcher(body);
        while (fm.find()) {
            String key = fm.group(1);
            String val = fm.group(2) == null ? "" : fm.group(2).trim();
            if (!val.isEmpty()) fields.put(key, val);
        }
        return fields;
    }

    private static void putIfAllowed(Map<Integer, Attribution> out, int idx, String speaker,
                                     String addressee, String confidence, Set<String> knownRoles,
                                     boolean isFirstPerson) {
        String spk = speaker == null ? "" : speaker.trim();
        if (spk.isEmpty()) return;
        spk = resolveAllowedSpeaker(spk, knownRoles, isFirstPerson);
        if (spk.isEmpty()) return;
        String addr = addressee == null ? "" : addressee.trim();
        if (!isAllowedAddressee(addr, spk, knownRoles, isFirstPerson)) {
            String normalizedAddr = resolveAllowedSpeaker(addr, knownRoles, isFirstPerson);
            addr = isAllowedAddressee(normalizedAddr, spk, knownRoles, isFirstPerson) ? normalizedAddr : "";
        }
        if (!LABEL_UNCERTAIN.equals(addr) && !addr.isEmpty() && !isAllowedAddressee(addr, spk, knownRoles, isFirstPerson)) addr = "";
        String conf = confidence == null ? "" : confidence.trim().toLowerCase(Locale.ROOT);
        if (!"high".equals(conf) && !"medium".equals(conf) && !"low".equals(conf)) conf = "medium";
        out.put(idx, new Attribution(spk, addr, conf));
    }

    public static String resolveAllowedSpeaker(String raw, Set<String> knownRoles, boolean isFirstPerson) {
        String spk = raw == null ? "" : raw.trim();
        while (spk.length() >= 2) {
            char f = spk.charAt(0), l = spk.charAt(spk.length() - 1);
            if ("\"“”'「」『』".indexOf(f) >= 0) spk = spk.substring(1);
            else if ("\"“”'」』".indexOf(l) >= 0) spk = spk.substring(0, spk.length() - 1);
            else break;
        }
        spk = spk.trim();
        if (isAllowedSpeaker(spk, knownRoles, isFirstPerson)) return spk;
        if (knownRoles != null && spk.length() >= 2) {
            String best = "";
            for (String r : knownRoles) {
                if (r == null || r.length() < 2) continue;
                if (spk.startsWith(r) && spk.length() - r.length() <= 3 && r.length() > best.length()) {
                    best = r;
                }
            }
            if (!best.isEmpty()) return best;
        }
        return "";
    }

    private static String safeOpt(JSONObject o, String key) {
        try {
            String v = o.optString(key, "");
            return v == null ? "" : v.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean isAllowedSpeaker(String val, Set<String> knownRoles, boolean isFirstPerson) {
        if (val == null || val.isEmpty()) return false;
        return (isFirstPerson && LABEL_SELF.equals(val))
                || LABEL_NARRATOR.equals(val)
                || LABEL_UNCERTAIN.equals(val)
                || (knownRoles != null && knownRoles.contains(val));
    }

    public static boolean isAllowedAddressee(String val, String speaker, Set<String> knownRoles, boolean isFirstPerson) {
        if (val == null || val.isEmpty()) return false;
        if (LABEL_UNCERTAIN.equals(val)) return true;
        if (LABEL_NARRATOR.equals(val)) return false;
        if (!isAllowedSpeaker(val, knownRoles, isFirstPerson)) return false;
        return !val.equals(speaker);
    }

    public static java.util.Set<String> scopePresentRoles(Set<String> knownRoles, String windowText,
                                                          java.util.List<String> overlapLines,
                                                          java.util.Collection<String> recentSceneRoles) {
        java.util.Set<String> present = new java.util.LinkedHashSet<>();
        if (knownRoles == null || knownRoles.isEmpty()) return present;
        String text = windowText == null ? "" : windowText;
        java.util.Set<String> ovRoleSet = new java.util.HashSet<>();
        if (overlapLines != null) {
            for (String ol : overlapLines) {
                if (ol == null || ol.isEmpty()) continue;
                int colon = ol.indexOf(':');
                String head = colon > 0 ? ol.substring(0, colon).trim() : "";
                if (head.isEmpty()) continue;
                for (String part : head.split("[→\\-]>|→|->")) {
                    String p = part.trim();
                    if (!p.isEmpty() && !LABEL_UNCERTAIN.equals(p) && !LABEL_NARRATOR.equals(p)) {
                        ovRoleSet.add(p);
                    }
                }
            }
        }
        for (String rn : knownRoles) {
            if (rn == null || rn.isEmpty()) continue;
            String pure = BookNameCodec.stripBookPrefix(rn);
            if (pure.isEmpty()) continue;
            if (text.contains(pure) || ovRoleSet.contains(pure)) {
                present.add(pure);
            }
        }
        if (present.isEmpty() && recentSceneRoles != null && !recentSceneRoles.isEmpty()) {
            java.util.Set<String> allowedPure = new java.util.HashSet<>();
            for (String rn : knownRoles) {
                String pure = BookNameCodec.stripBookPrefix(rn);
                if (!pure.isEmpty()) allowedPure.add(pure);
            }
            for (String sr : recentSceneRoles) {
                String pure = BookNameCodec.stripBookPrefix(sr);
                if (!pure.isEmpty() && allowedPure.contains(pure)) {
                    present.add(pure);
                }
            }
        }
        return present;
    }
}
