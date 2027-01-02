package org.nobody.multitts.cloud.core;

import java.util.List;
import java.util.Locale;

/**
 * 音色/发言人匹配策略：按 id 精确匹配，其次按名称或「名称 · 分组」忽略大小写匹配（纯 Java）。
 */
public final class SpeakerLookupPolicy {

    public interface SpeakerIdentity {
        String speakerId();
        String speakerName();
        String speakerGroup();
    }

    private SpeakerLookupPolicy() {
    }

    public static <T extends SpeakerIdentity> String resolveSpeakerId(List<T> speakers, String voice) {
        if (speakers == null || voice == null) return "";
        String v = voice.trim();
        if (v.isEmpty()) return "";
        for (T sp : speakers) {
            if (sp == null || sp.speakerId() == null) continue;
            if (sp.speakerId().equals(v)) return sp.speakerId();
        }
        String lower = v.toLowerCase(Locale.US);
        for (T sp : speakers) {
            if (sp == null || sp.speakerId() == null || sp.speakerName() == null) continue;
            String name = sp.speakerName().trim().toLowerCase(Locale.US);
            String combined = sp.speakerName() + " · " + sp.speakerGroup();
            if (name.equals(lower) || combined.trim().equalsIgnoreCase(v)) return sp.speakerId();
        }
        return "";
    }
}
