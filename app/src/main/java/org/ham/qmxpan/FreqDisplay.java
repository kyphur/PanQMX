package org.ham.qmxpan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;
import java.util.function.LongConsumer;

/**
 * The big frequency readout. Each digit can be tapped to pick it for tuning;
 * the picked digit is shown on a blue background.
 */
final class FreqDisplay extends View {
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dens;
    private String s = "14.074.000";
    private long hz = 14_074_000;
    /** Place value of the picked digit (1, 10, 100 ... 10 MHz), or 0 for none. */
    private long selected;
    private LongConsumer onDigit;

    FreqDisplay(Context c, int colour, int selColour) {
        super(c);
        dens = c.getResources().getDisplayMetrics().density;
        text.setColor(colour);
        text.setTextSize(40 * c.getResources().getDisplayMetrics().scaledDensity);
        text.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        sel.setColor(selColour);
        setPadding((int) (4 * dens), (int) (2 * dens), (int) (4 * dens), (int) (2 * dens));
    }

    void setOnDigit(LongConsumer l) {
        onDigit = l;
    }

    void setSelected(long place) {
        if (place != selected) {
            selected = place;
            invalidate();
        }
    }

    long getSelected() {
        return selected;
    }

    void setHz(long v) {
        if (v == hz) return;
        hz = v;
        String n = String.format(Locale.US, "%d.%03d.%03d", v / 1_000_000, (v / 1000) % 1000, v % 1000);
        boolean resize = n.length() != s.length();
        s = n;
        if (resize) requestLayout();
        invalidate();
    }

    /** Place value of the character at index i, or 0 if it is a dot. */
    private long placeOf(int i) {
        if (s.charAt(i) == '.') return 0;
        long p = 1;
        for (int k = s.length() - 1; k > i; k--) {
            if (s.charAt(k) != '.') p *= 10;
        }
        return p;
    }

    private float charW() {
        return text.measureText("0");
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        Paint.FontMetrics fm = text.getFontMetrics();
        int w = (int) (charW() * s.length()) + getPaddingLeft() + getPaddingRight();
        int h = (int) (fm.descent - fm.ascent) + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        Paint.FontMetrics fm = text.getFontMetrics();
        float cw = charW();
        float base = getPaddingTop() - fm.ascent;
        for (int i = 0; i < s.length(); i++) {
            float x = getPaddingLeft() + i * cw;
            if (selected != 0 && placeOf(i) == selected) {
                c.drawRoundRect(new RectF(x - 1 * dens, getPaddingTop(), x + cw + 1 * dens,
                        getHeight() - getPaddingBottom()), 6 * dens, 6 * dens, sel);
            }
            c.drawText(s, i, i + 1, x, base, text);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            int i = (int) ((e.getX() - getPaddingLeft()) / charW());
            if (i >= 0 && i < s.length()) {
                // a tap on a dot picks the digit to its right
                long p = placeOf(i);
                if (p == 0 && i + 1 < s.length()) p = placeOf(i + 1);
                if (p != 0 && onDigit != null) onDigit.accept(p);
            }
            performClick();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    static String placeName(long p) {
        if (p >= 1_000_000) return (p / 1_000_000) + " MHz";
        if (p >= 1000) return (p / 1000) + " kHz";
        return p + " Hz";
    }
}
