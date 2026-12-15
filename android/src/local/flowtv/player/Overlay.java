package local.flowtv.player;

import android.content.Context;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
    private final TransportButton backward;
    private final TransportButton toggle;
    private final TransportButton forward;
    private final TransportButton stop;
    private final TextView elapsed;
    private final TextView total;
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
        backward = new TransportButton(context, Command.BACKWARD, action);
        toggle = new TransportButton(context, Command.TOGGLE, action);
        forward = new TransportButton(context, Command.FORWARD, action);
        stop = new TransportButton(context, Command.STOP, action);
        elapsed = clock(context, Gravity.LEFT);
        total = clock(context, Gravity.RIGHT);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0, 0, 0x21000000, 0xb9000000, 0xf5000000}));
        setWillNotDraw(false);
        addView(backward);
        addView(toggle);
        addView(forward);
        addView(stop);
        addView(elapsed);
        addView(total);
        setVisibility(GONE);
        parent.addView(this, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static TextView clock(Context context, int side) {
        TextView view = new TextView(context);
        view.setTextColor(Color.WHITE);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setFontFeatureSettings("tnum");
        view.setIncludeFontPadding(false);
        view.setGravity(side | Gravity.CENTER_VERTICAL);
        view.setMaxLines(1);
        return view;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        panel = new OverlayLayout(width, height);
        measureButton(backward, panel.skipSize);
        measureButton(toggle, panel.primary);
        measureButton(forward, panel.skipSize);
        measureButton(stop, panel.stopSize);
        measureClock(elapsed);
        measureClock(total);
    }

    private void measureButton(View view, int size) {
        int spec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
        view.measure(spec, spec);
    }

    private void measureClock(TextView clock) {
        float fontScale = getResources().getConfiguration().fontScale;
        float size = panel.scale * Math.min(25f, 19f * fontScale);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        clock.measure(MeasureSpec.makeMeasureSpec(panel.middle - panel.inset, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(panel.pixels(32), MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        placeButton(backward, panel.middle - panel.spacing);
        placeButton(toggle, panel.middle);
        placeButton(forward, panel.middle + panel.spacing);
        placeButton(stop, panel.stopX);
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
        paint.setStrokeWidth(5 * panel.scale);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xff84888c);
        canvas.drawLine(panel.inset, y, panel.end, y, paint);
        paint.setColor(TransportButton.MINT);
        canvas.drawLine(panel.inset, y, x, y, paint);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(x, y, 7 * panel.scale, paint);
    }

    void update(long position, long duration, boolean paused) {
        this.position = Math.max(0, position);
        this.duration = Math.max(0, duration);
        toggle.setPaused(paused);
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
        toggle.requestFocus();
    }

    void hide() {
        setVisibility(GONE);
    }
}
