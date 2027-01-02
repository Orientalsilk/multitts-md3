package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 宿主声音池同步签名：纯领域逻辑，只依赖 {@link VoicePoolStore.Entry}。
 *
 * <p>排序后再拼接，保证宿主返回顺序变化不会触发无意义的重建；
 * 忽略 null 条目，字段缺失按空串处理，便于宿主同步逻辑做幂等判断。</p>
 */
public final class VoicePoolSignature {

    private VoicePoolSignature() {
    }

    public static String of(List<VoicePoolStore.Entry> list) {
        ArrayList<String> rows = new ArrayList<>();
        if (list != null) {
            for (VoicePoolStore.Entry e : list) {
                if (e == null) continue;
                rows.add((e.group == null ? "" : e.group) + "\u0001" + e.id + "\u0001"
                        + (e.name == null ? "" : e.name) + "\u0001" + (e.enabled ? "1" : "0"));
            }
        }
        Collections.sort(rows);
        StringBuilder sb = new StringBuilder();
        for (String row : rows) sb.append(row).append('\u0002');
        return sb.toString();
    }
}
