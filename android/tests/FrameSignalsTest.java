package local.flowtv.player;

import java.util.concurrent.atomic.AtomicReference;

public final class FrameSignalsTest {
    private static void run(boolean fail) throws InterruptedException {
        AtomicReference<Thread> worker = new AtomicReference<>();
        try {
            int outcome = FrameSignals.run(() -> {
                Thread signal = FrameSignals.current();
                worker.set(signal);
                if (!signal.isAlive() || FrameSignals.current() != signal) throw new AssertionError();
                if (fail) throw new IllegalStateException();
                return 42;
            });
            if (fail || outcome != 42) throw new AssertionError();
        } catch (IllegalStateException error) {
            if (!fail) throw error;
        }
        worker.get().join(1000);
        if (worker.get().isAlive() || FrameSignals.current() != null)
            throw new AssertionError("frame thread retained after playback");
    }

    public static void main(String[] args) throws InterruptedException {
        run(false);
        run(true);
        run(false);
        System.out.println("FrameSignalsTest passed");
    }
}
