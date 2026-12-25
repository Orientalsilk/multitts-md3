package org.nobody.multitts.cloud.core;

import android.content.Context;

import java.io.File;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * fix117：自有 TTS 内核入口。
 *
 * <p>把原先散落在宿主 O6/Q6/K6/Z6 里的数据与刷新入口收拢到一套自有对象：
 * 声音池、Engine/Speaker 目录、角色绑定、偏好、线程池、分句器。
 * 任何自定义页面/管线应先访问 CoreKernel；宿主表只作为兼容镜像，内核不可用时也不会让业务崩。</p>
 */
public final class CoreKernel {

    private static volatile CoreKernel instance;
    private static final AtomicLong GENERATION = new AtomicLong();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private final CoreStore store;
    private final VoicePoolStore voicePool;
    private final EngineCatalog catalog;
    private final RoleBindingStore roles;
    private final RoleRuleStore roleRules;
    private final CorePreferences prefs;

    private CoreKernel(File dir) {
        this.store = new CoreStore(dir);
        this.voicePool = new VoicePoolStore(store);
        this.catalog = new EngineCatalog(store);
        this.roles = new RoleBindingStore(store);
        this.roleRules = new RoleRuleStore(store);
        this.prefs = new CorePreferences(store);
    }

    public static CoreKernel init(Context ctx) {
        CoreKernel cur = instance;
        if (cur != null) return cur;
        synchronized (CoreKernel.class) {
            if (instance == null) {
                instance = new CoreKernel(CoreStore.forContext(ctx).dir());
            }
            return instance;
        }
    }

    public static CoreKernel get() {
        return instance;
    }

    /** 单测使用：不依赖 Android Context。 */
    public static CoreKernel forDir(File dir) {
        return new CoreKernel(dir);
    }

    /** 单测使用：临时替换静态内核实例并返回旧实例，便于验证 reloadAll 的事务语义。 */
    public static CoreKernel swapInstanceForTest(CoreKernel replacement) {
        synchronized (CoreKernel.class) {
            CoreKernel prev = instance;
            instance = replacement;
            return prev;
        }
    }

    public CoreStore store() {
        return store;
    }

    public VoicePoolStore voicePool() {
        return voicePool;
    }

    public EngineCatalog catalog() {
        return catalog;
    }

    public RoleBindingStore roles() {
        return roles;
    }

    public RoleRuleStore roleRules() {
        return roleRules;
    }

    public CorePreferences prefs() {
        return prefs;
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static void registerReloadListener(Runnable listener) {
        if (listener != null && !LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void unregisterReloadListener(Runnable listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    /**
     * 统一全局刷新：从磁盘重载内核各表、递增 generation 并通知订阅者。
     * 返回新的 generation。绝不抛异常。
     */
    /**
     * fix173：全量刷新要么全部成功并发布新 generation，要么全部回滚保留旧状态和旧 generation。
     * 未初始化时保持原语义（仍递增 generation 并通知监听者），兼容既有调用方。
     */
    public static long reloadAll() {
        CoreKernel k = instance;
        if (k != null) {
            synchronized (k) {
                Object sPool = k.voicePool.snapshotState();
                Object sCatalog = k.catalog.snapshotState();
                Object sRoles = k.roles.snapshotState();
                Object sRules = k.roleRules.snapshotState();
                Object sPrefs = k.prefs.snapshotState();
                boolean ok = true;
                try { ok = k.voicePool.reloadStrict() && ok; } catch (Throwable ignored) { ok = false; }
                try { ok = k.catalog.reloadStrict() && ok; } catch (Throwable ignored) { ok = false; }
                try { ok = k.roles.reloadStrict() && ok; } catch (Throwable ignored) { ok = false; }
                try { ok = k.roleRules.reloadStrict() && ok; } catch (Throwable ignored) { ok = false; }
                try { ok = k.prefs.reloadStrict() && ok; } catch (Throwable ignored) { ok = false; }
                if (!ok) {
                    k.voicePool.restoreState(sPool);
                    k.catalog.restoreState(sCatalog);
                    k.roles.restoreState(sRoles);
                    k.roleRules.restoreState(sRules);
                    k.prefs.restoreState(sPrefs);
                    return GENERATION.get();
                }
            }
        }
        long gen = GENERATION.incrementAndGet();
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable ignored) {}
        }
        return gen;
    }

    /** 供兼容层在拿到 Context 时惰性初始化。 */
    public static CoreKernel ensure(Context ctx) {
        CoreKernel k = instance;
        if (k != null) return k;
        return init(ctx);
    }

    /** 诊断摘要。 */
    public static String status() {
        CoreKernel k = instance;
        if (k == null) return "core=未初始化";
        return "core=voicePool:" + k.voicePool.size()
                + " speakers:" + k.catalog.size()
                + " engines:" + k.catalog.engines().size()
                + " roles:" + k.roles.size()
                + " rules:" + k.roleRules.size()
                + " prefs:" + k.prefs.size()
                + " gen:" + GENERATION.get()
                + " runtime[" + TtsRuntime.status() + "]";
    }

    public static List<Runnable> listenersSnapshot() {
        return new CopyOnWriteArrayList<>(LISTENERS);
    }
}