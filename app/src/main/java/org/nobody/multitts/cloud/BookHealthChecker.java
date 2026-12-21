package org.nobody.multitts.cloud;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入前的体检 + 撞音检测。
 *
 * <p>一本书几十个角色，光看分配表看不出问题：两个主角分到同一个音色、某位角色缺性别只能落到默认音色、
 * 别名互相打架、名字里混了正则字符。这些都会在朗读时变成"忽男忽女""同一个人两个声音"。
 * 这里在写入前后各算一遍，直接给中文结论，不需要跑一遍全书。
 */
public final class BookHealthChecker {

    public static final class Report {
        public int roles;
        public int missingGender;
        public int missingAge;
        public int voiceClashes;          // 一本书内多个角色共用同一音色
        public int aliasConflicts;        // 同一别名指向不同角色
        public int badNames;              // 名字不可编译成正则
        public int crossBook;             // 同名角色已绑在别的书上
        public final List<String> details = new ArrayList<>();

        public boolean healthy() {
            return voiceClashes == 0 && aliasConflicts == 0 && badNames == 0;
        }

        public String summary() {
            if (roles == 0) return "本书还没有角色表";
            StringBuilder sb = new StringBuilder();
            sb.append("角色 ").append(roles).append(" 位");
            if (voiceClashes > 0) sb.append("；撞音 ").append(voiceClashes).append(" 处");
            if (aliasConflicts > 0) sb.append("；别名打架 ").append(aliasConflicts).append(" 处");
            if (badNames > 0) sb.append("；名字异常 ").append(badNames).append(" 个");
            if (missingGender > 0) sb.append("；缺性别 ").append(missingGender).append(" 位");
            if (missingAge > 0) sb.append("；缺年龄 ").append(missingAge).append(" 位");
            if (crossBook > 0) sb.append("；跨书重名 ").append(crossBook).append(" 个");
            if (healthy() && missingGender == 0 && missingAge == 0) sb.append("；未发现问题");
            return sb.toString();
        }
    }

    private BookHealthChecker() {
    }

