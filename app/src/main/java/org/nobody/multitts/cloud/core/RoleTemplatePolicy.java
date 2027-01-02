package org.nobody.multitts.cloud.core;

/** 角色模板/声音池替换的纯判断策略。 */
public final class RoleTemplatePolicy {

    private RoleTemplatePolicy() {
    }

    /**
     * 仅当内存池与数据库都为空时才启用全量替换模式，防止冷启动未加载内存时误清空已有声音池。
     */
    public static boolean shouldReplaceAllVoicePool(boolean hasMemPool, int memCount, int dbCount,
                                                    boolean userConfirmedReplace) {
        if (!hasMemPool || memCount != 0) return false;
        return dbCount == 0 || userConfirmedReplace;
    }

    public static boolean shouldReplaceAllVoicePool(boolean hasMemPool, int memCount, int dbCount) {
        return shouldReplaceAllVoicePool(hasMemPool, memCount, dbCount, false);
    }
}
