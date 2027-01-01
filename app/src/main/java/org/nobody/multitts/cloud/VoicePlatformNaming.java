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
            "microsoft_translate",
            "ms_translate",
            "mstranslate",
            "mstrans",
            "volc_translate",
            "http_aispeech",
            "xfpeiyin",
            "bingtts",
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
            "sougou",
            "vivo",
            "ggtrans",
            "ms",
    };

    /** 把不同拼写归到同一个平台键，保证 Legado 分组不会出现「小米 / xinghe」两段。 */
    public static String canonicalCode(String code) {
        if (code == null) return "";
        String c = code.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return "";
        if ("xinghe".equals(c)) return "xiaomi";
        if ("msctts".equals(c)) return "microsoft";
        if ("ms_translate".equals(c) || "mstranslate".equals(c) || "mstrans".equals(c)
                || "bingtts".equals(c)) {
            return "microsoft_translate";
        }
        if ("cloud_alibaba".equals(c)) return "cloud_dashscope";
        if ("cloud_fish".equals(c)) return "cloud_fishaudio";
        if ("cloud_openai_compat".equals(c)) return "cloud_openaicompat";
        if ("sougou".equals(c)) return "sogou";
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
        if ("bytedance".equals(c)) return "字节在线";
        if ("microsoft".equals(c) || "ms".equals(c)) return "微软离线";
        if ("microsoft_translate".equals(c)) return "微软翻译";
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

    /**
     * 平台「所属公司/品牌」分组键：同一家公司的在线、离线、翻译版引擎归到同一组，
     * 但行内副行仍用 {@link #platformDisplayName(String)} 显示具体引擎名。
     */
    public static String platformFamilyKey(String code) {
        String c = canonicalCode(code);
        if (c.isEmpty()) return "";
        if ("family:microsoft".equals(c) || "family:baidu".equals(c)
                || "family:bytedance".equals(c) || "family:xiaomi".equals(c)
                || "family:xfpeiyin".equals(c) || "family:google".equals(c)) {
            return c;
        }
        if ("microsoft".equals(c) || "microsoft_translate".equals(c)
                || "edgetts".equals(c) || "cloud_azure".equals(c) || "ms".equals(c)) {
            return "family:microsoft";
        }
        if ("bdetts".equals(c) || "bdotts".equals(c) || "baidu".equals(c)) {
            return "family:baidu";
        }
        if ("bytedance".equals(c) || "volc_translate".equals(c) || "volc".equals(c)
                || "cloud_volcengine".equals(c) || c.contains("huoshan")) {
            return "family:bytedance";
        }
        if ("xiaomi".equals(c) || "cloud_mimo".equals(c)) {
            return "family:xiaomi";
        }
        if ("xfpeiyin".equals(c)) {
            return "family:xfpeiyin";
        }
        if ("ggtrans".equals(c) || "cloud_gemini".equals(c)) {
            return "family:google";
        }
        return c;
    }

    /** 所属公司/品牌分组的用户可读标签。 */
    public static String platformFamilyName(String codeOrFamilyKey) {
        String c = codeOrFamilyKey == null ? "" : codeOrFamilyKey.trim();
        if (c.isEmpty()) return "";
        String key = c.startsWith("family:") ? c : platformFamilyKey(c);
        if ("family:microsoft".equals(key)) return "微软";
        if ("family:baidu".equals(key)) return "百度";
        if ("family:bytedance".equals(key)) return "字节/火山";
        if ("family:xiaomi".equals(key)) return "小米";
        if ("family:xfpeiyin".equals(key)) return "讯飞";
        if ("family:google".equals(key)) return "Google";
        return platformDisplayName(key);
    }

    /** 从已解析出的引擎显示名反推家族（用于 value 解析失败、但 name 前缀带引擎名的旧数据）。 */
    public static String familyKeyForLabel(String label) {
        String l = label == null ? "" : label.trim();
        if (l.isEmpty()) return "";
        String low = l.toLowerCase(Locale.ROOT);
        if (l.contains("微软") || low.contains("edge") || low.contains("azure") || low.equals("ms")) {
            return "family:microsoft";
        }
        if (l.contains("百度") || low.equals("bdetts") || low.equals("bdotts")) {
            return "family:baidu";
        }
        if (l.contains("字节") || l.contains("火山") || low.contains("bytedance") || low.contains("volc")) {
            return "family:bytedance";
        }
        if (l.contains("小米") || l.contains("星河") || low.contains("mimo") || low.equals("xiaomi") || low.equals("xinghe")) {
            return "family:xiaomi";
        }
        if (l.contains("讯飞") || low.equals("xfpeiyin")) {
            return "family:xfpeiyin";
        }
        if (l.contains("google") || low.equals("ggtrans") || low.equals("gemini")) {
            return "family:google";
        }
        return "label:" + l;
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
        // 宿主/旧数据里 voiceId 直接写中文引擎名（例如 value=微软翻译、name=微软翻译•云夏）
        String aliasCode = resolveChineseLabelAlias(lower);
        if (!aliasCode.isEmpty()) return aliasCode;
        // 宿主对 volc / huoshan 系列使用统一编号，兼容旧前缀与包含式写法
        if (isVolcFamilyToken(bare)) return "volc_translate";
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

    /** 只认真正的 volc / huoshan 引擎前缀，避免 volcano/随机音色名被兜底吞掉。 */
    private static boolean isVolcFamilyToken(String bare) {
        if (bare.equals("volc") || bare.equals("huoshan")) return true;
        if (bare.startsWith("volc_") || bare.startsWith("volc-") || bare.startsWith("volc.")
                || bare.startsWith("volctranslate")) return true;
        return bare.startsWith("huoshan_") || bare.startsWith("huoshan-") || bare.startsWith("huoshan.");
    }

    /** 中文显示名/常见别名 → 平台键。 */
    private static String resolveChineseLabelAlias(String lower) {
        String s = lower.replace(" ", "").replace("\u3000", "");
        if (s.equals("微软翻译") || s.equals("microsofttranslate") || s.equals("microsoft翻译")) {
            return "microsoft_translate";
        }
        if (s.equals("微软离线") || s.equals("微软语音") || s.equals("微软在线") || s.equals("ms")) {
            return "microsoft";
        }
        if (s.equals("edge") || s.equals("edge接口") || s.equals("edgetts")) return "edgetts";
        if (s.equals("微软azure") || s.equals("azure") || s.equals("microsoftazure")) return "cloud_azure";
        if (s.equals("百度") || s.equals("baidu")) return "baidu";
        if (s.equals("bdotts") || s.equals("百度在线") || s.equals("百度在线tts")) return "bdotts";
        if (s.equals("字节") || s.equals("字节跳动") || s.equals("字节离线") || s.equals("字节在线")
                || s.equals("bytedance")) {
            return "bytedance";
        }
        if (s.equals("火山") || s.equals("火山翻译") || s.equals("火山翻译tts")) return "volc_translate";
        if (s.equals("火山引擎") || s.equals("volcengine")) return "cloud_volcengine";
        if (s.equals("讯飞") || s.equals("讯飞配音")) return "xfpeiyin";
        if (s.equals("小米") || s.equals("小米语音") || s.equals("小爱")) return "xiaomi";
        if (s.equals("小米mimo") || s.equals("mimo")) return "cloud_mimo";
        if (s.equals("搜狗tts") || s.equals("搜狗") || s.equals("sougou")) return "sogou";
        if (s.equals("google") || s.equals("谷歌")) return "ggtrans";
        if (s.equals("googlegemini") || s.equals("gemini")) return "cloud_gemini";
        if (s.equals("阿里云百炼") || s.equals("百炼") || s.equals("dashscope")
                || s.equals("aliyun") || s.equals("alibaba") || s.equals("通义千问")) {
            return "cloud_dashscope";
        }
        if (s.equals("fishaudio") || s.equals("fish") || s.equals("fish语音")) return "cloud_fishaudio";
        if (s.equals("openai")) return "cloud_openai";
        if (s.equals("openai兼容") || s.equals("openaicompat")) return "cloud_openaicompat";
        if (s.equals("amazonpolly") || s.equals("polly") || s.equals("亚马逊polly")) return "cloud_polly";
        if (s.equals("智谱glm") || s.equals("智谱") || s.equals("zhipu") || s.equals("glm")
                || s.equals("zhipuglm")) {
            return "cloud_zhipu";
        }
        if (s.equals("微软离线tts")) return "microsoft";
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
     * 统一给界面副行/候选列表用的具体引擎名。
     *
     * <p>优先用 voiceId 里的权威平台码（bdetts / bdotts / mstrans / xiaomi / edgetts…）；
     * 解析不到再看 name 自带的「平台 · 音色名」前缀。返回空串表示确实识别不出平台。
     */
    public static String platformLabel(String voiceId, String rawName) {
        String code = resolveEngineCode(voiceId);
        if (!code.isEmpty()) {
            String label = platformDisplayName(code);
            if (!label.isEmpty()) return label;
        }
        String prefix = namePrefix(rawName);
        if (!prefix.isEmpty()) {
            String prefixCode = resolveEngineCode(prefix);
            if (!prefixCode.isEmpty()) return platformDisplayName(prefixCode);
            // 未知但明显是中文引擎名的旧前缀（例如自定义引擎），保留显示；英文可能是音色名，不猜。
            if (prefix.length() <= 16 && containsCjk(prefix)) return prefix;
        }
        return "";
    }

    /** 从「平台 · 音色名」里取出平台前缀；不像前缀时返回空串。 */
    public static String namePrefix(String rawName) {
        if (rawName == null) return "";
        String s = rawName.trim();
        int idx = -1;
        String[] seps = {" · ", " • ", "•", "·", "｜", "|"};
        for (String sep : seps) {
            int i = s.indexOf(sep);
            if (i > 0 && (idx < 0 || i < idx)) idx = i;
        }
        if (idx <= 0 || idx >= s.length() - 1) return "";
        String prefix = s.substring(0, idx).trim();
        if (prefix.isEmpty() || prefix.length() > 32) return "";
        // 已知平台键可能带下划线（如 ms_translate、volc_translate），只有未知前缀才用 -/_ 排除音色名。
        if ((prefix.contains("-") || prefix.contains("_")) && resolveEngineCode(prefix).isEmpty()) {
            return "";
        }
        return prefix;
    }

    /** 去掉显示名里的「平台 · 」前缀，只留下音色名；看不出平台前缀时原样返回。 */
    public static String stripPlatformPrefix(String rawName) {
        if (rawName == null) return "";
        String s = rawName.trim();
        int idx = -1;
        int sepLen = 0;
        boolean bullet = false;
        String[] seps = {" · ", " • ", "•", "·", "｜", "|"};
        for (String sep : seps) {
            int i = s.indexOf(sep);
            if (i > 0 && (idx < 0 || i < idx)) {
                idx = i;
                sepLen = sep.length();
                bullet = sep.indexOf('•') >= 0;
            }
        }
        if (idx <= 0 || idx + sepLen >= s.length()) return s;
        String prefix = s.substring(0, idx).trim();
        String rest = s.substring(idx + sepLen).trim();
        if (rest.isEmpty() || prefix.isEmpty()) return s;
        if (bullet || !resolveEngineCode(prefix).isEmpty()) return rest;
        return s;
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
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
        String canonical = canonicalCode(c);
        String prefix = namePrefix(name);
        if (!prefix.isEmpty()) {
            String prefixCode = resolveEngineCode(prefix);
            if (!prefixCode.isEmpty() && prefixCode.equals(canonical)) return true;
        }
        return equalsOrPrefixed(s, canonical);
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
