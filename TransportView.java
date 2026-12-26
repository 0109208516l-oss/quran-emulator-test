package com.instinct.quran2;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * The transport controls are drawn as shapes, not set as a font glyph: a glyph like ▶ depends on
 * the device font and can come out as a dot, which reads as a broken button.
 */
public class TransportView extends View {

    public static final int PREV = 0, PLAY = 1, NEXT = 2;

    private final int kind;
    private boolean playing;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);

    public TransportView(Context c, int kind) {
        super(c);
        this.kind = kind;
        float d = c.getResources().getDisplayMetrics().density;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFE8C87A);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2f * d);
        ring.setColor(0x66E8C87A);
        setContentDescription(kind == PREV ? "السابق" : kind == NEXT ? "التالي" : "تشغيل");
    }

    public void setPlaying(boolean p) {
        playing = p;
        if (kind == PLAY) setContentDescription(p ? "إيقاف" : "تشغيل");
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float s = Math.min(w, h) * 0.30f;
        Path t = new Path();

        if (kind == PLAY) {
            cv.drawCircle(cx, cy, s * 1.7f, ring);
            if (!playing) {
                t.moveTo(cx - s * 0.55f, cy - s);
                t.lineTo(cx + s * 0.95f, cy);
                t.lineTo(cx - s * 0.55f, cy + s);
                t.close();
                cv.drawPath(t, fill);
            } else {
                float bw = s * 0.45f;
                cv.drawRect(cx - s * 0.8f, cy - s, cx - s * 0.8f + bw, cy + s, fill);
                cv.drawRect(cx + s * 0.35f, cy - s, cx + s * 0.35f + bw, cy + s, fill);
            }
        } else if (kind == PREV) {
            t.moveTo(cx + s * 0.85f, cy - s);
            t.lineTo(cx - s * 0.45f, cy);
            t.lineTo(cx + s * 0.85f, cy + s);
            t.close();
            cv.drawPath(t, fill);
            cv.drawRect(cx - s * 1.0f, cy - s, cx - s * 0.62f, cy + s, fill);
        } else {
            t.moveTo(cx - s * 0.85f, cy - s);
            t.lineTo(cx + s * 0.45f, cy);
            t.lineTo(cx - s * 0.85f, cy + s);
            t.close();
            cv.drawPath(t, fill);
            cv.drawRect(cx + s * 0.62f, cy - s, cx + s * 1.0f, cy + s, fill);
        }
    }
}
