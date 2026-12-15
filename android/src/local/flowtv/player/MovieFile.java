package local.flowtv.player;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class MovieFile implements AutoCloseable {
    private final Uri local;
    private final LaunchLink launch;
    private final byte[] proof;
    private volatile boolean notified;
    private ParcelFileDescriptor fd;
    private SourceSpec remote;
    private ScheduledFuture<?> lease;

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
            remote = SourceSpec.resolve(launch,proof,context.getCacheDir());
            SourceSpec source = remote;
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
        if (notified || launch == null || remote == null) return;
        notified = true;
        SourceSpec source = remote;
        executor.execute(() -> {
            try {
                source.started();
            } catch (IOException | GeneralSecurityException error) {
                lost.run();
            }
        });
    }

    int descriptor() { return fd == null ? -1 : fd.getFd(); }
    SourceSpec network() { return remote; }

    @Override public void close() throws IOException {
        if (lease != null) lease.cancel(true);
        if (fd != null) fd.close();
        if (remote != null) remote.close();
    }
}
