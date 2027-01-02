package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.CleartextHostPolicy;

import java.io.IOException;

/**
 * 应用层明文 HTTP 策略。
 *
 * Android 的 network_security_config 不支持 RFC1918 CIDR 通配（例如 192.168.0.0/16），
 * 所以清单保留 usesCleartextTraffic 以兼容局域网 TTS/WebDAV；所有自建网络请求在发起前
 * 统一调用这里校验：只允许 HTTPS，或 HTTP 指向本机/局域网私有地址。
 * 主机地址判定已迁至 {@link CleartextHostPolicy}。
 */
public final class CleartextPolicy {

    private CleartextPolicy() {
    }

    public static boolean isLocalOrPrivateHost(String rawHost) {
        return CleartextHostPolicy.isLocalOrPrivateHost(rawHost);
    }

    public static boolean isUrlAllowed(String url) {
        return CleartextHostPolicy.isUrlAllowed(url);
    }

    public static boolean isCleartextHttpUrl(String url) {
        return CleartextHostPolicy.isCleartextHttpUrl(url);
    }

    public static void requireAllowed(String url) throws IOException {
        if (!isUrlAllowed(url)) {
            throw new IOException("安全限制：远程地址必须使用 HTTPS；明文 HTTP 仅允许 localhost / 127.0.0.1 / 10.x / 192.168.x / 172.16-31.x 等本机或局域网地址");
        }
    }

    /**
     * 关闭自动重定向。云端 API 端点不应被 302 悄悄带走到明文地址；
     * 调用方随后读取响应码时，3xx 会按既有逻辑 fail-closed（拒绝跟随）。
     */
    public static void disableAutoRedirects(java.net.HttpURLConnection c) {
        if (c == null) return;
        try {
            c.setInstanceFollowRedirects(false);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isGithubHttpsUrl(String url) {
        return CleartextHostPolicy.isGithubHttpsUrl(url);
    }
}
