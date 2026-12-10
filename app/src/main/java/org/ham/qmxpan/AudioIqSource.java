package org.ham.qmxpan;

import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

/** The QMX's USB sound card, recorded as 48 kHz stereo float (left = I, right = Q). */
final class AudioIqSource implements SpectrumEngine.Source {
    private static final String TAG = "QMXPAN";
    private final AudioRecord rec;
    private final android.media.AudioTimestamp ts = new android.media.AudioTimestamp();
    private long framesRead;
    private volatile long lastWallMs = -1;

    private AudioIqSource(AudioRecord rec) {
        this.rec = rec;
    }

    static AudioDeviceInfo findUsbInput(AudioManager am) {
        for (AudioDeviceInfo a : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = a.getType();
            if (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET) return a;
        }
        return null;
    }

    @SuppressWarnings("MissingPermission")
    static AudioIqSource open(AudioManager am, AudioDeviceInfo dev) {
        boolean unprocessed = "true".equals(
                am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int src = unprocessed ? MediaRecorder.AudioSource.UNPROCESSED
                : MediaRecorder.AudioSource.VOICE_RECOGNITION;
        int min = AudioRecord.getMinBufferSize(SpectrumEngine.FS, AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT);
        if (min <= 0) return null;
        AudioRecord rec;
        try {
            rec = new AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SpectrumEngine.FS)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .build())
                    .setBufferSizeInBytes(Math.max(min * 4, SpectrumEngine.HOP * 2 * 4 * 8))
                    .build();
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord build failed", e);
            return null;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            return null;
        }
        rec.setPreferredDevice(dev);
        try {
            rec.startRecording();
        } catch (Exception e) {
            Log.w(TAG, "startRecording failed", e);
            rec.release();
            return null;
        }
        Log.i(TAG, "Audio opened on " + dev.getProductName());
        return new AudioIqSource(rec);
    }

    @Override
    public boolean read(float[] buf, int frames) {
        int need = frames * 2, got = 0;
        while (got < need) {
            int r = rec.read(buf, got, need - got, AudioRecord.READ_BLOCKING);
            if (r <= 0) return false;
            got += r;
        }
        framesRead += frames;
        // when was the newest frame we just read actually captured?
        if (rec.getTimestamp(ts, android.media.AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
            long frameNs = ts.nanoTime + (framesRead - ts.framePosition) * 1_000_000_000L / SpectrumEngine.FS;
            lastWallMs = System.currentTimeMillis() - (System.nanoTime() - frameNs) / 1_000_000L;
        } else {
            lastWallMs = -1;
        }
        return true;
    }

    @Override
    public long lastFrameWallMs() {
        return lastWallMs;
    }

    @Override
    public void close() {
        try {
            rec.stop();
        } catch (Exception ignored) {
        }
        rec.release();
    }
}
