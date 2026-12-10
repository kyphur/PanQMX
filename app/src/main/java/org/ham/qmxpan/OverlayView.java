package org.ham.qmxpan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Locale;

/**
 * Drawn on top of the GPU view: frequency scale, dial marker, receive passband,
 * status messages. Also handles touch: tap to tune, drag to fine-tune.
 */
final class OverlayView extends View {
    private final Settings set;
    private final RadioState radio;
    private final PanRenderer renderer;
    private final RadioController ctl;
    private final float dens;
    private final int slop;

    private final Paint grid = new Paint();
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dial = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialFaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stripBg = new Paint();
    private final Paint msg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint msgBg = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float downX, lastX;
    private boolean dragging;
    private double dragAccHz;
    private long lastDragSend;

    OverlayView(Context c, Settings set, RadioState radio, PanRenderer renderer, RadioController ctl) {
        super(c);
        this.set = set;
        this.radio = radio;
        this.renderer = renderer;
        this.ctl = ctl;
        dens = c.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();

        grid.setColor(Color.argb(70, 150, 170, 200));
        grid.setStrokeWidth(dens);
        label.setColor(Color.rgb(235, 240, 245));
        label.setTextSize(15 * dens);
        label.setTextAlign(Paint.Align.CENTER);
        label.setShadowLayer(3 * dens, 0, 0, Color.BLACK);
        dial.setColor(Color.rgb(255, 82, 82));
        dial.setStrokeWidth(2 * dens);
        dialFaint.setColor(Color.argb(150, 255, 82, 82));
        dialFaint.setStrokeWidth(dens);
        dialFaint.setPathEffect(new DashPathEffect(new float[]{6 * dens, 6 * dens}, 0));
        band.setColor(Color.argb(45, 255, 255, 255));
        stripBg.setColor(Color.rgb(21, 26, 33));
        msg.setColor(Color.WHITE);
        msg.setTextSize(22 * dens);
        msg.setTextAlign(Paint.Align.CENTER);
        msgBg.setColor(Color.argb(210, 21, 26, 33));
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        ViewGeom.Layout lay = ViewGeom.layout(w, h, set.viewMode, dens);
        float[] win = ViewGeom.window(set);
        long dialHz = radio.dialHz;
        long iqCentre = dialHz - set.ifOffsetHz;
        double lo = iqCentre + win[0], hi = iqCentre + win[1];
        int[] pb = RadioState.passband(radio.mode);
        double step = tickStep(hi - lo);

        if (lay.spec != null) {
            RectF r = lay.spec;
            for (double f = Math.ceil(lo / step) * step; f <= hi; f += step) {
                float x = xOf(r, f, lo, hi);
                c.drawLine(x, r.top, x, r.bottom, grid);
            }
            for (int i = 1; i < 4; i++) {
                float y = r.top + r.height() * i / 4f;
                c.drawLine(r.left, y, r.right, y, grid);
            }
            c.drawRect(xOf(r, dialHz + pb[0], lo, hi), r.top, xOf(r, dialHz + pb[1], lo, hi), r.bottom, band);
            float dx = xOf(r, dialHz, lo, hi);
            c.drawLine(dx, r.top, dx, r.bottom, dial);
        }
        if (lay.wf != null) {
            float dx = xOf(lay.wf, dialHz, lo, hi);
            c.drawLine(dx, lay.wf.top, dx, lay.wf.bottom, dialFaint);
        }
        if (lay.strip != null) {
            RectF r = lay.strip;
            c.drawRect(r, stripBg);
            for (double f = Math.ceil(lo / step) * step; f <= hi; f += step) {
                float x = xOf(r, f, lo, hi);
                c.drawLine(x, r.top, x, r.top + 5 * dens, label);
                c.drawText(freqLabel(f, step), x, r.centerY() + 6 * dens, label);
            }
            float dx = xOf(r, dialHz, lo, hi);
            Path tri = new Path();
            tri.moveTo(dx - 7 * dens, r.top);
            tri.lineTo(dx + 7 * dens, r.top);
            tri.lineTo(dx, r.top + 9 * dens);
            tri.close();
            c.drawPath(tri, dial);
        }
        ViewGeom.Geo3D g = renderer.geo;
        if (lay.plot3d != null && g != null) {
            RectF r = lay.plot3d;
            // passband on the floor, from front to back
            float[] a = g.project(r, fx(dialHz + pb[0], lo, hi), 0, 0);
            float[] b = g.project(r, fx(dialHz + pb[1], lo, hi), 0, 0);
            float[] bb = g.project(r, fx(dialHz + pb[1], lo, hi), 0, -g.depth);
            float[] ab = g.project(r, fx(dialHz + pb[0], lo, hi), 0, -g.depth);
            Path p = new Path();
            p.moveTo(a[0], a[1]);
            p.lineTo(b[0], b[1]);
            p.lineTo(bb[0], bb[1]);
            p.lineTo(ab[0], ab[1]);
            p.close();
            c.drawPath(p, band);
            float[] d0 = g.project(r, fx(dialHz, lo, hi), 0, 0);
            float[] d1 = g.project(r, fx(dialHz, lo, hi), 0, -g.depth);
            c.drawLine(d0[0], d0[1], d1[0], d1[1], dial);
            // labels along the front edge
            for (double f = Math.ceil(lo / step) * step; f <= hi; f += step) {
                float[] q = g.project(r, fx(f, lo, hi), 0, 0);
                c.drawLine(q[0], q[1], q[0], q[1] + 6 * dens, label);
                c.drawText(freqLabel(f, step), q[0], q[1] + 24 * dens, label);
            }
        }

        String message = statusMessage();
        if (message != null) {
            float cx = w / 2f, cy = h / 2f;
            float tw = msg.measureText(message);
            c.drawRoundRect(cx - tw / 2 - 24 * dens, cy - 40 * dens, cx + tw / 2 + 24 * dens,
                    cy + 22 * dens, 12 * dens, 12 * dens, msgBg);
            c.drawText(message, cx, cy, msg);
        }
    }

