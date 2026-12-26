package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class StartReceipt implements AutoCloseable {
    interface Signal {
        void send() throws IOException, GeneralSecurityException;
    }

    private static final long INITIAL_DELAY_MS = 250;
    private static final long MAX_DELAY_MS = 2000;
    private final LongSupplier elapsed;
    private volatile long deadline;
    private boolean admitted;
    private @Nullable Future<?> pending;
    private boolean finished;
    private boolean submitted;
    private boolean available;

    private record Delivery(ScheduledExecutorService timer,Signal probe,Signal post,Runnable lost) {}

    StartReceipt(LongSupplier elapsed) {
        this.elapsed = elapsed;
        deadline = now() + Exchange.STARTUP_MS;
    }

    long now() { return elapsed.getAsLong(); }

    synchronized void admit(long sentAt,long permitted) throws IOException {
        if (finished) throw new InterruptedIOException();
        if (admitted || pending != null || permitted <= 0 || permitted > Exchange.STARTUP_MS)
            throw new ProtocolException();
        long current = now();
        if (deadline-current <= 0 || current-sentAt < 0 || current-sentAt >= permitted)
            throw new SocketTimeoutException();
        deadline = sentAt + permitted;
        admitted = true;
    }

    synchronized void start(ScheduledExecutorService timer,Signal probe,Signal signal,Runnable lost) {
        if (finished || pending != null) return;
        Delivery delivery = new Delivery(timer,probe,signal,lost);
        pending = timer.submit(() -> send(delivery,INITIAL_DELAY_MS,false));
    }

    synchronized void submitted() { submitted = true; }

    void heartbeat(Exchange.Request<Boolean> request) throws IOException,GeneralSecurityException {
        Exchange.retry(() -> {
            long remainingAtSend = remaining();
            boolean opened = request.send();
            if (opened) confirmHeartbeat(remainingAtSend);
            return opened;
        });
    }

    synchronized void confirmHeartbeat(long remainingAtSend) {
        long left = remaining();
        if (submitted && remainingAtSend <= 0 && left > -SourceSpec.HEARTBEAT_MS) available = true;
    }

    long remaining() {
        return deadline - now();
    }

    synchronized long firstFrameDeadline() {
        return pending == null && !finished ? deadline : 0;
    }

    private synchronized boolean needsProbe() {
        return !finished && submitted && !available;
    }

    private void expired(Delivery delivery) {
        boolean denied = false;
        if (needsProbe()) {
            try {
                delivery.probe().send();
                finish();
                return;
            } catch (IOException error) {
                denied = !Exchange.transientFailure(error);
            } catch (GeneralSecurityException error) {
                denied = true;
            }
        }
        synchronized (this) {
            if (!finish() || (!denied && available)) return;
        }
        delivery.lost().run();
    }

    private void send(Delivery delivery,long delay,boolean immediateUsed) {
        long left = remaining();
        synchronized (this) {
            if (finished) return;
        }
        if (left <= 0) {
            expired(delivery);
            return;
        }
        try {
            delivery.post().send();
            finish();
        } catch (IOException error) {
            if (Exchange.transientFailure(error)) retry(delivery,delay,immediateUsed,remaining());
            else if (finish()) delivery.lost().run();
        } catch (GeneralSecurityException error) {
            if (finish()) delivery.lost().run();
        }
    }

    private synchronized void retry(Delivery delivery,long delay,boolean immediateUsed,long left) {
        if (finished) return;
        if (left <= 0 || (immediateUsed && left <= delay)) {
            pending = delivery.timer().schedule(() -> expired(delivery),Math.max(0L,left),TimeUnit.MILLISECONDS);
        } else {
            boolean immediate = left <= delay;
            boolean used = immediateUsed || immediate;
            long next = used ? INITIAL_DELAY_MS : Math.min(delay * 2, MAX_DELAY_MS);
            pending = delivery.timer().schedule(() -> send(delivery,next,used),
                    immediate ? 0 : delay,TimeUnit.MILLISECONDS);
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
