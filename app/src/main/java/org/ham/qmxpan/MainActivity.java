package org.ham.qmxpan;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

/** The panadapter: 3D / 2D spectrum of the QMX's I/Q, tap to tune, band buttons. */
public class MainActivity extends Activity {
    static final int BG = Color.rgb(11, 14, 18);
    static final int BAR = Color.rgb(21, 26, 33);
    static final int BTN = Color.rgb(36, 44, 56);
    static final int BTN_ON = Color.rgb(30, 91, 198);
    static final int TEXT = Color.rgb(242, 245, 248);
    static final int GREEN = Color.rgb(61, 220, 132);
    static final int AMBER = Color.rgb(255, 179, 0);
    static final int RED = Color.rgb(255, 82, 82);

    static final String[] BAND_NAMES = {"160", "80", "60", "40", "30", "20", "17", "15", "12", "10", "6"};
    static final long[][] BAND_EDGES = {
            {1_800_000, 2_000_000}, {3_500_000, 4_000_000}, {5_330_000, 5_410_000},
            {7_000_000, 7_300_000}, {10_100_000, 10_150_000}, {14_000_000, 14_350_000},
            {18_068_000, 18_168_000}, {21_000_000, 21_450_000}, {24_890_000, 24_990_000},
            {28_000_000, 29_700_000}, {50_000_000, 54_000_000}};
    static final long[] BAND_DEFAULT = {1_840_000, 3_573_000, 5_357_000, 7_074_000, 10_136_000,
            14_074_000, 18_100_000, 21_074_000, 24_915_000, 28_074_000, 50_313_000};

    private final Settings set = new Settings();
    private final RadioState radio = new RadioState();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private SpectrumEngine engine;
    private RadioController ctl;
    private SpotFetcher spotFetcher;
    private AudioManager am;
    private GLSurfaceView gl;
    private OverlayView overlay;
    private TextView modeText, statusText, digitLabel;
    private FreqDisplay freqView;
    private View digitPanel;
    private Button[] digitBtns;
    private Button viewBtn, spanBtn, settingsBtn, cwBtn, ftxBtn, spkBtn;
    private AudioMonitor monitor;
    private View ftxPanel;
    private TextView ftxStatus, ftxList;
    private android.widget.ScrollView ftxScroll, myScroll;
    private TextView myList, myTitle, dateText, timeText, localDateText, localTimeText;
    private LinearLayout ftxCols;
    private FrameLayout displayArea;
    private int txShown = -1;
    private String myShownCall = "";
    private long clockSec = -1;
    private int ftxShown = -1;
    private FtxQso qso;
    private AdifLog adif;
    private Button txAutoBtn;
    private TextView logInfo;

