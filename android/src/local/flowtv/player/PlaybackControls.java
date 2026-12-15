package local.flowtv.player;

import android.view.KeyEvent;

final class PlaybackControls {
    static final int SKIP_SECONDS = 10;
    private static final long SKIP_MICROS = SKIP_SECONDS * 1_000_000L;

    enum Command { FOCUS, TOGGLE, PLAY, PAUSE, BACKWARD, FORWARD, DISMISS, STOP, NONE, SYSTEM }

    private boolean visible;
    private int heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;

    static boolean platformBack(int version) { return version >= 36; }

    void reveal() { visible = true; }

    Command back(boolean active) {
        if (!active) return Command.SYSTEM;
        if (!visible) return Command.STOP;
        hide();
        return Command.DISMISS;
    }

    void hide() {
        visible = false;
        heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;
    }

    static boolean horizontal(int key) {
        return key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    Command onKey(int key, int repeats) {
        if (repeats == 0) heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (repeats != 0) return Command.NONE;
            return back(true);
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (visible) return Command.SYSTEM;
            reveal();
            return Command.FOCUS;
        }
        if (horizontal(key)) {
            if (visible && key != heldSeekKey) return Command.SYSTEM;
            heldSeekKey = key;
        }
        if (visible && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)) {
            return repeats == 0 ? Command.SYSTEM : Command.NONE;
        }
        Command command;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: command = Command.TOGGLE; break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: command = Command.PLAY; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: command = Command.PAUSE; break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND: command = Command.BACKWARD; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: command = Command.FORWARD; break;
            case KeyEvent.KEYCODE_MEDIA_STOP: return Command.STOP;
            default: return Command.SYSTEM;
        }
        if (repeats > 0 && command != Command.FORWARD && command != Command.BACKWARD) return Command.NONE;
        reveal();
        return command;
    }

    long seek(long position, long start, long end, Command command) {
        long next = position + (command == Command.FORWARD ? SKIP_MICROS : -SKIP_MICROS);
        return Math.max(start, end > 0 ? Math.min(end - 100000L, next) : next);
    }
}
