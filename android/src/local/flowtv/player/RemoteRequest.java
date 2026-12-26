package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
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

    void cancel() { cancelWith(new InterruptedIOException()); }

    private synchronized void cancelWith(InterruptedIOException failure) {
        if (cancelled != null) return;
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

    <T> T bounded(LongSupplier remaining,Exchange.Request<T> operation) throws IOException,GeneralSecurityException {
        check();
        long budget = remaining.getAsLong();
        if (budget <= 0) throw new SocketTimeoutException();
        ScheduledFuture<?> deadline = interrupts.schedule(
                () -> cancelWith(new SocketTimeoutException()),budget,TimeUnit.MILLISECONDS);
        try {
            T response = operation.send();
            check();
            if (remaining.getAsLong() <= 0) throw new SocketTimeoutException();
            return response;
        } finally {
            deadline.cancel(false);
        }
    }

    <T> T fetch(LongSupplier remaining,Attempt<T> read) throws IOException,GeneralSecurityException {
        return bounded(remaining,() -> {
            long delay = 250;
            for (int failures=0;;failures++) {
                check();
                if (remaining.getAsLong() <= 0) throw new SocketTimeoutException();
                try {
                    return read.send(failures);
                } catch (IOException error) {
                    if (!Exchange.transientFailure(error)) throw error;
                } finally {
                    detach();
                }
                pause(Math.min(delay,remaining.getAsLong()));
                delay = Math.min(delay * 2,2000);
            }
        });
    }
}
