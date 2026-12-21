package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * fix28：ReloadSafety 的文件层原语（复制 / 计数 / 递归删除）真实落盘验证。
 * 这些方法不碰 android.util.Log 的成功路径，可直接在 JVM 上跑。
 */
public class ReloadSafetyFileTest {

    private static Method m(String name, Class<?>... types) throws Exception {
        Method m = ReloadSafety.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    private static void write(File f, String text) throws Exception {
        File p = f.getParentFile();
        if (p != null) {
            p.mkdirs();
        }
        FileOutputStream out = new FileOutputStream(f);
        out.write(text.getBytes("UTF-8"));
        out.close();
    }

    @Test
    public void testCopyFileKeepsBytes() throws Exception {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "rs_copy_" + System.nanoTime());
        File src = new File(tmp, "config.yaml");
        File dst = new File(tmp, "sub/config.yaml.mtbak");
        write(src, "voice: xfpeiyin_A_1\nspeed: 300\n");
        m("copyFile", File.class, File.class).invoke(null, src, dst);
        assertTrue(dst.isFile());
        assertEquals(src.length(), dst.length());
        assertEquals(new String(java.nio.file.Files.readAllBytes(src.toPath()), "UTF-8"),
                new String(java.nio.file.Files.readAllBytes(dst.toPath()), "UTF-8"));
        m("deleteRec", File.class).invoke(null, tmp);
    }

    @Test
    public void testCountRecursive() throws Exception {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "rs_count_" + System.nanoTime());
        write(new File(tmp, "a.wav"), "1");
        write(new File(tmp, "b.wav"), "2");
        write(new File(tmp, "sub/c.wav"), "3");
        int n = (Integer) m("count", File.class).invoke(null, tmp);
        assertEquals(3, n);
        assertEquals(0, (int) (Integer) m("count", File.class).invoke(null, new File(tmp, "nope")));
        m("deleteRec", File.class).invoke(null, tmp);
    }

    @Test
    public void testCopyRecMirrorsTree() throws Exception {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "rs_rec_" + System.nanoTime());
        File src = new File(tmp, "voice");
        write(new File(src, "x.wav"), "aa");
        write(new File(src, "sub/y.wav"), "bbb");
        File dst = new File(tmp, "voice.mtbak");
        m("copyRec", File.class, File.class).invoke(null, src, dst);
        assertTrue(new File(dst, "x.wav").isFile());
        assertTrue(new File(dst, "sub/y.wav").isFile());
        assertEquals(2, (int) (Integer) m("count", File.class).invoke(null, dst));
        m("deleteRec", File.class).invoke(null, src);
        assertFalse(src.exists());
        m("deleteRec", File.class).invoke(null, tmp);
        assertFalse(tmp.exists());
    }

    /** fix33：voice 被清空时，healRoot 必须把备份整体还回来（这就是"文件全被清了"的兜底）。 */
    @Test
    public void testHealRestoresEmptyVoiceFromBackup() throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"), "rs_heal_" + System.nanoTime());
        File voice = new File(root, "voice");
        File vbak = new File(root, "voice.mtbak");
        voice.mkdirs();
        write(new File(vbak, "a.wav"), "a");
        write(new File(vbak, "sub/b.wav"), "b");
        m("healRoot", File.class).invoke(null, root);
        assertEquals(2, (int) (Integer) m("count", File.class).invoke(null, new File(root, "voice")));
        assertFalse(vbak.exists());
        m("deleteRec", File.class).invoke(null, root);
    }

    /** fix33：重载没跑完（voice 0 个文件、备份还在）→ restoreVoice 直接顶回来。 */
    @Test
    public void testRestoreVoiceWhenNothingWritten() throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"), "rs_restore_" + System.nanoTime());
        File vbak = new File(root, "voice.mtbak");
        write(new File(vbak, "x.wav"), "x");
        m("restoreVoice", File.class, int.class, int.class).invoke(null, root, 0, 1);
        assertEquals(1, (int) (Integer) m("count", File.class).invoke(null, new File(root, "voice")));
        m("deleteRec", File.class).invoke(null, root);
    }
}
