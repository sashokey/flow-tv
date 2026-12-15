package local.flowtv.player;

final class NetworkAccess {
    enum Step { CONTINUE, REQUEST, DENY }
    private long deadline;

    Step check(int version, boolean allowed, boolean pairing, long now, long expires) {
        if (now >= expires || deadline > now) return Step.DENY;
        deadline = 0;
        if (version < 37 || allowed) return Step.CONTINUE;
        if (!pairing) return Step.DENY;
        deadline = expires;
        return Step.REQUEST;
    }

    boolean result(boolean allowed, long now) {
        long expires = deadline;
        deadline = 0;
        return allowed && expires > now;
    }
}
