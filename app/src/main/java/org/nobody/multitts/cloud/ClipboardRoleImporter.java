package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 粘贴补人名：把剪贴板里的一串人名快速补进当前这本书的分配表。
 *
 * <p>解决的是"扫全本太慢、一条条新增太累"，不是替代人物分析。
 * 只写按书隔离的 {{@code 《书名》+人名}}，不碰全局角色管理；名字统一过 {@link RoleNameSanitizer}，
 * 本书已有的直接跳过，音色优先挑本书没用过的同性别音色。
 *
 * <p>支持写法：{@code 贺明}、{@code 李丽质 女}、{@code 秦寿 男主}、{@code 月莺（女）}。
 */
public final class ClipboardRoleImporter {

    public static final class Result {
        public int added;
        public int skipped;
        public int noGender;
        public String message = "";
    }

    private ClipboardRoleImporter() {
    }

    public static Result importNames(Context ctx, String book, String raw) {
        Result r = new Result();
        if (ctx == null || book == null || book.trim().isEmpty()) {
            r.message = "先填书名，不然不知道补到哪本书";
            return r;
        }
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) {
            r.message = "书名无效";
            return r;
        }

        List<Entry> entries = parse(raw);
        if (entries.isEmpty()) {
            r.message = "没识别到人名";
            return r;
        }

        List<String> existing = HostBridge.listBookRoles(cleanBook);
        Map<String, String> existingVoice = BookHealthChecker.loadBookBindings(cleanBook);
        Set<String> usedVoices = new LinkedHashSet<>();
        for (String v : existingVoice.values()) {
            if (v != null && !v.trim().isEmpty()) usedVoices.add(v.trim());
        }

        List<RoleTemplateHelper.SpeakerInfo> pool = RoleTemplateHelper.loadAllSpeakers(ctx);
        Map<String, RoleTemplateHelper.SpeakerInfo> picked = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();

        for (Entry e : entries) {
            if (existing.contains(e.name) || !seen.add(e.name)) {
                r.skipped++;
                continue;
            }
            if (e.gender.isEmpty()) r.noGender++;
            RoleTemplateHelper.SpeakerInfo sp = RoleTemplateHelper.pickSpeakerForCategory(pool, e.gender, e.ageGroup, usedVoices, e.traits);
            if (sp == null && !e.gender.isEmpty()) {
                // 同性别挑不到就放宽性别，别让这个人直接消失
                sp = RoleTemplateHelper.pickSpeakerForCategory(pool, "", e.ageGroup, usedVoices, e.traits);
            }
            if (sp == null) {
                sp = RoleTemplateHelper.pickSpeakerForCategory(pool, e.gender, e.ageGroup, null, e.traits);
            }
            if (sp == null || sp.id == null || sp.id.isEmpty()) {
                r.skipped++;
                continue;
            }
            usedVoices.add(sp.id);
            picked.put(e.name, sp);
        }

        r.added = BookRoleScanner.writeBookVoicePairs(cleanBook, picked);

