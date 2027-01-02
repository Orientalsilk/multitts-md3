package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.AnchorCastEngine;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * fix108：锚点归属后台执行器（单例）。
 * 同时服务于「AI 识别页」与「角色与配音 → AI 批量」页：同一本书同一时间只跑一个任务，
 * 离开页面不中断；回来后读取持久化任务可继续 / 只重试失败窗。
 */
public final class AnchorCastRunner {

    public static final int MODE_NEW = 0;
    public static final int MODE_RESUME = 1;
    public static final int MODE_RETRY_FAILED = 2;
    public static final int MODE_RESTART = 3;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicBoolean CANCELLED = new AtomicBoolean(false);

    private static volatile String activeBook = "";
    private static volatile int progressDone = 0;
    private static volatile int progressTotal = 0;
    private static volatile String progressMessage = "";
    private static volatile String lastError = "";
    private static volatile Thread worker;
    /**
     * fix115：任务运行期间强引用当前监听器。弱引用会让匿名 listener / 临时 lambda 被 GC 后
     * 进度静默停更；改为强引用，并在终态回调或页面 detachListener() 时立刻清掉，
     * 页面侧仍然在 onDestroy 解绑，不会把 Activity 拖到任务结束之后。
     */
    private static volatile AnchorCastEngine.Listener activeListener;
    /** fix160：监听器所属页面；Activity 销毁时自动解绑，不依赖调用方记得 detachListener。 */
    private static volatile Object activeListenerOwner;
    private static boolean lifecycleHookRegistered = false;

