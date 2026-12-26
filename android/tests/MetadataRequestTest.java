package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProtocolException;
import java.security.GeneralSecurityException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLHandshakeException;

public final class MetadataRequestTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(3,TimeUnit.SECONDS));
    }

    private static void retry(ScheduledExecutorService timer) throws Exception {
        RemoteRequest load = new RemoteRequest(timer);
        AtomicInteger calls = new AtomicInteger();
        int response = load.fetch(() -> 30000L,attempt -> {
            if (calls.incrementAndGet() <= 3) throw new EOFException();
            return 15;
        });
        require(response == 15 && calls.get() == 4);
    }

    private static void permanent(ScheduledExecutorService timer,Exception failure) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RemoteRequest load = new RemoteRequest(timer);
        try {
            load.fetch(() -> 30000L,attempt -> {
                calls.incrementAndGet();
                if (failure instanceof IOException error) throw error;
                if (failure instanceof GeneralSecurityException security) throw security;
                throw new AssertionError();
            });
            throw new AssertionError();
        } catch (IOException | GeneralSecurityException actual) {
            require(actual == failure && calls.get() == 1);
        }
    }

    private static void expired(ScheduledExecutorService timer) throws Exception {
        AtomicLong remaining = new AtomicLong(10000L);
        AtomicInteger calls = new AtomicInteger();
        RemoteRequest load = new RemoteRequest(timer);
        try {
            load.fetch(remaining::get,attempt -> {
                calls.incrementAndGet();
                remaining.set(0);
                throw new EOFException();
            });
            throw new AssertionError();
        } catch (InterruptedIOException expected) {
            require(calls.get() == 1);
        }
    }

    private static void deadlineDuringRead(ScheduledExecutorService timer) throws Exception {
        RemoteRequest load = new RemoteRequest(timer);
        CountDownLatch closed = new CountDownLatch(1);
        try {
            load.fetch(() -> 250L,attempt -> {
                load.attach(closed::countDown);
                try {
                    await(closed);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
                return 200;
            });
            throw new AssertionError();
        } catch (InterruptedIOException expected) {
            require(closed.getCount() == 0);
        }
    }

    private static void replace(boolean reading) throws Exception {
        MediaQueue queue = new MediaQueue();
        CountDownLatch first = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        CountDownLatch replacement = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closing = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger interrupted = new AtomicInteger();
        AtomicReference<@Nullable Thread> worker = new AtomicReference<>();
        try {
            queue.play(load -> {
                try {
                    load.fetch(() -> 30000L,attempt -> {
                        reads.incrementAndGet();
                        if (reading) load.attach(disconnected::countDown);
                        if (reading || attempt == 3) {
                            worker.set(Thread.currentThread());
                            first.countDown();
                        }
                        if (reading) {
                            try {
                                await(disconnected);
                            } catch (InterruptedException stopped) {
                                Thread.currentThread().interrupt();
                                throw new InterruptedIOException();
                            }
                            return 200;
                        }
                        throw new EOFException();
                    });
                } catch (InterruptedIOException expected) {
                    interrupted.incrementAndGet();
                } catch (IOException | GeneralSecurityException unexpected) {
                    throw new AssertionError(unexpected);
                }
            });
            await(first);
            @Nullable Thread active = worker.get();
            if (active == null) throw new AssertionError();
            if (!reading) {
                long start = System.nanoTime();
                while (active.getState() != Thread.State.TIMED_WAITING) {
                    if (System.nanoTime()-start > TimeUnit.SECONDS.toNanos(1)) throw new AssertionError();
                    Thread.sleep(1);
                }
            }
            queue.cancel();
            queue.release(() -> {},reply -> () -> {
                closing.countDown();
                try {
                    release.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            },Runnable::run,() -> { throw new AssertionError(); });
            queue.play(load -> replacement.countDown());
            require(replacement.await(1,TimeUnit.SECONDS));
            await(closing);
            require(reads.get() == (reading ? 1 : 4) && interrupted.get() == 1 && release.getCount() == 1);
        } finally {
            release.countDown();
            queue.close();
        }
    }

    public static void main(String[] args) throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            retry(timer);
            permanent(timer,new ProtocolException());
            permanent(timer,new SSLHandshakeException("identity"));
            permanent(timer,new GeneralSecurityException());
            expired(timer);
            deadlineDuringRead(timer);
        } finally {
            timer.shutdownNow();
            require(timer.awaitTermination(5,TimeUnit.SECONDS));
        }
        replace(true);
        replace(false);
        System.out.println("MetadataRequestTest passed");
    }
}