        StringBuilder sb = new StringBuilder();
        sb.append("《").append(cleanBook).append("》补进 ").append(r.added).append(" 人");
        if (r.skipped > 0) sb.append("，跳过 ").append(r.skipped).append(" 个（已有或识别不了）");
        if (r.noGender > 0) sb.append("；").append(r.noGender).append(" 个没标性别，按中性分配");
        r.message = sb.toString();
        return r;
    }

    static final class Entry {
        String name = "";
        String gender = "";
        String ageGroup = "";
        String traits = "";
    }

    /**
     * 解析粘贴文本。除了原来「一行一个 / 空格属性」的简写，还支持 AI 导出的人物介绍：
     * <pre>
     * 主要配角
     * - 孟景舟：陆阳的至交好友，孟家嫡系少爷……
     * 其他次要人物
     * 周露露、姜明子、苏伊人、小荷
     * </pre>
     * 有冒号的行按「名字：描述」提取名字并从描述里补性别/年龄/主角配角；
     * 无冒号的分组标题（主要配角、问道宗、其他次要人物等）跳过，只有顿号/逗号的行按人名拆开。
     */
    static List<Entry> parse(String raw) {
        List<Entry> out = new ArrayList<>();
        if (raw == null) return out;
        String text = raw.replace('\r', '\n');
        Map<String, String> relationHints = collectRelationGenderHints(text);
        String sectionTraits = "";
        String[] lines = text.split("\n");
        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine.trim().replace("\u200b", "").trim();
            if (line.isEmpty()) continue;
            // 去掉 Markdown 列表符号 / 序号，保留名字本身
            line = line.replaceFirst("^[\\-*•·●▪◦]+\\s*", "");
            line = line.replaceFirst("^\\d{1,3}[.、)）]\\s*", "").trim();
            if (line.isEmpty()) continue;
            int colon = firstColon(line);
            if (colon <= 0) {
                if (isSectionHeader(line)) {
                    sectionTraits = inferTraitsFromHeader(line);
                    continue;
                }
                parsePlainLine(line, sectionTraits, relationHints, out);
                continue;
            }
            String left = line.substring(0, colon).trim();
            String desc = line.substring(colon + 1).trim();
            if (left.isEmpty()) continue;
            String[] names = left.split("[、/／，,;；]+");
            for (String rawName : names) {
                Entry e = feed(rawName);
                if (e == null) continue;
                applyDescription(e, desc, sectionTraits);
                applyRelationHint(e, relationHints);
                out.add(e);
            }
        }
        return out;
    }

    private static int firstColon(String line) {
        int a = line.indexOf('：');
        int b = line.indexOf(':');
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    static boolean isSectionHeader(String line) {
        if (line == null) return false;
        String s = line.trim();
        if (s.isEmpty() || firstColon(s) >= 0) return false;
        if (s.contains("人物") || s.contains("主角") || s.contains("配角")
                || s.contains("势力") || s.contains("相关角色") || s.contains("角色表")) return true;
        // 单独一行的「问道宗」「青云门」「妖族」这类境界/宗门/势力名，不是人名
        if (s.length() >= 2 && s.length() <= 5
                && s.matches("^[\\u4e00-\\u9fa5]+$")
                && (s.endsWith("宗") || s.endsWith("门") || s.endsWith("派") || s.endsWith("族")
                || s.endsWith("教") || s.endsWith("殿") || s.endsWith("阁") || s.endsWith("府"))) {
            return true;
        }
        return false;
    }

    private static String inferTraitsFromHeader(String header) {
        if (header == null) return "";
        if (header.contains("配角") || header.contains("次要") || header.contains("其他")) return "配角";
        if (header.contains("主角")) return "主角";
        return "";
    }

    private static void parsePlainLine(String line, String sectionTraits,
                                       Map<String, String> relationHints, List<Entry> out) {
        // 不在这里删括号：「月莺（女）」的性别标注还要留给 feed() 解析；
        // 像「李母（李浩然父母）」这种关系备注，feed() 会摘掉括号后再按名字「李母」判性别。
        String[] chunks = line.split("[、/／，,;；\\t]+");
        for (String chunk : chunks) {
            String token = chunk == null ? "" : chunk.trim();
            if (token.isEmpty()) continue;
            String[] parts = token.split("\\s+");
            Entry cur = feed(parts[0]);
            for (int i = 1; i < parts.length; i++) {
                String part = parts[i] == null ? "" : parts[i].trim();
                if (part.isEmpty()) continue;
                if (isMarker(part)) {
                    if (cur != null) applyMarker(cur, part);
                } else {
                    if (cur != null && !cur.name.isEmpty()) {
                        applyRelationHint(cur, relationHints);
                        if (cur.traits.isEmpty()) cur.traits = sectionTraits;
                        out.add(cur);
                    }
                    cur = feed(part);
                }
            }
            if (cur != null && !cur.name.isEmpty()) {
                applyRelationHint(cur, relationHints);
                if (cur.traits.isEmpty()) cur.traits = sectionTraits;
                out.add(cur);
            }
        }
    }

    private static void applyDescription(Entry e, String desc, String sectionTraits) {
        if (e == null) return;
        if (!TextUtils.isEmpty(sectionTraits) && e.traits.isEmpty()) e.traits = sectionTraits;
        if (desc == null) return;
        if (e.gender.isEmpty()) {
            String g = inferGenderFromText(desc);
            if (!g.isEmpty()) e.gender = g;
        }
        if (e.ageGroup.isEmpty()) {
            if (desc.contains("儿童") || desc.contains("孩童") || desc.contains("小孩")) e.ageGroup = "child";
            else if (desc.contains("少年") || desc.contains("少女") || desc.contains("年轻一代")) e.ageGroup = "young";
            else if (desc.contains("中年")) e.ageGroup = "middle";
            else if (desc.contains("老年") || desc.contains("上古") || desc.contains("长老") || desc.contains("殿主") || desc.contains("高层")) e.ageGroup = "elder";
            else if (desc.contains("青年") || desc.contains("年轻")) e.ageGroup = "young";
        }
        if (desc.contains("男主") || desc.contains("女主") || desc.contains("主角")) {
            e.traits = appendTrait(e.traits, "主角");
        } else if (desc.contains("配角") || desc.contains("次要")) {
            e.traits = appendTrait(e.traits, "配角");
        }
    }

    private static String appendTrait(String cur, String add) {
        if (TextUtils.isEmpty(cur)) return add;
        if (cur.contains(add)) return cur;
        return cur + "," + add;
    }

    static String inferGenderFromText(String desc) {
        if (desc == null) return "";
        // 「妻子/夫人」= 男性角色描述；「丈夫/夫君」= 女性角色描述，先于单字判断
        if (desc.contains("男主") || desc.contains("男配") || desc.contains("男性") || desc.contains("男生")
                || desc.contains("少年") || desc.contains("男孩") || desc.contains("少爷")
                || desc.contains("公子") || desc.contains("父亲") || desc.contains("儿子")
                || desc.contains("妻子") || desc.contains("夫人") || desc.contains("哥哥")
                || desc.contains("弟弟") || desc.contains("兄长")) return "male";
        if (desc.contains("女主") || desc.contains("女配") || desc.contains("女性") || desc.contains("女生")
                || desc.contains("少女") || desc.contains("女孩") || desc.contains("姑娘")
                || desc.contains("丫头") || desc.contains("仙子") || desc.contains("母亲")
                || desc.contains("丈夫") || desc.contains("夫君") || desc.contains("相公")
                || desc.contains("女儿") || desc.contains("姐姐") || desc.contains("妹妹")
                || desc.contains("师姐") || desc.contains("师妹") || desc.contains("师娘")) return "female";
        return "";
    }

    private static void applyRelationHint(Entry e, Map<String, String> hints) {
        if (e == null || !e.gender.isEmpty() || hints == null || hints.isEmpty()) return;
        String g = hints.get(e.name);
        if (!TextUtils.isEmpty(g)) e.gender = g;
    }

    private static Map<String, String> collectRelationGenderHints(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null) return out;
        String tail = "(?=[，。；、\\s]|育有|与|和|$|的)";
        addHints(out, text, "(?:妻子|老婆|夫人)(?:为|是|叫)?([\\u4e00-\\u9fa5]{2,4}?)" + tail, "female");
        addHints(out, text, "(?:育有一女|女儿)(?:为|是|叫)?([\\u4e00-\\u9fa5]{2,4}?)" + tail, "female");
        addHints(out, text, "(?:丈夫|老公|相公|夫君)(?:为|是|叫)?([\\u4e00-\\u9fa5]{2,4}?)" + tail, "male");
        addHints(out, text, "(?:育有一子|儿子)(?:为|是|叫)?([\\u4e00-\\u9fa5]{2,4}?)" + tail, "male");
        return out;
    }

    private static void addHints(Map<String, String> out, String text, String regex, String gender) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(regex).matcher(text);
            while (m.find()) {
                String name = m.group(1);
                if (name == null) continue;
                name = name.replaceAll("[的了和与及，。；、）)]+$", "");
                if (name.length() >= 2 && name.length() <= 4) out.put(name, gender);
            }
        } catch (Throwable ignored) {}
    }

    private static Entry feed(String head) {
        if (head == null) return null;
        String s = head.trim();
        Entry e = new Entry();
        // 名字后面直接跟括号标注：月莺（女）
        int p1 = s.indexOf('（');
        int p2 = s.indexOf('(');
        int idx = p1 >= 0 ? p1 : (p2 >= 0 ? p2 : -1);
        if (idx > 0) {
            String marker = s.substring(idx + 1);
            marker = marker.replace("）", "").replace(")", "").trim();
            s = s.substring(0, idx).trim();
            applyMarker(e, marker);
        }
        String clean = RoleNameSanitizer.sanitize(s);
        if (clean.isEmpty() || clean.length() < 2) return null;
        if (isPronoun(clean)) return null;
        e.name = clean;
        // 名字本身带亲属称谓时的性别线索：李父/李母、三姐/三弟等
        if (e.gender.isEmpty()) {
            if (clean.endsWith("父") || clean.endsWith("爹") || clean.endsWith("哥")
                    || clean.endsWith("弟") || clean.endsWith("叔") || clean.endsWith("伯")
                    || clean.endsWith("爷")) e.gender = "male";
            else if (clean.endsWith("母") || clean.endsWith("娘") || clean.endsWith("姐")
                    || clean.endsWith("妹") || clean.endsWith("嫂") || clean.endsWith("婆")
                    || clean.endsWith("姑")) e.gender = "female";
        }
        if (e.ageGroup.isEmpty() && (clean.endsWith("长老") || clean.contains("殿主"))) e.ageGroup = "elder";
        return e;
    }

    /** 属性词判定：男/女/男主/女主/主角/配角/老年/中年/青年/少年/儿童… */
    static boolean isMarker(String token) {
        if (token == null) return false;
        String m = token.trim().replace("（）", "").replace("()", "");
        if (m.isEmpty() || m.length() > 4) return false;
        if (m.equals("男") || m.equals("女")) return true;
        if (m.contains("男主") || m.contains("女主") || m.contains("主角") || m.contains("配角")) return true;
        if (m.contains("男配") || m.contains("女配") || m.contains("反派") || m.contains("龙套")) return true;
        if (m.contains("老年") || m.contains("中年") || m.contains("青年") || m.contains("少年")
                || m.contains("少女") || m.contains("儿童") || m.contains("小孩")) return true;
        return false;
    }

    private static void applyMarker(Entry e, String marker) {
        if (marker == null) return;
        String m = marker.trim().replace("（）", "").replace("()", "");
        if (m.isEmpty()) return;
        if (m.contains("女") || "female".equalsIgnoreCase(m)) e.gender = "female";
        else if (m.contains("男") || "male".equalsIgnoreCase(m)) e.gender = "male";
        if (m.contains("老") || m.contains("老年")) e.ageGroup = "elder";
        else if (m.contains("中年") || m.contains("叔") || m.contains("婶")) e.ageGroup = "middle";
        else if (m.contains("童") || m.contains("少年") || m.contains("小孩")) e.ageGroup = "child";
        else if (m.contains("青年") || m.contains("少女")) e.ageGroup = "young";
        if (m.contains("主角") || m.contains("男主") || m.contains("女主")) {
            e.traits = e.traits.isEmpty() ? "主角" : e.traits + ",主角";
        } else if (m.contains("配角") || m.contains("次")) {
            e.traits = e.traits.isEmpty() ? "配角" : e.traits + ",配角";
        }
    }

    private static boolean isPronoun(String name) {
        switch (name) {
            case "我": case "你": case "他": case "她": case "它":
            case "我们": case "你们": case "他们": case "她们":
            case "大家": case "众人": case "所有人": case "有人":
                return true;
            default:
                return false;
        }
    }
}
