package local.flowtv.player;

import java.io.EOFException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class MediaQueueTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(3,TimeUnit.SECONDS));
    }

    private static void delayedStop() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch detached = new CountDownLatch(8);
        CountDownLatch drained = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        try (MediaQueue queue = new MediaQueue()) {
            queue.play(request -> {});
            queue.release(() -> {},reply -> () -> {
                reply.attach(resume::countDown);
                waiting.countDown();
                try {
                    resume.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                throw new EOFException();
            },Runnable::run,errors::incrementAndGet);
            await(waiting);
            for (int i=0;i<8;i++) {
                queue.play(request -> {});
                queue.release(detached::countDown,reply -> () -> {
                    reply.attach(resume::countDown);
                },Runnable::run,errors::incrementAndGet);
            }
            await(detached);
            queue.release(() -> {},reply -> drained::countDown,Runnable::run,errors::incrementAndGet);
            await(drained);
            require(errors.get() == 0);
        } finally {
            resume.countDown();
        }
    }

    private static void failedCleanupStillStops() throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        CountDownLatch failed = new CountDownLatch(1);
        try (MediaQueue queue = new MediaQueue()) {
            queue.release(() -> { throw new EOFException(); },reply -> stopped::countDown,
                    Runnable::run,failed::countDown);
            await(failed);
            await(stopped);
        }
    }

    private static void localReleaseKeepsRemoteStop() throws Exception {
        CountDownLatch decoding = new CountDownLatch(1);
        CountDownLatch exit = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicInteger sent = new AtomicInteger();
        try (MediaQueue queue = new MediaQueue()) {
            queue.play(request -> {
                decoding.countDown();
                try {
                    exit.await();
                } catch (InterruptedException stoppedEarly) {
                    Thread.currentThread().interrupt();
                }
            });
            await(decoding);
            queue.release(() -> {},reply -> () -> {
                reply.attach(() -> {});
                sent.incrementAndGet();
                stopped.countDown();
            },Runnable::run,() -> { throw new AssertionError(); });
            queue.play(request -> {});
            queue.release(() -> {},reply -> null,Runnable::run,() -> { throw new AssertionError(); });
            exit.countDown();
            await(stopped);
            require(sent.get() == 1);
        } finally {
            exit.countDown();
        }
    }

    private static void postedFailure(boolean replaced) throws Exception {
        BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
        AtomicInteger errors = new AtomicInteger();
        try (MediaQueue queue = new MediaQueue()) {
            queue.play(request -> {});
            queue.release(() -> {},reply -> () -> { throw new EOFException(); },ui::add,errors::incrementAndGet);
            Runnable posted = ui.poll(3,TimeUnit.SECONDS);
            if (posted == null) throw new AssertionError();
            if (replaced) {
                queue.play(request -> {});
                queue.release(() -> {},reply -> null,ui::add,errors::incrementAndGet);
            }
            posted.run();
            require(errors.get() == (replaced ? 0 : 1));
        }
    }

    public static void main(String[] args) throws Exception {
        delayedStop();
        failedCleanupStillStops();
        localReleaseKeepsRemoteStop();
        postedFailure(false);
        postedFailure(true);
        System.out.println("MediaQueueTest passed");
    }
}