    public static final class ApplyResult {
        public int added = 0;
        public int kept = 0;
        public int unresolved = 0;
        public int failed = 0;
        public final List<String> notes = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("新绑定 ").append(added).append(" 个角色");
            if (kept > 0) sb.append("，保留原有 ").append(kept).append(" 个");
            if (unresolved > 0) sb.append("，未找到合适音色 ").append(unresolved).append(" 个");
            if (failed > 0) sb.append("，写入失败 ").append(failed).append(" 个");
            if (!notes.isEmpty()) sb.append("（").append(TextUtils.join("；", notes)).append("）");
            return sb.toString();
        }
    }

    private AnchorCastRunner() {}

    public static boolean isRunning() {
        return RUNNING.get();
    }

    public static String getActiveBook() {
        return activeBook;
    }

    public static int getProgressDone() {
        return progressDone;
    }

    public static int getProgressTotal() {
        return progressTotal;
    }

    public static String getProgressMessage() {
        return progressMessage;
    }

    public static String getLastError() {
        return lastError;
    }

    public static void cancel() {
        CANCELLED.set(true);
    }

    public static boolean start(Context context, String book, String providedText, int mode,
                                AnchorCastEngine.Listener listener) {
        if (context == null) return false;
        final Context appCtx = context.getApplicationContext();
        ensureActivityLifecycleHook(appCtx);
        final String cleanBook = AnchorCastStore.cleanBook(book);
        if (cleanBook.isEmpty()) {
            notifyError(listener, "先选择一本书");
            return false;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            notifyError(listener, "已有 AI 批量归属任务在运行，请稍候");
            return false;
        }
        lastError = "";
        CANCELLED.set(false);
        activeBook = cleanBook;
        progressDone = 0;
        progressTotal = 0;
        progressMessage = "准备中…";

        String source = providedText == null ? "" : providedText.trim();
        AnchorCastEngine.Job job;
        if (mode == MODE_NEW || mode == MODE_RESTART) {
            if (source.isEmpty()) {
                source = AnchorCastStore.loadSource(appCtx, cleanBook);
            }
            if (source.length() < 20) {
                RUNNING.set(false);
                notifyError(listener, "原文为空或太短");
                return false;
            }
            job = new AnchorCastEngine.Job();
            job.book = cleanBook;
            job.fingerprint = AnchorCastEngine.fingerprint(source);
            job.sourceChars = source.length();
            Map<String, String> savedAliases = AnchorCastStore.loadAliases(appCtx, cleanBook);
            job.aliases.putAll(savedAliases);
            AnchorCastStore.saveSource(appCtx, cleanBook, source);
            AnchorCastStore.saveJob(appCtx, job);
        } else {
            job = AnchorCastStore.loadJob(appCtx, cleanBook);
            if (job == null) {
                RUNNING.set(false);
                notifyError(listener, "这本书还没有可续跑的 AI 任务");
                return false;
            }
            if (source.isEmpty()) source = AnchorCastStore.loadSource(appCtx, cleanBook);
            if (source.length() < 20) {
                RUNNING.set(false);
                notifyError(listener, "上次的原文已丢失，请回到「AI 识别」重新选择书籍");
                return false;
            }
            String fp = AnchorCastEngine.fingerprint(source);
            if (!job.fingerprint.isEmpty() && !job.fingerprint.equals(fp)) {
                RUNNING.set(false);
                notifyError(listener, "原文与上次任务不一致，请重新开始");
                return false;
            }
            Map<String, String> savedAliases = AnchorCastStore.loadAliases(appCtx, cleanBook);
            for (Map.Entry<String, String> e : savedAliases.entrySet()) {
                job.aliases.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        if (!AiConfigHelper.isConfigured(appCtx)) {
            RUNNING.set(false);
            notifyError(listener, "尚未配置 AI Key，请先在「AI 设置」里填好");
            return false;
        }

        final String sourceText = source;
        final AnchorCastEngine.Job jobRef = job;
        final int runMode = mode;
        final AnchorCastEngine.Listener targetListener = listener;
        activeListenerOwner = (context instanceof Activity) ? context : null;
        activeListener = targetListener;
        worker = new Thread(() -> {
            final boolean[] finished = new boolean[]{false};
            final AnchorCastEngine.Job[] terminalJob = new AnchorCastEngine.Job[1];
            final String[] terminalErr = new String[1];
            final AnchorCastEngine.Listener wrapped = new AnchorCastEngine.Listener() {
                @Override public void onProgress(int done, int total, String message) {
                    progressDone = done;
                    progressTotal = total;
                    progressMessage = message == null ? "" : message;
                    MAIN.post(() -> {
                        if (activeListener != targetListener) return;
                        if (targetListener != null) targetListener.onProgress(done, total, message);
                    });
                }

                @Override public void onFinished(AnchorCastEngine.Job result) {
                    if (finished[0]) return;
                    finished[0] = true;
                    progressMessage = result.isComplete() ? "已完成" : "部分窗失败，可重试";
                    terminalJob[0] = result;
                }

                @Override public void onError(String message) {
                    if (finished[0]) return;
                    finished[0] = true;
                    lastError = message == null ? "" : message;
                    progressMessage = lastError;
                    terminalErr[0] = message;
                }

                @Override public boolean isCancelled() {
                    return CANCELLED.get();
                }
            };
            try {
                List<AnchorCastEngine.Window> windows = AnchorCastEngine.buildWindows(sourceText);
                if (windows.isEmpty()) {
                    wrapped.onError("正文里没有找到引号台词，无法按台词归属角色；可改用本地人物分析补人名");
                } else {
                    List<String> known = new ArrayList<>(HostBridge.listBookRoles(cleanBook));
                    for (String r : jobRef.roleCounts.keySet()) if (!known.contains(r)) known.add(r);
                    AnchorCastEngine.run(jobRef, sourceText, windows,
                            (sys, usr) -> AiConfigHelper.chatCompletion(appCtx, sys, usr, 4096),
                            j -> AnchorCastStore.saveJob(appCtx, j),
                            wrapped, runMode == MODE_RETRY_FAILED, known);
                }
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                if (msg.length() > 180) msg = msg.substring(0, 180);
                wrapped.onError("批量归属异常：" + msg);
            } finally {
                // fix110：先清 worker 再释放 RUNNING，避免上一线程还没收尾就允许新任务启动
                worker = null;
                RUNNING.set(false);
            }
            // fix110：终态回调在 RUNNING 释放之后才投递，UI 重新读取任务状态时不会误判“仍在运行”
            final AnchorCastEngine.Job doneJob = terminalJob[0];
            final String doneErr = terminalErr[0];
            if (doneJob != null) {
                MAIN.post(() -> {
                    if (activeListener != targetListener) return;
                    try {
                        if (targetListener != null) targetListener.onFinished(doneJob);
                    } finally {
                        if (activeListener == targetListener) {
                            activeListener = null;
                            activeListenerOwner = null;
                        }
                    }
                });
            } else if (doneErr != null) {
                MAIN.post(() -> {
                    if (activeListener != targetListener) return;
                    try {
                        if (targetListener != null) targetListener.onError(doneErr);
                    } finally {
                        if (activeListener == targetListener) {
                            activeListener = null;
                            activeListenerOwner = null;
                        }
                    }
                });
            } else if (activeListener == targetListener) {
                activeListener = null;
                activeListenerOwner = null;
            }
        }, "mt-anchor-cast");
        worker.setDaemon(true);
        try {
            worker.start();
        } catch (Throwable t) {
            worker = null;
            if (activeListener == targetListener) {
                activeListener = null;
                activeListenerOwner = null;
            }
            RUNNING.set(false);
            notifyError(listener, "无法启动后台任务：" + t.getClass().getSimpleName());
            return false;
        }
        return true;
    }

    /** fix110：页面销毁时主动解绑监听器（只清掉自己注册的那一个，避免误清新页面的监听）。 */
    public static void detachListener(AnchorCastEngine.Listener listener) {
        if (listener == null) return;
        if (activeListener == listener) {
            activeListener = null;
            activeListenerOwner = null;
        }
    }

    private static void ensureActivityLifecycleHook(Context appCtx) {
        if (lifecycleHookRegistered || !(appCtx instanceof Application)) return;
        synchronized (AnchorCastRunner.class) {
            if (lifecycleHookRegistered) return;
            ((Application) appCtx).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {
                    if (AnchorCastListenerLifecycle.shouldDetachForDestroyedActivity(activeListener, activeListenerOwner, a)) {
                        activeListener = null;
                        activeListenerOwner = null;
                    }
                }
            });
            lifecycleHookRegistered = true;
        }
    }

    private static void notifyError(AnchorCastEngine.Listener listener, String msg) {
        lastError = msg == null ? "" : msg;
        MAIN.post(() -> {
            if (listener != null) listener.onError(lastError);
        });
    }

    /**
     * 把任务结果写进「本书角色表」：已有有效绑定保留，缺/失效的角色按样句推断性别年龄后从声音池均衡选音色。
     * 同时写入别名记忆与角色抽象标签，返回可展示统计。调用方放到后台线程执行。
     */
    public static ApplyResult applyJobToBook(Context ctx, String book, AnchorCastEngine.Job job) {
        ApplyResult res = new ApplyResult();
        if (ctx == null || job == null) return res;
        String cleanBook = AnchorCastStore.cleanBook(book);
        if (cleanBook.isEmpty()) return res;
        List<String> sorted = AnchorCastEngine.sortedRolesByCount(job);
        Map<String, String> existing = BookHealthChecker.loadBookBindings(cleanBook);
        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        // fix110：新绑定只从用户当前勾选的声音池里挑，并复用 pickBalancedVoice 的主角槽/年龄/防撞逻辑
        List<BackgroundRoleAnalyzer.PoolVoice> pool = BackgroundRoleAnalyzer.loadPoolVoices(ctx);
        int strategy = BackgroundRoleAnalyzer.getVoicePoolStrategy(ctx);
        Set<String> validIds = new LinkedHashSet<>();
        Set<String> validNames = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        Map<String, Integer> usage = new LinkedHashMap<>();
        Set<String> leadGenderDone = new LinkedHashSet<>();
        if (speakers != null) {
            for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
                if (sp == null || sp.id == null || sp.id.isEmpty()) continue;
                validIds.add(sp.id);
                if (sp.name != null && !sp.name.trim().isEmpty()) validNames.add(sp.name.trim().toLowerCase(java.util.Locale.US));
            }
        }
        for (Map.Entry<String, String> e : existing.entrySet()) {
            String v = e.getValue() == null ? "" : e.getValue().trim();
            if (v.isEmpty()) continue;
            if (validIds.contains(v) || validNames.contains(v.toLowerCase(java.util.Locale.US))) {
                String sid = resolveSpeakerId(speakers, v);
                if (!sid.isEmpty()) {
                    used.add(sid);
                    usage.put(sid, usage.getOrDefault(sid, 0) + 1);
                    RoleCastingStore.markLeadGenderIfProtagonist(pool, sid, leadGenderDone);
                }
            }
        }
        boolean poolEmpty = pool == null || pool.isEmpty();
        if (poolEmpty) res.notes.add("声音池为空，未自动分配；请先在声音池勾选可用音色");
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(cleanBook);
        boolean topAssigned = false;
        for (int i = 0; i < sorted.size(); i++) {
            String role = sorted.get(i);
            if (role == null) continue;
            role = AnchorCastEngine.normalizeRoleName(role);
            if (role.isEmpty() || "旁白".equals(role) || "叙述者".equals(role)) continue;
            final boolean isTop = !topAssigned;
            topAssigned = true;
            String old = existing.get(role);
            String oldId = resolveSpeakerId(speakers, old);
            if (!oldId.isEmpty() && validIds.contains(oldId)) {
                res.kept++;
                recordMeta(ctx, cleanBook, prefix, role, job, isTop);
                continue;
            }
            if (poolEmpty) {
                res.unresolved++;
                continue;
            }
            String sample = job.samples.get(role) == null ? "" : job.samples.get(role);
            String gender = BackgroundRoleAnalyzer.inferRoleGenderFromContext(sample, role);
            String age = BackgroundRoleAnalyzer.inferRoleAgeFromContext(sample, role);
            boolean preferProtagonist = ("male".equals(gender) || "female".equals(gender))
                    && leadGenderDone.add(gender);
            String traits = VoiceTimbreAnalyzer.extractRoleTraits(role + " " + age);
            String pickedId = RoleCastingStore.pickVoiceIdFromPool(pool, strategy, gender, age,
                    usage, used, preferProtagonist, traits);
            if (pickedId.isEmpty()) {
                res.unresolved++;
                continue;
            }
            if (BookHealthChecker.setBookVoice(cleanBook, role, old, pickedId)) {
                existing.put(role, pickedId);
                res.added++;
                recordMeta(ctx, cleanBook, prefix, role, job, isTop);
            } else {
                res.failed++;
                if (res.notes.size() < 3) {
                    String note = BookHealthChecker.consumeFixNote();
                    if (!note.isEmpty()) res.notes.add(role + "：" + note);
                }
            }
        }
        HostBridge.invalidateRoleMemoryCache();
        return res;
    }

    private static void recordMeta(Context ctx, String book, String prefix, String role,
                                   AnchorCastEngine.Job job, boolean top) {
        List<String> aliases = new ArrayList<>();
        for (Map.Entry<String, String> e : job.aliases.entrySet()) {
            String target = AnchorCastEngine.canonicalName(e.getValue(), job.aliases);
            if (role.equals(target)) aliases.add(e.getKey());
        }
        if (!aliases.isEmpty()) DialogueContextTracker.recordRoleAliases(ctx, book, role, aliases);
        String sample = job.samples.get(role) == null ? "" : job.samples.get(role);
        String gender = BackgroundRoleAnalyzer.inferRoleGenderFromContext(sample, role);
        String age = BackgroundRoleAnalyzer.inferRoleAgeFromContext(sample, role);
        String key = (prefix.isEmpty() ? "《" + book + "》" : prefix) + "+" + role;
        String label = DialogueContextTracker.formatAbstractRoleLabel(gender, age, top);
        if (!TextUtils.isEmpty(label)) DialogueContextTracker.recordRoleAbstractLabel(ctx, key, label);
    }

    private static String resolveSpeakerId(List<RoleTemplateHelper.SpeakerInfo> speakers, String voice) {
        if (speakers == null || voice == null) return "";
        String v = voice.trim();
        if (v.isEmpty()) return "";
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null) continue;
            if (sp.id.equals(v)) return sp.id;
        }
        String lower = v.toLowerCase(java.util.Locale.US);
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.name == null) continue;
            if (sp.name.trim().toLowerCase(java.util.Locale.US).equals(lower)
                    || (sp.name + " · " + sp.group).trim().equalsIgnoreCase(v)) return sp.id;
        }
        return "";
    }

}
