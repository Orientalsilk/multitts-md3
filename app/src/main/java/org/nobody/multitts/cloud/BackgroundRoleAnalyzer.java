package org.nobody.multitts.cloud;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 后台边读边静默自动分析器（按性别写入锁定分组 男性配角/女性配角/配角，与手动角色严格隔离）：
 * - 在 TTSService.onSynthesizeText 触发时零阻塞追加滑动窗口（最多 3500 字）。
 * - 优先 AI 提取（有 Key 时），无 Key 或超时时使用严格本地规则（宁缺毋滥，过滤动作/修饰短语）。
 */
public final class BackgroundRoleAnalyzer {

    public static final String AUTO_PREFIX = "自动";
    private static final int MAX_BUFFER_CHARS = 12000;
    private static final int MIN_TRIGGER_LEN = 300;
    private static final int STEP_CHARS_NORMAL = 700;
    private static final int STEP_CHARS_DIALOGUE = 260;
    private static final long COOLDOWN_MS = 15_000L;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final StringBuilder BUFFER = new StringBuilder();
    private static int sCharsSinceLast = 0;
    private static long sLastRunMs = 0L;
    private static long sLastUtteranceMs = 0L;

    private static final String LEADING_MODIFIERS =
            "(?:轻声|低声|大声|冷声|沉声|笑着|冷笑|苦笑|微笑|怒|叹|急忙|连忙|赶忙|突然|忽然|回身|转身|起身|低头|抬头|摇头|点头|满脸|满心|惊奇地|愤怒地|无奈地|淡淡地|缓缓地|冷冷地|轻轻地|默默地)?";
    private static final String RAN_ADVERBS =
            "(?:谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然|微笑|轻笑|冷笑|苦笑|大笑|一笑|一愣|一怔|一叹|微怔|微愣|皱眉|挑眉|拱手|抱拳|点头|摇头|起身|转身|沉吟|冷哼)";
    private static final String ADV_MOD =
            "(?:(?:[\\u4e00-\\u9fa5]{1,2}[地着]|" + RAN_ADVERBS + ")(?:[地着])?){0,2}";
    private static final String SPEECH_VERBS =
            "(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|低声道|大声道|怒道|骂道|哭道|乐道|道|说|问|喊|叫|叹|喝)";

    private static final Pattern DIALOGUE_CUE_BEFORE = Pattern.compile(
            "(?:^|[，。！？；：\\s”\"」])" + LEADING_MODIFIERS + "([\\u4e00-\\u9fa5]{2,4}?)" + LEADING_MODIFIERS + ADV_MOD + SPEECH_VERBS + "[：:，,。]?\\s*[“\"「]"
    );
    private static final Pattern DIALOGUE_CUE_AFTER = Pattern.compile(
            "[”\"」]\\s*[，,]?" + LEADING_MODIFIERS + "([\\u4e00-\\u9fa5]{2,4}?)" + LEADING_MODIFIERS + ADV_MOD + SPEECH_VERBS
    );
    private static final Pattern LEADING_MODIFIER_PREFIX = Pattern.compile(
            "^(?:只见|但见|却见|只听|听到|听见|这时|此时|然后|随后|接着|于是|那个|这个|那名|这名|一名|一位|那位|这位|轻声|低声|大声|冷声|沉声|笑着|冷笑|苦笑|微笑|急忙|连忙|赶忙|突然|忽然|回身|转身|起身|低头|抬头|摇头|点头|满脸|满心)+");
    private static final Pattern TRAILING_ADVERB_TAIL = Pattern.compile(
            "(?:" + RAN_ADVERBS + "|轻轻|缓缓|淡淡|冷冷|低声|沉声|轻声|大声|微微|连忙|急忙|忽然|突然)$");
    private static final Pattern PHRASE_OR_RANK_BLOCK = Pattern.compile(
            ".*(?:口中|之中|之内|之外|眼里|心里|手中|身边|身旁|面前|身后|头顶|脚下|身上|旁边|第[一二三四五六七八九十百千万0-9]+[子女人个位名房室]).*");
    private static final Pattern RAN_SUFFIX_BLOCK = Pattern.compile(
            "^[\\u4e00-\\u9fa5]{1,3}(?:谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然)$");
    private static final Pattern STOP_NAMES = Pattern.compile(
            "^(?:他们|她们|我们|你们|自己|众人|大家|别人|有人|无人|此时|这时|那人|此人|对方|什么|怎么|为什么|因为|所以|但是|可是|不过|然而|如果|虽然|已经|正在|忽然|突然|连忙|立刻|马上|顿时|只见|听见|看见|说道|问道|笑道|冷笑|一声|片刻|随后|接着|低声|大声|轻声|冷声|沉声|回身|转身|满心|抱怨|招呼|招乎|的人|自圆自说|骂骂咧咧|头盖脸地|劈头盖脸|存心逗|见状乐|惊奇的反|继续|父亲|母亲|爹爹|娘亲|爷爷|奶奶|外公|外婆|伯父|伯母|叔父|婶婶|姑姑|姑父|舅舅|舅妈|哥哥|姐姐|弟弟|妹妹|夫君|娘子|相公|媳妇|孩子|孩儿|儿子|女儿|小子|丫头|家伙)$"
    );
    private static final Pattern BAD_PARTICLES = Pattern.compile(".*[的得地着了过么呢吧啊呀哦吗].*");
    private static final Pattern BAD_SUFFIXES = Pattern.compile(".*(?:笑|问|喊|叫|骂|说|道|反|逗|乐|叹|喝|哭|嚷|喃|语|言|声|气|意|味)$");
    private static final Pattern BAD_PREFIXES = Pattern.compile("^(?:他|她|它|我|你|您|这|那|每|某|众|诸|各|有|无|不|没|别|再|又|还|也|都|就|才|却|把|将|被|朝|向|对|给|跟|和|与).*");

