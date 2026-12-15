package android.os;

import java.util.concurrent.CountDownLatch;

public final class HandlerThread extends Thread {
    private final CountDownLatch quit = new CountDownLatch(1);

    public HandlerThread(String name, int priority) {
        super(name);
        setDaemon(true);
    }

    @Override public void run() {
        try {
            quit.await();
        } catch (InterruptedException stopped) {
            interrupt();
        }
    }

    public boolean quitSafely() {
        quit.countDown();
        return true;
    }
}
