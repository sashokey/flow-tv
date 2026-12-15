package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

final class Entry {
    private Entry() {}

    static boolean local(@Nullable String action, @Nullable String scheme) {
        return ("android.intent.action.MAIN".equals(action) && scheme == null)
                || ("android.intent.action.VIEW".equals(action) && "content".equals(scheme));
    }

    static boolean remote(@Nullable String action, @Nullable String scheme) {
        return "android.intent.action.VIEW".equals(action) && "flowtv".equals(scheme);
    }
}
