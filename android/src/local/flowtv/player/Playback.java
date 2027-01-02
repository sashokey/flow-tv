package local.flowtv.player;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.text.format.DateUtils;
import java.util.List;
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
import java.util.concurrent.ScheduledThreadPoolExecutor;

final class Playback implements SurfaceHolder.Callback {
    private static final int INTERRUPTED_STREAM = 3;
    private static final int INVALID_STARTUP_REPLY = 4;
    private final Player player;
    private record Callbacks(Runnable tick, Runnable hide, Runnable seek, Overlay overlay) {}
    private @MonotonicNonNull Callbacks callbacks;
    private final View loader;
    private final Buffering buffering = new Buffering();
    private final PlaybackControls controls = new PlaybackControls();
    private final Lifetime life = new Lifetime();
    private final MediaQueue media = new MediaQueue();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private @Nullable MovieFile selected;
    private @Nullable Surface surface;
    private @Nullable WindowMode activeMode;
    private long resume;
    private long requested = -1;
    private boolean paused;
    private final SharedPreferences bookmarks;
    private long checkpoint;
    private @Nullable AlertDialog menu;
    private long lower;
    private int key;

    Playback(Player owner, FrameLayout root) {
        timer.setRemoveOnCancelPolicy(true);
        player = owner;
        bookmarks = owner.getSharedPreferences("positions",0);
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
        release();
        selected = next;
        paused = false;
        resume = lower = checkpoint = 0;
        callbacks().overlay().metadata("",false,false);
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
        WindowMode mode = new WindowMode(player,life,id,source::firstFrameDeadline);
        activeMode = mode;
        media.play(request -> decode(source,id,output,mode,from,frozen,request));
        ui.post(callbacks().tick());
    }

    private void decode(MovieFile source,int id,Surface output,WindowMode mode,long from,boolean frozen,
                        RemoteRequest request) {
        if (!life.current(id)) return;
        try {
            source.open(player,timer,request,() -> lost(source));
            if (!life.current(id)) return;
            SourceSpec remote = source.network();
            long minimum = remote == null ? 0 : remote.start;
            long maximum = remote == null ? 0 : remote.end;
            long saved = from>0 ? from : bookmarks.getLong(source.bookmark(),0);
            long start = Viewing.resume(saved,minimum,maximum);
            int channels = AudioOutput.channels(player);
            ui.post(() -> {
                if (life.current(id)) {
                    lower = minimum;
                    checkpoint = start;
                    updatePanel();
                }
            });
            Runnable firstFrame = () -> source.started(timer,() -> lost(source));
            int result = FrameSignals.run(() -> Player.play(id,output,source.descriptor(),mode,start,remote,
                    frozen,source.firstFrameDeadline(),firstFrame,channels));
            ui.post(() -> finish(id,result));
        } catch (Exchange.InvalidStartupReply rejected) {
            ui.post(() -> finish(id,INVALID_STARTUP_REPLY));
        } catch (IOException | GeneralSecurityException | RuntimeException error) {
            ui.post(() -> finish(id,1));
        }
    }

    private void finish(int id,int outcome) {
        if (outcome == INTERRUPTED_STREAM && retryStream(id)) return;
        if (!life.complete(id)) return;
        MovieFile source = selected;
        if (outcome == 0 && source != null) {
            source.completed();
            bookmarks.edit().remove(source.bookmark()).apply();
            selected = null;
        }
        end(outcome,source);
    }

    private void lost(MovieFile source) {
        ui.post(() -> {
            if (source == selected && life.endSelection()) end(1,source);
        });
    }

    private void end(int outcome,@Nullable MovieFile source) {
        release(source);
        if (outcome == 0) player.finish();
        else if (outcome == INVALID_STARTUP_REPLY) player.show(R.string.sender_response);
        else player.show(outcome == 2 ? R.string.unsupported : R.string.playback_failed);
    }

    private boolean retryStream(int id) {
        if (!life.current(id)) return false;
        if (paused && Player.started(id)) return life.defer(id);
        long delay = life.retryDelay(id,Player.started(id) ? Player.position() : resume);
        if (delay == 0) return false;
        ui.removeCallbacks(callbacks().tick());
        updateLoader(Buffering.State.STARTING);
        ui.postDelayed(() -> restartStream(id),delay);
        return true;
    }

    private void restartStream(int id) {
        if (paused && Player.started(id) && life.defer(id)) {
            updateLoader(Buffering.State.PAUSED);
            ui.removeCallbacks(callbacks().tick());
            ui.post(callbacks().tick());
            return;
        }
        if (!life.restart(id)) return;
        cancel();
        start();
    }

