package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.Closeable;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class MovieFile implements Closeable {
    private final @Nullable Uri local;
    private final @Nullable LaunchLink launch;
    private final byte @Nullable [] proof;
    private final StartReceipt receipt = new StartReceipt(SystemClock::elapsedRealtime);
    private @Nullable ParcelFileDescriptor fd;
    private volatile @Nullable SourceSpec remote;
    private @Nullable ScheduledFuture<?> lease;
    private @Nullable RemoteRequest heartbeat;
    private @Nullable RemoteRequest verification;
    private @Nullable RemoteRequest announcement;
    private boolean released;
    private boolean paused;

    MovieFile(Uri uri) {
        if (!"content".equals(uri.getScheme())) throw new SecurityException();
        local = uri;
        launch = null;
        proof = null;
    }

    MovieFile(LaunchLink link,byte[] authorization) {
        if (link.action != LaunchLink.PLAY) throw new SecurityException();
        local = null;
        launch = link;
        proof = authorization.clone();
    }

    void open(Context context, ScheduledExecutorService timer, RemoteRequest request, Runnable lost)
            throws IOException, GeneralSecurityException {
        SourceSpec existing = remote;
        if (existing != null && receipt.firstFrameDeadline() == 0) existing.reconnect(request);
        if (launch != null && existing == null) {
            if (proof == null) throw new SecurityException();
            SourceSpec source = SourceSpec.resolve(launch,proof,context.getCacheDir(),request,receipt);
            remote = source;
            keepAlive(source,timer,request.independent(),lost);
        }
        if (local != null) {
            if (fd != null) fd.close();
            fd = context.getContentResolver().openFileDescriptor(local, "r");
            if (fd == null) throw new IOException();
        }
    }

    synchronized void started(ScheduledExecutorService executor,Runnable lost) {
        SourceSpec source = remote;
        RemoteRequest request = verification;
        RemoteRequest start = announcement;
        if (source != null && request != null && start != null)
            receipt.start(executor,() -> source.checkSender(request,receipt),() -> source.started(start,receipt),lost);
    }

    synchronized boolean pause(boolean value) {
        paused = value;
        SourceSpec source = remote;
        return source != null && source.pause(value);
    }

    private synchronized void keepAlive(SourceSpec source,ScheduledExecutorService timer,
                                        RemoteRequest request,Runnable lost) {
        if (released) return;
        source.pause(paused);
        heartbeat = request;
        verification = request.independent();
        announcement = request.independent();
        lease = timer.scheduleWithFixedDelay(() -> {
            try {
                source.heartbeat(request,receipt);
            } catch (IOException | GeneralSecurityException error) {
                lost.run();
            }
        },SourceSpec.HEARTBEAT_MS,SourceSpec.HEARTBEAT_MS,TimeUnit.MILLISECONDS);
    }

    synchronized void cancelSignals() {
        released = true;
        receipt.close();
        if (announcement != null) announcement.cancel();
        announcement = null;
        if (verification != null) verification.cancel();
        verification = null;
        if (heartbeat != null) heartbeat.cancel();
        heartbeat = null;
        if (lease != null) lease.cancel(true);
        lease = null;
    }

    int descriptor() { return fd == null ? -1 : fd.getFd(); }
    long firstFrameDeadline() { return launch == null ? 0 : receipt.firstFrameDeadline(); }
    @Nullable SourceSpec network() { return remote; }

    @Nullable Closeable notification(RemoteRequest reply) {
        SourceSpec source = remote;
        return source == null ? null : source.notification(reply);
    }

    @Override public void close() throws IOException {
        if (fd != null) fd.close();
        fd = null;
        SourceSpec source = remote;
        remote = null;
        if (source != null) source.close();
    }
}
