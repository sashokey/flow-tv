package local.flowtv.player;

import android.view.KeyEvent;

final class PlaybackControls {
    static final int SKIP_SECONDS = 10;
    private static final long SKIP_MICROS = SKIP_SECONDS * 1_000_000L;

    enum Command {
        FOCUS, TOGGLE, PLAY, PAUSE, BACKWARD, FORWARD, DISMISS, STOP, NONE, SYSTEM,
        TIMELINE, PREVIEW_BACKWARD, PREVIEW_FORWARD, COMMIT, CHAPTERS, AUDIO
    }

    private boolean visible;
    private int heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;
    private int seekRepeats;
    private long previewMicros = -1;

    static boolean platformBack(int version) { return version >= 36; }

    void reveal() { visible = true; }

    boolean scrubbing() { return previewMicros >= 0; }

    boolean autoHide(boolean paused) { return visible && !paused && !scrubbing(); }

    long displayPosition(long position) { return scrubbing() ? previewMicros : position; }

    private Command cancelPreview() {
        previewMicros = -1;
        return Command.FOCUS;
    }

    Command back(boolean active) {
        if (!active) return Command.SYSTEM;
        if (scrubbing()) return cancelPreview();
        if (!visible) return Command.STOP;
        hide();
        return Command.DISMISS;
    }

    void hide() {
        visible = false;
        previewMicros = -1;
        heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;
        seekRepeats = 0;
    }

    static boolean horizontal(int key) {
        return key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    Command onKey(int key, int repeats) {
        seekRepeats = 0;
        if (repeats == 0) heldSeekKey = KeyEvent.KEYCODE_UNKNOWN;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (repeats != 0) return Command.NONE;
            return back(true);
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (repeats != 0) return Command.NONE;
            if (scrubbing()) return key == KeyEvent.KEYCODE_DPAD_UP ? cancelPreview() : Command.NONE;
            if (visible) return key == KeyEvent.KEYCODE_DPAD_DOWN ? Command.TIMELINE : Command.FOCUS;
            reveal();
            return Command.FOCUS;
        }
        if (horizontal(key) && !scrubbing()) {
            if (visible && key != heldSeekKey) return Command.SYSTEM;
            heldSeekKey = key;
        }
        if (visible && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)) {
            if (repeats != 0) return Command.NONE;
            return scrubbing() ? Command.COMMIT : Command.SYSTEM;
        }
        Command command = switch (key) {
            case KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Command.TOGGLE;
            case KeyEvent.KEYCODE_MEDIA_PLAY -> Command.PLAY;
            case KeyEvent.KEYCODE_MEDIA_PAUSE -> Command.PAUSE;
            case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> Command.BACKWARD;
            case KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Command.FORWARD;
            case KeyEvent.KEYCODE_MEDIA_STOP -> Command.STOP;
            default -> Command.SYSTEM;
        };
        if (command == Command.STOP || command == Command.SYSTEM) return command;
        if (command == Command.BACKWARD || command == Command.FORWARD) {
            seekRepeats = repeats;
            if (scrubbing()) return command == Command.FORWARD ? Command.PREVIEW_FORWARD : Command.PREVIEW_BACKWARD;
        } else if (repeats > 0) {
            return Command.NONE;
        }
        reveal();
        return command;
    }

    void preview(long position, long start, long end, Command command) {
        previewMicros = switch (command) {
            case TIMELINE -> clamp(position,start,end);
            case PREVIEW_FORWARD -> seek(previewMicros,start,end,Command.FORWARD);
            case PREVIEW_BACKWARD -> seek(previewMicros,start,end,Command.BACKWARD);
            default -> throw new IllegalArgumentException();
        };
    }

    long commit() {
        long target = previewMicros;
        previewMicros = -1;
        return target;
    }

    long seek(long position, long start, long end, Command command) {
        long step = SKIP_MICROS * (seekRepeats >= 24 ? 6 : seekRepeats >= 8 ? 3 : 1);
        long next = command == Command.FORWARD ? Math.min(position,Long.MAX_VALUE - step) + step
                : Math.max(0,position) - step;
        return clamp(next,start,end);
    }

    private static long clamp(long position, long start, long end) {
        return Math.max(start, end > 0 ? Math.min(end - 100_000L, position) : position);
    }
}
