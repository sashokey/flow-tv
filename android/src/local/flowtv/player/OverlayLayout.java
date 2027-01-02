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
    final int chaptersX;
    final int titleHeight;
    final int titleY;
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
        chaptersX = inset + stopSize / 2;
        titleHeight = pixels(46);
        titleY = Math.round(height * 0.05f) + titleHeight / 2;
        controlsY = height - pixels(143);
        timelineY = height - pixels(69);
        clockY = height - pixels(46);
    }

    int pixels(int units) {
        return Math.round(scale * units);
    }

    int audioX(boolean chapters) {
        return chaptersX + (chapters ? pixels(76) : 0);
    }

    int hintWidth(int elapsed, int total) {
        return Math.max(0, 2 * (middle - inset - Math.max(elapsed,total) - pixels(16)));
    }

    float playhead(long position, long duration) {
        if (duration <= 0 || position <= 0) return inset;
        if (position >= duration) return end;
        return inset + (float)((double)position / duration * (end - inset));
    }
}
