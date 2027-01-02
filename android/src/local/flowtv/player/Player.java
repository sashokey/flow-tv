package local.flowtv.player;

import android.window.OnBackInvokedCallback;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;

import android.app.Activity;
import android.content.Intent;
import java.io.File;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.graphics.SurfaceTexture;
import android.widget.FrameLayout;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Player extends Activity {
    static final String REMOTE = "local.flowtv.player.REMOTE";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private @MonotonicNonNull TrustStore trust;
    private @Nullable Enrollment pairing;
    private @MonotonicNonNull TextView status;
    private @MonotonicNonNull Playback playback;
    static {
        System.loadLibrary("flowtv");
    }

    static native void select(int ticket);
    static native void detach(int ticket);
    private static final String LAN = "android.permission.ACCESS_LOCAL_NETWORK";
    private static final int REQUEST_LAN = 41;
    private final NetworkAccess access = new NetworkAccess();
    private @Nullable String pendingSetup;
    private @MonotonicNonNull OnBackInvokedCallback back;
    static native int menus();
    static native byte[] options(boolean chapters);
    static native void audio(long id);
    static native long position();
    static native long duration();
    static native boolean buffering();
    static native boolean started(int key);
    static native void pause(boolean paused);
    static native void seek(long target);
    private static native void available(int ticket);
    static native int play(int ticket, Surface screen, int fd, WindowMode mode, long start,
                           @Nullable SourceSpec remote, boolean paused, long firstFrameDeadline, Runnable firstFrame, int channels);

    public static void listen(SurfaceTexture texture,int token) {
        texture.setOnFrameAvailableListener(t -> available(token),new android.os.Handler(initialized(FrameSignals.current()).getLooper()));
    }

    public static SurfaceTexture texture(int id,int token) {
        SurfaceTexture texture = new SurfaceTexture(id);
        listen(texture,token);
        return texture;
    }

    @Override protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        trust = new TrustStore(new DurableTrust(new File(getNoBackupFilesDir(),"binding")));
        status = new TextView(this);
        status.setTextSize(23);
        status.setTextColor(Color.WHITE);
        status.setBackgroundColor(Color.rgb(13, 18, 24));
        status.setGravity(Gravity.CENTER);
        status.setPadding(64, 32, 64, 32);
        FrameLayout root = new FrameLayout(this);
        playback = new Playback(this,root);
        root.addView(status,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);
        show(R.string.idle);
        if (PlaybackControls.platformBack(android.os.Build.VERSION.SDK_INT)) {
            back = () -> {
                if (!playback().back()) finish();
            };
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,back);
        }
        if (state == null) accept(getIntent());
    }

    @Override protected void onNewIntent(Intent incoming) {
        super.onNewIntent(incoming);
        accept(incoming);
    }

    private static <T> T initialized(@Nullable T value) {
        if (value == null) throw new IllegalStateException();
        return value;
    }

    private Playback playback() { return initialized(playback); }
    private TextView status() { return initialized(status); }
    private TrustStore trust() { return initialized(trust); }

    void hideStatus() { status().setVisibility(View.GONE); }
    void show(int message) {
        status().setVisibility(View.VISIBLE);
        status().setText(Strings.text(this, message));
    }

    private void accept(Intent incoming) {
        if (Intent.ACTION_VIEW.equals(incoming.getAction()) && "content".equals(incoming.getScheme())) {
            android.net.Uri data = incoming.getData();
            if (data == null) show(R.string.link_invalid);
            else playback().replace(new MovieFile(data));
            return;
        }
        if (!REMOTE.equals(incoming.getAction())) return;
        try {
            long now = System.currentTimeMillis();
            String uri = incoming.getDataString();
            if (uri == null) throw new SecurityException();
            LaunchLink candidate = LaunchLink.inspect(uri,now);
            boolean allowed = android.os.Build.VERSION.SDK_INT < 37 || checkSelfPermission(LAN) == 0;
            switch (access.check(android.os.Build.VERSION.SDK_INT,allowed,
                    candidate.action == LaunchLink.ENROLL,now,candidate.expires)) {
                case REQUEST:
                    pendingSetup = uri;
                    requestPermissions(new String[]{LAN},REQUEST_LAN);
                    return;
                case DENY:
                    show(R.string.local_network_usage);
                    return;
                case CONTINUE:
                    acceptVerified(uri);
                    break;
            }
        } catch (SecurityException invalid) {
            show(R.string.link_invalid);
        }
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code != REQUEST_LAN) return;
        String setup = pendingSetup;
        pendingSetup = null;
        boolean granted = permissions.length == 1 && LAN.equals(permissions[0]) &&
                results.length == 1 && results[0] == 0 && checkSelfPermission(LAN) == 0;
        if (access.result(granted,System.currentTimeMillis()) && setup != null) acceptVerified(setup);
        else show(granted ? R.string.link_invalid : R.string.pair_failed);
    }

    private void acceptVerified(String uri) {
        TrustStore trust = trust();
        try {
            LaunchLink link = LaunchLink.parse(uri,System.currentTimeMillis(),trust,true);
            switch (link.action) {
                case LaunchLink.ENROLL:
                    Enrollment task = new Enrollment(link, trust);
                    pairing = task;
                    show(R.string.connecting);
                    worker.execute(() -> exchange(task));
                    break;
                case LaunchLink.CONFIRM:
                    if (pairing == null) throw new SecurityException();
                    pairing.confirm(link);
                    break;
                case LaunchLink.PLAY:
                    playback().replace(new MovieFile(link,trust.proof(link)));
                    break;
                default:
                    throw new SecurityException();
            }
        } catch (SecurityException | GeneralSecurityException invalid) {
            show(R.string.link_invalid);
        }
    }

    private void exchange(Enrollment task) {
        try {
            task.run();
            runOnUiThread(() -> complete(task, R.string.idle));
        } catch (IOException | GeneralSecurityException error) {
            runOnUiThread(() -> complete(task, R.string.pair_failed));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    private void complete(Enrollment task, int result) {
        if (pairing != task || isDestroyed()) return;
        trust().cancel(task.request);
        pairing = null;
        show(result);
    }

    @Override protected void onStart() {
        super.onStart();
        playback().visible(true);
    }

    @Override protected void onStop() {
        playback().visible(false);
        super.onStop();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK &&
                PlaybackControls.platformBack(android.os.Build.VERSION.SDK_INT)) return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_DOWN && playback().onKey(event.getKeyCode(),event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override protected void onDestroy() {
        if (back != null)
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        playback().close();
        Enrollment task = pairing;
        if (task != null) trust().cancel(task.request);
        worker.shutdownNow();
        super.onDestroy();
    }
}
