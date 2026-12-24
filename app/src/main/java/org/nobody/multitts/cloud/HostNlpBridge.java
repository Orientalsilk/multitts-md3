package org.nobody.multitts.cloud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * fix147：宿主内置 NLP（Ner / Ngr）的只读桥接。
 *
 * <p>职责边界：
 * <ul>
 *   <li>只负责把短文本交给宿主内置模型，返回“人名提及”或“性别倾向标签”；</li>
 *   <li>不判断说话人、不写宿主字段、不参与音色选择；</li>
 *   <li>宿主没有类、模型未初始化、JNI 缺失或调用异常时一律降级为空结果，不影响 TTS。</li>
 * </ul>
 *
 * <p>宿主 {@code O6.f.c} 已经是懒加载的 Ner 单例，优先复用它，避免重复解压模型和重复 native 初始化。
 * 不碰 HanLP，也不调用 NewWordDiscover。
 */
public final class HostNlpBridge {

    private static final String HOST_ROLE_ANALYZER = "O6.f";
    private static final String HOST_ROLE_ANALYZER_NER_FIELD = "c";
    private static final String HOST_NER_CLASS = "org.nobody.multitts.tts.jni.Ner";
    private static final String HOST_NGR_CLASS = "org.nobody.multitts.tts.jni.Ngr";
    private static final int NER_MAX_CHARS = 30;
    private static final int NER_WINDOW_STEP = 15;
    private static final int MAX_NAMES = 32;

    private HostNlpBridge() {
    }

    /** 测试/上层可替换的最小引擎接口；生产实现走宿主反射。 */
    public interface Engine {
        /** 返回文本中的人名提及；失败可返回 null。 */
        List<String> recognizeNames(String text);

        /** 返回性别标签；无法判断返回 null。标签含义由调用方校准，桥接层不解释 0/1。 */
        Integer predictGenderLabel(String name);
    }

    private static final Object LOCK = new Object();
    private static volatile Engine sHostEngine;
    private static volatile Engine sTestEngine;

    /** 仅测试用：注入 fake 引擎；传 null 恢复宿主实现。 */
    static void setEngineForTest(Engine engine) {
        sTestEngine = engine;
    }

    /**
     * 识别人名提及。文本过长时按标点和 30 字窗口切块，避免超过 Ner 模型固定输入长度。
     * 返回结果已 trim、去重、过滤空值和单字；不做角色合法性判断。
     */
    public static List<String> recognizeNames(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return Collections.emptyList();
        Engine engine = engine();
        if (engine == null) return Collections.emptyList();
        List<String> names = new ArrayList<>();
        for (String chunk : splitForNer(clean)) {
            try {
                List<String> part;
                synchronized (engine) {
                    part = engine.recognizeNames(chunk);
                }
                appendSanitized(names, part);
            } catch (Throwable ignored) {
                // 单块失败不影响其他块；NLP 始终是可降级证据。
            }
        }
        return names;
    }

    /** 预测单个姓名的性别标签；无模型/失败返回 null。 */
    public static Integer predictGenderLabel(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) return null;
        Engine engine = engine();
        if (engine == null) return null;
        try {
            synchronized (engine) {
                return engine.predictGenderLabel(clean);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 是否把 roleTag 识别成宿主语种标签（lang:zh / lang:en 等）。 */
    public static boolean isLanguageTag(String roleTag) {
        return roleTag != null && roleTag.trim().toLowerCase(java.util.Locale.ROOT).startsWith("lang:");
    }

    private static Engine engine() {
        Engine test = sTestEngine;
        if (test != null) return test;
        Engine host = sHostEngine;
        if (host != null) return host;
        synchronized (LOCK) {
            host = sHostEngine;
            if (host == null) {
                host = new HostEngine();
                sHostEngine = host;
            }
            return host;
        }
    }

    private static List<String> splitForNer(String text) {
        List<String> chunks = new ArrayList<>();
        String[] parts = text.split("[，。！？；：、,.!?;:\\r\\n]+");
        for (String raw : parts) {
            String part = raw == null ? "" : raw.trim();
            if (part.length() < 2) continue;
            if (part.length() <= NER_MAX_CHARS) {
                chunks.add(part);
                continue;
            }
            for (int start = 0; start < part.length(); start += NER_WINDOW_STEP) {
                int end = Math.min(part.length(), start + NER_MAX_CHARS);
                if (end - start < 2) break;
                chunks.add(part.substring(start, end));
                if (end == part.length()) break;
            }
        }
        return chunks;
    }

    private static void appendSanitized(List<String> out, List<?> raw) {
        if (raw == null || raw.isEmpty()) return;
        Set<String> seen = new LinkedHashSet<>(out);
        for (Object item : raw) {
            if (!(item instanceof String)) continue;
            String n = ((String) item).trim();
            if (n.length() < 2 || isLanguageTag(n)) continue;
            if (seen.add(n)) out.add(n);
            if (out.size() >= MAX_NAMES) return;
        }
    }

    /** 生产实现：所有宿主访问都经过 HostReflection，失败返回空。 */
    private static final class HostEngine implements Engine {

        private final Object nerLock = new Object();
        private final Object ngrLock = new Object();
        private volatile Object ner;
        private volatile Object ngr;

        @Override
        public List<String> recognizeNames(String text) {
            Object model = ner();
            if (model == null) return Collections.emptyList();
            Object result;
            synchronized (model) {
                result = HostReflection.call(model, "a", text);
            }
            if (!(result instanceof List)) return Collections.emptyList();
            List<String> names = new ArrayList<>();
            for (Object item : (List<?>) result) {
                if (item instanceof String) names.add((String) item);
            }
            return names;
        }

        @Override
        public Integer predictGenderLabel(String name) {
            Object model = ngr();
            if (model == null) return null;
            Object result;
            synchronized (model) {
                result = HostReflection.call(model, "b", name);
            }
            if (result instanceof Number) {
                return ((Number) result).intValue();
            }
            return null;
        }

        private Object ner() {
            Object cached = ner;
            if (cached != null) return cached;
            synchronized (nerLock) {
                cached = ner;
                if (cached != null) return cached;
                Object hostNer = HostReflection.getStaticField(HOST_ROLE_ANALYZER, HOST_ROLE_ANALYZER_NER_FIELD);
                if (hostNer != null && hostNer.getClass().getName().endsWith(".Ner")) {
                    ner = hostNer;
                    return hostNer;
                }
                Class<?> cls = HostReflection.findClass(HOST_NER_CLASS);
                if (cls == null) return null;
                Object created = HostReflection.newInstance(cls, new Class<?>[0]);
                if (created != null) ner = created;
                return created;
            }
        }

        private Object ngr() {
            Object cached = ngr;
            if (cached != null) return cached;
            synchronized (ngrLock) {
                cached = ngr;
                if (cached != null) return cached;
                Class<?> cls = HostReflection.findClass(HOST_NGR_CLASS);
                if (cls == null) return null;
                Object created = HostReflection.newInstance(cls, new Class<?>[0]);
                if (created != null) ngr = created;
                return created;
            }
        }
    }
}