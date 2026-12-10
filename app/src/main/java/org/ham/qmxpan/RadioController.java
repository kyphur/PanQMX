package org.ham.qmxpan;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.util.Log;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Talks CAT to the QMX: polls the dial frequency and mode, and sends tune
 * requests. Only ever sends FA/FB (frequency), FR; (which VFO), MD (mode query, or
 * setting the mode when the operator picks one) and Q9 (IQ mode on/off; the QMX does
 * not save it) - never anything that transmits or changes other settings.
 * Note: MD8 would start an SWR tune (transmit), so it is never sent.
 */
final class RadioController {
    static final String ACTION_USB_PERMISSION = "org.ham.qmxpan.USB_PERMISSION";
    static final int QMX_VID = 0x0483, QMX_PID = 0xA34C;
    private static final String TAG = "QMXPAN";
    private static final Pattern FA = Pattern.compile("F[AB](\\d{11});");
    private static final Pattern FR = Pattern.compile("FR(\\d);");
    private static final Pattern MD = Pattern.compile("MD(\\d);");
    private static final Pattern Q9 = Pattern.compile("Q9(\\d);");

    private final Context ctx;
    private final UsbManager usb;
    private final Settings set;
    private final RadioState radio;
    private final AtomicLong pendingTune = new AtomicLong(-1);
    private final java.util.concurrent.atomic.AtomicInteger pendingMode =
            new java.util.concurrent.atomic.AtomicInteger(-1);
    private final java.util.concurrent.atomic.AtomicInteger pendingIq =
            new java.util.concurrent.atomic.AtomicInteger(-1);
    private volatile boolean running;
    private volatile boolean permissionAsked;
    private Thread thread;
    private CatPort port;

    RadioController(Context ctx, Settings set, RadioState radio) {
        this.ctx = ctx.getApplicationContext();
        this.usb = ctx.getSystemService(UsbManager.class);
        this.set = set;
        this.radio = radio;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "cat");
        thread.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            try {
                t.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        thread = null;
    }

    /** Called when a USB device is plugged in, so a new permission request may be made. */
    void deviceChanged() {
        permissionAsked = false;
    }

    void tune(long hz) {
        hz = Math.max(100_000, Math.min(60_000_000, hz));
        radio.dialHz = hz;
        if (!set.demo) pendingTune.set(hz);
    }

    /** Changes the radio's mode (Kenwood MD code: 1 LSB, 2 USB, 3 CW, 5 AM, 6 DIGI). */
    void setMode(int md) {
        radio.mode = md;
        if (!set.demo) pendingMode.set(md);
    }

    /** Turns the QMX's IQ mode on or off (CAT Q9; lasts until the radio is switched off). */
    void setIq(boolean on) {
        if (set.demo) return;
        radio.iq = on ? 1 : 0;
        pendingIq.set(on ? 1 : 0);
    }

