package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 借鉴 Legado MD3 (RuleBasedSpeechSegmenter + LocalCharacterSpeakerResolver) 的高准确率对话与角色路由器：
 * 1. 旁白段（S6/c.b == false）恒定保持旁白音色与语速，绝不借用 seg.e。
 * 2. 引号过滤：内心独白（心想/暗道）或无句末标点且 <6 字的强调词退回旁白。
 * 3. 无引号拆段：仅在整批无引号对话且冒号前引导语 1~24 字并以说话动词结尾时，拆分「旁白引导 + 对话正文」。
 * 4. 说话人识别：按分配表已知角色名（长名优先）同时核对前文 64 字与后文 64 字，仅唯一命中（singleOrNull）时精准绑定，
 *    手改条目优先于「自动+」，多角色连续对话不互相串音。
 */
public final class DialogueContextTracker {

    private static final long SESSION_TIMEOUT_MS = 25_000L;
    private static final int SCENE_BREAK_NARRATION_LEN = 80;
    private static final int MAX_RECENT_SPEAKERS = 4;
    private static final int CONTEXT_LENGTH = 64;

    private static final String SPEECH_VERBS =
            "(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|低声道|大声道|怒道|开口道|说|问|答|喊|叫|叹)";
    private static final Pattern END_SPEECH_PUNC = Pattern.compile(".*[。！？…?!~]$");
    private static final Pattern HAS_SENTENCE_PUNC = Pattern.compile(".*[。！？…!?].*");
    private static final Pattern PREV_SPEECH_CUE = Pattern.compile(".*" + SPEECH_VERBS + "\\s*[：:，,]?$");
    private static final Pattern SPEECH_CUE_ONLY = Pattern.compile(".*(?:道|说|问|答|喊|叫|叹)$");
    private static final Pattern THOUGHT_CUE = Pattern.compile(".*(?:心想|暗想|暗道|暗忖|心道|思忖|默念|嘀咕|心下|心中|脑中|心头|暗自|不禁想|想道)(?:道)?\\s*[，,：:]?$");
    private static final Pattern CHAPTER_BREAK = Pattern.compile("^(?:第[一二三四五六七八九十百千万零0-9]+[章节回卷集篇].*|序章.*|楔子.*|尾声.*|番外.*|(?i)Chapter\\s*\\d+.*|[*=\\-—]{3,})$");

    private static String sSpeakerA = null;
    private static String sSpeakerB = null;
    private static String sLastDialogueSpeaker = null;
    private static String sLastNarrationText = null;
    private static long sLastTimeMs = 0L;
    private static final List<String> RECENT_SPEAKERS = new ArrayList<>();
    private static final Map<Object, String> SEG_ROLE_HINTS = new WeakHashMap<>();

