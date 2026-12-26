package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class RemoteRequest {
    interface Attempt<T> {
        T send(int failures) throws IOException,GeneralSecurityException;
    }

    private final ScheduledExecutorService interrupts;
    private @Nullable Closeable active;
    private @Nullable InterruptedIOException cancelled;

    RemoteRequest(ScheduledExecutorService executor) {
        interrupts = executor;
    }

    RemoteRequest independent() { return new RemoteRequest(interrupts); }

    synchronized void cancel() {
        if (cancelled != null) return;
        InterruptedIOException failure = new InterruptedIOException();
        cancelled = failure;
        notifyAll();
        Closeable transfer = active;
        if (transfer != null) interrupts.execute(() -> {
            try {
                transfer.close();
            } catch (IOException error) {
                failure.addSuppressed(error);
            }
        });
    }

    private synchronized void check() throws InterruptedIOException {
        if (cancelled != null) throw cancelled;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    synchronized void attach(Closeable transfer) throws InterruptedIOException {
        check();
        active = transfer;
    }

    synchronized void detach() { active = null; }

    private synchronized void pause(long millis) throws InterruptedIOException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        for (;;) {
            check();
            long nanos = end - System.nanoTime();
            if (nanos <= 0) return;
            try {
                TimeUnit.NANOSECONDS.timedWait(this,nanos);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }

    <T> T fetch(LongSupplier remaining,Attempt<T> read) throws IOException,GeneralSecurityException {
        check();
        long budget = remaining.getAsLong();
        if (budget <= 0) throw new InterruptedIOException();
        ScheduledFuture<?> deadline = interrupts.schedule(this::cancel,budget,TimeUnit.MILLISECONDS);
        try {
            long delay = 250;
            for (int failures=0;;failures++) {
                check();
                if (remaining.getAsLong() <= 0) throw new InterruptedIOException();
                try {
                    T response = read.send(failures);
                    check();
                    if (remaining.getAsLong() <= 0) throw new InterruptedIOException();
                    return response;
                } catch (IOException error) {
                    check();
                    if (!Exchange.transientFailure(error)) throw error;
                } finally {
                    detach();
                }
                pause(Math.min(delay,remaining.getAsLong()));
                delay = Math.min(delay * 2,2000);
            }
        } finally {
            deadline.cancel(false);
        }
    }
}
