package org.ham.qmxpan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
    private final SpotFetcher spots;
    /** Tag rectangles from the last draw, with their frequencies, for tap-to-tune. */
    private final List<RectF> tagRects = new ArrayList<>();
    private final List<Long> tagHz = new ArrayList<>();
    private final Paint tagFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagRing = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    private final Paint planFill = new Paint();
    private final Paint planText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint planMark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markBox = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cwMark = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** Set by the activity; marks the signals the Morse decoders are listening to. */
    CwSkimmer cw;

    private float downX, lastX;
    private boolean dragging;
    private double dragAccHz;
    private long lastDragSend;
    private boolean pinched;
    private float pinchAcc = 1f;
    private final ScaleGestureDetector pinch;

    OverlayView(Context c, Settings set, RadioState radio, PanRenderer renderer, RadioController ctl,
                SpotFetcher spots) {
        super(c);
        this.set = set;
        this.radio = radio;
        this.renderer = renderer;
        this.ctl = ctl;
        this.spots = spots;
        dens = c.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                pinched = true;
                pinchAcc = 1f;
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                pinchAcc *= d.getScaleFactor();
                if (pinchAcc > 1.35f && set.spanIdx < Settings.SPANS.length - 1) {
                    set.spanIdx++;
                    pinchAcc = 1f;
                } else if (pinchAcc < 0.74f && set.spanIdx > 0) {
                    set.spanIdx--;
                    pinchAcc = 1f;
                }
                invalidate();
                return true;
            }
        });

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
        planText.setTextSize(13 * dens);
        planText.setTextAlign(Paint.Align.CENTER);
        planText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        planMark.setTextSize(13 * dens);
        planMark.setTextAlign(Paint.Align.CENTER);
        planMark.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        planMark.setShadowLayer(3 * dens, 0, 0, Color.BLACK);
        markBox.setColor(Color.WHITE);
        markBox.setStyle(Paint.Style.STROKE);
        markBox.setStrokeWidth(1.5f * dens);
        tagText.setTextSize(15 * dens);
        tagText.setTextAlign(Paint.Align.CENTER);
        tagText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tagText.setColor(0xFF0B0E12);
        tagLine.setStrokeWidth(dens);
        tagRing.setStyle(Paint.Style.STROKE);
        tagRing.setStrokeWidth(2.5f * dens);
        tagRing.setColor(Color.WHITE);
        cwMark.setColor(Color.rgb(255, 193, 7));
        cwMark.setStrokeWidth(2 * dens);
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        ViewGeom.Layout lay = ViewGeom.layout(w, h, set, dens);
        float[] win = ViewGeom.window(set, set.dialRel(radio.mode));
        long dialHz = radio.dialHz;
        long iqCentre = dialHz - set.dialRel(radio.mode);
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
        if (lay.plan != null) {
            RectF r = lay.plan;
            float x0 = r.left, x1 = r.right;
            if (lay.planFollows3d) {
                float m = r.width() * (1 - ViewGeom.FRONT_SPAN) / 2;
                x0 += m;
                x1 -= m;
            }
            drawPlan(c, r, x0, x1, lo, hi);
            float dx = px(dialHz, x0, x1, lo, hi);
            c.drawLine(dx, r.top, dx, r.bottom, dial);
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

        drawCwMark(c, lay, lo, hi, iqCentre, g);
        drawSpots(c, lay, lo, hi, dialHz);

        String message = statusMessage();
        if (message != null) {
            float cx = w / 2f, cy = h / 2f;
            float tw = msg.measureText(message);
            c.drawRoundRect(cx - tw / 2 - 24 * dens, cy - 40 * dens, cx + tw / 2 + 24 * dens,
                    cy + 22 * dens, 12 * dens, 12 * dens, msgBg);
            c.drawText(message, cx, cy, msg);
        }
    }

    /** Amber diamond (and a short line) on each signal being decoded. */
    private void drawCwMark(Canvas c, ViewGeom.Layout lay, double lo, double hi, long iqCentre,
                            ViewGeom.Geo3D g) {
        CwSkimmer sk = cw;
        if (sk == null || !set.cwDecode) return;
        for (CwSkimmer.Channel ch : sk.ch) {
            if (!ch.showable()) continue;
            double f = ch.absHz;
            if (f < lo || f > hi) continue;
            float x, y;
            if (lay.strip != null) {
                x = xOf(lay.strip, f, lo, hi);
                y = lay.strip.bottom - 7 * dens;
                if (lay.spec != null) c.drawLine(x, lay.spec.top, x, lay.spec.top + 24 * dens, cwMark);
            } else if (lay.plot3d != null && g != null) {
                float[] q = g.project(lay.plot3d, fx(f, lo, hi), 0, 0);
                x = q[0];
                y = q[1] - 10 * dens;
            } else {
                return;
            }
            float s = 7 * dens;
            Path p = new Path();
            p.moveTo(x, y - s);
            p.lineTo(x + s, y);
            p.lineTo(x, y + s);
            p.lineTo(x - s, y);
            p.close();
            c.drawPath(p, cwMark);
        }
    }

    // ------------------------------------------------------------------ band plan

    private void drawPlan(Canvas c, RectF r, float x0, float x1, double lo, double hi) {
        c.drawRect(r, stripBg);
        planFill.setColor(0xFF3A1418); // out of band
        c.drawRect(x0, r.top, x1, r.bottom, planFill);
        int lic = Math.max(0, Math.min(3, set.licence));

        // Everything Extra may use, dimmed; then this licence's privileges, bright.
        for (BandPlan.Seg s : BandPlan.SEGS) {
            if (!s.allows(0) || s.hi < lo || s.lo > hi) continue;
            planFill.setColor((BandPlan.colour(s.type) & 0x00FFFFFF) | 0x50000000);
            c.drawRect(px(s.lo, x0, x1, lo, hi), r.top, px(s.hi, x0, x1, lo, hi), r.bottom, planFill);
        }
        for (BandPlan.Seg s : BandPlan.SEGS) {
            if (!s.allows(lic) || s.hi < lo || s.lo > hi) continue;
            planFill.setColor(BandPlan.colour(s.type));
            float a = px(s.lo, x0, x1, lo, hi), b = px(s.hi, x0, x1, lo, hi);
            c.drawRect(a, r.top, b, r.bottom, planFill);
            planText.setColor(0xFF0B0E12);
            planLabel(c, r, a, b, x0, x1, BandPlan.typeName(s.type));
        }
        // Dimmed pieces with no privilege for this licence
        for (BandPlan.Seg s : BandPlan.SEGS) {
            if (!s.allows(0) || s.hi < lo || s.lo > hi || s.allows(lic)) continue;
            boolean covered = false;
            for (BandPlan.Seg t : BandPlan.SEGS) {
                if (t.allows(lic) && t.lo < s.hi && t.hi > s.lo) covered = true;
            }
            if (covered) continue;
            planText.setColor(0xFFDDE3EA);
            planLabel(c, r, px(s.lo, x0, x1, lo, hi), px(s.hi, x0, x1, lo, hi), x0, x1,
                    BandPlan.typeName(s.type) + " - not " + BandPlan.CLASS_NAMES[lic]);
        }
        // Gaps between bands
        double cursor = lo;
        for (BandPlan.Seg s : BandPlan.SEGS) {
            if (!s.allows(0) || s.hi < lo || s.lo > hi) continue;
            if (s.lo > cursor) outOfBandLabel(c, r, cursor, s.lo, x0, x1, lo, hi);
            cursor = Math.max(cursor, s.hi);
        }
        if (cursor < hi) outOfBandLabel(c, r, cursor, hi, x0, x1, lo, hi);

        if (set.showDigiMarks) {
            digiMarks(c, r, BandPlan.FT8, "FT8", x0, x1, lo, hi);
            digiMarks(c, r, BandPlan.FT4, "FT4", x0, x1, lo, hi);
        }
    }

    private void outOfBandLabel(Canvas c, RectF r, double a, double b, float x0, float x1, double lo, double hi) {
        planText.setColor(0xFFFF8A80);
        planLabel(c, r, px(a, x0, x1, lo, hi), px(b, x0, x1, lo, hi), x0, x1, "OUT OF BAND");
    }

    private void digiMarks(Canvas c, RectF r, long[] freqs, String name, float x0, float x1, double lo, double hi) {
        for (long f : freqs) {
            if (f + 3000 < lo || f > hi) continue;
            float a = px(f, x0, x1, lo, hi), b = px(f + 3000, x0, x1, lo, hi);
            c.drawRect(a, r.top + dens, b, r.bottom - dens, markBox);
            float cx = (a + b) / 2;
            if (cx > x0 && cx < x1) {
                planMark.setColor(Color.WHITE);
                c.drawText(name, cx, r.centerY() + 5 * dens, planMark);
            }
        }
    }

    /** Draws text at the left end of the visible part of [a, b] if it fits. */
    private void planLabel(Canvas c, RectF r, float a, float b, float x0, float x1, String s) {
        float l = Math.max(a, x0), rr = Math.min(b, x1);
        float tw = planText.measureText(s);
        if (rr - l < tw + 16 * dens) return;
        c.drawText(s, l + 8 * dens + tw / 2, r.centerY() + 5 * dens, planText);
    }

    private static float px(double f, float x0, float x1, double lo, double hi) {
        float x = (float) (x0 + (f - lo) / (hi - lo) * (x1 - x0));
        return Math.max(x0, Math.min(x1, x));
    }

    // ------------------------------------------------------------------ spots

    static int spotColour(String src) {
        if (SpotFetcher.SRC_POTA.equals(src)) return 0xFF66BB6A;
        if (SpotFetcher.SRC_WWFF.equals(src)) return 0xFFC6E05A;
        return 0xFF4FC3F7;
    }

    /** Call-sign tags in rows along the top of the plot, each with a line down to its frequency. */
    private void drawSpots(Canvas c, ViewGeom.Layout lay, double lo, double hi, long dialHz) {
        tagRects.clear();
        tagHz.clear();
        RectF area = lay.plot3d != null ? lay.plot3d : lay.spec;
        if (area == null) return;
        ViewGeom.Geo3D g = renderer.geo;
        List<SpotFetcher.Spot> list = new ArrayList<>();
        for (SpotFetcher.Spot s : spots.spots()) {
            if (s.hz < lo || s.hz > hi) continue;
            if (SpotFetcher.SRC_DX.equals(s.source) && !set.showDx) continue;
            if (SpotFetcher.SRC_POTA.equals(s.source) && !set.showPota) continue;
            if (SpotFetcher.SRC_WWFF.equals(s.source) && !set.showWwff) continue;
            list.add(s);
        }
        list.sort((a, b) -> Long.compare(a.hz, b.hz));
        float rowH = 30 * dens, pad = 8 * dens, gap = 6 * dens;
        int rows = 4;
        float[] rowEnd = new float[rows];
        Arrays.fill(rowEnd, -1e9f);
        for (SpotFetcher.Spot s : list) {
            float x, footY;
            if (lay.plot3d != null && g != null) {
                float[] p = g.project(lay.plot3d, fx(s.hz, lo, hi), 0, 0);
                x = p[0];
                footY = p[1];
            } else if (lay.plot3d == null) {
                x = xOf(area, s.hz, lo, hi);
                footY = area.bottom;
            } else {
                continue;
            }
            float w = tagText.measureText(s.call) + 2 * pad;
            int row = -1;
            for (int r = 0; r < rows; r++) {
                if (x - w / 2 > rowEnd[r] + gap) {
                    row = r;
                    break;
                }
            }
            if (row < 0) continue;
            rowEnd[row] = x + w / 2;
            float top = area.top + 6 * dens + row * (rowH + 4 * dens);
            RectF t = new RectF(x - w / 2, top, x + w / 2, top + rowH);
            int col = spotColour(s.source);
            tagLine.setColor((col & 0x00FFFFFF) | 0x99000000);
            c.drawLine(x, t.bottom, x, footY, tagLine);
            tagFill.setColor(col);
            c.drawRoundRect(t, 8 * dens, 8 * dens, tagFill);
            if (Math.abs(s.hz - dialHz) < 500) c.drawRoundRect(t, 8 * dens, 8 * dens, tagRing);
            c.drawText(s.call, t.centerX(), t.centerY() + 5.5f * dens, tagText);
            tagRects.add(t);
            tagHz.add(s.hz);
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
        double[] steps = {500, 1000, 2000, 5000, 10000};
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
        ViewGeom.Layout lay = ViewGeom.layout(getWidth(), getHeight(), set, dens);
        float[] win = ViewGeom.window(set, set.dialRel(radio.mode));
        double lo = radio.dialHz - set.dialRel(radio.mode) + win[0];
        double hi = radio.dialHz - set.dialRel(radio.mode) + win[1];
        RectF[] flat = {lay.spec, lay.strip, lay.wf, lay.planFollows3d ? null : lay.plan};
        for (RectF r : flat) {
            if (r != null && r.contains(x, y)) return lo + (x - r.left) / r.width() * (hi - lo);
        }
        boolean on3d = lay.plot3d != null && lay.plot3d.contains(x, y);
        boolean onPlan3d = lay.planFollows3d && lay.plan != null && lay.plan.contains(x, y);
        if (on3d || onPlan3d) {
            // The front edge spans FRONT_SPAN of the width (set by the renderer).
            RectF r = on3d ? lay.plot3d : lay.plan;
            double ndc = (x - r.left) / r.width() * 2 - 1;
            double frac = (ndc / ViewGeom.FRONT_SPAN + 1) / 2;
            if (frac < 0 || frac > 1) return Double.NaN;
            return lo + frac * (hi - lo);
        }
        return Double.NaN;
    }

    private double hzPerPixel() {
        float[] win = ViewGeom.window(set, set.dialRel(radio.mode));
        return (win[1] - win[0]) / Math.max(1.0, getWidth() * (set.viewMode == 0 ? ViewGeom.FRONT_SPAN : 1.0));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) pinched = false;
        if (pinched || e.getPointerCount() > 1) {
            dragging = false;
            dragAccHz = 0;
            return true;
        }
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
                    for (int i = 0; i < tagRects.size(); i++) {
                        RectF t = tagRects.get(i);
                        if (t.left - slop < e.getX() && e.getX() < t.right + slop
                                && t.top - slop < e.getY() && e.getY() < t.bottom + slop) {
                            ctl.tune(tagHz.get(i));
                            invalidate();
                            performClick();
                            return true;
                        }
                    }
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