    private static volatile Map<String, String> sVoicePairByPureName = new HashMap<>();
    private static volatile List<String> sSortedRoleNames = new ArrayList<>();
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
        SEG_ROLE_HINTS.clear();
    }

    public static synchronized String getTrackerSummary() {
        if (sSpeakerA == null && sSpeakerB == null && RECENT_SPEAKERS.isEmpty()) {
            return "当前无活跃对话记忆（旁白/新场景状态）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前双人交替对: [")
                .append(sSpeakerA != null ? formatSpeakerDisplay(sSpeakerA) : "-")
                .append(" ↔ ")
                .append(sSpeakerB != null ? formatSpeakerDisplay(sSpeakerB) : "-")
                .append("]");
        if (sLastDialogueSpeaker != null) {
            sb.append(" | 上句说话人: ").append(formatSpeakerDisplay(sLastDialogueSpeaker));
        }
        if (!RECENT_SPEAKERS.isEmpty()) {
            sb.append("\n最近活跃角色: ");
            for (int i = 0; i < RECENT_SPEAKERS.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(formatSpeakerDisplay(RECENT_SPEAKERS.get(i)));
            }
        }
        return sb.toString();
    }

    public static synchronized String getSegmentRoleHint(Object seg) {
        return seg != null ? SEG_ROLE_HINTS.get(seg) : null;
    }

    private static String formatSpeakerDisplay(String spkIdOrName) {
        if (TextUtils.isEmpty(spkIdOrName)) return "-";
        try {
            Class<?> qb = Class.forName("Q6.b");
            Object spk = qb.getMethod("b", String.class).invoke(null, spkIdOrName);
            if (spk != null) {
                Object nameVal = spk.getClass().getField("name").get(spk);
                if (nameVal instanceof String && !TextUtils.isEmpty((String) nameVal)) {
                    return (String) nameVal;
                }
            }
        } catch (Throwable ignored) {}
        return spkIdOrName;
    }

    public static boolean isChapterBreak(String text) {
        if (text == null) return false;
        String t = text.trim();
        return !t.isEmpty() && t.length() <= 45 && CHAPTER_BREAK.matcher(t).matches();
    }

    public static boolean isInnerThoughtCue(String prevText) {
        if (prevText == null) return false;
        String t = prevText.trim();
        if (t.isEmpty()) return false;
        String tail = t.length() > 24 ? t.substring(t.length() - 24) : t;
        return THOUGHT_CUE.matcher(tail).matches();
    }

    private static final Pattern EXTRACT_PREV_SPEAKER = Pattern.compile("(?:^|[，。！？；：\\s])(?:轻声|低声|大声|冷声|沉声|笑着|冷笑|淡淡|缓缓|微)?([\\u4e00-\\u9fa5]{2,4}?)(?:笑着|冷笑|沉声|轻声|低声|大声|冷声|怒|叹|微|淡淡|缓缓)?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|道|说|问|喊|叫|叹)[：:，,]?$");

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

    private static void ensureVoicePairCache() {
        long now = System.currentTimeMillis();
        if (now - sVoicePairLoadMs < 2000L && !sVoicePairByPureName.isEmpty()) {
            return;
        }
        Map<String, String> map = new HashMap<>();
        Map<String, Boolean> isManualMap = new HashMap<>();
        Set<String> pureNames = new LinkedHashSet<>();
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
                        String pure = p.substring(plus + 1).trim();
                        if (pure.length() >= 2) {
                            pureNames.add(pure);
                            boolean isAuto = p.startsWith(BackgroundRoleAnalyzer.AUTO_PREFIX + "+");
                            boolean hadManual = Boolean.TRUE.equals(isManualMap.get(pure));
                            if (!isAuto || !hadManual) {
                                map.put(pure, v);
                                if (!isAuto) isManualMap.put(pure, Boolean.TRUE);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        List<String> sorted = new ArrayList<>(pureNames);
        Collections.sort(sorted, (a, b) -> Integer.compare(b.length(), a.length()));
        sVoicePairByPureName = map;
        sSortedRoleNames = sorted;
        sVoicePairLoadMs = now;
    }

    private static String resolveSingleSpeakerFromContext(String beforeRaw, String afterRaw) {
        ensureVoicePairCache();
        List<String> candidates = sSortedRoleNames;
        if (candidates.isEmpty()) return null;

        String before = beforeRaw == null ? "" : beforeRaw.trim();
        if (before.length() > CONTEXT_LENGTH) {
            before = before.substring(before.length() - CONTEXT_LENGTH);
        }
        String after = afterRaw == null ? "" : afterRaw.trim();
        if (after.length() > CONTEXT_LENGTH) {
            after = after.substring(0, CONTEXT_LENGTH);
        }

        String matchedName = null;
        // 1) Legado MD3 精确位置匹配：紧邻前文「人名 + 说话词 + ：」或紧邻后文「人名 + 说话词」
        for (String name : candidates) {
            String esc = Pattern.quote(name);
            boolean hitBefore = !before.isEmpty() && (
                    Pattern.compile("(?<![\\p{L}\\p{N}_])" + esc + "\\s*(?:" + SPEECH_VERBS + ")?\\s*[：:]\\s*$").matcher(before).find()
                    || Pattern.compile("(?<![\\p{L}\\p{N}_])" + esc + "\\s*" + SPEECH_VERBS + "\\s*[，,\\s]*$").matcher(before).find()
            );
            boolean hitAfter = !after.isEmpty() &&
                    Pattern.compile("^[，,。.!！?？\\s]*(?<![\\p{L}\\p{N}_])" + esc + "\\s*" + SPEECH_VERBS).matcher(after).find();
            if (hitBefore || hitAfter) {
                if (matchedName != null && !matchedName.equals(name)) {
                    // 若长名已包含短名（如「裴大娘」包含「大娘」），忽略短名
                    if (matchedName.contains(name)) continue;
                    return null; // 多个不同角色冲突，宁缺毋滥
                }
                matchedName = name;
            }
        }
        if (matchedName != null) return matchedName;

        // 2) 长前文唯一主语匹配（如「杨帆嘿嘿一笑，把那盘子往怀里一塞，说道：」）
        if (!before.isEmpty() && PREV_SPEECH_CUE.matcher(before).matches()) {
            String uniqueSubject = null;
            for (String name : candidates) {
                int pos = before.indexOf(name);
                if (pos >= 0) {
                    if (pos > 0 && "对把将跟给向被让叫请令使找看望冲朝".indexOf(before.charAt(pos - 1)) >= 0) {
                        continue; // 「对张三说道」里的张三是受话对象，不是说话人
                    }
                    if (uniqueSubject != null) {
                        if (uniqueSubject.contains(name)) continue;
                        return null; // 出现多个已知角色，交由双人交替兜底
                    }
                    uniqueSubject = name;
                }
            }
            return uniqueSubject;
        }
        return null;
    }

    private static String resolveMappedVoiceForRole(String roleName) {
        if (TextUtils.isEmpty(roleName)) return null;
        ensureVoicePairCache();
        try {
            String voice = sVoicePairByPureName.get(roleName);
            if (TextUtils.isEmpty(voice)) {
                Class<?> oj = Class.forName("O6.j");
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
            fB.setAccessible(true);
            fD.setAccessible(true);
            for (int i = 0; i < rawList.size(); i++) {
                Object seg = rawList.get(i);
                if (seg == null || fB.getBoolean(seg)) continue;
                String text = (String) fD.get(seg);
                if (TextUtils.isEmpty(text)) continue;
                String trimmed = text.trim();
                int colon = -1;
                for (int k = 0; k < trimmed.length(); k++) {
                    char ch = trimmed.charAt(k);
                    if (ch == '：' || ch == ':') {
                        colon = k;
                        break;
                    }
                }
                if (colon > 0 && colon + 1 < trimmed.length()) {
                    String cue = trimmed.substring(0, colon).trim();
                    if (cue.length() >= 1 && cue.length() <= 60
                            && SPEECH_CUE_ONLY.matcher(cue).matches()
                            && !isInnerThoughtCue(cue)) {
                        String prefixNarration = trimmed.substring(0, colon + 1);
                        String spokenBody = trimmed.substring(colon + 1).trim();
                        if (!spokenBody.isEmpty()) {
                            fD.set(seg, prefixNarration);
                            Object dlgSeg = ctor.newInstance(new StringBuilder(spokenBody), true, true);
                            rawList.add(i + 1, dlgSeg);
                            i++;
                        }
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

        if (trackDialogue && !hasAnyDialogueSegment(segments)) {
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
                fB.setAccessible(true);
                fC.setAccessible(true);
                fD.setAccessible(true);
                fE.setAccessible(true);
                boolean isDialogue = fB.getBoolean(seg);
                String segText = (String) fD.get(seg);

                if (!isDialogue) {
                    SEG_ROLE_HINTS.remove(seg);
                    // 宿主 R6/p.d() 只要看到 c==false && e!=null 就会无视 b=false 强行切音；旁白段必须清干净
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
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

                // Legado MD3 规则：内心独白或 <6 字且无句末标点的引用词，退回旁白
                if (isInnerThoughtCue(prevText) || (filterEmphasis && isLikelyEmphasisQuote(segText, prevText))) {
                    SEG_ROLE_HINTS.remove(seg);
                    fB.setBoolean(seg, false);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    continue;
                }

                if (!trackDialogue) continue;
                boolean ignoreExplicit = fC.getBoolean(seg);
                String explicitSpk = (String) fE.get(seg);

                // 1) 按 Legado MD3 双向核对前文+后文，唯一命中分配表角色则强行覆盖
                String matchedRole = resolveSingleSpeakerFromContext(prevText, nextText);
                String mappedVoice = resolveMappedVoiceForRole(matchedRole);
                if (!TextUtils.isEmpty(mappedVoice)) {
                    fB.setBoolean(seg, true);
                    fE.set(seg, mappedVoice);
                    fC.setBoolean(seg, false);
                    SEG_ROLE_HINTS.put(seg, matchedRole);
                    recordActiveSpeaker(mappedVoice);
                    continue;
                }

                // 2) 若宿主已指定具体角色音色，保留；若只是通用池默认音色且正处于双人对话 [A↔B] 中，则按双人交替接续
                if (!ignoreExplicit && !TextUtils.isEmpty(explicitSpk)) {
                    String directMapped = resolveMappedVoiceForRole(explicitSpk);
                    if (!TextUtils.isEmpty(directMapped)) {
                        fB.setBoolean(seg, true);
                        fE.set(seg, directMapped);
                        fC.setBoolean(seg, false);
                        recordActiveSpeaker(directMapped);
                    } else if (!PREV_SPEECH_CUE.matcher(prevText).matches()
                            && sSpeakerA != null && sSpeakerB != null
                            && !explicitSpk.equals(sSpeakerA) && !explicitSpk.equals(sSpeakerB)) {
                        String inferred = inferNextSpeaker();
                        if (!TextUtils.isEmpty(inferred)) {
                            fB.setBoolean(seg, true);
                            fE.set(seg, inferred);
                            fC.setBoolean(seg, false);
                            sLastDialogueSpeaker = inferred;
                        } else {
                            recordActiveSpeaker(explicitSpk);
                        }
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

    private static boolean hasAnyDialogueSegment(List<?> segments) {
        for (int i = 0; i < segments.size(); i++) {
            if (isSegDialogue(segments, i)) return true;
        }
        return false;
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

    private static boolean isLikelyEmphasisQuote(String segText, String prevText) {
        if (TextUtils.isEmpty(segText)) return false;
        String t = segText.trim();
        if (HAS_SENTENCE_PUNC.matcher(t).matches() || END_SPEECH_PUNC.matcher(t).matches()) {
            return false;
        }
        if (!TextUtils.isEmpty(prevText) && (prevText.endsWith("：") || prevText.endsWith(":") || PREV_SPEECH_CUE.matcher(prevText).matches())) {
            return false;
        }
        return t.length() < 6;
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
