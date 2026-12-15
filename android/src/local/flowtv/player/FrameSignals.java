package local.flowtv.player;

import android.os.HandlerThread;
import android.os.Process;
import java.util.function.IntSupplier;

final class FrameSignals {
    private static final ThreadLocal<HandlerThread> active = new ThreadLocal<>();

    static HandlerThread current() {
        return active.get();
    }

    static int run(IntSupplier playback) {
        HandlerThread thread = new HandlerThread("flow.frames", Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        active.set(thread);
        try {
            return playback.getAsInt();
        } finally {
            active.remove();
            thread.quitSafely();
        }
    }
}