    public static Report check(String book, List<BookRoleScanner.RoleCandidate> roles) {
        Report r = new Report();
        if (roles == null || roles.isEmpty()) return r;
        r.roles = roles.size();

        Map<String, String> aliasOwner = new HashMap<>();
        Map<String, List<String>> byVoice = new LinkedHashMap<>();

        for (BookRoleScanner.RoleCandidate rc : roles) {
            if (rc == null) continue;
            if (rc.gender == null || rc.gender.trim().isEmpty()) r.missingGender++;
            if (rc.ageGroup == null || rc.ageGroup.trim().isEmpty()) r.missingAge++;
            if (!RoleNameSanitizer.isCompilableRegex(rc.buildRegex())) {
                r.badNames++;
                r.details.add("名字异常：" + rc.name + "（含正则特殊字符，已自动清洗）");
            }
            String v = rc.voiceId == null ? "" : rc.voiceId.trim();
            if (!v.isEmpty()) {
                List<String> owners = byVoice.get(v);
                if (owners == null) {
                    owners = new ArrayList<>();
                    byVoice.put(v, owners);
                }
                owners.add(rc.name);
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

        for (Map.Entry<String, List<String>> e : byVoice.entrySet()) {
            if (e.getValue().size() > 1) {
                r.voiceClashes++;
                r.details.add("撞音：" + join(e.getValue()) + " 都用音色 " + shortVoice(e.getKey()));
            }
        }

        if (book != null && !book.trim().isEmpty()) {
            r.crossBook = countCrossBook(book, roles);
            if (r.crossBook > 0) {
                r.details.add("有 " + r.crossBook + " 位角色在别的书里已绑定音色（本包按书隔离，不会互相覆盖）");
            }
        }
        return r;
    }

    private static int countCrossBook(String book, List<BookRoleScanner.RoleCandidate> roles) {
        int n = 0;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Method getAll = null;
            for (Method m : vpCls.getMethods()) {
                if (m.getName().equals("getAll") || m.getName().equals("all")) {
                    getAll = m;
                    break;
                }
            }
            if (getAll == null) return 0;
            Object all = getAll.invoke(null);
            if (!(all instanceof java.util.Collection)) return 0;
            String selfPrefix = AudioPostProcessCallback.formatBookGroupPrefix(book);
            java.util.Set<String> selfNames = new java.util.HashSet<>();
            for (BookRoleScanner.RoleCandidate rc : roles) {
                if (rc != null && rc.name != null) selfNames.add(rc.name);
            }
            java.util.Set<String> hit = new java.util.HashSet<>();
            for (Object o : (java.util.Collection<?>) all) {
                if (o == null) continue;
                String key = String.valueOf(o);
                if (key.startsWith(selfPrefix)) continue;
                if (key.indexOf('《') < 0) continue;
                for (String nm : selfNames) {
                    if (key.endsWith("+" + nm) || key.endsWith(nm)) hit.add(nm);
                }
            }
            n = hit.size();
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String shortVoice(String id) {
        if (id.length() <= 12) return id;
        return id.substring(0, 12) + "…";
    }

    public static void showDialog(android.app.Activity activity, String book, List<BookRoleScanner.RoleCandidate> roles) {
        if (activity == null || activity.isFinishing()) return;
        Report r = check(book, roles);
        StringBuilder sb = new StringBuilder();
        sb.append("《").append(book == null ? "未命名" : book).append("》\n");
        sb.append(r.summary()).append("\n");
        if (!r.details.isEmpty()) {
            sb.append("\n");
            int n = 0;
            for (String d : r.details) {
                sb.append("· ").append(d).append("\n");
                if (++n >= 12) {
                    sb.append("…共 ").append(r.details.size()).append(" 条\n");
                    break;
                }
            }
        }
        if (r.healthy() && r.details.isEmpty()) {
            sb.append("\n可以直接听，不用再调。");
        }
        final android.app.Activity act = activity;
        final String bookName = book;
        final List<BookRoleScanner.RoleCandidate> roleList = roles;
        final Runnable fixClashAction = () -> {
            int n = fixClashes(act, bookName, roleList);
            String note = consumeFixNote();
            String msg = n > 0 ? ("已换掉 " + n + " 处撞音，下一句起生效") : "没找到合适的替换音色，请到分配表手动选";
            if (!note.isEmpty()) msg = msg + "；" + note;
            android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_LONG).show();
        };
        if (r.voiceClashes > 0) {
            org.nobody.multitts.cloud.ui.CloudThemeHelper.showMessage(act, "本书体检", sb.toString().trim(),
                    new org.nobody.multitts.cloud.ui.CloudThemeHelper.MsgAction("一键换掉撞音", true, fixClashAction),
                    new org.nobody.multitts.cloud.ui.CloudThemeHelper.MsgAction("知道了", false, null));
        } else {
            org.nobody.multitts.cloud.ui.CloudThemeHelper.alert(act, "本书体检", sb.toString().trim());
        }
    }


    /** 读本书已绑定的 角色→音色。 */
    public static Map<String, String> loadBookBindings(String book) {
        Map<String, String> out = new LinkedHashMap<>();
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(book);
        if (prefix.isEmpty()) return out;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof java.util.List) {
                for (Object item : (java.util.List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (p == null || !p.startsWith(prefix + "+")) continue;
                    String role = p.substring((prefix + "+").length());
                    if (!role.isEmpty()) out.put(role, v == null ? "" : v);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean setBookVoice(String book, String role, String oldVoice, String newVoice) {
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(book);
        if (prefix.isEmpty() || role == null || role.isEmpty() || newVoice == null || newVoice.isEmpty()) return false;
        String personKey = prefix + "+" + role;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            // 顺序很重要：先加新的，确认读得回来，再删旧的。中途失败也不会两头空。
            Object vp = vpCls.getConstructor(String.class, String.class).newInstance(personKey, newVoice);
            // add() 内部走 Room 的 voicePairDao 写入（自带持久化），没有"内存态待保存"这一步，save(List) 不需要也不该调。
            // 先加新：这一步抛异常就直接返回，旧绑定还在，不会两头空。
            vpCls.getMethod("add", vpCls).invoke(null, vp);
            // 新绑定写成功后再删旧的，最多短暂两条，重启也只会留新的
            if (oldVoice != null && !oldVoice.isEmpty() && !oldVoice.equals(newVoice)) {
                try {
                    HostBridge.deleteVoicePairNoVerify(personKey, oldVoice);
                } catch (Throwable tDel) {
                    lastFixNote = "新音色已生效，旧绑定没删掉，回来手动删一下（" + role + "）";
                }
            }
            HostBridge.putRoleMemoryCache(personKey, newVoice);
            DialogueContextTracker.invalidateVoicePairCache();
            return true;
        } catch (Throwable t) {
            lastFixNote = "换音色失败：" + t.getClass().getSimpleName();
            return false;
        }
    }

    /** 最近一次换音色的补充说明（保存失败、回滚原因等），给 Toast 用。 */
    private static volatile String lastFixNote = "";

    public static String consumeFixNote() {
        String n = lastFixNote;
        lastFixNote = "";
        return n == null ? "" : n;
    }

    /**
     * 一键把撞音改掉：同一音色被多个角色占用时，保留第一个，其余换成本书没用过、同性别同年龄段的音色。
     * 不动播放链路，只改分配表。
     */
    public static int fixClashes(Context ctx, String book, List<BookRoleScanner.RoleCandidate> roles) {
        if (ctx == null || book == null || book.trim().isEmpty()) return 0;
        Map<String, String> bindings = loadBookBindings(book);
        if (bindings.isEmpty()) return 0;
        List<RoleTemplateHelper.SpeakerInfo> pool = RoleTemplateHelper.loadAllSpeakers(ctx);
        if (pool == null || pool.isEmpty()) return 0;

        Map<String, String> voiceOwner = new LinkedHashMap<>();
        java.util.Set<String> usedVoices = new java.util.HashSet<>(bindings.values());
        int changed = 0;
        for (Map.Entry<String, String> e : bindings.entrySet()) {
            String role = e.getKey();
            String voice = e.getValue();
            if (voice == null || voice.isEmpty()) continue;
            if (!voiceOwner.containsKey(voice)) {
                voiceOwner.put(voice, role);
                continue;
            }
            String gender = "";
            String age = "";
            if (roles != null) {
                for (BookRoleScanner.RoleCandidate rc : roles) {
                    if (rc != null && role.equals(rc.name)) {
                        gender = rc.gender == null ? "" : rc.gender;
                        age = rc.ageGroup == null ? "" : rc.ageGroup;
                        break;
                    }
                }
            }
            RoleTemplateHelper.SpeakerInfo alt = RoleTemplateHelper.pickSpeakerForCategory(pool, gender, age, usedVoices, "");
            if (alt == null) {
                alt = RoleTemplateHelper.pickSpeakerForCategory(pool, gender, age, null, "");
            }
            if (alt == null || alt.id == null || alt.id.equals(voice)) continue;
            if (setBookVoice(book, role, voice, alt.id)) {
                usedVoices.add(alt.id);
                voiceOwner.put(alt.id, role);
                changed++;
            }
        }
        return changed;
    }
}
