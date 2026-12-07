package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨句对话状态机 + 表强调双引号过滤 + 内心独白过滤 + 无引号“XXX道：…”自动拆分：
 * 注意宿主 S6/c 字段约定：b = true 表示对话，b = false 表示旁白。
 */
public final class DialogueContextTracker {

    private static final long SESSION_TIMEOUT_MS = 25_000L;
    private static final int SCENE_BREAK_NARRATION_LEN = 80;
    private static final int MAX_RECENT_SPEAKERS = 4;

    private static final Pattern END_SPEECH_PUNC = Pattern.compile(".*[。！？…?!~]$");
    private static final Pattern PREV_SPEECH_CUE = Pattern.compile(".*(?:说|道|问|喊|叫|笑|骂|答|回|哼|叹|喝|吟|念|嚷|哭|喃|低声|冷声|轻声|大声|怒)[：:，,]?$");
    private static final Pattern PREV_THOUGHT_CUE = Pattern.compile(".*(?:心想|暗想|暗道|暗忖|心道|思忖|默念|嘀咕|心下|心中|脑中|心头|暗自|不禁想)(?:道)?[：:，,]?$");
    private static final Pattern PREV_EMPHASIS_CUE = Pattern.compile(".*(?:的|这|那|所谓|称为|叫做|名叫|号称|号|一句|二字|两字|一词|之为|是为|视为|当作|当成|成为|变成|仿佛|犹如|宛如|像是|像)$");
    private static final Pattern NEXT_EMPHASIS_CUE = Pattern.compile("^(?:的|二字|两字|一词|这|之|等|般|似的|一样|一般|名号|功法|神通|称号|境界).*");
    private static final Pattern EXTRACT_PREV_SPEAKER = Pattern.compile("(?:^|[，。！？；：\\s])(?:轻声|低声|大声|冷声|沉声|笑着|冷笑|淡淡|缓缓|微)?([\\u4e00-\\u9fa5]{2,4}?)(?:笑着|冷笑|沉声|轻声|低声|大声|冷声|怒|叹|微|淡淡|缓缓)?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|道|说|问|喊|叫|叹)[：:，,]?$");
    private static final Pattern UNQUOTED_DIALOGUE_SPLIT = Pattern.compile("^(.{2,40}?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|低声道|大声道|怒道|道|说|问|喊|叫|叹)[：:])\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern CHAPTER_BREAK = Pattern.compile("^(?:第[一二三四五六七八九十百千万零0-9]+[章节回卷集篇].*|序章.*|楔子.*|尾声.*|番外.*|(?i)Chapter\\s*\\d+.*|[*=\\-—]{3,})$");

    private static String sSpeakerA = null;
    private static String sSpeakerB = null;
    private static String sLastDialogueSpeaker = null;
    private static String sLastNarrationText = null;
    private static long sLastTimeMs = 0L;
    private static final List<String> RECENT_SPEAKERS = new ArrayList<>();

    private static volatile java.util.Map<String, String> sVoicePairByPureName = new java.util.HashMap<>();
    private static volatile long sVoicePairLoadMs = 0L;

    private DialogueContextTracker() {}

    public static void invalidateVoicePairCache() {
        sVoicePairLoadMs = 0L;
    }

    public static synchronized void reset() {
        sSpeakerA = null;
        sSpeakerB = null;
        sLastDialogueSpeaker = null;
        sLastNarrationText = null;
        sLastTimeMs = 0L;
        RECENT_SPEAKERS.clear();
    }

    public static synchronized String getTrackerSummary() {
        if (sSpeakerA == null && sSpeakerB == null && RECENT_SPEAKERS.isEmpty()) {
            return "当前无活跃对话记忆（旁白/新场景状态）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前双人交替对: [")
                .append(sSpeakerA != null ? sSpeakerA : "-")
                .append(" ↔ ")
                .append(sSpeakerB != null ? sSpeakerB : "-")
                .append("]");
        if (sLastDialogueSpeaker != null) {
            sb.append(" | 上句说话人: ").append(sLastDialogueSpeaker);
        }
        if (!RECENT_SPEAKERS.isEmpty()) {
            sb.append("\n最近活跃角色: ");
            for (int i = 0; i < RECENT_SPEAKERS.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(RECENT_SPEAKERS.get(i));
            }
        }
        return sb.toString();
    }

    public static boolean isChapterBreak(String text) {
        if (text == null) return false;
        String t = text.trim();
        return !t.isEmpty() && t.length() <= 45 && CHAPTER_BREAK.matcher(t).matches();
    }

    public static boolean isInnerThoughtCue(String prevText) {
        if (prevText == null) return false;
        String t = prevText.trim();
        return !t.isEmpty() && PREV_THOUGHT_CUE.matcher(t).matches();
    }

    public static String extractSpeakerNameFromPrev(String prevText) {
        if (prevText == null) return null;
        String t = prevText.trim();
        if (t.isEmpty()) return null;
        Matcher m = EXTRACT_PREV_SPEAKER.matcher(t);
        if (m.find()) {
            String cand = m.group(1);
            if (BackgroundRoleAnalyzer.isValidRoleName(cand)) {
                return cand;
            }
        }
        return null;
    }

    private static java.util.Map<String, String> getVoicePairByPureName() {
        long now = System.currentTimeMillis();
        if (now - sVoicePairLoadMs < 5000L && !sVoicePairByPureName.isEmpty()) {
            return sVoicePairByPureName;
        }
        java.util.Map<String, String> map = new java.util.HashMap<>();
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (TextUtils.isEmpty(p) || TextUtils.isEmpty(v)) continue;
                    map.put(p, v);
                    int plus = p.indexOf('+');
                    if (plus >= 0 && plus + 1 < p.length()) {
                        String pure = p.substring(plus + 1);
                        if (p.startsWith(BackgroundRoleAnalyzer.AUTO_PREFIX + "+") || !map.containsKey(pure)) {
                            map.put(pure, v);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        sVoicePairByPureName = map;
        sVoicePairLoadMs = now;
        return map;
    }

    private static String resolveMappedVoiceForRole(String roleName) {
        if (TextUtils.isEmpty(roleName)) return null;
        try {
            Class<?> oj = Class.forName("O6.j");
            String voice = null;
            try {
                Object gRes = oj.getMethod("g", String.class, String.class).invoke(null, roleName, "");
                if (gRes instanceof String && !TextUtils.isEmpty((String) gRes)) {
                    voice = (String) gRes;
                }
            } catch (Throwable ignored) {}
            if (TextUtils.isEmpty(voice)) {
                try {
                    Object iRes = oj.getMethod("i", String.class).invoke(null, roleName);
                    if (iRes instanceof String && !TextUtils.isEmpty((String) iRes)) {
                        voice = (String) iRes;
                    }
                } catch (Throwable ignored) {}
            }
            if (TextUtils.isEmpty(voice)) {
                voice = getVoicePairByPureName().get(roleName);
            }
            if (TextUtils.isEmpty(voice)) return null;
            Class<?> qb = Class.forName("Q6.b");
            Object spk = qb.getMethod("b", String.class).invoke(null, voice);
            return spk != null ? voice : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void splitUnquotedDialogues(List rawList) {
        if (rawList == null || rawList.isEmpty()) return;
        try {
            Class<?> sc = rawList.get(0).getClass();
            Constructor<?> ctor = sc.getConstructor(StringBuilder.class, boolean.class, boolean.class);
            Field fB = sc.getField("b");
            Field fD = sc.getField("d");
            for (int i = 0; i < rawList.size(); i++) {
                Object seg = rawList.get(i);
                if (seg == null) continue;
                boolean isDialogue = fB.getBoolean(seg);
                if (isDialogue) continue;
                String text = (String) fD.get(seg);
                if (TextUtils.isEmpty(text)) continue;
                Matcher m = UNQUOTED_DIALOGUE_SPLIT.matcher(text.trim());
                if (m.matches()) {
                    String prefixNarration = m.group(1);
                    String spokenBody = m.group(2);
                    if (!TextUtils.isEmpty(prefixNarration) && !TextUtils.isEmpty(spokenBody)
                            && !isInnerThoughtCue(prefixNarration)) {
                        fD.set(seg, prefixNarration);
                        Object dlgSeg = ctor.newInstance(new StringBuilder(spokenBody), true, true);
                        rawList.add(i + 1, dlgSeg);
                        i++;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void enhanceSegments(Context ctx, List<?> segments) {
        if (segments == null || segments.isEmpty()) return;
        boolean filterEmphasis = ctx == null || AudioPostProcessCallback.isFilterEmphasisQuotesEnabled(ctx);
        boolean trackDialogue = ctx == null || AudioPostProcessCallback.isDialogueTrackerEnabled(ctx);
        if (!filterEmphasis && !trackDialogue) return;

        long now = System.currentTimeMillis();
        if (sLastTimeMs > 0L && (now - sLastTimeMs) > SESSION_TIMEOUT_MS) {
            reset();
        }
        sLastTimeMs = now;

        if (trackDialogue) {
            splitUnquotedDialogues(segments);
        }

        int n = segments.size();
        for (int i = 0; i < n; i++) {
            Object seg = segments.get(i);
            if (seg == null) continue;
            try {
                Class<?> sc = seg.getClass();
                Field fB = sc.getField("b"); // true = dialogue, false = narration
                Field fC = sc.getField("c"); // true = ignore explicitSpk
                Field fD = sc.getField("d"); // segText
                Field fE = sc.getField("e"); // explicitSpk name
                boolean isDialogue = fB.getBoolean(seg);
                String segText = (String) fD.get(seg);

                if (!isDialogue) {
                    String trimmed = segText != null ? segText.trim() : "";
                    if (isChapterBreak(trimmed) || trimmed.length() > SCENE_BREAK_NARRATION_LEN) {
                        reset();
                        sLastTimeMs = now;
                    }
                    if (!trimmed.isEmpty()) {
                        sLastNarrationText = trimmed;
                    }
                    continue;
                }

                String prevText = getSegText(segments, i - 1);
                if (TextUtils.isEmpty(prevText) && i == 0 && !TextUtils.isEmpty(sLastNarrationText)) {
                    prevText = sLastNarrationText;
                }
                String nextText = getSegText(segments, i + 1);
                boolean prevWasNarration = (i == 0 && !TextUtils.isEmpty(sLastNarrationText)) || (i > 0 && !isSegDialogue(segments, i - 1));

                if (filterEmphasis && isLikelyEmphasisQuote(segText, prevText, nextText, prevWasNarration)) {
                    fB.setBoolean(seg, false); // back to narration
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    continue;
                }

                if (!trackDialogue) continue;
                boolean ignoreExplicit = fC.getBoolean(seg);
                String explicitSpk = (String) fE.get(seg);

                if (isInnerThoughtCue(prevText) && TextUtils.isEmpty(explicitSpk)) {
                    fB.setBoolean(seg, false); // back to narration
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    continue;
                }

                String prevCandidate = extractSpeakerNameFromPrev(prevText);
                String mappedVoice = resolveMappedVoiceForRole(prevCandidate);
                if (!TextUtils.isEmpty(mappedVoice)) {
                    fB.setBoolean(seg, true);
                    fE.set(seg, mappedVoice);
                    fC.setBoolean(seg, false);
                    recordActiveSpeaker(mappedVoice);
                    continue;
                }

                if (!ignoreExplicit && !TextUtils.isEmpty(explicitSpk)) {
                    String directMapped = resolveMappedVoiceForRole(explicitSpk);
                    if (!TextUtils.isEmpty(directMapped)) {
                        fB.setBoolean(seg, true);
                        fE.set(seg, directMapped);
                        fC.setBoolean(seg, false);
                        recordActiveSpeaker(directMapped);
                    } else {
                        recordActiveSpeaker(explicitSpk);
                    }
                } else if (TextUtils.isEmpty(explicitSpk) && !PREV_SPEECH_CUE.matcher(prevText).matches()) {
                    String inferred = inferNextSpeaker();
                    if (!TextUtils.isEmpty(inferred)) {
                        fB.setBoolean(seg, true);
                        fE.set(seg, inferred);
                        fC.setBoolean(seg, false);
                        sLastDialogueSpeaker = inferred;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isSegDialogue(List<?> segments, int idx) {
        if (idx < 0 || idx >= segments.size()) return false;
        Object seg = segments.get(idx);
        if (seg == null) return false;
        try {
            return seg.getClass().getField("b").getBoolean(seg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String getSegText(List<?> segments, int idx) {
        if (idx < 0 || idx >= segments.size()) return "";
        Object seg = segments.get(idx);
        if (seg == null) return "";
        try {
            Object v = seg.getClass().getField("d").get(seg);
            return v instanceof String ? ((String) v).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isLikelyEmphasisQuote(String segText, String prevText, String nextText, boolean prevWasNarration) {
        if (TextUtils.isEmpty(segText)) return false;
        String t = segText.trim();
        if (END_SPEECH_PUNC.matcher(t).matches()) return false;
        if (!TextUtils.isEmpty(prevText)) {
            if (prevText.endsWith("：") || prevText.endsWith(":")) return false;
            if (PREV_SPEECH_CUE.matcher(prevText).matches()) return false;
            if (PREV_EMPHASIS_CUE.matcher(prevText).matches() && t.length() <= 14) return true;
        }
        if (!TextUtils.isEmpty(nextText) && NEXT_EMPHASIS_CUE.matcher(nextText).matches() && t.length() <= 12) {
            return true;
        }
        return prevWasNarration && t.length() <= 4 && !t.contains("，") && !t.contains(",");
    }

    private static void recordActiveSpeaker(String spk) {
        if (TextUtils.isEmpty(spk)) return;
        RECENT_SPEAKERS.remove(spk);
        RECENT_SPEAKERS.add(0, spk);
        while (RECENT_SPEAKERS.size() > MAX_RECENT_SPEAKERS) {
            RECENT_SPEAKERS.remove(RECENT_SPEAKERS.size() - 1);
        }
        if (!spk.equals(sSpeakerA) && !spk.equals(sSpeakerB)) {
            sSpeakerB = sSpeakerA;
            sSpeakerA = spk;
        } else if (spk.equals(sSpeakerB)) {
            sSpeakerB = sSpeakerA;
            sSpeakerA = spk;
        }
        sLastDialogueSpeaker = spk;
    }

    private static String inferNextSpeaker() {
        if (sSpeakerA != null && sSpeakerB != null) {
            if (sSpeakerA.equals(sLastDialogueSpeaker)) return sSpeakerB;
            return sSpeakerA;
        }
        return null;
    }
}
