package org.nobody.multitts.cloud;

import android.content.Context;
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
        worker = new Thread(() -> {
            final boolean[] finished = new boolean[]{false};
            final AnchorCastEngine.Listener wrapped = new AnchorCastEngine.Listener() {
                @Override public void onProgress(int done, int total, String message) {
                    progressDone = done;
                    progressTotal = total;
                    progressMessage = message == null ? "" : message;
                    MAIN.post(() -> {
                        if (listener != null) listener.onProgress(done, total, message);
                    });
                }

                @Override public void onFinished(AnchorCastEngine.Job result) {
                    finished[0] = true;
                    progressMessage = result.isComplete() ? "已完成" : "部分窗失败，可重试";
                    RUNNING.set(false);
                    MAIN.post(() -> {
                        if (listener != null) listener.onFinished(result);
                    });
                }

                @Override public void onError(String message) {
                    if (finished[0]) return;
                    finished[0] = true;
                    lastError = message == null ? "" : message;
                    progressMessage = lastError;
                    RUNNING.set(false);
                    MAIN.post(() -> {
                        if (listener != null) listener.onError(message);
                    });
                }

                @Override public boolean isCancelled() {
                    return CANCELLED.get();
                }
            };
            try {
                List<AnchorCastEngine.Window> windows = AnchorCastEngine.buildWindows(sourceText);
                if (windows.isEmpty()) {
                    wrapped.onError("正文里没有找到引号台词，无法按台词归属角色；可改用本地人物分析补人名");
                    return;
                }
                List<String> known = new ArrayList<>(HostBridge.listBookRoles(cleanBook));
                for (String r : jobRef.roleCounts.keySet()) if (!known.contains(r)) known.add(r);
                AnchorCastEngine.run(jobRef, sourceText, windows,
                        (sys, usr) -> AiConfigHelper.chatCompletion(appCtx, sys, usr, 4096),
                        j -> AnchorCastStore.saveJob(appCtx, j),
                        wrapped, runMode == MODE_RETRY_FAILED, known);
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                if (msg.length() > 180) msg = msg.substring(0, 180);
                wrapped.onError("批量归属异常：" + msg);
            } finally {
                RUNNING.set(false);
                worker = null;
            }
        }, "mt-anchor-cast");
        worker.setDaemon(true);
        worker.start();
        return true;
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
        Set<String> validIds = new LinkedHashSet<>();
        Set<String> validNames = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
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
                if (!sid.isEmpty()) used.add(sid);
            }
        }
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(cleanBook);
        for (int i = 0; i < sorted.size(); i++) {
            String role = sorted.get(i);
            if (role == null) continue;
            role = AnchorCastEngine.normalizeRoleName(role);
            if (role.isEmpty() || "旁白".equals(role) || "叙述者".equals(role)) continue;
            String old = existing.get(role);
            String oldId = resolveSpeakerId(speakers, old);
            if (!oldId.isEmpty() && validIds.contains(oldId)) {
                res.kept++;
                recordMeta(ctx, cleanBook, prefix, role, job, i == 0);
                continue;
            }
            String sample = job.samples.get(role) == null ? "" : job.samples.get(role);
            String gender = BackgroundRoleAnalyzer.inferRoleGenderFromContext(sample, role);
            String age = BackgroundRoleAnalyzer.inferRoleAgeFromContext(sample, role);
            RoleTemplateHelper.SpeakerInfo picked = RoleTemplateHelper.pickSpeakerForCategory(
                    speakers, gender, age, used, "");
            if (picked == null) picked = RoleTemplateHelper.pickSpeakerForCategory(
                    speakers, gender, age, null, "");
            if (picked == null) picked = fallbackPick(speakers, gender, used);
            if (picked == null || picked.id == null || picked.id.isEmpty()) {
                res.unresolved++;
                continue;
            }
            if (BookHealthChecker.setBookVoice(cleanBook, role, old, picked.id)) {
                used.add(picked.id);
                existing.put(role, picked.id);
                res.added++;
                recordMeta(ctx, cleanBook, prefix, role, job, i == 0);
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

    private static RoleTemplateHelper.SpeakerInfo fallbackPick(List<RoleTemplateHelper.SpeakerInfo> speakers,
                                                               String gender, Set<String> used) {
        if (speakers == null) return null;
        RoleTemplateHelper.SpeakerInfo firstAny = null;
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.id.isEmpty() || sp.isNarration) continue;
            if (used != null && used.contains(sp.id)) continue;
            if (firstAny == null) firstAny = sp;
            String g = sp.gender == null ? "" : sp.gender.toLowerCase(java.util.Locale.US);
            if (!"unknown".equals(gender) && !gender.isEmpty() && g.equals(gender)) return sp;
            if (("unknown".equals(gender) || gender.isEmpty()) && !g.isEmpty()) return sp;
        }
        return firstAny;
    }
}
