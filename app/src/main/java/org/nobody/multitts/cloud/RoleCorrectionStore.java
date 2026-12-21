package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

/**
 * 事后回改（"这句其实是谁说的"）。
 *
 * <p>TTS 没有阅读器界面，做不到边听边点。但宿主是流式给句子的，同一个 App 里始终能拿到刚念过的句子。
 * 用户在诊断页看到"最近念过的句子 + 实际归属"，点错的那句选一下正确角色，就记成一条纠正；
 * 以后同一本书里开头相同的句子，直接按纠正结果归属，跳过猜测。
 *
 * <p>键 = 书名 + 句子前 12 字（去标点空白）的哈希，短而稳定；换书互不影响。
 */
public final class RoleCorrectionStore {

    private static final String PREFS = "voice_pair_corrections_v1";
    private static final int PREFIX_LEN = 12;
    /** 归一化后短于这个长度就算"短台词"，必须带上前文才敢全局生效。 */
    private static final int SHORT_TEXT_LEN = 8;
    private static final int PREV_TAIL_LEN = 8;

    public static final int SAVED = 1;
    public static final int FAILED = 0;
    /** 太短又没有前文可锚定，拒绝写入（否则整本书的"好吧""哦"都会被改成同一个人）。 */
    public static final int TOO_SHORT_NO_CONTEXT = -1;
    private static final int MAX_ENTRIES = 4000;

    private RoleCorrectionStore() {
    }

    /**
     * 键 = 书名 + 句首 12 字；短台词额外拼上"上一段旁白末尾 6 字"，
     * 避免全书所有"好吧""哦""啊？"被一次性改成同一个人。
     */
    public static String key(String book, String text, String prevText) {
        String b = book == null ? "" : book.trim();
        String t = normalize(text);
        if (t.isEmpty()) return null;
        String head = t.length() > PREFIX_LEN ? t.substring(0, PREFIX_LEN) : t;
        String base = "c_" + Integer.toHexString(b.hashCode()) + "_" + Integer.toHexString(head.hashCode());
        if (!isShortLine(text)) return base;
        String prev = normalize(prevText);
        if (prev.isEmpty()) return null;                 // 无锚点：宁可不生效，也不误伤全书
        if (prev.length() > PREV_TAIL_LEN) prev = prev.substring(prev.length() - PREV_TAIL_LEN);
        return base + "_" + Integer.toHexString(prev.hashCode()) + "_" + t.length();
    }

    /** 短句判定：去标点空白后再看长度，UI 提示与写入逻辑必须用同一口径。 */
    public static boolean isShortLine(String text) {
        return normalize(text).length() < SHORT_TEXT_LEN;
    }

    /** 兼容旧调用：按长句处理。 */
    public static String key(String book, String text) {
        return key(book, text, null);
    }

    public static String get(Context ctx, String book, String text, String prevText) {
        String k = key(book, text, prevText);
        if (ctx == null || k == null) return null;
        try {
            String v = prefs(ctx).getString(k, null);
            return (v == null || v.trim().isEmpty()) ? null : v.trim();
        } catch (Throwable t) {
            return null;
        }
    }

    public static String get(Context ctx, String book, String text) {
        return get(ctx, book, text, null);
    }

    public static int put(Context ctx, String book, String text, String prevText, String role) {
        String k = key(book, text, prevText);
        if (ctx == null || role == null || role.trim().isEmpty()) return FAILED;
        if (k == null) return TOO_SHORT_NO_CONTEXT;
        try {
            SharedPreferences sp = prefs(ctx);
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            if (all.size() >= MAX_ENTRIES) {
                // 粗暴但有效：满了整体清空，纠正表是"锦上添花"，不做复杂淘汰
                ed.clear();
            }
            ed.putString(k, role.trim()).apply();
            return SAVED;
        } catch (Throwable t) {
            return FAILED;
        }
    }

    /** 兼容旧调用：无前文时短句会被拒绝。 */
    public static boolean put(Context ctx, String book, String text, String role) {
        return put(ctx, book, text, null, role) == SAVED;
    }

    public static int count(Context ctx) {
        if (ctx == null) return 0;
        try {
            return prefs(ctx).getAll().size();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void clear(Context ctx) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit().clear().apply();
        } catch (Throwable ignored) {
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String normalize(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if ("，。！？、；：“”‘’\"'…—·,.!?;:()（）【】[]《》<>".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        return sb.toString();
    }
}
