package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.RoleNameSanitizer;
import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.nobody.multitts.cloud.core.ClipboardRoleParsePolicy;

/**
 * 粘贴补人名：把剪贴板里的一串人名快速补进当前这本书的分配表。
 *
 * <p>解析规则已抽到 {@link ClipboardRoleParsePolicy}；本类保留原有入口并负责读写宿主角色表/音色池。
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

    static final class Entry extends ClipboardRoleParsePolicy.Entry {
    }

    static List<Entry> parse(String raw) {
        List<ClipboardRoleParsePolicy.Entry> parsed = ClipboardRoleParsePolicy.parse(raw);
        List<Entry> out = new ArrayList<>(parsed.size());
        for (ClipboardRoleParsePolicy.Entry src : parsed) {
            Entry e = new Entry();
            e.name = src.name;
            e.gender = src.gender;
            e.ageGroup = src.ageGroup;
            e.traits = src.traits;
            out.add(e);
        }
        return out;
    }

    static boolean isSectionHeader(String line) {
        return ClipboardRoleParsePolicy.isSectionHeader(line);
    }

    static String inferGenderFromText(String desc) {
        return ClipboardRoleParsePolicy.inferGenderFromText(desc);
    }

    static boolean isMarker(String token) {
        return ClipboardRoleParsePolicy.isMarker(token);
    }
}
