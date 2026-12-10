package org.ham.qmxpan;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The FT8/FT4 view, like WSJT-X's Wide Graph: one waterfall of the 0-3000 Hz
 * audio band above the dial, newest at the top, with the stations from the
 * last decoded slot labelled on their traces and the TX frequency marked.
 * Tap anywhere to move the TX frequency there.
 */
final class FtxWaterfallView extends View {
    private static final int ROWS = 360;
    private static final double MAX_HZ = FtxDecoder.WF_BINS * FtxDecoder.WF_HZ_PER_BIN;   // ~3000

    private final FtxDecoder fx;
    private final FtxQso qso;
    private final Runnable onTx;
    private final float dens;
    private final Bitmap bmp = Bitmap.createBitmap(FtxDecoder.WF_BINS, ROWS, Bitmap.Config.ARGB_8888);
    private final int[] pal = new int[256];
    private final int[] line = new int[FtxDecoder.WF_BINS];
    private int top;   // bitmap row holding the newest line
    private final List<byte[]> fresh = new ArrayList<>();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint scaleBg = new Paint(), tick = new Paint(Paint.ANTI_ALIAS_FLAG),
            tx = new Paint(), txLine = new Paint(), tag = new Paint(Paint.ANTI_ALIAS_FLAG),
            tagBg = new Paint(Paint.ANTI_ALIAS_FLAG);

    FtxWaterfallView(Context c, FtxDecoder fx, FtxQso qso, Runnable onTx) {
        super(c);
        this.fx = fx;
        this.qso = qso;
        this.onTx = onTx;
        dens = c.getResources().getDisplayMetrics().density;
        float[][] stops = {
                {0.00f, 8, 10, 16}, {0.14f, 12, 22, 80}, {0.30f, 0, 70, 190},
                {0.45f, 0, 170, 210}, {0.60f, 40, 210, 70}, {0.75f, 245, 225, 0},
                {0.88f, 255, 90, 0}, {1.00f, 255, 255, 255}};
        for (int i = 0; i < 256; i++) {
            float v = i / 255f;
            int s = 0;
            while (s < stops.length - 2 && v > stops[s + 1][0]) s++;
            float[] a = stops[s], b = stops[s + 1];
            float f = Math.max(0, Math.min(1, (v - a[0]) / (b[0] - a[0])));
            pal[i] = Color.rgb(Math.round(a[1] + (b[1] - a[1]) * f), Math.round(a[2] + (b[2] - a[2]) * f),
                    Math.round(a[3] + (b[3] - a[3]) * f));
        }
        bmp.eraseColor(pal[0]);
        scaleBg.setColor(Color.rgb(21, 26, 33));
        tick.setColor(Color.rgb(235, 240, 245));
        tick.setTextSize(14 * dens);
        tick.setTextAlign(Paint.Align.CENTER);
        tick.setStrokeWidth(dens);
        tx.setColor(Color.argb(70, 255, 60, 60));
        txLine.setColor(Color.rgb(255, 82, 82));
        txLine.setStrokeWidth(2 * dens);
        tag.setTextSize(14 * dens);
        tag.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tag.setTextAlign(Paint.Align.CENTER);
        tagBg.setColor(Color.argb(200, 10, 12, 16));
    }

    private float xOf(double hz, float w) {
        return (float) (hz / MAX_HZ * w);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float scaleH = 30 * dens;
        // new rows into the bitmap ring (newest at 'top')
        fresh.clear();
        fx.drainWaterfall(fresh);
        for (byte[] r : fresh) {
            top = (top - 1 + ROWS) % ROWS;
            for (int k = 0; k < line.length; k++) line[k] = pal[r[k] & 0xff];
            bmp.setPixels(line, 0, line.length, 0, top, line.length, 1);
        }
        // draw the ring: rows top..end, then 0..top-1
        float areaH = h - scaleH;
        float rowH = areaH / ROWS;
        int firstPart = ROWS - top;
        c.drawBitmap(bmp, new Rect(0, top, line.length, ROWS),
                new RectF(0, scaleH, w, scaleH + firstPart * rowH), bmpPaint);
        if (top > 0) {
            c.drawBitmap(bmp, new Rect(0, 0, line.length, top),
                    new RectF(0, scaleH + firstPart * rowH, w, h), bmpPaint);
        }
        // scale
        c.drawRect(0, 0, w, scaleH, scaleBg);
        for (int f = 0; f <= 3000; f += 250) {
            float x = xOf(f, w);
            c.drawLine(x, scaleH - (f % 500 == 0 ? 8 : 4) * dens, x, scaleH, tick);
            if (f % 500 == 0 && f > 0 && f < 3000) c.drawText(String.valueOf(f), x, scaleH - 11 * dens, tick);
        }
        // TX frequency (an FT8 signal is about 50 Hz wide; FT4 about 83)
        double bw = fx.ft4Now ? 83 : 50;
        float x0 = xOf(qso.txHz, w), x1 = xOf(qso.txHz + bw, w);
        c.drawRect(x0, scaleH, x1, h, tx);
        c.drawLine(x0, 0, x0, h, txLine);
        c.drawLine(x1, 0, x1, h, txLine);
        // stations from the latest slot
        List<FtxDecoder.Decode> all = fx.snapshot();
        long last = -1;
        for (FtxDecoder.Decode d : all) last = Math.max(last, d.slotMs);
        if (last < 0 || System.currentTimeMillis() - last > 60_000) return;
        String me = qso.myCall();
        float[] rowRight = new float[4];
        java.util.Arrays.fill(rowRight, -1e9f);
        float tagH = 20 * dens;
        for (FtxDecoder.Decode d : all) {
            if (d.slotMs != last) continue;
            String call = FtxQso.sender(d.text);
            if (call.isEmpty()) continue;
            float x = xOf(d.audioHz + bw / 2, w);
            float tw = tag.measureText(call) + 8 * dens;
            int row = 0;
            while (row < rowRight.length - 1 && x - tw / 2 < rowRight[row] + 4 * dens) row++;
            rowRight[row] = x + tw / 2;
            float y = scaleH + 6 * dens + row * (tagH + 3 * dens);
            c.drawRoundRect(x - tw / 2, y, x + tw / 2, y + tagH, 5 * dens, 5 * dens, tagBg);
            boolean mine = !me.isEmpty() && (" " + d.text + " ").contains(" " + me + " ");
            tag.setColor(mine ? Color.rgb(255, 82, 82) : d.text.startsWith("CQ ") ? Color.rgb(46, 204, 113)
                    : Color.rgb(235, 240, 245));
            c.drawText(call, x, y + tagH - 5 * dens, tag);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            double hz = e.getX() / getWidth() * MAX_HZ;
            qso.txHz = (int) Math.max(200, Math.min(2900, Math.round(hz / 10) * 10));
            if (onTx != null) onTx.run();
            invalidate();
        }
        return true;
    }

    static String fmt(int hz) {
        return String.format(Locale.US, "%d Hz", hz);
    }
}
