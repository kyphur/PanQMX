package org.ham.qmxpan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.util.Arrays;

/** Dark, high-contrast spectrum plot: -24 kHz .. +24 kHz around the I/Q centre. */
final class SpectrumView extends View {
    private float[] db;
    private final Paint trace = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Paint centre = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint();
    private final float density;

    SpectrumView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        trace.setColor(Color.rgb(79, 195, 247));
        trace.setStrokeWidth(2 * density);
        trace.setStyle(Paint.Style.STROKE);
        grid.setColor(Color.rgb(42, 50, 64));
        grid.setStrokeWidth(density);
        centre.setColor(Color.rgb(255, 82, 82));
        centre.setStrokeWidth(density);
        border.setColor(Color.rgb(85, 96, 112));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(density);
        text.setColor(Color.rgb(232, 238, 244));
        text.setTextSize(14 * density);
        setBackgroundColor(Color.rgb(11, 14, 18));
    }

    void setData(float[] db) {
        this.db = db;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float left = 56 * density, right = getWidth() - 12 * density;
        float top = 10 * density, bottom = getHeight() - 26 * density;
        float w = right - left, h = bottom - top;

        if (db == null) {
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText("Spectrum appears here after the Stereo test or Live spectrum",
                    getWidth() / 2f, getHeight() / 2f, text);
            return;
        }

        float[] sorted = db.clone();
        Arrays.sort(sorted);
        float floor = sorted[sorted.length / 10] - 10;
        float peak = sorted[sorted.length - 1] + 5;
        if (peak - floor < 40) peak = floor + 40;
        floor = (float) Math.floor(floor / 10) * 10;
        peak = (float) Math.ceil(peak / 10) * 10;

        // dB grid
        text.setTextAlign(Paint.Align.RIGHT);
        for (float d = floor; d <= peak; d += 10) {
            float y = bottom - (d - floor) / (peak - floor) * h;
            c.drawLine(left, y, right, y, grid);
            c.drawText(String.format("%.0f", d), left - 6 * density, y + 5 * density, text);
        }
        // kHz grid, every 6 kHz, labels every 12 kHz
        text.setTextAlign(Paint.Align.CENTER);
        for (int k = -24; k <= 24; k += 6) {
            float x = left + (k + 24) / 48f * w;
            c.drawLine(x, top, x, bottom, k == 0 ? centre : grid);
            if (k % 12 == 0) {
                c.drawText((k > 0 ? "+" : "") + k + " kHz", x, bottom + 18 * density, text);
            }
        }

        // trace: max of the bins that fall in each pixel column
        int n = db.length;
        int cols = Math.max(1, (int) w);
        float prevX = 0, prevY = 0;
        for (int col = 0; col < cols; col++) {
            int a = (int) ((long) col * n / cols);
            int b = Math.max(a + 1, (int) ((long) (col + 1) * n / cols));
            float m = -1000;
            for (int i = a; i < b && i < n; i++) m = Math.max(m, db[i]);
            float x = left + col;
            float y = bottom - (Math.max(floor, Math.min(peak, m)) - floor) / (peak - floor) * h;
            if (col > 0) c.drawLine(prevX, prevY, x, y, trace);
            prevX = x;
            prevY = y;
        }
        c.drawRect(left, top, right, bottom, border);
    }
}
