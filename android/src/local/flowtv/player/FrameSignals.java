package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import android.os.HandlerThread;
import android.os.Process;
import java.util.function.IntSupplier;

final class FrameSignals {
    private static final ThreadLocal<@Nullable HandlerThread> active = new ThreadLocal<>();

    static @Nullable HandlerThread current() {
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
