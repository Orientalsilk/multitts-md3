package org.nobody.multitts.cloud;

import java.util.Locale;

/**
 * 声音池的平台命名规则（MultiTTS 与 Legado 共用的平台分组约定）。
 *
 * <p>只改 voice_pool.yaml 里既有字段 {@code name}，不新增 YAML 字段：宿主仍按
 * {@code VoiceItem(activate/group/name/value)} 蛇形解析，新增未知字段会导致宿主反序列化失败。
 *
 * <p>统一后的显示名为「平台 · 音色名」，例如：
 * <ul>
 *   <li>{@code cloud_gemini_Algieba} + {@code Algieba} → {@code Google Gemini · Algieba}</li>
 *   <li>{@code bdetts_xxx} + {@code 国学大师24k} → {@code bdetts · 国学大师24k}</li>
 *   <li>{@code xiaomi_xxx} + {@code 星河} → {@code 小米语音 · 星河}</li>
 *   <li>{@code xfpeiyin_xxx} + {@code 晓萱} → {@code 讯飞配音 · 晓萱}</li>
 * </ul>
 * 已经带平台前缀的名称保持原样，避免二次叠加。
 */
public final class VoicePlatformNaming {

    private VoicePlatformNaming() {}

    /** 按最长前缀优先排列；匹配时要求后面是结尾或分隔符，避免 cloud_openai 误吃 cloud_openaicompat。 */
    private static final String[] KNOWN_CODES = {
            "cloud_openaicompat",
            "cloud_openai_compat",
            "cloud_volcengine",
            "cloud_dashscope",
            "cloud_alibaba",
            "cloud_fishaudio",
            "cloud_fish",
            "cloud_gemini",
            "cloud_azure",
            "cloud_polly",
            "cloud_mimo",
            "cloud_zhipu",
            "cloud_openai",
            "volc_translate",
            "http_aispeech",
            "xfpeiyin",
            "microsoft",
            "msctts",
            "bytedance",
            "edgetts",
            "xiaomi",
            "xinghe",
            "bdetts",
            "bdotts",
            "baidu",
            "sogou",
            "vivo",
            "ggtrans",
    };

    /** 把不同拼写归到同一个平台键，保证 Legado 分组不会出现「小米 / xinghe」两段。 */
    public static String canonicalCode(String code) {
        if (code == null) return "";
        String c = code.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return "";
        if ("xinghe".equals(c)) return "xiaomi";
        if ("msctts".equals(c)) return "microsoft";
        if ("cloud_alibaba".equals(c)) return "cloud_dashscope";
        if ("cloud_fish".equals(c)) return "cloud_fishaudio";
        if ("cloud_openai_compat".equals(c)) return "cloud_openaicompat";
        return c;
    }

    /** 平台键 → 用户可读的短标签（用于导出前缀与 Legado 分组标题）。 */
    public static String platformDisplayName(String code) {
        String c = canonicalCode(code);
        if (c.isEmpty()) return "";
        if ("xfpeiyin".equals(c)) return "讯飞配音";
        if ("volc_translate".equals(c) || "volc".equals(c)) return "火山翻译";
        if ("bdetts".equals(c)) return "bdetts";
        if ("bdotts".equals(c)) return "bdotts";
        if ("bytedance".equals(c)) return "bytedance";
        if ("microsoft".equals(c)) return "微软离线";
        if ("xiaomi".equals(c)) return "小米语音";
        if ("edgetts".equals(c)) return "Edge";
        if ("baidu".equals(c)) return "百度";
        if ("sogou".equals(c)) return "搜狗TTS";
        if ("vivo".equals(c)) return "vivo";
        if ("ggtrans".equals(c)) return "Google";
        if ("http_aispeech".equals(c)) return "爱吆语音";
        if ("cloud_dashscope".equals(c)) return "阿里云百炼";
        if ("cloud_mimo".equals(c)) return "小米 MiMo";
        if ("cloud_fishaudio".equals(c)) return "Fish Audio";
        if ("cloud_azure".equals(c)) return "微软 Azure";
        if ("cloud_polly".equals(c)) return "Amazon Polly";
        if ("cloud_volcengine".equals(c)) return "火山引擎";
        if ("cloud_gemini".equals(c)) return "Google Gemini";
        if ("cloud_zhipu".equals(c)) return "智谱 GLM";
        if ("cloud_openaicompat".equals(c)) return "OpenAI 兼容";
        if ("cloud_openai".equals(c)) return "OpenAI";
        if (c.startsWith("cloud_")) {
            String token = c.substring("cloud_".length()).trim();
            return token.isEmpty() ? "云端引擎" : "云端 · " + token;
        }
        return c;
    }

