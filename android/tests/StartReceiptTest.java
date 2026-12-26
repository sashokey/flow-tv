package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import javax.net.ssl.SSLHandshakeException;

public final class StartReceiptTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(5,TimeUnit.SECONDS));
    }

    private static void unexpectedProbe() {
        throw new AssertionError("probing a session without a lost reply");
    }

    private static void admission() throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        clock.set(20000);
        long sent = receipt.now();
        clock.set(20120);
        receipt.admit(sent,45000);
        require(receipt.remaining() == 44880);
        require(receipt.firstFrameDeadline() == 65000);
        clock.set(46000);
        require(receipt.remaining() == 19000);
        try {
            receipt.admit(clock.get(),45000);
            throw new AssertionError("duplicate admission");
        } catch (ProtocolException expected) {
            require(receipt.remaining() == 19000);
        }
        StartReceipt replay = new StartReceipt(clock::get);
        sent = replay.now();
        clock.addAndGet(300);
        replay.admit(sent,6800);
        require(replay.remaining() == 6500);
        require(replay.firstFrameDeadline() == sent+6800);
        clock.addAndGet(7000);
        require(replay.firstFrameDeadline() == sent+6800 && replay.remaining() < 0);
        StartReceipt expired = new StartReceipt(clock::get);
        sent = expired.now();
        clock.addAndGet(550);
        try {
            expired.admit(sent,550);
            throw new AssertionError("accepted stale grant");
        } catch (SocketTimeoutException expected) {
            require(expired.remaining() == 44450);
        }
        clock.addAndGet(44450);
        try {
            expired.admit(clock.get(),45000);
            throw new AssertionError("revived expired admission");
        } catch (SocketTimeoutException expected) {
            require(expired.remaining() == 0);
        }
    }

    private static void deniedAtDeadline(ScheduledExecutorService timer,IOException denial) throws Exception {
        ScheduledExecutorService interrupts = Executors.newSingleThreadScheduledExecutor();
        RemoteRequest request = new RemoteRequest(interrupts);
        CountDownLatch closed = new CountDownLatch(1);
        CountDownLatch checked = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        AtomicInteger preserved = new AtomicInteger();
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        try {
            receipt.start(timer,() -> {
                try {
                    request.fetch(() -> 250L,attempt -> {
                        request.attach(closed::countDown);
                        receipt.confirmHeartbeat(receipt.remaining());
                        try {
                            await(closed);
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(stopped);
                        }
                        throw denial;
                    });
                } catch (IOException error) {
                    if (error == denial) preserved.incrementAndGet();
                    throw error;
                } finally {
                    checked.countDown();
                }
            },() -> {
                receipt.submitted();
                clock.set(45000);
                throw new EOFException();
            },failures::incrementAndGet);
            await(checked);
            timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
            require(closed.getCount() == 0 && preserved.get() == 1 && failures.get() == 1);
        } finally {
            receipt.close();
            interrupts.shutdownNow();
            require(interrupts.awaitTermination(5,TimeUnit.SECONDS));
        }
    }

    private static void expiredInFlight(ScheduledExecutorService timer) throws Exception {
        RemoteRequest request = new RemoteRequest(timer);
        CountDownLatch closed = new CountDownLatch(1);
        try {
            request.bounded(() -> 250L,() -> {
                request.attach(closed::countDown);
                try {
                    await(closed);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(stopped);
                }
                return 204;
            });
            throw new AssertionError("late response accepted");
        } catch (SocketTimeoutException expected) {
            require(closed.getCount() == 0);
        }
    }

    private static void delayedTimer(ScheduledExecutorService timer) throws Exception {
        AtomicLong remaining = new AtomicLong(10000);
        RemoteRequest request = new RemoteRequest(timer);
        try {
            request.bounded(remaining::get,() -> {
                remaining.set(0);
                return 204;
            });
            throw new AssertionError("expired response");
        } catch (SocketTimeoutException expected) {
            require(remaining.get() == 0);
        }
    }

    private static void concurrentHeartbeat(ScheduledExecutorService timer,long sentAt,long replyAt,boolean denial,
                                             int expectedErrors) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        CountDownLatch checking = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        AtomicLong remainingAtSend = new AtomicLong();
        clock.set(44800);
        receipt.start(timer,() -> {
            checking.countDown();
            try {
                await(release);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new AssertionError(stopped);
            }
            if (denial) throw new ProtocolException();
            throw new SocketTimeoutException();
        },() -> {
            receipt.submitted();
            if (sentAt < 45000) {
                clock.set(sentAt);
                remainingAtSend.set(receipt.remaining());
            }
            if (replyAt < 45000) {
                clock.set(replyAt);
                receipt.confirmHeartbeat(remainingAtSend.get());
            }
            clock.set(45000);
            throw new EOFException();
        },errors::incrementAndGet);
        await(checking);
        if (sentAt >= 45000) {
            clock.set(sentAt);
            remainingAtSend.set(receipt.remaining());
        }
        if (replyAt >= 45000) {
            clock.set(replyAt);
            receipt.confirmHeartbeat(remainingAtSend.get());
        }
        clock.set(65000);
        release.countDown();
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(errors.get() == expectedErrors);
        receipt.close();
    }

    private static void heartbeatRetry(ScheduledExecutorService timer,boolean opened) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger probes = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        CountDownLatch replied = new CountDownLatch(1);
        receipt.start(timer,() -> {
            probes.incrementAndGet();
            throw new SocketTimeoutException();
        },() -> {
            receipt.submitted();
            clock.set(44900);
            receipt.heartbeat(() -> {
                if (calls.incrementAndGet() == 1) {
                    clock.set(45150);
                    throw new EOFException();
                }
                return opened;
            });
            timer.execute(() -> timer.execute(replied::countDown));
            throw new EOFException();
        },errors::incrementAndGet);
        await(replied);
        int failures = opened ? 0 : 1;
        require(calls.get() == 2 && probes.get() == failures && errors.get() == failures);
        receipt.close();
    }

    private static ScheduledExecutorService advancingTimer(LongConsumer advance) {
        return new ScheduledThreadPoolExecutor(1) {
            @Override public ScheduledFuture<@Nullable Void> schedule(Runnable command,long delay,TimeUnit unit) {
                return super.<@Nullable Void>schedule(() -> {
                    advance.accept(unit.toNanos(delay));
                    command.run();
                    return null;
                },0,TimeUnit.NANOSECONDS);
            }
        };
    }

    private static void finalAttempt() throws Exception {
        AtomicLong scheduled = new AtomicLong();
        ScheduledExecutorService timer = advancingTimer(scheduled::addAndGet);
        try {
            finalAttempt(timer);
            require(scheduled.get() == 0);
        } finally {
            timer.shutdownNow();
            require(timer.awaitTermination(5,TimeUnit.SECONDS));
        }
        StartReceipt closed = new StartReceipt(() -> 0L);
        closed.close();
        closed.start(timer,StartReceiptTest::unexpectedProbe,StartReceiptTest::unexpectedProbe,
                StartReceiptTest::unexpectedProbe);
    }

    private enum End { RECOVER, DENY, CANCEL, LATE, DOWN }

    private static void remainingWindow(End end) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        clock.set(41500);
        List<Long> sent = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger accepted = new AtomicInteger();
        ScheduledExecutorService timer = advancingTimer(nanos -> {
            long now = clock.addAndGet(TimeUnit.NANOSECONDS.toMillis(nanos));
            if (nanos != 0 && now > 43250) {
                if (end == End.CANCEL) {
                    receipt.close();
                    done.countDown();
                }
                if (end == End.LATE) clock.set(45000);
            }
        });
        try {
            receipt.start(timer,StartReceiptTest::unexpectedProbe,() -> {
                long at = clock.get();
                sent.add(at);
                require(at < 45000 && sent.size() <= 12);
                if (at < 43600 || end == End.DOWN) throw new EOFException();
                if (end == End.DENY) throw new ProtocolException();
                accepted.incrementAndGet();
                done.countDown();
            },() -> {
                errors.incrementAndGet();
                done.countDown();
            });
            await(done);
            timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
            List<Long> prefix = List.of(41500L,41750L,42250L,43250L,43250L);
            require(sent.size() >= prefix.size() && sent.subList(0,prefix.size()).equals(prefix));
            require(accepted.get() == (end == End.RECOVER ? 1 : 0));
            require(errors.get() == (end == End.RECOVER || end == End.CANCEL ? 0 : 1));
            switch (end) {
                case RECOVER, DENY -> require(sent.size() == 7 && sent.get(6) == 43750);
                case CANCEL, LATE -> require(sent.size() == 5);
                case DOWN -> require(sent.size() == 11 && sent.get(10) == 44750 && clock.get() == 45000);
            }
        } finally {
            receipt.close();
            timer.shutdownNow();
            require(timer.awaitTermination(5,TimeUnit.SECONDS));
        }
    }

    private static void finalAttempt(ScheduledExecutorService timer) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        clock.set(44800);
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch received = new CountDownLatch(1);
        receipt.start(timer,StartReceiptTest::unexpectedProbe,() -> {
            if (sent.incrementAndGet() == 1) {
                clock.set(44850);
                throw new EOFException();
            }
            received.countDown();
        },failures::incrementAndGet);
        await(received);
        require(sent.get() == 2 && failures.get() == 0);
        receipt.close();
    }

    private static void uncertain(ScheduledExecutorService timer,boolean alive) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        clock.set(44800);
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        CountDownLatch result = new CountDownLatch(1);
        receipt.start(timer,() -> {
            checks.incrementAndGet();
            if (!alive) throw new EOFException();
            result.countDown();
        },() -> {
            attempts.incrementAndGet();
            receipt.submitted();
            clock.set(45000);
            throw new EOFException();
        },() -> {
            errors.incrementAndGet();
            result.countDown();
        });
        await(result);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(attempts.get() == 1 && checks.get() == 1 && errors.get() == (alive ? 0 : 1));
        receipt.close();
    }

    private static void definitiveAfterWrite(ScheduledExecutorService timer) throws Exception {
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        CountDownLatch failed = new CountDownLatch(1);
        AtomicInteger probes = new AtomicInteger();
        receipt.start(timer,probes::incrementAndGet,() -> {
            receipt.submitted();
            clock.set(45000);
            throw new ProtocolException();
        },failed::countDown);
        await(failed);
        require(probes.get() == 0);
        receipt.close();
    }

    private static void cancelledBeforeSend(ScheduledExecutorService timer) throws Exception {
        CountDownLatch wait = new CountDownLatch(1);
        CountDownLatch active = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        StartReceipt receipt = new StartReceipt(() -> {
            if (reads.incrementAndGet() > 1) {
                active.countDown();
                try {
                    await(wait);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
            return 0L;
        });
        receipt.start(timer,StartReceiptTest::unexpectedProbe,calls::incrementAndGet,calls::incrementAndGet);
        await(active);
        receipt.close();
        wait.countDown();
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(calls.get() == 0);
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
        receipt.start(timer,StartReceiptTest::unexpectedProbe,signal,failures::incrementAndGet);
        receipt.start(timer,StartReceiptTest::unexpectedProbe,signal,failures::incrementAndGet);
        await(acknowledged);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        receipt.start(timer,StartReceiptTest::unexpectedProbe,signal,failures::incrementAndGet);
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
        receipt.start(timer,StartReceiptTest::unexpectedProbe,() -> {
            attempts.incrementAndGet();
            signal.send();
        },() -> {
            failures.incrementAndGet();
            failed.countDown();
        });
        await(failed);
        receipt.start(timer,StartReceiptTest::unexpectedProbe,attempts::incrementAndGet,failures::incrementAndGet);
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
        receipt.start(timer,StartReceiptTest::unexpectedProbe,() -> {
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
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(clock::get);
        receipt.admit(0,8000);
        require(receipt.firstFrameDeadline() == 8000);
        AtomicInteger sent = new AtomicInteger();
        CountDownLatch retry = new CountDownLatch(1);
        CountDownLatch acknowledged = new CountDownLatch(1);
        receipt.start(timer,StartReceiptTest::unexpectedProbe,() -> {
            if (sent.incrementAndGet() == 1) {
                retry.countDown();
                throw new EOFException();
            }
            acknowledged.countDown();
        },() -> life.complete(old));
        await(retry);
        require(receipt.firstFrameDeadline() == 0);
        life.surface(false);
        life.surface(true);
        int next = life.start();
        receipt.start(timer,StartReceiptTest::unexpectedProbe,sent::incrementAndGet,() -> life.complete(next));
        await(acknowledged);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(next != old && life.current(next) && !life.complete(old) && sent.get() == 2);
        clock.set(12000);
        require(receipt.remaining() < 0 && receipt.firstFrameDeadline() == 0);
        receipt.close();
    }

    private static void replaced(ScheduledExecutorService timer,boolean securityFailure) throws Exception {
        StartReceipt old = new StartReceipt(() -> 0L);
        StartReceipt next = new StartReceipt(() -> 0L);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger stale = new AtomicInteger();
        old.start(timer,StartReceiptTest::unexpectedProbe,() -> {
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
        old.start(timer,StartReceiptTest::unexpectedProbe,stale::incrementAndGet,stale::incrementAndGet);
        next.start(timer,StartReceiptTest::unexpectedProbe,started::countDown,stale::incrementAndGet);
        await(started);
        timer.submit(() -> {}).get(5,TimeUnit.SECONDS);
        require(stale.get() == 0);
        next.close();
    }

    public static void main(String[] args) throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            finalAttempt();
            for (End end : End.values()) remainingWindow(end);
            admission();
            heartbeatRetry(timer,true);
            heartbeatRetry(timer,false);
            deniedAtDeadline(timer,new ProtocolException());
            deniedAtDeadline(timer,new SSLHandshakeException("identity"));
            expiredInFlight(timer);
            delayedTimer(timer);
            concurrentHeartbeat(timer,44900,45100,false,1);
            concurrentHeartbeat(timer,60000,60500,false,0);
            concurrentHeartbeat(timer,44800,44900,false,1);
            concurrentHeartbeat(timer,64000,65000,false,1);
            concurrentHeartbeat(timer,60000,60500,true,1);
            uncertain(timer,false);
            uncertain(timer,true);
            definitiveAfterWrite(timer);
            cancelledBeforeSend(timer);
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
