package local.flowtv.player;

import java.io.EOFException;
import java.net.ProtocolException;
import java.security.GeneralSecurityException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLHandshakeException;

public final class StartReceiptTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(5,TimeUnit.SECONDS));
    }

    private static void interrupted(ScheduledExecutorService timer,boolean dropReply) throws Exception {
        StartReceipt receipt = new StartReceipt(() -> 0L);
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger received = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch acknowledged = new CountDownLatch(1);
        StartReceipt.Signal signal = () -> {
            int attempt = sent.incrementAndGet();
            if (dropReply || attempt > 3) received.incrementAndGet();
            if (attempt <= 3) throw new EOFException();
            acknowledged.countDown();
        };
        receipt.start(timer,signal,failures::incrementAndGet);
        receipt.start(timer,signal,failures::incrementAndGet);
        await(acknowledged);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        receipt.start(timer,signal,failures::incrementAndGet);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(sent.get() == 4 && received.get() == (dropReply ? 4 : 1) && failures.get() == 0);
        receipt.close();
    }

    private static void rejected(ScheduledExecutorService timer,StartReceipt.Signal signal)
            throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch failed = new CountDownLatch(1);
        StartReceipt receipt = new StartReceipt(() -> 0L);
        receipt.start(timer,() -> {
            attempts.incrementAndGet();
            signal.send();
        },() -> {
            failures.incrementAndGet();
            failed.countDown();
        });
        await(failed);
        receipt.start(timer,attempts::incrementAndGet,failures::incrementAndGet);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(attempts.get() == 1 && failures.get() == 1);
        receipt.close();
    }

    private static void deadline(ScheduledExecutorService timer,boolean queued) throws Exception {
        AtomicLong elapsed = new AtomicLong(1000);
        StartReceipt receipt = new StartReceipt(elapsed::get);
        AtomicInteger sent = new AtomicInteger();
        CountDownLatch lost = new CountDownLatch(1);
        if (!queued) elapsed.addAndGet(45000);
        receipt.start(timer,() -> {
            sent.incrementAndGet();
            timer.execute(() -> elapsed.addAndGet(45000));
            throw new EOFException();
        },lost::countDown);
        await(lost);
        require(sent.get() == (queued ? 1 : 0));
        receipt.close();
    }

    private static void sameMovie(ScheduledExecutorService timer) throws Exception {
        Lifetime life = new Lifetime();
        life.visible(true);
        life.surface(true);
        life.replace();
        int old = life.start();
        StartReceipt receipt = new StartReceipt(() -> 0L);
        AtomicInteger sent = new AtomicInteger();
        CountDownLatch retry = new CountDownLatch(1);
        CountDownLatch acknowledged = new CountDownLatch(1);
        receipt.start(timer,() -> {
            if (sent.incrementAndGet() == 1) {
                retry.countDown();
                throw new EOFException();
            }
            acknowledged.countDown();
        },() -> life.complete(old));
        await(retry);
        life.surface(false);
        life.surface(true);
        int next = life.start();
        receipt.start(timer,sent::incrementAndGet,() -> life.complete(next));
        await(acknowledged);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(next != old && life.current(next) && !life.complete(old) && sent.get() == 2);
        receipt.close();
    }

    private static void replaced(ScheduledExecutorService timer,boolean securityFailure) throws Exception {
        StartReceipt old = new StartReceipt(() -> 0L);
        StartReceipt next = new StartReceipt(() -> 0L);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger stale = new AtomicInteger();
        old.start(timer,() -> {
            entered.countDown();
            try {
                await(release);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            if (securityFailure) throw new GeneralSecurityException();
            throw new ProtocolException();
        },stale::incrementAndGet);
        await(entered);
        old.close();
        release.countDown();
        old.start(timer,stale::incrementAndGet,stale::incrementAndGet);
        next.start(timer,started::countDown,stale::incrementAndGet);
        await(started);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(stale.get() == 0);
        next.close();
    }

    public static void main(String[] args) throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            interrupted(timer,false);
            interrupted(timer,true);
            deadline(timer,false);
            deadline(timer,true);
            sameMovie(timer);
            rejected(timer,() -> { throw new SSLHandshakeException("identity"); });
            rejected(timer,() -> { throw new ProtocolException(); });
            rejected(timer,() -> { throw new GeneralSecurityException(); });
            replaced(timer,false);
            replaced(timer,true);
        } finally {
            timer.shutdownNow();
            require(timer.awaitTermination(5,TimeUnit.SECONDS));
        }
        System.out.println("StartReceiptTest passed");
    }
}