    private String statusMessage() {
        if (radio.demo) return null;
        boolean data = System.currentTimeMillis() - radio.lastDataMs < 1500;
        if (!data) return "Plug in the QMX (USB) - or turn on Demo in Settings";
        if (radio.looksMono) return "Left and right audio are identical - switch the QMX to IQ mode";
        return null;
    }

    /** Frequency to the 3D model's x (-1..1). */
    private static float fx(double f, double lo, double hi) {
        return (float) ((f - lo) / (hi - lo) * 2 - 1);
    }

    private static float xOf(RectF r, double f, double lo, double hi) {
        return (float) (r.left + (f - lo) / (hi - lo) * r.width());
    }

    private static double tickStep(double span) {
        double[] steps = {500, 1000, 2000, 2500, 5000, 10000};
        for (double s : steps) if (span / s <= 10) return s;
        return 10000;
    }

    private static String freqLabel(double hz, double step) {
        double mhz = hz / 1e6;
        return step < 1000 ? String.format(Locale.US, "%.4f", mhz) : String.format(Locale.US, "%.3f", mhz);
    }

    // ------------------------------------------------------------------ touch

    /** Frequency under an x position, or NaN if not over a plot. */
    private double freqAt(float x, float y) {
        ViewGeom.Layout lay = ViewGeom.layout(getWidth(), getHeight(), set.viewMode, dens);
        float[] win = ViewGeom.window(set);
        double lo = radio.dialHz - set.ifOffsetHz + win[0];
        double hi = radio.dialHz - set.ifOffsetHz + win[1];
        RectF[] flat = {lay.spec, lay.strip, lay.wf};
        for (RectF r : flat) {
            if (r != null && r.contains(x, y)) return lo + (x - r.left) / r.width() * (hi - lo);
        }
        if (lay.plot3d != null && lay.plot3d.contains(x, y)) {
            // The front edge spans 97% of the width (set by the renderer).
            RectF r = lay.plot3d;
            double ndc = (x - r.left) / r.width() * 2 - 1;
            double frac = (ndc / 0.97 + 1) / 2;
            if (frac < 0 || frac > 1) return Double.NaN;
            return lo + frac * (hi - lo);
        }
        return Double.NaN;
    }

    private double hzPerPixel() {
        float[] win = ViewGeom.window(set);
        return (win[1] - win[0]) / Math.max(1.0, getWidth() * (set.viewMode == 0 ? 0.97 : 1.0));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                dragging = false;
                dragAccHz = 0;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(e.getX() - downX) > slop) {
                    dragging = true;
                    lastX = e.getX();
                }
                if (dragging) {
                    dragAccHz -= (e.getX() - lastX) * hzPerPixel();
                    lastX = e.getX();
                    long now = System.currentTimeMillis();
                    if (now - lastDragSend > 60 && Math.abs(dragAccHz) >= 10) {
                        long target = Math.round((radio.dialHz + dragAccHz) / 10.0) * 10;
                        dragAccHz = 0;
                        lastDragSend = now;
                        ctl.tune(target);
                        invalidate();
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    double f = freqAt(e.getX(), e.getY());
                    if (!Double.isNaN(f)) {
                        int round = RadioState.isCw(radio.mode) ? 10 : 100;
                        ctl.tune(Math.round(f / round) * round);
                        invalidate();
                        performClick();
                    }
                } else if (Math.abs(dragAccHz) >= 10) {
                    ctl.tune(Math.round((radio.dialHz + dragAccHz) / 10.0) * 10);
                }
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