    static final class PoolVoice {
        String id;
        String name = "";
        String group = "";
        String gender = "unknown";
        String ageGroup = "通用";
        boolean isOnline;
        boolean isNarration;
    }

    private static volatile List<PoolVoice> sCachedPool = null;
    private static volatile long sCachedPoolMs = 0L;
    private static volatile Set<String> sAssetStopwords = Collections.emptySet();
    private static final AtomicBoolean ASSET_STOPWORDS_LOADED = new AtomicBoolean(false);

    static void ensureAssetStopwordsLoaded(Context ctx) {
        if (ctx == null || !ASSET_STOPWORDS_LOADED.compareAndSet(false, true)) return;
        try {
            Set<String> loaded = new java.util.HashSet<>();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(ctx.getAssets().open("stopwords.txt"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String w = line.trim();
                    // 仅吸收 2 字及以上整词，跳过单字以免误伤姓氏
                    if (w.length() >= 2 && w.length() <= 6) {
                        loaded.add(w);
                    }
                }
            }
            if (!loaded.isEmpty()) {
                sAssetStopwords = Collections.unmodifiableSet(loaded);
            }
        } catch (Throwable ignored) {}
    }

    static void setAssetStopwordsForTest(Collection<String> words) {
        if (words == null || words.isEmpty()) {
            sAssetStopwords = Collections.emptySet();
            return;
        }
        Set<String> set = new java.util.HashSet<>();
        for (String w : words) {
            if (w != null) {
                String t = w.trim();
                if (t.length() >= 2 && t.length() <= 6) set.add(t);
            }
        }
        sAssetStopwords = Collections.unmodifiableSet(set);
    }

    private static final class FoundRole {
        String name;
        String gender = "unknown";
        String age = "young";
        List<String> aliases = new ArrayList<>();
    }

    private BackgroundRoleAnalyzer() {}

    private static boolean isEmptyStr(String s) { return s == null || s.isEmpty(); }

