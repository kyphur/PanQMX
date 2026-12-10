package org.ham.qmxpan;

import android.graphics.RectF;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * GPU drawing of the panadapter: the 3D spectrum landscape, the waterfall and the
 * live spectrum. History lives in a 4096 x 512 texture used as a ring buffer; each
 * line remembers the I/Q centre it was captured at, so history stays put in
 * frequency when the dial moves.
 */
final class PanRenderer implements GLSurfaceView.Renderer {
    private static final String TAG = "QMXPAN";
    static final int BINS = SpectrumEngine.N;
    static final int ROWS = 512;
    private static final int MC = 768;      // 3D mesh columns
    private static final int MR = 128;      // 3D mesh rows (history lines shown in 3D)
    private static final int LINE_PTS = 2048;
    static final float DEPTH = 3f;
    static final float BG_R = 11 / 255f, BG_G = 14 / 255f, BG_B = 18 / 255f;

    private final SpectrumEngine engine;
    private final Settings set;
    private final RadioState radio;
    private final float density;
    volatile ViewGeom.Geo3D geo;

    private int w, h;
    private int texWf, texLive, texOff, texPal, texPeak;
    private int progWf, progSpec, prog3d;
    private int vboQuad, vboSpec, vboMesh, iboTri, iboLine;
    private int triCount, lineCount;
    private int head = ROWS - 1;
    private final long[] rowCentre = new long[ROWS];
    private final boolean[] rowValid = new boolean[ROWS];
    private final FloatBuffer offBuf = ByteBuffer.allocateDirect(ROWS * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final ByteBuffer rowBuf = ByteBuffer.allocateDirect(BINS);
    private final List<SpectrumEngine.Row> pending = new ArrayList<>();
    private final float[] proj = new float[16], view = new float[16], pv = new float[16];
    private final float[] tmp = new float[16], mvp = new float[16], vec = new float[4], res = new float[4];

    PanRenderer(SpectrumEngine engine, Settings set, RadioState radio, float density) {
        this.engine = engine;
        this.set = set;
        this.radio = radio;
        this.density = density;
    }

    // ------------------------------------------------------------------ shaders

    private static final String SPEC_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 aV;\n"
            + "uniform highp sampler2D uLive;\n"
            + "uniform float uFLo, uFHi;\n"
            + "out float vLvl;\n"
            + "void main(){\n"
            + "  float f = mix(uFLo, uFHi, aV.x);\n"
            + "  float u = (f + 24000.0) / 48000.0;\n"
            + "  float lvl = textureLod(uLive, vec2(u, 0.5), 0.0).r;\n"
            + "  float y = aV.y > 0.5 ? lvl : 0.0;\n"
            + "  vLvl = y;\n"
            + "  gl_Position = vec4(aV.x * 2.0 - 1.0, y * 1.9 - 0.95, 0.0, 1.0);\n"
            + "}\n";

    private static final String SPEC_FS = "#version 300 es\n"
            + "precision mediump float;\n"
            + "uniform highp sampler2D uPal;\n"
            + "uniform int uMode;\n"
            + "in float vLvl;\n"
            + "out vec4 o;\n"
            + "void main(){\n"
            + "  if (uMode == 1) { o = vec4(0.88, 0.95, 1.0, 1.0); return; }\n"
            + "  if (uMode == 2) { o = vec4(1.0, 0.72, 0.25, 0.85); return; }\n"
            + "  vec3 c = texture(uPal, vec2(vLvl, 0.5)).rgb;\n"
            + "  o = vec4(c * 0.85, 0.9);\n"
            + "}\n";

    private static final String WF_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 aP;\n"
            + "out vec2 vUv;\n"
            + "void main(){ vUv = aP * 0.5 + 0.5; gl_Position = vec4(aP, 0.0, 1.0); }\n";

    private static final String WF_FS = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform highp sampler2D uWf;\n"
            + "uniform highp sampler2D uOff;\n"
            + "uniform highp sampler2D uPal;\n"
            + "uniform int uHead;\n"
            + "uniform float uFLo, uFHi;\n"
            + "in vec2 vUv;\n"
            + "out vec4 o;\n"
            + "void main(){\n"
            + "  float f = mix(uFLo, uFHi, vUv.x);\n"
            + "  int age = min(int((1.0 - vUv.y) * 512.0), 511);\n"
            + "  int row = (uHead - age + 1024) % 512;\n"
            + "  float off = texelFetch(uOff, ivec2(0, row), 0).r;\n"
            + "  float u = (f - off + 24000.0) / 48000.0;\n"
            + "  float lvl = 0.0;\n"
            + "  if (u >= 0.0 && u <= 1.0) lvl = texture(uWf, vec2(u, (float(row) + 0.5) / 512.0)).r;\n"
            + "  o = vec4(texture(uPal, vec2(lvl, 0.5)).rgb, 1.0);\n"
            + "}\n";

    private static final String D3_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 aG;\n"
            + "uniform mat4 uMvp;\n"
            + "uniform highp sampler2D uWf;\n"
            + "uniform highp sampler2D uOff;\n"
            + "uniform int uHead;\n"
            + "uniform float uFLo, uFHi, uHeight, uDepth, uRows;\n"
            + "out float vLvl;\n"
            + "out float vFog;\n"
            + "void main(){\n"
            + "  float f = mix(uFLo, uFHi, aG.x);\n"
            + "  int age = int(aG.y + 0.5);\n"
            + "  int row = (uHead - age + 1024) % 512;\n"
            + "  float off = texelFetch(uOff, ivec2(0, row), 0).r;\n"
            + "  float u = (f - off + 24000.0) / 48000.0;\n"
            + "  float lvl = 0.0;\n"
            + "  if (u >= 0.0 && u <= 1.0) lvl = textureLod(uWf, vec2(u, (float(row) + 0.5) / 512.0), 0.0).r;\n"
            + "  vLvl = lvl;\n"
            + "  float zf = aG.y / (uRows - 1.0);\n"
            + "  vFog = zf;\n"
            + "  gl_Position = uMvp * vec4(aG.x * 2.0 - 1.0, lvl * uHeight, -zf * uDepth, 1.0);\n"
            + "}\n";

    private static final String D3_FS = "#version 300 es\n"
            + "precision mediump float;\n"
            + "uniform highp sampler2D uPal;\n"
            + "uniform float uBright;\n"
            + "uniform vec3 uBg;\n"
            + "in float vLvl;\n"
            + "in float vFog;\n"
            + "out vec4 o;\n"
            + "void main(){\n"
            + "  vec3 c = texture(uPal, vec2(vLvl, 0.5)).rgb * uBright;\n"
            + "  c = mix(c, uBg, vFog * 0.7);\n"
            + "  o = vec4(c, 1.0);\n"
            + "}\n";

    // ------------------------------------------------------------------ setup

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        GLES30.glClearColor(BG_R, BG_G, BG_B, 1f);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);

