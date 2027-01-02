package org.nobody.multitts.cloud.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * fix160：对白块补位的纯规划模块，同时产出"音色 + 角色"。
 *
 * <p>旧实现补位后只回写音色，再拿音色 ID 回到全局 A/B 槽位反查角色名；
 * 一旦通用兜底发音人恰好与 A/B 槽位同 ID，就会被写成伪角色并污染后续归属。
 * 现在角色只沿证据传播：块内已有段落的角色提示、块外锚点/第二候选各自来源上记录的
 * 角色；同一音色在本块对应多个角色时视为冲突，明确不写角色。</p>
 */
public class DialogueFillPlanner {

    public static final class Plan {
        public final String[] voices;
        public final String[] roles;

        public Plan(String[] voices, String[] roles) {
            this.voices = voices;
            this.roles = roles;
        }
    }

    /** 同一音色在证据里对应多个角色时的占位标记：该音色不写任何角色。 */
    public static final String CONFLICT = "\u0000";

    protected DialogueFillPlanner() {}

    public static Plan plan(String[] voices, Map<String, String> blockRoleEvidence,
                            String anchor, String anchorRole, String alt, String altRole,
                            boolean anchorAtTail) {
        if (voices == null || voices.length == 0) {
            return new Plan(voices, voices == null ? null : new String[0]);
        }
        Map<String, String> roleByVoice = new HashMap<>();
        Set<String> conflicts = new HashSet<>();
        if (blockRoleEvidence != null) {
            for (Map.Entry<String, String> e : blockRoleEvidence.entrySet()) {
                putEvidence(roleByVoice, conflicts, e.getKey(), e.getValue());
            }
        }
        putEvidence(roleByVoice, conflicts, anchor, anchorRole);
        putEvidence(roleByVoice, conflicts, alt, altRole);

        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (String v : voices) if (!isEmptyStr(v)) distinct.add(v);
        if (distinct.size() >= 3) {
            String[] roles = new String[voices.length];
            for (int i = 0; i < voices.length; i++) roles[i] = roleFor(roleByVoice, conflicts, voices[i]);
            return new Plan(voices.clone(), roles);
        }

        String first;
        String second = null;
        if (distinct.size() == 2) {
            Iterator<String> it = distinct.iterator();
            first = it.next();
            second = it.next();
        } else if (distinct.size() == 1) {
            first = distinct.iterator().next();
            if (!isEmptyStr(alt) && !alt.equals(first)) second = alt;
        } else {
            if (isEmptyStr(anchor)) return new Plan(voices.clone(), new String[voices.length]);
            first = anchor;
            if (!isEmptyStr(alt) && !alt.equals(first)) second = alt;
        }

        String[] out = voices.clone();
        int lastKnown = -1;
        for (int i = 0; i < out.length; i++) if (!isEmptyStr(out[i])) lastKnown = i;

        if (lastKnown < 0) {
            if (anchorAtTail) {
                String cur = first;
                for (int i = out.length - 1; i >= 0; i--) {
                    out[i] = cur;
                    cur = alternateOf(cur, first, second);
                }
            } else {
                String cur = first;
                for (int i = 0; i < out.length; i++) {
                    out[i] = cur;
                    cur = alternateOf(cur, first, second);
                }
            }
        } else {
            String cur = out[lastKnown];
            for (int i = lastKnown + 1; i < out.length; i++) {
                if (!isEmptyStr(out[i])) {
                    cur = out[i];
                    continue;
                }
                cur = alternateOf(cur, first, second);
                out[i] = cur;
            }
            cur = out[lastKnown];
            for (int i = lastKnown - 1; i >= 0; i--) {
                if (!isEmptyStr(out[i])) {
                    cur = out[i];
                    continue;
                }
                cur = alternateOf(cur, first, second);
                out[i] = cur;
            }
        }

        String[] roles = new String[out.length];
        for (int i = 0; i < out.length; i++) roles[i] = roleFor(roleByVoice, conflicts, out[i]);
        return new Plan(out, roles);
    }

    public static String alternateOf(String cur, String first, String second) {
        if (isEmptyStr(second) || first == null) return first;
        return first.equals(cur) ? second : first;
    }

    private static void putEvidence(Map<String, String> roleByVoice, Set<String> conflicts,
                                    String voice, String role) {
        if (isEmptyStr(voice) || isEmptyStr(role)) return;
        if (CONFLICT.equals(role)) {
            conflicts.add(voice);
            roleByVoice.remove(voice);
            return;
        }
        if (conflicts.contains(voice)) return;
        String old = roleByVoice.get(voice);
        if (old == null) {
            roleByVoice.put(voice, role);
        } else if (!old.equals(role)) {
            conflicts.add(voice);
            roleByVoice.remove(voice);
        }
    }

    private static String roleFor(Map<String, String> roleByVoice, Set<String> conflicts, String voice) {
        if (isEmptyStr(voice) || conflicts.contains(voice)) return "";
        String role = roleByVoice.get(voice);
        return role == null ? "" : role;
    }

    private static boolean isEmptyStr(String s) {
        return s == null || s.isEmpty();
    }
}
