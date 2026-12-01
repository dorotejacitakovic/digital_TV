package rs.m11.iptv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Traka napretka emisije: podloga, roze ombre prelaz do trenutne pozicije i kružić na mestu do kog je
 * slika stigla. Vrednost 0–1000.
 */
final class ProgressLine extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float line, radius;
    private int progress;

    ProgressLine(Context c) {
        super(c);
        line = Ui.dp(c, 4);
        radius = Ui.dp(c, 6);
        knobRing.setStyle(Paint.Style.STROKE);
        knobRing.setStrokeWidth(Ui.dp(c, 2.5f));
        setMinimumHeight(Math.round(radius * 2 + Ui.dp(c, 4)));
    }

    void setProgress(int value) {
        progress = Math.max(0, Math.min(1000, value));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int h = Math.round(radius * 2 + Ui.dp(getContext(), 4));
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthSpec), resolveSize(h, heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float left = radius, right = getWidth() - radius;
        if (right <= left) return;
        float cy = getHeight() / 2f;
        float x = left + (right - left) * progress / 1000f;
        track.setColor(0x33FFFFFF);
        rect.set(left, cy - line / 2, right, cy + line / 2);
        canvas.drawRoundRect(rect, line / 2, line / 2, track);

        // ombre: svetlija → tamnija roze
        fill.setShader(new LinearGradient(left, 0, right, 0, Ui.ACCENT, Ui.ACCENT_DEEP, Shader.TileMode.CLAMP));
        rect.set(left, cy - line / 2, x, cy + line / 2);
        canvas.drawRoundRect(rect, line / 2, line / 2, fill);

        knob.setColor(0xFFFFFFFF);
        canvas.drawCircle(x, cy, radius, knob);
        knobRing.setColor(Ui.ACCENT);
        canvas.drawCircle(x, cy, radius - knobRing.getStrokeWidth() / 2, knobRing);
    }
}