    static UsbDevice findQmx(UsbManager usb) {
        // Exact QMX first; otherwise another QRP Labs (same vendor ID) device with a serial port.
        UsbDevice similar = null;
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() != QMX_VID || !CatPort.hasCdc(d)) continue;
            if (d.getProductId() == QMX_PID) return d;
            if (similar == null) similar = d;
        }
        return similar;
    }

    private void loop() {
        long lastFa = 0, lastMd = 0, lastTune = 0, lastLog = 0;
        boolean frSupported = true;
        int frMisses = 0;
        int misses = 0;
        while (running) {
            if (set.demo) {
                closePort();
                sleep(100);
                continue;
            }
            if (port == null) {
                openPort();
                if (port == null) {
                    sleep(500);
                    continue;
                }
                misses = 0;
                frSupported = true;
                frMisses = 0;
                lastMd = 0;
                if (set.autoIqOn) pendingIq.set(1);
            }
            try {
                long now = System.currentTimeMillis();
                String vfoCmd = radio.vfo == 1 ? "FB" : "FA";
                long t = pendingTune.getAndSet(-1);
                if (t >= 0) {
                    port.write(String.format(Locale.US, "%s%011d;", vfoCmd, t));
                    lastTune = now;
                    sleep(30);
                    continue;
                }
                int iq = pendingIq.getAndSet(-1);
                if (iq >= 0) {
                    port.write("Q9" + iq + ";");
                    Log.i(TAG, "IQ mode " + (iq == 1 ? "on" : "off"));
                    lastMd = now;
                    sleep(30);
                    continue;
                }
                int md = pendingMode.getAndSet(-1);
                if (md == 8) md = -1;   // never: that is SWR tune (transmits)
                if (md >= 0) {
                    port.write("MD" + md + ";");
                    Log.i(TAG, "mode set to " + RadioState.modeName(md));
                    lastMd = now;   // give the radio a second before asking again
                    sleep(30);
                    continue;
                }
                if (now - lastMd > 1000) {
                    lastMd = now;
                    Matcher m = MD.matcher(port.query("MD;", 300));
                    if (m.find()) radio.mode = Integer.parseInt(m.group(1));
                    Matcher q = Q9.matcher(port.query("Q9;", 300));
                    if (q.find()) radio.iq = Integer.parseInt(q.group(1));
                    if (frSupported) {
                        String fr = port.query("FR;", 300);
                        Matcher f = FR.matcher(fr);
                        if (f.find()) {
                            frMisses = 0;
                            int v = Integer.parseInt(f.group(1));
                            if (v != radio.vfo) Log.i(TAG, "receive VFO now " + (v == 1 ? "B" : "A"));
                            radio.vfo = v;
                        } else if (++frMisses >= 3) {
                            frSupported = false;
                            Log.i(TAG, "radio does not answer FR; - assuming VFO A (last reply '" + fr.trim() + "')");
                        }
                    }
                    continue;
                }
                if (now - lastTune > 400 && now - lastFa > 150) {
                    lastFa = now;
                    String r = port.query(vfoCmd + ";", 300);
                    Matcher m = FA.matcher(r);
                    if (now - lastLog > 2000) {
                        lastLog = now;
                        Log.i(TAG, vfoCmd + " reply: '" + r.trim() + "'  app dial " + radio.dialHz);
                    }
                    if (m.find()) {
                        misses = 0;
                        long hz = Long.parseLong(m.group(1));
                        if (System.currentTimeMillis() - lastTune > 400 && pendingTune.get() < 0) {
                            if (hz != radio.dialHz) Log.i(TAG, "dial now " + hz);
                            radio.dialHz = hz;
                        }
                    } else if (++misses >= 6) {
                        throw new IOException("radio stopped answering");
                    }
                }
                sleep(20);
            } catch (IOException e) {
                Log.w(TAG, "CAT closed: " + e.getMessage());
                closePort();
                sleep(500);
            }
        }
        if (port != null && set.autoIqOff && radio.iq == 1) {   // leave the radio ready for WSJT-X etc.
            try {
                port.write("Q90;");
                Log.i(TAG, "IQ mode off (app closing)");
                sleep(50);
            } catch (IOException ignored) {
            }
        }
        closePort();
        radio.iq = -1;
    }

    private void openPort() {
        UsbDevice d = findQmx(usb);
        if (d == null) return;
        if (!usb.hasPermission(d)) {
            if (!permissionAsked) {
                permissionAsked = true;
                PendingIntent pi = PendingIntent.getBroadcast(ctx, 0,
                        new Intent(ACTION_USB_PERMISSION).setPackage(ctx.getPackageName()),
                        PendingIntent.FLAG_MUTABLE);
                usb.requestPermission(d, pi);
            }
            return;
        }
        try {
            port = CatPort.open(usb, d);
            radio.catConnected = true;
            Log.i(TAG, "CAT connected");
        } catch (IOException e) {
            Log.w(TAG, "CAT open failed: " + e.getMessage());
            port = null;
        }
    }

    private void closePort() {
        if (port != null) {
            port.close();
            port = null;
        }
        radio.catConnected = false;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
