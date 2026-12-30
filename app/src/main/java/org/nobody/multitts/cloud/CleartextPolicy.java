package org.nobody.multitts.cloud;

import android.net.Uri;

import java.io.IOException;
import java.util.Locale;

/**
 * 应用层明文 HTTP 策略。
 *
 * Android 的 network_security_config 不支持 RFC1918 CIDR 通配（例如 192.168.0.0/16），
 * 所以清单保留 usesCleartextTraffic 以兼容局域网 TTS/WebDAV；所有自建网络请求在发起前
 * 统一调用这里校验：只允许 HTTPS，或 HTTP 指向本机/局域网私有地址。
 */
public final class CleartextPolicy {

    private CleartextPolicy() {
    }

    public static boolean isLocalOrPrivateHost(String rawHost) {
        if (rawHost == null) return false;
        String host = rawHost.trim().toLowerCase(Locale.US);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty()) return false;
        if ("localhost".equals(host) || host.endsWith(".localhost")
                || "localhost.localdomain".equals(host) || host.endsWith(".local")) {
            return true;
        }
        if (host.indexOf(':') >= 0) {
            // IPv4-mapped IPv6（如 ::ffff:127.0.0.1）：剥掉前缀按 IPv4 判定
            if (host.startsWith("::ffff:")) {
                return isIpv4LocalOrPrivate(host.substring("::ffff:".length()));
            }
            // IPv6 loopback / unique-local / link-local
            return "::1".equals(host) || host.startsWith("fc") || host.startsWith("fd")
                    || host.startsWith("fe8") || host.startsWith("fe9")
                    || host.startsWith("fea") || host.startsWith("feb");
        }
        return isIpv4LocalOrPrivate(host);
    }

    private static boolean isIpv4LocalOrPrivate(String host) {
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        int[] nums = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                if (parts[i].isEmpty() || parts[i].length() > 3) return false;
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) return false;
                nums[i] = v;
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (nums[0] == 127) return true;                         // 127.0.0.0/8
        if (nums[0] == 10) return true;                          // 10.0.0.0/8
        if (nums[0] == 192 && nums[1] == 168) return true;       // 192.168.0.0/16
        if (nums[0] == 172 && nums[1] >= 16 && nums[1] <= 31) return true; // 172.16.0.0/12
        if (nums[0] == 169 && nums[1] == 254) return true;       // link-local
        return false;
    }

    public static boolean isUrlAllowed(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        try {
            Uri u = Uri.parse(trimmed);
            String scheme = u.getScheme();
            if (scheme == null) return false;
            scheme = scheme.toLowerCase(Locale.US);
            if ("https".equals(scheme)) return true;
            if (!"http".equals(scheme)) return false;
            return isLocalOrPrivateHost(u.getHost());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isCleartextHttpUrl(String url) {
        if (url == null) return false;
        return url.trim().toLowerCase(Locale.US).startsWith("http://");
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
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url.trim());
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.US);
            return "github.com".equals(host) || host.endsWith(".githubusercontent.com")
                    || host.endsWith(".github.com");
        } catch (Throwable ignored) {
            return false;
        }
    }
}