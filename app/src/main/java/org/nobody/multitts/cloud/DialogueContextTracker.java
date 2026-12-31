package org.nobody.multitts.cloud;

import android.content.Context;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 借鉴 Legado MD3 (RuleBasedSpeechSegmenter + LocalCharacterSpeakerResolver) 的高准确率对话与角色路由器：
 * 1. 旁白段（S6/c.b == false）恒定保持旁白音色与语速，绝不借用 seg.e。
 * 2. 引号过滤：内心独白（心想/暗道）或无句末标点且 <6 字的强调词退回旁白。
 * 3. 无引号拆段：仅在整批无引号对话且冒号前引导语 1~24 字并以说话动词结尾时，拆分「旁白引导 + 对话正文」。
 * 4. 说话人识别：按分配表已知角色名（长名优先）同时核对前文 64 字与后文 64 字，仅唯一命中（singleOrNull）时精准绑定，
 *    手改条目优先于「自动+」，多角色连续对话不互相串音。
 */
public final class DialogueContextTracker {

    private static final long SESSION_TIMEOUT_MS = 15 * 60_000L;
    /** 旁白超过这个长度且出现时间跳跃词，才认为是"换场景"。 */
    private static final int SCENE_BREAK_NARRATION_LEN = 80;
    /** 超长旁白（纯景物/心理描写）才无条件断开，避免一段 100 字旁白就把 A/B 交替对清掉。 */
    private static final int SCENE_BREAK_HARD_LEN = 400;
    private static final Pattern SCENE_TIME_JUMP = Pattern.compile(
            "^(?:第[二三四五六七八九十百]+天|次日|翌日|隔天|第二天|三天后|数日后|半月后|一个月后|半年后|一年后|多年后|转眼|光阴似箭|与此同时|另一边|另外一边|同一时间)");
    private static final int MAX_RECENT_SPEAKERS = 4;
    private static final int CONTEXT_LENGTH = 64;
    /**
     * fix142：宿主实际是按“当前段”调用 enhanceSegments 的——对白段只会传 singletonList，
     * 因此 prevText/nextText 大多是空的，前句旁白主语与后置旁白回看在生产链路里根本拿不到上下文。
     * 这里跨调用保留最近若干段（旁白+对白）作为滑窗 AI 的真实上下文，也供自称线索/候选角色使用。
     */
    private static final int RECENT_PARAGRAPH_KEEP = 24;
    private static final int SW_WINDOW_CHAR_BUDGET = 2400;
    private static final java.util.ArrayDeque<String> sRecentParagraphs = new java.util.ArrayDeque<>();

    private static final String SPEECH_VERBS =
            "(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|低声道|大声道|怒道|开口道|质问道|质疑道|反问道|追问道|冷笑道|苦笑道|微笑道|朗声道|高声道|低喝道|轻哼道|喃喃自语|喃喃道|补充道|解释道|提醒道|感叹道|惊呼道|怒吼道|呼道|叱道|说导|问导|答导|笑导|喝导|叫导|喊导|叹导|低声到|冷声到|沉声到|轻声到|嘶吼大喊|冷哼了|说|问|答|喊|叫|叹|道)";
    private static final Pattern VOCATIVE_TITLE_OPENING = Pattern.compile(
            "^[“\"「『]?\\s*[^，,。]{0,4}(?:村掌|村长|老爷|夫人|大人|公子|少爷|小姐|师父|师尊|尊师|师兄|师姐|师弟|师妹|掌柜|族长|长老|陛下|殿下)\\s*[，,！!：:]");

    private static final Pattern SHORT_REPLY_OPENING = Pattern.compile("^(?:是|好|嗯|啊|行|遵命|明白|知道了|对)[，,！!。？！? ]");

    private static final Pattern END_SPEECH_PUNC = Pattern.compile(".*[。！？…?!~]$");
    private static final Pattern HAS_SENTENCE_PUNC = Pattern.compile(".*[。！？…!?].*");
    private static final Pattern PREV_SPEECH_CUE = Pattern.compile(".*" + SPEECH_VERBS + "\\s*[：:，,。]?$");
    private static final Pattern SPEECH_CUE_ONLY = Pattern.compile(".*(?:道|说|问|答|喊|叫|叹|叫起来|喊起来|笑起来|哭起来)$");
    private static final Pattern THOUGHT_CUE = Pattern.compile(".*(?:心想|暗想|暗道|暗忖|心道|思忖|默念|嘀咕|心下|心中|脑中|心头|暗自|不禁想|想道)(?:道)?\\s*[，,：:]?$");
    private static final Pattern CHAPTER_BREAK = Pattern.compile("^(?:第[一二三四五六七八九十百千万零0-9]+[章节回卷集篇].*|序章.*|序言.*|楔子.*|引子.*|前言.*|后记.*|尾声.*|番外.*|完本感言.*|作者的话.*|(?i)Chapter\\s*\\d+.*|[*=\\-—]{3,})$");

    private static String sSpeakerA = null;
    private static String sSpeakerB = null;
    /** fix120：配对槽位同时记住角色名，避免共用音色时反查成字典序/残留角色（秦电→秦寿串名）。 */
    private static String sSpeakerRoleA = null;
    private static String sSpeakerRoleB = null;
    /** fix93：归属异常日志限流时间戳，避免热循环刷屏同时杜绝静默吞异常。 */
    private static volatile long sLastAttrErrLogMs = 0L;
    /** fix89/fix93：用最近 N 句活跃对白的滑窗统计在场去重角色/音色数，避免整章累计死锁。 */
    private static final int SCENE_SPEAKER_WINDOW_SIZE = 10;
    private static final java.util.ArrayDeque<String> sSceneSpeakerWindow = new java.util.ArrayDeque<>();
    /** fix88：记录当前场景每个音色最近实际归属到的纯角色名，解决共用音色时反查串名与滑窗缺人名的问题。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> sLastRoleByVoice = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * fix144：亲属称谓（父皇/母后/皇兄…）本身不是角色名，isSelfAddressedVocative 抓不到“父皇=李世民”。
     * fix145：记忆状态已拆到 KinshipVocativeMemory，这里只保留兼容入口与音色解析。
     */
    /** fix145：仅为整段回放单测提供稳定的“角色→测试音色”，生产路径永远为空。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> sRoleVoiceTestOverrides =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 结构置信度 + 主动弃权：当同一场景出现 >= 3 位说话人，或前句没有高置信度主语时，
     * 放弃强行 A <-> B 交替猜测，宁可少切一次音色也不张冠李戴。
     * <p>保留 2 参签名＝"两个候选都不可信"的旧语义，老调用点/老用例不受影响。</p>
     */
    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev) {
        return shouldAbstainAlternation(sceneSpeakerCount, hasHighConfidencePrev, false);
    }

    /**
     * 群戏不再一刀切：A、B 两个候选都能反查到角色名（=不是池子轮转来的随机音色）时，
     * 场景里有第三个人说话并不影响"这一对在你一句我一句"，仍然允许交替对切。
     * 真正该弃权的是：没有前句依据 / 人多到 6 人以上 / 人数 >=3 且 A、B 里至少一个不可信。
     */
    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev,
                                                   boolean bothCandidatesConfirmed) {
        return shouldAbstainAlternation(sceneSpeakerCount, hasHighConfidencePrev,
                bothCandidatesConfirmed, false);
    }

    /**
     * fix152：在原有“人数/置信度”判断之外，增加“配对已被第三位强线索角色打断”状态。
     * 一旦打断，即使 A/B 槽位都有明确角色名也先弃权，避免把第三人的台词硬塞回 A↔B。
     */
    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev,
                                                   boolean bothCandidatesConfirmed,
                                                   boolean pairInterruptedByThird) {
        if (!hasHighConfidencePrev) return true;
        if (pairInterruptedByThird) return true;
        if (sceneSpeakerCount >= 6) return true;
        return sceneSpeakerCount >= 3 && !bothCandidatesConfirmed;
    }
    private static String sLastDialogueSpeaker = null;
    /** fix160：上一句对白说话人的角色来源，和 sLastDialogueSpeaker 同步写入；无角色证据时为空，绝不按音色 ID 反查。 */
    private static String sLastDialogueRole = null;
    /**
     * fix101：交替对的"上一句是谁说的"只认 A/B 成员。
     * 旧实现用 sLastDialogueSpeaker，只要夹进一个只说一句的路人（国公爷、跑龙套），
     * 相位就被打乱，出现"4 句切给 3 个人"（真机日志 15:05~15:09）。
     */
    private static String sLastPairSpeaker = null;
    /**
     * fix152：当一位被强线索（旁白主语/宿主显式/自称/呼语）确认的第三位角色打断当前双人交替对时置位。
     * 旧逻辑只按“人数”判断，A/B 都能反查角色名就永久允许交替；结果秦寿↔许姓村民的配对跨过钱羽馨、仙儿、
     * 商贾们继续强切，把群戏对白来回分给两个人。打断后先弃权，等 A/B 成员重新被明确命中再恢复。
     */
    private static volatile boolean sPairInterruptedByThird = false;
    /** fix101：本场景每个音色说过几句，用来判断"新人有没有资格顶掉交替对"。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> sVoiceTurns =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long QUOTE_CARRY_STOP_TTL_MS = 60_000L;
    private static volatile long sQuoteCarryStopMs = 0L;
    private static String sQuoteCarrySpeaker = null;
    /** fix90：上一句走通用对话兜底（fE=null）但引号未闭合时，下一段闭合尾句继续保持对话而不退回旁白。 */
    private static boolean sUnclosedGenericDialogue = false;
    private static String sQuoteCarryRole = null;
    private static String sLastNarrationText = null;
    private static long sLastTimeMs = 0L;
    private static final java.util.concurrent.atomic.AtomicLong STATE_VERSION = new java.util.concurrent.atomic.AtomicLong(0L);

    public static final class StateSnapshot {
        final long version;
        final String speakerA;
        final String speakerB;
        final String speakerRoleA;
        final String speakerRoleB;
        final String lastDialogueSpeaker;
        final String quoteCarrySpeaker;
        final String quoteCarryRole;
        final String lastNarrationText;
        final long lastTimeMs;
        final List<String> recentSpeakers;
        final String lastPairSpeaker;
        final boolean unclosedGenericDialogue;
        final String lastDialogueText;
        final long quoteCarryStopMs;
        final List<String> sceneSpeakerWindow;
        final Map<String, String> lastRoleByVoice;
        final Map<String, Integer> voiceTurns;
        final Map<String, String> transientRoleVoices;
        final Map<String, String> transientRoleGenders;
        final Map<String, Integer> transientRoleCounts;
        final Map<String, Integer> transientRoleConfidence;
        final Map<String, Integer> transientGenderScore;
        final List<String> recentDecisions;
        final List<RecentSegment> recentSegments;
        final boolean pairInterruptedByThird;
        final String lastDialogueRole;

        StateSnapshot(long version, String speakerA, String speakerB,
                      String lastDialogueSpeaker, String quoteCarrySpeaker, String quoteCarryRole,
                      String lastNarrationText, long lastTimeMs, List<String> recentSpeakers) {
            this(version, speakerA, speakerB, null, null, lastDialogueSpeaker,
                    quoteCarrySpeaker, quoteCarryRole, lastNarrationText, lastTimeMs, recentSpeakers);
        }

        StateSnapshot(long version, String speakerA, String speakerB, String speakerRoleA, String speakerRoleB,
                      String lastDialogueSpeaker, String quoteCarrySpeaker, String quoteCarryRole,
                      String lastNarrationText, long lastTimeMs, List<String> recentSpeakers) {
            this(version, speakerA, speakerB, speakerRoleA, speakerRoleB,
                    lastDialogueSpeaker, quoteCarrySpeaker, quoteCarryRole,
                    lastNarrationText, lastTimeMs, recentSpeakers,
                    null, false, null, 0L, null, null, null,
                    null, null, null, null, null, null, null);
        }

        StateSnapshot(long version, String speakerA, String speakerB, String speakerRoleA, String speakerRoleB,
                      String lastDialogueSpeaker, String quoteCarrySpeaker, String quoteCarryRole,
                      String lastNarrationText, long lastTimeMs, List<String> recentSpeakers,
                      String lastPairSpeaker, boolean unclosedGenericDialogue, String lastDialogueText,
                      long quoteCarryStopMs, List<String> sceneSpeakerWindow,
                      Map<String, String> lastRoleByVoice, Map<String, Integer> voiceTurns,
                      Map<String, String> transientRoleVoices, Map<String, String> transientRoleGenders,
                      Map<String, Integer> transientRoleCounts, Map<String, Integer> transientRoleConfidence,
                      Map<String, Integer> transientGenderScore, List<String> recentDecisions,
                      List<RecentSegment> recentSegments) {
            this(version, speakerA, speakerB, speakerRoleA, speakerRoleB, lastDialogueSpeaker,
                    quoteCarrySpeaker, quoteCarryRole, lastNarrationText, lastTimeMs, recentSpeakers,
                    lastPairSpeaker, unclosedGenericDialogue, lastDialogueText, quoteCarryStopMs,
                    sceneSpeakerWindow, lastRoleByVoice, voiceTurns, transientRoleVoices,
                    transientRoleGenders, transientRoleCounts, transientRoleConfidence,
                    transientGenderScore, recentDecisions, recentSegments, false);
        }

        StateSnapshot(long version, String speakerA, String speakerB, String speakerRoleA, String speakerRoleB,
                      String lastDialogueSpeaker, String quoteCarrySpeaker, String quoteCarryRole,
                      String lastNarrationText, long lastTimeMs, List<String> recentSpeakers,
                      String lastPairSpeaker, boolean unclosedGenericDialogue, String lastDialogueText,
                      long quoteCarryStopMs, List<String> sceneSpeakerWindow,
                      Map<String, String> lastRoleByVoice, Map<String, Integer> voiceTurns,
                      Map<String, String> transientRoleVoices, Map<String, String> transientRoleGenders,
                      Map<String, Integer> transientRoleCounts, Map<String, Integer> transientRoleConfidence,
                      Map<String, Integer> transientGenderScore, List<String> recentDecisions,
                      List<RecentSegment> recentSegments, boolean pairInterruptedByThird) {
            this(version, speakerA, speakerB, speakerRoleA, speakerRoleB, lastDialogueSpeaker,
                    quoteCarrySpeaker, quoteCarryRole, lastNarrationText, lastTimeMs, recentSpeakers,
                    lastPairSpeaker, unclosedGenericDialogue, lastDialogueText, quoteCarryStopMs,
                    sceneSpeakerWindow, lastRoleByVoice, voiceTurns, transientRoleVoices,
                    transientRoleGenders, transientRoleCounts, transientRoleConfidence,
                    transientGenderScore, recentDecisions, recentSegments, pairInterruptedByThird, null);
        }

        StateSnapshot(long version, String speakerA, String speakerB, String speakerRoleA, String speakerRoleB,
                      String lastDialogueSpeaker, String quoteCarrySpeaker, String quoteCarryRole,
                      String lastNarrationText, long lastTimeMs, List<String> recentSpeakers,
                      String lastPairSpeaker, boolean unclosedGenericDialogue, String lastDialogueText,
                      long quoteCarryStopMs, List<String> sceneSpeakerWindow,
                      Map<String, String> lastRoleByVoice, Map<String, Integer> voiceTurns,
                      Map<String, String> transientRoleVoices, Map<String, String> transientRoleGenders,
                      Map<String, Integer> transientRoleCounts, Map<String, Integer> transientRoleConfidence,
                      Map<String, Integer> transientGenderScore, List<String> recentDecisions,
                      List<RecentSegment> recentSegments, boolean pairInterruptedByThird,
                      String lastDialogueRole) {
            this.version = version;
            this.speakerA = speakerA;
            this.speakerB = speakerB;
            this.speakerRoleA = speakerRoleA;
            this.speakerRoleB = speakerRoleB;
            this.lastDialogueSpeaker = lastDialogueSpeaker;
            this.quoteCarrySpeaker = quoteCarrySpeaker;
            this.quoteCarryRole = quoteCarryRole;
            this.lastNarrationText = lastNarrationText;
            this.lastTimeMs = lastTimeMs;
            this.recentSpeakers = recentSpeakers;
            this.lastPairSpeaker = lastPairSpeaker;
            this.unclosedGenericDialogue = unclosedGenericDialogue;
            this.lastDialogueText = lastDialogueText;
            this.quoteCarryStopMs = quoteCarryStopMs;
            this.sceneSpeakerWindow = sceneSpeakerWindow;
            this.lastRoleByVoice = lastRoleByVoice;
            this.voiceTurns = voiceTurns;
            this.transientRoleVoices = transientRoleVoices;
            this.transientRoleGenders = transientRoleGenders;
            this.transientRoleCounts = transientRoleCounts;
            this.transientRoleConfidence = transientRoleConfidence;
            this.transientGenderScore = transientGenderScore;
            this.recentDecisions = recentDecisions;
            this.recentSegments = recentSegments;
            this.pairInterruptedByThird = pairInterruptedByThird;
            this.lastDialogueRole = lastDialogueRole;
        }
    }

    private static Map<String, String> copyStringMap(Map<String, String> src) {
        return src == null ? null : new LinkedHashMap<>(src);
    }

    private static Map<String, Integer> copyIntMap(Map<String, Integer> src) {
        return src == null ? null : new LinkedHashMap<>(src);
    }

    public static synchronized StateSnapshot captureStateSnapshot() {
        List<String> sceneWindow;
        synchronized (sSceneSpeakerWindow) {
            sceneWindow = new ArrayList<>(sSceneSpeakerWindow);
        }
        List<String> recentDecisions;
        synchronized (sRecentDecisions) {
            recentDecisions = new ArrayList<>(sRecentDecisions);
        }
        List<RecentSegment> recentSegments;
        synchronized (sRecentSegments) {
            recentSegments = new ArrayList<>(sRecentSegments.size());
            for (RecentSegment item : sRecentSegments) {
                if (item != null) recentSegments.add(new RecentSegment(item));
            }
        }
        return new StateSnapshot(
                STATE_VERSION.get(),
                sSpeakerA,
                sSpeakerB,
                sSpeakerRoleA,
                sSpeakerRoleB,
                sLastDialogueSpeaker,
                sQuoteCarrySpeaker,
                sQuoteCarryRole,
                sLastNarrationText,
                sLastTimeMs,
                new ArrayList<>(RECENT_SPEAKERS),
                sLastPairSpeaker,
                sUnclosedGenericDialogue,
                sLastDialogueText,
                sQuoteCarryStopMs,
                sceneWindow,
                copyStringMap(sLastRoleByVoice),
                copyIntMap(sVoiceTurns),
                copyStringMap(TRANSIENT_ROLE_VOICES),
                copyStringMap(TRANSIENT_ROLE_GENDERS),
                copyIntMap(TRANSIENT_ROLE_COUNTS),
                copyIntMap(TRANSIENT_ROLE_CONFIDENCE),
                copyIntMap(TRANSIENT_GENDER_SCORE),
                recentDecisions,
                recentSegments,
                sPairInterruptedByThird,
                sLastDialogueRole
        );
    }

    /**
     * 乐观锁回滚：
     * 若本轮规划的合成在真正输出音频前被取消、过期或失败，且期间无更新轮次提交，
     * 则无条件恢复到规划前快照，防止无效文本污染跨句对话记忆。
     */
    public static synchronized boolean rollbackIfUnchanged(StateSnapshot before, StateSnapshot planned) {
        if (before == null || planned == null) return false;
        if (STATE_VERSION.get() != planned.version) return false;
        sSpeakerA = before.speakerA;
        sSpeakerB = before.speakerB;
        sSpeakerRoleA = before.speakerRoleA;
        sSpeakerRoleB = before.speakerRoleB;
        sLastDialogueSpeaker = before.lastDialogueSpeaker;
        sLastDialogueRole = before.lastDialogueRole;
        sQuoteCarrySpeaker = before.quoteCarrySpeaker;
        sQuoteCarryRole = before.quoteCarryRole;
        sLastNarrationText = before.lastNarrationText;
        sLastTimeMs = before.lastTimeMs;
        sLastPairSpeaker = before.lastPairSpeaker;
        sPairInterruptedByThird = before.pairInterruptedByThird;
        sUnclosedGenericDialogue = before.unclosedGenericDialogue;
        sLastDialogueText = before.lastDialogueText;
        sQuoteCarryStopMs = before.quoteCarryStopMs;
        RECENT_SPEAKERS.clear();
        if (before.recentSpeakers != null) {
            RECENT_SPEAKERS.addAll(before.recentSpeakers);
        }
        if (before.sceneSpeakerWindow != null) {
            synchronized (sSceneSpeakerWindow) {
                sSceneSpeakerWindow.clear();
                sSceneSpeakerWindow.addAll(before.sceneSpeakerWindow);
            }
        }
        if (before.lastRoleByVoice != null) {
            sLastRoleByVoice.clear();
            sLastRoleByVoice.putAll(before.lastRoleByVoice);
        }
        if (before.voiceTurns != null) {
            sVoiceTurns.clear();
            sVoiceTurns.putAll(before.voiceTurns);
        }
        if (before.transientRoleVoices != null) {
            TRANSIENT_ROLE_VOICES.clear();
            TRANSIENT_ROLE_VOICES.putAll(before.transientRoleVoices);
        }
        if (before.transientRoleGenders != null) {
            TRANSIENT_ROLE_GENDERS.clear();
            TRANSIENT_ROLE_GENDERS.putAll(before.transientRoleGenders);
        }
        if (before.transientRoleCounts != null) {
            TRANSIENT_ROLE_COUNTS.clear();
            TRANSIENT_ROLE_COUNTS.putAll(before.transientRoleCounts);
        }
        if (before.transientRoleConfidence != null) {
            TRANSIENT_ROLE_CONFIDENCE.clear();
            TRANSIENT_ROLE_CONFIDENCE.putAll(before.transientRoleConfidence);
        }
        if (before.transientGenderScore != null) {
            TRANSIENT_GENDER_SCORE.clear();
            TRANSIENT_GENDER_SCORE.putAll(before.transientGenderScore);
        }
        if (before.recentDecisions != null) {
            synchronized (sRecentDecisions) {
                sRecentDecisions.clear();
                for (int i = before.recentDecisions.size() - 1; i >= 0; i--) {
                    sRecentDecisions.addFirst(before.recentDecisions.get(i));
                }
            }
        }
        if (before.recentSegments != null) {
            synchronized (sRecentSegments) {
                sRecentSegments.clear();
                for (RecentSegment item : before.recentSegments) {
                    if (item != null) sRecentSegments.addLast(new RecentSegment(item));
                }
            }
        }
        STATE_VERSION.incrementAndGet();
        return true;
    }
    private static final List<String> RECENT_SPEAKERS = new ArrayList<>();
    private static final Map<Object, String> SEG_ROLE_HINTS =
            java.util.Collections.synchronizedMap(new WeakHashMap<Object, String>());
    private static final Map<String, String> TRANSIENT_ROLE_VOICES = new HashMap<>();
    private static final Map<String, String> TRANSIENT_ROLE_GENDERS = new HashMap<>();
    private static final Map<String, Integer> TRANSIENT_ROLE_CONFIDENCE = new HashMap<>();
    private static final Map<String, Integer> TRANSIENT_GENDER_SCORE = new HashMap<>();
    private static final Set<String> HOST_MANUAL_ROLES = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private static volatile List<BackgroundRoleAnalyzer.HostRoleRule> sHostRoleRules = Collections.emptyList();
    private static final Set<String> CLEANED_AUTO_KEYS = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    public static boolean isKnownHostManualRole(String roleName) {
        if (roleName == null) return false;
        String clean = roleName.trim();
        if (clean.isEmpty()) return false;
        if (HOST_MANUAL_ROLES.contains(clean)) return true;
        for (BackgroundRoleAnalyzer.HostRoleRule rule : sHostRoleRules) {
            if (rule != null && rule.matchesRoleName(clean)) return true;
        }
        return false;
    }

    private static String matchHostRuleVoice(String roleName) {
        if (roleName == null || roleName.trim().isEmpty()) return null;
        String clean = roleName.trim();
        for (BackgroundRoleAnalyzer.HostRoleRule rule : sHostRoleRules) {
            if (rule != null && rule.matchesRoleName(clean)
                    && !isEmptyStr(rule.speakerId) && !"HOST_MANUAL".equals(rule.speakerId)) {
                return rule.speakerId;
            }
        }
        return null;
    }
    static boolean isDisallowedSingleCharSuffixRole(String name) {
        return name == null || name.isEmpty() || (name.length() == 1 && SINGLE_CHAR_KIN_OR_TITLE.matcher(name).matches());
    }
    private static final Map<String, Integer> TRANSIENT_ROLE_COUNTS = new HashMap<>();
    private static final Pattern CLAUSE_SPLIT = Pattern.compile("[。！？…；，,、\\s“”‘’「」『』:：]");
    private static final Pattern ADVERB_TAIL_PHRASE = Pattern.compile(
            "(?:轻轻|缓缓|淡淡|冷冷|低声|沉声|轻声|大声|微微|继续|不确定|忍不住|不由|下意识的|下意识地|连忙|急忙|随即|接着|终于|立刻|忽然|突然|撇嘴|抿嘴|摇摇头|摇头|点点头|点头|皱眉|挑眉|咧嘴|瞪眼|叹了口气|叹气|低头|抬头|转身|起身|拱手|抱拳|笑着|微笑|轻笑|冷笑|苦笑|冷哼|大怒|大惊|大喜|大笑|狂笑|一笑|一愣|一怔|一叹|微怔|微愣|沉吟|谦然|淡然|默然|冷然|毅然|决然|陡然|骤然|欣然|惨然|惘然|黯然|愕然|茫然|骇然|凛然|肃然|傲然|泰然|安然|悠然|飘然|悄然|勃然|愤然|颓然|恍然|悚然|凄然|怅然|粲然|怡然|坦然|断然|幡然|哑然|木然|哂然|嫣然|莞尔|幽幽|禁不住|情不自禁|下意识|也不禁|却不禁|竟不禁|也不|却不|竟不|还不|都不|亦不|终不|也是|也就|也都|苦涩|悲凉|凄凉|沧桑|沙哑|干涩|嘶哑|沉重|凝重|严肃|正色|冷峻|阴沉|平静|淡定|从容|温和|温柔|欣慰|开心|高兴|兴奋|激动|惊恐|惊讶|诧异|疑惑|好奇|无奈|得意|尴尬|羞涩|羞恼|恼怒|委屈|愧疚|心虚|紧张|担忧|担心|害怕|恐惧|吃惊|震惊|纳闷|不解|困惑|迷茫|嘲讽|讥讽|戏谑|调侃|诚恳|恭敬|谦虚|客气|冷漠|淡漠|镇定|烦躁|郁闷|沮丧|失落|愤怒|气愤|生气|欢喜|惊喜|狂喜|哀伤|悲伤|忧伤|凄楚|幽怨|继续|颇为|甚为|极为|大为|尤为)$");
    private static final Pattern STATE_TAIL_CLAUSE = Pattern.compile(
            "(?:[\u4e00-\u9fa5]然间"
            + "|(?:脸色|面色|神色|神情|眼神|目光|声音|语气|嗓音|眉头|眉宇|嘴角)[\u4e00-\u9fa5]{0,3}"
            + "|(?:哀声|厉声|沉声|冷声|低声|轻声|高声|朗声|嘶声|哭声|怒声|柔声|干声|哑声|颤声|笑声)[\u4e00-\u9fa5]{0,2}"
            + "|(?:站出来|走出来|退出来|走上前|走过来|走过去|冲过来|冲过去|扑过来|转过身|回过头|抬起头|低下头|跪下来|坐下来|站起身|退后|上前|跪下|坐下|蹲下)"
            + "|(?:没有|并未|并没有|没再|不再|没法|不能|不敢|不肯|不愿|不想|不会|没能)[\u4e00-\u9fa5]{0,2})$");
    private static final String ADVERB_TAIL_CHARS = "又也却便就还都更忙大笑冷苦轻淡惊喜怒地没回慢";
    private static final Pattern LEADING_JUNK = Pattern.compile("^(?:只见|但见|却见|只听|听到|听见|这时|此时|然后|随后|接着|于是|而|但|便|又|可|却|就|那个|这个|另一个|另一名|那名|这名|一名|一位|那位|这位|那(?!拉)|这)+");
    private static final Pattern TRANSIENT_AFTER = Pattern.compile("^[，,。\\s]*([\\u4e00-\\u9fa5]{1,8}?)" + SPEECH_VERBS);
    private static final Pattern TRANSIENT_BEFORE = Pattern.compile("^([\\u4e00-\\u9fa5]{1,8}?)" + SPEECH_VERBS + "$");
    private static final Pattern SPEECH_VERBS_PATTERN = Pattern.compile(SPEECH_VERBS);
    private static final Pattern AFTER_HEAD_ZH_PATTERN = Pattern.compile("^([\\u4e00-\\u9fa5]{2,5})");
    private static final String OBJECT_MARKERS = "对把将跟给向被让叫请令使找喊唤骂瞪盯拉推扶抱拍抓碰摸拦挡追随陪替从与和同朝冲问看望求劝等听信怕怪恨爱帮救带见谢打杀骗欺";
    private static final String[] OBJECT_PREFIXES_2 = {
            "对着", "向着", "朝着", "冲着", "看着", "盯着", "望着", "拉着", "扶着", "陪着", "跟着",
            "介绍", "告诉", "通知", "提醒", "询问", "提起", "想起", "问起", "说到", "谈到", "想到",
            "吩咐", "嘱咐", "叮嘱", "交代", "交待", "安排", "命令", "喝令"
    };
    private static final Pattern DIRECTIVE_CLAUSE_VERB = Pattern.compile(
            "(?:吩咐|嘱咐|叮嘱|交代|交待|命令|喝令|告诉|通知|提醒|询问|对着|向着|朝着|冲着)");
    private static final String BAD_START = "的了是在也都就还又却但只于而且并这那有被把将对向跟给和与及或如若虽既因所其";

    private static final class RolePatterns {
        final Pattern beforeColon;
        final Pattern beforeVerb;
        final Pattern afterVerb;
        final Pattern afterFirstClause;
        final Pattern bareWord;

        RolePatterns(String name) {
            String esc = Pattern.quote(name);
            this.beforeColon = Pattern.compile("(?<![\\p{L}\\p{N}_])" + esc + "\\s*(?:" + SPEECH_VERBS + ")?\\s*[：:]\\s*$");
            this.beforeVerb = Pattern.compile("(?<![\\p{L}\\p{N}_])" + esc + "\\s*" + SPEECH_VERBS + "\\s*[，,\\s]*$");
            this.afterVerb = Pattern.compile("^[，,。.!！?？\\s]*(?<![\\p{L}\\p{N}_])" + esc + "\\s*" + SPEECH_VERBS);
            this.afterFirstClause = Pattern.compile("^(?:只见|却见|但见)?(?<![\\p{L}\\p{N}_])" + esc + "(?![\\p{L}\\p{N}_])");
            this.bareWord = Pattern.compile("(?<![\\p{L}\\p{N}_])" + esc + "(?![\\p{L}\\p{N}_])");
        }
    }

    private static final String POSSESSIVE_OR_ATTR_MARKERS = "他她它的之其像比如似";

    static boolean hasObjectMarkerBefore(String s, int pos) {
        if (s == null || pos <= 0 || pos > s.length()) return false;
        char prevCh = s.charAt(pos - 1);
        if (OBJECT_MARKERS.indexOf(prevCh) >= 0 || POSSESSIVE_OR_ATTR_MARKERS.indexOf(prevCh) >= 0) return true;
        // 顿号并列宾语/受话人传递（如「请殷鹏、赵臻」「与殷鹏、赵臻」）：跳过前一项人名（2~4字）再检查前置介词/动词，避免把「张向、李明」里的名字尾字误判为介词
        if (prevCh == '、') {
            int commaIdx = pos - 1;
            int minCheck = Math.max(0, commaIdx - 10);
            int charsAfterComma = 0;
            for (int k = commaIdx - 1; k >= minCheck; k--) {
                char c = s.charAt(k);
                if (c == '、') {
                    charsAfterComma = 0;
                    continue;
                }
                if (c < '\u4e00' || c > '\u9fa5') break;
                charsAfterComma++;
                if (charsAfterComma >= 3 && OBJECT_MARKERS.indexOf(c) >= 0) {
                    return true;
                }
            }
        }
        // Prefixes include both two- and three-character constructions (e.g. "告诉" and "对着").
        // Compare each complete suffix; truncating every candidate to two chars makes all
        // three-character markers impossible to match and can misattribute an object as speaker.
        for (String marker : OBJECT_PREFIXES_2) {
            int markerLength = marker.length();
            if (pos >= markerLength && s.regionMatches(pos - markerLength, marker, 0, markerLength)) {
                return true;
            }
        }
        if (pos >= 2) {
            String two = s.substring(pos - 2, pos);
            if ("没有".equals(two) || "不如".equals(two) || "不像".equals(two)) return true;
        }
        // 同子句内若出现「吩咐/嘱咐/告诉/对着...」等指向受话人的动词（如「韩谦又吩咐...的林胜、何柳锋：」），
        // 即使中间隔着修饰语或顿号，其后紧邻冒号的人名也属于受话对象而非说话人。
        int clauseStart = Math.max(0, pos - 28);
        for (int i = pos - 1; i >= clauseStart; i--) {
            char ch = s.charAt(i);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '，' || ch == ','
                    || ch == '：' || ch == ':' || ch == '\n' || ch == '“' || ch == '”'
                    || ch == '「' || ch == '」' || ch == '『' || ch == '』') {
                clauseStart = i + 1;
                break;
            }
        }
        if (pos > clauseStart) {
            String clausePrefix = s.substring(clauseStart, pos);
            if (DIRECTIVE_CLAUSE_VERB.matcher(clausePrefix).find()) {
                return true;
            }
        }
        return false;
    }
    private static final Pattern TRANSIENT_THROWAWAY = Pattern.compile("^(?:众人|大家|所有人|有人|对方|那人|此人|旁人|其他人|大伙|他们|她们|我们|你们|咱们|两人|三人|二人|几人|一人|来人|自己|别人|无人|声音|话音|气愤|愤怒|生气|高兴|开心|兴奋|激动|惊恐|惊讶|疑惑|好奇|无奈|得意|欣喜|悲伤|凄然|黯然|傲然|冷然|漠然|默然|茫然|愕然|骇然|恍然|只是|还是|就是|却是|正是|倒也|哂然|嫣然|莞尔|幽幽|禁不住|忍不住|不由得|情不自禁|下意识|多少|有些|更加|越发|愈发|甚至|反而|倒是|究竟|到底|难道|莫非|岂非|多半|大致|几乎|差点|险些|建议|提议|质疑|负手|背手|袖手|叉腰|抱臂|抱胸|和稀|微笑|苦笑|冷笑|大笑|轻笑|继续|颇为|极为|甚为|大为|尤为|极度|略微|稍微|十分|非常|格外|异常|相当|极其|无比|实在|着实|果真|果然|竟然|居然|显然|明显|似乎|好像|仿佛|大概|或许|也许|暗暗|偷偷|悄悄|默默|静静|缓缓|慢慢|轻轻|重重|微微|淡淡|冷冷|急忙|连忙|赶忙|赶紧|赶快|迅速|立刻|马上|顿时|忽然|突然|猛然|不禁|不由|勉强|故意|刻意|索性|干脆|怀疑|犹豫|迟疑|警惕|谨慎|尴尬|羞涩|羞恼|恼怒|委屈|愧疚|心虚|紧张|担忧|担心|害怕|恐惧|吃惊|震惊|诧异|纳闷|不解|困惑|迷茫|沉吟|思考|思索|琢磨|感叹|感慨|叹息|嘲讽|讥讽|戏谑|调侃|郑重|严肃|认真|诚恳|恭敬|谦虚|客气|冷漠|淡漠|平静|镇定|从容)$");
    private static final Pattern KINSHIP_ANONYMOUS = Pattern.compile("^(?:父亲|母亲|爹爹|娘亲|爷爷|奶奶|外公|外婆|伯父|伯母|叔父|婶婶|姑姑|姑父|舅舅|舅妈|哥哥|姐姐|弟弟|妹妹|夫君|娘子|相公|媳妇|孩子|孩儿|儿子|女儿|小子|丫头|师父|师傅|家伙)$");
    private static final Pattern VOCATIVE_TITLES = Pattern.compile(
            "(?:道长|将军|大人|侯爷|王爷|殿下|陛下|师兄|师姐|师弟|师妹|师父|师傅|先生|公子|小姐|郡主|公主|娘娘|太后|兄台|阁下|前辈|老丈|掌门|宗主|总督|刺史|参军|县令|太守|老爷|夫人|大娘|老爹|大叔|掌柜|经理|主任|教授|医生|护士|律师|老板|队长|局长|处长|科长|厅长|部长|校长|院长|馆长|所长|站长|警官|法医|顾问|总监|主管|助理|秘书|博士|院士|老师|大夫|同志|女士|同学|学长|学姐|学弟|学妹|书记|副书记|政委|常委|委员|主席|副主席|巡视员|调研员|检察官|法官|参事|秘书长|副秘书长|团长|营长|连长|排长|班长|师长|旅长|军长|司务长|参谋长|总指挥|首长|教导员|指导员|特派员|科员|干事|医师|药师|辅导员|班主任|教务长|总裁|副总|董事|董事长|总经理|副总经理|经纪人|制作人|主编|主笔|护法|供奉|尊者|仙子|仙尊)");
    // 泛化「姓氏 + 1~2字称谓 + 敬称/官职根字」呼语检测（覆盖宫使、织造、副使、使君等，避免无穷词表）
    private static final Pattern VOCATIVE_ROOT_SUFFIX = Pattern.compile(
            "^[\u4e00-\u9fa5]{1,2}[使官将帅郎君王公侯伯爵主师老长娘姐妹兄弟爷奶叔姨婶妇人子卿相书督领守史令抚尉丞尹判宪台座卫保傅辅士事客姑婆嫂姬婢造]$");
    // 现代高频「姓氏 + 单字职务/称谓」（严格限定后续呼语边界，避免“王总算/周工作”误判）
    private static final Pattern VOCATIVE_SINGLE_CHAR_SUFFIX = Pattern.compile("^[总董局厅部处科队导工哥姐叔姨伯婶]$");
    /** fix153：古白话「秦郎/李娘/三兄」这类“姓/排行 + 单字亲称”也常作句首呼语，填入两字呼语缺口。 */
    private static final Pattern VOCATIVE_SINGLE_ADDRESS = Pattern.compile("^[郎娘兄姐弟妹哥嫂公婆]$");
    private static final Pattern SINGLE_CHAR_KIN_OR_TITLE = Pattern.compile("^[姐哥弟妹叔姨伯婶总董局厅部处科]$");
    private static final Pattern VOCATIVE_SINGLE_FOLLOW = Pattern.compile(
            "^(?:$|[，。？！、：；,.?!:;“”\"「」『』\\s]|啊|呀|呐|呢|吧|您|你|咱|这|那|请|别|快|帮|看|听|说|来|走|坐|有|没|是|在|也|还|不|怎|何|谁)");
    private static final Pattern VOCATIVE_FOLLOW_BOUNDARY = Pattern.compile(
            "^(?:$|[，。？！、：；,.?!:;“”\"「」『』\\s]|是|也|竟|可|何|怎|这|那|莫|岂|对|往|在|要|想|看|听|知|有|无|不|又|还|若|如|此|请|别|休|当|真|既|虽|却|就|便|总)");

    /**
     * fix128：中文小说常把双字名缩成“名 + 哥儿/兄弟/妹妹”来称呼，如李恪→“恪哥儿”。
     * 旧逻辑只认姓+称谓，会把“恪哥儿，丽质……”误判成李恪本人说的。
     */
    static boolean isGivenNameVocative(String quoteText, String candidateRole) {
        if (isEmptyStr(quoteText) || isEmptyStr(candidateRole)) return false;
        String role = stripBookPrefix(candidateRole);
        if (role.length() < 2) return false;
        String t = quoteText.trim();
        while (!t.isEmpty() && "“”\"「」『』".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        if (t.isEmpty()) return false;
        char surname = role.charAt(0);
        String given = role.substring(1);
        if (given.length() == 1) {
            if (t.length() >= 3 && t.charAt(0) == given.charAt(0)) {
                String rest = t.substring(1);
                String[] suffixes = {"哥儿", "姐儿", "兄弟", "妹子", "弟弟", "妹妹", "哥哥", "姐姐", "儿", "弟", "妹", "哥", "姐", "兄", "郎君", "公子", "姑娘", "少爷", "小姐", "大人", "将军", "殿下", "王爷"};
                for (String suf : suffixes) {
                    if (rest.startsWith(suf)) {
                        String after = rest.substring(suf.length());
                        if (after.isEmpty() || "，。？！、：；,.?!:; ".indexOf(after.charAt(0)) >= 0
                                || "呀啊呢吧您你咱这那请别快帮看听说来走坐既若虽因可要就还又怎何谁哪".indexOf(after.charAt(0)) >= 0) return true;
                    }
                }
            }
        } else if (t.length() > given.length() && t.startsWith(given)) {
            String after = t.substring(given.length());
            if (after.isEmpty() || "，。？！、：；,.?!:; ".indexOf(after.charAt(0)) >= 0) return true;
        }
        return false;
    }

    /**
     * fix128：当前 A/B 配对里，若句子只从句首称呼 A、却在句中提到 B 的名字（“恪哥儿既然不想说，丽质……”），
     * 说话人通常是 B 而不是被称呼的 A。返回确定的说话角色，否则 null。
     */
    private static String resolvePairSpeakerFromNameCues(String text) {
        if (isEmptyStr(text) || isEmptyStr(sSpeakerRoleA) || isEmptyStr(sSpeakerRoleB)) return null;
        String a = stripBookPrefix(sSpeakerRoleA);
        String b = stripBookPrefix(sSpeakerRoleB);
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) return null;
        boolean addrA = isSelfAddressedVocative(text, a) || isGivenNameVocative(text, a);
        boolean addrB = isSelfAddressedVocative(text, b) || isGivenNameVocative(text, b);
        // 一句里只称呼 A，说明 A 是被叫的人，说话人是 B；反之亦然。
        if (addrA && !addrB) return b;
        if (addrB && !addrA) return a;
        return null;
    }

    static boolean isSelfAddressedVocative(String quoteText, String candidateRole) {
        if (isEmptyStr(quoteText) || isEmptyStr(candidateRole) || candidateRole.length() < 2) return false;
        // fix149：称谓别名同样算呼语——“村掌，请问…”里的村掌就是秦寿，不能把秦寿当说话人。
        for (String variant : roleVocativeAliases(candidateRole)) {
            if (isSelfAddressedVocativeCore(quoteText, variant)) return true;
        }
        if (isSelfAddressedVocativeCore(quoteText, candidateRole)) return true;
        // fix151：通用多音字呼语（“掌孙冲，…”/“神奇村掌，…”）——只做保守替换，复用同一套呼语规则。
        PinyinTable table = HostPinyinBridge.load(null);
        if (!table.isEmpty()) {
            for (String variant : roleVocativeAliases(candidateRole)) {
                if (phoneticVocativeMatch(quoteText, variant, table)) return true;
            }
        }
        return false;
    }

    private static boolean phoneticVocativeMatch(String quoteText, String roleVariant, PinyinTable table) {
        if (isEmptyStr(quoteText) || isEmptyStr(roleVariant) || roleVariant.length() < 2) return false;
        String t = quoteText.trim();
        while (!t.isEmpty() && (t.charAt(0) == '“' || t.charAt(0) == '"'
                || t.charAt(0) == '「' || t.charAt(0) == '『')) {
            t = t.substring(1).trim();
        }
        int len = roleVariant.length();
        if (t.length() < len) return false;
        for (int start = 0; start + len <= t.length(); start++) {
            String window = t.substring(start, start + len);
            if (window.equals(roleVariant)) continue;
            if (!table.variantEquivalent(roleVariant, window)) continue;
            String replaced = t.substring(0, start) + roleVariant + t.substring(start + len);
            if (isSelfAddressedVocativeCore(replaced, roleVariant)) return true;
        }
        return false;
    }

    private static boolean isSelfAddressedVocativeCore(String quoteText, String candidateRole) {
        if (isEmptyStr(quoteText) || isEmptyStr(candidateRole) || candidateRole.length() < 2) return false;
        String t = quoteText.trim();
        while (!t.isEmpty() && (t.charAt(0) == '“' || t.charAt(0) == '"' || t.charAt(0) == '「' || t.charAt(0) == '『')) {
            t = t.substring(1).trim();
        }
        // fix141：句中呼唤同样不是说话人（“没神么，薛高，人全撤了”里薛高是被吩咐的对象）
        int search = 0;
        while (true) {
            int pos = t.indexOf(candidateRole, search);
            if (pos < 0) break;
            if (pos > 0) {
                char prev = t.charAt(pos - 1);
                int end = pos + candidateRole.length();
                char next = end < t.length() ? t.charAt(end) : '。';
                boolean prevBreak = "，,。！？!?…；;：:、".indexOf(prev) >= 0;
                boolean nextBreak = "，,。！？!?…；;：:、".indexOf(next) >= 0;
                if (prevBreak && nextBreak) return true;
            }
            search = pos + candidateRole.length();
        }
        int headLen = Math.min(t.length(), 10);
        if (headLen < 2) return false;
        String head = t.substring(0, headLen);
        if (head.startsWith(candidateRole)) return true;
        if (isGivenNameVocative(t, candidateRole)) return true;
        char surname = candidateRole.charAt(0);
        Matcher vm = VOCATIVE_TITLES.matcher(head);
        if (vm.find() && vm.start() == 1 && head.charAt(0) == surname) {
            return true;
        }
        if (head.charAt(0) == surname) {
            if (head.length() >= 2 && VOCATIVE_SINGLE_CHAR_SUFFIX.matcher(head.substring(1, 2)).matches()
                    && VOCATIVE_SINGLE_FOLLOW.matcher(head.substring(2)).find()) {
                return true;
            }
            if (head.length() >= 3 && VOCATIVE_SINGLE_ADDRESS.matcher(head.substring(1, 2)).matches()
                    && VOCATIVE_SINGLE_FOLLOW.matcher(head.substring(2)).find()) {
                return true;
            }
            for (int len = 3; len >= 2; len--) {
                if (head.length() >= 1 + len) {
                    String titlePart = head.substring(1, 1 + len);
                    if (VOCATIVE_ROOT_SUFFIX.matcher(titlePart).matches()) {
                        String rest = head.substring(1 + len);
                        if (VOCATIVE_FOLLOW_BOUNDARY.matcher(rest).find()) {
                            return true;
                        }
                    }
                }
            }
        }
        // fix142：句中任意位置的「姓+称谓」呼语，如“嗯哼~秦爱卿，烟花朕看了”里的“秦爱卿”是秦寿，
        // 说话人反而是李世民。此前只检查句首 10 字且要求句首就是姓氏，遇到“嗯哼~”“哎呀，”前缀就漏了。
        if (containsSurnameTitleVocative(t, candidateRole)) return true;
        return false;
    }

    /**
     * fix144：从已确认说话人的台词里学习亲属称谓的言说者。
     * 只记录“高置信归属”的分支（自称/自报名字/旁白引导/显式音色/高置信 AI），
     * 避免把错误归属继续扩散。
     */
    static void noteKinshipSpeakerHint(String quoteText, String role, String voice) {
        KinshipVocativeMemory.note(quoteText, role, voice);
    }

    /** 短句里出现可回指的亲属称呼时，返回此前学会的说话人角色；无记录/非呼唤/长者自称句返回 null。 */
    static String resolveKinshipVocativeRole(String quoteText) {
        return KinshipVocativeMemory.roleFor(quoteText);
    }

    private static String resolveKinshipVocativeVoice(Context ctx, String book, String segText, String role) {
        String voice = KinshipVocativeMemory.voiceFor(segText);
        if (isEmptyStr(voice)) voice = resolveMappedVoiceForRole(ctx, role);
        if (isEmptyStr(voice)) voice = resolveRoleVoiceFromCache(ctx, book, role);
        return voice;
    }

    private static boolean containsSurnameTitleVocative(String t, String candidateRole) {
        if (isEmptyStr(t) || isEmptyStr(candidateRole)) return false;
        String role = stripBookPrefix(candidateRole);
        if (role.length() < 2) return false;
        char surname = role.charAt(0);
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) != surname) continue;
            if (i > 0) {
                char prev = t.charAt(i - 1);
                if (isHanChar(prev) && "，,。！？!?…；;：:、~～".indexOf(prev) < 0) continue;
            }
            if (t.startsWith(role, i)) continue;
            int after = i + 1;
            if (after >= t.length()) continue;
            String rest = t.substring(after, Math.min(t.length(), after + 10));
            if (!rest.isEmpty() && VOCATIVE_SINGLE_ADDRESS.matcher(rest.substring(0, 1)).matches()) {
                String addrTail = rest.substring(1);
                if (addrTail.isEmpty() || VOCATIVE_FOLLOW_BOUNDARY.matcher(addrTail).find()) return true;
            }
            Matcher tm = VOCATIVE_TITLES.matcher(rest);
            if (tm.find() && tm.start() == 0) {
                String tail = rest.substring(tm.end());
                if (tail.isEmpty() || VOCATIVE_FOLLOW_BOUNDARY.matcher(tail).find()) return true;
            }
            for (int len = 2; len >= 1; len--) {
                if (rest.length() <= len) continue;
                String title = rest.substring(0, len);
                if (!VOCATIVE_ROOT_SUFFIX.matcher(title).matches()) continue;
                String tail = rest.substring(len);
                if (tail.isEmpty() || VOCATIVE_FOLLOW_BOUNDARY.matcher(tail).find()) return true;
            }
        }
        return false;
    }

    // 泛指路人/龙套标签，仅保留在内存临时池，不自动落库污染长期角色表
    private static final Pattern GENERIC_PASSERBY_ROLE = Pattern.compile(
            "^(?:(?:刀)?疤脸|独眼|胖|瘦|高|矮|黑|白|老|小|年轻|中年|青年|少年|女|男)?(?:汉子|男子|女子|青年|少年|少女|老汉|老者|老头|老妇|老婆子|妇人|女孩|男孩|小孩|孩子|丫鬟|婢女|侍卫|护卫|兵士|士兵|军汉|将领|太监|宫女|女宫|内侍|小厮|仆人|奴才|家丁|下人|店小二|小二|伙计|掌柜|船夫|车夫|樵夫|渔夫|乞丐|路人|众人|旁人|行人|百姓|村民|乡民|商贩|客商|食客|宾客|道士|和尚|僧人|尼姑|捕快|衙役|差役|狱卒|官差|密探|探子|刺客|杀手|贼人|强盗|山贼|土匪|保安|司机|驾驶员|服务员|侍应|收银员|外卖员|快递员|前台|客服|清洁工|保洁|宿管|门卫|医生|护士|护工|警员|警察|交警|民警|消防员|记者|主播|摄影师|游客|乘客|顾客|客人|病人|患者|家属|围观群众|群众|大爷|大妈|大姐|大哥|阿姨|大叔|白领|职员|员工|工人|师傅|同学|室友|警卫|哨兵|通讯兵|斥候|弟子|门人|喽啰|杂役|小妖)(?:[甲乙丙丁戊己庚辛一二三四五六七八九十\\d])?$");

    // fix135：高频通用称谓（老道/小道姑/年轻村民…）不是描述词，应允许参与归因，不能被“库外角色”一刀切弃权
    private static final Pattern COMMON_ROLE_TITLE = Pattern.compile(
            "^(?:(?:老|小|年轻|中年|青年|少年)?(?:道|道士|道姑|道童|和尚|僧人|尼姑|村民|乡民|掌柜|伙计)"
                    + "|(?:老|小|年轻|中年|青年|少年)(?:妇人|女子|男子|汉子|姑娘|公子|小姐|婆子|老汉|老者|丫鬟|侍卫|家丁|仆人))$");

    // fix102：库外名字进配音色池前的唯一闸门。
    // 真机里出现过「程妖精单手」「车夫眼看慌」「王八羔子」这类从句/状态描述/骂名被当角色去配了音色
    // （程咬金配成少年女声、车夫配成女声）。这里规定：不在角色库、也不是可信称谓的名字一律弃权。
    private static final Pattern SURNAME_TITLE_ROLE = Pattern.compile(
            "^[\u4e00-\u9fa5]{1,2}(?:大娘|大婶|大叔|大爷|大妈|老爹|老娘|老汉|老者|掌柜|员外|老板|夫人|公子|小姐|姑娘"
                    + "|大人|将军|师父|师傅|大哥|大姐|嫂子|婶子|婆婆|爷爷|奶奶|家的|掌柜的|大爷|老汉)$");

    /** 无角色库（未导入人物表的书）时保持旧行为，不拦。 */
    private static boolean hasRoleLibrary() {
        return sSortedRoleNames != null && !sSortedRoleNames.isEmpty();
    }

    /** fix140：从旁白里统计出的高频人名（如未导入角色库的“李漱”），用于旁白主语归因与 AI 候选池。 */
    private static final Map<String, Integer> sDiscoveredRoleCounts = new ConcurrentHashMap<>();
    private static final Set<String> sDiscoveredRoleNames = new LinkedHashSet<>();

    /** fix140：行政/地点类后缀的名字（“长乐乡”“长安城”）不是说话人，不能进临时池或交替对。 */
    private static boolean isLikelyPlaceName(String n) {
        if (isEmptyStr(n)) return false;
        String s = n.trim();
        if (s.length() < 3) return false;
        char last = s.charAt(s.length() - 1);
        return "乡镇村县郡州府城关寨堡集庄".indexOf(last) >= 0;
    }

    /** 名字本身是否可信：在角色库里、能解析成别名主角色、已在临时池、或是称谓/过场角色。 */
    static boolean isTrustedRoleName(Context ctx, String name) {
        if (isEmptyStr(name)) return false;
        String n = name.trim();
        if (n.length() < 2 || n.length() > 6) return false;
        if (isLikelyPlaceName(n)) return false;
        if (sDiscoveredRoleNames.contains(n)) return true;
        if (sSortedRoleNames.contains(n)) return true;
        if (!isEmptyStr(resolveAliasToMainRole(ctx, n))) return true;
        if (KINSHIP_ANONYMOUS.matcher(n).matches()) return true;
        if (ChineseSpeechCue.isAnonymousTitle(n)) return true;
        if (GENERIC_PASSERBY_ROLE.matcher(n).matches()) return true;
        if (COMMON_ROLE_TITLE.matcher(n).matches()) return true;
        if (SURNAME_TITLE_ROLE.matcher(n).matches()) return true;
        return false;
    }

    /**
     * fix102：把归属候选收敛成「可配音色的可信角色」。
     * - 无角色库：原样返回（不改变旧书行为）；
     * - 可信：原样返回；
     * - 长尾巴：取最长的可信前缀（「车夫眼看慌」→「车夫」，「程咬金单手」→「程咬金」）；
     * - 其余：返回 null（调用方弃权，不再进临时池/绑音色）。
     */
    static String resolveTrustedRoleForVoice(Context ctx, String role) {
        if (isEmptyStr(role)) return null;
        String pure = stripBookPrefix(role.trim());
        if (isEmptyStr(pure)) return null;
        if (!hasRoleLibrary()) return pure;
        if (isTrustedRoleName(ctx, pure)) return pure;
        for (int len = pure.length() - 1; len >= 2; len--) {
            if (pure.length() - len > 3) break;
            String prefix = pure.substring(0, len);
            if (isTrustedRoleName(ctx, prefix)) return prefix;
        }
        return null;
    }

    static String resolveTrustedRoleForVoiceForTest(String role) {
        return resolveTrustedRoleForVoice(null, role);
    }

    static String guessTransientSpeakerNameForTest(String before, String after) {
        return guessTransientSpeakerName(before, after);
    }

    static String resolveSingleSpeakerFromContextForTest(String before, String after) {
        return resolveSingleSpeakerFromContext(before, after);
    }

    static String resolveElderRoleFromContextForTest(String prev, String next) {
        return resolveElderRoleFromContext(null, prev, next);
    }

    static void bindRoleVoiceForTest(String role, String voice) {
        if (isEmptyStr(role) || isEmptyStr(voice)) return;
        sRoleVoiceTestOverrides.put(stripBookPrefix(role.trim()), voice.trim());
    }

    static void setRoleLibraryForTest(java.util.Collection<String> names) {
        if (names == null) sRoleVoiceTestOverrides.clear();
        java.util.List<String> sorted = new java.util.ArrayList<>();
        if (names != null) {
            for (String n : names) {
                if (isEmptyStr(n)) continue;
                String pure = stripBookPrefix(n.trim());
                if (!isEmptyStr(pure) && !sorted.contains(pure)) sorted.add(pure);
            }
        }
        Collections.sort(sorted, (a, b) -> Integer.compare(b.length(), a.length()));
        sSortedRoleNames = sorted;
        // fix158：测试注入角色库后冻结当前 2s 语音对缓存窗口，避免首次 enhanceSegments
        // 触发 ensureVoicePairCache 用真实宿主空表覆盖测试角色库；2s 后仍恢复正常刷新。
        sCachedActiveBook = "";
        sVoicePairLoadMs = System.currentTimeMillis();
    }

    private static final Pattern ELDER_TITLE = Pattern.compile("(?:老[者头翁妇妪人太婆汉爷道]|爷爷|奶奶|婆婆|祖|翁|叟|太后|老太|公公|老爷子)");
    private static final Pattern CHILD_TITLE = Pattern.compile("(?:幼童|孩童|小童|童子|男童|女童|娃娃|小宝|萌宝|奶娃|小孩)");
    private static final Pattern YOUTH_TITLE = Pattern.compile("(?:少年|少女|孩|童|小姑娘|丫头|小子|小[男女]|公主|幼|娃|徒弟|道童|小厮)");
    private static final Pattern MIDDLE_TITLE = Pattern.compile("(?:大叔|大婶|大妈|阿姨|掌柜|员外|老板|夫人|太太|妈|爸|父|母|叔|伯|婶|姨|中年|师父|师傅)");

    private static final Object SEGMENT_FIELDS_LOCK = new Object();

    static final class SegmentFields {
        final Field dialogue;
        final Field ignoreExplicit;
        final Field text;
        final Field explicitSpeaker;
        final Field hostRoleTag;

        SegmentFields(Class<?> type) throws NoSuchFieldException {
            dialogue = type.getField("b");
            ignoreExplicit = type.getField("c");
            text = type.getField("d");
            explicitSpeaker = type.getField("e");
            hostRoleTag = optionalPublicField(type, "f");
            dialogue.setAccessible(true);
            ignoreExplicit.setAccessible(true);
            text.setAccessible(true);
            explicitSpeaker.setAccessible(true);
            if (hostRoleTag != null) hostRoleTag.setAccessible(true);
        }
    }

    private static volatile Class<?> sSegmentFieldsClass;
    private static volatile SegmentFields sSegmentFields;

    static SegmentFields getSegmentFields(Class<?> type) {
        if (type == null) return null;
        SegmentFields cached = sSegmentFields;
        if (cached != null && sSegmentFieldsClass == type) return cached;
        synchronized (SEGMENT_FIELDS_LOCK) {
            cached = sSegmentFields;
            if (cached != null && sSegmentFieldsClass == type) return cached;
            try {
                SegmentFields loaded = new SegmentFields(type);
                sSegmentFieldsClass = type;
                sSegmentFields = loaded;
                return loaded;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static Field optionalPublicField(Class<?> type, String name) {
        try {
            return type.getField(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static volatile Map<String, String> sVoicePairByPureName = new HashMap<>();
    private static volatile List<String> sSortedRoleNames = new ArrayList<>();
    private static volatile Map<String, RolePatterns> sRolePatterns = new HashMap<>();
    private static volatile long sVoicePairLoadMs = 0L;

    private DialogueContextTracker() {}

    private static boolean isEmptyStr(String s) { return s == null || s.isEmpty(); }

    public static void invalidateVoicePairCache() {
        sVoicePairLoadMs = 0L;
    }

    public static synchronized void onBookChanged() {
        sVoicePairLoadMs = 0L;
        TRANSIENT_ROLE_VOICES.clear();
        TRANSIENT_ROLE_COUNTS.clear();
        TRANSIENT_ROLE_GENDERS.clear();
        TRANSIENT_ROLE_CONFIDENCE.clear();
        TRANSIENT_GENDER_SCORE.clear();
        sLastNarrationText = null;
        sRecentParagraphs.clear();
        resetSceneAlternation();
    }

    /** 只清跨句交替，不动本批 hint，也不拆掉已经猜定的临时音色。 */
    private static void resetSceneAlternation() {
        sSpeakerRoleA = null;
        sSpeakerRoleB = null;
        sSpeakerA = null;
        sSpeakerB = null;
        sSceneSpeakerWindow.clear();
        sLastRoleByVoice.clear();
        sVoiceTurns.clear();
        sLastPairSpeaker = null;
        sPairInterruptedByThird = false;
        sLastDialogueSpeaker = null;
        sLastDialogueRole = null;
        sQuoteCarrySpeaker = null;
        sQuoteCarryRole = null;
        sUnclosedGenericDialogue = false;
        RECENT_SPEAKERS.clear();
    }

    /** 切章时仅重置局部对话交替与旁白衔接，保留已分配的临时角色音色以防同书角色反复变声。 */
    private static void onChapterBreak() {
        resetSceneAlternation();
        sLastNarrationText = null;
        sRecentParagraphs.clear();
        // 亲属匿名称谓按章隔离，换章重绑，避免跨章不同家庭成员串音
        java.util.Iterator<String> it = TRANSIENT_ROLE_VOICES.keySet().iterator();
        while (it.hasNext()) {
            String k = it.next();
            if (KINSHIP_ANONYMOUS.matcher(k).matches() || ChineseSpeechCue.isAnonymousTitle(k)) {
                it.remove();
                TRANSIENT_ROLE_COUNTS.remove(k);
                TRANSIENT_ROLE_GENDERS.remove(k);
                TRANSIENT_ROLE_CONFIDENCE.remove(k);
                TRANSIENT_GENDER_SCORE.remove(k);
            }
        }
    }

    private static String stripAdverbTail(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        boolean changed = true;
        while (changed && !s.isEmpty()) {
            changed = false;
            String sc = STATE_TAIL_CLAUSE.matcher(s).replaceFirst("");
            if (!sc.equals(s)) {
                String sc2 = STATE_TAIL_CLAUSE.matcher(sc).replaceFirst("");
                if (!sc2.isEmpty()) sc = sc2;
            }
            if (sc.length() >= 2 && !sc.equals(s)) { s = sc; continue; }
            Matcher phrase = ADVERB_TAIL_PHRASE.matcher(s);
            if (phrase.find()) {
                s = s.substring(0, phrase.start());
                changed = true;
                continue;
            }
            if (s.length() >= 3 && ADVERB_TAIL_CHARS.indexOf(s.charAt(s.length() - 1)) >= 0) {
                char last = s.charAt(s.length() - 1);
                // 叠字人名不能当成副词尾巴剥掉
                if (last != s.charAt(s.length() - 2)) {
                    s = s.substring(0, s.length() - 1);
                    changed = true;
                }
            }
        }
        return s;
    }

    private static String sLastDialogueText = null;

    private static final Pattern DEFERENTIAL_REPLY_PATTERN = Pattern.compile(
            "^(?:是|遵命|诺|明白|知道了|好的|多谢|谢过|参见|拜见|弟子遵命|谨遵|小的明白|属下明白)(?:[！!，,。\\s]*)(?:师父|师傅|师兄|师姐|师叔|师伯|师祖|宗主|掌门|大人|殿下|陛下|王爷|将军|老爷|夫人|小姐|公子|前辈|长老)?[！!。.]*$"
    );

    public static boolean isDeferentialReply(String text) {
        if (text == null) return false;
        String t = text.replace('“', ' ').replace('”', ' ').replace('"', ' ')
                .replace('「', ' ').replace('」', ' ').replace('『', ' ').replace('』', ' ').trim();
        return !t.isEmpty() && t.length() <= 16 && DEFERENTIAL_REPLY_PATTERN.matcher(t).matches();
    }

    private static boolean isValidHostRoleLabel(String hostRoleTag) {
        if (isAbstractHostRole(hostRoleTag)) return false;
        return BackgroundRoleAnalyzer.isValidRoleName(hostRoleTag.trim());
    }

    /**
     * 从上一句对白里找"被称呼的人"（"娘，…" / "寿儿！…"）。
     *
     * <p>只在句首 12 字内、且称呼后面紧跟停顿标点时才成立，避免把句子中间的提及当称呼。
     * 另外补一条自称例外："大叔我在这经营了…""秦寿我也算个人物"——这类句子里的名字就是说话人本人，
     * 属于强正向线索，直接返回。
     */
    private static String resolveAddressedRoleFromText(String prevDialogueText, String excludeRole) {
        if (isEmptyStr(prevDialogueText) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return null;
        String text = prevDialogueText.trim();
        while (!text.isEmpty() && "“”\"「」『』".indexOf(text.charAt(0)) >= 0) {
            text = text.substring(1);
        }
        String best = null;
        int bestPos = Integer.MAX_VALUE;
        for (String role : sSortedRoleNames) {
            if (role == null || role.length() < 2) continue;
            if (excludeRole != null && role.equals(excludeRole)) continue;
            int p = earliestAddressPos(text, role);
            if (p >= 0 && p < bestPos) {
                bestPos = p;
                best = role;
            }
            // fix149：称谓别名呼语（“村掌，请问…”）同样能确定被称呼者。
            if (p < 0) {
                for (String variant : roleVocativeAliases(role)) {
                    if (variant.equals(role) || variant.length() < 2) continue;
                    int vp = earliestAddressPos(text, variant);
                    if (vp >= 0 && vp < bestPos) {
                        bestPos = vp;
                        best = role;
                    }
                }
            }
            // 自称例外：名字后面紧跟 我/咱/俺/本人 → 说话人就是这个人
            if (p < 0 && text.startsWith(role) && text.length() > role.length()) {
                char c = text.charAt(role.length());
                if ("我咱俺本".indexOf(c) >= 0) return role;
            }
        }
        return bestPos <= 12 ? best : null;
    }

    private static int earliestAddressPos(String text, String role) {
        int best = -1;
        char[] puncs = {'，', ',', '：', ':', '！', '!'};
        for (char p : puncs) {
            int i = text.indexOf(role + p);
            if (i >= 0 && (best < 0 || i < best)) best = i;
        }
        return best;
    }

    /**
     * 翻页/手动切段触发停播时调用：保留当前对话上下文，仅给未闭合引号承接音色记录短 TTL 起点。
     */
    public static synchronized void onPlaybackStopped() {
        if (sQuoteCarrySpeaker != null && sQuoteCarryStopMs == 0L) {
            sQuoteCarryStopMs = System.currentTimeMillis();
        }
    }

    /** fix173：通用换场提示词，不绑定具体书名/人物。 */
    private static final Pattern NEW_SCENE_CUE = Pattern.compile(
            "(次日|翌日|第二天|片刻后|与此同时|另一边|来到|走进|走出|回到|离开|抵达|前往|城外|府外|宫中|殿内|院中|门口|长街|大厅)");

    /** 是否真的"换场景"：只有超长旁白，或"次日/三天后"这类时间跳跃才清空 A/B 交替对。 */
    private static boolean isSceneBreakNarration(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        if (t.length() >= SCENE_BREAK_HARD_LEN) return true;
        return t.length() >= SCENE_BREAK_NARRATION_LEN && SCENE_TIME_JUMP.matcher(t).find();
    }

    /**
     * fix138：短旁白换场（如“后院炼丹房里，秦寿……袁神棍……”）不会触发长度/时间跳转规则，
     * 上一场景的 A/B 交替对会残留到新场景，把新角色整段套成旧角色（主角被念成贾蓉）。
     * 实质旁白同时点名 >=2 位库内角色且完全不含当前配对成员时，判定旧配对已离场，清掉交替对。
     */
    private static void maybeResetStalePairForNewScene(String narration) {
        if (sSpeakerA == null || sSpeakerB == null) return;
        String roleA = stripBookPrefix(sSpeakerRoleA == null ? "" : sSpeakerRoleA);
        String roleB = stripBookPrefix(sSpeakerRoleB == null ? "" : sSpeakerRoleB);
        if (isEmptyStr(roleA) || isEmptyStr(roleB)) return;
        String t = narration == null ? "" : narration.trim();
        if (t.length() < 12) return;
        java.util.Set<String> mentioned = new java.util.LinkedHashSet<>();
        for (String name : sSortedRoleNames) {
            String pure = stripBookPrefix(name);
            if (!isEmptyStr(pure) && pure.length() >= 2 && t.contains(pure)) mentioned.add(pure);
        }
        java.util.Set<String> newcomers = new java.util.LinkedHashSet<>(mentioned);
        newcomers.remove(roleA);
        newcomers.remove(roleB);
        // fix173：换场按通用评分判定，单条旁白不直接定生死：
        // 两位以上新角色(2) + 句首新主语(2) + 明确地点/时间切换词(1)，总分>=2 才清旧对。
        int score = 0;
        if (newcomers.size() >= 2) score += 2;
        String lead = stripBookPrefix(extractLeadingNarrationSubjectAny(t));
        if (!isEmptyStr(lead) && !lead.equals(roleA) && !lead.equals(roleB) && newcomers.contains(lead)) score += 2;
        if (NEW_SCENE_CUE.matcher(t).find()) score += 1;
        boolean reset = score >= 2;
        if (reset) {
            TtsDiagnostics.recordRoleHitSource("换场清旧配对=" + roleA + "/" + roleB);
            resetSceneAlternation();
        }
    }

    /** 最近 20 句的归属决策，诊断页直接读，出问题不用再靠猜。 */
    private static final java.util.ArrayDeque<String> sRecentDecisions = new java.util.ArrayDeque<>();

    static void noteDecision(String scene, String decision) {
        try {
            String text = scene == null ? "" : scene.trim().replace('\n', ' ');
            if (text.length() > 18) text = text.substring(0, 18) + "…";
            String line = "「" + text + "」→ " + decision;
            synchronized (sRecentDecisions) {
                sRecentDecisions.addFirst(line);
                while (sRecentDecisions.size() > 20) sRecentDecisions.removeLast();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String getRecentDecisions() {
        StringBuilder sb = new StringBuilder();
        synchronized (sRecentDecisions) {
            for (String line : sRecentDecisions) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        }
        return sb.toString();
    }

    /** 最近归属过的句子（含原文、角色、音色），诊断页"纠正"用；最多 20 条。 */
    public static final class RecentSegment {
        public final String text;
        public final String prevText;
        /** 不是 final：手动纠正后要原地刷新，否则"最近 20 句"还显示旧角色，用户会以为没存上。 */
        public volatile String role;
        public volatile String voice;
        public volatile String addressee;
        public final String book;
        public final long at;

        RecentSegment(String text, String prevText, String role, String voice, String book) {
            this(text, prevText, role, voice, book, "");
        }

        RecentSegment(String text, String prevText, String role, String voice, String book, String addressee) {
            this.text = text == null ? "" : text;
            this.prevText = prevText == null ? "" : prevText;
            this.role = role == null ? "" : role;
            this.voice = voice == null ? "" : voice;
            this.addressee = addressee == null ? "" : addressee;
            this.book = book == null ? "" : book;
            this.at = System.currentTimeMillis();
        }

        RecentSegment(RecentSegment other) {
            this.text = other.text;
            this.prevText = other.prevText;
            this.role = other.role;
            this.voice = other.voice;
            this.addressee = other.addressee;
            this.book = other.book;
            this.at = other.at;
        }

        public String label() {
            String t = text.replace('\n', ' ').trim();
            if (t.length() > 16) t = t.substring(0, 16) + "…";
            String r = stripBookPrefix(role);
            if (r.isEmpty()) r = "未归属";
            String stamp;
            try {
                stamp = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                        .format(new java.util.Date(at));
            } catch (Throwable e) {
                stamp = "--:--";
            }
            String out = "[" + stamp + "] 「" + t + "」";
            String a = stripBookPrefix(addressee);
            if (!a.isEmpty() && !a.equals(r)) out += "（对 " + a + "）";
            out += " → " + r;
            return out;
        }
    }

    private static final java.util.ArrayDeque<RecentSegment> sRecentSegments = new java.util.ArrayDeque<>();

    /**
     * 宿主 RuleRule / VoicePair 的角色标签常带书名前缀（「《初唐大地主 精校版》+李德奖」），
     * 直接显示会当成角色名，匹配声音池也会落空。这里统一剥成纯人名。
     */
    private static final Pattern BOOK_PREFIX_PATTERN =
            Pattern.compile("^[《【\\[][^》】\\]]{0,60}[》】\\]]\\s*[+＋]\\s*");
    /** perf177：高频路径预编译引号/空白剥离正则，避免每次朗读分句都重新编译 Pattern。 */
    private static final Pattern QUOTES_WHITESPACE = Pattern.compile("[“”\"「」『』\\s]");
    private static final Pattern SURNAME_MOU = Pattern.compile("([\\u4e00-\\u9fa5])某");

    static String stripQuotesAndWhitespace(String s) {
        return s == null ? "" : QUOTES_WHITESPACE.matcher(s).replaceAll("");
    }

    public static String stripBookPrefix(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.isEmpty()) return "";
        t = BOOK_PREFIX_PATTERN.matcher(t).replaceFirst("");
        int p = Math.max(t.lastIndexOf('+'), t.lastIndexOf('＋'));
        if (p > 0 && p < t.length() - 1) {
            String tail = t.substring(p + 1).trim();
            if (!tail.isEmpty()) t = tail;
        }
        return t.trim();
    }

    /** fix162：群体/复数名词（“蚕农们”“商贾们”“群臣”）不是具体说话人，不能拿来承载第一人称台词。 */
    private static final java.util.Set<String> COLLECTIVE_ROLE_NAMES = new java.util.HashSet<>(java.util.Arrays.asList(
            "众人", "大家", "所有人", "群臣", "百官", "百姓", "民众", "群众", "人群",
            "士兵", "军士", "将士", "侍卫", "护卫", "家丁", "丫鬟", "婆子", "小厮",
            "随从", "手下", "商贾", "蚕农", "村民", "工匠", "路人", "围观者"));

    static boolean isCollectiveRoleName(String role) {
        String pure = stripBookPrefix(role);
        if (isEmptyStr(pure) || pure.length() < 2) return false;
        if (pure.endsWith("们") || pure.endsWith("人群")) return true;
        return COLLECTIVE_ROLE_NAMES.contains(pure);
    }

    static boolean isCollectiveCharacterRoleForTest(String role) {
        return isConcreteCharacterRole(role);
    }

    static boolean isConcreteCharacterRole(String role) {
        String pure = stripBookPrefix(role);
        if (isEmptyStr(pure) || isBarePronoun(pure) || isCollectiveRoleName(pure)) return false;
        return !"旁白".equals(pure) && !"对话".equals(pure) && !"未知".equals(pure)
                && !"不确定".equals(pure) && !"交替对另一人".equals(pure)
                && !"用户指定".equals(pure) && !pure.startsWith("对话(")
                && !"第一人称（我）".equals(pure) && !"第一人称".equals(pure);
    }

    static void rememberSceneRoleForVoice(String role, String voice) {
        if (isEmptyStr(voice) || !isConcreteCharacterRole(role)) return;
        sLastRoleByVoice.put(voice, stripBookPrefix(role));
    }

    static java.util.Set<String> snapshotRecentSceneRoles() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (isConcreteCharacterRole(sQuoteCarryRole)) {
            out.add(stripBookPrefix(sQuoteCarryRole));
        }
        for (String v : RECENT_SPEAKERS) {
            String r = sLastRoleByVoice.get(v);
            if (isConcreteCharacterRole(r)) out.add(r);
        }
        return out;
    }

    /** fix142：记住最近一段文本（跨调用，旁白与对白都记），用于拼滑窗上下文。 */
    private static void rememberRecentParagraph(String text) {
        if (isEmptyStr(text)) return;
        String t = text.trim();
        if (t.isEmpty()) return;
        String last = sRecentParagraphs.peekLast();
        if (last != null && last.equals(t)) return;
        sRecentParagraphs.addLast(t);
        while (sRecentParagraphs.size() > RECENT_PARAGRAPH_KEEP) sRecentParagraphs.pollFirst();
    }

    static void clearRecentParagraphsForTest() {
        sRecentParagraphs.clear();
    }

    static void rememberRecentParagraphForTest(String text) {
        rememberRecentParagraph(text);
    }

    static List<String> snapshotRecentParagraphsForTest() {
        return new ArrayList<>(sRecentParagraphs);
    }

    /**
     * fix142：把“最近若干段 + 本批 segments”拼成滑窗窗口，从尾部（当前段）向前装，
     * 保证当前对白一定在窗口里且总字数不超过滑窗预算。
     */
    private static List<String> buildSwWindowWithCurrent(List<?> segments) {
        List<String> cur = new ArrayList<>();
        int curChars = 0;
        for (int i = 0; i < segments.size(); i++) {
            String t = getSegText(segments, i);
            if (t.isEmpty()) continue;
            cur.add(t);
            curChars += t.length();
        }
        int budget = Math.max(0, SW_WINDOW_CHAR_BUDGET - curChars);
        List<String> hist = new ArrayList<>(sRecentParagraphs);
        List<String> head = new ArrayList<>();
        int acc = 0;
        int maxHist = Math.max(0, 30 - cur.size());
        for (int i = hist.size() - 1; i >= 0 && head.size() < maxHist; i--) {
            String h = hist.get(i);
            if (h == null || h.trim().isEmpty()) continue;
            h = h.trim();
            if (acc + h.length() > budget) break;
            head.add(0, h);
            acc += h.length();
        }
        List<String> out = new ArrayList<>(head.size() + cur.size());
        out.addAll(head);
        out.addAll(cur);
        return out;
    }

    /**
     * fix142：最近若干段旁白/对白里提到过的角色（新→旧）。用于“朕/妾身/本王”这类
     * 只有性别线索的自称：当双人交替对里的同性候选正好是被称呼对象时，改从近期文本里找。
     */
    static List<String> snapshotRecentMentionedRoles(int maxParas) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (maxParas <= 0 || sRecentParagraphs.isEmpty()) return new ArrayList<>();
        List<String> hist = new ArrayList<>(sRecentParagraphs);
        int seen = 0;
        for (int i = hist.size() - 1; i >= 0 && seen < maxParas; i--, seen++) {
            String t = hist.get(i);
            if (isEmptyStr(t)) continue;
            for (String role : sSortedRoleNames) {
                if (isEmptyStr(role)) continue;
                String pure = stripBookPrefix(role);
                if (pure.length() < 2) continue;
                if (t.contains(pure)) out.add(pure);
            }
        }
        return new ArrayList<>(out);
    }

    static boolean isRoleInCurrentPair(String role) {
        if (isEmptyStr(role)) return false;
        String pure = stripBookPrefix(role);
        return (!isEmptyStr(sSpeakerRoleA) && pure.equals(stripBookPrefix(sSpeakerRoleA)))
                || (!isEmptyStr(sSpeakerRoleB) && pure.equals(stripBookPrefix(sSpeakerRoleB)));
    }

    static boolean isRoleMentionedInRecentHistory(String role) {
        if (isEmptyStr(role) || sRecentParagraphs.isEmpty()) return false;
        String pure = stripBookPrefix(role);
        if (pure.length() < 2) return false;
        for (String t : sRecentParagraphs) {
            if (t != null && t.contains(pure)) return true;
        }
        return false;
    }

    /**
     * fix142：AI 滑窗结果信任闸门。滑窗模型之前只拿到孤立一句，常把远景角色（韦贵妃/房遗玉/魏玉）
     * 猜成说话人；现在要求结果必须“落地”在当前句/前后文/当前双人交替对/最近若干段里，
     * 否则放弃，改走本地规则。
     */
    static boolean isAiSpeakerGrounded(String role, String prevText, String segText, String nextText) {
        if (isEmptyStr(role)) return false;
        String pure = stripBookPrefix(role);
        if (pure.isEmpty()) return false;
        String a = sSpeakerRoleA == null ? "" : stripBookPrefix(sSpeakerRoleA);
        String b = sSpeakerRoleB == null ? "" : stripBookPrefix(sSpeakerRoleB);
        if (pure.equals(a) || pure.equals(b)) return true;
        if (!isEmptyStr(prevText) && prevText.contains(pure)) return true;
        if (!isEmptyStr(segText) && segText.contains(pure)) return true;
        if (!isEmptyStr(nextText) && nextText.contains(pure)) return true;
        return isRoleMentionedInRecentHistory(pure);
    }

    static void clearSceneRoleCacheForTest() {
        sLastRoleByVoice.clear();
    }

    static String getSceneRoleForVoiceForTest(String voice) {
        return isEmptyStr(voice) ? null : sLastRoleByVoice.get(voice);
    }

    static void noteSegment(String text, String prevText, String role, String voice, String book) {
        if (text == null || text.trim().isEmpty()) return;
        String b = book == null ? "" : book.trim();
        String pureRole = stripBookPrefix(role);
        String speaker = isEmptyStr(pureRole) ? "" : pureRole;
        boolean narrative = speaker.isEmpty() || "旁白".equals(speaker) || "未知".equals(speaker)
                || "未归属".equals(speaker) || "不确定".equals(speaker) || "对话".equals(speaker);
        String addressee = "";
        if (!narrative) {
            addressee = DialogueSceneMemory.consumePinnedAddressee(b, text);
            if (isEmptyStr(addressee)) {
                DialogueSceneMemory.Turn last = DialogueSceneMemory.lastTurn(b);
                String prevSpk = last == null ? "" : last.speaker;
                String prevAddr = last == null ? "" : last.addressee;
                addressee = DialogueSceneMemory.resolveAddressee(text, speaker, sSortedRoleNames,
                        prevSpk, prevAddr);
            }
            if (stripBookPrefix(addressee).equals(speaker)) addressee = "";
            DialogueSceneMemory.record(b, text, speaker, addressee, voice, "local", 0.7f);
        }
        synchronized (sRecentSegments) {
            // 换书/换章时先清空，避免"最近 20 句"里混着上一本书的残留
            if (!sRecentSegments.isEmpty()) {
                String headBook = sRecentSegments.peekFirst().book;
                if (!headBook.isEmpty() && !b.isEmpty() && !headBook.equals(b)) {
                    sRecentSegments.clear();
                }
            }
            sRecentSegments.addFirst(new RecentSegment(text, prevText, role, voice, book, addressee));
            while (sRecentSegments.size() > 20) sRecentSegments.removeLast();
        }
    }

    /**
     * 真正送播（或交给宿主播）之前记一笔，保证「最近 20 句」等于刚念过的句子。
     * 全离线段落不走 executePlans，之前只靠归属分支顺手记，所以列表会停在一小时前。
     * 同一句 5 秒内重复调用只记一次，和 noteSegment 并存也不会出现两行一样的。
     */
    public static void notePlayedSegment(String text, String role, String voice, String book) {
        if (text == null || text.trim().isEmpty()) return;
        String t = text.trim();
        String b = book == null ? "" : book.trim();
        synchronized (sRecentSegments) {
            RecentSegment head = sRecentSegments.peekFirst();
            if (head != null && head.text.equals(t) && head.book.equals(b)
                    && System.currentTimeMillis() - head.at < 5000L) {
                return;
            }
        }
        noteSegment(t, "", stripBookPrefix(role), voice, book);
    }

    /**
     * 手动纠正后原地刷新环形缓冲里的角色。
     * 按对象身份优先；列表被重新取过、对象已不是同一实例时，按「书 + 原文 + 上文」兜底匹配。
     * 注意：这里只改回显，不改朗读结果——朗读走 RoleCorrectionStore，本来就是下句生效。
     */
    public static void updateRecentSegmentRole(RecentSegment seg, String role) {
        if (seg == null) return;
        String newRole = role == null ? "" : role;
        synchronized (sRecentSegments) {
            for (RecentSegment item : sRecentSegments) {
                if (item == seg || (item.book.equals(seg.book)
                        && item.text.equals(seg.text) && item.prevText.equals(seg.prevText))) {
                    item.role = newRole;
                }
            }
        }
    }

    /** 角色被纠正后同步音色显示（列表/诊断里用），不影响实际合成链路。 */
    public static void updateRecentSegmentVoice(RecentSegment seg, String voice) {
        if (seg == null) return;
        String v = voice == null ? "" : voice;
        synchronized (sRecentSegments) {
            for (RecentSegment item : sRecentSegments) {
                if (item == seg || (item.book.equals(seg.book)
                        && item.text.equals(seg.text) && item.prevText.equals(seg.prevText))) {
                    item.voice = v;
                }
            }
        }
    }

    public static java.util.List<RecentSegment> getRecentSegments() {
        synchronized (sRecentSegments) {
            return new java.util.ArrayList<>(sRecentSegments);
        }
    }

    /** "想起/提到/说起/问起 X" 里的 X 是被提及者，不是说话人，不能抢话。 */
    private static final String[] MENTION_VERBS = {
            "想起", "想到", "提起", "提到", "说起", "说到", "问起", "念起", "回忆", "记起", "念叨", "听说", "梦见", "得知"
    };

    private static boolean isMentionObject(String text, int nameStart) {
        if (text == null || nameStart <= 0) return false;
        int from = Math.max(0, nameStart - 4);
        String pre = text.substring(from, nameStart);
        for (String v : MENTION_VERBS) {
            if (pre.endsWith(v)) return true;
        }
        return false;
    }

    private static boolean isSubstantiveNarration(String s) {
        if (s == null || s.isEmpty()) return false;
        int meaningful = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || Character.isLetter(c)) {
                meaningful++;
                if (meaningful >= 2) return true;
            }
        }
        return false;
    }

    /** fix120：短应答（“这…”“啊？”“嗯”等）没有足够信息时不应被 AI 滑窗拉到配对外的第三音色。 */
    private static boolean isShortNeutralReply(String segText) {
        if (segText == null) return false;
        int meaningful = 0;
        for (int i = 0; i < segText.length(); i++) {
            char c = segText.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || Character.isLetterOrDigit(c)) {
                meaningful++;
                if (meaningful > 4) return false;
            }
        }
        return meaningful > 0;
    }

    public static synchronized void reset() {
        sQuoteCarryStopMs = 0L;
        sSpeakerA = null;
        sSpeakerB = null;
        sSpeakerRoleA = null;
        sSpeakerRoleB = null;
        sLastPairSpeaker = null;
        sPairInterruptedByThird = false;
        sVoiceTurns.clear();
        sLastDialogueSpeaker = null;
        sLastDialogueRole = null;
        sLastDialogueText = null;
        sQuoteCarrySpeaker = null;
        sQuoteCarryRole = null;
        sUnclosedGenericDialogue = false;
        sLastNarrationText = null;
        sLastTimeMs = 0L;
        sRecentParagraphs.clear();
        RECENT_SPEAKERS.clear();
        sSceneSpeakerWindow.clear();
        sLastRoleByVoice.clear();
        SEG_ROLE_HINTS.clear();
        TRANSIENT_ROLE_VOICES.clear();
        TRANSIENT_ROLE_COUNTS.clear();
        TRANSIENT_ROLE_GENDERS.clear();
        TRANSIENT_ROLE_CONFIDENCE.clear();
        TRANSIENT_GENDER_SCORE.clear();
        sDiscoveredRoleCounts.clear();
        sDiscoveredRoleNames.clear();
        KinshipVocativeMemory.clear();
    }

    private static String formatSpeakerWithRole(String spk) {
        return formatSpeakerWithRole(spk, null);
    }

    private static String formatSpeakerWithRole(String spk, String preferredRole) {
        String disp = formatSpeakerDisplay(spk);
        String role = !isEmptyStr(preferredRole) ? preferredRole : roleNameForVoice(spk);
        if (!isEmptyStr(role) && !disp.contains(role)) {
            return role + "(" + disp + ")";
        }
        return disp;
    }

    /** fix128：诊断摘要优先显示配对槽位角色，避免共用音色时被后写角色顶掉。 */
    private static String roleForSpeakerSummary(String spk) {
        if (isEmptyStr(spk)) return null;
        if (sSpeakerA != null && sSpeakerA.equals(spk) && !isEmptyStr(sSpeakerRoleA)) return sSpeakerRoleA;
        if (sSpeakerB != null && sSpeakerB.equals(spk) && !isEmptyStr(sSpeakerRoleB)) return sSpeakerRoleB;
        return sLastRoleByVoice.get(spk);
    }

    public static synchronized String getTrackerSummary() {
        if (sSpeakerA == null && sSpeakerB == null && RECENT_SPEAKERS.isEmpty()) {
            return "当前无活跃对话记忆（旁白/新场景状态）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前双人交替对: [")
                .append(sSpeakerA != null ? formatSpeakerWithRole(sSpeakerA, sSpeakerRoleA) : "-")
                .append(" ↔ ")
                .append(sSpeakerB != null ? formatSpeakerWithRole(sSpeakerB, sSpeakerRoleB) : "-")
                .append("]");
        if (sLastDialogueSpeaker != null) {
            sb.append(" | 上句说话人: ").append(formatSpeakerWithRole(sLastDialogueSpeaker,
                    roleForSpeakerSummary(sLastDialogueSpeaker)));
        }
        if (!RECENT_SPEAKERS.isEmpty()) {
            sb.append("\n最近活跃角色: ");
            for (int i = 0; i < RECENT_SPEAKERS.size(); i++) {
                if (i > 0) sb.append("、");
                String spkV = RECENT_SPEAKERS.get(i);
                sb.append(formatSpeakerWithRole(spkV, roleForSpeakerSummary(spkV)));
            }
        }
        return sb.toString();
    }

    public static synchronized String getSegmentRoleHint(Object seg) {
        return seg != null ? SEG_ROLE_HINTS.get(seg) : null;
    }

    /** 测试用：直接给某段落写入角色提示，模拟主循环已确认的块内证据。 */
    static synchronized void setSegmentRoleHintForTest(Object seg, String role) {
        if (seg == null) return;
        if (role == null || role.isEmpty()) SEG_ROLE_HINTS.remove(seg);
        else SEG_ROLE_HINTS.put(seg, role);
    }

    private static String formatSpeakerDisplay(String spkIdOrName) {
        if (isEmptyStr(spkIdOrName)) return "-";
        try {
            Class<?> qb = Class.forName("Q6.b");
            Object spk = qb.getMethod("b", String.class).invoke(null, spkIdOrName);
            if (spk != null) {
                Object nameVal = spk.getClass().getField("name").get(spk);
                if (nameVal instanceof String && !isEmptyStr((String) nameVal)) {
                    return (String) nameVal;
                }
            }
        } catch (Throwable ignored) {}
        return spkIdOrName;
    }

    public static boolean isChapterBreak(String text) {
        if (text == null) return false;
        String t = text.trim();
        return !t.isEmpty() && t.length() <= 45 && CHAPTER_BREAK.matcher(t).matches();
    }

    public static boolean isInnerThoughtCue(String prevText) {
        if (prevText == null) return false;
        String t = prevText.trim();
        if (t.isEmpty()) return false;
        String tail = t.length() > 24 ? t.substring(t.length() - 24) : t;
        return THOUGHT_CUE.matcher(tail).matches();
    }

    private static final Pattern EXTRACT_PREV_SPEAKER = Pattern.compile(
            "(?:^|[，。！？；：\\s])([\\u4e00-\\u9fa5]{2,6}?)"
                    + "(?:(?:轻声|低声|大声|冷声|沉声|笑着|冷笑|淡淡|缓缓|退让|无奈|犹豫|迟疑|勉强|微"
                    + "|撇嘴|抿嘴|摇摇头|摇头|点点头|点头|皱眉|挑眉|咧嘴|笑了一声|叹了口气|叹气|转身|低头|抬头|拱手|抱拳))*?"
                    + "(?:说道|问道|笑问道|笑道|答道|回道|喊道|叫道|喝道|叹道|质问道|追问道|解释道|补充道|提醒道|感叹道|惊呼道|怒吼道|喃喃道|道|说|问|喊|叫|叹)[：:，,]?$"
    );

    public static String extractSpeakerNameFromPrev(String prevText) {
        if (prevText == null) return null;
        String t = prevText.trim();
        if (t.isEmpty()) return null;
        Matcher m = EXTRACT_PREV_SPEAKER.matcher(t);
        if (m.find()) {
            String cand = stripAdverbTail(m.group(1));
            cand = LEADING_JUNK.matcher(cand).replaceFirst("");
            String cleaned = BackgroundRoleAnalyzer.cleanAndNormalizeRoleName(cand, sSortedRoleNames);
            if (cleaned != null) {
                return cleaned;
            }
        }
        return null;
    }

    static void mergeRoleEntryWithManualPrecedence(Map<String, String> map,
                                                   Map<String, Boolean> isManualMap,
                                                   Set<String> pureNames,
                                                   String rawPerson,
                                                   String voice,
                                                   boolean isManual) {
        if (map == null || isManualMap == null || pureNames == null
                || rawPerson == null || rawPerson.isEmpty() || voice == null || voice.isEmpty()) return;
        String p = rawPerson.trim();
        String v = voice.trim();
        map.put(p, v);
        int plus = p.indexOf('+');
        String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p;
        if (pure.length() >= 2) {
            pureNames.add(pure);
            boolean hadManual = Boolean.TRUE.equals(isManualMap.get(pure));
            if (isManual || !hadManual) {
                map.put(pure, v);
                if (isManual) isManualMap.put(pure, Boolean.TRUE);
            }
        }
    }

    private static boolean isRegexLikeRole(String name) {
        return name != null && (name.contains("*") || name.contains("|") || name.contains("[") || name.contains("("));
    }

    private static String findLikelyRoleNameInObject(Object obj, String excludeVoice) {
        if (obj == null) return null;
        for (Field f : obj.getClass().getDeclaredFields()) {
            try {
                if (f.getType() != String.class) continue;
                f.setAccessible(true);
                String val = (String) f.get(obj);
                if (val == null) continue;
                String t = val.trim();
                if (t.length() < 2 || t.length() > 6 || t.equals(excludeVoice)) continue;
                if (isAbstractHostRole(t) || isRegexLikeRole(t)) continue;
                if (BackgroundRoleAnalyzer.isValidRoleName(t)) return t;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String readRoleStringField(Object obj, String... names) {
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

    private static volatile String sCachedActiveBook = "";

    private static void ensureVoicePairCache() {
        ensureVoicePairCache(null);
    }

    private static void ensureVoicePairCache(Context ctx) {
        String activeBook = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : sCachedActiveBook;
        long now = System.currentTimeMillis();
        if (now - sVoicePairLoadMs < 2000L && activeBook.equals(sCachedActiveBook)) {
            return;
        }
        sCachedActiveBook = activeBook;
        Map<String, String> map = new HashMap<>();
        Map<String, Boolean> isManualMap = new HashMap<>();
        Set<String> pureNames = new LinkedHashSet<>();
        List<String[]> autoEntries = new ArrayList<>();
        Map<String, String> activeBookEntries = new LinkedHashMap<>();
        Map<String, String> otherBookEntries = new LinkedHashMap<>();
        Set<String> otherBookConflicts = new LinkedHashSet<>();
        try {
            // fix117：改读自有 RoleBindingStore（由 HostBridge 统一迁移宿主 VoicePair）；
            // 自有内核不可用时 HostBridge 内部自动回退宿主旧表。
            List<String[]> pairs = HostBridge.loadAllVoicePairs();
            if (pairs != null) {
                for (String[] pair : pairs) {
                    if (pair == null || pair.length < 2) continue;
                    String p = pair[0];
                    String v = pair[1];
                    if (isEmptyStr(p) || isEmptyStr(v)) continue;
                    String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                    if (!itemBook.isEmpty()) {
                        int plus = p.indexOf('+');
                        String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                        if (!activeBook.isEmpty()) {
                            if (itemBook.equals(activeBook)) {
                                map.put(p, v);
                                if (!pure.isEmpty()) activeBookEntries.put(pure, v);
                            }
                            continue;
                        } else {
                            map.put(p, v);
                            if (!pure.isEmpty()) {
                                String prevV = otherBookEntries.putIfAbsent(pure, v);
                                if (prevV != null && !prevV.equals(v)) otherBookConflicts.add(pure);
                            }
                            continue;
                        }
                    }
                    boolean isAuto = BackgroundRoleAnalyzer.isAutoGeneratedPersonKey(p);
                    if (isAuto) {
                        int plus = p.indexOf('+');
                        String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                        if (!pure.isEmpty()) autoEntries.add(new String[]{p, pure});
                    }
                    mergeRoleEntryWithManualPrecedence(map, isManualMap, pureNames, p, v, !isAuto);
                }
            }
        } catch (Throwable ignored) {}
        for (Map.Entry<String, String> e : otherBookEntries.entrySet()) {
            // fix111：没有当前书时，多个书里同名角色指向不同音色就弃权，不能随便拿另一本书的音色顶上来。
            if (otherBookConflicts.contains(e.getKey())) continue;
            if (!map.containsKey(e.getKey())) {
                map.put(e.getKey(), e.getValue());
                pureNames.add(e.getKey());
            }
        }
        for (Map.Entry<String, String> e : activeBookEntries.entrySet()) {
            map.put(e.getKey(), e.getValue());
            pureNames.add(e.getKey());
        }
        // 手动权重大于自动：宿主「角色管理」(O6.d.k) 激活规则（含长正则）优先级最高
        List<BackgroundRoleAnalyzer.HostRoleRule> hostRules = BackgroundRoleAnalyzer.collectActiveHostRoleRules();
        sHostRoleRules = hostRules;
        for (BackgroundRoleAnalyzer.HostRoleRule rule : hostRules) {
            if (!rule.isAbstract && !isEmptyStr(rule.name) && !isRegexLikeRole(rule.name)) {
                String clean = rule.name.trim();
                HOST_MANUAL_ROLES.add(clean);
                if ("HOST_MANUAL".equals(rule.speakerId)) continue;
                // fix111：本书/手动分配表（VoicePair）优先于全局「角色管理」同名规则。
                // 以前全局角色管理会覆盖本书绑定，乃至把同名角色串到另一本书/模板音色上，听感就是“角色全乱”。
                String pureClean = stripBookRolePrefix(clean);
                if (pureNames.contains(clean) || (!isEmptyStr(pureClean) && pureNames.contains(pureClean))) continue;
                mergeRoleEntryWithManualPrecedence(map, isManualMap, pureNames, clean, rule.speakerId, true);
            }
        }
        // 自动清理与手动条目或角色管理规则冲突的冗余自动条目
        for (String[] ae : autoEntries) {
            String rawKey = ae[0];
            String pure = ae[1];
            boolean coveredByManual = Boolean.TRUE.equals(isManualMap.get(pure));
            String hostRuleVoice = null;
            for (BackgroundRoleAnalyzer.HostRoleRule rule : hostRules) {
                if (rule != null && rule.matchesRoleName(pure)) {
                    coveredByManual = true;
                    if (!isEmptyStr(rule.speakerId) && !"HOST_MANUAL".equals(rule.speakerId)) {
                        hostRuleVoice = rule.speakerId;
                    }
                    break;
                }
            }
            if (coveredByManual) {
                map.remove(rawKey);
                if (hostRuleVoice != null && !Boolean.TRUE.equals(isManualMap.get(pure))) {
                    map.put(pure, hostRuleVoice);
                    isManualMap.put(pure, Boolean.TRUE);
                }

            }
        }
        List<String> sorted = new ArrayList<>(pureNames);
        Collections.sort(sorted, (a, b) -> Integer.compare(b.length(), a.length()));
        Map<String, RolePatterns> patMap = new HashMap<>(sorted.size() * 2);
        Map<String, RolePatterns> prevPats = sRolePatterns;
        for (String rName : sorted) {
            RolePatterns rp = prevPats.get(rName);
            patMap.put(rName, rp != null ? rp : new RolePatterns(rName));
        }
        sVoicePairByPureName = map;
        sSortedRoleNames = sorted;
        sRolePatterns = patMap;
        sVoicePairLoadMs = now;
    }

    // 通用称谓匹配：支持「1~2字姓/名 + 单字尊称」或「1~2字姓/名 + 2字通用职衔/封号（以常见称谓根字结尾）」
    private static final Pattern TITLE_ALIAS_PATTERN = Pattern.compile(
            "^([\u4e00-\u9fa5]{1,2}?)(?:大人|老|公|爷|总|叔|伯|哥|姐|氏|"
            + "[\u4e00-\u9fa5][主长爷王皇帝后妃君伯侯子师圣仙神魔尊祖宗相书郎使将军督领守史令抚官生授理监管制板下兄姐妹叔辈人太娘爵卿尉丞尹判宪台帅座卫保傅辅士事客姑婆奶嫂姨婶姬婢怪痴狂鬼侠尼僧道修])$"
    );

    private static final String KEY_ROLE_ALIAS_MAP = "role_alias_to_main_json";
    private static final java.util.concurrent.ConcurrentHashMap<String, String> ALIAS_TO_MAIN =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean sAliasMapLoaded = false;

    private static void ensureAliasMapLoaded(Context ctx) {
        if (sAliasMapLoaded || ctx == null) return;
        synchronized (ALIAS_TO_MAIN) {
            if (sAliasMapLoaded) return;
            try {
                String raw = ctx.getApplicationContext()
                        .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KEY_ROLE_ALIAS_MAP, "");
                if (raw != null && !raw.isEmpty()) {
                    org.json.JSONObject obj = new org.json.JSONObject(raw);
                    java.util.Iterator<String> it = obj.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = obj.optString(k, "");
                        if (k != null && !k.isEmpty() && v != null && !v.isEmpty() && !k.equals(v)) {
                            ALIAS_TO_MAIN.put(k, v);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            sAliasMapLoaded = true;
        }
    }

    private static final String KEY_ROLE_ABSTRACT_LABEL_MAP = "role_abstract_label_json";
    private static final String KEY_ROLE_ABSTRACT_MANUAL_JSON = "role_abstract_label_manual_json";
    private static final ConcurrentHashMap<String, String> ROLE_ABSTRACT_LABELS = new ConcurrentHashMap<>();
    private static final java.util.Set<String> ROLE_ABSTRACT_MANUAL = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile boolean sAbstractLabelMapLoaded = false;

    private static void ensureAbstractLabelMapLoaded(Context ctx) {
        if (sAbstractLabelMapLoaded || ctx == null) return;
        synchronized (ROLE_ABSTRACT_LABELS) {
            if (sAbstractLabelMapLoaded) return;
            try {
                android.content.SharedPreferences sp = ctx.getApplicationContext()
                        .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE);
                String json = sp.getString(KEY_ROLE_ABSTRACT_LABEL_MAP, "");
                if (!isEmptyStr(json)) {
                    org.json.JSONObject obj = new org.json.JSONObject(json);
                    java.util.Iterator<String> it = obj.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = stripAbstractLabelEmoji(obj.optString(k, ""));
                        if (!isEmptyStr(k) && !isEmptyStr(v)) ROLE_ABSTRACT_LABELS.put(k, v);
                    }
                }
                String manual = sp.getString(KEY_ROLE_ABSTRACT_MANUAL_JSON, "");
                if (!isEmptyStr(manual)) {
                    org.json.JSONArray arr = new org.json.JSONArray(manual);
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "");
                        if (!isEmptyStr(k)) ROLE_ABSTRACT_MANUAL.add(k);
                    }
                }
            } catch (Throwable ignored) {}
            sAbstractLabelMapLoaded = true;
        }
    }

    private static void persistAbstractLabelsLocked(Context ctx) {
        if (ctx == null) return;
        try {
            android.content.SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE);
            org.json.JSONObject obj = new org.json.JSONObject();
            for (Map.Entry<String, String> e : ROLE_ABSTRACT_LABELS.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String k : ROLE_ABSTRACT_MANUAL) arr.put(k);
            sp.edit()
                    .putString(KEY_ROLE_ABSTRACT_LABEL_MAP, obj.toString())
                    .putString(KEY_ROLE_ABSTRACT_MANUAL_JSON, arr.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static String formatAbstractRoleLabel(String gender, String age, boolean isProtagonist) {
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        String a = age == null ? "" : age.trim().toLowerCase(Locale.ROOT);
        boolean fem = "female".equals(g) || g.contains("女");
        boolean male = "male".equals(g) || g.contains("男");
        if (isProtagonist) {
            if (fem) return "女性主角";
            if (male) return "男性主角";
        }
        if ("elder".equals(a) || a.contains("老")) {
            if (fem) return "女性老年";
            if (male) return "男性老年";
            return "老年角色";
        }
        if ("middle".equals(a) || a.contains("中")) {
            if (fem) return "女性中年";
            if (male) return "男性中年";
            return "中年角色";
        }
        if ("teen".equals(a) || "child".equals(a) || a.contains("少") || a.contains("童")) {
            if (fem) return "女性少年";
            if (male) return "男性少年";
            return "少年角色";
        }
        if (fem) return "女性青年";
        if (male) return "男性青年";
        return "通用角色";
    }

    /** fix130：持久层统一存纯文本分组名；旧版本写入的 emoji 前缀在读写时自动剥掉。 */
    static String stripAbstractLabelEmoji(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (!s.isEmpty()) {
            int cp = s.codePointAt(0);
            if ((cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                    || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3) {
                s = s.substring(Character.charCount(cp)).trim();
                continue;
            }
            break;
        }
        return s;
    }

    /** 自动识别/扫描写入抽象分组标签；fix129：用户手动改过的角色标签不再被自动分析覆盖。 */
    public static void recordRoleAbstractLabel(Context ctx, String personKey, String abstractLabel) {
        if (ctx == null || isEmptyStr(personKey) || isEmptyStr(abstractLabel)) return;
        ensureAbstractLabelMapLoaded(ctx);
        String cleanKey = personKey.trim();
        if (ROLE_ABSTRACT_MANUAL.contains(cleanKey)) return;
        String cleanVal = stripAbstractLabelEmoji(abstractLabel);
        if (cleanVal.isEmpty()) return;
        String prev = ROLE_ABSTRACT_LABELS.put(cleanKey, cleanVal);
        if (!cleanVal.equals(prev)) {
            synchronized (ROLE_ABSTRACT_LABELS) {
                persistAbstractLabelsLocked(ctx);
            }
        }
    }

    /** fix129：用户在分配表编辑弹窗手动选择“抽象角色”时写入；后续自动扫描/锚点分配不得覆盖。 */
    public static void recordRoleAbstractLabelManual(Context ctx, String personKey, String abstractLabel) {
        if (ctx == null || isEmptyStr(personKey) || isEmptyStr(abstractLabel)) return;
        ensureAbstractLabelMapLoaded(ctx);
        String cleanKey = personKey.trim();
        String cleanVal = stripAbstractLabelEmoji(abstractLabel);
        if (cleanVal.isEmpty()) return;
        boolean wasManual = ROLE_ABSTRACT_MANUAL.add(cleanKey);
        String prev = ROLE_ABSTRACT_LABELS.put(cleanKey, cleanVal);
        if (wasManual || !cleanVal.equals(prev)) {
            synchronized (ROLE_ABSTRACT_LABELS) {
                persistAbstractLabelsLocked(ctx);
            }
        }
    }

    /** fix130：清除手动分组标记，恢复该角色由自动分析/音色推断决定分组。 */
    public static void clearRoleAbstractLabelManual(Context ctx, String personKey) {
        if (ctx == null || isEmptyStr(personKey)) return;
        ensureAbstractLabelMapLoaded(ctx);
        String cleanKey = personKey.trim();
        boolean changed = ROLE_ABSTRACT_MANUAL.remove(cleanKey);
        String prev = ROLE_ABSTRACT_LABELS.remove(cleanKey);
        if (changed || prev != null) {
            synchronized (ROLE_ABSTRACT_LABELS) {
                persistAbstractLabelsLocked(ctx);
            }
        }
    }

    public static boolean isRoleAbstractLabelManual(Context ctx, String personKey) {
        if (ctx == null || isEmptyStr(personKey)) return false;
        ensureAbstractLabelMapLoaded(ctx);
        return ROLE_ABSTRACT_MANUAL.contains(personKey.trim());
    }

    public static String getRoleAbstractLabel(Context ctx, String personKey) {
        if (ctx == null || isEmptyStr(personKey)) return "";
        ensureAbstractLabelMapLoaded(ctx);
        String val = ROLE_ABSTRACT_LABELS.get(personKey.trim());
        return val != null ? stripAbstractLabelEmoji(val) : "";
    }

    public static void recordRoleAliases(Context ctx, String mainRole, java.util.Collection<String> aliases) {
        String book = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        recordRoleAliases(ctx, book, mainRole, aliases);
    }

    public static void recordRoleAliases(Context ctx, String bookName, String mainRole, java.util.Collection<String> aliases) {
        recordRoleAliases(ctx, bookName, mainRole, aliases, false);
    }

    /**
     * fix126：authoritative=true 时以人物表为准覆盖旧别名映射，并允许覆盖旧的同名独立声线绑定。
     * 解决“唐潇/小秦子早年被单独配过音色，后来导入正确人物表别名也改不回来”的顽固错配。
     */
    public static void recordRoleAliases(Context ctx, String bookName, String mainRole,
                                         java.util.Collection<String> aliases, boolean authoritative) {
        if (ctx == null || isEmptyStr(mainRole) || aliases == null || aliases.isEmpty()) return;
        String cleanMain = mainRole.trim();
        int plusMain = cleanMain.indexOf('+');
        if (plusMain >= 0 && plusMain + 1 < cleanMain.length()) {
            cleanMain = cleanMain.substring(plusMain + 1).trim();
        }
        if (cleanMain.length() < 2) return;
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        ensureAliasMapLoaded(ctx);
        ensureVoicePairCache(ctx);
        boolean changed = false;
        for (String rawAl : aliases) {
            if (isEmptyStr(rawAl)) continue;
            String al = rawAl.trim();
            int plusAl = al.indexOf('+');
            if (plusAl >= 0 && plusAl + 1 < al.length()) {
                al = al.substring(plusAl + 1).trim();
            }
            if (al.length() < 2 || al.equals(cleanMain)) continue;
            // fix111：代词/泛称谓/抽象角色标签不能当别名，否则 AI 记忆里一条「他→张三」会把全书同类台词都归给张三。
            if (isBarePronoun(al) || isAbstractHostRole(al)) continue;
            if (!authoritative && (sVoicePairByPureName.containsKey(al) || isKnownHostManualRole(al))) continue;
            String mapKey = cleanBook.isEmpty() ? al : (cleanBook + "|" + al);
            String prev = authoritative ? ALIAS_TO_MAIN.put(mapKey, cleanMain) : ALIAS_TO_MAIN.putIfAbsent(mapKey, cleanMain);
            if (authoritative ? !cleanMain.equals(prev) : prev == null) changed = true;
        }
        if (changed) {
            try {
                org.json.JSONObject obj = new org.json.JSONObject();
                for (Map.Entry<String, String> e : ALIAS_TO_MAIN.entrySet()) {
                    obj.put(e.getKey(), e.getValue());
                }
                ctx.getApplicationContext()
                        .getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putString(KEY_ROLE_ALIAS_MAP, obj.toString()).apply();
            } catch (Throwable ignored) {}
        }
    }

    /** fix108：读取某角色在当前书下已记住的别名，供角色配音卡片展示。 */
    public static java.util.List<String> getAliasesForRole(Context ctx, String bookName, String mainRole) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String cleanMain = stripBookPrefix(mainRole);
        if (cleanMain.isEmpty()) return out;
        ensureAliasMapLoaded(ctx);
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        synchronized (ALIAS_TO_MAIN) {
            for (Map.Entry<String, String> e : ALIAS_TO_MAIN.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (!cleanMain.equals(stripBookPrefix(e.getValue()))) continue;
                String k = e.getKey();
                String al;
                int bar = k.indexOf('|');
                if (bar > 0) {
                    String kb = k.substring(0, bar);
                    if (!cleanBook.isEmpty() && !cleanBook.equals(kb)) continue;
                    al = k.substring(bar + 1);
                } else {
                    al = k;
                }
                al = al.trim();
                if (al.length() >= 2 && !al.equals(cleanMain)) seen.add(al);
            }
        }
        out.addAll(seen);
        return out;
    }

    static void putAliasForTest(String key, String mainRole) {
        ALIAS_TO_MAIN.put(key, mainRole);
    }

    static String lookupAliasMainRoleForTest(String book, String role) {
        return lookupAliasMainRole(null, book, role);
    }

    public static String resolveAliasToMainRole(Context ctx, String roleCandidate) {
        String book = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        return resolveAliasToMainRole(ctx, book, roleCandidate);
    }

    /** fix126：只查已登记别名（含本书作用域），不把称谓启发式当别名，供真实声线解析优先使用。 */
    private static String lookupAliasMainRole(Context ctx, String bookName, String roleCandidate) {
        if (isEmptyStr(roleCandidate)) return null;
        ensureAliasMapLoaded(ctx);
        String cand = roleCandidate.trim();
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (!cleanBook.isEmpty()) {
            String scoped = ALIAS_TO_MAIN.get(cleanBook + "|" + cand);
            if (!isEmptyStr(scoped)) return scoped;
        }
        String mapped = ALIAS_TO_MAIN.get(cand);
        return !isEmptyStr(mapped) ? mapped : null;
    }

    public static String resolveAliasToMainRole(Context ctx, String bookName, String roleCandidate) {
        if (isEmptyStr(roleCandidate)) return null;
        String cand = roleCandidate.trim();
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (ctx != null) {
            ensureAliasMapLoaded(ctx);
            if (!cleanBook.isEmpty()) {
                String scoped = ALIAS_TO_MAIN.get(cleanBook + "|" + cand);
                if (!isEmptyStr(scoped)) return scoped;
            }
            String mapped = ALIAS_TO_MAIN.get(cand);
            if (!isEmptyStr(mapped)) return mapped;
        }
        ensureVoicePairCache(ctx);
        return resolveTitleAliasRole(cand, sSortedRoleNames);
    }

    static String resolveTitleAliasRole(String roleCandidate, java.util.Collection<String> knownRoles) {
        if (roleCandidate == null || roleCandidate.isEmpty() || knownRoles == null || knownRoles.isEmpty()) return null;
        String cand = roleCandidate.trim();
        Matcher m = TITLE_ALIAS_PATTERN.matcher(cand);
        if (m.matches()) {
            String stem = m.group(1);
            if (stem == null || stem.isEmpty()) return null;
            // 若已知角色中已存在完整短名（如「清阳」），优先归一到短名，不再匹配自身「清阳郡主」
            for (String r : knownRoles) {
                if (stem.equals(r)) {
                    return r;
                }
            }
            String uniqueMatch = null;
            for (String r : knownRoles) {
                if (r == null || r.isEmpty() || r.equals(cand)) continue;
                if (r.length() > stem.length() && r.startsWith(stem)) {
                    if (uniqueMatch != null && !uniqueMatch.equals(r)) {
                        return null; // 同姓多角色存在歧义，宁可不合并也不错配
                    }
                    uniqueMatch = r;
                }
            }
            if (uniqueMatch != null) return uniqueMatch;
        }
        // 反向兜底：若先入库的是「清阳郡主」，后续出现短名「清阳」，仅当「known = cand + 已知称谓」且唯一时才归一
        if (cand.length() >= 2 && cand.length() <= 3) {
            String uniqueTitled = null;
            for (String r : knownRoles) {
                if (r == null || r.length() <= cand.length() || !r.startsWith(cand)) continue;
                Matcher rm = TITLE_ALIAS_PATTERN.matcher(r);
                if (rm.matches() && cand.equals(rm.group(1))) {
                    if (uniqueTitled != null && !uniqueTitled.equals(r)) {
                        return null;
                    }
                    uniqueTitled = r;
                }
            }
            if (uniqueTitled != null) return uniqueTitled;
        }
        // 唯一去姓留名后缀兜底（如「大可」->「陈大可」），存在两个以上候选则放弃避免误合
        if (cand.length() == 2) {
            String uniqueSuffix = null;
            for (String r : knownRoles) {
                if (r == null || r.equals(cand)) continue;
                if (r.length() == cand.length() + 1 && r.endsWith(cand)) {
                    if (uniqueSuffix != null && !uniqueSuffix.equals(r)) {
                        return null;
                    }
                    uniqueSuffix = r;
                }
            }
            if (uniqueSuffix != null) return uniqueSuffix;
        }
        return null;
    }

    /**
     * fix149：自称身份解析（“我是长乐乡村掌”→秦寿）。
     * 只信角色库精确名、已登记别名、唯一别名/角色后缀；歧义或库外一律返回空。
     */
    static String resolveSelfIdentityRole(Context ctx, String book, String text) {
        List<String> ids = SelfIdentityResolver.extractIdentityCandidates(text);
        // fix153：古白话“秦某/张某感谢诸位”也是强自称；优先在当前配对/场景内解析唯一同姓角色。
        String surnameSelfRole = resolveSurnameSelfReferenceRole(ctx, text);
        if (!isEmptyStr(surnameSelfRole)) return surnameSelfRole;
        if (ids.isEmpty()) return "";
        ensureAliasMapLoaded(ctx);
        for (String id : ids) {
            for (String key : SelfIdentityResolver.candidateKeys(id)) {
                String exact = findKnownRoleEqual(key);
                if (!isEmptyStr(exact)) return exact;
                String mapped = lookupAliasMainRole(ctx, book, key);
                if (isEmptyStr(mapped)) mapped = lookupAliasMainRole(ctx, null, key);
                if (!isEmptyStr(mapped)) {
                    String pure = stripBookPrefix(mapped);
                    if (!isEmptyStr(pure) && isRoleBindable(ctx, pure)) return pure;
                }
                String aliasSuffix = findUniqueAliasSuffixRole(ctx, key);
                if (!isEmptyStr(aliasSuffix)) return aliasSuffix;
                String roleSuffix = findUniqueKnownRoleSuffix(key);
                if (!isEmptyStr(roleSuffix)) return roleSuffix;
            }
        }
        // fix150：精确/别名都没中时，才用通用多音字变体（长/掌等）做最后兜底；只信唯一角色。
        String phonetic = resolvePhoneticIdentityRole(ctx, book, ids);
        if (!isEmptyStr(phonetic)) return phonetic;
        return "";
    }

    /**
     * fix153：解析「姓+某」自称。只在当前配对成员/最近场景角色/角色库中唯一同姓时返回，
     * 多候选（如同时有秦寿、秦叔宝）一律弃权，避免把自称硬指给错误同姓角色。
     */
    private static String resolveSurnameSelfReferenceRole(Context ctx, String text) {
        List<String> surnames = SelfIdentityResolver.extractSurnameSelfReferences(text);
        if (surnames.isEmpty()) return "";
        for (String surname : surnames) {
            // 1) 当前双人配对里恰好一位同姓 → 最可信
            String pairHit = null;
            int pairHits = 0;
            String roleA = stripBookPrefix(sSpeakerRoleA);
            String roleB = stripBookPrefix(sSpeakerRoleB);
            if (roleA.startsWith(surname) && roleA.length() >= 2 && isRoleBindable(ctx, roleA)) {
                pairHit = roleA;
                pairHits++;
            }
            if (roleB.startsWith(surname) && roleB.length() >= 2 && isRoleBindable(ctx, roleB)
                    && !roleB.equals(roleA)) {
                pairHit = roleB;
                pairHits++;
            }
            if (pairHits == 1) return pairHit;
            if (pairHits > 1) continue;
            // 2) 最近场景/提到的角色里唯一同姓
            Set<String> sceneHits = new LinkedHashSet<>();
            collectSurnameRoles(ctx, surname, snapshotRecentSceneRoles(), sceneHits);
            collectSurnameRoles(ctx, surname, snapshotRecentMentionedRoles(12), sceneHits);
            if (sceneHits.size() == 1) return sceneHits.iterator().next();
            if (sceneHits.size() > 1) continue;
            // 3) 角色库唯一同姓
            Set<String> libraryHits = new LinkedHashSet<>();
            collectSurnameRoles(ctx, surname, sortedKnownRoles(), libraryHits);
            if (libraryHits.size() == 1) return libraryHits.iterator().next();
        }
        return "";
    }

    private static void collectSurnameRoles(Context ctx, String surname, java.util.Collection<String> roles,
                                            Set<String> out) {
        if (roles == null) return;
        for (String rn : roles) {
            String pure = stripBookPrefix(rn);
            if (pure.length() >= 2 && pure.startsWith(surname) && isRoleBindable(ctx, pure)) out.add(pure);
        }
    }

    private static java.util.List<String> sortedKnownRoles() {
        java.util.List<String> out = new ArrayList<>();
        if (sSortedRoleNames != null) {
            for (String rn : sSortedRoleNames) {
                String pure = stripBookPrefix(rn);
                if (!isEmptyStr(pure) && !out.contains(pure)) out.add(pure);
            }
        }
        return out;
    }

    /**
     * fix150：通用多音字变体兜底。索引由当前书的角色名+当前书别名即时构建，
     * 不写死任何书名/角色名；调用前必须已经过精确/别名/唯一后缀匹配。
     */
    private static String resolvePhoneticIdentityRole(Context ctx, String book, List<String> ids) {
        PinyinTable table = HostPinyinBridge.load(ctx);
        if (table == null || table.isEmpty()) return "";
        List<String> roles = new ArrayList<>();
        if (sSortedRoleNames != null) {
            for (String rn : sSortedRoleNames) {
                String pure = stripBookPrefix(rn);
                if (!isEmptyStr(pure) && !roles.contains(pure)) roles.add(pure);
            }
        }
        Map<String, String> aliases = currentBookAliasesForPhonetic(ctx, book);
        NamePhoneticIndex index = NamePhoneticIndex.build(roles, aliases, table);
        for (String id : ids) {
            for (String key : SelfIdentityResolver.candidateKeys(id)) {
                String role = index.resolveUnique(key);
                if (!isEmptyStr(role) && isRoleBindable(ctx, role)) return role;
            }
        }
        return "";
    }

    /** 只收集当前书作用域别名 + 全局无作用域别名，避免跨书误匹配。 */
    private static Map<String, String> currentBookAliasesForPhonetic(Context ctx, String book) {
        Map<String, String> out = new LinkedHashMap<>();
        ensureAliasMapLoaded(ctx);
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        for (Map.Entry<String, String> e : ALIAS_TO_MAIN.entrySet()) {
            String k = e.getKey();
            if (k == null) continue;
            int bar = k.indexOf('|');
            if (bar >= 0) {
                String kb = AudioPostProcessCallback.cleanBookName(k.substring(0, bar));
                if (cleanBook.isEmpty() || !cleanBook.equals(kb)) continue;
                k = k.substring(bar + 1);
            }
            String alias = k.trim();
            String main = stripBookPrefix(e.getValue());
            if (!isEmptyStr(alias) && !isEmptyStr(main)) out.put(alias, main);
        }
        return out;
    }

    private static String findKnownRoleEqual(String key) {
        if (isEmptyStr(key) || sSortedRoleNames == null) return null;
        for (String rn : sSortedRoleNames) {
            String pure = stripBookPrefix(rn);
            if (key.equals(pure)) return pure;
        }
        return null;
    }

    private static boolean isRoleBindable(Context ctx, String role) {
        if (isEmptyStr(role)) return false;
        if (findKnownRoleEqual(role) != null) return true;
        return !isEmptyStr(resolveMappedVoiceForRole(ctx, role));
    }

    /** 唯一别名后缀匹配：“村长”匹配“神奇村长”→秦寿；多个主角色则弃权。 */
    private static String findUniqueAliasSuffixRole(Context ctx, String key) {
        if (isEmptyStr(key)) return "";
        ensureAliasMapLoaded(ctx);
        Set<String> mains = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : ALIAS_TO_MAIN.entrySet()) {
            String k = e.getKey();
            if (k == null) continue;
            int bar = k.lastIndexOf('|');
            if (bar >= 0) k = k.substring(bar + 1);
            k = k.trim();
            if (k.length() <= key.length() || !k.endsWith(key)) continue;
            String main = stripBookPrefix(e.getValue());
            if (!isEmptyStr(main)) mains.add(main);
        }
        if (mains.size() != 1) return "";
        String main = mains.iterator().next();
        return isRoleBindable(ctx, main) ? main : "";
    }

    /** 唯一角色名后缀匹配：“村长”匹配库内“李村长”；多个则弃权。 */
    private static String findUniqueKnownRoleSuffix(String key) {
        if (isEmptyStr(key) || sSortedRoleNames == null) return "";
        Set<String> matches = new LinkedHashSet<>();
        for (String rn : sSortedRoleNames) {
            String pure = stripBookPrefix(rn);
            if (!isEmptyStr(pure) && pure.length() > key.length() && pure.endsWith(key)) {
                matches.add(pure);
            }
        }
        return matches.size() == 1 ? matches.iterator().next() : "";
    }

    /** fix149：角色的呼语写法（角色名 + 已登记别名 + 从别名提取的称谓尾，如 村长/村掌）。 */
    static List<String> roleVocativeAliases(String role) {
        List<String> out = new ArrayList<>();
        String pure = stripBookPrefix(role == null ? "" : role.trim());
        if (isEmptyStr(pure)) return out;
        addVocativeVariant(out, pure);
        for (Map.Entry<String, String> e : ALIAS_TO_MAIN.entrySet()) {
            if (!pure.equals(stripBookPrefix(e.getValue()))) continue;
            String k = e.getKey();
            if (k == null) continue;
            int bar = k.lastIndexOf('|');
            if (bar >= 0) k = k.substring(bar + 1);
            addVocativeVariant(out, k);
            for (String title : SelfIdentityResolver.titleSuffixVariants(k)) {
                addVocativeVariant(out, title);
            }
        }
        for (String title : SelfIdentityResolver.titleSuffixVariants(pure)) {
            addVocativeVariant(out, title);
        }
        return out;
    }

    private static void addVocativeVariant(List<String> out, String v) {
        if (v == null) return;
        String s = v.trim();
        if (s.length() >= 2 && !out.contains(s)) out.add(s);
    }

    /** fix149：自称强线索命中后，把交替对相位对齐到“刚说完这句话的角色”，下一句才会切给另一方。 */
    private static void resetAlternationPhaseForRole(String role, String voice) {
        String pure = stripBookPrefix(role);
        if (isEmptyStr(pure) || isEmptyStr(voice)) return;
        if (sSpeakerA == null || sSpeakerB == null) return;
        String roleA = stripBookPrefix(sSpeakerRoleA);
        String roleB = stripBookPrefix(sSpeakerRoleB);
        if (pure.equals(roleA) || (!isEmptyStr(voice) && voice.equals(sSpeakerA))) {
            sLastPairSpeaker = sSpeakerA;
            sLastDialogueSpeaker = sSpeakerA;
            sLastDialogueRole = isConcreteCharacterRole(sSpeakerRoleA) ? stripBookPrefix(sSpeakerRoleA) : null;
            sPairInterruptedByThird = false;
        } else if (pure.equals(roleB) || (!isEmptyStr(voice) && voice.equals(sSpeakerB))) {
            sLastPairSpeaker = sSpeakerB;
            sLastDialogueSpeaker = sSpeakerB;
            sLastDialogueRole = isConcreteCharacterRole(sSpeakerRoleB) ? stripBookPrefix(sSpeakerRoleB) : null;
            sPairInterruptedByThird = false;
        }
    }

    /**
     * fix138：前置旁白以已知角色名开头、且该角色带有一段非称谓的谓语/宾语后才逗号转折时，
     * 句首角色是语法主语。例：“袁神棍丝毫不知道秦寿想要海扁自己，抖动着嘴唇说道：”
     * 旧逻辑按“离冒号最近”选到了宾语秦寿，整段把袁神棍的台词配给主角。
     */
    private static String leadingSubjectBeforeSpeech(String before) {
        if (isEmptyStr(before)) return null;
        String b = before.trim();
        while (!b.isEmpty() && "“\"「『（(".indexOf(b.charAt(0)) >= 0) b = b.substring(1);
        if (b.length() < 6) return null;
        if (!(b.endsWith("：") || b.endsWith(":") || PREV_SPEECH_CUE.matcher(b).matches())) return null;
        if (!SPEECH_VERBS_PATTERN.matcher(b).find()) return null;
        for (String name : sSortedRoleNames) {
            if (isEmptyStr(name) || name.length() < 2 || !b.startsWith(name)) continue;
            int comma = -1;
            for (int k = name.length(); k < b.length(); k++) {
                char ch = b.charAt(k);
                if (ch == '，' || ch == ',' || ch == '；' || ch == ';' || ch == '。') { comma = k; break; }
                if (ch == '：' || ch == ':') break;
            }
            if (comma < 0) continue;
            int clauseLen = comma - name.length();
            // 太短是呼语/“听了”类从句（“秦寿，……”“秦寿听了，……”），不能当主语
            if (clauseLen >= 6 && clauseLen <= 30) return name;
        }
        return null;
    }

    private static String resolveSingleSpeakerFromContext(String beforeRaw, String afterRaw) {
        ensureVoicePairCache();
        List<String> candidates = sSortedRoleNames;
        if (candidates.isEmpty()) return null;

        String before = beforeRaw == null ? "" : beforeRaw.trim();
        if (before.length() > CONTEXT_LENGTH) {
            before = before.substring(before.length() - CONTEXT_LENGTH);
        }
        String after = afterRaw == null ? "" : afterRaw.trim();
        if (after.length() > CONTEXT_LENGTH) {
            after = after.substring(0, CONTEXT_LENGTH);
        }
        if (isIntroducesNextNarration(after)) {
            after = "";
        }

        Map<String, RolePatterns> patMap = sRolePatterns;
        boolean afterHasSpeechVerb = !after.isEmpty() && SPEECH_VERBS_PATTERN.matcher(after).find();
        String afterFirstCl = null;
        if (afterHasSpeechVerb) {
            String[] afterClauses = CLAUSE_SPLIT.split(after, 3);
            if (afterClauses.length >= 1) afterFirstCl = afterClauses[0].trim();
        }

        String matchedName = null;
        int matchedDist = Integer.MAX_VALUE;
        boolean ambiguous = false;
        // fix138：句首主语优先，避免“袁神棍不知道秦寿……说道：”按最近距离误选宾语秦寿
        String leadingSubject = leadingSubjectBeforeSpeech(before);
        if (leadingSubject != null) return leadingSubject;
        // fix141：后置旁白句首主语优先（“回禀皇上……”紧跟“太监薛高胆颤的话，差点气得李世民吐血”），
        // 不能再按“最近出现的人名”把李世民当成说话人；仅在前文没有明确引导冒号时生效。
        boolean beforeDirectCue = !before.isEmpty()
                && (before.endsWith("：") || before.endsWith(":") || PREV_SPEECH_CUE.matcher(before).matches());
        if (!beforeDirectCue && !after.isEmpty()) {
            String afterLead = extractLeadingNarrationSubjectAny(after);
            if (!isEmptyStr(afterLead)) return afterLead;
        }
        // 1) Legado MD3 精确位置匹配：紧邻前文「人名 + 说话词 + ：」或紧邻后文「人名 + 说话词」
        //    句首 A、引号前 B 同时出现时，取"离引号最近"的那个（B），而不是直接弃权。
        for (String name : candidates) {
            RolePatterns rp = patMap.get(name);
            if (rp == null) rp = new RolePatterns(name);
            int dist = Integer.MAX_VALUE;
            if (!before.isEmpty()) {
                Matcher mCol = rp.beforeColon.matcher(before);
                if (mCol.find() && !hasObjectMarkerBefore(before, mCol.start())
                        && !isMentionObject(before, mCol.start())) {
                    dist = Math.min(dist, before.length() - mCol.end());
                } else {
                    Matcher mVerb = rp.beforeVerb.matcher(before);
                    if (mVerb.find() && !hasObjectMarkerBefore(before, mVerb.start())
                            && !isMentionObject(before, mVerb.start())) {
                        dist = Math.min(dist, before.length() - mVerb.end());
                    }
                }
            }
            if (!after.isEmpty() && dist == Integer.MAX_VALUE) {
                Matcher mAfter = rp.afterVerb.matcher(after);
                if (mAfter.find()) {
                    dist = Math.min(dist, mAfter.start());
                } else if (afterHasSpeechVerb && !isEmptyStr(afterFirstCl)) {
                    Matcher mCl = rp.afterFirstClause.matcher(afterFirstCl);
                    if (mCl.find()) dist = Math.min(dist, 8 + mCl.start());
                }
            }
            if (dist == Integer.MAX_VALUE) continue;
            if (matchedName == null) {
                matchedName = name;
                matchedDist = dist;
                continue;
            }
            if (name.equals(matchedName)) continue;
            boolean nested = matchedName.contains(name) || name.contains(matchedName);
            if (nested) {
                // 嵌套名字（李丽 / 李丽质）必须结合距离判断：
                // 距离接近时优先更长的具体名字；距离明显更远的长名不能抢走离引号更近的短名。
                if (Math.abs(dist - matchedDist) <= 3) {
                    if (name.length() > matchedName.length()) {
                        matchedName = name;
                        matchedDist = Math.min(matchedDist, dist);
                    } else if (name.length() < matchedName.length()) {
                        matchedDist = Math.min(matchedDist, dist);
                    }
                    ambiguous = false;
                } else if (dist < matchedDist) {
                    matchedName = name;
                    matchedDist = dist;
                    ambiguous = false;
                }
            } else if (Math.abs(dist - matchedDist) <= 3) {
                // 两个名字离引号一样近，宁可不切也不串音
                ambiguous = true;
                if (dist < matchedDist) {
                    matchedName = name;
                    matchedDist = dist;
                }
            } else if (dist < matchedDist) {
                matchedName = name;
                matchedDist = dist;
                ambiguous = false;
            }
        }
        if (matchedName != null && !ambiguous) return matchedName;

        // fix107：后置旁白「……的<已知角色>，<某人>反问起……」——已知角色出现在说话动词前，
        // 比截 2~5 字的瞬时猜名更可靠（后者会截出「双目精光乍」这种修饰语碎片）。
        if (afterHasSpeechVerb) {
            String afterVerbRole = findKnownRoleBeforeSpeechVerb(after, 12);
            if (afterVerbRole != null && (matchedName == null || ambiguous)) {
                return afterVerbRole;
            }
        }

        // 2) 长前文唯一主语匹配（如「杨帆嘿嘿一笑，把那盘子往怀里一塞，说道：」或「韩谦又吩咐...的林胜、何柳锋：」）
        boolean hasDirectiveColon = !before.isEmpty()
                && (before.endsWith("：") || before.endsWith(":"))
                && DIRECTIVE_CLAUSE_VERB.matcher(before).find();
        if (!before.isEmpty() && (PREV_SPEECH_CUE.matcher(before).matches() || hasDirectiveColon || before.endsWith("：") || before.endsWith(":"))) {
            String uniqueSubject = null;
            for (String name : candidates) {
                RolePatterns rp = patMap.get(name);
                if (rp == null) rp = new RolePatterns(name);
                Matcher bm = rp.bareWord.matcher(before);
                int pos = -1;
                while (bm.find()) pos = bm.start();
                if (pos >= 0) {
                    if (hasObjectMarkerBefore(before, pos)) {
                        continue;
                    }
                    if (uniqueSubject != null) {
                        if (uniqueSubject.contains(name)) continue;
                        return null;
                    }
                    uniqueSubject = name;
                }
            }
            return uniqueSubject;
        }
        return null;
    }

    static String cleanTransientCandidate(String raw) {
        if (isEmptyStr(raw)) return null;
        String trimmedRaw = raw.trim();
        boolean familialDe = BackgroundRoleAnalyzer.isFamilialDeName(trimmedRaw);
        for (int i = 0; i < trimmedRaw.length(); i++) {
            char ch = trimmedRaw.charAt(i);
            if ((ch == '的' && !familialDe) || ch == '地' || ch == '得' || ch == '着' || ch == '了' || ch == '过') {
                return null;
            }
        }
        String s = stripAdverbTail(trimmedRaw);
        s = LEADING_JUNK.matcher(s).replaceFirst("");
        if (s.length() < 2 || s.length() > 6) return null;
        if (TRANSIENT_THROWAWAY.matcher(s).matches()) return null;
        char head = s.charAt(0);
        if (BAD_START.indexOf(head) >= 0) {
            // 某些姓氏也可能是介词。整名能通过角色校验时保留，虚词/人称代词形式仍应过滤。
            boolean isYuFunc = head == '于' && s.matches("^于(?:是|此|今|心|事|理|内|外|中|公|私|前|后|上|下|无|有|人|己|朝|野).*");
            boolean surname = (head == '向' || head == '和' || (head == '于' && !isYuFunc)
                    || s.startsWith("那拉") || s.startsWith("有熊"))
                    && BackgroundRoleAnalyzer.isValidRoleName(s);
            if (!surname) return null;
        }
        ensureVoicePairCache();
        for (String known : sSortedRoleNames) {
            if (known.length() >= 2 && s.length() > known.length() && s.endsWith(known)) {
                return null;
            }
        }
        if (KINSHIP_ANONYMOUS.matcher(s).matches() || ChineseSpeechCue.isAnonymousTitle(s)) {
            String aliased = resolveTitleAliasRole(s, sSortedRoleNames);
            return aliased != null ? aliased : s;
        }
        String normalized = BackgroundRoleAnalyzer.cleanAndNormalizeRoleName(s, sSortedRoleNames);
        if (isEmptyStr(normalized) || TRANSIENT_THROWAWAY.matcher(normalized).matches()
                || !BackgroundRoleAnalyzer.isValidRoleName(normalized)) {
            return null;
        }
        return normalized;
    }

    static boolean isCompleteAlternationPair(String a, String b) {
        if (isEmptyStr(a) || isEmptyStr(b)) return false;
        String x = a.trim(), y = b.trim();
        if (x.equals(y)) return false;
        if (isPlaceholderPairSlot(x) || isPlaceholderPairSlot(y)) return false;
        return true;
    }

    private static boolean isPlaceholderPairSlot(String s) {
        return "-".equals(s) || "--".equals(s) || "—".equals(s) || "无".equals(s)
                || "未知".equals(s) || "候选".equals(s);
    }

    /**
     * fix165：从旁白最后一个句子中找“句首主语 + 言语/动作动词”的明确角色。
     * 只认第一个分句开头（<=4 字）出现的已知角色，避免句尾另一个角色抢走主语。
     */
    static String leadingSubjectWithSpeechVerb(String narration, java.util.Collection<String> roles) {
        if (isEmptyStr(narration) || roles == null || roles.isEmpty()) return "";
        String t = narration.trim();
        int cut = Math.max(Math.max(t.lastIndexOf('。'), t.lastIndexOf('！')), Math.max(t.lastIndexOf('？'), t.lastIndexOf('\n')));
        if (cut >= 0 && cut + 1 < t.length()) t = t.substring(cut + 1).trim();
        if (t.length() > 80) t = t.substring(0, 80);
        String firstClause = t.length() > 28 ? t.substring(0, 28) : t;
        int comma = -1;
        for (int i = 0; i < firstClause.length(); i++) {
            char c = firstClause.charAt(i);
            if (c == '，' || c == ',' || c == '；' || c == ';') { comma = i; break; }
        }
        if (comma > 0) firstClause = firstClause.substring(0, comma);
        if (!SPEECH_VERBS_PATTERN.matcher(t.length() > 48 ? t.substring(0, 48) : t).find()
                && !SPEECH_VERBS_PATTERN.matcher(firstClause).find()) return "";
        String best = "";
        int bestPos = Integer.MAX_VALUE;
        for (String raw : roles) {
            String r = stripBookPrefix(raw);
            if (r.length() < 2 || isCollectiveRoleName(r) || isBarePronoun(r)) continue;
            int idx = firstClause.indexOf(r);
            if (idx < 0 || idx > 4) continue;
            if (idx < bestPos || (idx == bestPos && r.length() > best.length())) {
                bestPos = idx;
                best = r;
            }
        }
        return best;
    }

    private static String guessTransientSpeakerName(String beforeRaw, String afterRaw) {
        if (!isEmptyStr(afterRaw)) {
            String after = afterRaw.trim();
            if (after.length() > CONTEXT_LENGTH) after = after.substring(0, CONTEXT_LENGTH);
            if (isIntroducesNextNarration(after)) after = "";
            // fix107：先认后置旁白里的已知角色（排除说话动词的宾语），再退回通用瞬时猜名
            if (SPEECH_VERBS_PATTERN.matcher(after).find()) {
                String knownAfter = findKnownRoleBeforeSpeechVerb(after, 12);
                if (knownAfter != null) return knownAfter;
            }
            Matcher ma = TRANSIENT_AFTER.matcher(after);
            if (ma.find()) {
                String c = cleanTransientCandidate(ma.group(1));
                if (c != null) return c;
            } else if (SPEECH_VERBS_PATTERN.matcher(after).find()) {
                String[] afterClauses = CLAUSE_SPLIT.split(after, 3);
                if (afterClauses.length >= 1) {
                    String firstCl = afterClauses[0].trim();
                    Matcher mHead = AFTER_HEAD_ZH_PATTERN.matcher(firstCl);
                    if (mHead.find()) {
                        // fix107：截出的词后面紧跟「的/地/得」说明它是定语（如「双目精光乍现的」），不是说话人
                        boolean attributePhrase = mHead.end() < firstCl.length()
                                && "的地得".indexOf(firstCl.charAt(mHead.end())) >= 0;
                        if (!attributePhrase) {
                            String c = cleanTransientCandidate(mHead.group(1));
                            if (c != null) return c;
                        }
                    }
                }
            }
        }
        if (!isEmptyStr(beforeRaw)) {
            String before = beforeRaw.trim();
            if (before.length() > CONTEXT_LENGTH) before = before.substring(before.length() - CONTEXT_LENGTH);
            String[] clauses = CLAUSE_SPLIT.split(before);
            for (int i = clauses.length - 1; i >= 0; i--) {
                String cl = clauses[i].trim();
                if (cl.isEmpty()) continue;
                Matcher mb = TRANSIENT_BEFORE.matcher(cl);
                if (mb.find()) {
                    // 若前一小句末尾紧挨着介词/受话标记，放弃
                    if (i > 0) {
                        String prevCl = clauses[i - 1].trim();
                        if (!prevCl.isEmpty() && OBJECT_MARKERS.indexOf(prevCl.charAt(prevCl.length() - 1)) >= 0) {
                            return null;
                        }
                    }
                    return cleanTransientCandidate(mb.group(1));
                }
                break;
            }
        }
        return null;
    }


    /** fix107：在「后置旁白一句话」里找出现在说话动词之前、且不是动词宾语的已知角色名。 */
    private static String findKnownRoleBeforeSpeechVerb(String after, int maxPos) {
        if (isEmptyStr(after) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return null;
        int sentenceEnd = after.length();
        for (int i = 0; i < after.length(); i++) {
            char c = after.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?') {
                sentenceEnd = i;
                break;
            }
        }
        String firstSentence = after.substring(0, Math.min(sentenceEnd, 48));
        Matcher mv = SPEECH_VERBS_PATTERN.matcher(firstSentence);
        if (!mv.find()) return null;
        int verbStart = mv.start();
        String best = null;
        int bestPos = Integer.MAX_VALUE;
        for (String rn : sSortedRoleNames) {
            String pure = stripBookPrefix(rn);
            if (isEmptyStr(pure) || pure.length() < 2) continue;
            int from = 0;
            while (true) {
                int idx = firstSentence.indexOf(pure, from);
                if (idx < 0 || idx > maxPos || idx >= verbStart) break;
                int roleEnd = idx + pure.length();
                // 「双目精光乍现的<角色>，<某人>反问…」：的 是定语标记，角色本身是说话动词前的主语
                boolean leadingDeSubject = idx > 0 && firstSentence.charAt(idx - 1) == '的'
                        && (roleEnd >= firstSentence.length()
                                || "，,、；;：:".indexOf(firstSentence.charAt(roleEnd)) >= 0);
                if ((leadingDeSubject || !hasObjectMarkerBefore(firstSentence, idx))
                        && !isMentionObject(firstSentence, idx)) {
                    if (idx < bestPos || (idx == bestPos && pure.length() > (best == null ? 0 : best.length()))) {
                        bestPos = idx;
                        best = pure;
                    }
                    break;
                }
                from = idx + 1;
            }
        }
        return best;
    }

    /**
     * fix107：「闺女……爹爹/为父/老夫……」= 男性长辈在对晚辈说话。
     * 开头就是「爹爹/父亲/娘」的（“爹爹，女儿想不明白”）是晚辈称呼对方，不算。
     */
    static boolean looksLikeElderToDaughter(String raw) {
        if (isEmptyStr(raw)) return false;
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '“' || c == '”' || c == '"' || c == '\uff02' || c == '\'' || c == '‘' || c == '’'
                    || c == '「' || c == '」' || c == '『' || c == '』' || Character.isWhitespace(c)) {
                continue;
            }
            cleaned.append(c);
        }
        String t = cleaned.toString();
        if (t.length() < 4) return false;
        if (t.startsWith("爹爹") || t.startsWith("爹，") || t.startsWith("爹,") || t.startsWith("父亲")
                || t.startsWith("娘") || t.startsWith("母亲") || t.startsWith("爷爷") || t.startsWith("奶奶")) {
            return false;
        }
        boolean callsDaughter = t.contains("闺女") || t.contains("女儿") || t.contains("丫头");
        boolean selfElder = t.contains("爹爹") || t.contains("你爹") || t.contains("你父亲")
                || t.contains("为父") || t.contains("老夫") || t.contains("你爷爷");
        return callsDaughter && selfElder;
    }

    /** 自称「爹爹」时，从前后旁白里找最近的可信年长男性角色（优先后置旁白，排除说话动词宾语/女性音色角色）。 */
    private static String resolveElderRoleFromContext(Context ctx, String prevRaw, String nextRaw) {
        ensureVoicePairCache();
        if (sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return null;
        String next = nextRaw == null ? "" : nextRaw.trim();
        String prev = prevRaw == null ? "" : prevRaw.trim();
        if (next.length() > 96) next = next.substring(0, 96);
        if (prev.length() > 96) prev = prev.substring(prev.length() - 96);
        String[] texts = { next, prev };
        String best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int ti = 0; ti < texts.length; ti++) {
            String text = texts[ti];
            if (isEmptyStr(text)) continue;
            for (String rn : sSortedRoleNames) {
                String pure = stripBookPrefix(rn);
                if (isEmptyStr(pure) || pure.length() < 2) continue;
                int idx = text.indexOf(pure);
                if (idx < 0 || idx > 20) continue;
                int roleEnd = idx + pure.length();
                boolean leadingDeSubject = idx > 0 && text.charAt(idx - 1) == '的'
                        && (roleEnd >= text.length()
                                || "，,、；;：:说问笑答喊道叫喝".indexOf(text.charAt(roleEnd)) >= 0
                                || Character.isWhitespace(text.charAt(roleEnd)));
                if ((!leadingDeSubject && hasObjectMarkerBefore(text, idx)) || isMentionObject(text, idx)) continue;
                boolean elderName = ELDER_TITLE.matcher(pure).find()
                        || pure.contains("老爷") || pure.contains("大爷") || pure.contains("掌柜")
                        || pure.endsWith("老") || pure.endsWith("公") || pure.endsWith("伯")
                        || pure.endsWith("叔") || pure.contains("父") || pure.contains("爹");
                if (!elderName) continue;
                String voice = resolveMappedVoiceForRole(ctx, pure);
                if (!isEmptyStr(voice) && ctx != null) {
                    String g = BackgroundRoleAnalyzer.getPoolVoiceGender(ctx, voice);
                    if ("female".equalsIgnoreCase(g)) continue;
                }
                int score = (ti == 0 ? 100 : 0) - idx;
                if (score > bestScore) {
                    bestScore = score;
                    best = pure;
                }
            }
        }
        return best;
    }

    /** 自称长辈的台词如果被归到女性音色角色（如“闺女…”归给年轻女角色），说明前后文/缓存串了。 */
    static boolean speakerCueConflict(Context ctx, String text, String role, String voice) {
        boolean elderCue = looksLikeElderToDaughter(text);
        String cue = inferSelfGenderCue(text);
        if (!elderCue && isEmptyStr(cue)) return false;
        if (isEmptyStr(voice)) return false;
        String g = ctx != null ? BackgroundRoleAnalyzer.getPoolVoiceGender(ctx, voice) : "unknown";
        if (isEmptyStr(g) || "unknown".equalsIgnoreCase(g)) g = inferGenderByNativeRegex(role);
        if (elderCue && "female".equalsIgnoreCase(g)) return true;
        if ("female".equals(cue) && "male".equalsIgnoreCase(g)) return true;
        if ("male".equals(cue) && "female".equalsIgnoreCase(g)) return true;
        return false;
    }

    /**
     * fix116：第一人称自报性别线索（“你娘我…”“老娘…”“本夫人…”“你爹我…”“为父…”）。
     * 这类简单场景不应交给远端 AI 猜，也更不该被上一句残留/AI 旧缓存带成异性音色。
     */
    static String inferSelfGenderCue(String raw) {
        if (isEmptyStr(raw)) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '“' || c == '”' || c == '"' || c == '\uff02' || c == '\'' || c == '‘' || c == '’'
                    || c == '「' || c == '」' || c == '『' || c == '』' || Character.isWhitespace(c)) continue;
            sb.append(c);
        }
        String t = sb.toString();
        String[] femaleCues = {
                "你娘我", "你妈我", "你母亲我", "为娘", "老娘我", "老娘", "本夫人", "本宫", "本妃",
                "本公主", "本郡主", "姑奶奶", "姐姐我", "嫂子我", "本姑娘", "本小姐", "小女子",
                "你姑我", "你姐我", "你嫂子我"
        };
        for (String c : femaleCues) if (t.contains(c)) return "female";
        String[] maleCues = {
                "你爹我", "你父亲我", "你老子", "老子我", "为父", "本少爷", "本公子", "本王", "本官",
                "本将军", "本侯", "本座", "朕", "孤王", "寡人", "本太子", "本殿下", "老爷我", "大爷我",
                "哥哥我", "你爷爷我", "老夫"
        };
        for (String c : maleCues) if (t.contains(c)) return "male";
        return "";
    }

    /** fix169：带身份头衔的强自称，比普通“我/本夫人”更依赖当前说话人身份。 */
    static boolean isStrongSelfTitleCue(String raw) {
        if (isEmptyStr(raw)) return false;
        String t = stripQuotesAndWhitespace(raw);
        // fix171：补“寡人/本太子/本殿下”，太子/帝王自称常出现在多男性同场，缺它会把台词错给旁白主语。
        String[] cues = {"本将军", "本官", "本座", "本侯", "本王", "本少爷", "本公子", "朕", "孤王",
                "寡人", "本太子", "本殿下", "老夫"};
        for (String c : cues) if (t.contains(c)) return true;
        return false;
    }

    private static final Pattern GROUP_SELF_ROLE = Pattern.compile(
            "(?:我们|咱们|俺们)(?:可是|都是|全是|也是|是|乃是|身为)?([\\u4e00-\\u9fff]{1,4}(?:国人|人|军|派|帮|族|门|教|会|营|队))");
    private static final java.util.Set<String> GROUP_SELF_STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "自己人", "普通人", "一般人", "男人", "女人", "好人", "坏人", "老人", "年轻人", "大家",
            "兄弟", "朋友", "客人", "生意人", "读书人", "外人", "熟人", "路人"));

    /**
     * fix171：群戏新角色常以“我们倭国人/我们漕帮/我们黑虎军”这类群体自称出现。
     * 抽出群体名后给独立瞬时音色，避免旧双人交替对把第三方台词硬塞给在场主角。
     */
    static String inferGroupSelfRole(String raw) {
        if (isEmptyStr(raw)) return "";
        String t = stripQuotesAndWhitespace(raw);
        Matcher m = GROUP_SELF_ROLE.matcher(t);
        while (m.find()) {
            String g = m.group(1);
            if (isEmptyStr(g) || GROUP_SELF_STOP.contains(g)) continue;
            if (g.startsWith("个") || g.startsWith("些") || g.startsWith("位")
                    || g.startsWith("这") || g.startsWith("那") || g.startsWith("哪")
                    || g.startsWith("来") || g.startsWith("去") || g.startsWith("刚")
                    || g.startsWith("先") || g.startsWith("再") || g.startsWith("不")
                    || g.startsWith("等") || g.startsWith("要") || g.startsWith("能")
                    || g.startsWith("会")) continue;
            if (g.endsWith("会") && (g.contains("一会") || g.contains("待会") || g.contains("不会") || g.contains("误会"))) continue;
            if (g.endsWith("门") && (g.contains("出门") || g.contains("上门") || g.contains("入门") || g.contains("开门") || g.contains("关门"))) continue;
            if (g.endsWith("人") && (g.contains("救人") || g.contains("杀人") || g.contains("找人") || g.contains("抓人") || g.contains("外乡人"))) continue;
            return g;
        }
        return "";
    }

    /**
     * fix137：古风自称「秦某」「魏某」= 姓氏+某，是比双人交替更强的确定性线索。
     * 只有该姓氏在角色库里唯一对应一个角色时才采信，避免「李某」这种同姓多角色硬猜。
     */
    static String inferSelfSurnameRole(String raw) {
        if (isEmptyStr(raw) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        Matcher m = SURNAME_MOU.matcher(raw);
        while (m.find()) {
            String sur = m.group(1);
            if ("某".equals(sur) || "这".equals(sur) || "那".equals(sur)) continue;
            String matched = "";
            int count = 0;
            for (String r : sSortedRoleNames) {
                if (r == null) continue;
                String pure = stripBookPrefix(r);
                if (pure.length() >= 2 && pure.startsWith(sur)) {
                    count++;
                    matched = pure;
                }
            }
            if (count == 1) return matched;
        }
        return "";
    }

    static String inferSelfGivenNameRole(String raw) {
        if (isEmptyStr(raw) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        String t = stripQuotesAndWhitespace(raw);
        if (t.length() < 3) return "";
        String[] selfVerbs = {"见过", "拜见", "参见", "叩见", "谢过", "告退", "告罪", "请安",
                "知错", "不敢", "明白", "遵命", "领命", "遵旨", "接旨", "失礼", "来迟"};
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        for (String r : sSortedRoleNames) {
            String pure = stripBookPrefix(r);
            if (pure.length() < 3) continue;
            String given = pure.substring(1);
            if (given.length() < 2) continue;
            int idx = t.indexOf(given);
            while (idx >= 0) {
                if (idx <= 12) {
                    int after = idx + given.length();
                    for (String v : selfVerbs) {
                        if (t.startsWith(v, after)) { found.add(pure); break; }
                    }
                }
                idx = t.indexOf(given, idx + given.length());
            }
        }
        // 同名前缀多角色时宁可不猜
        return found.size() == 1 ? found.iterator().next() : "";
    }

    /**
     * fix172：古风/口语里常用「名+儿/弟/妹」作第三人称自称或昵称（“父皇，泰儿句句属实”
     * “爹爹，寿儿不敢”）。句首独立出现（“泰儿，事情是否属实？”）是呼语、不是自称，
     * 这里只认句中/称呼语之后出现的小名，并返回唯一匹配的角色。
     */
    static String resolveSelfNicknameRole(String raw) {
        if (isEmptyStr(raw) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        // fix173：只在引号内识别，旁白里的“泰儿/寿儿”不能当自称；
        // 没有引号的整段旁白直接弃权。
        boolean hasQuote = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '“' || c == '"' || c == '「' || c == '『') { hasQuote = true; break; }
        }
        if (!hasQuote) return "";
        String t = extractInnerQuote(raw);
        if (t.length() < 2) return "";
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        for (String r : sSortedRoleNames) {
            String pure = stripBookPrefix(r);
            if (pure == null || pure.length() != 2) continue;
            String given = pure.substring(1);
            if (given.length() != 1) continue;
            for (String suf : new String[]{"儿", "弟", "妹", "哥", "姐"}) {
                String nick = given + suf;
                int idx = t.indexOf(nick);
                while (idx >= 0) {
                    // 句首的“泰儿，…”/“寿儿！”是称呼对方；只有句中出现的才当自指。
                    boolean atSelf = idx > 0;
                    // 排除“叫泰儿/喊泰儿/是泰儿”这类把昵称当宾语的叙述性引语
                    if (atSelf) {
                        char before = t.charAt(idx - 1);
                        if ("找叫喊问给让被把跟和与同对向".indexOf(before) < 0) found.add(pure);
                    }
                    idx = t.indexOf(nick, idx + nick.length());
                }
            }
        }
        return found.size() == 1 ? found.iterator().next() : "";
    }

    /**
     * fix173：亲属称谓 + 自称「孩儿/儿臣」时，只认带明确言语/动作主语的旁白候选；
     * 不再用“最近提到的人名”硬绑。候选不唯一或只能从泛泛提及里猜时直接弃权。
     */
    static String resolveChildKinshipSelfRole(String raw, String prevRaw, String nextRaw) {
        if (isEmptyStr(raw)) return "";
        String t = extractInnerQuote(raw);
        if (!(t.contains("孩儿") || t.contains("儿臣") || t.contains("女儿") || t.contains("儿子"))) return "";
        boolean addressesParent = t.startsWith("爹爹") || t.startsWith("父亲") || t.startsWith("爹")
                || t.startsWith("父皇") || t.startsWith("父王")
                || t.startsWith("母后") || t.startsWith("母亲") || t.startsWith("娘娘") || t.startsWith("娘");
        if (!addressesParent) return "";
        String prev = explicitSpeechSubject(prevRaw);
        String next = explicitSpeechSubject(nextRaw);
        if (!isEmptyStr(prev) && !isEmptyStr(next) && !prev.equals(next)) return "";
        return !isEmptyStr(prev) ? prev : next;
    }

    private static String explicitSpeechSubject(String narration) {
        if (isEmptyStr(narration) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        String lead = leadingSubjectWithSpeechVerb(narration, sSortedRoleNames);
        if (!isEmptyStr(lead)) return stripBookPrefix(lead);
        String leadAny = stripBookPrefix(extractLeadingNarrationSubjectAny(narration));
        if (!isEmptyStr(leadAny) && (narration.contains("道") || narration.contains("说")
                || narration.contains("问") || narration.contains("喊") || narration.contains("叫")
                || narration.contains("答") || narration.contains("喝"))) {
            return leadAny;
        }
        return "";
    }

    private static String extractInnerQuote(String raw) {
        if (isEmptyStr(raw)) return "";
        int s = -1;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '“' || c == '"' || c == '「' || c == '『') { s = i + 1; break; }
        }
        int e = -1;
        for (int i = raw.length() - 1; i >= 0; i--) {
            char c = raw.charAt(i);
            if (c == '”' || c == '"' || c == '」' || c == '』') { e = i; break; }
        }
        String inner = (s >= 0 && e > s) ? raw.substring(s, e) : raw;
        return stripQuotesAndWhitespace(inner).trim();
    }

    private static String lastMentionedRoleInText(String text, String excludeRole) {
        if (isEmptyStr(text) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        String excl = stripBookPrefix(excludeRole == null ? "" : excludeRole);
        String bestRole = "";
        int bestIdx = -1;
        for (String r : sSortedRoleNames) {
            String pure = stripBookPrefix(r);
            if (pure == null || pure.length() < 2 || pure.equals(excl)) continue;
            int idx = text.lastIndexOf(pure);
            if (idx > bestIdx) {
                bestIdx = idx;
                bestRole = pure;
            }
        }
        return bestRole;
    }

    /** fix172：给强自称角色找当前对话的另一方，优先已建配对，其次呼语/旁白点名。 */
    private static String resolveContextOtherRole(String selfRole, String segText, String prevText, String nextText) {
        String self = stripBookPrefix(selfRole);
        if (isEmptyStr(self)) return "";
        String a = stripBookPrefix(sSpeakerRoleA == null ? "" : sSpeakerRoleA);
        String b = stripBookPrefix(sSpeakerRoleB == null ? "" : sSpeakerRoleB);
        if (self.equals(a) && !isEmptyStr(b)) return b;
        if (self.equals(b) && !isEmptyStr(a)) return a;
        String addressed = findAddressedRoleInContext(segText);
        addressed = stripBookPrefix(addressed);
        if (!isEmptyStr(addressed) && !addressed.equals(self)) return addressed;
        String leadPrev = stripBookPrefix(extractLeadingNarrationSubjectAny(prevText));
        if (!isEmptyStr(leadPrev) && !leadPrev.equals(self)) return leadPrev;
        String lastPrev = lastMentionedRoleInText(prevText, self);
        if (!isEmptyStr(lastPrev)) return lastPrev;
        String leadNext = stripBookPrefix(extractLeadingNarrationSubjectAny(nextText));
        if (!isEmptyStr(leadNext) && !leadNext.equals(self)) return leadNext;
        String lastNext = lastMentionedRoleInText(nextText, self);
        if (!isEmptyStr(lastNext)) return lastNext;
        return "";
    }

    /** fix172：强自称角色结合上下文重建当前对话对，解决场景冷启动掉通用女声。 */
    private static void pinPairWithSelfContext(Context ctx, String book, String role,
                                               String segText, String prevText, String nextText) {
        String pureRole = stripBookPrefix(role);
        if (isEmptyStr(pureRole)) return;
        String other = resolveContextOtherRole(pureRole, segText, prevText, nextText);
        if (isEmptyStr(other) || other.equals(pureRole)) return;
        String rv = resolveMappedVoiceForRole(ctx, pureRole);
        if (isEmptyStr(rv)) rv = resolveRoleVoiceFromCache(ctx, book, pureRole);
        String ov = resolveMappedVoiceForRole(ctx, other);
        if (isEmptyStr(ov)) ov = resolveRoleVoiceFromCache(ctx, book, other);
        if (isEmptyStr(rv) || isEmptyStr(ov) || rv.equals(ov)) return;
        sSpeakerA = rv;
        sSpeakerRoleA = pureRole;
        sSpeakerB = ov;
        sSpeakerRoleB = other;
        sLastPairSpeaker = rv;
    }

    static boolean voiceMatchesSelfGenderCue(Context ctx, String role, String voice, String cue) {
        if (isEmptyStr(cue) || isEmptyStr(voice)) return false;
        String g = ctx != null ? BackgroundRoleAnalyzer.getPoolVoiceGender(ctx, voice) : "unknown";
        if (isEmptyStr(g) || "unknown".equalsIgnoreCase(g)) g = inferGenderByNativeRegex(role);
        return cue.equalsIgnoreCase(g);
    }

    /** 按自称性别线索，从前后文/当前交替对/最近在场角色里找同性说话人。 */
    private static String resolveRoleForSelfGenderCue(Context ctx, String segText, String prevRaw, String nextRaw, String cue) {
        if (isEmptyStr(cue)) return null;
        ensureVoicePairCache(ctx);
        ensureNativeGenderRegexes(ctx);
        String fullPrev = prevRaw == null ? "" : prevRaw.trim();
        String next = nextRaw == null ? "" : nextRaw.trim();
        String prev = fullPrev;
        if (next.length() > 96) next = next.substring(0, 96);
        if (prev.length() > 96) prev = prev.substring(prev.length() - 96);
        // fix170：先采信明确的句首/紧邻旁白主语。fix169 把强自称头衔放到这里之前，
        // 会在“秦寿沉声道：‘本将军……’”时被残留交替对强行切走，制造新串名。
        // 因此强自称头衔只在旁白没有可信同性主语，或旁白候选正好是上一句配对成员时兜底。
        String narratedRole = null;
        String narratedVoice = null;
        // 0) fix165：长旁白以“角色+动作/言语动词”开头时，句首主语比句尾另一个角色更可信。
        //    例：“秦寿摸着下巴询问仇万福他们几个，…潘安现在正缺人手”应以秦寿为准，不能被句尾潘安抢走。
        String leadingRole = leadingSubjectWithSpeechVerb(fullPrev, sSortedRoleNames);
        if (!isEmptyStr(leadingRole)
                && !isSelfAddressedVocative(segText, leadingRole) && !isGivenNameVocative(segText, leadingRole)) {
            String lv = resolveMappedVoiceForRole(ctx, leadingRole);
            if (isEmptyStr(lv)) lv = resolveRoleVoiceFromCache(ctx, null, leadingRole);
            if (!isEmptyStr(lv) && voiceMatchesSelfGenderCue(ctx, leadingRole, lv, cue)) {
                narratedRole = leadingRole;
                narratedVoice = lv;
            }
        }
        // 1) 紧邻旁白直接点名的角色（“柳氏笑道：…”）
        if (narratedRole == null) {
            String guess = guessTransientSpeakerName(prev, next);
            String trusted = resolveTrustedRoleForVoice(ctx, guess);
            if (!isEmptyStr(trusted)
                    && !isSelfAddressedVocative(segText, trusted) && !isGivenNameVocative(segText, trusted)) {
                String v = resolveMappedVoiceForRole(ctx, trusted);
                if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, trusted);
                if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, trusted, v, cue)) {
                    narratedRole = trusted;
                    narratedVoice = v;
                }
            }
        }
        String strongRole = (isStrongSelfTitleCue(segText) && isCompleteAlternationPair(sSpeakerA, sSpeakerB))
                ? resolveStrongSelfTitlePairRole(ctx, segText, cue) : "";
        String chosenNarrated = chooseNarratedOrStrongPair(narratedRole, narratedVoice, strongRole, sLastPairSpeaker);
        if (!isEmptyStr(chosenNarrated)) return chosenNarrated;
        // 2) 当前双人交替对（已去自配对）：只有完整 A/B 对才优先交替。
        //    fix165：残缺对（A↔-）往往是一次误归属留下的残影，不能压过句首主语/近期场景证据。
        //    fix142：候选若是本句称呼对象（“嗯哼~秦爱卿…朕…”里的秦爱卿=秦寿）则排除，否则会把臣子当皇帝。
        if (isCompleteAlternationPair(sSpeakerA, sSpeakerB)) {
            String[] pair = { sSpeakerA, sSpeakerB };
            for (int pass = 0; pass < 2; pass++) {
                for (String spk : pair) {
                    if (isEmptyStr(spk) || isNarrationVoiceIdOrName(spk)) continue;
                    if (pass == 0 && spk.equals(sLastPairSpeaker)) continue;
                    String role = pairRoleForSpeaker(spk);
                    if (isEmptyStr(role) || isCollectiveRoleName(role)) continue;
                    if (isSelfAddressedVocative(segText, role) || isGivenNameVocative(segText, role)) continue;
                    if (voiceMatchesSelfGenderCue(ctx, role, spk, cue)) return role;
                }
            }
        }
        // 3) 最近在场角色
        java.util.List<String> recent = new ArrayList<>(snapshotRecentSceneRoles());
        for (int i = recent.size() - 1; i >= 0; i--) {
            String role = stripBookPrefix(recent.get(i));
            if (isCollectiveRoleName(role)) continue;
            if (isSelfAddressedVocative(segText, role) || isGivenNameVocative(segText, role)) continue;
            String v = resolveMappedVoiceForRole(ctx, role);
            if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, role);
            if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, role, v, cue)) return role;
        }
        // 3b) fix142：最近几段旁白里提到的角色（不要求已开过口）。
        //     例：“嗯哼~秦爱卿…朕…”这一场李世民才第一次开口，前几段旁白点过“李世民/掌孙皇后”，
        //     排除被称呼的秦寿后，男性候选只剩李世民。
        java.util.List<String> mentioned = snapshotRecentMentionedRoles(8);
        for (String role : mentioned) {
            if (isEmptyStr(role) || isCollectiveRoleName(role)) continue;
            if (isSelfAddressedVocative(segText, role) || isGivenNameVocative(segText, role)) continue;
            String v = resolveMappedVoiceForRole(ctx, role);
            if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, role);
            if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, role, v, cue)) return role;
        }
        // 4) 前后文里出现且声线同性的已知角色，优先离对白最近的一个
        String[] texts = { next, prev };
        for (int ti = 0; ti < 2; ti++) {
            String text = texts[ti];
            if (isEmptyStr(text)) continue;
            for (String rn : sSortedRoleNames) {
                String pure = stripBookPrefix(rn);
                if (isEmptyStr(pure) || pure.length() < 2) continue;
                if (isSelfAddressedVocative(segText, pure) || isGivenNameVocative(segText, pure)) continue;
                int idx = text.indexOf(pure);
                if (idx < 0 || idx > 36) continue;
                if (hasObjectMarkerBefore(text, idx) || isMentionObject(text, idx)) continue;
                String v = resolveMappedVoiceForRole(ctx, pure);
                if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, pure);
                if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, pure, v, cue)) return pure;
            }
        }
        return null;
    }

    /**
     * fix155：仅作为宿主未配置通用对话池（dialogue_voices 为空）时的最后兜底。
     * 正常对白无强角色线索时应走宿主通用池轮换，不再用 sSpeakerA/B 反推角色音色。
     */
    public static String suggestDialogueFallbackVoice(Context ctx, String text) {
        ensureVoicePairCache(ctx);
        // fix128：先处理“称呼 A、句中提 B”的明确配对线索，避免交付给错误的一方。
        String nameCueRole = resolvePairSpeakerFromNameCues(text);
        if (!isEmptyStr(nameCueRole)) {
            String cueVoice = "";
            if (nameCueRole.equals(stripBookPrefix(sSpeakerRoleA))) cueVoice = sSpeakerA;
            else if (nameCueRole.equals(stripBookPrefix(sSpeakerRoleB))) cueVoice = sSpeakerB;
            if (!isEmptyStr(cueVoice)) return cueVoice;
        }
        // 1) 自称性别线索：从本书角色里取同性声线
        String cue = inferSelfGenderCue(text);
        if (!isEmptyStr(cue)) {
            if (isCompleteAlternationPair(sSpeakerA, sSpeakerB)) {
                String[] pair = { sSpeakerA, sSpeakerB };
                for (int pass = 0; pass < 2; pass++) {
                    for (String spk : pair) {
                        if (isEmptyStr(spk) || isNarrationVoiceIdOrName(spk)) continue;
                        if (pass == 0 && spk.equals(sLastPairSpeaker)) continue;
                        String role = roleNameForVoiceFromMap(sVoicePairByPureName, spk, null);
                        if (isEmptyStr(role) || isCollectiveRoleName(role)) continue;
                        if (isSelfAddressedVocative(text, role) || isGivenNameVocative(text, role)) continue;
                        if (voiceMatchesSelfGenderCue(ctx, role, spk, cue)) return spk;
                    }
                }
            }
            java.util.List<String> recent = new ArrayList<>(snapshotRecentSceneRoles());
            for (int i = recent.size() - 1; i >= 0; i--) {
                String role = stripBookPrefix(recent.get(i));
                if (isSelfAddressedVocative(text, role) || isGivenNameVocative(text, role)) continue;
                String v = resolveMappedVoiceForRole(ctx, role);
                if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, role);
                if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, role, v, cue)) return v;
            }
            java.util.List<String> mentioned = snapshotRecentMentionedRoles(8);
            for (String role : mentioned) {
                if (isEmptyStr(role) || isCollectiveRoleName(role)) continue;
                if (isSelfAddressedVocative(text, role) || isGivenNameVocative(text, role)) continue;
                String v = resolveMappedVoiceForRole(ctx, role);
                if (isEmptyStr(v)) v = resolveRoleVoiceFromCache(ctx, null, role);
                if (!isEmptyStr(v) && voiceMatchesSelfGenderCue(ctx, role, v, cue)) return v;
            }
        }
        // 2) 干净的 A/B 交替对仍有效：沿用交替相位，不引入新音色
        if (!isEmptyStr(sSpeakerA) && !isEmptyStr(sSpeakerB) && !sSpeakerA.equals(sSpeakerB)) {
            String next = inferNextSpeaker();
            if (!isEmptyStr(next)) {
                // fix129：只有“明确查到异性”才否决；音色性别未知时不要一刀切丢掉当前交替对，否则会退回宿主随机池。
                if (!isEmptyStr(cue) && speakerCueConflict(ctx, text, null, next)) return "";
                return next;
            }
        }
        return "";
    }

    private static volatile Pattern sNativeFemaleRegex = null;
    private static volatile Pattern sNativeMaleRegex = null;
    private static volatile long sNativeRegexLoadMs = 0L;

    static String inferGenderByNativeRegex(String name) {
        if (name == null || name.isEmpty()) return "unknown";
        boolean hitF = sNativeFemaleRegex != null && sNativeFemaleRegex.matcher(name).find();
        boolean hitM = sNativeMaleRegex != null && sNativeMaleRegex.matcher(name).find();
        if (hitF && !hitM) return "female";
        if (hitM && !hitF) return "male";
        return "unknown";
    }

    private static void ensureNativeGenderRegexes(Context ctx) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - sNativeRegexLoadMs < 10_000L) return;
        sNativeRegexLoadMs = now;
        try {
            android.content.SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(ctx.getPackageName() + "_preferences", Context.MODE_PRIVATE);
            String fr = sp.getString("female_name_regex", "");
            String mr = sp.getString("male_name_regex", "");
            sNativeFemaleRegex = !isEmptyStr(fr) ? Pattern.compile(fr) : null;
            sNativeMaleRegex = !isEmptyStr(mr) ? Pattern.compile(mr) : null;
        } catch (Throwable ignored) {}
    }

    private static String resolveKnownTransientFromContext(String beforeRaw, String afterRaw) {
        if (TRANSIENT_ROLE_VOICES.isEmpty()) return null;
        List<String> keys = new ArrayList<>(TRANSIENT_ROLE_VOICES.keySet());
        Collections.sort(keys, (a, b) -> Integer.compare(b.length(), a.length()));
        String before = beforeRaw == null ? "" : beforeRaw.trim();
        if (before.length() > CONTEXT_LENGTH) before = before.substring(before.length() - CONTEXT_LENGTH);
        String after = afterRaw == null ? "" : afterRaw.trim();
        if (isIntroducesNextNarration(after)) after = "";
        if (after.length() > CONTEXT_LENGTH) after = after.substring(0, CONTEXT_LENGTH);
        if (!before.isEmpty() && (PREV_SPEECH_CUE.matcher(before).matches() || before.endsWith("：") || before.endsWith(":"))) {
            String hit = null;
            for (String name : keys) {
                int pos = before.indexOf(name);
                if (pos >= 0) {
                    if (hasObjectMarkerBefore(before, pos)) continue;
                    if (hit != null) {
                        if (hit.contains(name)) continue;
                        return null;
                    }
                    hit = name;
                }
            }
            if (hit != null) return resolveTrustedRoleForVoice(null, hit);
        }
        if (!after.isEmpty() && SPEECH_VERBS_PATTERN.matcher(after).find()) {
            String trimmedAfter = after.replaceFirst("^[，,。.!！?？\\s]+", "");
            for (String name : keys) {
                if (trimmedAfter.startsWith(name)) {
                    String rest = trimmedAfter.substring(name.length()).trim();
                    if (SPEECH_VERBS_PATTERN.matcher(rest).lookingAt()) {
                        return resolveTrustedRoleForVoice(null, name);
                    }
                }
            }
        }
        return null;
    }

    private static String inferAgeKwForTransient(String roleName, String gender, String beforeRaw, String afterRaw) {
        String ageKw = "青年";
        if (CHILD_TITLE.matcher(roleName).find()) {
            ageKw = "female".equals(gender) ? "女童" : ("male".equals(gender) ? "男童" : "儿童");
        } else if (ELDER_TITLE.matcher(roleName).find()) {
            ageKw = "老年";
        } else if (YOUTH_TITLE.matcher(roleName).find()) {
            ageKw = "少年";
        } else if (MIDDLE_TITLE.matcher(roleName).find()) {
            ageKw = "中年";
        } else {
            String ctxText = (beforeRaw != null ? beforeRaw : "") + " " + (afterRaw != null ? afterRaw : "");
            String inferredAge = BackgroundRoleAnalyzer.inferRoleAgeFromContext(ctxText, roleName);
            if ("child".equals(inferredAge)) {
                ageKw = "female".equals(gender) ? "女童" : ("male".equals(gender) ? "男童" : "儿童");
            } else if ("elder".equals(inferredAge)) {
                ageKw = "老年";
            } else if ("middle".equals(inferredAge)) {
                ageKw = "中年";
            }
        }
        return ageKw;
    }

    private static String resolveTransientVoice(Context ctx, String roleName, String beforeRaw, String afterRaw) {
        if (ctx == null || isEmptyStr(roleName)) return null;
        // fix102：库外/不成词的候选不给音色（防程咬金配女声、骂名配女声）
        roleName = resolveTrustedRoleForVoice(ctx, roleName);
        if (isEmptyStr(roleName)) {
            TtsDiagnostics.recordRoleHitSource("弃权-库外角色");
            return null;
        }
        String ctxWin = (beforeRaw != null ? beforeRaw : "") + " " + (afterRaw != null ? afterRaw : "");
        String cached = TRANSIENT_ROLE_VOICES.get(roleName);
        if (!isEmptyStr(cached)) {
            int conf = TRANSIENT_ROLE_CONFIDENCE.getOrDefault(roleName, 0);
            if (conf < 2) {
                int delta = BackgroundRoleAnalyzer.inferRoleGenderScore(ctxWin, roleName);
                if (delta != 0) {
                    int acc = TRANSIENT_GENDER_SCORE.getOrDefault(roleName, 0) + delta;
                    TRANSIENT_GENDER_SCORE.put(roleName, acc);
                    if (Math.abs(acc) >= 4) {
                        String correctedGender = acc >= 4 ? "male" : "female";
                        String curVoiceGender = BackgroundRoleAnalyzer.getPoolVoiceGender(ctx, cached);
                        if (!"unknown".equals(curVoiceGender) && !correctedGender.equals(curVoiceGender)) {
                            String ageKw = inferAgeKwForTransient(roleName, correctedGender, beforeRaw, afterRaw);
                            Set<String> used = new LinkedHashSet<>(TRANSIENT_ROLE_VOICES.values());
                            String repicked = BackgroundRoleAnalyzer.pickVoiceForTransientRole(ctx, correctedGender, ageKw, used);
                            if (!isEmptyStr(repicked)) {
                                try {
                                    Class<?> qb = Class.forName("Q6.b");
                                    if (qb.getMethod("b", String.class).invoke(null, repicked) != null) {
                                        TRANSIENT_ROLE_VOICES.put(roleName, repicked);
                                        TRANSIENT_ROLE_GENDERS.put(roleName, correctedGender);
                                        TRANSIENT_ROLE_CONFIDENCE.put(roleName, 2);
                                        cached = repicked;
                                    }
                                } catch (Throwable ignored) {}
                            }
                        } else if (correctedGender.equals(curVoiceGender)) {
                            TRANSIENT_ROLE_GENDERS.put(roleName, correctedGender);
                            TRANSIENT_ROLE_CONFIDENCE.put(roleName, 2);
                        }
                    }
                }
            }
            int cnt = TRANSIENT_ROLE_COUNTS.getOrDefault(roleName, 1) + 1;
            TRANSIENT_ROLE_COUNTS.put(roleName, cnt);
            if (cnt == 3 && !KINSHIP_ANONYMOUS.matcher(roleName).matches()
                    && !GENERIC_PASSERBY_ROLE.matcher(roleName).matches()) {
                BackgroundRoleAnalyzer.autoPersistTransientRoleAsync(ctx, roleName, cached);
            }
            return cached;
        }

        ensureNativeGenderRegexes(ctx);
        String gender = BackgroundRoleAnalyzer.inferRoleGenderFromContext(ctxWin, roleName);
        String ageKw = inferAgeKwForTransient(roleName, gender, beforeRaw, afterRaw);

        Set<String> used = new LinkedHashSet<>(TRANSIENT_ROLE_VOICES.values());
        String picked = BackgroundRoleAnalyzer.pickVoiceForTransientRole(ctx, gender, ageKw, used);
        if (isEmptyStr(picked)) return null;
        try {
            Class<?> qb = Class.forName("Q6.b");
            if (qb.getMethod("b", String.class).invoke(null, picked) == null) return null;
        } catch (Throwable ignored) {
            return null;
        }
        int initScore = BackgroundRoleAnalyzer.inferRoleGenderScore(ctxWin, roleName);
        int initConf = Math.abs(initScore) >= 10 ? 2 : (Math.abs(initScore) >= 2 ? 1 : 0);
        TRANSIENT_ROLE_VOICES.put(roleName, picked);
        TRANSIENT_ROLE_GENDERS.put(roleName, gender);
        TRANSIENT_ROLE_CONFIDENCE.put(roleName, initConf);
        TRANSIENT_GENDER_SCORE.put(roleName, initScore);
        int cnt = TRANSIENT_ROLE_COUNTS.getOrDefault(roleName, 0) + 1;
        TRANSIENT_ROLE_COUNTS.put(roleName, cnt);
        return picked;
    }

    private static String resolveMappedVoiceForRole(String roleName) {
        return resolveMappedVoiceForRole(null, roleName);
    }

    private static String resolveMappedVoiceForRole(Context ctx, String roleName) {
        if (isEmptyStr(roleName)) return null;
        String testVoice = sRoleVoiceTestOverrides.get(stripBookPrefix(roleName.trim()));
        if (!isEmptyStr(testVoice)) return testVoice;
        ensureVoicePairCache(ctx);
        try {
            String voice = null;
            // fix126：已登记别名优先于独立角色行，避免旧版本给主角别名单独绑的音色继续乱跳
            if (ctx != null) {
                String aliasMain = lookupAliasMainRole(ctx, AudioPostProcessCallback.getActiveBookName(ctx), roleName);
                if (!isEmptyStr(aliasMain) && !aliasMain.equals(roleName)) {
                    voice = lookupPureRoleVoiceReadOnly(aliasMain);
                }
            }
            if (isEmptyStr(voice)) voice = lookupPureRoleVoiceReadOnly(roleName);
            if (isEmptyStr(voice) && ctx != null) {
                String mainRole = resolveAliasToMainRole(ctx, roleName);
                if (!isEmptyStr(mainRole) && !mainRole.equals(roleName)) {
                    voice = lookupPureRoleVoiceReadOnly(mainRole);
                }
            }
            if (isEmptyStr(voice)) return null;
            // fix116：先走 HostBridge 统一可用性判定（Q6.b + O6.j 内存声音池），
            // 不再因为宿主 DB 单点查空就把整本书的合法角色绑定判死。
            if (!HostBridge.isVoiceAvailable(ctx, voice)) {
                if (ctx != null) {
                    BackgroundRoleAnalyzer.autoRebindDeadVoiceAsync(ctx, roleName, voice);
                }
                return null;
            }
            return voice;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 只查本书/手动分配表（含别名归并后的主角色），不回落宿主全局规则。 */
    private static String lookupVoicePairVoiceOnly(Context ctx, String roleName) {
        if (isEmptyStr(roleName)) return null;
        if (ctx != null) {
            String aliasMain = lookupAliasMainRole(ctx, AudioPostProcessCallback.getActiveBookName(ctx), roleName);
            if (!isEmptyStr(aliasMain)) {
                String av = sVoicePairByPureName.get(aliasMain);
                if (!isEmptyStr(av)) return av;
            }
        }
        String voice = sVoicePairByPureName.get(roleName);
        if (!isEmptyStr(voice)) return voice;
        String mainRole = resolveAliasToMainRole(ctx, roleName);
        if (!isEmptyStr(mainRole)) return sVoicePairByPureName.get(mainRole);
        return null;
    }

    private static String lookupPureRoleVoiceReadOnly(String roleName) {
        if (isEmptyStr(roleName)) return null;
        // fix111：先查本书/手动分配表，再退回全局「角色管理」规则；
        // 全局规则里含有大量通用正则，先查它会把整本书的角色都套进通用模板声线。
        String voice = sVoicePairByPureName.get(roleName);
        if (isEmptyStr(voice)) {
            voice = matchHostRuleVoice(roleName);
        }
        if (isEmptyStr(voice)) {
            voice = HostBridge.getRoleMemoryCacheIfPresent(roleName);
        }
        return voice;
    }

    /** fix106：引号内台词的最小切分单元。text 原样保留（不改字、不丢标点）。 */
    static final class SpeechSpan {
        final String text;
        final boolean dialogue;

        SpeechSpan(String text, boolean dialogue) {
            this.text = text;
            this.dialogue = dialogue;
        }
    }

    private static void appendSpeechSpan(List<SpeechSpan> out, String text, boolean dialogue) {
        if (text == null || text.isEmpty()) return;
        if (!dialogue && text.trim().isEmpty() && !out.isEmpty()) {
            // 纯空白并回前一段，避免造出空朗读段
            SpeechSpan prev = out.get(out.size() - 1);
            out.set(out.size() - 1, new SpeechSpan(prev.text + text, prev.dialogue));
            return;
        }
        out.add(new SpeechSpan(text, dialogue));
    }

    /**
     * fix106：把旁白段里成对的引号台词拆成独立段（“…”、「…」、『…』）。
     * 返回按原文顺序的片段，拼接后与原文逐字相等；未闭合引号一律按旁白整段保留。
     * 纯函数，便于单测钉住边界。
     */
    static List<SpeechSpan> splitQuotedNarration(String text) {
        List<SpeechSpan> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            if (text != null) out.add(new SpeechSpan(text, false));
            return out;
        }
        int n = text.length();
        int spanStart = 0;
        int i = 0;
        boolean foundQuote = false;
        while (i < n) {
            char ch = text.charAt(i);
            char close = 0;
            if (ch == '\u201c') close = '\u201d';       // “ ”
            else if (ch == '\u300c') close = '\u300d';  // 「 」
            else if (ch == '\u300e') close = '\u300f';  // 『 』
            else if (ch == '"' || ch == '\uff02') close = ch; // fix133：ASCII/全角直引号成对拆分
            if (close != 0) {
                int j = text.indexOf(close, i + 1);
                if (j < 0) break; // 未闭合：后面整体仍算旁白
                if (i > spanStart) appendSpeechSpan(out, text.substring(spanStart, i), false);
                appendSpeechSpan(out, text.substring(i, j + 1), true);
                foundQuote = true;
                i = j + 1;
                spanStart = i;
                continue;
            }
            i++;
        }
        if (spanStart < n) appendSpeechSpan(out, text.substring(spanStart, n), false);
        if (!foundQuote || out.isEmpty()) {
            out.clear();
            out.add(new SpeechSpan(text, false));
        }
        return out;
    }

    /**
     * fix106：旁白段内嵌引号台词 → 独立对话段，交给后面同一轮 enhanceSegments 做角色/音色匹配。
     * 只处理「没有显式音色绑定」的旁白段（c=true 或 e 为空），宿主 RoleRule 指定的段落一律不动。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void splitQuotedSpeechSegments(List rawList) {
        if (rawList == null || rawList.isEmpty()) return;
        try {
            Class<?> sc = rawList.get(0).getClass();
            Constructor<?> ctor = sc.getConstructor(StringBuilder.class, boolean.class, boolean.class);
            SegmentFields fields = getSegmentFields(sc);
            if (fields == null) return;
            Field fB = fields.dialogue;
            Field fC = fields.ignoreExplicit;
            Field fD = fields.text;
            Field fE = fields.explicitSpeaker;
            List<Object> out = new ArrayList<>(rawList.size() + 4);
            boolean changed = false;
            for (Object seg : rawList) {
                if (seg == null) { out.add(null); continue; }
                if (fB.getBoolean(seg)) { out.add(seg); continue; }
                boolean ignoreExplicit = fC.getBoolean(seg);
                String explicitSpk = (String) fE.get(seg);
                if (!ignoreExplicit && explicitSpk != null && !explicitSpk.isEmpty()) {
                    out.add(seg); // 宿主规则显式绑定音色，不拆
                    continue;
                }
                String text = (String) fD.get(seg);
                if (isEmptyStr(text)) { out.add(seg); continue; }
                List<SpeechSpan> spans = splitQuotedNarration(text);
                boolean singleDialogue = spans.size() == 1 && spans.get(0).dialogue;
                if (spans.size() <= 1 && !singleDialogue) { out.add(seg); continue; }
                changed = true;
                for (int k = 0; k < spans.size(); k++) {
                    SpeechSpan sp = spans.get(k);
                    if (k == 0) {
                        fB.setBoolean(seg, sp.dialogue);
                        fD.set(seg, sp.text);
                        if (sp.dialogue) {
                            fC.setBoolean(seg, true);
                            fE.set(seg, null);
                            if (fields.hostRoleTag != null) {
                                try { fields.hostRoleTag.set(seg, null); } catch (Throwable ignored) {}
                            }
                            SEG_ROLE_HINTS.remove(seg);
                        }
                        out.add(seg);
                    } else {
                        Object ns = ctor.newInstance(new StringBuilder(sp.text), sp.dialogue, true);
                        out.add(ns);
                    }
                }
            }
            if (changed) {
                rawList.clear();
                rawList.addAll(out);
            }
        } catch (Throwable ignored) {}
    }

    /** fix133：区分「张三说道：」和名词性「他的处世之道：」，防止无引号冒号拆分误伤旁白。 */
    static boolean isNonSpeechColonCue(String cue) {
        if (isEmptyStr(cue)) return true;
        String c = cue.trim();
        if (!c.endsWith("道")) return false;
        String[] nounTail = {"知道", "味道", "街道", "频道", "轨道", "渠道", "隧道", "车道",
                "楼道", "门道", "公道", "天道", "人道", "大道", "世道", "商道", "王道", "霸道",
                "厚道", "地道", "难道", "怪道", "茶道", "武道", "剑道", "佛道", "医道"};
        for (String tail : nounTail) {
            if (c.endsWith(tail)) return true;
        }
        String head = c.substring(0, c.length() - 1);
        if (head.contains("的") || head.contains("之")) return true;
        String[] speechHeads = {"说", "问", "答", "笑", "喝", "喊", "叫", "叹", "怒", "骂", "哭",
                "吼", "应", "接", "回", "解释", "补充", "提醒", "追问", "反问", "开口", "接着", "继续",
                "沉声", "低声", "冷声", "轻声", "朗声", "高声", "大声", "缓缓", "淡淡", "喃喃"};
        for (String h : speechHeads) {
            if (head.endsWith(h)) return false;
        }
        // 古典白话「张三道：」允许，但超过 4 字的无动词长定语按普通旁白处理
        return c.length() > 4;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void splitUnquotedDialogues(List rawList) {
        if (rawList == null || rawList.isEmpty()) return;
        try {
            Class<?> sc = rawList.get(0).getClass();
            Constructor<?> ctor = sc.getConstructor(StringBuilder.class, boolean.class, boolean.class);
            SegmentFields fields = getSegmentFields(sc);
            if (fields == null) return;
            Field fB = fields.dialogue;
            Field fD = fields.text;
            for (int i = 0; i < rawList.size(); i++) {
                Object seg = rawList.get(i);
                if (seg == null || fB.getBoolean(seg)) continue;
                String text = (String) fD.get(seg);
                if (isEmptyStr(text)) continue;
                String trimmed = text.trim();
                int colon = -1;
                for (int k = 0; k < trimmed.length(); k++) {
                    char ch = trimmed.charAt(k);
                    if (ch == '：' || ch == ':') {
                        colon = k;
                        break;
                    }
                }
                if (colon > 0 && colon + 1 < trimmed.length()) {
                    String cue = trimmed.substring(0, colon).trim();
                    if (cue.length() >= 1 && cue.length() <= 60
                            && SPEECH_CUE_ONLY.matcher(cue).matches()
                            && !isInnerThoughtCue(cue)
                            && !isNonSpeechColonCue(cue)) {
                        String prefixNarration = trimmed.substring(0, colon + 1);
                        String spokenBody = trimmed.substring(colon + 1).trim();
                        if (!spokenBody.isEmpty()) {
                            fD.set(seg, prefixNarration);
                            Object dlgSeg = ctor.newInstance(new StringBuilder(spokenBody), true, true);
                            rawList.add(i + 1, dlgSeg);
                            i++;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void enhanceSegments(Context ctx, List<?> segments) {
        if (segments == null || segments.isEmpty()) return;
        boolean filterEmphasis = ctx == null || AudioPostProcessCallback.isFilterEmphasisQuotesEnabled(ctx);
        boolean trackDialogue = ctx == null || AudioPostProcessCallback.isDialogueTrackerEnabled(ctx);
        if (!filterEmphasis && !trackDialogue) return;
        ensureVoicePairCache(ctx);
        // fix151：进入归属链路时预热一次通用拼音表，供自称/呼语的多音字兜底使用；失败自动降级为空表。
        HostPinyinBridge.load(ctx);

        long now = System.currentTimeMillis();
        if (sQuoteCarryStopMs > 0L) {
            if (now - sQuoteCarryStopMs > QUOTE_CARRY_STOP_TTL_MS) {
                sQuoteCarrySpeaker = null;
                sQuoteCarryRole = null;
            }
            sQuoteCarryStopMs = 0L;
        }
        if (sLastTimeMs > 0L && (now - sLastTimeMs) > SESSION_TIMEOUT_MS) {
            reset();
        }
        sLastTimeMs = now;

        if (trackDialogue) {
            // fix106：先把旁白里成对引号的台词抬成独立对话段，再走同一轮角色/音色匹配
            splitQuotedSpeechSegments(segments);
            // fix133：同一批里「引号台词 + 张三：无引号台词」混排时，无引号冒号对白也要拆出来。
            splitUnquotedDialogues(segments);
        }

        String swBook = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        // fix140：先从旁白高频统计补捞未进角色库的常驻角色（如“李漱”），再喂给 AI 候选池和旁白主语归因
        if (trackDialogue) {
            accumulateDiscoveredRoleNames(segments);
        }
        // fix111：滑动窗口 AI 必须在引号拆分之后调度，保证缓存键/前文与逐句匹配时看到的段落完全一致；
        // 以前在拆分前调度，AI 看到的是一大段混排旁白+多句台词，拆完后的台词命中不了缓存，还容易整段归错人。
        // fix142：当前批开始前的最后一段文本（可能是上一批的旁白或对白），用于滑窗缓存键对齐。
        String prevCtxPara = sRecentParagraphs.isEmpty() ? "" : sRecentParagraphs.peekLast();
        if (prevCtxPara == null) prevCtxPara = "";
        // fix142：宿主按“当前段”调用（对白段只传 singletonList），以前 swBatch 只有当前一句，
        // AI 在完全没有上下文、候选池是全书角色的情况下瞎猜（韦贵妃/房遗玉/魏玉全这么来的），
        // 首听时结果缓存也不命中；现在把最近若干段拼成真正的滑窗窗口。
        if (ctx != null && SlidingWindowSpeakerCache.isEnabled(ctx) && AiConfigHelper.isConfigured(ctx)) {
            boolean anyDialogue = false;
            for (int si = 0; si < segments.size(); si++) {
                Object o = segments.get(si);
                if (o == null) continue;
                try {
                    if (o.getClass().getField("b").getBoolean(o)) { anyDialogue = true; break; }
                } catch (Throwable ignored) {}
            }
            if (anyDialogue) {
                java.util.List<String> swBatch = buildSwWindowWithCurrent(segments);
                if (!swBatch.isEmpty()) {
                    java.util.Set<String> swRoles = new java.util.LinkedHashSet<>();
                    for (String rn : sSortedRoleNames) {
                        String pure = stripBookRolePrefix(rn);
                        if (!isEmptyStr(pure)) swRoles.add(pure);
                    }
                    if (swRoles.isEmpty()) {
                        for (String k : sVoicePairByPureName.keySet()) {
                            String pure = stripBookRolePrefix(k);
                            if (!isEmptyStr(pure)) swRoles.add(pure);
                        }
                    }
                    swRoles.addAll(sDiscoveredRoleNames);
                    boolean swFirstPerson = !isEmptyStr(AudioPostProcessCallback.getBookSelfVoice(ctx, swBook));
                    java.util.Set<String> swRecentScene = snapshotRecentSceneRoles();
                    // fix162：窗口里若没装入历史段，当前首段的真实前文就是 prevCtxPara，必须传给缓存键计算。
                    int nonEmptyCur = 0;
                    for (int si = 0; si < segments.size(); si++) {
                        if (!getSegText(segments, si).isEmpty()) nonEmptyCur++;
                    }
                    String swInitialPrev = swBatch.size() > nonEmptyCur ? "" : prevCtxPara.trim();
                    SlidingWindowSpeakerCache.scheduleWindowAnalysis(
                            ctx, swBook, swBatch, swRoles, swFirstPerson, swRecentScene,
                            swInitialPrev, nonEmptyCur);
                }
            }
        }
        // fix142：把本批文本记入跨调用最近段落（在调度之后记，保证 prevCtxPara 是“上一段”）。
        // 章节切换在逐段循环里会 onChapterBreak() 清空，这里顺序无碍。
        for (int si = 0; si < segments.size(); si++) {
            rememberRecentParagraph(getSegText(segments, si));
        }

        int n = segments.size();
        for (int i = 0; i < n; i++) {
            Object seg = segments.get(i);
            if (seg == null) continue;
            try {
                Class<?> sc = seg.getClass();
                SegmentFields fields = getSegmentFields(sc);
                if (fields == null) continue;
                Field fB = fields.dialogue; // true = dialogue, false = narration
                Field fC = fields.ignoreExplicit; // true = ignore explicitSpk
                Field fD = fields.text; // segText
                Field fE = fields.explicitSpeaker; // explicitSpk name
                boolean isDialogue = fB.getBoolean(seg);
                String segText = (String) fD.get(seg);
                // 网文里的【系统提示】【属性面板】（本章完）（作者注）不是人物台词，
                // 不能拿去套角色音色，否则一本修真/系统流会出现"系统用女主声音念面板"
                if (isDialogue && isSystemNoticeText(segText)) {
                    fB.setBoolean(seg, false);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    SEG_ROLE_HINTS.remove(seg);
                    isDialogue = false;
                }

                if (!isDialogue) {
                    SEG_ROLE_HINTS.remove(seg);
                    boolean ignoreExplicit = fC.getBoolean(seg);
                    String explicitSpk = (String) fE.get(seg);
                    if (!ignoreExplicit && explicitSpk != null && !explicitSpk.isEmpty()) {
                        // 宿主 RoleRule (S6/c(String, Pair)) 产出的显式音色：对齐 R6/p.d() 优先级予以保留，不强行抹除
                        TtsDiagnostics.incExplicitEPreserved();
                    } else {
                        fC.setBoolean(seg, true);
                        fE.set(seg, null);
                    }
                    String trimmed = segText != null ? segText.trim() : "";
                    if (isChapterBreak(trimmed)) {
                        onChapterBreak();
                        sLastTimeMs = now;
                    } else if (isSceneBreakNarration(trimmed)) {
                        resetSceneAlternation();
                        sLastTimeMs = now;
                    } else {
                        maybeResetStalePairForNewScene(trimmed);
                    }
                    if (isChapterBreak(trimmed) || isSubstantiveNarration(trimmed)) {
                        sQuoteCarrySpeaker = null;
                        sQuoteCarryRole = null;
                        sQuoteCarryStopMs = 0L;
                    }
                    if (!trimmed.isEmpty()) {
                        sLastNarrationText = trimmed;
                    }
                    continue;
                }

                String prevText = getSegText(segments, i - 1);
                String nextText = getSegText(segments, i + 1);
                // fix142：宿主按单段调用的生产链路里，i==0 时 prevText 来自上一批的 sLastNarrationText，
                // 本质仍是“前句旁白”；此前 prevIsNarration 要求 i>0，导致 fix139 的前句旁白主语在生产上是死代码。
                boolean prevFromLastNarration = false;
                if (i >= 2 && !isEmptyStr(prevText)) {
                    Object prevObj = segments.get(i - 1);
                    Object prev2Obj = segments.get(i - 2);
                    try {
                        boolean prevIsDial = prevObj != null && fB.getBoolean(prevObj);
                        boolean prev2IsDial = prev2Obj != null && fB.getBoolean(prev2Obj);
                        String prev2Text = getSegText(segments, i - 2);
                        if (!prevIsDial && !prev2IsDial && !isEmptyStr(prev2Text)) {
                            String p2t = prev2Text.trim();
                            char last2 = p2t.charAt(p2t.length() - 1);
                            if (last2 != '。' && last2 != '！' && last2 != '？' && last2 != '!' && last2 != '?'
                                    && last2 != '；' && last2 != '：' && last2 != ':' && last2 != '”' && last2 != '」') {
                                prevText = p2t + prevText.trim();
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (isEmptyStr(prevText) && i == 0 && !isEmptyStr(sLastNarrationText)) {
                    boolean hasAfterCue = !isEmptyStr(nextText) && SPEECH_VERBS_PATTERN.matcher(nextText).find();
                    if (!hasAfterCue) {
                        prevText = sLastNarrationText;
                        prevFromLastNarration = true;
                    }
                    sLastNarrationText = null;
                }

                // 宿主 RoleRule 已写入 !c && e：先于内心戏/短引号保留，避免把指定音色抹成旁白
                boolean ignoreExplicit = fC.getBoolean(seg);
                String explicitSpk = (String) fE.get(seg);
                if (!ignoreExplicit && explicitSpk != null && !explicitSpk.isEmpty()) {
                    String hostRoleTag = null;
                    try {
                        Field roleField = fields.hostRoleTag;
                        Object fObj = roleField != null ? roleField.get(seg) : null;
                        if (fObj instanceof String) hostRoleTag = (String) fObj;
                    } catch (Throwable ignored) {}
                    boolean hostRuleMatched = !isEmptyStr(hostRoleTag) && matchHostRuleVoice(hostRoleTag) != null;
                    TtsDiagnostics.recordHostExplicitSource(
                            HostSpeakerSource.classify(hostRoleTag, explicitSpk, hostRuleMatched));
                    boolean treatAsAbstract = !isValidHostRoleLabel(hostRoleTag);
                    // fix111：宿主全局「角色管理」/通用正则已给了 explicitSpk 时，若本书分配表对这个明确角色有绑定，
                    // 以本书绑定为准覆盖宿主全局音色（否则所有台词都会走全局模板声线，角色全乱）。
                    if (trackDialogue && !treatAsAbstract && !isEmptyStr(hostRoleTag)) {
                        String hostRoleClean = hostRoleTag.trim();
                        // fix112：宿主 RoleRule 的 regex 是对整句文本 Pattern.find，可能把人名/称谓在旁白里的“提及”
                        // 当成说话人（如“张三，你来了。”李四说道 → 被宿主标成张三）。旁白里若有明确说话动词指向
                        // 另一个已绑定角色，上下文优先级高于宿主显式标签，否则整段对话都会配错人。
                        String ctxRole = resolveSingleSpeakerFromContext(prevText, nextText);
                        if (!isEmptyStr(ctxRole) && !ctxRole.equals(hostRoleClean)) {
                            String ctxVoice = resolveMappedVoiceForRole(ctx, ctxRole);
                            if (isEmptyStr(ctxVoice) && !TRANSIENT_ROLE_VOICES.isEmpty()) {
                                ctxVoice = TRANSIENT_ROLE_VOICES.get(ctxRole);
                            }
                            if (!isEmptyStr(ctxVoice)) {
                                fB.setBoolean(seg, true);
                                fE.set(seg, ctxVoice);
                                fC.setBoolean(seg, false);
                                SEG_ROLE_HINTS.put(seg, ctxRole);
                                try {
                                    if (fields.hostRoleTag != null) fields.hostRoleTag.set(seg, ctxRole);
                                } catch (Throwable ignored) {}
                                recordActiveSpeakerStrong(ctxVoice, ctxRole);
                                updateQuoteCarryAfterDialogue(segText, ctxVoice, ctxRole);
                                rememberSceneRoleForVoice(ctxRole, ctxVoice);
                                noteSegment(segText, prevText, ctxRole, ctxVoice, swBook);
                                sLastDialogueText = segText;
                                continue;
                            }
                        }
                        String bookVoice = resolveMappedVoiceForRole(ctx, hostRoleClean);
                        if (!isEmptyStr(bookVoice) && !bookVoice.equals(explicitSpk)) {
                            fB.setBoolean(seg, true);
                            fE.set(seg, bookVoice);
                            fC.setBoolean(seg, false);
                            SEG_ROLE_HINTS.put(seg, hostRoleClean);
                            recordActiveSpeaker(bookVoice, hostRoleClean);
                            updateQuoteCarryAfterDialogue(segText, bookVoice, hostRoleClean);
                            rememberSceneRoleForVoice(hostRoleClean, bookVoice);
                            noteSegment(segText, prevText, hostRoleClean, bookVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                    if (trackDialogue && treatAsAbstract) {
                        if (!isEmptyStr(hostRoleTag)) {
                            String normTag = BackgroundRoleAnalyzer.cleanAndNormalizeRoleName(hostRoleTag, sSortedRoleNames);
                            if (!isEmptyStr(normTag)) {
                                String normVoice = resolveMappedVoiceForRole(ctx, normTag);
                                if (!isEmptyStr(normVoice)) {
                                    fB.setBoolean(seg, true);
                                    fE.set(seg, normVoice);
                                    fC.setBoolean(seg, false);
                                    SEG_ROLE_HINTS.put(seg, normTag);
                                    recordActiveSpeaker(normVoice, normTag);
                                    updateQuoteCarryAfterDialogue(segText, normVoice, normTag);
                                    noteSegment(segText, prevText, normTag, normVoice, swBook);
                                    sLastDialogueText = segText;
                                    continue;
                                }
                            }
                        }
                        String specificRole = resolveSingleSpeakerFromContext(prevText, nextText);
                        String specificVoice = (specificRole != null && !specificRole.isEmpty()) ? resolveMappedVoiceForRole(ctx, specificRole) : null;
                        if ((specificVoice == null || specificVoice.isEmpty()) && !TRANSIENT_ROLE_VOICES.isEmpty()) {
                            String trKnown = resolveKnownTransientFromContext(prevText, nextText);
                            if (trKnown != null && !trKnown.isEmpty()) {
                                specificRole = trKnown;
                                specificVoice = TRANSIENT_ROLE_VOICES.get(trKnown);
                            }
                        }
                        if (specificVoice == null || specificVoice.isEmpty()) {
                            String guessed = guessTransientSpeakerName(prevText, nextText);
                            // fix102：库外猜测不给音色（宿主给了无效标签时这条路也会被走到）
                            guessed = guessed != null ? resolveTrustedRoleForVoice(ctx, guessed) : null;
                            if (guessed != null && !guessed.isEmpty()) {
                                String gVoice = resolveMappedVoiceForRole(ctx, guessed);
                                if (gVoice == null || gVoice.isEmpty()) gVoice = TRANSIENT_ROLE_VOICES.get(guessed);
                                if (gVoice != null && !gVoice.isEmpty()) {
                                    specificRole = guessed;
                                    specificVoice = gVoice;
                                }
                            }
                        }
                        if (specificVoice != null && !specificVoice.isEmpty()) {
                            // 若该具体角色已被宿主「角色管理」规则命中，保留宿主原始音色，不用自动/临时音色反手覆盖
                            // fix111：若本书/手动分配表对这个角色有明确绑定，必须优先于宿主全局规则，
                            // 不能再以“宿主角色管理命中”为由把本书绑定改回全局模板声线。
                            boolean voicePairBound = !isEmptyStr(lookupVoicePairVoiceOnly(ctx, specificRole));
                            boolean keepHostVoice = !voicePairBound && isKnownHostManualRole(specificRole)
                                    && explicitSpk.equals(matchHostRuleVoice(specificRole));
                            String chosenVoice = keepHostVoice ? explicitSpk : specificVoice;
                            fB.setBoolean(seg, true);
                            fE.set(seg, chosenVoice);
                            fC.setBoolean(seg, false);
                            SEG_ROLE_HINTS.put(seg, specificRole);
                            recordActiveSpeakerStrong(chosenVoice, specificRole);
                            updateQuoteCarryAfterDialogue(segText, chosenVoice, specificRole);
                            rememberSceneRoleForVoice(specificRole, chosenVoice);
noteSegment(segText, prevText, specificRole, chosenVoice, swBook);
                            continue;
                        }
                    }
                    if (trackDialogue) {
                        if (treatAsAbstract && !isEmptyStr(hostRoleTag) && !isAbstractHostRole(hostRoleTag)) {
                            // 宿主传了无效词（如“笑嘻嘻”“迫不及待”），不要保留它的错配音色，交由后续双人交替或通用对话池重新分配
                            fC.setBoolean(seg, true);
                            fE.set(seg, null);
                            try {
                                if (fields.hostRoleTag != null) fields.hostRoleTag.set(seg, null);
                            } catch (Throwable ignored) {}
                            explicitSpk = null;
                        } else {
                            String finalVoice = explicitSpk;
                            if (!treatAsAbstract && finalVoice != null && !finalVoice.isEmpty()) {
                                String cleanHostRole = hostRoleTag.trim();
                                HOST_MANUAL_ROLES.add(cleanHostRole);
                                String mappedHost = resolveMappedVoiceForRole(ctx, cleanHostRole);
                                if ((mappedHost == null || mappedHost.isEmpty())
                                        && isTrustedRoleName(ctx, cleanHostRole)) {
                                    // fix102：库外/骂名（「王八羔子」）不进临时池，避免之后被当成正式角色复用
                                    TRANSIENT_ROLE_VOICES.putIfAbsent(cleanHostRole, finalVoice);
                                }
                            }
                            recordActiveSpeaker(finalVoice, !treatAsAbstract ? hostRoleTag.trim() : explicitSpk);
                            updateQuoteCarryAfterDialogue(segText, finalVoice, !treatAsAbstract ? hostRoleTag.trim() : explicitSpk);
                            sLastDialogueText = segText;
                            TtsDiagnostics.incExplicitEPreserved();
                            continue;
                        }
                    } else {
                        TtsDiagnostics.incExplicitEPreserved();
                        continue;
                    }
                }

                // Legado MD3 规则：内心独白或 <6 字且无句末标点的引用词，退回旁白
                if (isInnerThoughtCue(prevText) || (filterEmphasis && isLikelyEmphasisQuote(segText, prevText))) {
                    SEG_ROLE_HINTS.remove(seg);
                    fB.setBoolean(seg, false);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    sQuoteCarrySpeaker = null;
                    sQuoteCarryRole = null;
                    if (segText != null && !segText.trim().isEmpty()) {
                        sLastNarrationText = segText.trim();
                    }
                    continue;
                }

                if (!trackDialogue) continue;
                // 0) 上一段对话存在未闭合引号，且本段不以新开引号开头 -> 直接沿用上一段音色，不重新猜人
                if (sQuoteCarrySpeaker != null && !startsWithOpenQuote(segText)) {
                    fB.setBoolean(seg, true);
                    fE.set(seg, sQuoteCarrySpeaker);
                    fC.setBoolean(seg, false);
                    if (sQuoteCarryRole != null && !sQuoteCarryRole.isEmpty()) {
                        SEG_ROLE_HINTS.put(seg, sQuoteCarryRole);
                    }
                    sLastDialogueSpeaker = sQuoteCarrySpeaker;
                    sLastDialogueRole = sQuoteCarryRole;
                    int _oq = countOpenQuotes(segText);
                    int _cq = countCloseQuotes(segText);
                    if (_cq > _oq || (segText.trim().endsWith("”") || segText.trim().endsWith("」") || segText.trim().endsWith("』")) && _cq >= _oq) {
                        sQuoteCarrySpeaker = null;
                        sQuoteCarryRole = null;
                    }
                    continue;
                }

                // 0b) 上一段走通用对话兜底（fE=null）但引号未闭合，且本段闭合收尾 -> 保持对话，不再退回旁白
                if (sUnclosedGenericDialogue && !startsWithOpenQuote(segText) && endsWithCloseQuote(segText)) {
                    fB.setBoolean(seg, true);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                    sUnclosedGenericDialogue = false;
                    sLastDialogueText = segText;
                    TtsDiagnostics.recordRoleHitSource("跨段引号延续-通用");
                    noteDecision(segText, "跨段引号延续，保持对话");
                    continue;
                }
                if (sUnclosedGenericDialogue && startsWithOpenQuote(segText)) {
                    sUnclosedGenericDialogue = false;
                }

                // 0) 用户纠正过的句子（必须排在 AI 滑窗之前，否则人工纠正会被 AI 缓存盖掉）：同书同开头直接按纠正结果走，优先级最高
                String correctedRole = RoleCorrectionStore.get(ctx, swBook, segText, prevText);
                if (!isEmptyStr(correctedRole)) {
                    // 先按本书隔离的分配表取音色，取不到再退回全局
                    String correctedVoice = resolveRoleVoiceFromCache(ctx, swBook, correctedRole);
                    if (isEmptyStr(correctedVoice)) correctedVoice = resolveMappedVoiceForRole(ctx, correctedRole);
                    if (!isEmptyStr(correctedVoice)) {
                        noteDecision(segText, "按纠正表=" + correctedRole);
                        fB.setBoolean(seg, true);
                        fE.set(seg, correctedVoice);
                        fC.setBoolean(seg, false);
                        SEG_ROLE_HINTS.put(seg, correctedRole);
                        noteKinshipSpeakerHint(segText, correctedRole, correctedVoice);
                        recordActiveSpeakerStrong(correctedVoice, correctedRole);
                        updateQuoteCarryAfterDialogue(segText, correctedVoice, correctedRole);
                        rememberSceneRoleForVoice(correctedRole, correctedVoice);
noteSegment(segText, prevText, correctedRole, correctedVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // fix149：自称身份/别名（“我是长乐乡村掌”“我乃秦寿”）——强线索直接定说话人并重置交替对相位
                String selfIdentityRole = resolveSelfIdentityRole(ctx, swBook, segText);
                if (!isEmptyStr(selfIdentityRole)) {
                    String selfIdentityVoice = resolveMappedVoiceForRole(ctx, selfIdentityRole);
                    if (isEmptyStr(selfIdentityVoice)) selfIdentityVoice = resolveRoleVoiceFromCache(ctx, swBook, selfIdentityRole);
                    if (!isEmptyStr(selfIdentityVoice)) {
                        TtsDiagnostics.recordRoleHitSource("自称身份");
                        noteDecision(segText, "自称身份=" + selfIdentityRole);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, selfIdentityVoice);
                        SEG_ROLE_HINTS.put(seg, selfIdentityRole);
                        resetAlternationPhaseForRole(selfIdentityRole, selfIdentityVoice);
                        noteKinshipSpeakerHint(segText, selfIdentityRole, selfIdentityVoice);
                        recordActiveSpeakerStrong(selfIdentityVoice, selfIdentityRole);
                        updateQuoteCarryAfterDialogue(segText, selfIdentityVoice, selfIdentityRole);
                        rememberSceneRoleForVoice(selfIdentityRole, selfIdentityVoice);
                        noteSegment(segText, prevText, selfIdentityRole, selfIdentityVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // fix107：自称线索（“闺女，相信爹爹的安排…”）优先于 AI 缓存/前句残留，避免男长辈台词分给女声
                String selfCueElderRole = looksLikeElderToDaughter(segText)
                        ? resolveElderRoleFromContext(ctx, prevText, nextText) : null;
                if (!isEmptyStr(selfCueElderRole)) {
                    String elderRole = selfCueElderRole;
                    if (!isEmptyStr(elderRole)) {
                        String elderVoice = resolveMappedVoiceForRole(ctx, elderRole);
                        if (isEmptyStr(elderVoice)) elderVoice = resolveRoleVoiceFromCache(ctx, swBook, elderRole);
                        if (!isEmptyStr(elderVoice)) {
                            TtsDiagnostics.recordRoleHitSource("自称线索-长辈");
                            noteDecision(segText, "自称线索（闺女/爹爹）=" + elderRole);
                            fB.setBoolean(seg, true);
                            fC.setBoolean(seg, false);
                            fE.set(seg, elderVoice);
                            SEG_ROLE_HINTS.put(seg, elderRole);
                            noteKinshipSpeakerHint(segText, elderRole, elderVoice);
                            recordActiveSpeakerStrong(elderVoice, elderRole);
                            updateQuoteCarryAfterDialogue(segText, elderVoice, elderRole);
                            rememberSceneRoleForVoice(elderRole, elderVoice);
                            noteSegment(segText, prevText, elderRole, elderVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                }

                // fix116：第一人称性别自称（“你娘我…”“老娘…”“为父…”）是确定性本地线索，
                // 优先级高于 AI 旧缓存/上一句残留，直接绑定到本书同性角色声线。
                String selfGenderCue = inferSelfGenderCue(segText);
                if (!isEmptyStr(selfGenderCue)) {
                    String cueRole = resolveRoleForSelfGenderCue(ctx, segText, prevText, nextText, selfGenderCue);
                    if (!isEmptyStr(cueRole)) {
                        String cueVoice = resolveMappedVoiceForRole(ctx, cueRole);
                        if (isEmptyStr(cueVoice)) cueVoice = resolveRoleVoiceFromCache(ctx, swBook, cueRole);
                        if (!isEmptyStr(cueVoice) && !speakerCueConflict(ctx, segText, cueRole, cueVoice)) {
                            TtsDiagnostics.recordRoleHitSource("自称线索-性别");
                            noteDecision(segText, "自称性别（" + selfGenderCue + "）=" + cueRole);
                            fB.setBoolean(seg, true);
                            fC.setBoolean(seg, false);
                            fE.set(seg, cueVoice);
                            SEG_ROLE_HINTS.put(seg, cueRole);
                            noteKinshipSpeakerHint(segText, cueRole, cueVoice);
                            recordActiveSpeakerStrong(cueVoice, cueRole);
                            pinPairWithAddressedRole(ctx, swBook, cueRole, segText);
                            updateQuoteCarryAfterDialogue(segText, cueVoice, cueRole);
                            rememberSceneRoleForVoice(cueRole, cueVoice);
                            noteSegment(segText, prevText, cueRole, cueVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                }

                // fix137：古风自称「秦某/魏某」优先于 AI 旧缓存、双人交替对和上下文正则
                String selfSurnameRole = inferSelfSurnameRole(segText);
                if (!isEmptyStr(selfSurnameRole)) {
                    String surnameVoice = resolveMappedVoiceForRole(ctx, selfSurnameRole);
                    if (isEmptyStr(surnameVoice)) surnameVoice = resolveRoleVoiceFromCache(ctx, swBook, selfSurnameRole);
                    if (!isEmptyStr(surnameVoice) && !speakerCueConflict(ctx, segText, selfSurnameRole, surnameVoice)) {
                        TtsDiagnostics.recordRoleHitSource("自称线索-姓氏");
                        noteDecision(segText, "自称姓氏=" + selfSurnameRole);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, surnameVoice);
                        SEG_ROLE_HINTS.put(seg, selfSurnameRole);
                        noteKinshipSpeakerHint(segText, selfSurnameRole, surnameVoice);
                        recordActiveSpeakerStrong(surnameVoice, selfSurnameRole);
                        pinPairWithAddressedRole(ctx, swBook, selfSurnameRole, segText);
                        updateQuoteCarryAfterDialogue(segText, surnameVoice, selfSurnameRole);
                        rememberSceneRoleForVoice(selfSurnameRole, surnameVoice);
                        noteSegment(segText, prevText, selfSurnameRole, surnameVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // fix142：自报名字线索（“启禀父皇母后，丽质见过寿…”→李丽质）。
                // 只在“名+自谦/请安动词”紧邻时采信，避免把称呼或普通词汇当人名。
                String selfGivenRole = inferSelfGivenNameRole(segText);
                if (!isEmptyStr(selfGivenRole)) {
                    String givenVoice = resolveMappedVoiceForRole(ctx, selfGivenRole);
                    if (isEmptyStr(givenVoice)) givenVoice = resolveRoleVoiceFromCache(ctx, swBook, selfGivenRole);
                    if (!isEmptyStr(givenVoice) && !speakerCueConflict(ctx, segText, selfGivenRole, givenVoice)) {
                        TtsDiagnostics.recordRoleHitSource("自称线索-名字");
                        noteDecision(segText, "自报名字=" + selfGivenRole);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, givenVoice);
                        SEG_ROLE_HINTS.put(seg, selfGivenRole);
                        noteKinshipSpeakerHint(segText, selfGivenRole, givenVoice);
                        recordActiveSpeakerStrong(givenVoice, selfGivenRole);
                        pinPairWithAddressedRole(ctx, swBook, selfGivenRole, segText);
                        updateQuoteCarryAfterDialogue(segText, givenVoice, selfGivenRole);
                        rememberSceneRoleForVoice(selfGivenRole, givenVoice);
                        noteSegment(segText, prevText, selfGivenRole, givenVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // fix172：第三人称昵称自称（“父皇，泰儿句句属实”“爹爹，寿儿不敢”）。
                // 放在 AI/前句旁白之前，直接锁说话人，并用紧邻旁白重建对话对，解决冷启动掉女声。
                String selfNickRole = resolveSelfNicknameRole(segText);
                if (isEmptyStr(selfNickRole)) {
                    selfNickRole = resolveChildKinshipSelfRole(segText, prevText, nextText);
                }
                if (!isEmptyStr(selfNickRole)) {
                    String nickVoice = resolveMappedVoiceForRole(ctx, selfNickRole);
                    if (isEmptyStr(nickVoice)) nickVoice = resolveRoleVoiceFromCache(ctx, swBook, selfNickRole);
                    if (!isEmptyStr(nickVoice) && !speakerCueConflict(ctx, segText, selfNickRole, nickVoice)) {
                        TtsDiagnostics.recordRoleHitSource("自称线索-昵称");
                        noteDecision(segText, "自称昵称=" + selfNickRole);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, nickVoice);
                        SEG_ROLE_HINTS.put(seg, selfNickRole);
                        noteKinshipSpeakerHint(segText, selfNickRole, nickVoice);
                        recordActiveSpeakerStrong(nickVoice, selfNickRole);
                        pinPairWithSelfContext(ctx, swBook, selfNickRole, segText, prevText, nextText);
                        updateQuoteCarryAfterDialogue(segText, nickVoice, selfNickRole);
                        rememberSceneRoleForVoice(selfNickRole, nickVoice);
                        noteSegment(segText, prevText, selfNickRole, nickVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // fix144：亲属称谓回指——“啊！父皇你…”从场景里已确认过的“父皇→李丽质”取值。
                // 放在 AI 滑窗之前：自报名字等强线索学到的称谓映射，不应被“看见父皇就猜李世民”的模型结果覆盖。
                if (isEmptyStr(explicitSpk) || ignoreExplicit) {
                    String kinRole = resolveKinshipVocativeRole(segText);
                    if (!isEmptyStr(kinRole)) {
                        String kinVoice = resolveKinshipVocativeVoice(ctx, swBook, segText, kinRole);
                        if (!isEmptyStr(kinVoice) && !isNarrationVoiceIdOrName(kinVoice)
                                && !speakerCueConflict(ctx, segText, kinRole, kinVoice)
                                && (isEmptyStr(selfCueElderRole) || selfCueElderRole.equals(kinRole))) {
                            TtsDiagnostics.recordRoleHitSource("亲属称谓回指");
                            noteDecision(segText, "亲属称谓回指=" + kinRole);
                            fB.setBoolean(seg, true);
                            fC.setBoolean(seg, false);
                            fE.set(seg, kinVoice);
                            SEG_ROLE_HINTS.put(seg, kinRole);
                            recordActiveSpeaker(kinVoice, kinRole);
                            updateQuoteCarryAfterDialogue(segText, kinVoice, kinRole);
                            noteSegment(segText, prevText, kinRole, kinVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                }

                // 0.5) 后台滑动窗口 AI 归因优先权：当并非高置信度行尾冒号引导（如「张三：」）时，
                //      允许已缓存的 AI 结果直接覆盖正则，纠偏受话人误抓与第一人称「我」。
                if (ctx != null && SlidingWindowSpeakerCache.isEnabled(ctx)
                        && (isEmptyStr(prevText) || !(prevText.endsWith("：") || prevText.endsWith(":")))) {
                    String swRawPrev = i == 0 ? prevCtxPara : "";
                    for (int ri = i - 1; ri >= 0; ri--) {
                        String rt = getSegText(segments, ri);
                        if (rt != null && !rt.trim().isEmpty()) { swRawPrev = rt.trim(); break; }
                    }
                    SlidingWindowSpeakerCache.Attribution swAttr =
                            SlidingWindowSpeakerCache.getCachedAttribution(ctx, swBook, swRawPrev, segText);
                    String swPreRole = swAttr == null ? "" : swAttr.speaker;
                    String swPreAddr = swAttr == null ? "" : swAttr.addressee;
                    // fix142：低置信度猜测且不在当前双人交替对里，直接弃权（以前无条件采纳，远景角色满天飞）
                    if (swAttr != null && !isEmptyStr(swPreRole)
                            && "low".equalsIgnoreCase(swAttr.confidence)
                            && !isRoleInCurrentPair(swPreRole)
                            && !SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(swPreRole)) {
                        TtsDiagnostics.recordRoleHitSource("弃权-AI低置信度");
                        SlidingWindowSpeakerCache.noteLowConfidence();
                        noteDecision(segText, "AI低置信度弃权=" + swPreRole);
                        swPreRole = "";
                        swPreAddr = "";
                    }
                    if (SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(swPreRole)) {
                        TtsDiagnostics.recordRoleHitSource("AI窗口-旁白");
                        fB.setBoolean(seg, false);
                        fC.setBoolean(seg, true);
                        fE.set(seg, null);
                        sLastDialogueText = segText;
                        continue;
                    } else if (!isEmptyStr(swPreRole)
                            && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(swPreRole)
                            && !isBarePronoun(swPreRole)
                            && !isSelfAddressedVocative(segText, swPreRole)
                            && !isGivenNameVocative(segText, swPreRole)) {
                        if (!SlidingWindowSpeakerCache.LABEL_SELF.equals(swPreRole)) {
                            String swTrusted = resolveTrustedRoleForVoice(ctx, swPreRole);
                            if (isEmptyStr(swTrusted)) {
                                // fix102：AI 缓存里可能残留旧版学到的库外名（如骂名/描述词），不给它音色
                                TtsDiagnostics.recordRoleHitSource("弃权-库外角色");
                                noteDecision(segText, "库外角色弃权=" + swPreRole);
                                swPreRole = "";
                            } else if (!swTrusted.equals(swPreRole)) {
                                swPreRole = swTrusted;
                            }
                            // fix142：AI 结果必须落地在当前句/前后文/当前交替对/最近若干段，否则视为幻觉弃权
                            if (!isEmptyStr(swPreRole) && !isAiSpeakerGrounded(swPreRole, prevText, segText, nextText)) {
                                TtsDiagnostics.recordRoleHitSource("弃权-AI脱离上下文");
                                SlidingWindowSpeakerCache.noteOutOfContext();
                                noteDecision(segText, "AI窗口角色不在近期上下文=" + swPreRole);
                                swPreRole = "";
                            }
                        }
                    }
                    if (!isEmptyStr(swPreRole)
                            && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(swPreRole)
                            && !isBarePronoun(swPreRole)
                            && !isSelfAddressedVocative(segText, swPreRole)
                            && !isGivenNameVocative(segText, swPreRole)) {
                        String swPreVoice = resolveRoleVoiceFromCache(ctx, swBook, swPreRole);
                        if (isEmptyStr(swPreVoice)) {
                            // 补救：走带缓存初始化 + 别名解析的映射查表，避免 19 次 AI 命中白白丢掉 18 次
                            swPreVoice = resolveMappedVoiceForRole(ctx, swPreRole);
                        }
                        if (isEmptyStr(swPreVoice)
                                && !SlidingWindowSpeakerCache.LABEL_SELF.equals(swPreRole)
                                && swPreRole.trim().length() >= 2) {
                            // fix70：AI 滑窗已识别出明确角色名（如 聂明 / 村西寡妇王）但角色库未绑定音色时，
                            // 走临时池分配并缓存稳定音色，不再直接丢弃退回默认对话音色。
                            swPreVoice = resolveTransientVoice(ctx, swPreRole.trim(), prevText, nextText);
                        }
                        if (!isEmptyStr(swPreVoice) && (speakerCueConflict(ctx, segText, swPreRole, swPreVoice)
                                || (!isEmptyStr(selfCueElderRole) && !selfCueElderRole.equals(swPreRole)))) {
                            noteDecision(segText, "自称线索冲突，拒绝AI窗口=" + swPreRole);
                            swPreVoice = "";
                        }
                        if (!isEmptyStr(swPreVoice)) {
                            TtsDiagnostics.recordRoleHitSource(
                                    SlidingWindowSpeakerCache.LABEL_SELF.equals(swPreRole) ? "AI窗口-第一人称" : "AI窗口-角色");
                            SlidingWindowSpeakerCache.noteApplied();
                            fB.setBoolean(seg, true);
                            fC.setBoolean(seg, false);
                            fE.set(seg, swPreVoice);
                            SEG_ROLE_HINTS.put(seg, swPreRole);
                            if (swAttr != null && "high".equalsIgnoreCase(swAttr.confidence)) {
                                noteKinshipSpeakerHint(segText, swPreRole, swPreVoice);
                            }
                            recordActiveSpeaker(swPreVoice, swPreRole);
                            updateQuoteCarryAfterDialogue(segText, swPreVoice, swPreRole);
                            rememberSceneRoleForVoice(swPreRole, swPreVoice);
                            if (!isEmptyStr(swPreAddr)
                                    && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(swPreAddr)
                                    && !SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(swPreAddr)
                                    && !swPreAddr.equals(swPreRole)
                                    && ((segText != null && segText.contains(stripBookPrefix(swPreAddr)))
                                        || (prevText != null && prevText.contains(stripBookPrefix(swPreAddr)))
                                        || (nextText != null && nextText.contains(stripBookPrefix(swPreAddr))))) {
                                DialogueSceneMemory.pinAddressee(swBook, segText, stripBookPrefix(swPreAddr));
                                noteDecision(segText, "AI窗口受话人=" + stripBookPrefix(swPreAddr));
                            }
                            noteSegment(segText, prevText, swPreRole, swPreVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        } else {
                            // 留证据：AI 命中了角色名但音色表里找不到，别再静默丢弃
                            TtsDiagnostics.recordRoleHitSource("AI窗口-未配音色");
                            noteDecision(segText, "AI窗口命中但无音色=" + swPreRole);
                        }
                    }
                }

                // 1) 按 Legado MD3 双向核对前文+后文，唯一命中分配表角色则强行覆盖
                String matchedRole = resolveSingleSpeakerFromContext(prevText, nextText);
                String mappedVoice = resolveMappedVoiceForRole(ctx, matchedRole);
                if (isEmptyStr(mappedVoice) && !TRANSIENT_ROLE_VOICES.isEmpty()) {
                    String transientKnown = resolveKnownTransientFromContext(prevText, nextText);
                    if (!isEmptyStr(transientKnown)) {
                        matchedRole = transientKnown;
                        mappedVoice = TRANSIENT_ROLE_VOICES.get(transientKnown);
                        if (!isEmptyStr(mappedVoice)) {
                            int cnt = TRANSIENT_ROLE_COUNTS.getOrDefault(transientKnown, 1) + 1;
                            TRANSIENT_ROLE_COUNTS.put(transientKnown, cnt);
                        }
                    }
                }
                if (!isEmptyStr(mappedVoice) && isSelfAddressedVocative(segText, matchedRole)) {
                    matchedRole = null;
                    mappedVoice = null;
                }
                if (!isEmptyStr(mappedVoice) && (speakerCueConflict(ctx, segText, matchedRole, mappedVoice)
                        || (!isEmptyStr(selfCueElderRole) && !selfCueElderRole.equals(matchedRole)))) {
                    noteDecision(segText, "自称线索冲突，拒绝上下文=" + matchedRole);
                    matchedRole = null;
                    mappedVoice = null;
                }
                if (!isEmptyStr(mappedVoice)) {
                    noteDecision(segText, "说话人推断=" + matchedRole + "（前/后文cue，取最近）");
                    rememberSceneRoleForVoice(matchedRole, mappedVoice);
noteSegment(segText, prevText, matchedRole, mappedVoice, swBook);
                    TtsDiagnostics.recordRoleHitSource(
                            KINSHIP_ANONYMOUS.matcher(matchedRole != null ? matchedRole : "").matches() ? "匿名称谓" : "专名表");
                    fB.setBoolean(seg, true);
                    fE.set(seg, mappedVoice);
                    fC.setBoolean(seg, false);
                    SEG_ROLE_HINTS.put(seg, matchedRole);
                    recordActiveSpeakerStrong(mappedVoice, matchedRole);
                    updateQuoteCarryAfterDialogue(segText, mappedVoice, matchedRole);
                    sLastDialogueText = segText;
                    continue;
                }

                // fix139：网文最常见的“X+动作描写。\n‘台词’”结构里，紧邻前一段旁白的句首主语往往就是下句说话人。
                // 这条线索只在前文没有明确说话动词、AI 也未命中时兜底，命中后能大幅减少主角台词掉进通用对话音色。
                // fix142：单段调用时 i==0，但 prevText 来自上一批旁白（prevFromLastNarration）。
                // 只在还没有建立双人交替对（冷启动/换场）时采信；已有配对时“旁白写A、下句B回答”
                // 的情况太多（如“李世民心动了…询问秦寿。‘三贯钱一个…’”），交给交替对/AI 更稳。
                boolean prevIsNarration = prevFromLastNarration && (sSpeakerA == null || sSpeakerB == null);
                if (i > 0) {
                    Object prevSegObj = segments.get(i - 1);
                    if (prevSegObj != null) {
                        try { prevIsNarration = !fB.getBoolean(prevSegObj); } catch (Throwable ignored) {}
                    }
                }
                String preNarrRole = prevIsNarration ? inferPrecedingNarrationSubject(prevText, segText) : null;
                if (!isEmptyStr(preNarrRole)) {
                    String preNarrVoice = resolveMappedVoiceForRole(ctx, preNarrRole);
                    if (isEmptyStr(preNarrVoice)) preNarrVoice = resolveRoleVoiceFromCache(ctx, swBook, preNarrRole);
                    if (isEmptyStr(preNarrVoice) && ctx != null) {
                        preNarrVoice = resolveTransientVoice(ctx, preNarrRole, prevText, segText);
                    }
                    if (!isEmptyStr(preNarrVoice) && !isNarrationVoiceIdOrName(preNarrVoice)
                            && (speakerCueConflict(ctx, segText, preNarrRole, preNarrVoice)
                            || (!isEmptyStr(selfCueElderRole) && !selfCueElderRole.equals(preNarrRole)))) {
                        noteDecision(segText, "前句旁白主语冲突，拒绝=" + preNarrRole);
                        preNarrRole = null;
                    }
                    if (!isEmptyStr(preNarrRole) && !isEmptyStr(preNarrVoice)) {
                        TtsDiagnostics.recordRoleHitSource("前句旁白主语");
                        noteDecision(segText, "前句旁白主语=" + preNarrRole);
                        rememberSceneRoleForVoice(preNarrRole, preNarrVoice);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, preNarrVoice);
                        SEG_ROLE_HINTS.put(seg, preNarrRole);
                        noteKinshipSpeakerHint(segText, preNarrRole, preNarrVoice);
                        recordActiveSpeaker(preNarrVoice, preNarrRole);
                        updateQuoteCarryAfterDialogue(segText, preNarrVoice, preNarrRole);
                        noteSegment(segText, prevText, preNarrRole, preNarrVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // 1.2) 第一人称规则兜底：若本书已绑定「我」专属音色且前句为第一人称引导句，
                //      不依赖 AI 滑窗即时回包也直接切到「我」，避免掉回通用对话音色。
                if (ctx != null && !isEmptyStr(swBook)) {
                    String selfVoiceRule = AudioPostProcessCallback.getBookSelfVoice(ctx, swBook);
                    if (!isEmptyStr(selfVoiceRule) && matchesFirstPersonSpeechCue(prevText)) {
                        TtsDiagnostics.recordRoleHitSource("规则-第一人称");
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, selfVoiceRule);
                        SEG_ROLE_HINTS.put(seg, SlidingWindowSpeakerCache.LABEL_SELF);
                        recordActiveSpeaker(selfVoiceRule);
                        updateQuoteCarryAfterDialogue(segText, selfVoiceRule, SlidingWindowSpeakerCache.LABEL_SELF);
                        noteSegment(segText, prevText, "第一人称（我）", selfVoiceRule, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // 1.5) 借鉴 Legado LocalCastGuesser：从紧邻引导语提取说话人，先查分配表再按性别/年龄动态挑池
                if (ignoreExplicit || isEmptyStr(explicitSpk)) {
                    String transientRole = guessTransientSpeakerName(prevText, nextText);
                    if (!isEmptyStr(transientRole)) {
                        String aliasedRole = resolveAliasToMainRole(ctx, transientRole);
                        if (!isEmptyStr(aliasedRole)) {
                            transientRole = aliasedRole;
                        }
                        String trustedTransient = resolveTrustedRoleForVoice(ctx, transientRole);
                        if (isEmptyStr(trustedTransient)) {
                            // fix102：库外/不成词的猜测（「程妖精单手」「车夫眼看慌」「王八羔子」）直接弃权
                            TtsDiagnostics.recordRoleHitSource("弃权-库外角色");
                            noteDecision(segText, "库外角色弃权=" + transientRole);
                            transientRole = null;
                        } else {
                            transientRole = trustedTransient;
                        }
                    }
                    if (!isEmptyStr(transientRole)) {
                        String transientVoice = resolveMappedVoiceForRole(ctx, transientRole);
                        if (isEmptyStr(transientVoice) && AudioPostProcessCallback.shouldUseAiAutoAssign(ctx)) {
                            StringBuilder batchCtx = new StringBuilder();
                            if (sLastNarrationText != null) batchCtx.append(sLastNarrationText).append(' ');
                            for (int bi = Math.max(0, i - 4); bi <= Math.min(n - 1, i + 2); bi++) {
                                String bt = getSegText(segments, bi);
                                if (bt != null && !bt.isEmpty()) batchCtx.append(bt).append(' ');
                            }
                            transientVoice = resolveTransientVoice(ctx, transientRole, prevText, nextText + " " + batchCtx.toString());
                        }
                        if (!isEmptyStr(transientVoice) && (speakerCueConflict(ctx, segText, transientRole, transientVoice)
                                || (!isEmptyStr(selfCueElderRole) && !selfCueElderRole.equals(transientRole)))) {
                            noteDecision(segText, "自称线索冲突，拒绝瞬时猜测=" + transientRole);
                            transientVoice = null;
                        }
                        if (!isEmptyStr(transientVoice)) {
                            TtsDiagnostics.recordRoleHitSource(
                                    KINSHIP_ANONYMOUS.matcher(transientRole).matches() ? "匿名称谓" : "临时池");
                            fB.setBoolean(seg, true);
                            fE.set(seg, transientVoice);
                            fC.setBoolean(seg, false);
                            SEG_ROLE_HINTS.put(seg, transientRole);
                            noteKinshipSpeakerHint(segText, transientRole, transientVoice);
                            recordActiveSpeaker(transientVoice, transientRole);
                            noteSegment(segText, prevText, transientRole, transientVoice, swBook);
                            updateQuoteCarryAfterDialogue(segText, transientVoice, transientRole);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                }

                // fix143：连续短感叹句是同一人连说（“120丈高度！”“200多丈爆炸范围！”“比炼铁炉还高的温度？”），
                // 不能按双人交替一人一句翻；假设旁白（“要是李世民…”）也不构成换人边界。
                if (isEmptyStr(explicitSpk) || ignoreExplicit) {
                    String preAltVoice = "";
                    String preAltRole = "";
                    String preAltSource = "";
                    boolean noAddressHere = !isAddressOrReportOpening(segText)
                            && isEmptyStr(findAddressedRoleInContext(segText));
                    if (noAddressHere) {
                        boolean prevNarrHypo = isHypotheticalNarration(prevText)
                                && (prevFromLastNarration || prevIsNarration);
                        if (prevNarrHypo && sSpeakerA != null && sSpeakerB != null
                                && !isEmptyStr(sLastPairSpeaker)
                                && (sLastPairSpeaker.equals(sSpeakerA) || sLastPairSpeaker.equals(sSpeakerB))) {
                            preAltVoice = sLastPairSpeaker;
                            preAltRole = preAltVoice.equals(sSpeakerA) ? sSpeakerRoleA : sSpeakerRoleB;
                            preAltSource = "假设旁白保持说话人";
                        }
                        if (isEmptyStr(preAltVoice)) {
                            String prevDlg = "";
                            boolean prevWasDialogue = false;
                            if (i > 0) {
                                try {
                                    Object pObj = segments.get(i - 1);
                                    prevWasDialogue = pObj != null && fB.getBoolean(pObj);
                                } catch (Throwable ignored) {}
                            }
                            if (prevWasDialogue) prevDlg = prevText;
                            else if (isEmptyStr(prevText)) prevDlg = sLastDialogueText;
                            if (!isEmptyStr(prevDlg) && looksLikeSameSpeakerExclamationRun(prevDlg, segText)
                                    && !isEmptyStr(sLastDialogueSpeaker)
                                    && !isNarrationVoiceIdOrName(sLastDialogueSpeaker)) {
                                preAltVoice = sLastDialogueSpeaker;
                                if (preAltVoice.equals(sSpeakerA) && !isEmptyStr(sSpeakerRoleA)) preAltRole = sSpeakerRoleA;
                                else if (preAltVoice.equals(sSpeakerB) && !isEmptyStr(sSpeakerRoleB)) preAltRole = sSpeakerRoleB;
                                else preAltRole = isConcreteCharacterRole(sLastDialogueRole) ? stripBookPrefix(sLastDialogueRole) : "";
                                preAltSource = "连续感叹保持说话人";
                            }
                        }
                    }
                    if (!isEmptyStr(preAltVoice)) {
                        TtsDiagnostics.recordRoleHitSource(preAltSource);
                        noteDecision(segText, preAltSource + "=" + preAltRole);
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, false);
                        fE.set(seg, preAltVoice);
                        if (!isEmptyStr(preAltRole)) SEG_ROLE_HINTS.put(seg, preAltRole);
                        recordActiveSpeaker(preAltVoice, preAltRole);
                        updateQuoteCarryAfterDialogue(segText, preAltVoice, preAltRole);
                        noteSegment(segText, prevText, preAltRole, preAltVoice, swBook);
                        sLastDialogueText = segText;
                        continue;
                    }
                }

                // 2) 若无显式音色且无前文说话引导语：
                //    - 若是应答句（如“是！师父。”），优先切给上句点名对象或交替对另一方；
                //    - 若是跨段未闭合长引语，延续上段音色；
                //    - 若本身是完整双引号对白，优先按双人交替 [A↔B] 接续或保留为对话，不误降成旁白。
                if (isEmptyStr(explicitSpk) && !PREV_SPEECH_CUE.matcher(prevText).matches()) {
                    if (sQuoteCarrySpeaker != null && !startsWithOpenQuote(segText)) {
                        fB.setBoolean(seg, true);
                        fE.set(seg, sQuoteCarrySpeaker);
                        fC.setBoolean(seg, false);
                        if (sQuoteCarryRole != null && !sQuoteCarryRole.isEmpty()) {
                            SEG_ROLE_HINTS.put(seg, sQuoteCarryRole);
                        }
                        sLastDialogueSpeaker = sQuoteCarrySpeaker;
                        sLastDialogueRole = sQuoteCarryRole;
                    sLastDialogueRole = sQuoteCarryRole;
                        if (countCloseQuotes(segText) >= countOpenQuotes(segText)) {
                            sQuoteCarrySpeaker = null;
                            sQuoteCarryRole = null;
                        }
                        sLastDialogueText = segText;
                        continue;
                    }
                    if (isDeferentialReply(segText)) {
                        String addressedRole = resolveAddressedRoleFromText(sLastDialogueText, null);
                        DialogueSceneMemory.Turn lastMem = DialogueSceneMemory.lastTurn(swBook);
                        if (isEmptyStr(addressedRole) && lastMem != null) {
                            if (!isEmptyStr(lastMem.addressee)) addressedRole = lastMem.addressee;
                            else if (!isEmptyStr(lastMem.speaker)
                                    && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(lastMem.speaker)) {
                                addressedRole = lastMem.speaker;
                            }
                        }
                        String addressedVoice = !isEmptyStr(addressedRole) ? resolveMappedVoiceForRole(ctx, addressedRole) : null;
                        if (!isEmptyStr(addressedVoice)) {
                            fB.setBoolean(seg, true);
                            fE.set(seg, addressedVoice);
                            fC.setBoolean(seg, false);
                            SEG_ROLE_HINTS.put(seg, addressedRole);
                            recordActiveSpeaker(addressedVoice, addressedRole);
                            if (lastMem != null && !isEmptyStr(lastMem.speaker)
                                    && !lastMem.speaker.equals(stripBookPrefix(addressedRole))) {
                                DialogueSceneMemory.pinAddressee(swBook, segText, stripBookPrefix(lastMem.speaker));
                            }
                            noteSegment(segText, prevText, addressedRole, addressedVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                    }
                    if (ctx != null && SlidingWindowSpeakerCache.isEnabled(ctx)) {
                        String swRawPrev2 = i == 0 ? prevCtxPara : "";
                        for (int ri = i - 1; ri >= 0; ri--) {
                            String rt = getSegText(segments, ri);
                            if (rt != null && !rt.trim().isEmpty()) { swRawPrev2 = rt.trim(); break; }
                        }
                        SlidingWindowSpeakerCache.Attribution cachedAttr =
                                SlidingWindowSpeakerCache.getCachedAttribution(ctx, swBook, swRawPrev2, segText);
                        String cachedRole = cachedAttr == null ? "" : cachedAttr.speaker;
                        String cachedAddr = cachedAttr == null ? "" : cachedAttr.addressee;
                        // fix142：同一套信任闸门（低置信度 / 不在近期上下文）在第二次读取时也必须生效
                        if (cachedAttr != null && !isEmptyStr(cachedRole)
                                && "low".equalsIgnoreCase(cachedAttr.confidence)
                                && !isRoleInCurrentPair(cachedRole)
                                && !SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(cachedRole)) {
                            TtsDiagnostics.recordRoleHitSource("弃权-AI低置信度");
                            SlidingWindowSpeakerCache.noteLowConfidence();
                            cachedRole = "";
                            cachedAddr = "";
                        }
                        if (SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(cachedRole)) {
                            fB.setBoolean(seg, false);
                            fC.setBoolean(seg, true);
                            fE.set(seg, null);
                            sLastDialogueText = segText;
                            continue;
                        } else if (!isEmptyStr(cachedRole)
                                && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(cachedRole)
                                && !isBarePronoun(cachedRole)
                                && !isSelfAddressedVocative(segText, cachedRole)
                                && !isGivenNameVocative(segText, cachedRole)) {
                            String cachedTrusted = resolveTrustedRoleForVoice(ctx, cachedRole);
                            if (isEmptyStr(cachedTrusted)) {
                                TtsDiagnostics.recordRoleHitSource("弃权-库外角色");
                                cachedRole = "";
                            } else {
                                cachedRole = cachedTrusted;
                            }
                            if (!isEmptyStr(cachedRole)
                                    && !SlidingWindowSpeakerCache.LABEL_SELF.equals(cachedRole)
                                    && !isAiSpeakerGrounded(cachedRole, prevText, segText, nextText)) {
                                TtsDiagnostics.recordRoleHitSource("弃权-AI脱离上下文");
                                SlidingWindowSpeakerCache.noteOutOfContext();
                                noteDecision(segText, "AI窗口角色不在近期上下文=" + cachedRole);
                                cachedRole = "";
                            }
                        }
                        if (!isEmptyStr(cachedRole)
                                && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(cachedRole)
                                && !isBarePronoun(cachedRole)
                                && !isSelfAddressedVocative(segText, cachedRole)
                                && !isGivenNameVocative(segText, cachedRole)) {
                            String cachedVoice = resolveRoleVoiceFromCache(ctx, swBook, cachedRole);
                            // fix120：当前双人交替对已明确时，短应答的 AI 滑窗结果若指向配对外角色
                            // 且前后文没有点到该角色名，放弃这次 AI 结果，交给下面的交替对按 A↔B 走，
                            // 避免“这…/啊？”被切成第三个甚至第四个人。
                            if (!isEmptyStr(cachedVoice) && sSpeakerA != null && sSpeakerB != null) {
                                String cr = stripBookPrefix(cachedRole);
                                boolean inPair = (!isEmptyStr(sSpeakerRoleA) && cr.equals(sSpeakerRoleA))
                                        || (!isEmptyStr(sSpeakerRoleB) && cr.equals(sSpeakerRoleB));
                                boolean mentioned = (prevText != null && prevText.contains(cr))
                                        || (nextText != null && nextText.contains(cr));
                                if (!inPair && !mentioned && isShortNeutralReply(segText)) {
                                    TtsDiagnostics.recordRoleHitSource("弃权-短应答不属于当前配对");
                                    cachedRole = "";
                                    cachedVoice = null;
                                }
                            }
                            if (!isEmptyStr(cachedRole) && !isEmptyStr(cachedVoice)) {
                                SlidingWindowSpeakerCache.noteApplied();
                                fB.setBoolean(seg, true);
                                fC.setBoolean(seg, false);
                                fE.set(seg, cachedVoice);
                                SEG_ROLE_HINTS.put(seg, cachedRole);
                                recordActiveSpeaker(cachedVoice, cachedRole);
                                updateQuoteCarryAfterDialogue(segText, cachedVoice, cachedRole);
                                if (!isEmptyStr(cachedAddr)
                                        && !SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(cachedAddr)
                                        && !SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(cachedAddr)
                                        && !cachedAddr.equals(cachedRole)) {
                                    DialogueSceneMemory.pinAddressee(swBook, segText, stripBookPrefix(cachedAddr));
                                }
                                noteSegment(segText, prevText, cachedRole, cachedVoice, swBook);
                                sLastDialogueText = segText;
                                continue;
                            }
                        }
                    }
                    // fix171：第三方群体自称（“我们倭国人…”）先独立成瞬时空角色，不能继续套旧双人配对。
                    String groupRole = inferGroupSelfRole(segText);
                    if (!isEmptyStr(groupRole)) {
                        String groupVoice = resolveMappedVoiceForRole(ctx, groupRole);
                        if (isEmptyStr(groupVoice) && ctx != null) {
                            groupVoice = resolveTransientVoice(ctx, groupRole, prevText, segText);
                        }
                        if (!isEmptyStr(groupVoice) && !isNarrationVoiceIdOrName(groupVoice)) {
                            TtsDiagnostics.recordRoleHitSource("群体自称=" + groupRole);
                            noteDecision(segText, "群体自称=" + groupRole);
                            fB.setBoolean(seg, true);
                            fC.setBoolean(seg, false);
                            fE.set(seg, groupVoice);
                            SEG_ROLE_HINTS.put(seg, groupRole);
                            noteSegment(segText, prevText, groupRole, groupVoice, swBook);
                            sLastDialogueText = segText;
                            continue;
                        }
                        // 即使瞬时池没给到音色，也不能退回旧双人配对硬套主角。
                        sPairInterruptedByThird = true;
                    }
                    // fix120：共用音色会让 voiceRoleIsUnique=false，但配对槽位已经明确角色时也算确认，
                    // 否则真实双人对话会被弃权成通用兜底，随机切出第三、第四个音色。
                    boolean altConfirmed = (voiceRoleIsUnique(sSpeakerA) || !isEmptyStr(sSpeakerRoleA))
                            && (voiceRoleIsUnique(sSpeakerB) || !isEmptyStr(sSpeakerRoleB));
                    boolean altAbstain = sSpeakerA == null || sSpeakerB == null
                            || shouldAbstainAlternation(countRecentSceneSpeakers(),
                                    sLastDialogueSpeaker != null, altConfirmed,
                                    sPairInterruptedByThird);
                    String altVoice = null;
                    if (!altAbstain) {
                        // fix101：相位以"配对成员里谁说的上一句"为准；夹进路人句不会把 A/B 反过来
                        String ref = !isEmptyStr(sLastPairSpeaker)
                                && (sLastPairSpeaker.equals(sSpeakerA) || sLastPairSpeaker.equals(sSpeakerB))
                                ? sLastPairSpeaker : sLastDialogueSpeaker;
                        if (ref != null && ref.equals(sSpeakerA)) {
                            altVoice = sSpeakerB;
                        } else if (ref != null && ref.equals(sSpeakerB)) {
                            altVoice = sSpeakerA;
                        } else {
                            altVoice = sSpeakerA;
                        }
                    }
                    String altRole = "";
                    if (!altAbstain) {
                        // fix120：优先使用配对槽位自己记录的角色名。共用音色时 roleNameForVoice()
                        // 可能被 sQuoteCarryRole / 上一次场景角色影响，把秦电的台词标成秦寿；
                        // 槽位角色是在建立配对时绑定的，不会串。
                        if (!isEmptyStr(altVoice) && altVoice.equals(sSpeakerA) && !isEmptyStr(sSpeakerRoleA)) {
                            altRole = sSpeakerRoleA;
                        } else if (!isEmptyStr(altVoice) && altVoice.equals(sSpeakerB) && !isEmptyStr(sSpeakerRoleB)) {
                            altRole = sSpeakerRoleB;
                        } else {
                            // fix156：配对槽位没有角色名时，不能拿音色 ID 反查角色名来填。
                            // 通用对话发音人可能恰好和某角色同 ID，反查会造出伪角色并写坏后续归属。
                            altRole = "";
                        }
                    }
                    // fix128：称呼 A、句中提到 B 时先切到 B（如“恪哥儿……丽质……”是丽质在说）。
                    if (!altAbstain) {
                        String nameCueRole = resolvePairSpeakerFromNameCues(segText);
                        if (!isEmptyStr(nameCueRole)) {
                            if (nameCueRole.equals(stripBookPrefix(sSpeakerRoleA))) {
                                altRole = sSpeakerRoleA;
                                altVoice = sSpeakerA;
                            } else if (nameCueRole.equals(stripBookPrefix(sSpeakerRoleB))) {
                                altRole = sSpeakerRoleB;
                                altVoice = sSpeakerB;
                            }
                        }
                    }
                    if (!altAbstain && !isEmptyStr(altRole)
                            && (isSelfAddressedVocative(segText, altRole) || isGivenNameVocative(segText, altRole))) {
                        // fix170：短称呼句（“将军，差不多残了！”“秦将军，刘某的案子…”）里被叫到的人不是说话人。
                        // 若当前是完整双人交替对，直接反推给另一人，而不是弃权掉进通用女声；其余情况仍保守弃权。
                        String otherVoice = !isEmptyStr(altVoice) && altVoice.equals(sSpeakerA) ? sSpeakerB : sSpeakerA;
                        String otherRole = isCompleteAlternationPair(sSpeakerA, sSpeakerB) ? pairRoleForSpeaker(otherVoice) : "";
                        boolean canInvert = !isEmptyStr(otherVoice) && !isEmptyStr(otherRole)
                                && !otherVoice.equals(altVoice) && !otherRole.equals(altRole)
                                && !isNarrationVoiceIdOrName(otherVoice)
                                && !isSelfAddressedVocative(segText, otherRole) && !isGivenNameVocative(segText, otherRole)
                                && !speakerCueConflict(ctx, segText, otherRole, otherVoice)
                                && (isEmptyStr(selfCueElderRole) || selfCueElderRole.equals(otherRole));
                        if (canInvert) {
                            altVoice = otherVoice;
                            altRole = otherRole;
                            TtsDiagnostics.recordRoleHitSource("称呼反推-双人交替");
                        } else {
                            altAbstain = true;
                            TtsDiagnostics.recordRoleHitSource("弃权-交替对命中称呼对象");
                        }
                    }
                    if (!altAbstain && (speakerCueConflict(ctx, segText, altRole, altVoice)
                            || (!isEmptyStr(selfCueElderRole) && !selfCueElderRole.equals(altRole)))) {
                        altAbstain = true;
                        TtsDiagnostics.recordRoleHitSource("弃权-交替对与自称冲突");
                    }
                    if (!altAbstain) {
                        if (isEmptyStr(altRole)) altRole = "交替对另一人";
                        TtsDiagnostics.recordRoleHitSource("命中-双人交替");
                        noteDecision(segText, "双人交替对切给 " + altRole);
                        noteSegment(segText, prevText, altRole, altVoice, swBook);
                        fB.setBoolean(seg, true);
                        fE.set(seg, altVoice);
                        fC.setBoolean(seg, false);
                        // fix128：此前只写 fE 没写角色提示，日志显示“对话 → 音色”，角色名丢失且被误计为通用回退。
                        if (isConcreteCharacterRole(altRole)) SEG_ROLE_HINTS.put(seg, altRole);
                        recordActiveSpeaker(altVoice, altRole);
                        updateQuoteCarryAfterDialogue(segText, altVoice, altRole);
                        sLastDialogueText = segText;
                        continue;
                    }
                    // 弃权也要留证据，否则线上只看到"默认音色"，不知道是没命中还是主动放弃
                    if (sSpeakerA != null && sSpeakerB != null) {
                        if (sLastDialogueSpeaker == null) {
                            TtsDiagnostics.recordRoleHitSource("弃权-没有前句说话人");
                        } else if (sPairInterruptedByThird) {
                            TtsDiagnostics.recordRoleHitSource("弃权-交替对被第三人打断");
                        } else if (countRecentSceneSpeakers() >= 6) {
                            TtsDiagnostics.recordRoleHitSource("弃权-同场景6+音色或角色");
                        } else if (!altConfirmed) {
                            TtsDiagnostics.recordRoleHitSource("弃权-A/B有不确认音色");
                        }
                    }
                    boolean quotedSpeech = segText != null && (startsWithOpenQuote(segText) || (countOpenQuotes(segText) > 0 && countCloseQuotes(segText) > 0))
                            && segText.trim().length() >= 2;
                    if (quotedSpeech) {
                        // fix90：即将掉回通用兜底前，先回看紧跟的后置旁白句首主语（如「秦寿悲戚戚吟出一首…」）
                        String postRole = extractLeadingNarrationSubjectAny(nextText);
                        String postVoice = !isEmptyStr(postRole) ? resolveRoleVoiceFromCache(ctx, swBook, postRole) : null;
                        if (!isEmptyStr(postRole) && isEmptyStr(postVoice) && ctx != null) {
                            postVoice = resolveMappedVoiceForRole(ctx, postRole);
                            if (isEmptyStr(postVoice)) postVoice = resolveTransientVoice(ctx, postRole, prevText, segText);
                        }
                        if (!isEmptyStr(postVoice) && !isNarrationVoiceIdOrName(postVoice)
                                && !speakerCueConflict(ctx, segText, postRole, postVoice)
                                && (isEmptyStr(selfCueElderRole) || selfCueElderRole.equals(postRole))) {
                            TtsDiagnostics.recordRoleHitSource("后置旁白回看");
                            noteDecision(segText, "后置旁白回看给 " + postRole);
                            rememberSceneRoleForVoice(postRole, postVoice);
                            noteSegment(segText, prevText, postRole, postVoice, swBook);
                            fB.setBoolean(seg, true);
                            fE.set(seg, postVoice);
                            fC.setBoolean(seg, false);
                            SEG_ROLE_HINTS.put(seg, postRole);
                            recordActiveSpeaker(postVoice, postRole);
                            updateQuoteCarryAfterDialogue(segText, postVoice, postRole);
                            sUnclosedGenericDialogue = false;
                            sLastDialogueText = segText;
                            continue;
                        }
                        fB.setBoolean(seg, true);
                        fC.setBoolean(seg, true);
                        fE.set(seg, null);
                        sUnclosedGenericDialogue = computeQuoteStackBalance(segText) > 0;
                        sLastDialogueText = segText;
                        continue;
                    }
                    TtsDiagnostics.recordRoleHitSource("未命中旁白");
                    noteDecision(segText, "未命中，退回旁白");
                    fB.setBoolean(seg, false);
                    fC.setBoolean(seg, true);
                    fE.set(seg, null);
                }
                String finalSpk = (String) fE.get(seg);
                if (finalSpk != null && !finalSpk.isEmpty()) {
                    updateQuoteCarryAfterDialogue(segText, finalSpk, SEG_ROLE_HINTS.get(seg));
                    // 走宿主原生/全离线等分支时前面没有记过，这里补一笔，保证诊断页能看到
                    noteSegment(segText, prevText, SEG_ROLE_HINTS.get(seg), finalSpk, swBook);
                }
            } catch (Throwable t) {
                recordAttrErrorRateLimited("归属异常", swBook, t);
            }
        }
        // 块级补位：宿主切出来的连续对话块里，只要块内有 1~2 个已定说话人，
        // 就把中间没定的按交替补齐；一块里出现 3 种以上音色（真群戏）不补。
        // 放在整个逐句循环之后做，是因为块首往往没有提示词、块尾才有（"XX道"），
        // 逐句扫描时拿不到后面的锚点，只能等这一轮全扫完再回头填。
        try {
            fillDialogueRuns(segments, ctx, swBook);
        } catch (Throwable t) {
            recordAttrErrorRateLimited("块级补位异常", swBook, t);
        }
        STATE_VERSION.incrementAndGet();
    }

    /**
     * 对白块补位（纯函数，单测直接钉）：voices[i] 为该块第 i 句当前音色，null/空 = 未定。
     *
     * <ul>
     *   <li>块内已出现 ≥3 种不同音色 → 真群戏，原样返回，一个字都不碰；</li>
     *   <li>块内 2 种 → 在这 2 种之间交替，向前向后都补；</li>
     *   <li>块内 1 种 → 与块外另一个确认说话人（alt）交替；alt 缺失就整块归这一种；</li>
     *   <li>块内全空 → 用 anchor 起头，有 alt 则两者交替，没有 alt 就整块归 anchor。</li>
     * </ul>
     */
    static String[] planDialogueRunFill(String[] voices, String anchor, String alt) {
        return planDialogueRunFill(voices, anchor, alt, false);
    }

    /**
     * @param anchorAtTail true 表示 anchor 来自"块后面那句提示词"（……。侯军道），
     *                     此时应当从块尾往前补，让最后一句正好落在 anchor 上。
     */
    static String[] planDialogueRunFill(String[] voices, String anchor, String alt, boolean anchorAtTail) {
        if (voices == null || voices.length == 0) return voices;
        java.util.LinkedHashSet<String> distinct = new java.util.LinkedHashSet<>();
        for (String v : voices) if (!isEmptyStr(v)) distinct.add(v);
        if (distinct.size() >= 3) return voices.clone();

        String first;
        String second = null;
        if (distinct.size() == 2) {
            java.util.Iterator<String> it = distinct.iterator();
            first = it.next();
            second = it.next();
        } else if (distinct.size() == 1) {
            first = distinct.iterator().next();
            if (!isEmptyStr(alt) && !alt.equals(first)) second = alt;
        } else {
            if (isEmptyStr(anchor)) return voices.clone();
            first = anchor;
            if (!isEmptyStr(alt) && !alt.equals(first)) second = alt;
        }

        String[] out = voices.clone();
        int lastKnown = -1;
        for (int i = 0; i < out.length; i++) if (!isEmptyStr(out[i])) lastKnown = i;

        if (lastKnown < 0) {
            if (anchorAtTail) {
                String cur = first;
                for (int i = out.length - 1; i >= 0; i--) {
                    out[i] = cur;
                    cur = alternateOf(cur, first, second);
                }
            } else {
                String cur = first;
                for (int i = 0; i < out.length; i++) {
                    out[i] = cur;
                    cur = alternateOf(cur, first, second);
                }
            }
            return out;
        }

        String cur = out[lastKnown];
        for (int i = lastKnown + 1; i < out.length; i++) {
            if (!isEmptyStr(out[i])) {
                cur = out[i];
                continue;
            }
            cur = alternateOf(cur, first, second);
            out[i] = cur;
        }
        cur = out[lastKnown];
        for (int i = lastKnown - 1; i >= 0; i--) {
            if (!isEmptyStr(out[i])) {
                cur = out[i];
                continue;
            }
            cur = alternateOf(cur, first, second);
            out[i] = cur;
        }
        return out;
    }

    static String alternateOf(String cur, String first, String second) {
        if (isEmptyStr(second) || first == null) return first;
        return first.equals(cur) ? second : first;
    }


    /** 与 anchor 不同的另一个"确认过的"说话人，用作块内交替的第二候选；找不到就返回 null。 */
    private static String otherConfirmedSpeaker(String anchor) {
        if (!isEmptyStr(sSpeakerA) && !sSpeakerA.equals(anchor) && voiceRoleIsUnique(sSpeakerA)) return sSpeakerA;
        if (!isEmptyStr(sSpeakerB) && !sSpeakerB.equals(anchor) && voiceRoleIsUnique(sSpeakerB)) return sSpeakerB;
        if (!isEmptyStr(sQuoteCarrySpeaker) && !sQuoteCarrySpeaker.equals(anchor)) return sQuoteCarrySpeaker;
        if (!isEmptyStr(sLastDialogueSpeaker) && !sLastDialogueSpeaker.equals(anchor)) return sLastDialogueSpeaker;
        return null;
    }


    /**
     * 这个音色是否只对应一个角色。书里两人共用一个兜底音色时，roleNameForVoice() 只会
     * 返回排在前面的那个 key，拿它当"已确认说话人"会让交替直接切错人，也会让日志串名。
     */
    static boolean voiceRoleIsUnique(String voice) {
        if (isEmptyStr(voice)) return false;
        if (voiceRoleIsUniqueInMap(sVoicePairByPureName, voice)) return true;
        java.util.Set<String> pureMatches = collectPureRoleNamesForVoice(sVoicePairByPureName, voice);
        if (pureMatches.size() > 1) return false;
        // 表还没加载出来时无从判断唯一性，退回旧行为：能反查到角色名就算确认
        return !isEmptyStr(roleNameForVoice(voice));
    }

    static java.util.Set<String> collectPureRoleNamesForVoice(Map<String, String> map, String voice) {
        java.util.Set<String> names = new java.util.TreeSet<>();
        if (map == null || isEmptyStr(voice)) return names;
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (voice.equals(e.getValue()) && !isEmptyStr(e.getKey())) {
                String pure = stripBookRolePrefix(e.getKey());
                if (!isEmptyStr(pure)) names.add(pure);
            }
        }
        return names;
    }

    static boolean voiceRoleIsUniqueInMap(Map<String, String> map, String voice) {
        return collectPureRoleNamesForVoice(map, voice).size() == 1;
    }

    /** 生产入口：锚点/第二候选都从当前交替状态里取，块尾锚点标记只对本批第一块生效。 */
    static void fillDialogueRuns(List<?> segments, Context ctx, String book) {
        if (segments == null || segments.size() < 2) return;
        Object probe = segments.get(0);
        if (probe == null) return;
        String anchor;
        String anchorRole;
        if (!isEmptyStr(sQuoteCarrySpeaker)) {
            anchor = sQuoteCarrySpeaker;
            anchorRole = isConcreteCharacterRole(sQuoteCarryRole) ? stripBookPrefix(sQuoteCarryRole) : "";
        } else {
            anchor = sLastDialogueSpeaker;
            anchorRole = isConcreteCharacterRole(sLastDialogueRole) ? stripBookPrefix(sLastDialogueRole) : "";
        }
        String alt = otherConfirmedSpeaker(anchor);
        String altRole = confirmedRoleForSpeakerSource(alt);
        boolean tailAnchor = !isEmptyStr(sQuoteCarrySpeaker) && sQuoteCarrySpeaker.equals(anchor);
        fillDialogueRunsCore(segments, probe.getClass(), ctx, book,
                anchor, anchorRole, alt, altRole, tailAnchor);
    }

    /** fix160：按 otherConfirmedSpeaker 的优先级，只取该来源上记录的角色，不做音色 ID 反查。 */
    private static String confirmedRoleForSpeakerSource(String spk) {
        if (isEmptyStr(spk)) return "";
        if (!isEmptyStr(sSpeakerA) && sSpeakerA.equals(spk)) {
            return isConcreteCharacterRole(sSpeakerRoleA) ? stripBookPrefix(sSpeakerRoleA) : "";
        }
        if (!isEmptyStr(sSpeakerB) && sSpeakerB.equals(spk)) {
            return isConcreteCharacterRole(sSpeakerRoleB) ? stripBookPrefix(sSpeakerRoleB) : "";
        }
        if (!isEmptyStr(sQuoteCarrySpeaker) && sQuoteCarrySpeaker.equals(spk)) {
            return isConcreteCharacterRole(sQuoteCarryRole) ? stripBookPrefix(sQuoteCarryRole) : "";
        }
        if (!isEmptyStr(sLastDialogueSpeaker) && sLastDialogueSpeaker.equals(spk)) {
            return isConcreteCharacterRole(sLastDialogueRole) ? stripBookPrefix(sLastDialogueRole) : "";
        }
        return "";
    }

    /**
     * 把 planDialogueRunFill 的结果落到宿主段落对象上（只回写原本没有音色的句子）。
     * <p>块的定义：按顺序连续的对话段，中间可以夹任意多段 ≤60 字短旁白——小说最常见就是
     * "你说一句、来句'侯军冷笑'、我回一句"，要求中间不能有旁白的话每块都只有 1 句，块级交替永不触发。
     * 遇到章名、长旁白（>60 字）就断开。</p>
     *
     * @return 实际补位的句数（便于单测断言）
     */
    static int fillDialogueRunsCore(List<?> segments, Class<?> segClass, Context ctx, String book,
                                    String anchor, String alt, boolean tailAnchor) {
        return fillDialogueRunsCore(segments, segClass, ctx, book, anchor, "", alt, "", tailAnchor);
    }

    static int fillDialogueRunsCore(List<?> segments, Class<?> segClass, Context ctx, String book,
                                    String anchor, String anchorRole, String alt, String altRole,
                                    boolean tailAnchor) {
        if (segments == null || segments.size() < 2 || segClass == null) return 0;
        SegmentFields fields = getSegmentFields(segClass);
        if (fields == null) return 0;
        int filledCount = 0;
        int n = segments.size();
        int i = 0;
        while (i < n) {
            int start = -1;
            while (i < n) {
                if (isDialogueSeg(fields, segments.get(i))) {
                    start = i;
                    break;
                }
                i++;
            }
            if (start < 0) return filledCount;
            java.util.List<Integer> idx = new java.util.ArrayList<>();
            idx.add(start);
            int cursor = start + 1;
            while (cursor < n) {
                Object s = segments.get(cursor);
                if (isDialogueSeg(fields, s)) {
                    idx.add(cursor);
                    cursor++;
                    continue;
                }
                if (shortNarrationGap(fields, segments, cursor)) {
                    // 短旁白后面那句对话本身也要进块：只 cursor++ 会把它整句漏掉，
                    // 还会让后面所有句子的交替奇偶错位（张冠李戴）。
                    idx.add(cursor + 1);
                    cursor += 2;
                    continue;
                }
                break;
            }
            i = Math.max(cursor, start + 1);
            int len = idx.size();
            if (len < 2) continue;
            String[] voices = new String[len];
            for (int k = 0; k < len; k++) {
                Object s = segments.get(idx.get(k));
                try {
                    // ignoreExplicit=true 表示宿主给的这个说话人已经被主循环否决过，
                    // 不能当"已确认"塞进 distinct，否则要么误判成 3 人群戏整块放弃，要么拿错人当锚点。
                    boolean ign = fields.ignoreExplicit.getBoolean(s);
                    Object v = fields.explicitSpeaker.get(s);
                    voices[k] = (!ign && v instanceof String) ? (String) v : null;
                } catch (Throwable ignored) {}
            }
            // fix160：块内已有段落的角色提示按音色收集成证据；同音色不同角色记冲突，绝不猜。
            Map<String, String> blockRoleEvidence = new HashMap<>();
            for (int k = 0; k < len; k++) {
                if (isEmptyStr(voices[k])) continue;
                Object s = segments.get(idx.get(k));
                String role = concreteRoleHintForSegment(fields, s);
                if (isEmptyStr(role)) continue;
                String old = blockRoleEvidence.get(voices[k]);
                if (old == null) blockRoleEvidence.put(voices[k], role);
                else if (!old.equals(role)) blockRoleEvidence.put(voices[k], DialogueFillPlanner.CONFLICT);
            }
            DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(voices, blockRoleEvidence,
                    anchor, anchorRole, alt, altRole, tailAnchor);
            String[] filled = plan.voices;
            tailAnchor = false;   // 块尾锚点只认第一块，不能跨块泄漏
            for (int k = 0; k < len; k++) {
                if (!isEmptyStr(voices[k]) || isEmptyStr(filled[k])) continue;
                Object s = segments.get(idx.get(k));
                try {
                    fields.explicitSpeaker.set(s, filled[k]);
                    fields.ignoreExplicit.setBoolean(s, false);
                    fields.dialogue.setBoolean(s, true);
                    String role = plan.roles != null && k < plan.roles.length ? plan.roles[k] : "";
                    if (!isEmptyStr(role)) SEG_ROLE_HINTS.put(s, role);
                    // 上文必须传：RoleCorrectionStore 对 <8 字的短句靠 prevText 末 8 字做锚点，
                    // 传空串会让这些补位句在"最近 20 句"里纠正时失去上文。
                    int pos = idx.get(k);
                    String prevText = "";
                    if (pos > 0) {
                        Object pv = fields.text.get(segments.get(pos - 1));
                        if (pv instanceof String) prevText = (String) pv;
                    }
                    TtsDiagnostics.recordRoleHitSource("命中-对白块补位");
                    noteSegment((String) fields.text.get(s), prevText, role, filled[k], book);
                    filledCount++;
                } catch (Throwable ignored) {}
            }
            if (!isEmptyStr(filled[len - 1])) anchor = filled[len - 1];
            alt = otherConfirmedSpeaker(anchor);
        }
        return filledCount;
    }

    private static String concreteRoleHintForSegment(SegmentFields fields, Object seg) {
        if (seg == null) return "";
        String role = SEG_ROLE_HINTS.get(seg);
        if (!isConcreteCharacterRole(role) && fields.hostRoleTag != null) {
            try {
                Object tag = fields.hostRoleTag.get(seg);
                if (tag instanceof String) role = (String) tag;
            } catch (Throwable ignored) {}
        }
        return isConcreteCharacterRole(role) ? stripBookPrefix(role) : "";
    }

    private static boolean isDialogueSeg(SegmentFields fields, Object seg) {
        if (seg == null || fields == null) return false;
        try {
            return fields.dialogue.getBoolean(seg);
        } catch (Throwable t) {
            return false;
        }
    }

    /** cursor 处恰好是 1 段短旁白、且它后面紧跟一个对话段时返回 true；章名不算。 */
    private static boolean shortNarrationGap(SegmentFields fields, List<?> segments, int cursor) {
        if (cursor + 1 >= segments.size()) return false;
        if (!isDialogueSeg(fields, segments.get(cursor + 1))) return false;
        Object nar = segments.get(cursor);
        if (nar == null) return false;
        try {
            Object t = fields.text.get(nar);
            String txt = t instanceof String ? ((String) t).trim() : "";
            if (txt.isEmpty() || txt.length() > 60) return false;
            return !isChapterBreak(txt);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isAbstractHostRole(String roleTag) {
        if (roleTag == null) return true;
        String t = roleTag.trim();
        if (t.isEmpty() || "对话".equals(t) || "自动".equals(t) || t.length() <= 1) return true;
        int plus = t.indexOf('+');
        if (plus >= 0 && plus + 1 < t.length()) {
            String right = t.substring(plus + 1).trim();
            if (right.length() >= 2 && BackgroundRoleAnalyzer.isValidRoleName(right)) {
                return false;
            }
        }
        return t.contains("主角") || t.contains("女童") || t.contains("男童")
                || t.contains("少年") || t.contains("青年") || t.contains("中年")
                || t.contains("老年") || t.contains("旁白") || t.contains("未知")
                || t.contains("龙套") || t.contains("路人") || t.contains("配角")
                || "父亲".equals(t) || "母亲".equals(t) || "爹爹".equals(t) || "娘亲".equals(t)
                || "小子".equals(t) || "丫头".equals(t) || "那人".equals(t) || "此人".equals(t)
                || "对方".equals(t) || "老者".equals(t) || "老人".equals(t) || "老头".equals(t);
    }

    static boolean startsWithOpenQuote(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char c = t.charAt(0);
        return c == '“' || c == '「' || c == '『' || c == '"' || c == '\uff02';
    }

    static boolean endsWithCloseQuote(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char c = t.charAt(t.length() - 1);
        return c == '”' || c == '」' || c == '』' || c == '"' || c == '\uff02';
    }

    /**
     * fix90：后置旁白主语回看（仅用于无归属对白即将退回通用兜底时）。
     * 要求旁白不是引导下一句的冒号句，且角色名出现在句首 0~10 字内，取最靠前的一个。
     */
    /**
     * fix133：后置旁白主语专用过滤。
     * 「不明所以的李漱」中「的」前的定语修饰的是主语李漱，不能当受事标记；
     * 但「他的朋友张三」「他拍了拍张三」里的张三仍是宾语/被提及对象。
     */
    private static boolean isNarrationSubjectObjectPosition(String t, int idx) {
        if (idx > 0) {
            char prev = t.charAt(idx - 1);
            if (prev == '的' || prev == '之' || prev == '其') {
                int limit = Math.max(0, idx - 6);
                for (int k = idx - 2; k >= limit; k--) {
                    char c = t.charAt(k);
                    if ("，,。；;：:！？".indexOf(c) >= 0) break;
                    if (c == '他' || c == '她' || c == '它') return true;
                }
                return false;
            }
            if (POSSESSIVE_OR_ATTR_MARKERS.indexOf(prev) >= 0) return true;
        }
        return hasObjectMarkerBefore(t, idx);
    }

    /** fix140：常见单姓；用于从旁白高频统计中补捞未进角色库但反复出场的人物名。 */
    private static final String COMMON_SURNAMES =
            "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦许何吕施张孔曹严华金魏陶姜谢邹潘葛范彭马袁柳唐贺倪汤罗毕郝安常傅齐康伍余顾孟平黄萧尹姚汪毛米贝戴宋庞熊纪舒项祝董梁杜阮蓝席季贾路江童颜郭梅盛林钟徐邱骆高夏蔡田胡霍管卢莫房应宗丁邓郁单杭洪包左石崔龚程邢裴陆荣翁荀曲封靳段富巫焦巴全班秋仲伊宁仇甘厉祖武符刘景龙叶幸司黎薄印宿白怀蒲鄂索咸赖卓屠蒙池乔闻党翟谭申冉雍桑桂濮牛寿通边燕浦尚农温庄晏柴阎慕连茹艾鱼容向易慎戈廖终居衡步都耿满匡国文寇广欧沃利越隆师巩聂晁冷辛简饶曾沙鞠须丰巢关查后荆红游权盖益";
    private static final String NAME_STOP_CHARS =
            "的了是在有不这人他们上下来去说道也亮都就双还很大最更一二三四五六七八九十百千万年月日时天地家里外前后左右小老少先公子女儿某啊吧呢吗呀着过得我你要会能可把被给让从到与及或而但却只才已经将正刚便连每各该本此其之以所者么怎嘛咯哈和跟对向";
    private static final Map<String, Integer> sDiscoveredStartCounts = new ConcurrentHashMap<>();

    private static boolean isHanChar(char c) {
        return c >= '\u4e00' && c <= '\u9fff';
    }

    private static void accumulateDiscoveredText(String text) {
        if (isEmptyStr(text)) return;
        String t = text;
        int len = t.length();
        for (int i = 0; i < len - 1; i++) {
            char c0 = t.charAt(i);
            if (COMMON_SURNAMES.indexOf(c0) < 0 || !isHanChar(c0)) continue;
            char prev = i > 0 ? t.charAt(i - 1) : '\n';
            boolean clauseStart = i == 0 || "。！？，；：\n“\"「".indexOf(prev) >= 0;
            char c1 = t.charAt(i + 1);
            if (!isHanChar(c1) || NAME_STOP_CHARS.indexOf(c1) >= 0) continue;
            String n2 = t.substring(i, i + 2);
            sDiscoveredRoleCounts.merge(n2, 1, Integer::sum);
            if (clauseStart) sDiscoveredStartCounts.merge(n2, 1, Integer::sum);
            if (i + 2 < len) {
                char c2 = t.charAt(i + 2);
                if (isHanChar(c2) && NAME_STOP_CHARS.indexOf(c2) < 0
                        && "和与及跟对向把被给让的在是了着过".indexOf(c2) < 0) {
                    String n3 = t.substring(i, i + 3);
                    sDiscoveredRoleCounts.merge(n3, 1, Integer::sum);
                    if (clauseStart) sDiscoveredStartCounts.merge(n3, 1, Integer::sum);
                }
            }
        }
    }

    private static void rebuildDiscoveredRoleNames() {
        Set<String> names = new LinkedHashSet<>();
        for (Map.Entry<String, Integer> e : sDiscoveredRoleCounts.entrySet()) {
            String n2 = e.getKey();
            if (n2.length() != 2) continue;
            int total = e.getValue();
            int starts = sDiscoveredStartCounts.getOrDefault(n2, 0);
            if (total < 4 || starts < 2) continue;
            String best = n2;
            int bestTotal = total;
            for (Map.Entry<String, Integer> e3 : sDiscoveredRoleCounts.entrySet()) {
                String n3 = e3.getKey();
                if (n3.length() == 3 && n3.startsWith(n2)) {
                    int c3 = e3.getValue();
                    int s3 = sDiscoveredStartCounts.getOrDefault(n3, 0);
                    if (c3 >= 3 && s3 >= 2 && c3 * 10 >= total * 6 && c3 > bestTotal) {
                        best = n3;
                        bestTotal = c3;
                    }
                }
            }
            if (isLikelyPlaceName(best) || !BackgroundRoleAnalyzer.isValidRoleName(best)) continue;
            names.add(best);
        }
        sDiscoveredRoleNames.clear();
        sDiscoveredRoleNames.addAll(names);
    }

    private static void accumulateDiscoveredRoleNames(List<?> segments) {
        if (segments == null || segments.isEmpty()) return;
        for (Object seg : segments) {
            if (seg == null) continue;
            try {
                Class<?> sc = seg.getClass();
                SegmentFields fields = getSegmentFields(sc);
                if (fields == null) continue;
                if (fields.dialogue.getBoolean(seg)) continue;
                Object d = fields.text.get(seg);
                if (d instanceof String) accumulateDiscoveredText((String) d);
            } catch (Throwable ignored) {}
        }
        rebuildDiscoveredRoleNames();
    }

    /** 测试用：直接从一组旁白文本重新统计并返回发现的人名。 */
    static Set<String> discoverRoleNamesForTest(java.util.Collection<String> narrationTexts) {
        sDiscoveredRoleCounts.clear();
        sDiscoveredStartCounts.clear();
        sDiscoveredRoleNames.clear();
        if (narrationTexts != null) {
            for (String t : narrationTexts) accumulateDiscoveredText(t);
        }
        rebuildDiscoveredRoleNames();
        return new LinkedHashSet<>(sDiscoveredRoleNames);
    }

    /**
     * fix139：前一段是纯旁白、本段以引号开头时，用旁白句首主语推断说话人。
     * 遇到应答句或开头就是称呼（“啊？村掌，……”）时弃权，避免把“被叫的人”当成说话人。
     */
    static String inferPrecedingNarrationSubject(String prevNarration, String segText) {
        if (isEmptyStr(prevNarration) || isEmptyStr(segText)) return null;
        if (!startsWithOpenQuote(segText.trim())) return null;
        if (isDeferentialReply(segText)) return null;
        if (VOCATIVE_TITLE_OPENING.matcher(segText.trim()).find()) return null;
        // fix142：单段调用让这条规则首次在生产生效，必须加门控：句首就是称呼/启禀回禀的，
        // 前句旁白主语多半是被称呼的那个人（如“李世民…。‘皇上，挥泪跳楼价…’”），不能算说话人。
        if (isAddressOrReportOpening(segText)) return null;
        // fix142：条件假设句（“要是李世民…”“如果…”）里的名字不是本段施事主语
        String pnt = prevNarration.trim();
        String[] hypot = {"要是", "如果", "若是", "假如", "假设", "万一", "一旦"};
        for (String h : hypot) if (pnt.startsWith(h)) return null;
        // “A询问B…\n‘答句’”里下一句多半是 B 的回答，不是 A
        if (pnt.contains("询问") || pnt.contains("追问") || pnt.contains("反问") || pnt.contains("问起")
                || pnt.contains("提问")) return null;
        // 短应答句（“是，村掌！”“好！”“明白。”）通常是听者回应，不是旁白主语的自言自语
        String stripped = stripQuotesAndWhitespace(segText);
        if (stripped.length() <= 12 && SHORT_REPLY_OPENING.matcher(stripped).find()) return null;
        String lead = extractLeadingNarrationSubjectAny(prevNarration);
        if (isEmptyStr(lead)) return null;
        if (isSelfAddressedVocative(segText, lead) || isGivenNameVocative(segText, lead)) return null;
        return lead;
    }

    /** fix142/fix145：句形规则已拆到 DialogueTurnRules，这里保留入口兼容旧调用。 */
    private static boolean isAddressOrReportOpening(String segText) {
        return DialogueTurnRules.isAddressOrReportOpening(segText);
    }

    /** fix143：条件假设旁白（“要是李世民…”）不构成换人边界，下句通常还是上一位在说。 */
    static boolean isHypotheticalNarration(String text) {
        return DialogueTurnRules.isHypotheticalNarration(text);
    }

    /**
     * fix143：连续短感叹/反问（“120丈高度！”“200多丈爆炸范围！”“比炼铁炉还高的温度？”）
     * 大多是同一个人连说，不能按双人交替一人一句翻。
     */
    static boolean looksLikeSameSpeakerExclamationRun(String prevText, String curText) {
        return DialogueTurnRules.looksLikeSameSpeakerExclamationRun(prevText, curText);
    }

    /** fix143：从台词里找被称呼的已知角色（“秦爱卿”→秦寿），用于把主配角钉成正确的一对。 */
    static String findAddressedRoleInContext(String text) {
        if (isEmptyStr(text) || sSortedRoleNames == null || sSortedRoleNames.isEmpty()) return "";
        java.util.List<String> candidates = new ArrayList<>();
        if (!isEmptyStr(sSpeakerRoleA)) candidates.add(stripBookPrefix(sSpeakerRoleA));
        if (!isEmptyStr(sSpeakerRoleB)) candidates.add(stripBookPrefix(sSpeakerRoleB));
        candidates.addAll(snapshotRecentSceneRoles());
        candidates.addAll(snapshotRecentMentionedRoles(8));
        for (String rn : sSortedRoleNames) candidates.add(stripBookPrefix(rn));
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (String role : candidates) {
            if (isEmptyStr(role) || role.length() < 2 || !seen.add(role)) continue;
            if (isSelfAddressedVocative(text, role) || isGivenNameVocative(text, role)) return role;
        }
        return "";
    }

    /**
     * fix143：自称线索把真正的说话人钉死（如“嗯哼~秦爱卿…朕…”→李世民）时，
     * 如果同一句里正好在称呼另一个角色（秦爱卿=秦寿），说明这两个人才是当前对话对，
     * 直接重建 [说话人 ↔ 被称呼人]，避免把旁听的李丽质留在配对里被交替轮上。
     */
    private static void pinPairWithAddressedRole(Context ctx, String book, String role, String text) {
        String pureRole = stripBookPrefix(role);
        if (isEmptyStr(pureRole)) return;
        String addressed = findAddressedRoleInContext(text);
        if (isEmptyStr(addressed) || addressed.equals(pureRole)) return;
        String rv = resolveMappedVoiceForRole(ctx, pureRole);
        if (isEmptyStr(rv)) rv = resolveRoleVoiceFromCache(ctx, book, pureRole);
        String av = resolveMappedVoiceForRole(ctx, addressed);
        if (isEmptyStr(av)) av = resolveRoleVoiceFromCache(ctx, book, addressed);
        if (isEmptyStr(rv) || isEmptyStr(av) || rv.equals(av)) return;
        sSpeakerA = rv;
        sSpeakerRoleA = pureRole;
        sSpeakerB = av;
        sSpeakerRoleB = addressed;
        sLastPairSpeaker = rv;
    }

    static String extractLeadingNarrationSubjectAny(String text) {
        String lead = extractLeadingNarrationSubject(text, sSortedRoleNames);
        if (isEmptyStr(lead) && !sDiscoveredRoleNames.isEmpty()) {
            lead = extractLeadingNarrationSubject(text, sDiscoveredRoleNames);
        }
        return lead;
    }

    static String extractLeadingNarrationSubject(String nextText, java.util.Collection<String> candidateRoles) {
        if (isEmptyStr(nextText) || candidateRoles == null || candidateRoles.isEmpty()) return null;
        if (isIntroducesNextNarration(nextText)) return null;
        String t = nextText.trim();
        if (t.isEmpty() || startsWithOpenQuote(t)) return null;
        String bestRole = null;
        int bestIdx = Integer.MAX_VALUE;
        int bestLen = -1;
        for (String rn : candidateRoles) {
            String pure = stripBookPrefix(rn);
            if (isEmptyStr(pure) || pure.length() < 2) continue;
            int idx = t.indexOf(pure);
            // fix133：跳过受事/提及宾语位置（「他拍了拍张三的肩膀」「想起张三」），只认句首施事主语。
            while (idx >= 0 && idx <= 10
                    && (isNarrationSubjectObjectPosition(t, idx) || isMentionObject(t, idx))) {
                idx = t.indexOf(pure, idx + pure.length());
            }
            if (idx < 0 || idx > 10) continue;
            if (idx < bestIdx || (idx == bestIdx && pure.length() > bestLen)) {
                bestIdx = idx;
                bestLen = pure.length();
                bestRole = pure;
            }
        }
        return bestRole;
    }

    static int countOpenQuotes(String s) {
        if (s == null) return 0;
        int n = 0;
        boolean asciiOpen = false;
        boolean fullWidthOpen = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '“' || c == '「' || c == '『') {
                n++;
            } else if (c == '"') {
                if (!asciiOpen) n++;
                asciiOpen = !asciiOpen;
            } else if (c == '\uff02') {
                if (!fullWidthOpen) n++;
                fullWidthOpen = !fullWidthOpen;
            }
        }
        return n;
    }

    static int countCloseQuotes(String s) {
        if (s == null) return 0;
        int n = 0;
        boolean asciiOpen = false;
        boolean fullWidthOpen = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '”' || c == '」' || c == '』') {
                n++;
            } else if (c == '"') {
                if (asciiOpen) n++;
                asciiOpen = !asciiOpen;
            } else if (c == '\uff02') {
                if (fullWidthOpen) n++;
                fullWidthOpen = !fullWidthOpen;
            }
        }
        return n;
    }

    /**
     * 冒号前瞻防串音：
     * 两段对话之间的旁白若以冒号结尾且无句末标点（如「张三说道：」），
     * 必为引导下一句对白，禁止被上一句误用作后置归因。
     */
    static boolean isIntroducesNextNarration(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char last = t.charAt(t.length() - 1);
        if (last != '：' && last != ':') return false;
        String body = t.substring(0, t.length() - 1);
        return !HAS_SENTENCE_PUNC.matcher(body).matches();
    }

    /**
     * 成对栈式引号平衡检测：
     * 返回 >0 表示存在未闭合开引号层数，<0 表示出现段首孤立闭引号，0 表示引号成对闭合。
     */
    static int computeQuoteStackBalance(String s) {
        if (s == null || s.isEmpty()) return 0;
        char[] stack = new char[16];
        int top = 0;
        int leadingClose = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '“' || c == '「' || c == '『') {
                char expectedClose = (c == '“') ? '”' : (c == '「' ? '」' : '』');
                if (top < stack.length) stack[top++] = expectedClose;
            } else if (c == '”' || c == '」' || c == '』') {
                if (top > 0 && stack[top - 1] == c) {
                    top--;
                } else if (top > 0) {
                    // 跨层容错：向栈内查找匹配
                    int found = -1;
                    for (int j = top - 1; j >= 0; j--) {
                        if (stack[j] == c) { found = j; break; }
                    }
                    if (found >= 0) top = found;
                    else leadingClose++;
                } else {
                    leadingClose++;
                }
            } else if (c == '"' || c == '\uff02') {
                if (top > 0 && stack[top - 1] == c) {
                    top--;
                } else if (top < stack.length) {
                    stack[top++] = c;
                }
            }
        }
        return top > 0 ? top : -leadingClose;
    }

    private static void updateQuoteCarryAfterDialogue(String segText, String speaker, String role) {
        int balance = computeQuoteStackBalance(segText);
        if (balance > 0 && speaker != null && !speaker.isEmpty()) {
            sQuoteCarrySpeaker = speaker;
            sQuoteCarryRole = role;
        } else if (balance <= 0) {
            sQuoteCarrySpeaker = null;
            sQuoteCarryRole = null;
        }
    }

    private static boolean hasAnyDialogueSegment(List<?> segments) {
        for (int i = 0; i < segments.size(); i++) {
            if (isSegDialogue(segments, i)) return true;
        }
        return false;
    }


    private static boolean isSegDialogue(List<?> segments, int idx) {
        if (idx < 0 || idx >= segments.size()) return false;
        Object seg = segments.get(idx);
        if (seg == null) return false;
        try {
            SegmentFields fields = getSegmentFields(seg.getClass());
            return fields != null && fields.dialogue.getBoolean(seg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String getSegText(List<?> segments, int idx) {
        if (idx < 0 || idx >= segments.size()) return "";
        Object seg = segments.get(idx);
        if (seg == null) return "";
        try {
            SegmentFields fields = getSegmentFields(seg.getClass());
            if (fields == null) return "";
            Object v = fields.text.get(seg);
            return v instanceof String ? ((String) v).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isLikelyEmphasisQuote(String segText, String prevText) {
        if (isEmptyStr(segText)) return false;
        String t = segText.trim();
        if (HAS_SENTENCE_PUNC.matcher(t).matches() || END_SPEECH_PUNC.matcher(t).matches()) {
            return false;
        }
        if (!isEmptyStr(prevText) && (prevText.endsWith("：") || prevText.endsWith(":") || PREV_SPEECH_CUE.matcher(prevText).matches())) {
            return false;
        }
        return t.length() < 6;
    }

    private static boolean isNarrationVoiceIdOrName(String spk) {
        if (spk == null || spk.isEmpty()) return false;
        if (spk.contains("旁白")) return true;
        String disp = formatSpeakerDisplay(spk);
        return disp != null && disp.contains("旁白");
    }

    /**
     * 结构化检测前句是否为第一人称「我」发声引导句（排除「对我/向我/看着我/我的」等受话或定语用法）。
     */
    /** 【系统提示】【属性面板】（作者注）（本章完）这类内容，按旁白念，不参与角色归属。 */
    static boolean isSystemNoticeText(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        if (t.startsWith("【") && (t.contains("】") || t.length() < 80)) return true;
        if (t.startsWith("〖") || t.startsWith("〔")) return true;
        if (t.startsWith("（") && t.contains("本章") && t.length() <= 20) return true;
        if (t.startsWith("(") && t.contains("本章") && t.length() <= 20) return true;
        if (t.contains("作者的话") || t.contains("作者注") || t.contains("求月票") || t.contains("求推荐票")) return true;
        return false;
    }

    public static boolean matchesFirstPersonSpeechCue(String prevText) {
        if (isEmptyStr(prevText)) return false;
        String t = prevText.trim();
        if (!PREV_SPEECH_CUE.matcher(t).matches() && !t.endsWith("：") && !t.endsWith(":")) {
            return false;
        }
        int sentStart = 0;
        for (int idx = t.length() - 1; idx >= 0; idx--) {
            char ch = t.charAt(idx);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '\n') {
                sentStart = idx + 1;
                break;
            }
        }
        String sent = t.substring(sentStart).trim();
        String lastClause = sent;
        int lastComma = Math.max(sent.lastIndexOf('，'), sent.lastIndexOf(','));
        if (lastComma >= 0 && lastComma + 1 < sent.length()) {
            String tail = sent.substring(lastComma + 1).trim();
            if (!tail.isEmpty()) lastClause = tail;
        } else if (lastComma >= 0) {
            String before = sent.substring(0, lastComma).trim();
            int prevComma = Math.max(before.lastIndexOf('，'), before.lastIndexOf(','));
            lastClause = prevComma >= 0 ? before.substring(prevComma + 1).trim() : before;
        }
        // 若最后一个引导分句的主语是「他/她」（且同分句没有更靠前的主语「我」），视为第三方发声
        int thirdPos = -1;
        for (int k = 0; k < lastClause.length(); k++) {
            char ch = lastClause.charAt(k);
            if (ch == '他' || ch == '她') { thirdPos = k; break; }
        }
        if (thirdPos >= 0) {
            int selfInTail = lastClause.indexOf('我');
            if (selfInTail < 0 || selfInTail > thirdPos) {
                return false;
            }
        }
        // 优先只检查最后一个发声分句（lastClause），避免前一个从句里的「我」抢走后半句说话人
        int pos = -1;
        while ((pos = lastClause.indexOf('我', pos + 1)) >= 0) {
            if (pos + 1 < lastClause.length()) {
                char next = lastClause.charAt(pos + 1);
                if (next == '的' || next == '们') continue;
            }
            if (hasObjectMarkerBefore(lastClause, pos)) continue;
            return true;
        }
        // 若最后一个分句本身含「我」但都是宾语/定语（如「看着我冷笑：」），不再往前面从句硬捞
        if (lastClause.indexOf('我') >= 0) {
            return false;
        }
        // 仅当 lastClause 纯为动作/神态/引导词且不含第三人称代词时，才回退看整句主语「我」
        if (lastClause.length() <= 6 && lastClause.indexOf('他') < 0 && lastClause.indexOf('她') < 0) {
            pos = -1;
            while ((pos = sent.indexOf('我', pos + 1)) >= 0) {
                if (pos + 1 < sent.length()) {
                    char next = sent.charAt(pos + 1);
                    if (next == '的' || next == '们') continue;
                }
                if (hasObjectMarkerBefore(sent, pos)) continue;
                return true;
            }
        }
        return false;
    }

    private static String resolveRoleVoiceFromCache(Context ctx, String bookName, String roleName) {
        if (isEmptyStr(roleName)) return null;
        if (SlidingWindowSpeakerCache.LABEL_SELF.equals(roleName) && ctx != null) {
            String selfVoice = AudioPostProcessCallback.getBookSelfVoice(ctx, bookName);
            if (!isEmptyStr(selfVoice)) return selfVoice;
        }
        ensureVoicePairCache(ctx);
        String v = null;
        if (ctx != null) {
            String aliasBook = !isEmptyStr(bookName) ? bookName : AudioPostProcessCallback.getActiveBookName(ctx);
            String aliasMain = lookupAliasMainRole(ctx, aliasBook, roleName);
            if (!isEmptyStr(aliasMain) && !aliasMain.equals(roleName)) {
                v = sVoicePairByPureName.get(aliasMain);
            }
        }
        if (isEmptyStr(v)) v = sVoicePairByPureName.get(roleName);
        if (!isEmptyStr(v)) return v;
        if (ctx != null) {
            String mainRole = resolveAliasToMainRole(ctx, roleName);
            if (!isEmptyStr(mainRole) && !mainRole.equals(roleName)) {
                v = sVoicePairByPureName.get(mainRole);
                if (!isEmptyStr(v)) return v;
            }
        }
        return TRANSIENT_ROLE_VOICES.get(roleName);
    }

    /** fix136：后台 AI 滑窗在首段合成期间返回后，后续段落合成前可延迟升级成真实角色。 */
    public static final class LateBoundSpeaker {
        public final String roleName;
        public final String voiceName;
        public final String addressee;

        LateBoundSpeaker(String roleName, String voiceName, String addressee) {
            this.roleName = roleName == null ? "" : roleName;
            this.voiceName = voiceName == null ? "" : voiceName;
            this.addressee = addressee == null ? "" : addressee;
        }
    }

    /**
     * fix136：只对规划阶段落成「对话」泛化标签的段落调用。
     * 查 AI 滑窗缓存（含上下文键/纯文本兜底键），映射到分配表音色，复用正常归因的信任闸门与自称冲突校验。
     * 纯内存/SQLite 查表，不发起网络请求、不阻塞等待。
     */
    public static LateBoundSpeaker tryLateBindDialogue(Context ctx, String segText, String prevText, String nextText) {
        if (ctx == null || isEmptyStr(segText)) return null;
        if (!SlidingWindowSpeakerCache.isEnabled(ctx)) return null;
        String book = AudioPostProcessCallback.getActiveBookName(ctx);
        SlidingWindowSpeakerCache.Attribution attr =
                SlidingWindowSpeakerCache.getCachedAttribution(ctx, book, prevText == null ? "" : prevText, segText);
        if (attr == null || isEmptyStr(attr.speaker)) return null;
        String role = attr.speaker.trim();
        if (SlidingWindowSpeakerCache.LABEL_NARRATOR.equals(role)
                || SlidingWindowSpeakerCache.LABEL_UNCERTAIN.equals(role)) return null;
        if (isBarePronoun(role) || isSelfAddressedVocative(segText, role)
                || isGivenNameVocative(segText, role)) return null;
        // fix142：延迟绑定同样过信任闸门，避免旧缓存里的远景角色（韦贵妃/房遗玉）把它升级
        if ("low".equalsIgnoreCase(attr.confidence) && !isRoleInCurrentPair(role)) {
            SlidingWindowSpeakerCache.noteLowConfidence();
            return null;
        }
        if (!SlidingWindowSpeakerCache.LABEL_SELF.equals(role)
                && !isAiSpeakerGrounded(role, prevText, segText, nextText)) {
            SlidingWindowSpeakerCache.noteOutOfContext();
            return null;
        }

        String voice;
        String roleOut;
        if (SlidingWindowSpeakerCache.LABEL_SELF.equals(role)) {
            voice = AudioPostProcessCallback.getBookSelfVoice(ctx, book);
            roleOut = SlidingWindowSpeakerCache.LABEL_SELF;
        } else {
            String trusted = resolveTrustedRoleForVoice(ctx, role);
            if (isEmptyStr(trusted)) return null;
            voice = resolveRoleVoiceFromCache(ctx, book, trusted);
            if (isEmptyStr(voice)) voice = resolveMappedVoiceForRole(ctx, trusted);
            if (isEmptyStr(voice) && trusted.trim().length() >= 2) {
                voice = resolveTransientVoice(ctx, trusted, prevText == null ? "" : prevText,
                        nextText == null ? "" : nextText);
            }
            roleOut = trusted;
        }
        if (isEmptyStr(voice)) return null;
        if (speakerCueConflict(ctx, segText, roleOut, voice)) return null;
        SlidingWindowSpeakerCache.noteApplied();
        return new LateBoundSpeaker(roleOut, voice, attr.addressee);
    }

    /** fix136：延迟绑定生效后同步最近归属、场景记忆与活跃说话人，保证诊断列表与实际朗读一致。 */
    public static void applyLateBinding(Context ctx, String text, String prevText, String role, String voice,
                                        String addressee) {
        if (isEmptyStr(text) || isEmptyStr(role) || isEmptyStr(voice)) return;
        String book = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        String pure = stripBookPrefix(role);
        String addr = stripBookPrefix(addressee == null ? "" : addressee);
        if ("不确定".equals(addr) || "旁白".equals(addr) || pure.equals(addr)) addr = "";
        recordActiveSpeakerStrong(voice, pure);
        rememberSceneRoleForVoice(pure, voice);
        if (!isEmptyStr(addr)) DialogueSceneMemory.pinAddressee(book, text, addr);
        DialogueSceneMemory.record(book, text, pure, addr, voice, "ai", 1.0f);
        String t = text.trim();
        synchronized (sRecentSegments) {
            for (RecentSegment item : sRecentSegments) {
                if (item.book.equals(book.trim()) && item.text.trim().equals(t)) {
                    item.role = pure;
                    item.voice = voice;
                    if (!isEmptyStr(addr)) item.addressee = addr;
                }
            }
        }
    }

    /** 音色反查角色名：诊断页别记 "A"/"B"，这两个槽位会随着说话轮换。 */
    static boolean isBarePronoun(String role) {
        if (isEmptyStr(role)) return false;
        String r = role.trim();
        return "我".equals(r) || "你".equals(r) || "您".equals(r)
                || "他".equals(r) || "她".equals(r) || "它".equals(r)
                || "我们".equals(r) || "你们".equals(r) || "他们".equals(r)
                || "她们".equals(r) || "自己".equals(r) || "本人".equals(r);
    }

    /** 兼容入口：统一委托给 {@link #stripBookPrefix(String)}，避免正则与手工写法并存。 */
    static String stripBookRolePrefix(String raw) {
        return stripBookPrefix(raw);
    }

    static String roleNameForVoiceFromMap(Map<String, String> map, String voice, String preferredRole) {
        java.util.Set<String> names = collectPureRoleNamesForVoice(map, voice);
        if (names.isEmpty()) return "";
        if (!isEmptyStr(preferredRole)) {
            String pref = stripBookRolePrefix(preferredRole);
            if (names.contains(pref)) return pref;
        }
        // fix115：魏玉/秦寿共用同一个兜底音色时，不能把 TreeSet 字典序第一个名字硬贴上去
        // （哪怕那个角色根本还没出场）；只有一个候选才允许自动反查，多个候选且上下文没命中就弃权。
        if (names.size() == 1) return names.iterator().next();
        return "";
    }

    /**
     * fix170：明确旁白主语 vs 强自称交替对兜底的纯决策。
     * 旁白没有可信同性主语时用强自称角色；旁白候选正好是上一句配对成员时允许翻到另一方；
     * 否则明确旁白主语优先，避免“秦寿沉声道：‘本将军……’”被残留配对抢走。
     */
    static String chooseNarratedOrStrongPair(String narratedRole, String narratedVoice,
                                             String strongRole, String lastPairVoice) {
        if (isEmptyStr(strongRole)) return narratedRole;
        if (isEmptyStr(narratedRole)) return strongRole;
        if (!isEmptyStr(narratedVoice) && narratedVoice.equals(lastPairVoice)
                && !strongRole.equals(narratedRole)) {
            return strongRole;
        }
        return narratedRole;
    }

    /**
     * fix170：从交替对槽位取角色名，槽位角色优先于按音色反查。
     * 两个角色共用同一音色时，按音色反查会返回空或串给另一人，槽位绑定不会。
     */
    static String pairRoleForVoice(String spk, String speakerA, String roleA,
                                   String speakerB, String roleB, Map<String, String> voiceMap) {
        if (isEmptyStr(spk)) return "";
        if (!isEmptyStr(speakerA) && spk.equals(speakerA) && !isEmptyStr(roleA)) return stripBookRolePrefix(roleA);
        if (!isEmptyStr(speakerB) && spk.equals(speakerB) && !isEmptyStr(roleB)) return stripBookRolePrefix(roleB);
        String mapped = roleNameForVoiceFromMap(voiceMap, spk, null);
        return isEmptyStr(mapped) ? "" : stripBookRolePrefix(mapped);
    }

    private static String pairRoleForSpeaker(String spk) {
        return pairRoleForVoice(spk, sSpeakerA, sSpeakerRoleA, sSpeakerB, sSpeakerRoleB, sVoicePairByPureName);
    }

    /** fix170：强自称头衔在完整交替对里的兜底角色；显式传槽位角色，共用音色也能判。 */
    private static String resolveStrongSelfTitlePairRole(Context ctx, String segText, String cue) {
        if (!isStrongSelfTitleCue(segText) || !isCompleteAlternationPair(sSpeakerA, sSpeakerB)) return "";
        String[] strongPair = { sSpeakerA, sSpeakerB };
        for (int pass = 0; pass < 2; pass++) {
            for (String spk : strongPair) {
                if (isEmptyStr(spk) || isNarrationVoiceIdOrName(spk)) continue;
                if (pass == 0 && spk.equals(sLastPairSpeaker)) continue;
                String role = pairRoleForSpeaker(spk);
                if (isEmptyStr(role) || isCollectiveRoleName(role)) continue;
                if (isSelfAddressedVocative(segText, role) || isGivenNameVocative(segText, role)) continue;
                if (voiceMatchesSelfGenderCue(ctx, role, spk, cue)) return role;
            }
        }
        return "";
    }

    static String roleNameForVoice(String voice) {
        if (isEmptyStr(voice)) return "";
        String preferred = !isEmptyStr(sQuoteCarryRole) ? sQuoteCarryRole : sLastRoleByVoice.get(voice);
        String matched = roleNameForVoiceFromMap(sVoicePairByPureName, voice, preferred);
        if (!matched.isEmpty()) return matched;
        String transientMatched = roleNameForVoiceFromMap(TRANSIENT_ROLE_VOICES, voice, preferred);
        if (!transientMatched.isEmpty() && isTrustedRoleName(null, transientMatched)) return transientMatched;
        String sceneRole = sLastRoleByVoice.get(voice);
        if (!isConcreteCharacterRole(sceneRole)) return "";
        // fix102：库外标签（宿主保留的「王八羔子」等）不得再被当成角色名写进后续标签
        if (!isTrustedRoleName(null, sceneRole) && hasRoleLibrary()) return "";
        return sceneRole;
    }

    private static void recordAttrErrorRateLimited(String stage, String book, Throwable t) {
        long errNow = System.currentTimeMillis();
        if (errNow - sLastAttrErrLogMs < 5000L) return;
        sLastAttrErrLogMs = errNow;
        String msg = t.getMessage() != null ? t.getMessage() : "unknown";
        StackTraceElement[] st = t.getStackTrace();
        if (st != null && st.length > 0) {
            msg = msg + " @ " + st[0].getFileName() + ":" + st[0].getLineNumber();
        }
        try {
            TtsDiagnostics.record(stage, t.getClass().getSimpleName(), book, "DialogueTracker", 0L, false, msg);
        } catch (Throwable ignored) {}
    }

    static int countRecentSceneSpeakers() {
        return new java.util.HashSet<>(sSceneSpeakerWindow).size();
    }

    static void recordActiveSpeakerForTest(String spk) {
        recordActiveSpeaker(spk);
    }

    static void recordActiveSpeakerForTest(String spk, String role) {
        recordActiveSpeaker(spk, role);
    }

    static void recordActiveSpeakerStrongForTest(String spk, String role) {
        recordActiveSpeakerStrong(spk, role);
    }

    static void resetSceneWindowForTest() {
        sSceneSpeakerWindow.clear();
    }

    private static void recordActiveSpeaker(String spk) {
        recordActiveSpeaker(spk, sLastRoleByVoice.get(spk));
    }

    private static void recordActiveSpeaker(String spk, String role) {
        recordActiveSpeakerInternal(spk, role, false);
    }

    /**
     * fix107：旁白明确钉死/自称线索/人工纠正命中的角色，可信度高于普通预测。
     * 若这样的角色已在本场景说过 2 句、却还被前章残留的旧双人配对挡在外面，就重建配对，
     * 让下一个明确角色自动补成搭档（避免长期锁死「钱羽馨 ↔ 肯尼」）。
     */
    private static void recordActiveSpeakerStrong(String spk, String role) {
        recordActiveSpeakerInternal(spk, role, true);
    }

    private static void recordActiveSpeakerInternal(String spk, String role, boolean strongAnchor) {
        if (isEmptyStr(spk) || isNarrationVoiceIdOrName(spk)) return;
        // fix95：入窗时直接存已解析的实体键（纯角色名优先，否则音色 ID），避免共用音色被后写覆盖导致计数永远是 1
        String entity = isConcreteCharacterRole(role) ? stripBookPrefix(role) : spk;
        sSceneSpeakerWindow.addLast(entity);
        while (sSceneSpeakerWindow.size() > SCENE_SPEAKER_WINDOW_SIZE) {
            sSceneSpeakerWindow.removeFirst();
        }
        RECENT_SPEAKERS.remove(spk);
        RECENT_SPEAKERS.add(0, spk);
        while (RECENT_SPEAKERS.size() > MAX_RECENT_SPEAKERS) {
            RECENT_SPEAKERS.remove(RECENT_SPEAKERS.size() - 1);
        }
        sLastDialogueSpeaker = spk;
        sLastDialogueRole = isConcreteCharacterRole(role) ? stripBookPrefix(role) : null;
        int turns = 1;
        Integer prevTurns = sVoiceTurns.get(spk);
        if (prevTurns != null) turns = prevTurns + 1;
        sVoiceTurns.put(spk, turns);
        String pairRole = isConcreteCharacterRole(role) ? stripBookPrefix(role) : null;
        if (!isEmptyStr(pairRole)) sLastRoleByVoice.put(spk, pairRole);
        // fix116：清掉历史自配对（A==B），否则后续无论怎么切都会把同一音色当两个人。
        if (!isEmptyStr(sSpeakerA) && sSpeakerA.equals(sSpeakerB)) {
            sSpeakerB = null;
            sSpeakerRoleB = null;
        }
        if (sSpeakerA != null && sSpeakerA.equals(spk) && !isEmptyStr(pairRole)) sSpeakerRoleA = pairRole;
        if (sSpeakerB != null && sSpeakerB.equals(spk) && !isEmptyStr(pairRole)) sSpeakerRoleB = pairRole;
        String roleForSlot = !isEmptyStr(pairRole) ? pairRole : sLastRoleByVoice.get(spk);
        boolean isPairMember = spk.equals(sSpeakerA) || spk.equals(sSpeakerB);
        boolean hadFullPair = sSpeakerA != null && sSpeakerB != null;
        // fix152：只有强线索确认的“第三位具体角色”才打断配对；普通路人/未确认音色仍按旧规则不顶相位。
        if (isPairMember) {
            sPairInterruptedByThird = false;
        } else if (hadFullPair && strongAnchor && isConcreteCharacterRole(role)) {
            sPairInterruptedByThird = true;
        }
        if (sSpeakerA == null) {
            sSpeakerA = spk;
            sSpeakerRoleA = roleForSlot;
        } else if (spk.equals(sSpeakerA)) {
            // fix116：同一人连说两句时不得补出 B=A 的自配对，只保持 A 位。
            if (!isEmptyStr(pairRole)) sSpeakerRoleA = pairRole;
        } else if (sSpeakerB == null) {
            sSpeakerB = sSpeakerA;
            sSpeakerRoleB = sSpeakerRoleA;
            sSpeakerA = spk;
            sSpeakerRoleA = roleForSlot;
        } else if (!isPairMember) {
            // fix101：一次性的路人音色不顶掉正在你一句我一句的两个人。
            // 只有"已经说过 2 句以上、且比配对里较弱的一方还多"才允许换人。
            int cntA = voiceTurns(sSpeakerA);
            int cntB = voiceTurns(sSpeakerB);
            int weakCnt = Math.min(cntA, cntB);
            if (strongAnchor && turns >= 2 && isConcreteCharacterRole(role)) {
                // 旧配对可能是上一章残留：可信角色已说满 2 句，直接重开配对，下一个新角色占另一个位置
                sSpeakerA = spk;
                sSpeakerRoleA = pairRole;
                sSpeakerB = null;
                sSpeakerRoleB = null;
                sLastPairSpeaker = spk;
                sPairInterruptedByThird = false;
            } else if (turns >= 2 && turns > weakCnt) {
                if (cntA <= cntB) {
                    sSpeakerA = spk;
                    sSpeakerRoleA = roleForSlot;
                } else {
                    sSpeakerB = sSpeakerA;
                    sSpeakerRoleB = sSpeakerRoleA;
                    sSpeakerA = spk;
                    sSpeakerRoleA = roleForSlot;
                }
            }
        } else if (spk.equals(sSpeakerB)) {
            sSpeakerB = sSpeakerA;
            sSpeakerRoleB = sSpeakerRoleA;
            sSpeakerA = spk;
            sSpeakerRoleA = roleForSlot;
        }
        if (spk.equals(sSpeakerA) || spk.equals(sSpeakerB)) {
            sLastPairSpeaker = spk;
        }
    }

    /** fix101：某音色在本场景说过几句（未出现返回 0）。 */
    private static int voiceTurns(String spk) {
        if (isEmptyStr(spk)) return 0;
        Integer n = sVoiceTurns.get(spk);
        return n != null ? n : 0;
    }

    /** fix101：交替对的下一句归属。相位只认配对成员，夹进路人句不会把 A/B 反过来。 */
    static String inferNextSpeaker() {
        if (sSpeakerA == null || sSpeakerB == null) return null;
        if (sSpeakerA.equals(sSpeakerB)) return null;
        String ref = !isEmptyStr(sLastPairSpeaker)
                && (sLastPairSpeaker.equals(sSpeakerA) || sLastPairSpeaker.equals(sSpeakerB))
                ? sLastPairSpeaker : sLastDialogueSpeaker;
        if (ref != null && ref.equals(sSpeakerA)) return sSpeakerB;
        if (ref != null && ref.equals(sSpeakerB)) return sSpeakerA;
        return sSpeakerA;
    }

    /** fix120：测试/诊断用，配对槽位绑定的角色 A|B。 */
    static String pairRolesForTest() {
        return (sSpeakerRoleA == null ? "-" : sSpeakerRoleA) + "|" + (sSpeakerRoleB == null ? "-" : sSpeakerRoleB);
    }

    /** fix152：测试/诊断用，当前双人交替对是否已被第三位强线索角色打断。 */
    static boolean isPairInterruptedByThirdForTest() {
        return sPairInterruptedByThird;
    }

    /** fix101：测试/诊断用，A|B|上一句配对成员。 */
    static String alternationStateForTest() {
        return (sSpeakerA == null ? "-" : sSpeakerA) + "|" + (sSpeakerB == null ? "-" : sSpeakerB)
                + "|" + (sLastPairSpeaker == null ? "-" : sLastPairSpeaker);
    }
}
