package org.ham.qmxpan;

import android.graphics.RectF;

/** Screen layout and frequency window, shared by the renderer and the overlay. */
final class ViewGeom {
    /** Fraction of the width the 3D front edge spans (set by the renderer's camera). */
    static final float FRONT_SPAN = 0.97f;

    static final class Layout {
        RectF spec, strip, plan, wf, plot3d;
        /** True when the band-plan bar lines up with the 3D front edge rather than full width. */
        boolean planFollows3d;
    }

    static Layout layout(int w, int h, Settings s, float density) {
        Layout l = new Layout();
        float strip = 30 * density;
        float plan = s.showPlan ? 26 * density : 0;
        switch (s.viewMode) {
            case 0:
                l.plot3d = new RectF(0, 0, w, h - plan);
                if (plan > 0) {
                    l.plan = new RectF(0, h - plan, w, h);
                    l.planFollows3d = true;
                }
                break;
            case 1: {
                float sh = h * 0.35f;
                l.spec = new RectF(0, 0, w, sh);
                l.strip = new RectF(0, sh, w, sh + strip);
                if (plan > 0) l.plan = new RectF(0, sh + strip, w, sh + strip + plan);
                l.wf = new RectF(0, sh + strip + plan, w, h);
                break;
            }
            default: {
                float th = h * 0.55f;
                l.plot3d = new RectF(0, 0, w, th);
                l.strip = new RectF(0, th, w, th + strip);
                if (plan > 0) l.plan = new RectF(0, th + strip, w, th + strip + plan);
                l.wf = new RectF(0, th + strip + plan, w, h);
                break;
            }
        }
        return l;
    }

    /** Visible window as {low, high} in Hz relative to the I/Q centre; dialRel = dial - I/Q centre. */
    static float[] window(Settings s, int dialRel) {
        int span = Settings.SPANS[Math.max(0, Math.min(Settings.SPANS.length - 1, s.spanIdx))];
        if (span >= 48000) return new float[]{-24000, 24000};
        float half = span / 2f;
        float c = Math.max(-24000 + half, Math.min(24000 - half, dialRel));
        return new float[]{c - half, c + half};
    }

    /** 3D camera result, published by the renderer for the overlay's labels and touch. */
    static final class Geo3D {
        final float[] mvp;
        final float depth;

        Geo3D(float[] mvp, float depth) {
            this.mvp = mvp;
            this.depth = depth;
        }

        /** Projects a world point to pixels inside {@code r}; returns {x, y}. */
        float[] project(RectF r, float x, float y, float z) {
            float[] m = mvp;
            float cx = m[0] * x + m[4] * y + m[8] * z + m[12];
            float cy = m[1] * x + m[5] * y + m[9] * z + m[13];
            float cw = m[3] * x + m[7] * y + m[11] * z + m[15];
            float nx = cx / cw, ny = cy / cw;
            return new float[]{r.left + (nx * 0.5f + 0.5f) * r.width(),
                    r.top + (0.5f - ny * 0.5f) * r.height()};
        }
    }
}
