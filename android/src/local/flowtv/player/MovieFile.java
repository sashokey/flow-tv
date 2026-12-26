package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class MovieFile implements AutoCloseable {
    private final @Nullable Uri local;
    private final @Nullable LaunchLink launch;
    private final byte @Nullable [] proof;
    private final StartReceipt receipt = new StartReceipt(SystemClock::elapsedRealtime);
    private @Nullable ParcelFileDescriptor fd;
    private @Nullable SourceSpec remote;
    private @Nullable ScheduledFuture<?> lease;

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

    void open(Context context, ScheduledExecutorService timer, Runnable lost) throws IOException, GeneralSecurityException {
        if (launch != null && remote == null) {
            if (proof == null) throw new SecurityException();
            SourceSpec source = SourceSpec.resolve(launch,proof,context.getCacheDir());
            remote = source;
            lease = timer.scheduleWithFixedDelay(() -> {
                try {
                    source.heartbeat();
                } catch (IOException | GeneralSecurityException error) {
                    lost.run();
                }
            }, 20, 20, TimeUnit.SECONDS);
        }
        if (local != null) {
            if (fd != null) fd.close();
            fd = context.getContentResolver().openFileDescriptor(local, "r");
            if (fd == null) throw new IOException();
        }
    }

    void started(ScheduledExecutorService executor,Runnable lost) {
        if (remote != null) receipt.start(executor,remote::started,lost);
    }

    void cancelStart() { receipt.close(); }

    int descriptor() { return fd == null ? -1 : fd.getFd(); }
    @Nullable SourceSpec network() { return remote; }

    @Override public void close() throws IOException {
        cancelStart();
        if (lease != null) lease.cancel(true);
        if (fd != null) fd.close();
        if (remote != null) remote.close();
    }
}
