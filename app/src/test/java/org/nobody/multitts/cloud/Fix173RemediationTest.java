package org.nobody.multitts.cloud;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.nobody.multitts.cloud.core.CoreKernel;
import org.nobody.multitts.cloud.core.CoreStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

/** fix173：通用型角色归属边界、增益持久化、AI 统计与 Core 存储/刷新一致性。 */
public class Fix173RemediationTest {

    private File newDir() throws Exception {
        File dir = Files.createTempDirectory("mt-fix173-").toFile();
        dir.deleteOnExit();
        return dir;
    }

    @Test
    public void selfNicknameOnlyResolvesInsideQuotesNotNarration() throws Exception {
        try {
            setRoles("李泰", "李世民", "李承乾", "秦寿", "秦叔宝", "贾蓉");
            assertEquals("李泰", DialogueContextTracker.resolveSelfNicknameRole("“父皇，泰儿句句属实！”"));
            // 旁白里提到昵称不应当作说话人自称
            assertEquals("", DialogueContextTracker.resolveSelfNicknameRole("李世民看向泰儿，缓缓放下茶盏。"));
            assertEquals("", DialogueContextTracker.resolveSelfNicknameRole("“父皇，儿臣告退。”李世民看向泰儿。"));
        } finally {
            setRoles();
        }
    }

    @Test
    public void gainedSpeakerKeyIsStableHashedAndPrefixed() {
        String k1 = AudioPostProcessCallback.speakerGainPrefKey("《某书》+角色甲");
        String k2 = AudioPostProcessCallback.speakerGainPrefKey("《某书》+角色甲");
        String k3 = AudioPostProcessCallback.speakerGainPrefKey("《某书》+角色乙");
        assertEquals(k1, k2);
        assertNotEquals(k1, k3);
        assertTrue(k1.startsWith("speaker_gain_v2_"));
        assertFalse(k1.contains("角色甲"));
        assertEquals("speaker_gain_v2_".length() + 32, k1.length());
    }

    @Test
    public void playedRoleCounterIsSeparateFromAppliedCounter() {
        SlidingWindowSpeakerCache.resetCountersForTest();
        SlidingWindowSpeakerCache.noteApplied();
        SlidingWindowSpeakerCache.notePlayedRole();
        SlidingWindowSpeakerCache.notePlayedRole();
        String summary = SlidingWindowSpeakerCache.getStatsSummary();
        assertTrue(summary.contains("采纳=1"));
        assertTrue(summary.contains("播放归属=2"));
    }

    @Test
    public void coreStoreOverwriteKeepsOldOnFailureAndRestoresOrphanBackup() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        JSONObject v1 = new JSONObject().put("v", 1);
        JSONObject v2 = new JSONObject().put("v", 2);
        assertTrue(store.save("a.json", v1));
        assertTrue(store.save("a.json", v2));
        assertEquals(2, store.load("a.json").optInt("v"));
        assertFalse(new File(dir, "a.json.tmp").exists());
        assertFalse(new File(dir, "a.json.bak").exists());

        // 临时文件位置被占用导致写失败：旧文件必须原样保留
        File blockingTmp = new File(dir, "a.json.tmp");
        assertTrue(blockingTmp.mkdir());
        assertFalse(store.save("a.json", new JSONObject().put("v", 3)));
        assertEquals(2, store.load("a.json").optInt("v"));
        // 失败收尾会清掉临时路径，旧文件仍保持 v2
        assertFalse(blockingTmp.exists());

        // 模拟断电后只剩 .bak：重启应自动恢复目标文件
        File target = new File(dir, "a.json");
        File bak = new File(dir, "a.json.bak");
        Files.write(bak.toPath(), v1.toString().getBytes(StandardCharsets.UTF_8));
        assertTrue(target.delete());
        CoreStore reopened = new CoreStore(dir);
        assertEquals(1, reopened.load("a.json").optInt("v"));
        assertFalse(bak.exists());
    }

    @Test
    public void coreKernelReloadAllIsTransactional() throws Exception {
        File dir = newDir();
        CoreKernel k = CoreKernel.forDir(dir);
        CoreStore store = k.store();
        writeCore(store, "旧音色", "旧角色", "旧偏好");

        CoreKernel prev = CoreKernel.swapInstanceForTest(k);
        try {
            long g0 = CoreKernel.generation();
            long g1 = CoreKernel.reloadAll();
            assertEquals(g0 + 1, g1);
            assertEquals("旧音色", k.voicePool().all().get(0).name);
            assertEquals("旧角色", k.roles().get("《书》+甲"));
            assertEquals("旧偏好", k.prefs().getString("k", ""));

            // 一份损坏 + 其他文件已更新：整批回滚，旧状态与 generation 都不能变
            store.save("voice_pool.json", voiceJson("新音色"));
            store.save("role_bindings.json", rolesJson("新角色"));
            store.save("preferences.json", prefsJson("新偏好"));
            Files.write(new File(dir, "catalog.json").toPath(), "{broken".getBytes(StandardCharsets.UTF_8));
            long g2 = CoreKernel.reloadAll();
            assertEquals(g1, g2);
            assertEquals("旧音色", k.voicePool().all().get(0).name);
            assertEquals("旧角色", k.roles().get("《书》+甲"));
            assertEquals("旧偏好", k.prefs().getString("k", ""));

            // 全部合法：统一发布新状态并递增 generation
            writeCore(store, "新音色", "新角色", "新偏好");
            long g3 = CoreKernel.reloadAll();
            assertEquals(g1 + 1, g3);
            assertEquals("新音色", k.voicePool().all().get(0).name);
            assertEquals("新角色", k.roles().get("《书》+甲"));
            assertEquals("新偏好", k.prefs().getString("k", ""));
        } finally {
            CoreKernel.swapInstanceForTest(prev);
        }
    }

    private static void writeCore(CoreStore store, String voice, String role, String pref) throws Exception {
        assertTrue(store.save("voice_pool.json", voiceJson(voice)));
        assertTrue(store.save("catalog.json", new JSONObject()
                .put("schema", 1).put("engines", new JSONArray()).put("speakers", new JSONArray())));
        assertTrue(store.save("role_bindings.json", rolesJson(role)));
        assertTrue(store.save("role_rules.json", new JSONObject().put("schema", 1).put("rules", new JSONArray())));
        assertTrue(store.save("preferences.json", prefsJson(pref)));
    }

    private static JSONObject voiceJson(String name) throws Exception {
        return new JSONObject().put("schema", 1).put("voices", new JSONArray()
                .put(new JSONObject().put("id", "v1").put("name", name).put("group", "青年").put("enabled", true)));
    }

    private static JSONObject rolesJson(String voice) throws Exception {
        return new JSONObject().put("schema", 1).put("bindings", new JSONArray()
                .put(new JSONObject().put("person", "《书》+甲").put("voice", voice)));
    }

    private static JSONObject prefsJson(String value) throws Exception {
        return new JSONObject().put("schema", 1).put("data", new JSONObject().put("k", value));
    }

    private static void setRoles(String... roles) throws Exception {
        java.lang.reflect.Field f = DialogueContextTracker.class.getDeclaredField("sSortedRoleNames");
        f.setAccessible(true);
        f.set(null, new java.util.ArrayList<>(java.util.Arrays.asList(roles)));
    }
}
