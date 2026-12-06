package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import java.lang.reflect.Field;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 跨句对话状态机 + 表强调双引号过滤（纯本地、零延迟，同时增强离线与在线多角色）：
 * 1. 自动识别小说中表强调/专有名词/称谓的双引号（如 “九转金身诀”、“废物”），还原为旁白朗读，不乱切配角。
 * 2. 维护同一场景近 25 秒内活跃的双人对话角色 [A, B]；遇到长旁白（>80字）或前文出现其他说话线索时主动清空，防止跨场景串台。
 */
public final class DialogueContextTracker {

    private static final long SESSION_TIMEOUT_MS = 25_000L;
    private static final int SCENE_BREAK_NARRATION_LEN = 80;
    private static final Pattern END_SPEECH_PUNC = Pattern.compile(".*[。！？…?!~]$");
    private static final Pattern PREV_SPEECH_CUE = Pattern.compile(".*(?:说|道|问|喊|叫|笑|骂|答|回|哼|叹|喝|吟|念|嚷|哭|喃|低声|冷声|轻声|大声|怒|笑|问)[：:，,]?$");
    private static final Pattern PREV_EMPHASIS_CUE = Pattern.compile(".*(?:的|这|那|所谓|称为|叫做|名叫|号称|号|一句|二字|两字|一词|之为|是为|视为|当作|当成|成为|变成|仿佛|犹如|宛如|像是|像)$");
    private static final Pattern NEXT_EMPHASIS_CUE = Pattern.compile("^(?:的|二字|两字|一词|这|之|等|般|似的|一样|一般|名号|功法|神通|称号|境界).*");

    private static String sSpeakerA = null;
    private static String sSpeakerB = null;
    private static String sLastDialogueSpeaker = null;
    private static long sLastTimeMs = 0L;

    private DialogueContextTracker() {}

    public static synchronized void reset() {
        sSpeakerA = null;
        sSpeakerB = null;
        sLastDialogueSpeaker = null;
        sLastTimeMs = 0L;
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

        int n = segments.size();
        for (int i = 0; i < n; i++) {
            Object seg = segments.get(i);
            if (seg == null) continue;
            try {
                Class<?> sc = seg.getClass();
                Field fB = sc.getField("b"); // true = narration, false = dialogue
                Field fC = sc.getField("c"); // true = ignore explicitSpk
                Field fD = sc.getField("d"); // segText
                Field fE = sc.getField("e"); // explicitSpk name
                boolean isNarration = fB.getBoolean(seg);
                String segText = (String) fD.get(seg);

                if (isNarration) {
                    // Long narration usually means scene/action shift; clear stale dialogue pair
                    if (segText != null && segText.trim().length() > SCENE_BREAK_NARRATION_LEN) {
                        reset();
                        sLastTimeMs = now;
                    }
                    continue;
                }

                String prevText = getSegText(segments, i - 1);
                String nextText = getSegText(segments, i + 1);

                if (filterEmphasis && isLikelyEmphasisQuote(segText, prevText, nextText)) {
                    fB.setBoolean(seg, true);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    continue;
                }

                if (!trackDialogue) continue;
                boolean ignoreExplicit = fC.getBoolean(seg);
                String explicitSpk = (String) fE.get(seg);

                if (!ignoreExplicit && !TextUtils.isEmpty(explicitSpk)) {
                    recordActiveSpeaker(explicitSpk);
                } else if (TextUtils.isEmpty(explicitSpk)) {
                    // Only infer A <-> B when the quote is truly unattributed (no speech cue in prevText)
                    if (!PREV_SPEECH_CUE.matcher(prevText).matches()) {
                        String inferred = inferNextSpeaker();
                        if (!TextUtils.isEmpty(inferred)) {
                            fE.set(seg, inferred);
                            fC.setBoolean(seg, false);
                            sLastDialogueSpeaker = inferred;
                        }
                    }
                }
            } catch (Throwable ignored) {}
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

    private static boolean isLikelyEmphasisQuote(String segText, String prevText, String nextText) {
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
        return t.length() <= 8 && !t.contains("，") && !t.contains(",");
    }

    private static void recordActiveSpeaker(String spk) {
        if (TextUtils.isEmpty(spk)) return;
        if (!spk.equals(sSpeakerA) && !spk.equals(sSpeakerB)) {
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
        return null; // Do NOT force single speaker onto unknown lines
    }
}
