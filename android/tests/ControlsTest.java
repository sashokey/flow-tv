package local.flowtv.player;

import android.view.KeyEvent;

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
        System.out.println("ControlsTest passed");
    }

    private static void requireNavigation(PlaybackControls controls) {
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_RIGHT,1) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_LEFT,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_DPAD_CENTER,0) == PlaybackControls.Command.SYSTEM);
        require(controls.onKey(KeyEvent.KEYCODE_ENTER,0) == PlaybackControls.Command.SYSTEM);
    }
}
