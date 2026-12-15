package local.flowtv.player;

import android.content.Context;

final class Strings {
    private Strings() {}

    static String text(Context context, int resourceId, Object... args) {
        return context.getString(resourceId, args);
    }

    static String count(Context context, int id, int value) {
        return context.getResources().getQuantityString(id, value, value);
    }
}
