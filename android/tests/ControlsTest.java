package local.flowtv.player;

import android.view.KeyEvent;
import local.flowtv.player.PlaybackControls.Command;

public final class ControlsTest {
    static void require(boolean valid) {if (!valid) throw new AssertionError();}
    public static void main(String[] args) {
        PlaybackControls controls = new PlaybackControls();
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0) == PlaybackControls.Command.TOGGLE);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,1) == PlaybackControls.Command.NONE);
        requireNavigation(controls);
        controls.hide();
        require(controls.onKey(KeyEvent.KEYCODE_MEDIA_PAUSE,0) == PlaybackControls.Command.PAUSE);
        requireNavigation(controls);
        require(controls.onKey(KeyEvent.KEYCODE_MEDIA_REWIND,0) == PlaybackControls.Command.BACKWARD);
        require(controls.onKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,0) == PlaybackControls.Command.FORWARD);
        controls.hide();
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,0) == PlaybackControls.Command.FORWARD);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,1) == PlaybackControls.Command.FORWARD);
        requireNavigation(controls);
        controls.hide();
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0) == PlaybackControls.Command.BACKWARD);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,1) == PlaybackControls.Command.BACKWARD);
        require(controls.onKey(KeyEvent.KEYCODE_MEDIA_STOP,0) == PlaybackControls.Command.STOP);
        require(controls.onKey(KeyEvent.KEYCODE_VOLUME_UP,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_BACK,0) == PlaybackControls.Command.DISMISS);
        require(controls.onKey(KeyEvent.KEYCODE_BACK,0) == PlaybackControls.Command.STOP);
        require(controls.seek(20000000,4000000,28000000,PlaybackControls.Command.FORWARD)==27900000);
        require(controls.seek(8000000,4000000,28000000,PlaybackControls.Command.BACKWARD)==4000000);
        require(controls.seek(12000000,4000000,28000000,PlaybackControls.Command.FORWARD)==22000000);
        require(controls.back(false)==PlaybackControls.Command.SYSTEM);
        controls.reveal();
        requireNavigation(controls);
        require(controls.back(true)==PlaybackControls.Command.DISMISS);
        require(controls.back(true)==PlaybackControls.Command.STOP);
        require(controls.onKey(KeyEvent.KEYCODE_BACK,1)==PlaybackControls.Command.NONE);
        require(PlaybackControls.platformBack(36));
        require(!PlaybackControls.platformBack(34));
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_UP,0)==PlaybackControls.Command.FOCUS);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0)==PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,0)==PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0)==PlaybackControls.Command.SYSTEM);
        require(controls.back(true)==PlaybackControls.Command.DISMISS);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0)==PlaybackControls.Command.BACKWARD);
        heldSeekAcceleratesAndResets();
        timelineCommitsOnlyOnSelection();
        leavingTimelineDiscardsPreview();
        System.out.println("ControlsTest passed");
    }

    private static void timelineCommitsOnlyOnSelection() {
        PlaybackControls controls = new PlaybackControls();
        require(!controls.autoHide(false));
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0) == Command.FOCUS);
        require(controls.autoHide(false));
        require(!controls.autoHide(true));
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,1) == Command.NONE);
        Command enter = controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0);
        require(enter == Command.TIMELINE);
        controls.preview(25_000_000,4_000_000,80_000_000,enter);
        require(!controls.autoHide(false));
        require(controls.scrubbing());
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0) == Command.NONE);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,1) == Command.NONE);
        require(controls.displayPosition(26_000_000) == 25_000_000);
        Command right = controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,0);
        require(right == Command.PREVIEW_FORWARD);
        controls.preview(27_000_000,4_000_000,80_000_000,right);
        require(controls.displayPosition(28_000_000) == 35_000_000);
        controls.preview(29_000_000,4_000_000,80_000_000,controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,24));
        require(controls.displayPosition(30_000_000) == 79_900_000);
        Command left = controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0);
        require(left == Command.PREVIEW_BACKWARD);
        controls.preview(31_000_000,4_000_000,80_000_000,left);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0) == Command.COMMIT);
        require(controls.commit() == 69_900_000);
        require(!controls.scrubbing());
        require(controls.autoHide(false));
        requireNavigation(controls);
        controls.preview(42_000_000,0,0,controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0));
        Command rewind = controls.onKey(KeyEvent.KEYCODE_MEDIA_REWIND,0);
        require(rewind == Command.PREVIEW_BACKWARD);
        controls.preview(43_000_000,0,0,rewind);
        require(controls.onKey(KeyEvent.KEYCODE_ENTER,0) == Command.COMMIT);
        require(controls.commit() == 32_000_000);
    }

    private static void leavingTimelineDiscardsPreview() {
        PlaybackControls controls = new PlaybackControls();
        controls.reveal();
        for (int cancel : new int[]{KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_BACK}) {
            controls.preview(9_000_000,5_000_000,0,controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0));
            controls.preview(9_000_000,5_000_000,0,controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0));
            require(controls.displayPosition(9_000_000) == 5_000_000);
            require(controls.onKey(cancel,0) == Command.FOCUS);
            require(!controls.scrubbing());
            require(controls.displayPosition(12_000_000) == 12_000_000);
            requireNavigation(controls);
        }
        controls.preview(0,0,0,controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0));
        require(controls.back(true) == Command.FOCUS);
        require(controls.back(true) == Command.DISMISS);
        require(controls.back(true) == Command.STOP);
        controls.reveal();
        controls.preview(0,0,0,controls.onKey(KeyEvent.KEYCODE_DPAD_DOWN,0));
        require(controls.onKey(KeyEvent.KEYCODE_MEDIA_STOP,0) == Command.STOP);
        controls.hide();
        require(!controls.scrubbing());
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0) == Command.TOGGLE);
    }

    private static void heldSeekAcceleratesAndResets() {
        PlaybackControls controls = new PlaybackControls();
        int right = KeyEvent.KEYCODE_DPAD_RIGHT;
        require(controls.seek(0,0,0,controls.onKey(right,0)) == 10_000_000);
        require(controls.seek(0,0,0,controls.onKey(right,1)) == 10_000_000);
        require(controls.seek(0,0,0,controls.onKey(right,8)) == 30_000_000);
        require(controls.seek(0,0,0,controls.onKey(right,24)) == 60_000_000);
        require(controls.seek(Long.MAX_VALUE - 40_000_000,0,Long.MAX_VALUE,controls.onKey(right,25))
                == Long.MAX_VALUE - 100_000);
        require(controls.onKey(right,0) == Command.SYSTEM);
        require(controls.seek(0,0,0,Command.FORWARD) == 10_000_000);
        controls.hide();
        int left = KeyEvent.KEYCODE_DPAD_LEFT;
        require(controls.onKey(left,0) == Command.BACKWARD);
        require(controls.seek(80_000_000,0,0,controls.onKey(left,40)) == 20_000_000);
        require(controls.seek(80_000_000,0,0,controls.onKey(KeyEvent.KEYCODE_MEDIA_REWIND,0)) == 70_000_000);
    }

    private static void requireNavigation(PlaybackControls controls) {
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,1) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_ENTER,0) == PlaybackControls.Command.SYSTEM);
    }
}
