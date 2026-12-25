package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.nobody.multitts.cloud.core.VoicePoolStore;

/** fix159：宿主声音池快照按 id 归一化、主角槽优先，并且失败时 fail-closed。 */
public class HostVoicePoolSnapshotFix159Test {

    public static final class Item {
        public String value;
        public String name;
        public String group;
        public boolean activate;

        public Item(String value, String name, String group, boolean activate) {
            this.value = value;
            this.name = name;
            this.group = group;
            this.activate = activate;
        }
    }

    public static final class BadItem {
        public String value = "bad_voice";
        public String name = "缺启用字段";
    }

    public static final class FakeHost {
        public static Map<String, List<?>> f;
    }

    public static final class NoFieldHost {
        public static Map<String, List<?>> g;
    }

    private static List<Item> list(Item... items) {
        List<Item> out = new ArrayList<>();
        for (Item i : items) out.add(i);
        return out;
    }

    @Test
    public void duplicateAcrossNormalAndProtagonistGroupKeepsProtagonist() {
        Map<String, List<?>> map = new LinkedHashMap<>();
        // 故意让普通分组先出现，模拟 HashMap 顺序把主角分组盖掉的历史问题
        map.put("女性青年", list(new Item("ms_xiaoxiao", "晓晓", "女性青年", true)));
        map.put("女性主角", list(new Item("ms_xiaoxiao", "女主晓晓", "女性主角", true)));
        FakeHost.f = map;

        HostVoicePoolSnapshot.Result r = HostVoicePoolSnapshot.read(FakeHost.class);

        assertTrue(r.accessible);
        assertTrue(r.complete);
        assertEquals(1, r.entries.size());
        VoicePoolStore.Entry e = r.entries.get(0);
        assertEquals("ms_xiaoxiao", e.id);
        assertEquals("女性主角", e.group);
        assertEquals("女主晓晓", e.name);
        assertTrue(e.enabled);
    }

    @Test
    public void duplicateEnabledStateIsOrMerged() {
        Map<String, List<?>> map = new LinkedHashMap<>();
        map.put("女性主角", list(new Item("ms_xiaoxiao", "女主晓晓", "女性主角", false)));
        map.put("女性青年", list(new Item("ms_xiaoxiao", "晓晓", "女性青年", true)));
        FakeHost.f = map;

        HostVoicePoolSnapshot.Result r = HostVoicePoolSnapshot.read(FakeHost.class);

        assertTrue(r.complete);
        assertEquals(1, r.entries.size());
        assertTrue("任一普通分组启用也必须保留启用", r.entries.get(0).enabled);
        assertEquals("女性主角", r.entries.get(0).group);
    }

    @Test
    public void itemFieldFailureFailsClosedInsteadOfPartialOverwrite() {
        Map<String, List<?>> map = new LinkedHashMap<>();
        map.put("女性青年", list(new Item("ok_voice", "正常", "女性青年", true)));
        List<Object> mixed = new ArrayList<>();
        mixed.add(new Item("ok_voice", "正常", "女性青年", true));
        mixed.add(new BadItem());
        map.put("男性青年", mixed);
        FakeHost.f = map;

        HostVoicePoolSnapshot.Result r = HostVoicePoolSnapshot.read(FakeHost.class);

        assertTrue(r.accessible);
        assertFalse("条目必需字段读取失败不得标 complete", r.complete);
        assertTrue("残缺快照不得返回可覆盖内核的条目", r.entries.isEmpty());
    }

    @Test
    public void missingAuthoritativeMapIsNotAccessible() {
        HostVoicePoolSnapshot.Result r = HostVoicePoolSnapshot.read(NoFieldHost.class);
        assertFalse(r.accessible);
        assertFalse(r.complete);
        assertTrue(r.entries.isEmpty());
    }
}