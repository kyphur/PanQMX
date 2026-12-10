// Bridge between the app (Java) and ft8_lib: decode one FT8/FT4 time slot of
// 12 kHz audio, and encode a message to tones (used only by the demo signals).
#include <jni.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdbool.h>
#include <math.h>

#include <ft8/decode.h>
#include <ft8/encode.h>
#include <ft8/message.h>
#include <ft8/constants.h>
#include <common/monitor.h>

#define MAX_CANDIDATES 140
#define MIN_SCORE 10
#define LDPC_ITERATIONS 25
#define MAX_DECODED 60

// ---------------------------------------------------------------- callsign hash table
// Remembers recently seen callsigns so messages that carry only a hash of a
// call can be shown with the call. Only used from the single decode thread.

#define HASH_SIZE 256
static struct {
    char callsign[12];
    uint32_t hash;   // 8 MSBs: age; 22 LSBs: hash
} table[HASH_SIZE];

static void hash_age(uint8_t max_age) {
    for (int i = 0; i < HASH_SIZE; ++i) {
        if (table[i].callsign[0] == '\0') continue;
        uint8_t age = (uint8_t)(table[i].hash >> 24);
        if (age > max_age) {
            table[i].callsign[0] = '\0';
            table[i].hash = 0;
        } else {
            table[i].hash = (((uint32_t)age + 1u) << 24) | (table[i].hash & 0x3FFFFFu);
        }
    }
}

static void hash_add(const char* callsign, uint32_t hash) {
    uint16_t h10 = (hash >> 12) & 0x3FFu;
    int idx = (h10 * 23) % HASH_SIZE;
    for (int n = 0; n < HASH_SIZE && table[idx].callsign[0] != '\0'; ++n) {
        if ((table[idx].hash & 0x3FFFFFu) == hash && strcmp(table[idx].callsign, callsign) == 0) {
            table[idx].hash &= 0x3FFFFFu;   // reset age
            return;
        }
        idx = (idx + 1) % HASH_SIZE;
    }
    strncpy(table[idx].callsign, callsign, 11);
    table[idx].callsign[11] = '\0';
    table[idx].hash = hash;
}

static bool hash_lookup(ftx_callsign_hash_type_t type, uint32_t hash, char* callsign) {
    uint8_t shift = (type == FTX_CALLSIGN_HASH_10_BITS) ? 12 : (type == FTX_CALLSIGN_HASH_12_BITS ? 10 : 0);
    uint16_t h10 = (hash >> (12 - shift)) & 0x3FFu;
    int idx = (h10 * 23) % HASH_SIZE;
    for (int n = 0; n < HASH_SIZE && table[idx].callsign[0] != '\0'; ++n) {
        if (((table[idx].hash & 0x3FFFFFu) >> shift) == hash) {
            strcpy(callsign, table[idx].callsign);
            return true;
        }
        idx = (idx + 1) % HASH_SIZE;
    }
    callsign[0] = '\0';
    return false;
}

static ftx_callsign_hash_interface_t hash_if = {.lookup_hash = hash_lookup, .save_hash = hash_add};

// ---------------------------------------------------------------- SNR

/** Median waterfall level (dB), i.e. the noise floor; signals are sparse. */
static float noise_db(const ftx_waterfall_t* wf) {
    static int hist[256];
    memset(hist, 0, sizeof(hist));
    long total = (long)wf->num_blocks * wf->block_stride;
    for (long i = 0; i < total; ++i) hist[wf->mag[i]]++;
    long half = total / 2, acc = 0;
    for (int v = 0; v < 256; ++v) {
        acc += hist[v];
        if (acc >= half) return v * 0.5f - 120.0f;
    }
    return -120.0f;
}

/**
 * WSJT-X style SNR: mean power on the message's own tones over the noise in one
 * tone bin, scaled to a 2500 Hz bandwidth.
 */
static float snr_db(const ftx_waterfall_t* wf, const ftx_candidate_t* c, const ftx_message_t* msg,
                    bool ft4, float noise, float symbol_period) {
    uint8_t tones[FT4_NN > FT8_NN ? FT4_NN : FT8_NN];
    int nn = ft4 ? FT4_NN : FT8_NN;
    if (ft4) ft4_encode(msg->payload, tones);
    else ft8_encode(msg->payload, tones);
    double sum = 0;
    int cnt = 0;
    for (int k = 0; k < nn; ++k) {
        int block = c->time_offset + k;
        if (block < 0 || block >= wf->num_blocks) continue;
        int bin = c->freq_offset + tones[k];
        if (bin < 0 || bin >= wf->num_bins) continue;
        int idx = block * wf->block_stride + (c->time_sub * wf->freq_osr + c->freq_sub) * wf->num_bins + bin;
        sum += pow(10.0, (wf->mag[idx] * 0.5 - 120.0) / 10.0);
        cnt++;
    }
    if (cnt == 0) return -30;
    // the median of noise power sits 1.6 dB under its mean
    double n_lin = pow(10.0, (noise + 1.6) / 10.0);
    double s_lin = sum / cnt - n_lin;
    if (s_lin <= n_lin * 1e-3) s_lin = n_lin * 1e-3;
    float snr = 10.0f * log10f((float)(s_lin / n_lin)) - 10.0f * log10f(2500.0f * symbol_period);
    return snr < -30 ? -30 : snr;
}