        texWf = makeTex(GLES30.GL_R8, BINS, ROWS, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(BINS * ROWS), true);
        texLive = makeTex(GLES30.GL_R8, BINS, 1, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(BINS), true);
        texPeak = makeTex(GLES30.GL_R8, BINS, 1, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(BINS), true);
        texOff = makeTex(GLES30.GL_R32F, 1, ROWS, GLES30.GL_RED, GLES30.GL_FLOAT,
                ByteBuffer.allocateDirect(ROWS * 4), false);
        texPal = makeTex(GLES30.GL_RGBA8, 256, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
                palette(), true);
        Arrays.fill(rowValid, false);

        progSpec = program(SPEC_VS, SPEC_FS);
        progWf = program(WF_VS, WF_FS);
        prog3d = program(D3_VS, D3_FS);

        vboQuad = buffer(GLES30.GL_ARRAY_BUFFER, floats(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}));

        float[] spec = new float[LINE_PTS * 4];
        for (int i = 0; i < LINE_PTS; i++) {
            float x = i / (float) (LINE_PTS - 1);
            spec[i * 4] = x;
            spec[i * 4 + 1] = 0;
            spec[i * 4 + 2] = x;
            spec[i * 4 + 3] = 1;
        }
        vboSpec = buffer(GLES30.GL_ARRAY_BUFFER, floats(spec));

        float[] mesh = new float[MC * MR * 2];
        for (int r = 0; r < MR; r++) {
            for (int c = 0; c < MC; c++) {
                mesh[(r * MC + c) * 2] = c / (float) (MC - 1);
                mesh[(r * MC + c) * 2 + 1] = r;
            }
        }
        vboMesh = buffer(GLES30.GL_ARRAY_BUFFER, floats(mesh));

        int[] tri = new int[(MC - 1) * (MR - 1) * 6];
        int t = 0;
        for (int r = 0; r < MR - 1; r++) {
            for (int c = 0; c < MC - 1; c++) {
                int a = r * MC + c, b = a + 1, d = a + MC, e = d + 1;
                tri[t++] = a; tri[t++] = d; tri[t++] = b;
                tri[t++] = b; tri[t++] = d; tri[t++] = e;
            }
        }
        triCount = t;
        iboTri = buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ints(tri));

        int[] lines = new int[(MR / 2 + 1) * (MC - 1) * 2];
        int l = 0;
        for (int r = 0; r < MR; r += 2) {
            for (int c = 0; c < MC - 1; c++) {
                lines[l++] = r * MC + c;
                lines[l++] = r * MC + c + 1;
            }
        }
        lineCount = l;
        iboLine = buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ints(Arrays.copyOf(lines, l)));
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        w = width;
        h = height;
    }

    // ------------------------------------------------------------------ frame

    @Override
    public void onDrawFrame(GL10 unused) {
        pending.clear();
        engine.drainRows(pending);
        if (!pending.isEmpty()) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texWf);
            for (SpectrumEngine.Row r : pending) {
                head = (head + 1) % ROWS;
                rowBuf.clear();
                rowBuf.put(r.data).flip();
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, head, BINS, 1,
                        GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, rowBuf);
                rowCentre[head] = r.centreHz;
                rowValid[head] = true;
            }
        }
        byte[] live = engine.takeLive();
        if (live != null) {
            rowBuf.clear();
            rowBuf.put(live).flip();
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texLive);
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, BINS, 1,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, rowBuf);
        }

        byte[] pk = engine.takePeak();
        if (pk != null) {
            rowBuf.clear();
            rowBuf.put(pk).flip();
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texPeak);
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, BINS, 1,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, rowBuf);
        }

        long iqCentre = radio.dialHz - set.dialRel(radio.mode);
        offBuf.clear();
        for (int i = 0; i < ROWS; i++) {
            offBuf.put(rowValid[i] ? (float) (rowCentre[i] - iqCentre) : 1e9f);
        }
        offBuf.flip();
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texOff);
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 1, ROWS,
                GLES30.GL_RED, GLES30.GL_FLOAT, offBuf);

        GLES30.glViewport(0, 0, w, h);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
        if (w == 0 || h == 0) return;

        bindTex(0, texWf);
        bindTex(1, texOff);
        bindTex(2, texPal);
        bindTex(3, texLive);
        bindTex(4, texPeak);

        ViewGeom.Layout lay = ViewGeom.layout(w, h, set, density);
        float[] win = ViewGeom.window(set, set.dialRel(radio.mode));
        if (lay.spec != null) drawSpectrum(lay.spec, win);
        if (lay.wf != null) drawWaterfall(lay.wf, win);
        if (lay.plot3d != null) draw3d(lay.plot3d, win);
    }

    private void viewport(RectF r) {
        GLES30.glViewport((int) r.left, (int) (h - r.bottom), (int) r.width(), (int) r.height());
    }

    private void drawSpectrum(RectF r, float[] win) {
        viewport(r);
        GLES30.glUseProgram(progSpec);
        uniInt(progSpec, "uLive", 3);
        uniInt(progSpec, "uPal", 2);
        uni(progSpec, "uFLo", win[0]);
        uni(progSpec, "uFHi", win[1]);
        GLES30.glEnable(GLES30.GL_BLEND);
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboSpec);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0);
        uniInt(progSpec, "uMode", 0);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, LINE_PTS * 2);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 8);
        if (set.peakHold) {
            uniInt(progSpec, "uLive", 4);
            uniInt(progSpec, "uMode", 2);
            GLES30.glLineWidth(Math.max(1f, density));
            GLES30.glDrawArrays(GLES30.GL_LINE_STRIP, 0, LINE_PTS);
            uniInt(progSpec, "uLive", 3);
        }
        uniInt(progSpec, "uMode", 1);
        GLES30.glLineWidth(Math.max(1f, 1.5f * density));
        GLES30.glDrawArrays(GLES30.GL_LINE_STRIP, 0, LINE_PTS);
        GLES30.glDisable(GLES30.GL_BLEND);
    }

    private void drawWaterfall(RectF r, float[] win) {
        viewport(r);
        GLES30.glUseProgram(progWf);
        uniInt(progWf, "uWf", 0);
        uniInt(progWf, "uOff", 1);
        uniInt(progWf, "uPal", 2);
        uniInt(progWf, "uHead", head);
        uni(progWf, "uFLo", win[0]);
        uni(progWf, "uFHi", win[1]);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboQuad);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void draw3d(RectF r, float[] win) {
        viewport(r);
        float aspect = r.width() / Math.max(1f, r.height());
        float t = set.tilt / 100f;
        Matrix.perspectiveM(proj, 0, 30f, aspect, 0.1f, 100f);
        float eyeY = 0.6f + 2.6f * t;
        float eyeZ = 1.4f + 1.2f * (1 - t);
        Matrix.setLookAtM(view, 0, 0, eyeY, eyeZ, 0, 0, -DEPTH * 0.5f, 0, 1, 0);
        Matrix.multiplyMM(pv, 0, proj, 0, view, 0);

        // Scale x so the front edge spans the full width, then slide the
        // picture down so the front edge sits just above the bottom.
        float ndcX = projectNdc(pv, 1, 0, 0)[0];
        float xs = ViewGeom.FRONT_SPAN / ndcX;
        Matrix.setIdentityM(tmp, 0);
        Matrix.scaleM(tmp, 0, xs, 1, 1);
        float[] pvs = new float[16];
        Matrix.multiplyMM(pvs, 0, pv, 0, tmp, 0);
        float ndcY0 = projectNdc(pvs, 0, 0, 0)[1];
        Matrix.setIdentityM(tmp, 0);
        tmp[13] = -0.86f - ndcY0;
        Matrix.multiplyMM(mvp, 0, tmp, 0, pvs, 0);
        geo = new ViewGeom.Geo3D(mvp.clone(), DEPTH);

        float height = (0.2f + 1.2f * set.height / 100f) * xs * 0.5f;

        GLES30.glUseProgram(prog3d);
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog3d, "uMvp"), 1, false, mvp, 0);
        uniInt(prog3d, "uWf", 0);
        uniInt(prog3d, "uOff", 1);
        uniInt(prog3d, "uPal", 2);
        uniInt(prog3d, "uHead", head);
        uni(prog3d, "uFLo", win[0]);
        uni(prog3d, "uFHi", win[1]);
        uni(prog3d, "uHeight", height);
        uni(prog3d, "uDepth", DEPTH);
        uni(prog3d, "uRows", MR);
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog3d, "uBg"), BG_R, BG_G, BG_B);

        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glDepthFunc(GLES30.GL_LEQUAL);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboMesh);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0);

        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL);
        GLES30.glPolygonOffset(1f, 1f);
        uni(prog3d, "uBright", 0.42f);
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, iboTri);
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, triCount, GLES30.GL_UNSIGNED_INT, 0);
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL);

        uni(prog3d, "uBright", 1.0f);
        GLES30.glLineWidth(Math.max(1f, density));
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, iboLine);
        GLES30.glDrawElements(GLES30.GL_LINES, lineCount, GLES30.GL_UNSIGNED_INT, 0);
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
    }

    private float[] projectNdc(float[] m, float x, float y, float z) {
        vec[0] = x; vec[1] = y; vec[2] = z; vec[3] = 1;
        Matrix.multiplyMV(res, 0, m, 0, vec, 0);
        return new float[]{res[0] / res[3], res[1] / res[3]};
    }

    // ------------------------------------------------------------------ helpers

    /** Dark-to-bright colour ramp: black, navy, blue, cyan, green, yellow, orange, white. */
    private static ByteBuffer palette() {
        float[][] stops = {
                {0.00f, 8, 10, 16}, {0.14f, 12, 22, 80}, {0.30f, 0, 70, 190},
                {0.45f, 0, 170, 210}, {0.60f, 40, 210, 70}, {0.75f, 245, 225, 0},
                {0.88f, 255, 90, 0}, {1.00f, 255, 255, 255}};
        ByteBuffer b = ByteBuffer.allocateDirect(256 * 4);
        for (int i = 0; i < 256; i++) {
            float v = i / 255f;
            int s = 0;
            while (s < stops.length - 2 && v > stops[s + 1][0]) s++;
            float[] a = stops[s], c = stops[s + 1];
            float f = (v - a[0]) / (c[0] - a[0]);
            f = Math.max(0, Math.min(1, f));
            for (int k = 1; k <= 3; k++) b.put((byte) Math.round(a[k] + (c[k] - a[k]) * f));
            b.put((byte) 255);
        }
        b.flip();
        return b;
    }

    private static int makeTex(int internal, int tw, int th, int format, int type,
                               java.nio.Buffer data, boolean linear) {
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0]);
        int filt = linear ? GLES30.GL_LINEAR : GLES30.GL_NEAREST;
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filt);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filt);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, tw, th, 0, format, type, data);
        return id[0];
    }

    private static void bindTex(int unit, int tex) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
    }

    private static void uni(int prog, String name, float v) {
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, name), v);
    }

    private static void uniInt(int prog, String name, int v) {
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, name), v);
    }

    private static FloatBuffer floats(float[] a) {
        FloatBuffer b = ByteBuffer.allocateDirect(a.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(a).flip();
        return b;
    }

    private static IntBuffer ints(int[] a) {
        IntBuffer b = ByteBuffer.allocateDirect(a.length * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        b.put(a).flip();
        return b;
    }

    private static int buffer(int target, java.nio.Buffer data) {
        int[] id = new int[1];
        GLES30.glGenBuffers(1, id, 0);
        GLES30.glBindBuffer(target, id[0]);
        int bytes = data.capacity() * 4;
        GLES30.glBufferData(target, bytes, data, GLES30.GL_STATIC_DRAW);
        GLES30.glBindBuffer(target, 0);
        return id[0];
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES30.GL_VERTEX_SHADER, vs);
        int f = shader(GLES30.GL_FRAGMENT_SHADER, fs);
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, v);
        GLES30.glAttachShader(p, f);
        GLES30.glLinkProgram(p);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES30.glGetProgramInfoLog(p);
            Log.e(TAG, "link failed: " + log);
            throw new RuntimeException("GL link failed: " + log);
        }
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, src);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES30.glGetShaderInfoLog(s);
            Log.e(TAG, "shader compile failed: " + log + "\n" + src);
            throw new RuntimeException("GL shader failed: " + log);
        }
        return s;
    }
}
