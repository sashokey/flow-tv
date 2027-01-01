package local.flowtv.player;

import java.util.concurrent.atomic.AtomicInteger;

final class Lifetime {
    private static final AtomicInteger next = new AtomicInteger();
    private volatile int active;
    private boolean visible;
    private boolean surface;
    private boolean selected;
    private static final int MAX_RESTARTS = 3;
    private static final long RECOVERED_US = 10000000;
    private int restarts;
    private int deferred;
    private long checkpoint;

    void replace() {
        active = 0;
        selected = true;
        restarts = 0;
        checkpoint = 0;
    }

    void visible(boolean value) {
        visible = value;
        if (!value) active = 0;
    }

    void surface(boolean value) {
        surface = value;
        if (!value) active = 0;
    }

    int start() {
        if (active != 0 || !selected || !visible || !surface) return 0;
        active = next.incrementAndGet();
        return active;
    }

    boolean current(int key) { return key != 0 && active == key; }
    boolean running() { return active != 0; }

    long retryDelay(int id,long position) {
        if (!current(id)) return 0;
        if (position-checkpoint >= RECOVERED_US) restarts = 0;
        if (restarts >= MAX_RESTARTS) return 0;
        checkpoint = position;
        long delay = 500L << restarts;
        restarts++;
        return delay;
    }

    boolean defer(int id) {
        if (!current(id)) return false;
        deferred = id;
        return true;
    }

    boolean deferred(int id) { return current(id) && deferred == id; }

    boolean restart(int id) {
        if (!current(id)) return false;
        active = 0;
        return true;
    }

    boolean complete(int key) {
        return current(key) && endSelection();
    }

    boolean endSelection() {
        if (!selected) return false;
        selected = false;
        active = 0;
        return true;
    }
}
