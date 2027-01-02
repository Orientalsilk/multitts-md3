package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 导入前角色表体检的纯逻辑：撞音、别名冲突、名字异常、缺字段与跨书重名。
 */
public final class BookHealthPolicy {

    private BookHealthPolicy() {
    }

    public static class Report {
        public int roles;
        public int missingGender;
        public int missingAge;
        public int voiceClashes;
        public int sharedVoices;
        public int aliasConflicts;
        public int badNames;
        public int crossBook;
        public final List<String> details = new ArrayList<>();

        public boolean healthy() {
            return voiceClashes == 0 && aliasConflicts == 0 && badNames == 0;
        }

        public String summary() {
            if (roles == 0) return "本书还没有角色表";
            StringBuilder sb = new StringBuilder();
            sb.append("角色 ").append(roles).append(" 位");
            if (voiceClashes > 0) sb.append("；核心撞音 ").append(voiceClashes).append(" 处");
            if (sharedVoices > 0) sb.append("；龙套共享 ").append(sharedVoices).append(" 组（正常）");
            if (aliasConflicts > 0) sb.append("；别名打架 ").append(aliasConflicts).append(" 处");
            if (badNames > 0) sb.append("；名字异常 ").append(badNames).append(" 个");
            if (missingGender > 0) sb.append("；缺性别 ").append(missingGender).append(" 位");
            if (missingAge > 0) sb.append("；缺年龄 ").append(missingAge).append(" 位");
            if (crossBook > 0) sb.append("；跨书重名 ").append(crossBook).append(" 个");
            if (healthy() && missingGender == 0 && missingAge == 0) sb.append("；未发现问题");
            return sb.toString();
        }
    }

    public static final class RoleFacts {
        public final String name;
        public final String gender;
        public final String ageGroup;
        public final String voiceId;
        public final List<String> aliases;
        public final boolean regexCompilable;
        public final boolean core;

        public RoleFacts(String name, String gender, String ageGroup, String voiceId,
                         List<String> aliases, boolean regexCompilable, boolean core) {
            this.name = name;
            this.gender = gender;
            this.ageGroup = ageGroup;
            this.voiceId = voiceId;
            this.aliases = aliases;
            this.regexCompilable = regexCompilable;
            this.core = core;
        }
    }

    public static void evaluate(Report r, List<RoleFacts> roles) {
        if (r == null) return;
        if (roles == null || roles.isEmpty()) {
            r.roles = 0;
            return;
        }
        r.roles = roles.size();

        Map<String, String> aliasOwner = new HashMap<>();
        Map<String, List<RoleFacts>> byVoice = new LinkedHashMap<>();

        for (RoleFacts rc : roles) {
            if (rc == null) continue;
            if (rc.gender == null || rc.gender.trim().isEmpty()) r.missingGender++;
            if (rc.ageGroup == null || rc.ageGroup.trim().isEmpty()) r.missingAge++;
            if (!rc.regexCompilable) {
                r.badNames++;
                r.details.add("名字异常：" + rc.name + "（含正则特殊字符，已自动清洗）");
            }
            String v = rc.voiceId == null ? "" : rc.voiceId.trim();
            if (!v.isEmpty()) {
                List<RoleFacts> owners = byVoice.get(v);
                if (owners == null) {
                    owners = new ArrayList<>();
                    byVoice.put(v, owners);
                }
                owners.add(rc);
            }
            if (rc.aliases != null) {
                for (String a : rc.aliases) {
                    if (a == null || a.trim().isEmpty()) continue;
                    String prev = aliasOwner.put(a.trim(), rc.name);
                    if (prev != null && !prev.equals(rc.name)) {
                        r.aliasConflicts++;
                        r.details.add("别名「" + a + "」同时指向 " + prev + " 和 " + rc.name);
                    }
                }
            }
        }

        for (Map.Entry<String, List<RoleFacts>> e : byVoice.entrySet()) {
            List<RoleFacts> owners = e.getValue();
            if (owners == null || owners.size() <= 1) continue;
            boolean hasCore = false;
            List<String> names = new ArrayList<>();
            for (RoleFacts rc : owners) {
                if (rc == null) continue;
                names.add(rc.name);
                if (rc.core) hasCore = true;
            }
            if (hasCore) {
                r.voiceClashes++;
                r.details.add("核心撞音：" + join(names) + " 共用音色 " + shortVoice(e.getKey()));
            } else {
                r.sharedVoices++;
            }
        }
    }

    public static int countCrossBook(String selfPrefix, Collection<String> selfNames, Collection<String> allKeys) {
        if (allKeys == null || selfNames == null) return 0;
        Set<String> names = new HashSet<>();
        for (String nm : selfNames) {
            if (nm != null) names.add(nm);
        }
        Set<String> hit = new HashSet<>();
        String prefix = selfPrefix == null ? "" : selfPrefix;
        for (String key : allKeys) {
            if (key == null) continue;
            if (key.startsWith(prefix)) continue;
            if (key.indexOf('《') < 0) continue;
            for (String nm : names) {
                if (key.endsWith("+" + nm) || key.endsWith(nm)) hit.add(nm);
            }
        }
        return hit.size();
    }

    public static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    public static String shortVoice(String id) {
        if (id == null) return "";
        if (id.length() <= 12) return id;
        return id.substring(0, 12) + "…";
    }
}
