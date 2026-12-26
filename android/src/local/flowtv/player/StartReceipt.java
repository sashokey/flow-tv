package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class StartReceipt implements AutoCloseable {
    interface Signal {
        void send() throws IOException, GeneralSecurityException;
    }

    private static final long BUDGET_MS = 45000;
    private static final long MAX_DELAY_MS = 2000;
    private final LongSupplier elapsed;
    private final long accepted;
    private @Nullable Future<?> pending;
    private boolean finished;

    StartReceipt(LongSupplier elapsed) {
        this.elapsed = elapsed;
        accepted = elapsed.getAsLong();
    }

    synchronized void start(ScheduledExecutorService timer,Signal signal,Runnable lost) {
        if (finished || pending != null) return;
        pending = timer.submit(() -> send(timer,signal,lost,250));
    }

    private long remaining() {
        return BUDGET_MS - (elapsed.getAsLong() - accepted);
    }

    private void send(ScheduledExecutorService timer,Signal signal,Runnable lost,long delay) {
        if (remaining() <= 0) {
            if (finish()) lost.run();
            return;
        }
        try {
            signal.send();
            finish();
        } catch (IOException error) {
            synchronized (this) {
                if (finished) return;
                long wait = Math.min(delay, remaining());
                if (Exchange.transientFailure(error) && wait > 0) {
                    long next = Math.min(delay * 2, MAX_DELAY_MS);
                    pending = timer.schedule(() -> send(timer,signal,lost,next),wait,TimeUnit.MILLISECONDS);
                    return;
                }
            }
            if (finish()) lost.run();
        } catch (GeneralSecurityException error) {
            if (finish()) lost.run();
        }
    }

    private synchronized boolean finish() {
        if (finished) return false;
        finished = true;
        pending = null;
        return true;
    }

    @Override public synchronized void close() {
        if (pending != null) pending.cancel(true);
        finish();
    }
}
