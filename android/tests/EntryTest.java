package local.flowtv.player;

public final class EntryTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }
    public static void main(String[] args) {
        require(!Entry.local("android.intent.action.VIEW", "flowtv"));
        require(!Entry.local("android.intent.action.MAIN", "flowtv"));
        require(!Entry.local("android.intent.action.VIEW", "file"));
        require(Entry.local("android.intent.action.VIEW", "content"));
        require(Entry.local("android.intent.action.MAIN", null));
        require(!Entry.remote("android.intent.action.MAIN", "flowtv"));
        require(!Entry.remote("android.intent.action.VIEW", "content"));
        require(Entry.remote("android.intent.action.VIEW", "flowtv"));
        System.out.println("EntryTest passed");
    }
}
