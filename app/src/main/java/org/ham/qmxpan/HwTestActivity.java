package org.ham.qmxpan;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hardware test for a QMX/QMX+ on an Android tablet:
 *  1. Does the tablet see the QMX on USB (sound card + serial ports)?
 *  2. Does the QMX's I/Q audio arrive as true stereo?
 *  3. Can we read the dial frequency over CAT?
 */
public class HwTestActivity extends Activity {
    private static final String TAG = "QMXTEST";
    private static final String ACTION_USB_PERMISSION = "org.ham.qmxpan.HWTEST_USB_PERMISSION";
    private static final int SAMPLE_RATE = 48000;
    private static final int FFT_SIZE = 4096;

    private UsbManager usb;
    private AudioManager audio;
    private TextView out;
    private ScrollView outScroll;
    private SpectrumView spectrum;
    private Button liveBtn;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean liveRunning;
    private Thread liveThread;
    private Runnable afterAudioPermission;

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERMISSION.equals(intent.getAction())) return;
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                log("USB access allowed. Running the CAT test now...");
                catTest();
            } else {
                log("USB access was refused. Tap 3. CAT test again and choose Allow.");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usb = getSystemService(UsbManager.class);
        audio = getSystemService(AudioManager.class);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        registerReceiver(usbPermissionReceiver, new IntentFilter(ACTION_USB_PERMISSION),
                Context.RECEIVER_NOT_EXPORTED);
        setContentView(buildUi());
        log("Before testing: QMX switched on, IQ mode ON, and a USB DATA cable");
        log("from the QMX to the tablet. Then tap the buttons 1, 2, 3 in order.");
    }

    @Override
    protected void onDestroy() {
        stopLive();
        unregisterReceiver(usbPermissionReceiver);
        worker.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private View buildUi() {
        final int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(11, 14, 18));
        root.setPadding(pad, pad, pad, pad);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets b = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(pad + b.left, pad + b.top, pad + b.right, pad + b.bottom);
            return insets;
        });

        TextView title = new TextView(this);
        title.setText("QMX Hardware Test  (back button returns to the panadapter)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(button("1. Find QMX", v -> worker.execute(this::findQmx)));
        buttons.addView(button("2. Stereo test", v -> requireAudio(this::stereoTest)));
        buttons.addView(button("3. CAT test", v -> catTest()));
        liveBtn = button("Live spectrum", v -> {
            if (liveRunning) stopLive(); else requireAudio(this::startLive);
        });
        buttons.addView(liveBtn);
        buttons.addView(button("Copy results", v -> copyResults()));
        root.addView(buttons);

        spectrum = new SpectrumView(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(280));
        sp.topMargin = dp(8);
        root.addView(spectrum, sp);

        out = new TextView(this);
        out.setTextColor(Color.rgb(232, 238, 244));
        out.setTextSize(16);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextIsSelectable(true);
        outScroll = new ScrollView(this);
        outScroll.addView(out);
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        op.topMargin = dp(8);
        root.addView(outScroll, op);
        return root;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(18);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        b.setLayoutParams(p);
        return b;
    }

    private void log(String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> {
            out.append(s + "\n");
            outScroll.post(() -> outScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void clearLog() {
        runOnUiThread(() -> out.setText(""));
    }

    private void copyResults() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText("QMX test results", out.getText()));
        Toast.makeText(this, "Results copied", Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- 1. Find QMX

    private static String usbClassName(int c) {
        switch (c) {
            case UsbConstants.USB_CLASS_AUDIO: return "audio (sound card)";
            case UsbConstants.USB_CLASS_COMM: return "serial port control (CDC)";
            case UsbConstants.USB_CLASS_CDC_DATA: return "serial port data (CDC)";
            case UsbConstants.USB_CLASS_HID: return "HID";
            case UsbConstants.USB_CLASS_MASS_STORAGE: return "storage";
            default: return "class " + c;
        }
    }

    private static String audioTypeName(int t) {
        switch (t) {
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB device";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB headset";
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB accessory";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "built-in mic";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "Bluetooth";
            case AudioDeviceInfo.TYPE_TELEPHONY: return "telephony";
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: return "remote submix";
            default: return "type " + t;
        }
    }

    private static boolean isUsbAudio(AudioDeviceInfo a) {
        int t = a.getType();
        return t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET;
    }

    private void findQmx() {
        clearLog();
        log("=== 1. USB devices the tablet sees ===");
        boolean anyAudio = false, anyCdc = false;
        if (usb.getDeviceList().isEmpty()) {
            log("None. Check the cable is a DATA cable and the QMX is switched on.");
        }
        for (UsbDevice d : usb.getDeviceList().values()) {
            String name;
            try {
                name = d.getManufacturerName() + " " + d.getProductName();
            } catch (SecurityException e) {
                name = "(name hidden until USB access is allowed)";
            }
            log(String.format(Locale.US, "%s  VID %04X  PID %04X", name, d.getVendorId(), d.getProductId()));
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface intf = d.getInterface(i);
                int c = intf.getInterfaceClass();
                if (c == UsbConstants.USB_CLASS_AUDIO) anyAudio = true;
                if (c == UsbConstants.USB_CLASS_CDC_DATA) anyCdc = true;
                log(String.format(Locale.US, "  interface %d (alt %d): %s",
                        intf.getId(), intf.getAlternateSetting(), usbClassName(c)));
            }
        }

        log("");
        log("=== Audio inputs Android offers ===");
        AudioDeviceInfo[] ins = audio.getDevices(AudioManager.GET_DEVICES_INPUTS);
        boolean usbIn = false;
        for (AudioDeviceInfo a : ins) {
            if (isUsbAudio(a)) usbIn = true;
            log(String.format(Locale.US, "%s \"%s\"  channels %s  rates %s%s",
                    audioTypeName(a.getType()), a.getProductName(),
                    Arrays.toString(a.getChannelCounts()), Arrays.toString(a.getSampleRates()),
                    isUsbAudio(a) ? "   <-- USB" : ""));
        }

        log("");
        log("RESULT: USB sound card  " + (anyAudio ? "YES" : "NO"));
        log("RESULT: USB serial port " + (anyCdc ? "YES" : "NO"));
        log("RESULT: Android offers it as an audio input " + (usbIn ? "YES" : "NO"));
        log(anyAudio && anyCdc && usbIn ? "Test 1 PASSED" : "Test 1 FAILED");
    }

    // ---------------------------------------------------------------- audio helpers

    private void requireAudio(Runnable r) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            r.run();
        } else {
            afterAudioPermission = r;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (afterAudioPermission != null) afterAudioPermission.run();
        } else {
            log("Audio permission refused - the stereo test needs it to hear the QMX.");
        }
        afterAudioPermission = null;
    }

    private AudioDeviceInfo findUsbInput() {
        for (AudioDeviceInfo a : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (isUsbAudio(a)) return a;
        }
        return null;
    }

    /** Opens a 48 kHz stereo float recorder on the given USB input, or returns null. */
    @SuppressWarnings("MissingPermission")
    private AudioRecord openRecorder(AudioDeviceInfo dev, boolean verbose) {
        boolean unprocessed = "true".equals(
                audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int source = unprocessed ? MediaRecorder.AudioSource.UNPROCESSED
                : MediaRecorder.AudioSource.VOICE_RECOGNITION;
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT);
        if (min <= 0) {
            log("FAIL: Android will not record 48 kHz stereo (error " + min + ")");
            return null;
        }
        AudioRecord rec;
        try {
            rec = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .build())
                    .setBufferSizeInBytes(Math.max(min * 4, FFT_SIZE * 2 * 4 * 4))
                    .build();
        } catch (Exception e) {
            log("FAIL: could not open the recorder: " + e);
            return null;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            log("FAIL: recorder did not initialise");
            rec.release();
            return null;
        }
        rec.setPreferredDevice(dev);
        if (verbose) {
            log("Recording source: " + (unprocessed ? "UNPROCESSED (best)" : "VOICE_RECOGNITION"));
        }
        return rec;
    }

    private static boolean readFully(AudioRecord rec, float[] buf) {
        int got = 0;
        while (got < buf.length) {
            int r = rec.read(buf, got, buf.length - got, AudioRecord.READ_BLOCKING);
            if (r < 0) return false;
            got += r;
        }
        return true;
    }

    // ---------------------------------------------------------------- 2. Stereo test

    private void stereoTest() {
        stopLive();
        worker.execute(() -> {
            clearLog();
            log("=== 2. Stereo / I-Q test (about 3 seconds) ===");
            AudioDeviceInfo dev = findUsbInput();
            if (dev == null) {
                log("FAIL: no USB audio input. Run test 1 first.");
                return;
            }
            log("Using: \"" + dev.getProductName() + "\"");
            AudioRecord rec = openRecorder(dev, true);
            if (rec == null) return;

            float[] buf = new float[FFT_SIZE * 2];
            Fft fft = new Fft(FFT_SIZE);
            float[] acc = new float[FFT_SIZE];
            int blocks = 0;
            double sL = 0, sR = 0, sLL = 0, sRR = 0, sLR = 0;
            long frames = 0, same = 0;
            float peak = 0;
            try {
                rec.startRecording();
                // throw away the first ~0.5 s while the stream settles
                for (int i = 0; i < 6; i++) {
                    if (!readFully(rec, buf)) throw new IllegalStateException("read error");
                }
                AudioDeviceInfo routed = rec.getRoutedDevice();
                log("Android routed the recording to: " + (routed == null ? "unknown"
                        : audioTypeName(routed.getType()) + " \"" + routed.getProductName() + "\""));
                log("Channels delivered: " + rec.getFormat().getChannelCount()
                        + ", sample rate " + rec.getSampleRate() + " Hz");

                int wanted = (int) (2.5 * SAMPLE_RATE / FFT_SIZE);
                for (int bl = 0; bl < wanted; bl++) {
                    if (!readFully(rec, buf)) throw new IllegalStateException("read error");
                    for (int i = 0; i < FFT_SIZE; i++) {
                        float l = buf[2 * i], r = buf[2 * i + 1];
                        sL += l; sR += r;
                        sLL += l * l; sRR += r * r; sLR += l * r;
                        if (Math.abs(l - r) < 1e-7f) same++;
                        peak = Math.max(peak, Math.max(Math.abs(l), Math.abs(r)));
                    }
                    frames += FFT_SIZE;
                    fft.addPowerSpectrum(buf, acc);
                    blocks++;
                }
            } catch (Exception e) {
                log("FAIL: recording stopped: " + e);
            } finally {
                try { rec.stop(); } catch (Exception ignored) { }
                rec.release();
            }
            if (frames == 0) return;

            float[] db = fft.toDb(acc, blocks);
            runOnUiThread(() -> spectrum.setData(db));

            double mL = sL / frames, mR = sR / frames;
            double vL = sLL / frames - mL * mL, vR = sRR / frames - mR * mR;
            double cov = sLR / frames - mL * mR;
            double corr = (vL > 0 && vR > 0) ? cov / Math.sqrt(vL * vR) : 0;
            double levelL = 10 * Math.log10(vL + 1e-20), levelR = 10 * Math.log10(vR + 1e-20);
            double samePct = 100.0 * same / frames;

            log(String.format(Locale.US, "Left  (I) level %.1f dB", levelL));
            log(String.format(Locale.US, "Right (Q) level %.1f dB", levelR));
            log(String.format(Locale.US, "Peak sample %.3f (1.000 = full scale)", peak));
            log(String.format(Locale.US, "Left/Right correlation %.3f (I/Q should be near 0)", corr));
            log(String.format(Locale.US, "Samples where Left = Right: %.1f%%", samePct));
            log("");
            if (vL < 1e-12 && vR < 1e-12) {
                log("RESULT: SILENT - no signal at all. Is the QMX on and connected?");
                log("Test 2 FAILED (or inconclusive)");
            } else if (samePct > 99 || Math.abs(corr) > 0.98) {
                log("RESULT: Left and Right are the SAME, so this is mono.");
                log("If IQ mode is OFF on the QMX, this is expected: turn it on and retry.");
                log("If IQ mode is ON, the tablet is mixing to mono and Test 2 FAILED.");
            } else if (vL < 1e-12 || vR < 1e-12) {
                log("RESULT: only one channel has signal. Test 2 FAILED.");
            } else {
                log("RESULT: true stereo with independent Left and Right.");
                log("Test 2 PASSED. The spectrum above should differ on its left");
                log("and right halves (a real I/Q picture, not a mirror image).");
            }
        });
    }

    // ---------------------------------------------------------------- Live spectrum

    private void startLive() {
        AudioDeviceInfo dev = findUsbInput();
        if (dev == null) {
            log("Live: no USB audio input found.");
            return;
        }
        liveRunning = true;
        liveBtn.setText("Stop live");
        liveThread = new Thread(() -> {
            AudioRecord rec = openRecorder(dev, false);
            if (rec == null) {
                liveRunning = false;
                runOnUiThread(() -> liveBtn.setText("Live spectrum"));
                return;
            }
            Fft fft = new Fft(FFT_SIZE);
            float[] buf = new float[FFT_SIZE * 2];
            float[] acc = new float[FFT_SIZE];
            float[] smooth = null;
            try {
                rec.startRecording();
                while (liveRunning) {
                    if (!readFully(rec, buf)) break;
                    Arrays.fill(acc, 0);
                    fft.addPowerSpectrum(buf, acc);
                    float[] db = fft.toDb(acc, 1);
                    if (smooth == null) smooth = db;
                    else for (int i = 0; i < db.length; i++) smooth[i] = 0.6f * smooth[i] + 0.4f * db[i];
                    final float[] show = smooth.clone();
                    runOnUiThread(() -> spectrum.setData(show));
                }
            } catch (Exception e) {
                log("Live stopped: " + e);
            } finally {
                try { rec.stop(); } catch (Exception ignored) { }
                rec.release();
            }
        }, "live");
        liveThread.start();
        log("Live spectrum running. Tune the QMX and watch signals move.");
    }

    private void stopLive() {
        liveRunning = false;
        Thread t = liveThread;
        if (t != null) {
            try { t.join(1000); } catch (InterruptedException ignored) { }
        }
        liveThread = null;
        if (liveBtn != null) runOnUiThread(() -> liveBtn.setText("Live spectrum"));
    }

    // ---------------------------------------------------------------- 3. CAT test

    private UsbDevice findCdcDevice() {
        for (UsbDevice d : usb.getDeviceList().values()) {
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) return d;
            }
        }
        return null;
    }

    private void catTest() {
        worker.execute(() -> {
            log("");
            log("=== 3. CAT test ===");
            UsbDevice d = findCdcDevice();
            if (d == null) {
                log("FAIL: no USB serial port found. Run test 1 first.");
                return;
            }
            if (!usb.hasPermission(d)) {
                log("Android will now ask to allow access to the QMX. Tap Allow / OK.");
                PendingIntent pi = PendingIntent.getBroadcast(this, 0,
                        new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName()),
                        PendingIntent.FLAG_MUTABLE);
                usb.requestPermission(d, pi);
                return;
            }
            UsbDeviceConnection conn = usb.openDevice(d);
            if (conn == null) {
                log("FAIL: could not open the USB device.");
                return;
            }
            try {
                List<UsbInterface> dataPorts = new ArrayList<>();
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    UsbInterface f = d.getInterface(i);
                    if (f.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA
                            && f.getAlternateSetting() == 0) dataPorts.add(f);
                }
                log("Serial ports found: " + dataPorts.size());
                boolean ok = false;
                int portNo = 0;
                for (UsbInterface data : dataPorts) {
                    portNo++;
                    UsbInterface ctrl = null;
                    for (int i = 0; i < d.getInterfaceCount(); i++) {
                        UsbInterface f = d.getInterface(i);
                        if (f.getId() == data.getId() - 1
                                && f.getInterfaceClass() == UsbConstants.USB_CLASS_COMM) ctrl = f;
                    }
                    String reply = askPort(conn, ctrl, data, "FA;");
                    log("Port " + portNo + " (interface " + data.getId() + ") answered: "
                            + (reply.isEmpty() ? "(nothing)" : reply));
                    Matcher m = Pattern.compile("FA(\\d{11});").matcher(reply);
                    if (m.find()) {
                        long hz = Long.parseLong(m.group(1));
                        log(String.format(Locale.US, "Dial frequency: %,d Hz  (%.6f MHz)", hz, hz / 1e6));
                        log("Test 3 PASSED - CAT works on port " + portNo);
                        ok = true;
                        break;
                    }
                }
                if (!ok) log("Test 3 FAILED - no port answered the FA; command.");
            } finally {
                conn.close();
            }
        });
    }

    /** Opens one CDC serial port, sends a command, returns the reply (up to ';'). */
    private String askPort(UsbDeviceConnection conn, UsbInterface ctrl, UsbInterface data, String cmd) {
        UsbEndpoint in = null, outEp = null;
        for (int i = 0; i < data.getEndpointCount(); i++) {
            UsbEndpoint e = data.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else outEp = e;
        }
        if (in == null || outEp == null) return "(no bulk endpoints)";
        if (ctrl != null && !conn.claimInterface(ctrl, true)) return "(could not claim control)";
        if (!conn.claimInterface(data, true)) {
            if (ctrl != null) conn.releaseInterface(ctrl);
            return "(could not claim port)";
        }
        try {
            if (ctrl != null) {
                // 115200 8N1, then raise DTR + RTS
                byte[] lineCoding = {0x00, (byte) 0xC2, 0x01, 0x00, 0, 0, 8};
                conn.controlTransfer(0x21, 0x20, 0, ctrl.getId(), lineCoding, 7, 500);
                conn.controlTransfer(0x21, 0x22, 0x03, ctrl.getId(), null, 0, 500);
            }
            byte[] tmp = new byte[512];
            for (int i = 0; i < 10 && conn.bulkTransfer(in, tmp, tmp.length, 100) > 0; i++) {
                // drain anything already waiting
            }
            byte[] b = cmd.getBytes(StandardCharsets.US_ASCII);
            if (conn.bulkTransfer(outEp, b, b.length, 500) != b.length) return "(write failed)";
            StringBuilder sb = new StringBuilder();
            long end = System.currentTimeMillis() + 1000;
            while (System.currentTimeMillis() < end && sb.indexOf(";") < 0) {
                int r = conn.bulkTransfer(in, tmp, tmp.length, 200);
                if (r > 0) sb.append(new String(tmp, 0, r, StandardCharsets.US_ASCII));
            }
            return sb.toString().trim();
        } finally {
            conn.releaseInterface(data);
            if (ctrl != null) conn.releaseInterface(ctrl);
        }
    }
}