    /** 从 MultiTTS 的 voiceId（value）解析所属引擎平台键；解析不出返回空串。 */
    public static String resolveEngineCode(String voiceId) {
        if (voiceId == null) return "";
        String id = voiceId.trim();
        if (id.isEmpty()) return "";
        String lower = id.toLowerCase(Locale.ROOT);
        String bare = lower.startsWith("cloud:") ? lower.substring("cloud:".length()) : lower;
        for (String code : KNOWN_CODES) {
            if (matchesCode(bare, code)) return canonicalCode(code);
        }
        // 宿主对 volc / huoshan 系列使用统一编号，兼容旧前缀与包含式写法
        if (bare.startsWith("volc") || bare.contains("huoshan")) return "volc_translate";
        if (bare.startsWith("cloud_")) {
            int second = bare.indexOf('_', "cloud_".length());
            if (second > "cloud_".length()) {
                String token = bare.substring(0, second);
                if (token.length() > "cloud_".length()) return canonicalCode(token);
            }
            return canonicalCode(bare);
        }
        return "";
    }

    private static boolean matchesCode(String lowerId, String code) {
        if (!lowerId.startsWith(code)) return false;
        if (lowerId.length() == code.length()) return true;
        char next = lowerId.charAt(code.length());
        return next == '_' || next == ':' || next == '-' || next == '.'
                || next == '·' || next == '•' || next == '：' || next == '|'
                || next == '｜' || next == ' ' || next == '\u3000';
    }

    /**
     * 统一导出到 voice_pool.yaml 的 name：去掉「有的带引擎前缀、有的不带」的差异。
     *
     * <p>无平台信息（未知 voiceId）时原样返回；已有平台前缀时也原样返回，避免把用户
     * 自行改名或历史已有前缀改坏。
     */
    public static String normalizeVoicePoolName(String voiceId, String rawName) {
        String raw = rawName == null ? "" : rawName.trim();
        if (raw.isEmpty()) return raw;
        String code = resolveEngineCode(voiceId);
        if (code.isEmpty()) return raw;
        String label = platformDisplayName(code);
        if (label.isEmpty()) return raw;
        if (hasPlatformPrefix(raw, code, label)) return raw;
        if (raw.equalsIgnoreCase(code) || raw.equalsIgnoreCase(label)) return raw;
        return label + " · " + raw;
    }

    /** 判断名称是否已经带平台前缀（平台键、规范键、别名或中文标签）。 */
    public static boolean hasPlatformPrefix(String name, String code, String label) {
        if (name == null || name.trim().isEmpty()) return false;
        String s = name.trim().toLowerCase(Locale.ROOT);
        String c = code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
        String l = label == null ? "" : label.trim().toLowerCase(Locale.ROOT);
        if (equalsOrPrefixed(s, l) || equalsOrPrefixed(s, c)) return true;
        if ("xiaomi".equals(c) && (equalsOrPrefixed(s, "xinghe") || equalsOrPrefixed(s, "小米"))) return true;
        if ("microsoft".equals(c) && equalsOrPrefixed(s, "msctts")) return true;
        if ("cloud_gemini".equals(c) && equalsOrPrefixed(s, "gemini")) return true;
        if ("cloud_azure".equals(c) && equalsOrPrefixed(s, "azure")) return true;
        if ("cloud_volcengine".equals(c) && equalsOrPrefixed(s, "volcengine")) return true;
        if ("cloud_dashscope".equals(c) && (equalsOrPrefixed(s, "dashscope") || equalsOrPrefixed(s, "aliyun"))) return true;
        if ("cloud_fishaudio".equals(c) && equalsOrPrefixed(s, "fish")) return true;
        if ("cloud_openaicompat".equals(c) && equalsOrPrefixed(s, "openai兼容")) return true;
        return false;
    }

    private static boolean equalsOrPrefixed(String lowerName, String token) {
        if (token == null || token.isEmpty()) return false;
        if (!lowerName.startsWith(token)) return false;
        if (lowerName.length() == token.length()) return true;
        char next = lowerName.charAt(token.length());
        return next == '·' || next == '•' || next == '-' || next == '_' || next == ':'
                || next == '：' || next == '|' || next == '｜' || next == ' ' || next == '\u3000';
    }
}
