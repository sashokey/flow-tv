package local.flowtv.player;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

final class WindowMode {
    private static final long CHECK_MS = 40;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Player player;
    private final Lifetime lifetime;
    private final int ticket;
    private final LongSupplier deadline;
    private final CompletableFuture<Float> confirmed = new CompletableFuture<>();
    private int previous;
    private int requested;

    WindowMode(Player player, Lifetime lifetime, int ticket,LongSupplier deadline) {
        this.player = player;
        this.lifetime = lifetime;
        this.ticket = ticket;
        this.deadline = deadline;
    }

    private static Refresh.Mode mode(Display.Mode mode) {
        return new Refresh.Mode(mode.getModeId(),mode.getPhysicalWidth(),
                mode.getPhysicalHeight(),mode.getRefreshRate());
    }

    float matchDisplayRate(double fps) {
        if (!ui.post(() -> request(fps))) return 0;
        try {
            return confirmed.get(timeLeft(),TimeUnit.MILLISECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (ExecutionException | TimeoutException failed) {
            return 0;
        } finally {
            confirmed.cancel(false);
        }
    }

    private long timeLeft() {
        return Refresh.waitMillis(SystemClock.elapsedRealtime(),deadline.getAsLong());
    }

    private boolean active() {
        return !confirmed.isDone() && lifetime.current(ticket) && timeLeft() > 0;
    }

    private void request(double fps) {
        Display display = player.getDisplay();
        if (!active() || display == null) {
            confirmed.complete(0f);
            return;
        }
        Refresh.Mode current = mode(display.getMode());
        ArrayList<Refresh.Mode> modes = new ArrayList<>();
        for (Display.Mode supported : display.getSupportedModes()) modes.add(mode(supported));
        Refresh.Mode target = Refresh.choose(fps,current,modes);
        Window window = player.getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        previous = params.preferredDisplayModeId;
        requested = target.id();
        params.preferredDisplayModeId = requested;
        window.setAttributes(params);
        if (Refresh.confirmed(target,current)) confirmed.complete(current.hz());
        else awaitMode(display,new Refresh.Switch(target),SystemClock.elapsedRealtime());
    }

    private void awaitMode(Display display, Refresh.Switch change, long start) {
        if (!active() || !display.isValid()) {
            close();
            return;
        }
        Refresh.Mode actual = mode(display.getMode());
        switch (change.check(actual,SystemClock.elapsedRealtime() - start)) {
            case ACTIVE -> confirmed.complete(actual.hz());
            case WAITING -> ui.postDelayed(() -> awaitMode(display,change,start),CHECK_MS);
            case EXPIRED -> close();
        }
    }

    void close() {
        confirmed.complete(0f);
        if (requested == 0) return;
        Window window = player.getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        if (params.preferredDisplayModeId == requested) {
            params.preferredDisplayModeId = previous;
            window.setAttributes(params);
        }
        requested = 0;
    }
}
