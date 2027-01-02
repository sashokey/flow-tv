package local.flowtv.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.widget.ImageButton;
import java.text.NumberFormat;
import java.util.function.Consumer;
import local.flowtv.player.PlaybackControls.Command;

final class TransportButton extends ImageButton {
    static final int MINT = 0xff38f598;
    private static final int INK = 0xff080b0c;
    private static final Path PLAY = triangle(-13, -19, -13, 19, 20, 0);
    private static final Path ARROW = triangle(-14, -19, -2, -27, 0, -14);
    private static final Path SPEAKER = triangle(-16, 0, -3, -13, -3, 13);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Command command;
    private final String seconds;
    private boolean paused;

    TransportButton(Context context, Command command, Consumer<Command> action) {
        super(context, null, 0);
        this.command = command;
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(18);
        paint.setStrokeCap(Paint.Cap.ROUND);
        seconds = NumberFormat.getIntegerInstance(context.getResources().getConfiguration()
                .getLocales().get(0)).format(PlaybackControls.SKIP_SECONDS);
        setFocusable(true);
        setDefaultFocusHighlightEnabled(false);
        setOnClickListener(v -> action.accept(command));
        updateDescription();
    }

    private static Path triangle(float x1, float y1, float x2, float y2, float x3, float y3) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        path.lineTo(x3, y3);
        path.close();
        return path;
    }

    void setPaused(boolean paused) {
        if (this.paused == paused) return;
        this.paused = paused;
        updateDescription();
        invalidate();
    }

    private void updateDescription() {
        int label = switch (command) {
            case TOGGLE -> paused ? R.string.play : R.string.pause;
            case BACKWARD -> R.string.seek_back;
            case FORWARD -> R.string.seek_forward;
            case CHAPTERS -> R.string.chapters;
            case AUDIO -> R.string.audio_tracks;
            case STOP -> R.string.stop;
            default -> throw new IllegalArgumentException();
        };
        setContentDescription(Strings.text(getContext(), label));
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.save();
        float radius = getWidth() / 2f;
        canvas.translate(radius, radius);
        paint.setStyle(Paint.Style.FILL);
        if (isFocused() || isPressed()) drawFocus(canvas, radius);
        paint.setColor(isFocused() || isPressed() ? INK : Color.WHITE);
        float scale = getWidth() / switch (command) {
            case TOGGLE -> 84f;
            case STOP, CHAPTERS, AUDIO -> 58f;
            default -> 70f;
        };
        canvas.scale(scale, scale);
        switch (command) {
            case TOGGLE -> drawToggle(canvas);
            case BACKWARD, FORWARD -> drawSkip(canvas);
            case CHAPTERS -> drawChapters(canvas);
            case AUDIO -> drawAudio(canvas);
            case STOP -> canvas.drawRoundRect(-12, -12, 12, 12, 3, 3, paint);
        }
        canvas.restore();
    }

    private void drawChapters(Canvas canvas) {
        paint.setStrokeWidth(3);
        for (int y = -9; y <= 9; y += 9) {
            canvas.drawCircle(-13, y, 2, paint);
            canvas.drawLine(-6, y, 13, y, paint);
        }
    }

    private void drawAudio(Canvas canvas) {
        canvas.drawRoundRect(-16, -6, -6, 6, 1, 1, paint);
        canvas.drawPath(SPEAKER, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        canvas.drawArc(-10, -9, 8, 9, -42, 84, false, paint);
        canvas.drawArc(-17, -16, 15, 16, -42, 84, false, paint);
    }

    private void drawFocus(Canvas canvas, float radius) {
        paint.setColor(MINT);
        canvas.drawCircle(0, 0, radius, paint);
        paint.setColor(INK);
        canvas.drawCircle(0, 0, radius * 0.94f, paint);
        paint.setColor(isPressed() ? MINT : Color.WHITE);
        canvas.drawCircle(0, 0, radius * 0.875f, paint);
    }

    private void drawToggle(Canvas canvas) {
        if (paused) {
            canvas.drawPath(PLAY, paint);
            return;
        }
        canvas.drawRoundRect(-14, -17, -4, 17, 2, 2, paint);
        canvas.drawRoundRect(4, -17, 14, 17, 2, 2, paint);
    }

    private void drawSkip(Canvas canvas) {
        canvas.save();
        if (command == Command.FORWARD) canvas.scale(-1, 1);
        canvas.drawPath(ARROW, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.2f);
        canvas.drawArc(-20.5f, -20.5f, 20.5f, 20.5f, -91, 272, false, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
        canvas.drawText(seconds, 0, -(paint.ascent() + paint.descent()) / 2, paint);
    }
}