// ---------------------------------------------------------------- decode

/**
 * audio: 12 kHz mono, starting at the slot start. Returns one string per
 * decode: "snr;dt;freq;text" (freq = audio Hz above the dial).
 */
JNIEXPORT jobjectArray JNICALL
Java_org_ham_qmxpan_FtxDecoder_decodeNative(JNIEnv* env, jclass cls, jfloatArray jaudio, jboolean ft4) {
    jsize n = (*env)->GetArrayLength(env, jaudio);
    float* audio = (*env)->GetFloatArrayElements(env, jaudio, NULL);

    monitor_t mon;
    monitor_config_t cfg = {
            .f_min = 100, .f_max = 3000, .sample_rate = 12000,
            .time_osr = 2, .freq_osr = 2,
            .protocol = ft4 ? FTX_PROTOCOL_FT4 : FTX_PROTOCOL_FT8};
    monitor_init(&mon, &cfg);
    for (int pos = 0; pos + mon.block_size <= n; pos += mon.block_size) {
        monitor_process(&mon, audio + pos);
    }
    (*env)->ReleaseFloatArrayElements(env, jaudio, audio, JNI_ABORT);

    const ftx_waterfall_t* wf = &mon.wf;
    ftx_candidate_t cands[MAX_CANDIDATES];
    int ncand = ftx_find_candidates(wf, MAX_CANDIDATES, cands, MIN_SCORE);

    float noise = noise_db(wf);
    char lines[MAX_DECODED][128];
    ftx_message_t seen[MAX_DECODED];
    int ndec = 0;
    for (int i = 0; i < ncand && ndec < MAX_DECODED; ++i) {
        const ftx_candidate_t* c = &cands[i];
        ftx_message_t msg;
        ftx_decode_status_t st;
        if (!ftx_decode_candidate(wf, c, LDPC_ITERATIONS, &msg, &st)) continue;
        bool dup = false;
        for (int k = 0; k < ndec && !dup; ++k) {
            dup = seen[k].hash == msg.hash && memcmp(seen[k].payload, msg.payload, sizeof(msg.payload)) == 0;
        }
        if (dup) continue;
        seen[ndec] = msg;
        char text[FTX_MAX_MESSAGE_LENGTH];
        ftx_message_offsets_t offs;
        if (ftx_message_decode(&msg, &hash_if, text, &offs) != FTX_MESSAGE_RC_OK) continue;
        float freq = (mon.min_bin + c->freq_offset + (float)c->freq_sub / wf->freq_osr) / mon.symbol_period;
        float t = (c->time_offset + (float)c->time_sub / wf->time_osr) * mon.symbol_period;
        float snr = snr_db(wf, c, &msg, ft4, noise, mon.symbol_period);
        snprintf(lines[ndec], sizeof(lines[ndec]), "%.0f;%.1f;%.0f;%s", snr, t - 0.5f, freq, text);
        ndec++;
    }
    hash_age(10);
    monitor_free(&mon);

    jobjectArray out = (*env)->NewObjectArray(env, ndec, (*env)->FindClass(env, "java/lang/String"), NULL);
    for (int k = 0; k < ndec; ++k) {
        (*env)->SetObjectArrayElement(env, out, k, (*env)->NewStringUTF(env, lines[k]));
    }
    return out;
}

// ---------------------------------------------------------------- encode (demo only)

/** Tones (0..7 FT8, 0..3 FT4) for a message, or null if it cannot be packed. */
JNIEXPORT jbyteArray JNICALL
Java_org_ham_qmxpan_FtxDecoder_encodeNative(JNIEnv* env, jclass cls, jstring jtext, jboolean ft4) {
    const char* text = (*env)->GetStringUTFChars(env, jtext, NULL);
    ftx_message_t msg;
    ftx_message_rc_t rc = ftx_message_encode(&msg, &hash_if, text);
    (*env)->ReleaseStringUTFChars(env, jtext, text);
    if (rc != FTX_MESSAGE_RC_OK) return NULL;
    int nn = ft4 ? FT4_NN : FT8_NN;
    uint8_t tones[FT4_NN > FT8_NN ? FT4_NN : FT8_NN];
    if (ft4) ft4_encode(msg.payload, tones);
    else ft8_encode(msg.payload, tones);
    jbyteArray out = (*env)->NewByteArray(env, nn);
    (*env)->SetByteArrayRegion(env, out, 0, nn, (const jbyte*)tones);
    return out;
}
