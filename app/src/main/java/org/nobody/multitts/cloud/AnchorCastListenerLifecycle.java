package org.nobody.multitts.cloud;

/** fix160：锚点归属后台任务的监听器生命周期判定（纯逻辑，可单测）。 */
public final class AnchorCastListenerLifecycle {
    private AnchorCastListenerLifecycle() {}

    /** 只清属于被销毁页面的监听器；新页面已接管（activeOwner 变了）时不能误清。 */
    public static boolean shouldDetachForDestroyedActivity(Object listener, Object owner, Object destroyedActivity) {
        return listener != null && destroyedActivity != null && owner == destroyedActivity;
    }
}
