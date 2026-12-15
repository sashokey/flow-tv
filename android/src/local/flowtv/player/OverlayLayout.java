package local.flowtv.player;

final class OverlayLayout {
    final float scale;
    final int inset;
    final int middle;
    final int spacing;
    final int primary;
    final int skipSize;
    final int stopSize;
    final int stopX;
    final int controlsY;
    final int timelineY;
    final int clockY;
    final int end;

    OverlayLayout(int width, int height) {
        scale = Math.min(width / 960f, height / 540f);
        inset = Math.round(width * 0.05f);
        end = width - inset;
        middle = width / 2;
        spacing = pixels(119);
        primary = Math.round(83.7f * scale);
        skipSize = pixels(70);
        stopSize = pixels(58);
        stopX = end - (stopSize + 1) / 2;
        controlsY = height - pixels(143);
        timelineY = height - pixels(69);
        clockY = height - pixels(46);
    }

    int pixels(int units) {
        return Math.round(scale * units);
    }

    float playhead(long position, long duration) {
        if (duration <= 0 || position <= 0) return inset;
        if (position >= duration) return end;
        return inset + (float)((double)position / duration * (end - inset));
    }
}
