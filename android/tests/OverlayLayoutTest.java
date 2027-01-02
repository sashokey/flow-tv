package local.flowtv.player;

public final class OverlayLayoutTest {
    private static void near(double actual, double expected, double tolerance) {
        if (Math.abs(actual - expected) > tolerance || !Double.isFinite(actual))
            throw new AssertionError(actual + " vs " + expected);
    }

    private static void verify(int width, int height) {
        OverlayLayout panel = new OverlayLayout(width, height);
        near(panel.inset, 0.05 * width, 1);
        near(panel.middle, 0.5 * width, 1);
        near(panel.spacing, 0.124 * width, 2);
        near(panel.controlsY, 0.736 * height, 2);
        near(panel.timelineY, 0.873 * height, 2);
        near(panel.clockY, 0.914 * height, 2);
        near(panel.primary, 0.155 * height, 1);
        int optionRadius = panel.stopSize / 2;
        if (panel.titleY - panel.titleHeight / 2 < 0.05 * height - 1
                || panel.titleY + panel.titleHeight / 2 >= panel.controlsY - panel.primary / 2
                || panel.chaptersX - optionRadius < panel.inset
                || panel.audioX(true) - panel.chaptersX < panel.stopSize + panel.pixels(8)
                || panel.audioX(true) + optionRadius >= panel.middle - panel.spacing - panel.skipSize / 2
                || panel.audioX(false) != panel.chaptersX)
            throw new AssertionError("Title or options outside safe area");
        int clock = panel.pixels(128);
        int hint = panel.hintWidth(clock, panel.pixels(72));
        if (hint < panel.pixels(400) || panel.middle - hint / 2 <= panel.inset + clock
                || panel.hintWidth(panel.pixels(72), clock) != hint)
            throw new AssertionError("Hint overlaps time");
        if (panel.stopX + panel.stopSize / 2 > width - panel.inset + 1
                || panel.middle + panel.spacing + panel.skipSize / 2 >= panel.stopX - panel.stopSize / 2
                || panel.spacing - (panel.primary + panel.skipSize) / 2 < panel.pixels(8)
                || panel.controlsY + panel.primary / 2 >= panel.timelineY - panel.pixels(7)
                || panel.clockY + panel.pixels(16) > height * 0.95 + 1)
            throw new AssertionError("Unsafe layout");
        near(panel.playhead(2238, 6720), (0.05 + 0.9 * 2238 / 6720) * width, 1);
        near(panel.playhead(0, 0), panel.inset, 0);
        near(panel.playhead(-1, 200), panel.inset, 0);
        near(panel.playhead(300, 200), width - panel.inset, 0);
        near(panel.playhead(Long.MAX_VALUE, Long.MAX_VALUE), width - panel.inset, 0);
    }

    public static void main(String[] args) {
        verify(1280, 720);
        verify(1672, 941);
        verify(1920, 1080);
        verify(3840, 2160);
        if (PlaybackControls.SKIP_SECONDS != 10) throw new AssertionError();
        PlaybackControls controls = new PlaybackControls();
        if (controls.seek(123, 0, 0, PlaybackControls.Command.FORWARD) != 10000123L)
            throw new AssertionError();
        System.out.println("OverlayLayoutTest passed");
    }
}
