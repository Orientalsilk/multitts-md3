package org.nobody.multitts.cloud;

import android.content.Context;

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

    private static final class Entry {
        String name = "";
        String gender = "";
        String ageGroup = "";
        String traits = "";
    }

    static List<Entry> parse(String raw) {
        List<Entry> out = new ArrayList<>();
        if (raw == null) return out;
        String text = raw.replace('\r', '\n');
        // 一行可以写多个人，逗号/顿号/分号/空格都算分隔
        String[] chunks = text.split("[\\n,，、;；\\t]+");
        for (String chunk : chunks) {
            String token = chunk == null ? "" : chunk.trim();
            if (token.isEmpty()) continue;
            // 空格既可能是"名字 属性"，也可能是"名字 名字 名字"，逐个判断
            String[] parts = token.split("\\s+");
            Entry cur = feed(parts[0]);
            for (int i = 1; i < parts.length; i++) {
                String p = parts[i];
                if (p == null || p.isEmpty()) continue;
                if (isMarker(p)) {
                    if (cur != null) applyMarker(cur, p);
                } else {
                    if (cur != null && !cur.name.isEmpty()) out.add(cur);
                    cur = feed(p);
                }
            }
            if (cur != null && !cur.name.isEmpty()) out.add(cur);
        }
        return out;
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
