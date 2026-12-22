package org.nobody.multitts.cloud;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * fix50：内置音色词典改为读 APK 里的 assets（不再 gzip+base64 塞 dex）。
 *
 * 数据来源：{@code assets/custom_voice_dict_seed.yaml}，seed v15（1310 条 = 离线 845 + 在线 465，纯新表重建，已清理旧词典 20 条历史兜底），
 * 采用 schema v2 声学字段（质量分/场景/语速/F0/HNR/Jitter/Shimmer 等），由 tools/gen_voice_seed.py 生成。
 * dex 里原来那段 base64 已整段删除，改由 {@link #setOpener} 注入 AssetManager
 * 读流；读不到返回空串，调用方（CustomVoiceDictStore）必须容忍。
 *
 * 单测（JVM）里没有 AssetManager，测试直接读同一份 assets 文件。
 */
final class BuiltinVoiceDict {

    private BuiltinVoiceDict() {}

    /** assets 里的文件名。 */
    static final String ASSET = "custom_voice_dict_seed.yaml";

    /** 读流入口，真机由 CustomVoiceDictStore 用 AssetManager 注入。 */
    interface Opener {
        InputStream open(String name) throws Exception;
    }

    private static volatile Opener opener;
    private static volatile String cached;

    /** 注入 assets 读流入口（重复注入会清缓存，便于测试替换）。 */
    static void setOpener(Opener o) {
        opener = o;
        cached = null;
    }

    /** 当前是否已经有读流入口。 */
    static boolean hasOpener() {
        return opener != null;
    }

    /** assets 里的完整 YAML 文本；失败返回空串。 */
    static synchronized String yaml() {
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

    /** 丢掉缓存（种子重建、热更新 assets 后强制重读）。 */
    static synchronized void invalidate() {
        cached = null;
    }
}
