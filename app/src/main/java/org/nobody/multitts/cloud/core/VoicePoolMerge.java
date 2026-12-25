package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * fix159：声音池条目归一化。
 *
 * <p>宿主声音池（O6.j.f）以「分组 -> VoiceItem 列表」保存，同一个音色允许同时勾在
 * 「女性主角」和普通分组里。进入自有内核前必须按 id 合并，且合并规则不能依赖
 * HashMap 遍历顺序：主角分组优先、任一启用则启用、名称取非空。否则 fix100 在
 * 声音池读取层做的主角槽保护会被上游的去重直接抹掉。</p>
 */
public final class VoicePoolMerge {

    private VoicePoolMerge() {}

    public static List<VoicePoolStore.Entry> merge(List<VoicePoolStore.Entry> list) {
        if (list == null || list.isEmpty()) return new ArrayList<>();
        LinkedHashMap<String, VoicePoolStore.Entry> byId = new LinkedHashMap<>();
        for (VoicePoolStore.Entry raw : list) {
            if (raw == null || raw.id == null || raw.id.trim().isEmpty()) continue;
            String id = raw.id.trim();
            VoicePoolStore.Entry incoming = raw.copy();
            incoming.id = id;
            incoming.group = incoming.group == null ? "" : incoming.group;
            incoming.name = incoming.name == null ? "" : incoming.name;
            VoicePoolStore.Entry existing = byId.get(id);
            if (existing == null) {
                byId.put(id, incoming);
            } else {
                mergeInto(existing, incoming);
            }
        }
        return new ArrayList<>(byId.values());
    }

    private static void mergeInto(VoicePoolStore.Entry existing, VoicePoolStore.Entry incoming) {
        boolean existingProt = isProtagonistGroup(existing.group);
        boolean incomingProt = isProtagonistGroup(incoming.group);
        if (incomingProt && !existingProt) {
            existing.group = incoming.group;
            if (!incoming.name.trim().isEmpty()) existing.name = incoming.name;
        } else if (existing.group.trim().isEmpty() && !incoming.group.trim().isEmpty()) {
            existing.group = incoming.group;
        }
        if (existing.name.trim().isEmpty() && !incoming.name.trim().isEmpty()) {
            existing.name = incoming.name;
        }
        // 同一音色只要在任意一个分组处于启用状态，就必须保留在可用池里。
        existing.enabled = existing.enabled || incoming.enabled;
        if (existing.engineCode == null || existing.engineCode.trim().isEmpty()) {
            existing.engineCode = incoming.engineCode;
        }
        if (existing.order == 0 && incoming.order != 0) existing.order = incoming.order;
    }

    public static boolean isProtagonistGroup(String group) {
        return group != null && group.contains("主角");
    }
}