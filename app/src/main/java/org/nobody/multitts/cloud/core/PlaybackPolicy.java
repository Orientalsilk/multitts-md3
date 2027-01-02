package org.nobody.multitts.cloud.core;

/**
 * 播放/段落合并相关的纯规则：段间呼吸停顿、同音色合并字符上限。
 */
public final class PlaybackPolicy {

    private PlaybackPolicy() {
    }

    public static int mergeCharLimit(boolean cloudOrDirectBuiltIn) {
        // 本地合成没有网络首字节惩罚，优先合并成段落级请求；云端/直通保留更低上限。
        return cloudOrDirectBuiltIn ? 480 : 1200;
    }

    /**
     * 段间呼吸停顿（毫秒）。仅旁白/音色/角色切换且开关开启时生效。
     */
    public static int breathPauseMs(String text, boolean enabled, boolean typeSwitched, boolean voiceSwitched) {
        if (!enabled) return 0;
        String t = text != null ? text.trim() : "";
        if (t.isEmpty()) return 0;
        if (!typeSwitched && !voiceSwitched) return 0;
        // 先剥离尾随闭引号/括号，再识别省略号，避免“…… ”被误判成普通停顿。
        int idx = t.length() - 1;
        while (idx > 0 && (t.charAt(idx) == '”' || t.charAt(idx) == '’' || t.charAt(idx) == '"'
                || t.charAt(idx) == '\'' || t.charAt(idx) == '」' || t.charAt(idx) == '』'
                || t.charAt(idx) == '）' || t.charAt(idx) == ')')) {
            idx--;
        }
        if ((idx >= 1 && t.charAt(idx) == '…' && t.charAt(idx - 1) == '…')
                || (idx >= 2 && t.charAt(idx) == '.' && t.charAt(idx - 1) == '.'
                && t.charAt(idx - 2) == '.')) {
            return 180;
        }
        char endCh = t.charAt(idx);
        if (endCh == '。' || endCh == '！' || endCh == '？' || endCh == '.' || endCh == '!' || endCh == '?') {
            return typeSwitched ? 130 : 95;
        }
        if (endCh == '：' || endCh == ':' || endCh == '，' || endCh == ',' || endCh == '；' || endCh == ';') {
            return typeSwitched ? 105 : 80;
        }
        return 85;
    }
}
