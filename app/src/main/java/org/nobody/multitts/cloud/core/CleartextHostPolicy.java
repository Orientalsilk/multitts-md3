package org.nobody.multitts.cloud.core;

import java.net.InetAddress;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 应用层明文 HTTP 的主机判定纯策略：
 * 只允许 HTTPS，或 HTTP 指向本机/局域网私有地址。
 */
public final class CleartextHostPolicy {

    /** 严格 IPv6 字面量字符集：只含十六进制、冒号和点，绝不可能是可解析域名。 */
    private static final Pattern IPV6_LITERAL_CHARS = Pattern.compile("^[0-9A-Fa-f:.]+$");

    private CleartextHostPolicy() {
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
            return isIpv6LocalOrPrivate(host);
        }
        return isIpv4LocalOrPrivate(host);
    }

    /**
     * IPv6 字面量统一按 16 字节地址判定：loopback / ULA(fc00::/7) / link-local(fe80::/10) /
     * site-local(fec0::/10)，以及所有形式的 IPv4-mapped/compatible IPv6。
     * 含冒号的字符串不会被 InetAddress 当作域名解析；且字符集预检已排除非法串。
     */
    private static boolean isIpv6LocalOrPrivate(String host) {
        if (!IPV6_LITERAL_CHARS.matcher(host).matches()) return false;
        try {
            return isLocalOrPrivateAddress(InetAddress.getByName(host));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLocalOrPrivateAddress(InetAddress addr) {
        if (addr == null) return false;
        byte[] b = addr.getAddress();
        if (b == null) return false;
        if (b.length == 4) return isIpv4LocalOrPrivate(addr.getHostAddress());
        if (b.length != 16) return false;
        // ::1
        boolean loopback = b[15] == 1;
        for (int i = 0; loopback && i < 15; i++) {
            if (b[i] != 0) loopback = false;
        }
        if (loopback) return true;
        int first = b[0] & 0xff;
        // fc00::/7 unique-local
        if ((first & 0xfe) == 0xfc) return true;
        // fe80::/10 link-local
        if (first == 0xfe && (b[1] & 0xc0) == 0x80) return true;
        // fec0::/10 deprecated site-local
        if (first == 0xfe && (b[1] & 0xc0) == 0xc0) return true;
        // IPv4-mapped ::ffff:a.b.c.d / IPv4-compatible ::a.b.c.d
        boolean zeroPrefix = true;
        for (int i = 0; zeroPrefix && i < 10; i++) {
            if (b[i] != 0) zeroPrefix = false;
        }
        if (zeroPrefix) {
            boolean mapped = (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff;
            boolean compatible = b[10] == 0 && b[11] == 0;
            if (mapped || compatible) {
                return isIpv4LocalOrPrivate((b[12] & 0xff) + "." + (b[13] & 0xff)
                        + "." + (b[14] & 0xff) + "." + (b[15] & 0xff));
            }
        }
        return false;
    }

    static boolean isIpv4LocalOrPrivate(String host) {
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

    public static boolean isCleartextHttpUrl(String url) {
        if (url == null) return false;
        return url.trim().toLowerCase(Locale.US).startsWith("http://");
    }

    /** 应用层统一 URL 白名单：HTTPS，或 HTTP 指向本机/局域网私有地址。 */
    public static boolean isUrlAllowed(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        try {
            java.net.URI u = new java.net.URI(trimmed);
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

    /** 仅允许 GitHub / GitHubusercontent 的 HTTPS 下载地址。 */
    public static boolean isGithubHttpsUrl(String url) {
        if (url == null) return false;
        try {
            java.net.URI u = new java.net.URI(url.trim());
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

    /** 把 URL 归一化成小写 host；解析失败时按已知域名片段兜底，认不出返回空串。 */
    public static String normalizeHostBucket(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        String trimmed = url.trim();
        try {
            java.net.URL u = new java.net.URL(trimmed);
            String host = u.getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            String s = trimmed.toLowerCase(Locale.ROOT);
            if (s.contains("bigmodel.cn")) return "open.bigmodel.cn";
            if (s.contains("generativelanguage.googleapis.com")) return "generativelanguage.googleapis.com";
            if (s.contains("deepseek.com")) return "api.deepseek.com";
            if (s.contains("dashscope.aliyuncs.com")) return "dashscope.aliyuncs.com";
            if (s.contains("siliconflow.cn")) return "api.siliconflow.cn";
            if (s.contains("api.groq.com")) return "api.groq.com";
            return "";
        }
    }
}
