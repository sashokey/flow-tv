package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class MediaQueue implements AutoCloseable {
    interface Release {
        @Nullable Closeable notification(RemoteRequest reply);
    }

    private final ExecutorService media = Executors.newSingleThreadExecutor();
    private final ScheduledThreadPoolExecutor closing = new ScheduledThreadPoolExecutor(1);
    private final ScheduledThreadPoolExecutor interrupts = new ScheduledThreadPoolExecutor(1);
    private @Nullable RemoteRequest pending;
    private @Nullable RemoteRequest stopping;
    private @Nullable Future<?> queued;
    private volatile long generation;

    MediaQueue() {
        closing.setRemoveOnCancelPolicy(true);
        interrupts.setRemoveOnCancelPolicy(true);
    }

    void play(Consumer<RemoteRequest> operation) {
        ++generation;
        RemoteRequest request = new RemoteRequest(interrupts);
        pending = request;
        media.execute(() -> operation.accept(request));
    }

    void cancel() {
        RemoteRequest request = pending;
        pending = null;
        if (request != null) request.cancel();
    }

    private void send(RemoteRequest reply,Closeable stop,Runnable report) {
        if (stopping != null) stopping.cancel();
        if (queued != null) queued.cancel(false);
        stopping = reply;
        queued = closing.submit(() -> {
            try {
                stop.close();
            } catch (IOException failure) {
                report.run();
            } finally {
                reply.detach();
            }
        });
    }

    void release(Closeable local,Release resource,Consumer<Runnable> post,Runnable failed) {
        cancel();
        long owner = ++generation;
        AtomicBoolean posted = new AtomicBoolean();
        Runnable report = () -> {
            if (owner == generation && posted.compareAndSet(false,true)) post.accept(() -> {
                if (owner == generation) failed.run();
            });
        };
        media.execute(() -> {
            RemoteRequest reply = new RemoteRequest(interrupts);
            Closeable stop = resource.notification(reply);
            try {
                local.close();
            } catch (IOException failure) {
                report.run();
            }
            if (stop != null) send(reply,stop,report);
        });
    }

    @Override public void close() {
        ++generation;
        cancel();
        media.execute(() -> {
            closing.shutdown();
            interrupts.shutdown();
        });
        media.shutdown();
    }
}
