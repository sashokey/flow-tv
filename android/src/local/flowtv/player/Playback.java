package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

final class Playback implements SurfaceHolder.Callback {
    private static final int INTERRUPTED_STREAM = 3;
    private final Player player;
    private record Callbacks(Runnable tick, Runnable hide, Runnable seek, Overlay overlay) {}
    private @MonotonicNonNull Callbacks callbacks;
    private final View loader;
    private final Buffering buffering = new Buffering();
    private final PlaybackControls controls = new PlaybackControls();
    private final Lifetime life = new Lifetime();
    private final ExecutorService media = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private @Nullable MovieFile selected;
    private @Nullable Surface surface;
    private @Nullable WindowMode activeMode;
    private long resume;
    private long requested = -1;
    private boolean paused;
    private long lower;
    private int key;

    Playback(Player owner, FrameLayout root) {
        player = owner;
        SurfaceView video = new SurfaceView(player);
        root.addView(video,new FrameLayout.LayoutParams(-1,-1));
        loader = player.getLayoutInflater().inflate(R.layout.buffering, root, false);
        root.addView(loader);
        callbacks = new Callbacks(this::refresh, this::hideControls, this::seekNow, new Overlay(root, this::perform));
        video.getHolder().addCallback(this);
    }

    private Callbacks callbacks() {
        if (callbacks == null) throw new IllegalStateException();
        return callbacks;
    }

    void replace(MovieFile next) {
        cancel();
        release();
        selected = next;
        paused = false;
        resume = lower = 0;
        life.replace();
        player.hideStatus();
        start();
    }

    private void start() {
        Surface output = surface;
        MovieFile source = selected;
        if (output == null || source == null) return;
        int id = life.start();
        if (id == 0) return;
        key = id;
        Player.select(id);
        updateLoader(Buffering.State.STARTING);
        player.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        long from = resume;
        boolean frozen = paused;
        WindowMode mode = new WindowMode(player,life,id);
        activeMode = mode;
        media.execute(() -> decode(source,id,output,mode,from,frozen));
        ui.post(callbacks().tick());
    }

    private void decode(MovieFile source,int id,Surface output,WindowMode mode,long from,boolean frozen) {
        if (!life.current(id)) return;
        try {
            source.open(player,timer,() -> ui.post(() -> {
                if (source == selected) finish(key,1);
            }));
            if (!life.current(id)) return;
            SourceSpec remote = source.network();
            ui.post(() -> {
                if (life.current(id)) lower = remote == null ? 0 : remote.start;
            });
            int result = FrameSignals.run(() -> Player.play(id,output,source.descriptor(),mode,from,remote,frozen));
            ui.post(() -> finish(id,result));
        } catch (IOException | GeneralSecurityException | RuntimeException error) {
            ui.post(() -> finish(id,1));
        }
    }

    private void finish(int id,int outcome) {
        if (outcome == INTERRUPTED_STREAM && retryStream(id)) return;
        if (!life.complete(id)) return;
        cancel();
        release();
        if (outcome == 0) player.finish();
        else player.show(outcome == 2 ? R.string.unsupported : R.string.playback_failed);
    }

    private boolean retryStream(int id) {
        if (!life.current(id)) return false;
        long delay = life.retryDelay(id,Player.started(id) ? Player.position() : resume);
        if (delay == 0) return false;
        ui.removeCallbacks(callbacks().tick());
        updateLoader(Buffering.State.STARTING);
        ui.postDelayed(() -> {
            if (!life.restart(id)) return;
            cancel();
            start();
        },delay);
        return true;
    }

    private void release() {
        MovieFile source = selected;
        selected = null;
        if (source == null) return;
        source.cancelStart();
        media.execute(() -> {
            try {
                source.close();
            } catch (IOException failure) {
                ui.post(() -> {
                    if (selected == null && !player.isFinishing() && !player.isDestroyed())
                        player.show(R.string.playback_failed);
                });
            }
        });
    }

    private void cancel() {
        if (activeMode != null) {
            activeMode.close();
            activeMode = null;
        }
        if (key != 0) {
            if (Player.started(key)) resume = Math.max(lower,Player.position());
            Player.detach(key);
            key = 0;
        }
        player.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ui.removeCallbacks(callbacks().tick());
        ui.removeCallbacks(callbacks().hide());
        ui.removeCallbacks(callbacks().seek());
        requested = -1;
        updateLoader(Buffering.State.READY);
        hideControls();
    }

    void visible(boolean visible) {
        life.visible(visible);
        if (visible) start();
        else {
            if (selected != null) paused = true;
            cancel();
        }
    }

    void close() {
        life.visible(false);
        cancel();
        release();
        media.shutdown();
        timer.shutdownNow();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surface = holder.getSurface();
        life.surface(surface.isValid());
        start();
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        life.surface(false);
        cancel();
        surface = null;
    }

    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height) {}

    private void updateLoader(Buffering.State state) {
        loader.setVisibility(buffering.update(state) ? View.VISIBLE : View.GONE);
    }

    private Buffering.State playbackState() {
        if (!Player.started(key)) return Buffering.State.STARTING;
        if (paused) return Buffering.State.PAUSED;
        return Player.buffering() ? Buffering.State.STALLED : Buffering.State.READY;
    }

    private void refresh() {
        MovieFile source = selected;
        if (!life.running() || source == null) return;
        Buffering.State state = playbackState();
        if (state != Buffering.State.STARTING) {
            int active = key;
            source.started(timer,() -> ui.post(() -> finish(active,1)));
        }
        updateLoader(state);
        callbacks().overlay().update(requested >= 0 ? requested : Player.position(),Player.duration(),paused);
        ui.postDelayed(callbacks().tick(),250);
    }

    private void hideControls() {
        controls.hide();
        callbacks().overlay().hide();
    }

    boolean back() {
        PlaybackControls.Command command = controls.back(selected != null);
        if (command == PlaybackControls.Command.SYSTEM) return false;
        perform(command);
        return true;
    }

    boolean onKey(int code,KeyEvent event) {
        if (selected == null) return false;
        PlaybackControls.Command command = controls.onKey(code,event.getRepeatCount());
        if (command == PlaybackControls.Command.SYSTEM) {
            if (PlaybackControls.horizontal(code)) scheduleHide();
            return false;
        }
        perform(command);
        return true;
    }

    private void seekNow() {
        if (requested >= 0 && life.running()) Player.seek(requested);
        requested = -1;
    }

    private void perform(PlaybackControls.Command command) {
        switch (command) {
            case FOCUS:
                callbacks().overlay().reveal();
                ui.removeCallbacks(callbacks().hide());
                return;
            case BACKWARD:
            case FORWARD:
                requested = controls.seek(requested >= 0 ? requested : Player.position(),
                        lower,Player.duration(),command);
                ui.removeCallbacks(callbacks().seek());
                ui.postDelayed(callbacks().seek(),140);
                break;
            case TOGGLE:
            case PLAY:
            case PAUSE:
                paused = command == PlaybackControls.Command.TOGGLE ? !paused : command == PlaybackControls.Command.PAUSE;
                Player.pause(paused);
                if (paused && Player.started(key)) updateLoader(Buffering.State.PAUSED);
                break;
            case STOP:
                finish(key,0);
                return;
            case DISMISS:
                hideControls();
                return;
            default:
                return;
        }
        controls.reveal();
        callbacks().overlay().reveal();
        scheduleHide();
    }

    private void scheduleHide() {
        ui.removeCallbacks(callbacks().hide());
        if (!paused) ui.postDelayed(callbacks().hide(),3500);
    }
}
