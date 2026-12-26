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
    private @Nullable SourceSpec remote;
    private @Nullable ScheduledFuture<?> lease;
    private @Nullable RemoteRequest signals;
    private boolean released;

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
        if (launch != null && remote == null) {
            if (proof == null) throw new SecurityException();
            SourceSpec source = SourceSpec.resolve(launch,proof,context.getCacheDir(),request,receipt::remaining);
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
        RemoteRequest request = signals;
        if (source != null && request != null) receipt.start(executor,() -> source.started(request),lost);
    }

    private synchronized void keepAlive(SourceSpec source,ScheduledExecutorService timer,
                                        RemoteRequest request,Runnable lost) {
        if (released) return;
        signals = request;
        lease = timer.scheduleWithFixedDelay(() -> {
            try {
                source.heartbeat(request);
            } catch (IOException | GeneralSecurityException error) {
                lost.run();
            }
        },20,20,TimeUnit.SECONDS);
    }

    synchronized void cancelSignals() {
        released = true;
        receipt.close();
        if (signals != null) signals.cancel();
        signals = null;
        if (lease != null) lease.cancel(true);
        lease = null;
    }

    int descriptor() { return fd == null ? -1 : fd.getFd(); }
    @Nullable SourceSpec network() { return remote; }

    @Nullable Closeable notification(RemoteRequest reply) {
        return remote == null ? null : remote.notification(reply);
    }

    @Override public void close() throws IOException {
        if (fd != null) fd.close();
        fd = null;
        SourceSpec source = remote;
        remote = null;
        if (source != null) source.close();
    }
}