    private void setPaused(boolean value) {
        paused = value;
        MovieFile source = selected;
        boolean reopen = source != null && source.pause(value);
        if (!value && (life.deferred(key) || (reopen && Player.started(key)))) restartStream(key);
        else Player.pause(value);
    }

    private void release() {
        release(selected);
    }

    private void release(@Nullable MovieFile source) {
        if (source != null) source.cancelSignals();
        cancel();
        selected = null;
        if (source == null) return;
        media.release(source::close,source::notification,ui::post,() -> {
            if (selected == null && !player.isFinishing() && !player.isDestroyed())
                player.show(R.string.playback_failed);
        });
    }

    private void savePosition(boolean closing) {
        MovieFile source = selected;
        if (source == null || key == 0 || !Player.started(key)) return;
        long position = Player.position();
        if (!closing && Math.abs(position-checkpoint)<5000000L) return;
        checkpoint = position;
        bookmarks.edit().putLong(source.bookmark(),position).apply();
    }

    private void cancel() {
        savePosition(true);
        if (menu != null) menu.dismiss();
        media.cancel();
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
            if (selected != null) setPaused(true);
            cancel();
        }
    }

    void close() {
        life.visible(false);
        release();
        media.close();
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
        if (!life.running() || selected == null) return;
        Buffering.State state = playbackState();
        updateLoader(state);
        savePosition(false);
        updatePanel();
        ui.postDelayed(callbacks().tick(),250);
    }

    private void updatePanel() {
        MovieFile source = selected;
        if (source == null) return;
        Overlay panel = callbacks().overlay();
        int menus = Player.menus();
        panel.metadata(source.title(),(menus&1)!=0,(menus&2)!=0);
        long position = requested >= 0 ? requested : Player.position();
        panel.update(controls.displayPosition(position),Player.duration(),paused,controls.scrubbing());
    }

    private void choose(boolean chapters) {
        List<Viewing.Option> options = Viewing.options(Player.options(chapters));
        if (options.isEmpty() || menu!=null) return;
        ui.removeCallbacks(callbacks().hide());
        List<String> labels = new java.util.ArrayList<>();
        int current = -1;
        long now = Player.position();
        for (int i=0;i<options.size();i++) {
            Viewing.Option item = options.get(i);
            String prefix = chapters ? DateUtils.formatElapsedTime(item.target()/1000000L)
                    : Integer.toString(i+1);
            labels.add(item.label().isEmpty() ? prefix : prefix+"   "+item.label());
            if (chapters ? item.target()<=now : item.selected()) current=i;
        }
        AlertDialog dialog = new AlertDialog.Builder(player)
                .setTitle(chapters ? R.string.chapters : R.string.audio_tracks)
                .setSingleChoiceItems(labels.toArray(new String[0]),current,(picker,index) -> {
                    long target = options.get(index).target();
                    if (chapters) {
                        ui.removeCallbacks(callbacks().seek());
                        requested = Math.max(lower,target);
                        seekNow();
                    } else Player.audio(target);
                    picker.dismiss();
                }).create();
        menu = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (menu == dialog) {
                menu = null;
                scheduleHide();
            }
        });
        dialog.show();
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
                break;
            case CHAPTERS:
            case AUDIO:
                choose(command==PlaybackControls.Command.CHAPTERS);
                return;
            case TIMELINE:
            case PREVIEW_BACKWARD:
            case PREVIEW_FORWARD:
                controls.preview(requested>=0 ? requested : Player.position(),lower,Player.duration(),command);
                break;
            case COMMIT:
                ui.removeCallbacks(callbacks().seek());
                requested = controls.commit();
                seekNow();
                break;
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
                setPaused(command == PlaybackControls.Command.TOGGLE ? !paused : command == PlaybackControls.Command.PAUSE);
                if (paused && Player.started(key)) updateLoader(Buffering.State.PAUSED);
                break;
            case STOP:
                if (life.endSelection()) end(0,selected);
                return;
            case DISMISS:
                hideControls();
                return;
            default:
                return;
        }
        controls.reveal();
        updatePanel();
        callbacks().overlay().reveal();
        scheduleHide();
    }

    private void scheduleHide() {
        ui.removeCallbacks(callbacks().hide());
        if (menu==null && controls.autoHide(paused)) ui.postDelayed(callbacks().hide(),3500);
    }
}
