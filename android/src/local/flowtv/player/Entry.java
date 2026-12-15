package local.flowtv.player;

final class Entry {
    private Entry() {}

    static boolean local(String action, String scheme) {
        return ("android.intent.action.MAIN".equals(action) && scheme == null)
                || ("android.intent.action.VIEW".equals(action) && "content".equals(scheme));
    }

    static boolean remote(String action, String scheme) {
        return "android.intent.action.VIEW".equals(action) && "flowtv".equals(scheme);
    }
}
