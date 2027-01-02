package org.nobody.multitts.cloud.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 内置音色词典 assets 流读取与缓存（从 BuiltinVoiceDict 迁入）：
 * 通过注入的 {@link Opener} 读取流并缓存 UTF-8 文本，失败返回空串并容忍；无 Android 依赖。
 */
public final class BuiltinVoiceDictSource {

    private BuiltinVoiceDictSource() {
    }

    public static final String ASSET = "custom_voice_dict_seed.yaml";

    public interface Opener {
        InputStream open(String name) throws Exception;
    }

    private static volatile Opener opener;
    private static volatile String cached;

    public static void setOpener(Opener o) {
        opener = o;
        cached = null;
    }

    public static boolean hasOpener() {
        return opener != null;
    }

    public static synchronized String yaml() {
        String c = cached;
        if (c != null) return c;
        String out = "";
        Opener o = opener;
        if (o != null) {
            InputStream in = null;
            try {
                in = o.open(ASSET);
                if (in != null) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
                    out = bos.toString("UTF-8");
                }
            } catch (Throwable ignored) {
                out = "";
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (out == null) out = "";
        cached = out;
        return out;
    }

    public static synchronized void invalidate() {
        cached = null;
    }
}
