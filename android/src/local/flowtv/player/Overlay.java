package local.flowtv.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DecimalStyle;
import java.util.Locale;
import java.util.function.Consumer;
import local.flowtv.player.PlaybackControls.Command;

final class Overlay extends ViewGroup {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TransportButton chapters;
    private final TransportButton audio;
    private final TransportButton backward;
    private final TransportButton toggle;
    private final TransportButton forward;
    private final TransportButton stop;
    private TransportButton returnTo;
    private final TextView title;
    private final TextView timeline;
    private final TextView elapsed;
    private final TextView total;
    private final String timelineLabel;
    private final String seekHint;
    private boolean scrubbing;
    private final DateTimeFormatter hours;
    private OverlayLayout panel = new OverlayLayout(0, 0);
    private long position;
    private long duration;
    private long shownSecond = -1;
    private long shownTotal = -1;

    Overlay(FrameLayout parent, Consumer<Command> action) {
        super(parent.getContext());
        Context context = parent.getContext();
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        hours = DateTimeFormatter.ofPattern("HH:mm:ss", locale).withDecimalStyle(DecimalStyle.of(locale));
        chapters = new TransportButton(context, Command.CHAPTERS, action);
        audio = new TransportButton(context, Command.AUDIO, action);
        chapters.setVisibility(GONE);
        audio.setVisibility(GONE);
        backward = new TransportButton(context, Command.BACKWARD, action);
        toggle = new TransportButton(context, Command.TOGGLE, action);
        forward = new TransportButton(context, Command.FORWARD, action);
        stop = new TransportButton(context, Command.STOP, action);
        returnTo = toggle;
        title = label(context, Gravity.START);
        elapsed = label(context, Gravity.LEFT);
        total = label(context, Gravity.RIGHT);
        timeline = label(context, Gravity.CENTER);
        timelineLabel = "↓ " + Strings.text(context, R.string.timeline);
        seekHint = Strings.text(context, R.string.seek_hint);
        timeline.setText(timelineLabel);
        timeline.setDefaultFocusHighlightEnabled(false);
        timeline.setOnClickListener(view -> action.accept(scrubbing ? Command.COMMIT : Command.TIMELINE));
        timeline.setFocusable(false);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xd9000000, 0, 0x21000000, 0xb9000000, 0xf5000000}));
        setWillNotDraw(false);
        addView(title);
        for (TransportButton button : new TransportButton[]{chapters, audio, backward, toggle, forward, stop}) {
            button.setOnFocusChangeListener((view, focused) -> {
                if (focused) {
                    returnTo = button;
                    timeline.setText(button == chapters || button == audio
                            ? button.getContentDescription() : timelineLabel);
                }
            });
            addView(button);
        }
        addView(timeline);
        addView(elapsed);
        addView(total);
        setVisibility(GONE);
        parent.addView(this, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static TextView label(Context context, int side) {
        TextView view = new TextView(context);
        view.setTextColor(Color.WHITE);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setFontFeatureSettings("tnum");
        view.setIncludeFontPadding(false);
        view.setGravity(side | Gravity.CENTER_VERTICAL);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    void metadata(String name, boolean hasChapters, boolean hasAudio) {
        if (!TextUtils.equals(title.getText(), name)) title.setText(name);
        chapters.setVisibility(hasChapters ? VISIBLE : GONE);
        audio.setVisibility(hasAudio ? VISIBLE : GONE);
        if (getVisibility() == VISIBLE && !hasFocus()) toggle.requestFocus();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        panel = new OverlayLayout(width, height);
        measureButton(chapters, panel.stopSize);
        measureButton(audio, panel.stopSize);
        measureButton(backward, panel.skipSize);
        measureButton(toggle, panel.primary);
        measureButton(forward, panel.skipSize);
        measureButton(stop, panel.stopSize);
        int halfWidth = panel.middle - panel.inset;
        measureLabel(title, panel.end - panel.inset, panel.titleHeight, 28);
        measureLabel(elapsed, halfWidth, panel.pixels(32), 19);
        measureLabel(total, halfWidth, panel.pixels(32), 19);
        int hintWidth = panel.hintWidth(elapsed.getMeasuredWidth(), total.getMeasuredWidth());
        measureLabel(timeline, hintWidth, panel.pixels(32), 16);
    }

    private void measureButton(View view, int size) {
        int spec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
        view.measure(spec, spec);
    }

    private void measureLabel(TextView view, int width, int height, int font) {
        float fontScale = getResources().getConfiguration().fontScale;
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, panel.scale * font * Math.min(1.3f, fontScale));
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int titleX = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? panel.end - title.getMeasuredWidth() : panel.inset;
        place(title, titleX, panel.titleY);
        placeButton(chapters, panel.chaptersX);
        placeButton(audio, panel.audioX(chapters.getVisibility() == VISIBLE));
        placeButton(backward, panel.middle - panel.spacing);
        placeButton(toggle, panel.middle);
        placeButton(forward, panel.middle + panel.spacing);
        placeButton(stop, panel.stopX);
        place(timeline, panel.middle - timeline.getMeasuredWidth() / 2, panel.clockY);
        place(elapsed, panel.inset, panel.clockY);
        place(total, panel.end - total.getMeasuredWidth(), panel.clockY);
    }

    private void placeButton(View button, int center) {
        place(button, center - button.getMeasuredWidth() / 2, panel.controlsY);
    }

    private void place(View child, int x, int centerY) {
        int y = centerY - child.getMeasuredHeight() / 2;
        child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
    }

    @Override protected void onDraw(Canvas canvas) {
        float x = panel.playhead(position, duration);
        float y = panel.timelineY;
        paint.setStrokeWidth((scrubbing ? 8 : 5) * panel.scale);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xff84888c);
        canvas.drawLine(panel.inset, y, panel.end, y, paint);
        paint.setColor(TransportButton.MINT);
        canvas.drawLine(panel.inset, y, x, y, paint);
        if (scrubbing) {
            canvas.drawCircle(x, y, 11 * panel.scale, paint);
            paint.setColor(Color.BLACK);
            canvas.drawCircle(x, y, 9 * panel.scale, paint);
        }
        paint.setColor(Color.WHITE);
        canvas.drawCircle(x, y, 7 * panel.scale, paint);
    }

    void update(long position, long duration, boolean paused, boolean scrubbing) {
        this.position = Math.max(0, position);
        this.duration = Math.max(0, duration);
        toggle.setPaused(paused);
        if (this.scrubbing != scrubbing) {
            this.scrubbing = scrubbing;
            timeline.setTextColor(scrubbing ? TransportButton.MINT : Color.WHITE);
            if (scrubbing) {
                timeline.setText(seekHint);
                timeline.setFocusable(true);
                timeline.requestFocus();
            } else {
                if (!returnTo.requestFocus()) toggle.requestFocus();
                timeline.setFocusable(false);
            }
        }
        if (getVisibility() == VISIBLE) showTime();
    }

    private void showTime() {
        long seconds = position / 1_000_000;
        long length = duration / 1_000_000;
        if (shownTotal != length) total.setText(timestamp(length, length));
        if (shownSecond != seconds || shownTotal != length) elapsed.setText(timestamp(seconds, length));
        shownTotal = length;
        shownSecond = seconds;
        invalidate();
    }

    private String timestamp(long seconds, long length) {
        if (length >= 3600 && seconds < 86400) return hours.format(LocalTime.ofSecondOfDay(seconds));
        return DateUtils.formatElapsedTime(seconds);
    }

    void reveal() {
        if (getVisibility() == VISIBLE) return;
        showTime();
        setVisibility(VISIBLE);
        if (scrubbing) timeline.requestFocus();
        else toggle.requestFocus();
    }

    void hide() {
        setVisibility(GONE);
    }
}
