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
 * requests. Only ever sends FA (frequency) and MD; (mode query) - never
 * anything that transmits or changes other settings.
 */
final class RadioController {
    static final String ACTION_USB_PERMISSION = "org.ham.qmxpan.USB_PERMISSION";
    static final int QMX_VID = 0x0483, QMX_PID = 0xA34C;
    private static final String TAG = "QMXPAN";
    private static final Pattern FA = Pattern.compile("FA(\\d{11});");
    private static final Pattern MD = Pattern.compile("MD(\\d);");

    private final Context ctx;
    private final UsbManager usb;
    private final Settings set;
    private final RadioState radio;
    private final AtomicLong pendingTune = new AtomicLong(-1);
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
        long lastFa = 0, lastMd = 0, lastTune = 0;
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
            }
            try {
                long now = System.currentTimeMillis();
                long t = pendingTune.getAndSet(-1);
                if (t >= 0) {
                    port.write(String.format(Locale.US, "FA%011d;", t));
                    lastTune = now;
                    sleep(30);
                    continue;
                }
                if (now - lastTune > 400 && now - lastFa > 150) {
                    lastFa = now;
                    String r = port.query("FA;", 300);
                    Matcher m = FA.matcher(r);
                    if (m.find()) {
                        misses = 0;
                        if (System.currentTimeMillis() - lastTune > 400 && pendingTune.get() < 0) {
                            radio.dialHz = Long.parseLong(m.group(1));
                        }
                    } else if (++misses >= 6) {
                        throw new IOException("radio stopped answering");
                    }
                }
                if (now - lastMd > 1000) {
                    lastMd = now;
                    Matcher m = MD.matcher(port.query("MD;", 300));
                    if (m.find()) radio.mode = Integer.parseInt(m.group(1));
                }
                sleep(20);
            } catch (IOException e) {
                Log.w(TAG, "CAT closed: " + e.getMessage());
                closePort();
                sleep(500);
            }
        }
        closePort();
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
