package org.nobody.multitts.cloud;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.*;

/** fix146：宿主旧版 VoicePair 适配器 HostVoicePairStore 的纯 JVM 回归（用同形假宿主类验证反射契约）。 */
public class HostVoicePairStoreTest {

    /** 同形假宿主：字段 person/voice + 静态 load/save/delete 都在同一个类上。 */
    public static class FakeHostPair {
        public static List<FakeHostPair> rows = new ArrayList<>();

        public String person;
        public String voice;

        public FakeHostPair(String person, String voice) {
            this.person = person;
            this.voice = voice;
        }

        public static List<FakeHostPair> load() {
            return new ArrayList<>(rows);
        }

        public static void save(List<?> list) {
            rows = new ArrayList<>();
            for (Object o : list) {
                if (o instanceof FakeHostPair) rows.add((FakeHostPair) o);
            }
        }

        public static void delete(FakeHostPair target) {
            if (target == null) return;
            rows.removeIf(r -> target.person != null && target.person.equals(r.person)
                    && (target.voice == null || target.voice.equals(r.voice)));
        }
    }

    @Before
    public void setUp() {
        FakeHostPair.rows = new ArrayList<>();
        FakeHostPair.rows.add(new FakeHostPair("《初唐》+李世民", "v-li"));
        FakeHostPair.rows.add(new FakeHostPair("《初唐》+李丽质", "v-lizhi"));
    }

    @Test
    public void testNullHostClassIsSilent() {
        assertNull(HostVoicePairStore.loadRaw((Class<?>) null));
        assertTrue(HostVoicePairStore.loadAll((Class<?>) null).isEmpty());
        assertFalse(HostVoicePairStore.persist(null, "p", "v"));
        assertFalse(HostVoicePairStore.mirrorDelete(null, "p", "v"));
        assertFalse(HostVoicePairStore.deleteViaHostApi(null, "p", "v"));
        assertFalse(HostVoicePairStore.stillHasPerson(null, "p"));
        assertFalse(HostVoicePairStore.removePersonByRewrite(null, "p"));
    }

    @Test
    public void testLoadAllReadsHostPairsInOrder() {
        LinkedHashMap<String, String> map = HostVoicePairStore.loadAll(FakeHostPair.class);
        assertEquals(2, map.size());
        assertEquals(java.util.Arrays.asList("《初唐》+李世民", "《初唐》+李丽质"),
                new ArrayList<>(map.keySet()));
        assertEquals("v-lizhi", map.get("《初唐》+李丽质"));
    }

    @Test
    public void testPersistExistingIsNoopAndNewReplacesOnlySamePerson() {
        // 已存在同键同值：不重写列表
        assertTrue(HostVoicePairStore.persist(FakeHostPair.class, "《初唐》+李世民", "v-li"));
        assertEquals(2, FakeHostPair.rows.size());

        // 同人新音色：只替换该人条目并追加到末尾
        assertTrue(HostVoicePairStore.persist(FakeHostPair.class, "《初唐》+李世民", "v-li-2"));
        assertEquals(2, FakeHostPair.rows.size());
        assertEquals("《初唐》+李丽质", FakeHostPair.rows.get(0).person);
        assertEquals("《初唐》+李世民", FakeHostPair.rows.get(1).person);
        assertEquals("v-li-2", FakeHostPair.rows.get(1).voice);

        // 新人新增
        assertTrue(HostVoicePairStore.persist(FakeHostPair.class, "《初唐》+秦寿", "v-qin"));
        assertEquals(3, FakeHostPair.rows.size());
        assertEquals("v-qin", HostVoicePairStore.loadAll(FakeHostPair.class).get("《初唐》+秦寿"));
    }

    @Test
    public void testMirrorDeleteMatchesVoiceOrAllOfPerson() {
        // 只删指定音色：同人另一条保留
        assertTrue(HostVoicePairStore.mirrorDelete(FakeHostPair.class, "《初唐》+李世民", "v-li"));
        assertEquals(1, FakeHostPair.rows.size());
        assertEquals("《初唐》+李丽质", FakeHostPair.rows.get(0).person);

        // voiceId 为空：删该人全部
        FakeHostPair.rows.add(new FakeHostPair("《初唐》+李世民", "v-a"));
        FakeHostPair.rows.add(new FakeHostPair("《初唐》+李世民", "v-b"));
        assertTrue(HostVoicePairStore.mirrorDelete(FakeHostPair.class, "《初唐》+李世民", ""));
        for (FakeHostPair r : FakeHostPair.rows) {
            assertNotEquals("《初唐》+李世民", r.person);
        }
        // 不匹配：返回 false 不改表
        assertFalse(HostVoicePairStore.mirrorDelete(FakeHostPair.class, "不存在", null));
    }

    @Test
    public void testDeleteViaHostApiAndFallbackRewrite() {
        assertTrue(HostVoicePairStore.stillHasPerson(FakeHostPair.class, "《初唐》+李世民"));
        assertTrue(HostVoicePairStore.deleteViaHostApi(FakeHostPair.class, "《初唐》+李世民", "v-li"));
        assertFalse(HostVoicePairStore.stillHasPerson(FakeHostPair.class, "《初唐》+李世民"));
        assertEquals(1, FakeHostPair.rows.size());

        // 兜底重写：直接过滤某人的所有行
        assertTrue(HostVoicePairStore.removePersonByRewrite(FakeHostPair.class, "《初唐》+李丽质"));
        assertTrue(FakeHostPair.rows.isEmpty());
        assertFalse(HostVoicePairStore.removePersonByRewrite(FakeHostPair.class, "不存在"));
    }
}