    public static void onUtterance(Context ctx, String text) {
        if (ctx == null || isEmptyStr(text)) return;
        if (!AudioPostProcessCallback.isAutoRoleAnalyzeEnabled(ctx)) return;
        ensureAssetStopwordsLoaded(ctx);
        String clean = text.trim();
        if (clean.length() < 8) return;

        final String snapshot;
        long nowUtter = System.currentTimeMillis();
        synchronized (BUFFER) {
            if ((sLastUtteranceMs > 0L && (nowUtter - sLastUtteranceMs) > 180_000L)
                    || DialogueContextTracker.isChapterBreak(clean)) {
                BUFFER.setLength(0);
                sCharsSinceLast = 0;
            }
            sLastUtteranceMs = nowUtter;
            if (BUFFER.length() > 0) BUFFER.append('\n');
            BUFFER.append(clean);
            if (BUFFER.length() > MAX_BUFFER_CHARS) {
                BUFFER.delete(0, BUFFER.length() - MAX_BUFFER_CHARS);
            }
            sCharsSinceLast += clean.length();

            boolean hasQuote = clean.contains("“") || clean.contains("\"") || clean.contains("「");
            int threshold = hasQuote ? STEP_CHARS_DIALOGUE : STEP_CHARS_NORMAL;
            long now = System.currentTimeMillis();
            if (BUFFER.length() < MIN_TRIGGER_LEN || sCharsSinceLast < threshold) return;
            if ((now - sLastRunMs) < COOLDOWN_MS) return;
            if (!RUNNING.compareAndSet(false, true)) return;

            sCharsSinceLast = 0;
            sLastRunMs = now;
            snapshot = BUFFER.toString();
        }

        final Context appCtx = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                analyzeAndAssign(appCtx, snapshot);
            } catch (Throwable ignored) {
            } finally {
                RUNNING.set(false);
            }
        });
    }

    private static void analyzeAndAssign(Context ctx, String sample) {
        ensureAssetStopwordsLoaded(ctx);
        List<PoolVoice> pool = loadPoolVoices(ctx);
        if (pool.isEmpty()) return;

        Map<String, String> existing = loadExistingRoles();
        Set<String> knownPureNames = extractPureNames(existing);
        List<FoundRole> candidates = null;

        String apiKey = AiConfigHelper.isConfigured(ctx) ? AiConfigHelper.getApiKey(ctx) : null;
        if (apiKey != null && !apiKey.trim().isEmpty() && sample.length() >= 800) {
            try {
                candidates = analyzeWithAi(ctx, sample, knownPureNames);
            } catch (Throwable ignored) {}
        }
        if (candidates == null || candidates.isEmpty()) {
            candidates = analyzeLocally(sample, knownPureNames);
        }
        if (candidates == null || candidates.isEmpty()) return;

        Map<String, Integer> usageCount = new HashMap<>();
        for (String v : existing.values()) {
            if (!isEmptyStr(v)) usageCount.put(v, usageCount.getOrDefault(v, 0) + 1);
        }
        List<FoundRole> toSave = new ArrayList<>();
        Map<String, String> assignedMap = new LinkedHashMap<>();

        for (FoundRole r : candidates) {
            if (r == null || isEmptyStr(r.name)) continue;
            String lockedPrefix = resolveLockedRolePrefix(r.gender);
            if (isAlreadyAssigned(existing, lockedPrefix, r.name, r.aliases)) continue;
            PoolVoice picked = pickBalancedVoice(pool, r.gender, r.age, usageCount);
            if (picked == null || isEmptyStr(picked.id)) continue;
            usageCount.put(picked.id, usageCount.getOrDefault(picked.id, 0) + 1);
            toSave.add(r);
            assignedMap.put(r.name, picked.id);
        }
        if (toSave.isEmpty()) return;

        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
            Method addMethod = vpCls.getMethod("add", vpCls);

            for (FoundRole r : toSave) {
                String voiceId = assignedMap.get(r.name);
                if (isEmptyStr(voiceId)) continue;
                String rolePrefix = resolveLockedRolePrefix(r.gender);
                String key = r.name.contains("+") ? r.name : (rolePrefix + "+" + r.name);
                addMethod.invoke(null, ctor.newInstance(key, voiceId));
                HostBridge.putRoleMemoryCache(key, voiceId);
                for (String al : r.aliases) {
                    if (!isEmptyStr(al) && !isAlreadyAssigned(existing, rolePrefix, al, null)) {
                        String alKey = al.contains("+") ? al : (rolePrefix + "+" + al);
                        addMethod.invoke(null, ctor.newInstance(alKey, voiceId));
                        HostBridge.putRoleMemoryCache(alKey, voiceId);
                    }
                }
            }
            DialogueContextTracker.invalidateVoicePairCache();
        } catch (Throwable ignored) {}
    }

    private static boolean isAlreadyAssigned(Map<String, String> existing, String prefix, String name, List<String> aliases) {
        if (DialogueContextTracker.isKnownHostManualRole(name)) return true;
        Set<String> pureNames = extractPureNames(existing);
        if (pureNames.contains(name) || isDerivedFromKnownRole(name, pureNames)) return true;
        if (existing.containsKey(prefix + "+" + name) || existing.containsKey(name)) return true;
        String resolvedSelf = DialogueContextTracker.resolveTitleAliasRole(name, pureNames);
        if (resolvedSelf != null) return true;
        if (aliases != null) {
            for (String al : aliases) {
                if (pureNames.contains(al) || isDerivedFromKnownRole(al, pureNames)
                        || DialogueContextTracker.resolveTitleAliasRole(al, pureNames) != null
                        || existing.containsKey(prefix + "+" + al) || existing.containsKey(al)) {
                    return true;
                }
            }
        }
        for (String k : existing.keySet()) {
            if (k == null) continue;
            int plus = k.indexOf('+');
            String kName = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1) : k;
            if (kName.contains("*") || kName.contains("|") || kName.contains("[") || kName.contains("(")) {
                try {
                    if (Pattern.compile(kName).matcher(name).matches()) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static List<FoundRole> analyzeWithAi(Context ctx, String sample, Collection<String> knownPureNames) throws Exception {
        String sys = "你是小说配音角色提取助手。只提取纯净的人物专名（2-4字），同一人物的本名/昵称/职务必须归并到同一个主名下（其余放 aliases）。"
                + "严禁把神态副词或动作词并入人名（如“谦然”“淡然”“微笑”“拱手”），严禁提取“XX口中的第X子”等描述性短语。"
                + "age 取值仅限 child(儿童/幼童)/young(少年/青年)/middle(中年/父母/掌柜/大臣)/elder(老年/长老/老臣/祖辈)。注意“老谋深算/老成持重/有几十年功力”属于性格城府描写不算老年，无明确高龄或长辈称谓请判为 young 或 middle，宁可偏年轻勿误判老年。仅返回纯JSON数组，格式："
                + "{\"name\":\"人物主名\",\"aliases\":[\"别名\"],\"gender\":\"male|female|unknown\",\"age\":\"child|young|middle|elder\"}";
        String user = "从以下小说片段中提取有对话出场的主要人物（最多12个，合并同一人别名）：\n\n" + sample;
        String resp = AiConfigHelper.chatCompletion(ctx, sys, user, 800);
        if (resp == null || resp.trim().isEmpty()) return null;
        int start = resp.indexOf('[');
        int end = resp.lastIndexOf(']');
        if (start < 0 || end <= start) return null;
        JSONArray arr = new JSONArray(resp.substring(start, end + 1));
        List<FoundRole> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String rawName = obj.optString("name", "").trim();
            String name = cleanAndNormalizeRoleName(rawName, knownPureNames);
            if (name == null) continue;
            FoundRole r = new FoundRole();
            r.name = name;
            r.gender = obj.optString("gender", "unknown");
            String aiAge = normalizeAgeBucket(obj.optString("age", "young"));
            if ("young".equals(aiAge)) {
                String localAge = inferRoleAgeFromContext(sample, name);
                r.age = !"young".equals(localAge) ? localAge : aiAge;
            } else {
                r.age = aiAge;
            }
            JSONArray alArr = obj.optJSONArray("aliases");
            if (alArr != null) {
                for (int j = 0; j < alArr.length(); j++) {
                    String rawAl = alArr.optString(j, "").trim();
                    String al = cleanAndNormalizeRoleName(rawAl, knownPureNames);
                    if (al != null && !al.equals(name) && !r.aliases.contains(al)) {
                        r.aliases.add(al);
                    }
                }
            }
            out.add(r);
        }
        return out;
    }

    public static List<Map.Entry<String, Integer>> extractLocalRoleCounts(String sample) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (sample == null || sample.isEmpty()) return new ArrayList<>();
        Matcher m1 = DIALOGUE_CUE_BEFORE.matcher(sample);
        while (m1.find()) {
            String n = cleanAndNormalizeRoleName(m1.group(1), null);
            if (n != null) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        Matcher m2 = DIALOGUE_CUE_AFTER.matcher(sample);
        while (m2.find()) {
            String n = cleanAndNormalizeRoleName(m2.group(1), null);
            if (n != null) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String name = e.getKey();
            int freq = e.getValue();
            // 3-4 字候选要求至少出现 2 次，宁缺毋滥，杜绝动作成语误入表
            if (name.length() >= 3 && freq < 2) continue;
            sorted.add(e);
        }
        Collections.sort(sorted, (a, b) -> b.getValue().compareTo(a.getValue()));
        return sorted;
    }

    private static List<FoundRole> analyzeLocally(String sample, Collection<String> knownPureNames) {
        List<Map.Entry<String, Integer>> sorted = extractLocalRoleCounts(sample);
        List<FoundRole> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : sorted) {
            String cleaned = cleanAndNormalizeRoleName(e.getKey(), knownPureNames);
            if (cleaned == null) continue;
            FoundRole r = new FoundRole();
            r.name = cleaned;
            r.gender = inferRoleGenderFromContext(sample, r.name);
            r.age = inferRoleAgeFromContext(sample, r.name);
            out.add(r);
            if (out.size() >= 12) break;
        }
        return out;
    }

    public static boolean isValidRoleName(String n) {
        if (n == null || n.isEmpty() || n.length() < 2 || n.length() > 5) return false;
        if (STOP_NAMES.matcher(n).matches()) return false;
        if (sAssetStopwords.contains(n)) return false;
        if (BAD_PARTICLES.matcher(n).matches()) return false;
        if (PHRASE_OR_RANK_BLOCK.matcher(n).matches()) return false;
        if (RAN_SUFFIX_BLOCK.matcher(n).matches()) return false;
        boolean reduplicated = n.length() >= 3 && n.charAt(n.length() - 1) == n.charAt(n.length() - 2);
        if (!reduplicated && BAD_SUFFIXES.matcher(n).matches()) return false;
        if (BAD_PREFIXES.matcher(n).matches() && !keepsPrepCharSurname(n)) return false;
        return true;
    }

    public static String cleanAndNormalizeRoleName(String raw, Collection<String> knownRoles) {
        if (raw == null) return null;
        String s = raw.trim().replaceAll("[\\s，。！？；：、“”\"‘’「」『』()（）]", "");
        if (s.isEmpty()) return null;
        s = LEADING_MODIFIER_PREFIX.matcher(s).replaceFirst("");
        boolean changed = true;
        while (changed && s.length() > 2) {
            changed = false;
            Matcher tm = TRAILING_ADVERB_TAIL.matcher(s);
            if (tm.find() && tm.start() >= 2) {
                s = s.substring(0, tm.start());
                changed = true;
            }
        }
        if (knownRoles != null && !knownRoles.isEmpty()) {
            String bestPrefix = null;
            for (String known : knownRoles) {
                if (known == null || known.length() < 2 || s.equals(known)) continue;
                if (s.startsWith(known) && s.length() - known.length() <= 3) {
                    if (bestPrefix == null || known.length() > bestPrefix.length()) {
                        bestPrefix = known;
                    }
                }
            }
            if (bestPrefix != null) {
                s = bestPrefix;
            } else {
                String aliasResolved = DialogueContextTracker.resolveTitleAliasRole(s, knownRoles);
                if (aliasResolved != null) {
                    s = aliasResolved;
                }
            }
        }
        return isValidRoleName(s) ? s : null;
    }

    private static Set<String> extractPureNames(Map<String, String> existing) {
        Set<String> out = new LinkedHashSet<>();
        if (existing == null) return out;
        for (String k : existing.keySet()) {
            if (k == null || k.isEmpty()) continue;
            int plus = k.indexOf('+');
            String pure = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1).trim() : k.trim();
            if (pure.length() >= 2 && !pure.contains("*") && !pure.contains("|")) {
                out.add(pure);
            }
        }
        return out;
    }

    private static boolean isDerivedFromKnownRole(String name, Collection<String> knownPureNames) {
        if (name == null || knownPureNames == null || knownPureNames.isEmpty()) return false;
        for (String known : knownPureNames) {
            if (known == null || known.length() < 2 || name.equals(known)) continue;
            if (name.startsWith(known) && name.length() > known.length()) {
                return true;
            }
        }
        return false;
    }

    /** 姓氏与介词存在歧义时，结合后续字词判断是否为完整人名。 */
    private static boolean keepsPrepCharSurname(String n) {
        char head = n.charAt(0);
        if (head != '向' && head != '和' && head != '令') return false;
        char second = n.charAt(1);
        return second != '他' && second != '她' && second != '它'
                && second != '我' && second != '你' && second != '这' && second != '那';
    }

    private static String extractBoundedClauseWindow(String sample, int idx, int nameLen, int maxBefore, int maxAfter) {
        int leftLimit = Math.max(0, idx - maxBefore);
        int start = idx;
        while (start > leftLimit) {
            char c = sample.charAt(start - 1);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') break;
            start--;
        }
        int rightLimit = Math.min(sample.length(), idx + nameLen + maxAfter);
        int end = Math.min(sample.length(), idx + nameLen);
        while (end < rightLimit) {
            char c = sample.charAt(end);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') break;
            end++;
        }
        return sample.substring(start, end);
    }

    static String inferRoleGenderFromContext(String sample, String name) {
        if (name == null || name.isEmpty()) return "unknown";
        if (sample == null) sample = "";
        if (name.matches(".*(娘|婆|姑|姨|姐|妹|妃|后|姬|氏|夫人|小姐|姑娘|丫头|公主|才人|婕妤).*")) return "female";
        if (name.matches(".*(爷|叔|伯|公|郎|哥|弟|兄|少爷|公子|大夫|大人|皇帝|王爷).*")) return "male";
        if (name.matches(".*[婉娥莲梅芳婷娟霞燕琳蓉薇颖倩黛珊娜娇媛嫣妍菲菁蕊玲琴婵].*")) return "female";
        int femScore = 0, maleScore = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            // 仅看同句内后文，不在句末标点后把下一句的“他/她”串到当前人名上
            String win = extractBoundedClauseWindow(sample, idx, name.length(), 0, 28);
            win = win.replace("其他", "").replace("其它", "")
                    .replace("他们", "").replace("她们", "").replace("它们", "")
                    .replace("他人", "");
            if (win.contains("她") || win.contains("姑娘") || win.contains("小姐") || win.contains("夫人")) femScore++;
            if (win.contains("他") || win.contains("公子") || win.contains("少爷") || win.contains("大人")) maleScore++;
            idx += name.length();
        }
        if (femScore > maleScore) return "female";
        if (maleScore > femScore) return "male";
        return "unknown";
    }

    private static boolean isChildAgeGroup(String ageGroup) {
        return "女童".equals(ageGroup) || "男童".equals(ageGroup);
    }

    public static String normalizeAgeBucket(String rawAge) {
        if (rawAge == null) return "young";
        String a = rawAge.trim().toLowerCase(java.util.Locale.ROOT);
        if (a.contains("child") || a.contains("kid") || a.contains("童") || a.contains("儿")) return "child";
        if (a.contains("elder") || a.contains("old") || a.contains("senior") || a.contains("老")) return "elder";
        if (a.contains("middle") || a.contains("mid") || a.contains("中")) return "middle";
        return "young";
    }

    public static String inferRoleAgeFromContext(String sample, String name) {
        if (name == null || name.isEmpty()) return "young";
        if (name.matches(".*(?:幼童|孩童|小童|童子|男童|女童|娃娃|小宝|萌宝|奶娃|小孩|小儿).*")) return "child";
        if (name.matches(".*(?:老者|老头|老翁|老妇|老太|婆婆|爷爷|奶奶|太公|太婆|太君|长老|太师|老爷子|老臣|老夫|老道).*")
                || (name.length() == 2 && (name.startsWith("老") || name.endsWith("老")))
                || name.endsWith("爷") || name.endsWith("婆")) return "elder";
        if (name.matches(".*(?:大叔|大婶|大妈|阿姨|掌柜|员外|老板|夫人|太太|叔|伯|婶|姨|师父|师傅|父亲|母亲).*")) return "middle";

        if (sample == null || sample.isEmpty()) return "young";
        int childScore = 0, youngScore = 0, middleScore = 0, elderScore = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            // 同句紧邻窗口（前10字~后16字，遇句号/换行截断），防止“老臣参见李明”等邻句主语串扰
            String win = extractBoundedClauseWindow(sample, idx, name.length(), 10, 16)
                    .replace("老谋深算", "")
                    .replace("老成持重", "")
                    .replace("老练", "");
            if (win.matches(".*(?:几岁|幼童|孩童|稚嫩|奶声|童声|小娃娃|玩耍|童稚|抱在怀里).*")) childScore += 2;
            // 仅当衰老特征直接紧邻该人名且同一短句内无“参见/拜见/扶着/搀着”等他指动词时计分
            boolean otherSubjectVerb = win.contains("参见") || win.contains("拜见") || win.contains("扶着") || win.contains("搀着");
            if (!otherSubjectVerb && win.matches(".*(?:白发|苍颜|花甲|古稀|老迈|拄拐|老态|老夫|老朽|老身|年迈).*")) elderScore += 2;
            if (win.matches(".*(?:中年|蓄须|半百|四十多|五十来岁|父亲|母亲|胡须).*")) middleScore += 2;
            if (win.matches(".*(?:青年|少年|年轻|毛头小子|年纪轻轻|书生|少女|妙龄|英俊).*")) youngScore += 2;
            idx += name.length();
        }
        // 宁可偏年轻勿错配成老人：仅靠语境判 elder 需至少命中 2 处证据（elderScore >= 4）或明显占优
        if (elderScore >= 4 && elderScore > youngScore && elderScore >= middleScore) return "elder";
        if (childScore >= 2 && childScore > youngScore) return "child";
        if (middleScore >= 2 && middleScore > youngScore) return "middle";
        return "young";
    }

    private static List<PoolVoice> filterByGender(List<PoolVoice> candidates, String requiredGender) {
        List<PoolVoice> match = new ArrayList<>();
        if (requiredGender != null && !requiredGender.isEmpty() && !"unknown".equalsIgnoreCase(requiredGender)) {
            for (PoolVoice pv : candidates) {
                if (requiredGender.equalsIgnoreCase(pv.gender)) match.add(pv);
            }
            if (match.isEmpty()) {
                for (PoolVoice pv : candidates) {
                    if (pv.gender == null || pv.gender.isEmpty() || "unknown".equalsIgnoreCase(pv.gender)) match.add(pv);
                }
            }
        }
        return match.isEmpty() ? candidates : match;
    }

    private static List<PoolVoice> filterByAgeKeyword(List<PoolVoice> candidates, String keyword) {
        List<PoolVoice> out = new ArrayList<>();
        for (PoolVoice pv : candidates) {
            if (pv.ageGroup != null && pv.ageGroup.contains(keyword)) out.add(pv);
        }
        return out;
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, Map<String, Integer> usageCount) {
        return pickBalancedVoice(pool, requiredGender, "young", usageCount);
    }

    static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, String requiredAge, Map<String, Integer> usageCount) {
        List<PoolVoice> nonNar = new ArrayList<>();
        for (PoolVoice pv : pool) {
            if (!pv.isNarration) nonNar.add(pv);
        }
        List<PoolVoice> base = nonNar.isEmpty() ? pool : nonNar;
        String ageBucket = normalizeAgeBucket(requiredAge);

        List<PoolVoice> searchPool;
        if ("child".equals(ageBucket)) {
            List<PoolVoice> childPool = new ArrayList<>();
            for (PoolVoice pv : base) {
                if (isChildAgeGroup(pv.ageGroup)) childPool.add(pv);
            }
            searchPool = childPool.isEmpty() ? base : childPool;
        } else {
            List<PoolVoice> adultBase = new ArrayList<>();
            for (PoolVoice pv : base) {
                if (!isChildAgeGroup(pv.ageGroup)) adultBase.add(pv);
            }
            searchPool = adultBase.isEmpty() ? base : adultBase;
        }

        List<PoolVoice> genderPool = filterByGender(searchPool, requiredGender);
        List<PoolVoice> ageMatched = Collections.emptyList();
        if ("elder".equals(ageBucket)) {
            ageMatched = filterByAgeKeyword(genderPool, "老年");
            if (ageMatched.isEmpty()) ageMatched = filterByAgeKeyword(genderPool, "中年");
        } else if ("middle".equals(ageBucket)) {
            ageMatched = filterByAgeKeyword(genderPool, "中年");
        } else if ("young".equals(ageBucket)) {
            ageMatched = filterByAgeKeyword(genderPool, "青年");
        }

        List<PoolVoice> finalMatch = ageMatched.isEmpty() ? genderPool : ageMatched;
        PoolVoice best = finalMatch.get(0);
        int bestCnt = usageCount.getOrDefault(best.id, 0);
        for (PoolVoice pv : finalMatch) {
            int cnt = usageCount.getOrDefault(pv.id, 0);
            if (cnt < bestCnt) {
                best = pv;
                bestCnt = cnt;
            }
        }
        return best;
    }

    static String resolveLockedRolePrefix(String gender) {
        if ("female".equalsIgnoreCase(gender)) return "女性配角";
        if ("male".equalsIgnoreCase(gender)) return "男性配角";
        return "配角";
    }

    private static Map<String, String> loadExistingRoles() {
        Map<String, String> map = new LinkedHashMap<>();
        Map<String, Boolean> isManual = new HashMap<>();
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (!isEmptyStr(p) && !isEmptyStr(v)) {
                        map.put(p, v);
                        int plus = p.indexOf('+');
                        boolean isAuto = p.startsWith(AUTO_PREFIX + "+");
                        String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                        if (!pure.isEmpty()) {
                            boolean hadManual = Boolean.TRUE.equals(isManual.get(pure));
                            if (!isAuto || !hadManual) {
                                map.put(pure, v);
                                if (!isAuto) isManual.put(pure, Boolean.TRUE);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 手动权重大于自动：同步读取宿主「角色管理」(O6.d.k) 中已配置的固定角色
        try {
            Object roleListObj = Class.forName("O6.d").getField("k").get(null);
            if (roleListObj instanceof List<?>) {
                for (Object rc : (List<?>) roleListObj) {
                    if (rc == null) continue;
                    String rVoice = readFirstNonEmptyStringField(rc, "speakerId", "speakerName");
                    String rName = readFirstNonEmptyStringField(rc, "name", "role", "person", "title", "rule");
                    if (rName != null && !rName.trim().isEmpty() && rVoice != null && !rVoice.trim().isEmpty()) {
                        map.put(rName.trim(), rVoice.trim());
                    }
                    // 兜底扫描宿主 Role 对象所有 String 字段（兼容混淆字段名），防止重复生成已知手动角色
                    for (java.lang.reflect.Field f : rc.getClass().getDeclaredFields()) {
                        try {
                            if (f.getType() != String.class) continue;
                            f.setAccessible(true);
                            String val = (String) f.get(rc);
                            if (val == null) continue;
                            String t = val.trim();
                            if (t.length() >= 2 && t.length() <= 6 && !t.equals(rVoice) && isValidRoleName(t)) {
                                map.putIfAbsent(t, rVoice != null ? rVoice.trim() : "HOST_MANUAL");
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private static String readFirstNonEmptyStringField(Object obj, String... names) {
        if (obj == null || names == null) return null;
        Class<?> cls = obj.getClass();
        for (String fn : names) {
            try {
                Object val = cls.getField(fn).get(obj);
                if (val instanceof String && !((String) val).trim().isEmpty()) {
                    return (String) val;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }


    public static final class YamlVoiceItem {
        public String id = "";
        public String name = "";
        public String group = "";
        public boolean activate = false;
    }

    public static List<YamlVoiceItem> parseVoicePoolYaml(Context ctx) {
        List<YamlVoiceItem> out = new ArrayList<>();
        if (ctx == null) return out;
        File f = new File(ctx.getFilesDir(), "voice_pool.yaml");
        if (!f.isFile() || f.length() <= 0) return out;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String curTopGroup = "";
            YamlVoiceItem cur = null;
            String line;
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                if (!line.startsWith(" ") && !line.startsWith("-") && trimmed.endsWith(":")) {
                    if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
                    cur = null;
                    curTopGroup = trimmed.substring(0, trimmed.length() - 1).trim();
                } else if (trimmed.startsWith("- ")) {
                    if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
                    cur = new YamlVoiceItem();
                    cur.group = curTopGroup;
                } else if (cur != null) {
                    int colon = trimmed.indexOf(':');
                    if (colon > 0) {
                        String k = trimmed.substring(0, colon).trim();
                        String v = trimmed.substring(colon + 1).trim();
                        if ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\""))) {
                            if (v.length() >= 2) v = v.substring(1, v.length() - 1);
                        }
                        if ("activate".equals(k)) cur.activate = "true".equalsIgnoreCase(v);
                        else if ("group".equals(k) && !isEmptyStr(v)) cur.group = v;
                        else if ("name".equals(k)) cur.name = v;
                        else if ("value".equals(k)) cur.id = v;
                    }
                }
            }
            if (cur != null && cur.activate && !isEmptyStr(cur.id)) out.add(cur);
        } catch (Throwable ignored) {}
        return out;
    }

    public static String inferAgeGroupLabel(String name, String rawGroup, String gender) {
        String s = ((rawGroup != null ? rawGroup : "") + " " + (name != null ? name : "")).trim();
        boolean fem = "female".equalsIgnoreCase(gender);
        boolean male = "male".equalsIgnoreCase(gender);
        if (s.contains("女童") || s.contains("little-girl") || s.contains("girl-")) return "女童";
        if (s.contains("男童") || s.contains("boy-")) return "男童";
        if (s.contains("老年") || s.contains("大爷") || s.contains("老太") || s.contains("老者") || s.contains("婆婆")) {
            return fem ? "女性老年" : (male ? "男性老年" : "老年");
        }
        if (s.contains("中年") || s.contains("大叔") || s.contains("大妈")) {
            return fem ? "女性中年" : (male ? "男性中年" : "中年");
        }
        if (s.contains("少年") || s.contains("少女")) {
            return fem ? "女性少年" : (male ? "男性少年" : "少年");
        }
        if (fem) return "女性青年";
        if (male) return "男性青年";
        return "通用";
    }

    public static void autoPersistTransientRoleAsync(Context ctx, final String roleName, final String voiceId) {
        if (ctx == null || roleName == null || roleName.isEmpty() || voiceId == null || voiceId.isEmpty()) return;
        if (!AudioPostProcessCallback.isAutoRoleAnalyzeEnabled(ctx)) return;
        ensureAssetStopwordsLoaded(ctx);
        final String cleanedRole = cleanAndNormalizeRoleName(roleName, null);
        if (cleanedRole == null) return;
        final Context appCtx = ctx.getApplicationContext();
        final String sampleSnapshot;
        synchronized (BUFFER) {
            sampleSnapshot = BUFFER.toString();
        }
        EXECUTOR.execute(() -> {
            try {
                if (!AudioPostProcessCallback.isAutoRoleAnalyzeEnabled(appCtx)) return;
                Map<String, String> existing = loadExistingRoles();
                String normalized = cleanAndNormalizeRoleName(cleanedRole, extractPureNames(existing));
                if (normalized == null) return;
                if (isAlreadyAssigned(existing, AUTO_PREFIX, normalized, null)) return;
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
                Method addMethod = vpCls.getMethod("add", vpCls);
                String inferredGender = inferRoleGenderFromContext(sampleSnapshot, normalized);
                String rolePrefix = resolveLockedRolePrefix(inferredGender);
                String key = normalized.contains("+") ? normalized : (rolePrefix + "+" + normalized);
                addMethod.invoke(null, ctor.newInstance(key, voiceId));
                HostBridge.putRoleMemoryCache(key, voiceId);
                DialogueContextTracker.invalidateVoicePairCache();
            } catch (Throwable ignored) {}
        });
    }

    public static String pickVoiceForTransientRole(Context ctx, String targetGender, String targetAgeKeyword, java.util.Set<String> excludeVoices) {
        if (ctx == null) return null;
        long now = System.currentTimeMillis();
        List<PoolVoice> pool = sCachedPool;
        if (pool == null || (now - sCachedPoolMs) > 5000L) {
            pool = loadPoolVoices(ctx);
            sCachedPool = pool;
            sCachedPoolMs = now;
        }
        if (pool == null || pool.isEmpty()) return null;

        boolean wantsChild = "女童".equals(targetAgeKeyword) || "男童".equals(targetAgeKeyword) || "儿童".equals(targetAgeKeyword);
        PoolVoice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (PoolVoice pv : pool) {
            if (pv == null || isEmptyStr(pv.id)) continue;
            int score = 0;
            if (pv.isNarration) {
                score -= 500;
            }
            if (!wantsChild && isChildAgeGroup(pv.ageGroup)) {
                score -= 300;
            }
            if (excludeVoices == null || !excludeVoices.contains(pv.id)) {
                score += 60;
            }
            if (!isEmptyStr(targetGender) && !"unknown".equals(targetGender)) {
                if (targetGender.equals(pv.gender)) score += 100;
                else if ("unknown".equals(pv.gender)) score += 10;
                else score -= 80;
            }
            if (!isEmptyStr(targetAgeKeyword) && pv.ageGroup != null) {
                if (pv.ageGroup.contains(targetAgeKeyword)) score += 40;
                else if ("老年".equals(targetAgeKeyword) && pv.ageGroup.contains("中年")) score += 20;
                else if ("少年".equals(targetAgeKeyword) && pv.ageGroup.contains("青年")) score += 15;
            }
            if (score > bestScore) {
                bestScore = score;
                best = pv;
            }
        }
        return best != null ? best.id : null;
    }

    private static List<PoolVoice> loadPoolVoices(Context ctx) {
        List<PoolVoice> list = new ArrayList<>();
        List<YamlVoiceItem> yamlItems = parseVoicePoolYaml(ctx);
        if (!yamlItems.isEmpty()) {
            Map<String, Integer> dbGenderMap = new HashMap<>();
            Map<String, Boolean> dbOnlineMap = new HashMap<>();
            String[] dbNames = ctx.databaseList();
            if (dbNames != null) {
                for (String dbName : dbNames) {
                    if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                    File dbFile = ctx.getDatabasePath(dbName);
                    if (dbFile == null || !dbFile.exists()) continue;
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                        String spkTbl = findTableWithColumns(db, "id", "name", "type");
                        if (spkTbl != null) {
                            try (Cursor cs = db.rawQuery("SELECT `id`, `gender`, `type` FROM `" + spkTbl + "`", null)) {
                                while (cs.moveToNext()) {
                                    String sid = cs.getString(0);
                                    if (!isEmptyStr(sid)) {
                                        dbGenderMap.put(sid, cs.getInt(1));
                                        dbOnlineMap.put(sid, cs.getInt(2) != 0);
                                    }
                                }
                            } catch (Throwable ignored) {}
                            if (!dbGenderMap.isEmpty()) break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            for (YamlVoiceItem yi : yamlItems) {
                PoolVoice pv = new PoolVoice();
                pv.id = yi.id;
                pv.name = yi.name != null ? yi.name : "";
                pv.group = yi.group != null ? yi.group : "";
                int dbg = dbGenderMap.containsKey(yi.id) ? dbGenderMap.get(yi.id) : 0;
                pv.gender = inferVoiceGender(yi.name, yi.group, dbg);
                pv.ageGroup = inferAgeGroupLabel(yi.name, yi.group, pv.gender);
                Boolean on = dbOnlineMap.get(yi.id);
                pv.isOnline = on != null ? on : (yi.id.startsWith("cloud_") || yi.id.startsWith("edgetts_") || yi.id.startsWith("xfpeiyin_") || yi.id.startsWith("bytedance_"));
                pv.isNarration = (pv.name + " " + pv.group).contains("旁白");
                list.add(pv);
            }
            return list;
        }
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return list;
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
            Map<String, String> spkGender = new HashMap<>();
            Map<String, Boolean> spkOnline = new HashMap<>();
            String spkTbl = findTableWithColumns(db, "id", "name", "type");
            if (spkTbl != null) {
                try (Cursor cs = db.rawQuery("SELECT `id`, `name`, `group`, `gender`, `type` FROM `" + spkTbl + "`", null)) {
                    while (cs.moveToNext()) {
                        String sid = cs.getString(0);
                        String sname = cs.getString(1);
                        String grp = cs.getString(2);
                        int g = cs.getInt(3);
                        if (!isEmptyStr(sid)) {
                            spkGender.put(sid, inferVoiceGender(!isEmptyStr(sname) ? sname : sid, grp, g));
                            spkOnline.put(sid, cs.getInt(4) != 0);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            String viTbl = findTableWithColumns(db, "id", "group", "activate");
            String actCol = "activate";
            if (viTbl == null) {
                viTbl = findTableWithColumns(db, "id", "group", "enable");
                actCol = "enable";
            }
            if (viTbl != null) {
                try (Cursor c = db.rawQuery("SELECT `id`, `group` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1", null)) {
                    while (c.moveToNext()) {
                        String id = c.getString(0);
                        String grp = c.getString(1);
                        if (!isEmptyStr(id)) {
                            PoolVoice pv = new PoolVoice();
                            pv.id = id;
                            pv.group = grp != null ? grp : "";
                            pv.gender = spkGender.containsKey(id) ? spkGender.get(id) : inferVoiceGender(id, grp, 0);
                            pv.ageGroup = inferAgeGroupLabel(id, grp, pv.gender);
                            Boolean on = spkOnline.get(id);
                            pv.isOnline = on != null && on;
                            pv.isNarration = (id + " " + pv.group).contains("旁白");
                            list.add(pv);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (list.isEmpty() && spkTbl != null) {
                for (Map.Entry<String, String> e : spkGender.entrySet()) {
                    PoolVoice pv = new PoolVoice();
                    pv.id = e.getKey();
                    pv.gender = e.getValue();
                    Boolean on = spkOnline.get(pv.id);
                    pv.isOnline = on != null && on;
                    list.add(pv);
                }
            }
                if (!list.isEmpty()) break;
            } catch (Throwable ignored) {}
        }
        return list;
    }

    public static String inferVoiceGender(String name, String group, int dbGender) {
        if (group != null) {
            if (group.matches(".*(女|姐|妹|娘|婆|姑|姨|奶|妇|婶|萝莉|御姐|少女|女神).*")) return "female";
            if (group.matches(".*(男|叔|爷|哥|少爷|少年|少主|公子|正太|大叔|青年男|男青年|老年男|老者|老头|老汉|伯|弟|公).*") && !group.contains("女")) return "male";
        }
        if (dbGender == 2) return "female";
        if (dbGender == 1) return "male";
        String low = ((name != null ? name : "") + " " + (group != null ? group : "")).toLowerCase();
        if (low.matches(".*(xiaoxiao|xiaoyi|xiaochen|xiaohan|xiaomo|xiaorui|xiaoshuang|xiaoxuan|xiaoyan|xiaoyou|xiaozhen|woman|female|girl|lady|晓|丽|欣|灵|琴|璃|雯|婷|娜|静|敏|雪|梦|瑶|蕾|婉|娇|甜|女|姐|妹|姑|娘|婆|奶|妇|婶).*")) return "female";
        if (low.matches(".*(yunxi|yunyang|yunyi|yunjian|yunze|yunfeng|yunhao|\\bman\\b|[-_]man\\b|\\bmale\\b|boy|guy|gentleman|云希|云扬|云健|阿龙|忠祥|逍遥|男|叔|爷|哥|少爷|少年|少主|公子|正太|老年|老者|老头|老汉|大爷|道|博|宇|杰|强|磊|刚|伟).*")) return "male";
        return "unknown";
    }

    private static String findTableWithColumns(SQLiteDatabase db, String... cols) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tableHasColumns(db, tbl, cols)) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean tableHasColumns(SQLiteDatabase db, String tbl, String... cols) {
        Set<String> set = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(`" + tbl + "`)", null)) {
            while (c.moveToNext()) set.add(c.getString(1));
        } catch (Throwable ignored) {
            return false;
        }
        for (String col : cols) {
            if (!set.contains(col)) return false;
        }
        return true;
    }
}