    private void updateLogInfo() {
        if (logInfo != null) logInfo.setText("QSO log (ADIF): " + adif.count() + " QSOs.\nCopy kept in "
                + AdifLog.where() + " - import it into your logger or upload it to LoTW / QRZ.");
    }
    private FtxWaterfallView ftxWf;
    private View txBox;
    private Button txOnBtn, txSlotBtn;
    private TextView txHzText, txNote;
    private final Button[] txMsgBtn = new Button[6];
    private final java.util.List<FtxDecoder.Decode> shownDecodes = new java.util.ArrayList<>();
    private static final int CW_LINES = 4;
    private LinearLayout cwStrip;
    private TextView cwIdle;
    private final LinearLayout[] cwRow = new LinearLayout[CW_LINES];
    private final TextView[] cwFreq = new TextView[CW_LINES], cwCall = new TextView[CW_LINES],
            cwSpeed = new TextView[CW_LINES], cwLine = new TextView[CW_LINES];
    private final long[] cwRowHz = new long[CW_LINES];
    private Button[] bandBtns;
    private View settingsPanel;
    private LinearLayout topBox, topRow, buttonRow;
    private long lastAudioTry;
    private boolean resumed;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            qso.tick();
            updateClock();
            updateTopBar();
            overlay.invalidate();
            maybeReopenAudio();
            ui.postDelayed(this, 100);
        }
    };

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            ctl.deviceChanged();
            lastAudioTry = 0;
        }
    };

    private final AudioDeviceCallback audioCb = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            lastAudioTry = 0;
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            for (AudioDeviceInfo d : removed) {
                if (d.isSource() && (d.getType() == AudioDeviceInfo.TYPE_USB_DEVICE
                        || d.getType() == AudioDeviceInfo.TYPE_USB_HEADSET)
                        && engine.getSource() instanceof AudioIqSource) {
                    engine.setSource(null);
                    radio.audioConnected = false;
                }
            }
        }
    };

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("qmxpan", MODE_PRIVATE);
        set.load(prefs);
        radio.dialHz = prefs.getLong("dial", 14_074_000);
        if (getIntent().hasExtra("demo")) set.demo = getIntent().getBooleanExtra("demo", false);
        if (getIntent().hasExtra("dial")) radio.dialHz = getIntent().getLongExtra("dial", radio.dialHz);

        am = getSystemService(AudioManager.class);
        engine = new SpectrumEngine(set, radio);
        monitor = new AudioMonitor(getSystemService(AudioManager.class));
        monitor.on = prefs.getBoolean("speaker", false);
        engine.mon = monitor;
        ctl = new RadioController(this, set, radio);
        spotFetcher = new SpotFetcher(set);
        adif = new AdifLog(this, prefs);
        qso = new FtxQso(set, radio, ctl, adif);
        engine.ftx.listener = (slot, ft4, fresh, early) -> ui.post(() -> {
            qso.onSlot(slot, ft4, fresh, early);
            if (set.ftxDecode) updateTx();
        });

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        hideSystemBars();

        IntentFilter f = new IntentFilter();
        f.addAction(RadioController.ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        am.registerAudioDeviceCallback(audioCb, ui);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        ctl.deviceChanged();
        lastAudioTry = 0;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        lastAudioTry = 0;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        hideSystemBars();
        gl.onResume();
        engine.start();
        spotFetcher.start();
        ctl.start();
        lastAudioTry = 0;
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        engine.stop();
        monitor.close();
        spotFetcher.stop();
        radio.audioConnected = false;
        ctl.stop();
        gl.onPause();
        prefs.edit().putLong("dial", radio.dialHz).apply();
        set.save(prefs);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        am.unregisterAudioDeviceCallback(audioCb);
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    private void hideSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // ------------------------------------------------------------------ audio source

    private void maybeReopenAudio() {
        if (!resumed) return;
        if (set.demo) {
            radio.demo = true;
            radio.audioConnected = false;
            if (!(engine.getSource() instanceof DemoIqSource)) {
                engine.setSource(new DemoIqSource(radio, set));
            }
            return;
        }
        radio.demo = false;
        if (engine.getSource() instanceof DemoIqSource) engine.setSource(null);
        if (engine.getSource() != null) return;
        long now = System.currentTimeMillis();
        if (now - lastAudioTry < 2000) return;
        lastAudioTry = now;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        AudioDeviceInfo dev = AudioIqSource.findUsbInput(am);
        if (dev == null) return;
        AudioIqSource src = AudioIqSource.open(am, dev);
        if (src != null) {
            engine.setSource(src);
            radio.audioConnected = true;
        }
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // --- top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(BAR);
        top.setPadding(dp(16), dp(6), dp(12), dp(6));

        freqView = new FreqDisplay(this, TEXT, BTN_ON);
        freqView.setOnDigit(place -> {
            if (freqView.getSelected() == place && digitPanel.getVisibility() == View.VISIBLE) {
                closeDigitPanel();
            } else {
                freqView.setSelected(place);
                digitPanel.setVisibility(View.VISIBLE);
                updateTopBar();
            }
        });
        top.addView(freqView);
        modeText = text("USB", 22, TEXT);
        modeText.setTypeface(Typeface.DEFAULT_BOLD);
        modeText.setPadding(dp(12), dp(2), dp(12), dp(2));
        modeText.setBackground(rounded(BTN));
        modeText.setOnClickListener(v -> showModeMenu());
        LinearLayout.LayoutParams mp = wrap();
        mp.leftMargin = dp(16);
        top.addView(modeText, mp);
        statusText = text("", 18, AMBER);
        statusText.setOnClickListener(v -> {   // tap the "IQ mode is OFF" warning to fix it
            if (!radio.demo && radio.catConnected && (radio.looksMono || radio.iq == 0)) ctl.setIq(true);
        });
        statusText.setMaxLines(2);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = dp(16);
        top.addView(statusText, sp);
        // clocks: UTC and local side by side, each with its date above the time
        dateText = text("", 13, TEXT);
        timeText = text("", 16, TEXT);
        localDateText = text("", 13, TEXT);
        localTimeText = text("", 16, TEXT);
        for (TextView[] pair : new TextView[][]{{dateText, timeText}, {localDateText, localTimeText}}) {
            LinearLayout clock = new LinearLayout(this);
            clock.setOrientation(LinearLayout.VERTICAL);
            clock.setGravity(Gravity.CENTER_HORIZONTAL);
            pair[1].setTypeface(Typeface.DEFAULT_BOLD);
            pair[0].setSingleLine(true);
            pair[1].setSingleLine(true);
            clock.addView(pair[0], wrap());
            clock.addView(pair[1], wrap());
            LinearLayout.LayoutParams cp = wrap();
            cp.leftMargin = dp(14);
            top.addView(clock, cp);
        }

        topRow = top;
        buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        buttonRow.setGravity(Gravity.CENTER_VERTICAL);
        viewBtn = button("", v -> {
            set.viewMode = (set.viewMode + 1) % Settings.VIEW_NAMES.length;
            set.save(prefs);
            updateTopBar();
        });
        buttonRow.addView(viewBtn);
        spanBtn = button("", v -> {
            set.spanIdx = (set.spanIdx + 1) % Settings.SPANS.length;
            set.save(prefs);
            updateTopBar();
        });
        buttonRow.addView(spanBtn);
        cwBtn = button("", v -> {
            set.cwDecode = !set.cwDecode;
            set.save(prefs);
            updateTopBar();
        });
        buttonRow.addView(cwBtn);
        ftxBtn = button("", v -> {
            set.ftxDecode = !set.ftxDecode;
            set.save(prefs);
            updateTopBar();
        });
        buttonRow.addView(ftxBtn);
        spkBtn = button("", v -> {
            monitor.error = null;
            monitor.on = !monitor.on;
            prefs.edit().putBoolean("speaker", monitor.on).apply();
            updateTopBar();
        });
        buttonRow.addView(spkBtn);
        settingsBtn = button("Settings", v ->
        {
            updateLogInfo();
            settingsPanel.setVisibility(settingsPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        buttonRow.addView(settingsBtn);

        topBox = new LinearLayout(this);
        topBox.setOrientation(LinearLayout.VERTICAL);
        topBox.setBackgroundColor(BAR);
        topBox.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(topBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        arrangeTopBar();

        // --- graphics area
        FrameLayout area = new FrameLayout(this);
        displayArea = area;
        area.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) v.post(() -> {
                ftxPanel.setLayoutParams(ftxPanelParams());
                ftxWf.setLayoutParams(ftxWfParams());
            });
        });
        PanRenderer renderer = new PanRenderer(engine, set, radio, getResources().getDisplayMetrics().density);
        gl = new GLSurfaceView(this);
        gl.setEGLContextClientVersion(3);
        gl.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        gl.setPreserveEGLContextOnPause(true);
        gl.setRenderer(renderer);
        area.addView(gl);
        overlay = new OverlayView(this, set, radio, renderer, ctl, spotFetcher);
        overlay.cw = engine.cw;
        area.addView(overlay);
        ftxWf = new FtxWaterfallView(this, engine.ftx, qso, this::updateTx);
        ftxWf.setVisibility(View.GONE);
        area.addView(ftxWf, ftxWfParams());
        ftxPanel = buildFtxPanel();
        area.addView(ftxPanel, ftxPanelParams());
        settingsPanel = buildSettings();
        settingsPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(400), ViewGroup.LayoutParams.MATCH_PARENT);
        pp.gravity = Gravity.END;
        area.addView(settingsPanel, pp);
        digitPanel = buildDigitPanel();
        digitPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dp.gravity = Gravity.TOP | Gravity.START;
        dp.leftMargin = dp(8);
        dp.topMargin = dp(8);
        area.addView(digitPanel, dp);
        root.addView(area, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // --- Morse decoder read-out: one line per signal (tap a line to tune to it,
        //     press and hold to clear the text)
        cwStrip = new LinearLayout(this);
        cwStrip.setOrientation(LinearLayout.VERTICAL);
        cwStrip.setBackgroundColor(BAR);
        cwStrip.setPadding(dp(16), dp(4), dp(16), dp(4));
        cwIdle = text("CW decoder: listening near the dial...", 18, Color.rgb(150, 160, 175));
        cwIdle.setPadding(0, dp(6), 0, dp(6));
        cwStrip.addView(cwIdle, wrap());
        View.OnLongClickListener clear = v -> {
            engine.cw.clearText();
            for (TextView t : cwLine) t.setText("");
            return true;
        };
        cwIdle.setOnLongClickListener(clear);
        for (int i = 0; i < CW_LINES; i++) {
            final int row = i;
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(3), 0, dp(3));
            cwFreq[i] = text("", 18, TEXT);
            cwFreq[i].setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            r.addView(cwFreq[i], wrap());
            cwCall[i] = text("", 19, GREEN);
            cwCall[i].setTypeface(Typeface.DEFAULT_BOLD);
            cwCall[i].setMinWidth(dp(130));
            cwCall[i].setPadding(dp(14), 0, dp(6), 0);
            r.addView(cwCall[i], wrap());
            cwSpeed[i] = text("", 15, Color.rgb(150, 160, 175));
            cwSpeed[i].setMinWidth(dp(70));
            r.addView(cwSpeed[i], wrap());
            cwLine[i] = text("", 22, TEXT);
            cwLine[i].setTypeface(Typeface.MONOSPACE);
            cwLine[i].setSingleLine(true);
            cwLine[i].setEllipsize(android.text.TextUtils.TruncateAt.START);
            cwLine[i].setGravity(Gravity.END);
            r.addView(cwLine[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.setOnClickListener(v -> {
                if (cwRowHz[row] > 0) ctl.tune(Math.round(cwRowHz[row] / 10.0) * 10);
            });
            r.setOnLongClickListener(clear);
            cwRow[i] = r;
            cwStrip.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        root.addView(cwStrip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // --- band bar
        LinearLayout bands = new LinearLayout(this);
        bands.setOrientation(LinearLayout.HORIZONTAL);
        bands.setPadding(dp(12), dp(6), dp(12), dp(6));
        bandBtns = new Button[BAND_NAMES.length];
        for (int i = 0; i < BAND_NAMES.length; i++) {
            final int b = i;
            bandBtns[i] = button(BAND_NAMES[i] + " m", v -> goToBand(b));
            bands.addView(bandBtns[i]);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setBackgroundColor(BAR);
        hs.addView(bands);
        root.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        updateTopBar();
        return root;
    }

    /** Landscape: buttons at the right of the frequency. Portrait: on a second row. */
    private void arrangeTopBar() {
        boolean portrait = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        ViewGroup parent = (ViewGroup) buttonRow.getParent();
        if (parent != null) parent.removeView(buttonRow);
        if (portrait) {
            buttonRow.setPadding(dp(16), 0, dp(12), dp(8));
            topBox.addView(buttonRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            buttonRow.setPadding(0, 0, 0, 0);
            topRow.addView(buttonRow, wrap());
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        arrangeTopBar();
        ftxPanel.setLayoutParams(ftxPanelParams());
        ftxWf.setLayoutParams(ftxWfParams());
        arrangeFtxCols();
    }

    /** The two decode windows: side by side in portrait, stacked in the landscape column. */
    private void arrangeFtxCols() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        boolean land = m.widthPixels > m.heightPixels;
        ftxCols.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (int i = 0; i < ftxCols.getChildCount(); i++) {
            View c = ftxCols.getChildAt(i);
            boolean divider = i == 1;
            LinearLayout.LayoutParams lp = land
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, divider ? dp(2) : 0, divider ? 0 : 1f)
                    : new LinearLayout.LayoutParams(divider ? dp(2) : 0, ViewGroup.LayoutParams.MATCH_PARENT, divider ? 0 : 1f);
            if (divider) {
                if (land) lp.setMargins(0, dp(4), 0, dp(4));
                else lp.setMargins(dp(6), 0, dp(6), 0);
            }
            c.setLayoutParams(lp);
        }
    }

    /** Portrait: the decode panel takes the bottom of the display area (waterfall ~42% of the screen). */
    private int ftxPanelHeight() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        int areaH = displayArea != null && displayArea.getHeight() > 0 ? displayArea.getHeight()
                : (int) (m.heightPixels * 0.86f);
        int oldPanel = (int) (m.heightPixels * 0.3f);
        int wf = (int) ((areaH - oldPanel) * 0.75f);   // the waterfall, 25% shorter than before
        return Math.max(oldPanel, areaH - wf);
    }

    private void updateClock() {
        long sec = System.currentTimeMillis() / 1000;
        if (sec == clockSec) return;
        clockSec = sec;
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(sec * 1000);
        dateText.setText(String.format(java.util.Locale.US, "%1$tb %1$te, %1$tY", c));
        timeText.setText(String.format(java.util.Locale.US, "%02d:%02d:%02d UTC", c.get(java.util.Calendar.HOUR_OF_DAY),
                c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND)));
        java.util.Calendar l = java.util.Calendar.getInstance();
        l.setTimeInMillis(sec * 1000);
        localDateText.setText(String.format(java.util.Locale.US, "%1$tb %1$te, %1$tY", l));
        localTimeText.setText(String.format(java.util.Locale.US, "%1$tl:%1$tM %1$Tp %1$tZ", l));
    }

    /** The FT waterfall fills the display area not covered by the decode panel. */
    private FrameLayout.LayoutParams ftxWfParams() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        if (m.widthPixels > m.heightPixels) p.rightMargin = Math.min(dp(560), (int) (m.widthPixels * 0.45f));
        else p.bottomMargin = ftxPanelHeight();
        return p;
    }

    /** Landscape: a column on the right. Portrait: a band across the bottom of the display. */
    private FrameLayout.LayoutParams ftxPanelParams() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        FrameLayout.LayoutParams p;
        if (m.widthPixels > m.heightPixels) {
            p = new FrameLayout.LayoutParams(Math.min(dp(560), (int) (m.widthPixels * 0.45f)),
                    ViewGroup.LayoutParams.MATCH_PARENT);
            p.gravity = Gravity.END;
        } else {
            p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ftxPanelHeight());
            p.gravity = Gravity.BOTTOM;
        }
        return p;
    }

    /** Decoded FT8/FT4 messages: newest at the bottom; press and hold to clear. */
    private View buildFtxPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.argb(245, 15, 19, 25));
        box.setPadding(dp(12), dp(8), dp(8), dp(8));
        ftxStatus = text("", 16, AMBER);
        ftxStatus.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(ftxStatus, wrap());
        txBox = buildTxControls();
        box.addView(txBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        ftxCols = new LinearLayout(this);
        ftxScroll = new android.widget.ScrollView(this);
        ftxList = text("", 14, TEXT);
        ftxCols.addView(listColumn(text("Band activity", 16, TEXT), ftxScroll, ftxList));
        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(70, 82, 100));
        ftxCols.addView(divider);
        myScroll = new android.widget.ScrollView(this);
        myList = text("", 14, TEXT);
        myTitle = text("My QSOs", 16, AMBER);
        ftxCols.addView(listColumn(myTitle, myScroll, myList));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cl.topMargin = dp(4);
        box.addView(ftxCols, cl);
        arrangeFtxCols();
        box.setVisibility(View.GONE);
        return box;
    }

    /** One decode window: title, column heads, then the scrolling list. */
    private LinearLayout listColumn(TextView title, android.widget.ScrollView sc, TextView list) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(title, wrap());
        TextView head = text(" UTC     dB   DT   Hz  Message", 13, Color.rgb(170, 180, 195));
        head.setTypeface(Typeface.MONOSPACE);
        head.setPadding(0, dp(2), 0, dp(2));
        c.addView(head, wrap());
        list.setTypeface(Typeface.MONOSPACE);
        list.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        sc.addView(list);
        c.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return c;
    }

    /** Labelled text box (dark), saved as you type. */
    private View textField(String label, String value, java.util.function.Consumer<String> put) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(10), 0, 0);
        row.addView(text(label, 16, TEXT));
        android.widget.EditText e = new android.widget.EditText(this);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setTextSize(20);
        e.setSingleLine(true);
        e.setAllCaps(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setBackground(rounded(BTN));
        e.setPadding(dp(12), dp(8), dp(12), dp(8));
        e.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(android.text.Editable s) {
                put.accept(s.toString().trim().toUpperCase(java.util.Locale.US));
                set.save(prefs);
            }
        });
        row.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(15);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        return b;
    }

    /** TX row: on/off, STOP, TX frequency, slot; then the six messages; then a note. */
    private View buildTxControls() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(4));
        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        txOnBtn = smallButton("", v -> {
            qso.setEnabled(!qso.enabled);
            updateTx();
        });
        r1.addView(txOnBtn);
        Button stop = smallButton("STOP", v -> {
            qso.halt();
            updateTx();
        });
        stop.setBackground(rounded(Color.rgb(160, 30, 30)));
        stop.setTypeface(Typeface.DEFAULT_BOLD);
        r1.addView(stop);
        r1.addView(smallButton("-", v -> { qso.txHz = Math.max(200, qso.txHz - 50); updateTx(); }));
        txHzText = text("", 15, TEXT);
        txHzText.setPadding(dp(4), 0, dp(12), 0);
        r1.addView(txHzText);
        r1.addView(smallButton("+", v -> { qso.txHz = Math.min(2900, qso.txHz + 50); updateTx(); }));
        txSlotBtn = smallButton("", v -> {
            qso.parity = 1 - qso.parity;
            updateTx();
        });
        r1.addView(txSlotBtn);
        txAutoBtn = smallButton("", v -> {
            set.ftxAutoSeq = !set.ftxAutoSeq;
            set.save(prefs);
            updateTx();
        });
        r1.addView(txAutoBtn);
        android.widget.HorizontalScrollView s1 = new android.widget.HorizontalScrollView(this);
        s1.addView(r1);
        box.addView(s1);
        LinearLayout r2 = new LinearLayout(this);
        for (int i = 0; i < 6; i++) {
            final int k = FtxQso.ORDER[i];
            txMsgBtn[k] = smallButton("", v -> {
                qso.select(k);
                updateTx();
            });
            txMsgBtn[k].setTypeface(Typeface.MONOSPACE);
            r2.addView(txMsgBtn[k]);
        }
        android.widget.HorizontalScrollView s2 = new android.widget.HorizontalScrollView(this);
        s2.addView(r2);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(4);
        box.addView(s2, lp2);
        txNote = text("", 15, AMBER);
        txNote.setPadding(0, dp(4), 0, 0);
        box.addView(txNote);
        return box;
    }

    private void updateTx() {
        txBox.setVisibility(set.allowTx ? View.VISIBLE : View.GONE);
        if (!set.allowTx) return;
        boolean on = qso.enabled;
        txOnBtn.setText(on ? "TX: ON" : "TX: Off");
        txOnBtn.setBackground(rounded(on ? Color.rgb(200, 40, 40) : BTN));
        txHzText.setText("TX " + qso.txHz + " Hz");
        txAutoBtn.setText(set.ftxAutoSeq ? "Auto: On" : "Auto: Off");
        txAutoBtn.setBackground(rounded(set.ftxAutoSeq ? BTN_ON : BTN));
        boolean ft4 = FtxDecoder.isFt4Dial(radio.dialHz);
        txSlotBtn.setText(qso.parity == 0 ? (ft4 ? "Slot 1st" : "Slot 1st (:00/:30)")
                : (ft4 ? "Slot 2nd" : "Slot 2nd (:15/:45)"));
        for (int i = 0; i < 6; i++) {
            String m = qso.message(i);
            txMsgBtn[i].setText(FtxQso.NAMES[i] + "  " + (m.isEmpty() ? "-" : m));
            txMsgBtn[i].setEnabled(!m.isEmpty());
            txMsgBtn[i].setBackground(rounded(i == qso.selected ? BTN_ON : BTN));
        }
        String n;
        if (radio.transmitting) n = (set.demo ? "Demo TX, radio not keyed: " : "Transmitting: ") + qso.message(qso.selected);
        else if (!radio.txError.isEmpty()) n = radio.txError;
        else if (!qso.note.isEmpty()) n = qso.note;
        else if (on) n = "Next: " + qso.message(qso.selected) + "   (try " + (qso.repeats + 1) + " of " + FtxQso.MAX_REPEATS + ")";
        else n = "Tap a decoded line to answer it, or pick CQ, then TX: ON";
        txNote.setText(n);
        txNote.setTextColor(radio.transmitting ? RED : AMBER);
    }

    private void updateFtxPanel() {
        updateTx();
        FtxDecoder fx = engine.ftx;
        String st = fx.status;
        ftxStatus.setText(st.isEmpty() ? "FT8/FT4: listening..." : st);
        int ver = fx.version, txv = radio.txVersion;
        String me = qso.myCall();
        if (ver == ftxShown && txv == txShown && me.equals(myShownCall)) return;
        ftxShown = ver;
        txShown = txv;
        myShownCall = me;
        myTitle.setText(me.isEmpty() ? "My QSOs (set your callsign in Settings)" : "My QSOs - " + me);
        boolean atBottom = atBottom(ftxScroll, ftxList), myAtBottom = atBottom(myScroll, myList);
        java.util.List<FtxDecoder.Decode> all = fx.snapshot();
        shownDecodes.clear();

        // left: everything heard
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        long lastSlot = -1;
        for (int k = Math.max(0, all.size() - 200); k < all.size(); k++) {
            FtxDecoder.Decode d = all.get(k);
            if (d.slotMs != lastSlot) {
                if (lastSlot >= 0) slotGap(sb);
                lastSlot = d.slotMs;
            }
            appendDecode(sb, d, me);
        }

        // right: what we sent, and what was sent to us, in time order
        java.util.List<Object> mine = new java.util.ArrayList<>(radio.txSnapshot());
        if (!me.isEmpty()) {
            for (FtxDecoder.Decode d : all) {
                if ((" " + d.text + " ").contains(" " + me + " ") && !me.equals(FtxQso.sender(d.text))) mine.add(d);
            }
        }
        mine.sort((x, y) -> Long.compare(slotOf(x), slotOf(y)));
        android.text.SpannableStringBuilder rb = new android.text.SpannableStringBuilder();
        lastSlot = -1;
        for (Object o : mine) {
            long sl = slotOf(o);
            if (sl != lastSlot) {
                if (lastSlot >= 0) slotGap(rb);
                lastSlot = sl;
            }
            if (o instanceof FtxDecoder.Decode) {
                appendDecode(rb, (FtxDecoder.Decode) o, me);
            } else {
                RadioState.TxRecord t = (RadioState.TxRecord) o;
                int s0 = rb.length();
                rb.append(String.format(java.util.Locale.US, "%s %-8s %4d  %s\n", hhmmss(t.slotMs), "  TX", t.hz, t.text));
                rb.setSpan(new android.text.style.ForegroundColorSpan(AMBER), s0, rb.length() - 1, 0);
            }
        }
        ftxList.setText(sb);
        myList.setText(rb);
        if (atBottom) ftxScroll.post(() -> ftxScroll.fullScroll(View.FOCUS_DOWN));
        if (myAtBottom) myScroll.post(() -> myScroll.fullScroll(View.FOCUS_DOWN));
    }

    private boolean atBottom(android.widget.ScrollView s, TextView t) {
        return s.getScrollY() + s.getHeight() >= t.getHeight() - dp(40);
    }

    private static long slotOf(Object o) {
        return o instanceof FtxDecoder.Decode ? ((FtxDecoder.Decode) o).slotMs : ((RadioState.TxRecord) o).slotMs;
    }

    private static String hhmmss(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(ms);
        return String.format(java.util.Locale.US, "%02d%02d%02d", c.get(java.util.Calendar.HOUR_OF_DAY),
                c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND));
    }

    /** A half-height blank line between time slots. */
    private static void slotGap(android.text.SpannableStringBuilder sb) {
        int s0 = sb.length();
        sb.append("\n");
        sb.setSpan(new android.text.style.RelativeSizeSpan(0.5f), s0, sb.length(), 0);
    }

    /** One decoded line; tap it to answer that station. */
    private void appendDecode(android.text.SpannableStringBuilder sb, FtxDecoder.Decode d, String me) {
        String line = String.format(java.util.Locale.US, "%s %3d %4.1f %4d  %s\n",
                hhmmss(d.slotMs), d.snr, d.dt, d.audioHz, d.text);
        int s0 = sb.length();
        sb.append(line);
        int color = !me.isEmpty() && (" " + d.text + " ").contains(" " + me + " ") ? RED
                : d.text.startsWith("CQ ") ? GREEN : TEXT;
        sb.setSpan(new android.text.style.ClickableSpan() {
            @Override
            public void onClick(View w) {
                if (!set.allowTx) return;
                if (qso.answer(d)) updateTx();
            }

            @Override
            public void updateDrawState(android.text.TextPaint tp) {
                tp.setColor(color);
                tp.setUnderlineText(false);
            }
        }, s0, sb.length() - 1, 0);
    }

    /** Panel for the digit picked in the frequency readout: label, up/down, close, then 0-9. */
    private View buildDigitPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(245, 21, 26, 33));
        bg.setStroke(dp(1), Color.rgb(60, 72, 90));
        bg.setCornerRadius(dp(10));
        box.setBackground(bg);
        box.setClickable(true);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        digitLabel = text("", 18, TEXT);
        LinearLayout.LayoutParams lp = wrap();
        lp.rightMargin = dp(16);
        top.addView(digitLabel, lp);
        top.addView(button("▲  up", v -> stepDigit(+1)));
        top.addView(button("▼  down", v -> stepDigit(-1)));
        top.addView(button("Close", v -> closeDigitPanel()));
        box.addView(top);

        LinearLayout digits = new LinearLayout(this);
        digits.setOrientation(LinearLayout.HORIZONTAL);
        digitBtns = new Button[10];
        for (int d = 0; d < 10; d++) {
            final int digit = d;
            Button b = button(String.valueOf(d), v -> setDigit(digit));
            b.setTextSize(22);
            b.setMinWidth(dp(56));
            b.setMinimumWidth(dp(56));
            b.setPadding(dp(4), dp(6), dp(4), dp(6));
            ((LinearLayout.LayoutParams) b.getLayoutParams()).rightMargin = dp(6);
            digitBtns[d] = b;
            digits.addView(b);
        }
        LinearLayout.LayoutParams dl = wrap();
        dl.topMargin = dp(8);
        box.addView(digits, dl);
        return box;
    }

    private void setDigit(int digit) {
        long place = freqView.getSelected();
        if (place == 0) return;
        long hz = radio.dialHz;
        int cur = (int) ((hz / place) % 10);
        ctl.tune(hz + (digit - cur) * place);
        updateTopBar();
    }

    private void stepDigit(int dir) {
        long place = freqView.getSelected();
        if (place == 0) return;
        ctl.tune(radio.dialHz + dir * place);
        updateTopBar();
    }

    private void closeDigitPanel() {
        digitPanel.setVisibility(View.GONE);
        freqView.setSelected(0);
    }

    private View buildSettings() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(14), dp(18), dp(18));

        TextView title = text("Settings", 24, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        slider(col, "Licence class (US band plan)", 0, 3, () -> set.licence, v -> set.licence = v,
                v -> BandPlan.CLASS_NAMES[v]);
        toggle(col, "Show band plan bar", set.showPlan, v -> set.showPlan = v);
        toggle(col, "Show FT8 / FT4 markers", set.showDigiMarks, v -> set.showDigiMarks = v);
        toggle(col, "Peak hold line (2D spectrum, amber)", set.peakHold, v -> set.peakHold = v);
        toggle(col, "Spots: DX cluster (DXSummit) - blue", set.showDx, v -> set.showDx = v);
        toggle(col, "Spots: POTA parks - green", set.showPota, v -> set.showPota = v);
        toggle(col, "Spots: WWFF - lime", set.showWwff, v -> set.showWwff = v);
        slider(col, "Contrast (dB range shown)", 20, 90, () -> set.contrastDb, v -> set.contrastDb = v,
                v -> v + " dB");
        slider(col, "Noise floor (darker / brighter)", -20, 20, () -> -set.floorOffsetDb,
                v -> set.floorOffsetDb = -v, v -> (v > 0 ? "+" : "") + v + " dB");
        slider(col, "Waterfall speed", 0, 2, () -> 2 - set.speed, v -> set.speed = 2 - v,
                v -> Settings.SPEED_NAMES[2 - v]);
        slider(col, "3D tilt (low / overhead)", 0, 100, () -> set.tilt, v -> set.tilt = v, v -> v + "%");
        slider(col, "3D peak height", 0, 100, () -> set.height, v -> set.height = v, v -> v + "%");
        toggle(col, "Turn the QMX's IQ mode on when the app connects", set.autoIqOn, v -> set.autoIqOn = v);
        toggle(col, "Turn IQ mode off when leaving the app (ready for WSJT-X)", set.autoIqOff,
                v -> set.autoIqOff = v);
        TextView txHead = text("FT8 / FT4 transmit", 19, TEXT);
        txHead.setTypeface(Typeface.DEFAULT_BOLD);
        txHead.setPadding(0, dp(18), 0, 0);
        col.addView(txHead);
        col.addView(textField("My callsign", set.myCall, v -> set.myCall = v));
        col.addView(textField("My grid square (4 characters)", set.myGrid, v -> set.myGrid = v));
        toggle(col, "Allow transmit (shows the TX controls in the FT8 panel)", set.allowTx, v -> {
            set.allowTx = v;
            if (!v) qso.setEnabled(false);
        });
        toggle(col, "FT8/FT4: auto-sequence QSOs (WSJT-X style)", set.ftxAutoSeq, v -> set.ftxAutoSeq = v);
        logInfo = text("", 15, TEXT);
        updateLogInfo();
        logInfo.setPadding(0, dp(8), 0, 0);
        col.addView(logInfo);
        toggle(col, "FT8/FT4: keep DT near zero automatically", set.ftxAutoTime, v -> set.ftxAutoTime = v);
        Button resetTiming = button("Reset FT8/FT4 timing correction", v -> {
            set.ftxTimeCorrMs = 0;
            set.save(prefs);
        });
        LinearLayout.LayoutParams rtp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rtp.topMargin = dp(10);
        col.addView(resetTiming, rtp);
        toggle(col, "Hide the QMX's fixed spurs", set.hideSpurs, v -> set.hideSpurs = v);
        toggle(col, "Automatic I/Q balance", set.iqBalance, v -> set.iqBalance = v);
        toggle(col, "Swap I and Q (if signals move the wrong way)", set.swapIq, v -> set.swapIq = v);
        slider(col, "Dial offset from I/Q centre (QMX: 12000 Hz)", 0, 240, () -> set.ifOffsetHz / 100,
                v -> set.ifOffsetHz = v * 100, v -> (v * 100) + " Hz");
        slider(col, "CW pitch (set to match the QMX sidetone)", 30, 100, () -> set.cwPitchHz / 10,
                v -> set.cwPitchHz = v * 10, v -> (v * 10) + " Hz");
        toggle(col, "Demo signals (no radio needed)", set.demo, v -> {
            set.demo = v;
            lastAudioTry = 0;
        });

        Button test = button("Open hardware test", v -> startActivity(new Intent(this, HwTestActivity.class)));
        LinearLayout.LayoutParams tp = wrap();
        tp.topMargin = dp(16);
        col.addView(test, tp);
        Button close = button("Close settings", v -> settingsPanel.setVisibility(View.GONE));
        col.addView(close, tp);

        ScrollView sv = new ScrollView(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(245, 21, 26, 33));
        bg.setStroke(dp(1), Color.rgb(60, 72, 90));
        sv.setBackground(bg);
        sv.addView(col);
        sv.setOnTouchListener((v, e) -> false);
        sv.setClickable(true);
        return sv;
    }

    private void slider(LinearLayout parent, String label, int min, int max, IntSupplier get,
                        IntConsumer put, IntFunction<String> fmt) {
        TextView t = text("", 17, TEXT);
        LinearLayout.LayoutParams lp = wrap();
        lp.topMargin = dp(14);
        parent.addView(t, lp);
        SeekBar sb = new SeekBar(this);
        sb.setMin(min);
        sb.setMax(max);
        sb.setProgress(get.getAsInt());
        t.setText(label + ":  " + fmt.apply(get.getAsInt()));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                put.accept(v);
                t.setText(label + ":  " + fmt.apply(v));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                set.save(prefs);
            }
        });
        parent.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
    }

    private void toggle(LinearLayout parent, String label, boolean value, java.util.function.Consumer<Boolean> put) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(TEXT);
        s.setTextSize(17);
        s.setChecked(value);
        s.setOnCheckedChangeListener((b, v) -> {
            put.accept(v);
            set.save(prefs);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        parent.addView(s, lp);
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(8));
        return d;
    }

    /** Modes the QMX has, as Kenwood MD codes. */
    private static final int[] MODES = {1, 2, 3, 5, 6};
    private android.widget.PopupWindow modeMenu;

    /** Drop-down under the mode chip; picking one sets the radio's mode over CAT. */
    private void showModeMenu() {
        if (modeMenu != null && modeMenu.isShowing()) {
            modeMenu.dismiss();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BAR);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), Color.rgb(60, 70, 85));
        box.setBackground(bg);
        android.widget.PopupWindow pw = new android.widget.PopupWindow(box,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        for (int md : MODES) {
            Button b = button(RadioState.modeName(md), v -> {
                ctl.setMode(md);
                pw.dismiss();
                updateTopBar();
            });
            b.setTextSize(22);
            b.setMinWidth(dp(150));
            b.setBackground(rounded(md == radio.mode ? BTN_ON : BTN));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            box.addView(b, lp);
        }
        if (!radio.demo && radio.catConnected) {
            boolean on = radio.iq == 1;
            Button iq = button(on ? "IQ mode: On" : "IQ mode: Off", v -> {
                ctl.setIq(!on);
                pw.dismiss();
                updateTopBar();
            });
            iq.setTextSize(20);
            iq.setBackground(rounded(on ? BTN_ON : BTN));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            box.addView(iq, lp);
        }
        pw.setElevation(dp(8));
        pw.setOnDismissListener(() -> modeMenu = null);
        modeMenu = pw;
        pw.showAsDropDown(modeText, 0, dp(6));
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(18);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setBackground(rounded(BTN));
        b.setPadding(dp(16), dp(6), dp(16), dp(6));
        b.setMinHeight(dp(44));
        b.setMinimumHeight(dp(44));
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = wrap();
        p.rightMargin = dp(8);
        b.setLayoutParams(p);
        return b;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void updateTopBar() {
        long hz = radio.dialHz;
        freqView.setHz(hz);
        long place = freqView.getSelected();
        if (place != 0 && digitPanel.getVisibility() == View.VISIBLE) {
            int digit = (int) ((hz / place) % 10);
            digitLabel.setText("Set the " + FreqDisplay.placeName(place) + " digit:");
            for (int d = 0; d < 10; d++) digitBtns[d].setBackground(rounded(d == digit ? BTN_ON : BTN));
        }
        modeText.setText(RadioState.modeName(radio.mode) + (radio.demo ? "" : "  VFO " + (radio.vfo == 1 ? "B" : "A")));
        viewBtn.setText("View: " + Settings.VIEW_NAMES[set.viewMode]);
        spanBtn.setText("Span " + Settings.SPANS[set.spanIdx] / 1000 + " kHz");
        cwBtn.setText(set.cwDecode ? "CW decode: On" : "CW decode: Off");
        cwBtn.setBackground(rounded(set.cwDecode ? BTN_ON : BTN));
        String ftName = FtxDecoder.isFt4Dial(radio.dialHz) ? "FT4" : "FT8";
        ftxBtn.setText(set.ftxDecode ? ftName + ": On" : "FT8/FT4: Off");
        ftxBtn.setBackground(rounded(set.ftxDecode ? BTN_ON : BTN));
        if (monitor.error != null && prefs.getBoolean("speaker", false)) {
            prefs.edit().putBoolean("speaker", false).apply();
            android.widget.Toast.makeText(this, monitor.error, android.widget.Toast.LENGTH_LONG).show();
        }
        spkBtn.setText(monitor.on ? "Speaker: On" : "Speaker: Off");
        spkBtn.setBackground(rounded(monitor.on ? BTN_ON : BTN));
        ftxPanel.setVisibility(set.ftxDecode ? View.VISIBLE : View.GONE);
        ftxWf.setVisibility(set.ftxDecode ? View.VISIBLE : View.GONE);
        if (set.ftxDecode) ftxWf.invalidate();
        if (set.ftxDecode) updateFtxPanel();
        cwStrip.setVisibility(set.cwDecode ? View.VISIBLE : View.GONE);
        if (set.cwDecode) updateCwLines();

        String st;
        int col;
        if (radio.transmitting) {
            st = set.demo ? "DEMO TX (radio not keyed)" : "TRANSMITTING";
            col = RED;
        } else if (radio.demo) {
            st = "DEMO signals";
            col = AMBER;
        } else if (radio.catConnected && radio.audioConnected) {
            boolean off = radio.looksMono || radio.iq == 0;
            st = off ? "IQ mode is OFF - tap to turn on" : "QMX connected";
            col = off ? AMBER : GREEN;
        } else if (radio.audioConnected) {
            st = "Audio OK - waiting for CAT";
            col = AMBER;
        } else if (radio.catConnected) {
            st = "CAT OK - no audio";
            col = AMBER;
        } else {
            st = "QMX not connected";
            col = RED;
        }
        statusText.setText(st);
        statusText.setTextColor(col);

        int cur = bandOf(hz);
        for (int i = 0; i < bandBtns.length; i++) {
            bandBtns[i].setBackground(rounded(i == cur ? BTN_ON : BTN));
        }
    }

    /** Fills the decoder lines: the signals nearest the dial, in frequency order. */
    private void updateCwLines() {
        java.util.List<CwSkimmer.Channel> show = new java.util.ArrayList<>();
        long dial = radio.dialHz;
        for (CwSkimmer.Channel c : engine.cw.ch) {
            if (c.showable()) show.add(c);
        }
        show.sort((a, b) -> Long.compare(Math.abs(a.absHz - dial), Math.abs(b.absHz - dial)));
        if (show.size() > CW_LINES) show = show.subList(0, CW_LINES);
        show.sort((a, b) -> Long.compare(a.absHz, b.absHz));
        java.util.List<SpotFetcher.Spot> spots = spotFetcher.spots();
        cwIdle.setVisibility(show.isEmpty() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < CW_LINES; i++) {
            if (i >= show.size()) {
                cwRow[i].setVisibility(View.GONE);
                cwRowHz[i] = 0;
                continue;
            }
            CwSkimmer.Channel c = show.get(i);
            long hz = c.absHz;
            cwRowHz[i] = hz;
            cwRow[i].setVisibility(View.VISIBLE);
            cwFreq[i].setText(String.format(java.util.Locale.US, "%d.%03d.%03d",
                    hz / 1_000_000, (hz / 1000) % 1000, (hz % 1000) / 10 * 10));
            cwFreq[i].setTextColor(Math.abs(hz - dial) <= 150 ? AMBER : TEXT);
            String text = c.dec.text;
            CallGuess.Guess g = CallGuess.guess(text, spots, hz);
            cwCall[i].setText(g == null ? "" : g.sure ? g.call : g.call + "?");
            cwCall[i].setTextColor(g != null && g.sure ? GREEN : AMBER);
            int w = c.dec.wpm;
            cwSpeed[i].setText(w > 0 ? w + " wpm" : "");
            if (!text.contentEquals(cwLine[i].getText())) cwLine[i].setText(text);
        }
    }

    static int bandOf(long hz) {
        for (int i = 0; i < BAND_EDGES.length; i++) {
            if (hz >= BAND_EDGES[i][0] && hz <= BAND_EDGES[i][1]) return i;
        }
        return -1;
    }

    private void goToBand(int b) {
        int cur = bandOf(radio.dialHz);
        if (cur == b) return;
        if (cur >= 0) prefs.edit().putLong("band" + cur, radio.dialHz).apply();
        ctl.tune(prefs.getLong("band" + b, BAND_DEFAULT[b]));
        updateTopBar();
    }
}
