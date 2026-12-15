package local.flowtv.player;

import java.util.concurrent.atomic.AtomicInteger;

final class Lifetime {
    private static final AtomicInteger next = new AtomicInteger();
    private volatile int active;
    private boolean visible;
    private boolean surface;
    private boolean selected;

    void replace() {
        active = 0;
        selected = true;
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

    boolean complete(int key) {
        if (!current(key)) return false;
        selected = false;
        active = 0;
        return true;
    }
}
