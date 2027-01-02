package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 声音池的平台命名规则（MultiTTS 与 Legado 共用的平台分组约定）。
 *
 * <p>所有平台元数据收束在单一 {@link #SPECS} 表：规范键、显示名、所属厂商族、别名都由这一张表派生，
 * 不再维护 KNOWN_CODES / 别名 if 链 / platformDisplayName if 链 / family if 链多套平行分支。
 * 规则与 Legado 侧 VoicePlatformResolver 保持同一份平台口径（两边独立实现，无代码依赖）。
 */
public class VoicePlatformNaming {

    protected VoicePlatformNaming() {}

    /** 单个平台的完整规格。 */
    private static final class PlatformSpec {
        final String code;
        final String label;
        final String familyKey;
        final String familyLabel;
        final String[] aliases;

        PlatformSpec(String code, String label, String familyKey, String familyLabel, String... aliases) {
            this.code = code;
            this.label = label;
            this.familyKey = familyKey;
            this.familyLabel = familyLabel;
            this.aliases = aliases;
        }
    }

    // 顺序即展示/识别优先级（具体平台在前，通配短的在后）。
    private static final PlatformSpec[] SPECS = {
            new PlatformSpec("xfpeiyin", "讯飞配音", "family:xfpeiyin", "讯飞"),
            new PlatformSpec("volc_translate", "火山翻译", "family:bytedance", "字节/火山", "volc"),
            new PlatformSpec("bdetts", "百度离线", "family:baidu", "百度"),
            new PlatformSpec("bdotts", "百度在线", "family:baidu", "百度"),
            new PlatformSpec("bytedance", "字节离线", "family:bytedance", "字节/火山"),
            new PlatformSpec("microsoft", "微软离线", "family:microsoft", "微软", "msctts"),
            new PlatformSpec("ms", "微软离线", "family:microsoft", "微软"),
            new PlatformSpec("microsoft_translate", "微软翻译", "family:microsoft", "微软",
                    "ms_translate", "mstranslate", "mstrans", "bingtts"),
            new PlatformSpec("xiaomi", "小米语音", "family:xiaomi", "小米", "xinghe"),
            new PlatformSpec("edgetts", "Edge", "family:microsoft", "微软"),
            new PlatformSpec("baidu", "百度", "family:baidu", "百度"),
            new PlatformSpec("sogou", "搜狗TTS", "sogou", "搜狗TTS", "sougou"),
            new PlatformSpec("vivo", "vivo", "vivo", "vivo"),
            new PlatformSpec("ggtrans", "Google", "family:google", "Google"),
            new PlatformSpec("http_aispeech", "爱吆语音", "http_aispeech", "爱吆语音"),
            new PlatformSpec("cloud_dashscope", "阿里云百炼", "cloud_dashscope", "阿里云百炼", "cloud_alibaba"),
            new PlatformSpec("cloud_mimo", "小米 MiMo", "family:xiaomi", "小米"),
            new PlatformSpec("cloud_fishaudio", "Fish Audio", "cloud_fishaudio", "Fish Audio", "cloud_fish"),
            new PlatformSpec("cloud_azure", "微软 Azure", "family:microsoft", "微软"),
            new PlatformSpec("cloud_polly", "Amazon Polly", "cloud_polly", "Amazon Polly"),
            new PlatformSpec("cloud_volcengine", "火山引擎", "family:bytedance", "字节/火山"),
            new PlatformSpec("cloud_gemini", "Google Gemini", "family:google", "Google"),
            new PlatformSpec("cloud_zhipu", "智谱 GLM", "cloud_zhipu", "智谱 GLM"),
            new PlatformSpec("cloud_openaicompat", "OpenAI 兼容", "cloud_openaicompat", "OpenAI 兼容",
                    "cloud_openai_compat"),
            new PlatformSpec("cloud_openai", "OpenAI", "cloud_openai", "OpenAI"),
    };

    private static final Map<String, PlatformSpec> SPEC_BY_CODE = new HashMap<>();
    private static final Map<String, String> ALIAS_TO_CANONICAL = new HashMap<>();
    private static final String[] KNOWN_CODES;

    static {
        List<String> tokens = new ArrayList<>();
        for (PlatformSpec spec : SPECS) {
            SPEC_BY_CODE.put(spec.code, spec);
            tokens.add(spec.code);
        }
        for (PlatformSpec spec : SPECS) {
            for (String alias : spec.aliases) {
                ALIAS_TO_CANONICAL.put(alias, spec.code);
                tokens.add(alias);
            }
        }
        // 长的放前面，避免 cloud_openai 误吃 cloud_openaicompat。
        Collections.sort(tokens, (a, b) -> b.length() - a.length());
        KNOWN_CODES = tokens.toArray(new String[0]);
    }

    /** 把不同拼写归到同一个平台键，保证分组不会出现「小米 / xinghe」两段。 */
    public static String canonicalCode(String code) {
        if (code == null) return "";
        String c = code.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return "";
        String alias = ALIAS_TO_CANONICAL.get(c);
        return alias != null ? alias : c;
    }

    /** 平台键 → 用户可读的短标签（用于导出前缀、界面副行与分组标题）。 */
    public static String platformDisplayName(String code) {
        String c = canonicalCode(code);
        if (c.isEmpty()) return "";
        PlatformSpec spec = SPEC_BY_CODE.get(c);
        if (spec != null) return spec.label;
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
        if (c.startsWith("family:")) return c;
        PlatformSpec spec = SPEC_BY_CODE.get(c);
        if (spec != null) return spec.familyKey;
        if (c.contains("huoshan")) return "family:bytedance";
        return c;
    }

    /** 所属公司/品牌分组的用户可读标签。 */
    public static String platformFamilyName(String codeOrFamilyKey) {
        String c = codeOrFamilyKey == null ? "" : codeOrFamilyKey.trim();
        if (c.isEmpty()) return "";
        String key = c.startsWith("family:") ? c : platformFamilyKey(c);
        for (PlatformSpec spec : SPECS) {
            if (spec.familyKey.equals(key)) return spec.familyLabel;
        }
        if (key.startsWith("family:")) return key.substring("family:".length());
        return platformDisplayName(key);
    }

    /** 从已解析出的引擎显示名反推家族（用于 value 解析失败、但 name 前缀带引擎名的旧数据）。 */
    public static String familyKeyForLabel(String label) {
        String l = label == null ? "" : label.trim();
        if (l.isEmpty()) return "";
        String low = l.toLowerCase(Locale.ROOT);
        String alias = resolveChineseLabelAlias(low);
        if (!alias.isEmpty()) {
            return platformFamilyKey(alias);
        }
        if (low.contains("微软") || low.contains("edge") || low.contains("azure") || low.equals("ms")) {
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
        String cached = ENGINE_CODE_CACHE.get(id);
        if (cached != null) return cached;
        String resolved = resolveEngineCodeUncached(id);
        if (ENGINE_CODE_CACHE.size() < ENGINE_CODE_CACHE_LIMIT) {
            String previous = ENGINE_CODE_CACHE.putIfAbsent(id, resolved);
            if (previous != null) return previous;
        }
        return resolved;
    }

    private static final int ENGINE_CODE_CACHE_LIMIT = 512;
    private static final ConcurrentHashMap<String, String> ENGINE_CODE_CACHE = new ConcurrentHashMap<>();

    private static String resolveEngineCodeUncached(String id) {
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
            String token = second > "cloud_".length() ? bare.substring(0, second) : bare;
            return canonicalCode(token);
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
        // 先允许直接写规范键/别名（如 bdetts、mstrans、xinghe）
        String direct = canonicalCode(s);
        if (!direct.isEmpty() && SPEC_BY_CODE.containsKey(direct)) {
            return direct;
        }
        if (s.equals("微软翻译") || s.equals("microsofttranslate") || s.equals("microsoft翻译")) {
            return "microsoft_translate";
        }
        // 微软离线：microsoft/ms/msctts；历史库名“微软语音”也是这个离线引擎。
        // “微软在线”不是单一平台名（在线含 mstrans=微软翻译、edgetts=Edge），不能归到离线。
        if (s.equals("微软离线") || s.equals("微软语音") || s.equals("ms")) {
            return "microsoft";
        }
        if (s.equals("edge") || s.equals("edge接口") || s.equals("edgetts")) return "edgetts";
        if (s.equals("微软azure") || s.equals("azure") || s.equals("microsoftazure")) return "cloud_azure";
        if (s.equals("百度") || s.equals("baidu")) return "baidu";
        if (s.equals("bdotts") || s.equals("百度在线") || s.equals("百度在线tts")) return "bdotts";
        if (s.equals("bdetts") || s.equals("百度离线") || s.equals("百度离线tts")) return "bdetts";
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

    /** 引擎 code 的兜底显示名：能识别平台时用平台标签，否则保留去空白后的 code。 */
    public static String friendlyEngineName(String code) {
        if (code == null) return "";
        String c = code.trim();
        if (c.isEmpty()) return "";
        String platform = resolveEngineCode(c);
        if (!platform.isEmpty()) {
            String label = platformDisplayName(platform);
            if (!label.isEmpty()) return label;
        }
        return c;
    }

    /**
     * 判断目录中的引擎名是否只是占位/历史脏值（空、未知、云端、或直接等于引擎 code）。
     * 这类名称允许被 YAML 权威名覆盖，真实业务名则保留。
     */
    public static boolean isPlaceholderEngineName(String existingName, String code) {
        String n = existingName == null ? "" : existingName.trim();
        if (n.isEmpty()) return true;
        if (n.equalsIgnoreCase("未知引擎") || n.equalsIgnoreCase("未知") || n.equalsIgnoreCase("云端")) {
            return true;
        }
        String c = code == null ? "" : code.trim();
        return !c.isEmpty() && n.equalsIgnoreCase(c);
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

    private static boolean equalsOrPrefixed(String text, String token) {
        if (text == null || token == null || token.isEmpty()) return false;
        if (!text.startsWith(token)) return false;
        return matchesCode(text, token);
    }
}
