package com.oakhen.perception;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLES30;

import com.oakhen.rv.Calib;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Raw camera segment (1280x800 YUYV) -> YOLO input tensor, entirely on the GPU (Java does O(1) work per frame; the head unit's JIT is off).
 *
 *  pass 1  view (448x266 RGBA8): per pixel 4 taps from the YUYV texture, BT.601-limited decode + 8-bit rounding (CarCamGl maths),
 *          bilinear blend, 8-bit truncation  == RemapTable.render
 *  pass 2  tensor (1920x384 RGBA8 = 640x384x3 float32 bytes): cv2 INTER_LINEAR 448x266 -> 640x380 in exact integer arithmetic
 *          (== ImageOps.resizeLinear), letterbox rows = 114, value k -> the 4 bytes of the float32 k/255 via a 256-entry LUT texture,
 *          so glReadPixels writes the TFLite input ByteBuffer directly.
 *  preview the same resize as RGBA 640x380 for the annotated MJPEG (only when someone watches).
 * Shaders are GLSL ES 1.00 (run on ES 3.x and on ES 2 + OES_texture_float); all integer maths stays below 2^24 so fp32 is exact.
 * Must be used from one thread; begin()/end() make the context current / release it (TFLite's GPU delegate may use EGL on the same thread).
 */
final class GlRemap {
    final int vw, vh, yw, yh, inW, inH, top, pad, segW, segH;
    String info = "";

    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surf = EGL14.EGL_NO_SURFACE;
    private int es;
    private int texRaw, texTap, texW, texCx, texCy, texLut, texView, texTensor, texPrev, fboView, fboTensor, fboPrev, progView, progOut;
    private FloatBuffer quad;

    private static final String VS = "attribute vec2 aPos;\nvoid main(){ gl_Position = vec4(aPos, 0.0, 1.0); }\n";

    private static final String FS_VIEW =
            "precision highp float;\n" +
            "uniform sampler2D uRaw; uniform sampler2D uTap; uniform sampler2D uW;\n" +
            "uniform vec2 uRawSize; uniform vec2 uViewSize;\n" +
            "float q8(float f){ return floor(clamp(f, 0.0, 1.0) * 255.0 + 0.5); }\n" +
            "vec3 tap(float rx, float ry){\n" +
            "  if (rx < 0.0 || ry < 0.0) return vec3(0.0);\n" +
            "  float tx = floor(rx * 0.5);\n" +
            "  vec4 t = texture2D(uRaw, vec2((tx + 0.5) / uRawSize.x, (ry + 0.5) / uRawSize.y));\n" +
            "  float yb = (rx - tx * 2.0) < 0.5 ? t.r : t.b;\n" +
            "  float Y = floor(yb * 255.0 + 0.5) / 255.0;\n" +
            "  float u = floor(t.g * 255.0 + 0.5) / 255.0 - 0.5;\n" +
            "  float v = floor(t.a * 255.0 + 0.5) / 255.0 - 0.5;\n" +
            "  Y = (Y - 0.0625) * 1.164;\n" +
            "  return vec3(q8(Y + 1.596 * v), q8(Y - 0.391 * u - 0.813 * v), q8(Y + 2.018 * u)) / 255.0;\n" +
            "}\n" +
            "void main(){\n" +
            "  vec2 uv = (floor(gl_FragCoord.xy) + 0.5) / uViewSize;\n" +
            "  vec4 tp = texture2D(uTap, uv);\n" +
            "  vec2 w = texture2D(uW, uv).xy;\n" +
            "  float fx = w.x, fy = w.y, ix = 1.0 - fx, iy = 1.0 - fy;\n" +
            "  vec3 top = tap(tp.x, tp.z) * ix + tap(tp.y, tp.z) * fx;\n" +
            "  vec3 bot = tap(tp.x, tp.w) * ix + tap(tp.y, tp.w) * fx;\n" +
            "  vec3 v = clamp(top * iy + bot * fy, 0.0, 1.0);\n" +
            "  gl_FragColor = vec4(floor(v * 255.0) / 255.0, 1.0);\n" +
            "}\n";

    private static final String FS_OUT =
            "precision highp float;\n" +
            "uniform sampler2D uView; uniform sampler2D uCx; uniform sampler2D uCy; uniform sampler2D uLut;\n" +
            "uniform vec2 uViewSize; uniform vec2 uYolo; uniform float uTop; uniform float uPad; uniform float uMode;\n" +
            "float px(float x, float y, vec4 m){ return floor(dot(texture2D(uView, vec2((x + 0.5) / uViewSize.x, (y + 0.5) / uViewSize.y)), m) * 255.0 + 0.5); }\n" +
            "float rsz(vec4 cx, vec4 cy, vec4 m){\n" +
            "  float ra = px(cx.x, cy.x, m) * cx.z + px(cx.y, cy.x, m) * cx.w;\n" +
            "  float rb = px(cx.x, cy.y, m) * cx.z + px(cx.y, cy.y, m) * cx.w;\n" +
            "  float ah = floor(ra / 1024.0), al = ra - ah * 1024.0, bh = floor(rb / 1024.0), bl = rb - bh * 1024.0;\n" +
            "  float H = ah * cy.z + bh * cy.w, L = al * cy.z + bl * cy.w;\n" +
            "  float hq = floor(H / 4096.0), hr = H - hq * 4096.0;\n" +
            "  return min(hq + floor((hr * 1024.0 + L + 2097152.0) / 4194304.0), 255.0);\n" +
            "}\n" +
            "void main(){\n" +
            "  float X = floor(gl_FragCoord.x), Y = floor(gl_FragCoord.y);\n" +
            "  if (uMode < 0.5) {\n" +
            "    float p = floor((X + 0.5) / 3.0), ch = X - p * 3.0, row = Y - uTop, k = uPad;\n" +
            "    if (row >= 0.0 && row < uYolo.y) {\n" +
            "      vec4 m = ch < 0.5 ? vec4(1.0, 0.0, 0.0, 0.0) : (ch < 1.5 ? vec4(0.0, 1.0, 0.0, 0.0) : vec4(0.0, 0.0, 1.0, 0.0));\n" +
            "      k = rsz(texture2D(uCx, vec2((p + 0.5) / uYolo.x, 0.5)), texture2D(uCy, vec2((row + 0.5) / uYolo.y, 0.5)), m);\n" +
            "    }\n" +
            "    gl_FragColor = texture2D(uLut, vec2((k + 0.5) / 256.0, 0.5));\n" +
            "  } else {\n" +
            "    vec4 cx = texture2D(uCx, vec2((X + 0.5) / uYolo.x, 0.5)), cy = texture2D(uCy, vec2((Y + 0.5) / uYolo.y, 0.5));\n" +
            "    gl_FragColor = vec4(rsz(cx, cy, vec4(1.0, 0.0, 0.0, 0.0)), rsz(cx, cy, vec4(0.0, 1.0, 0.0, 0.0)), rsz(cx, cy, vec4(0.0, 0.0, 1.0, 0.0)), 255.0) / 255.0;\n" +
            "  }\n" +
            "}\n";

    GlRemap(Calib c) {
        vw = c.vw; vh = c.vh; yw = c.yoloW; yh = c.yoloH; inW = c.inW; inH = c.inH; top = (c.inH - c.yoloH) / 2; pad = c.pad;
        segW = c.rawSegW; segH = c.rawSegH;
    }

    int tensorBytes() { return inW * inH * 3 * 4; }
    int previewBytes() { return yw * yh * 4; }
    int rawBytes() { return segW * segH * 2; }
    int esVersion() { return es; }

    /** create the EGL context + all GL objects. Throws with a readable message if the GPU cannot do it. */
    void init(RemapCoords rc) {
        try { initInner(rc); }
        catch (Throwable t) { release(); throw t; }       // partial init: do not leak the EGL context/surface
    }

    private void initInner(RemapCoords rc) {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new IllegalStateException("eglInitialize failed");
        // ES3 first (car), then ES2 (+OES_texture_float), like the bench probe
        int[][] tries = {{0x40 /*EGL_OPENGL_ES3_BIT_KHR*/, 3}, {EGL14.EGL_OPENGL_ES2_BIT, 3}, {EGL14.EGL_OPENGL_ES2_BIT, 2}};
        for (int[] t : tries) {
            int[] attr = {EGL14.EGL_RENDERABLE_TYPE, t[0], EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1];
            int[] n = new int[1];
            if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0) || n[0] < 1) continue;
            EGLContext cx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, t[1], EGL14.EGL_NONE}, 0);
            if (cx == null || cx == EGL14.EGL_NO_CONTEXT) continue;
            EGLSurface s = EGL14.eglCreatePbufferSurface(dpy, cfg[0], new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (s == null || s == EGL14.EGL_NO_SURFACE) { EGL14.eglDestroyContext(dpy, cx); continue; }
            ctx = cx; surf = s; es = t[1];
            break;
        }
        if (ctx == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("no EGL context (ES2/ES3)");
        begin();
        try {
            String glv = GLES20.glGetString(GLES20.GL_VERSION), ren = GLES20.glGetString(GLES20.GL_RENDERER), ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
            if (glv != null && glv.startsWith("OpenGL ES 2")) es = 2;
            info = glv + " | " + ren;
            if (es < 3 && (ext == null || !ext.contains("GL_OES_texture_float"))) throw new IllegalStateException("ES2 without OES_texture_float: " + info);
            int[] rng = new int[2], prec = new int[1];
            GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER, GLES20.GL_HIGH_FLOAT, rng, 0, prec, 0);
            if (prec[0] < 23) throw new IllegalStateException("fragment highp float has only " + prec[0] + " bits: " + info);
            int[] mx = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, mx, 0);
            if (mx[0] < Math.max(inW * 3, segH)) throw new IllegalStateException("GL_MAX_TEXTURE_SIZE " + mx[0]);

            progView = program(VS, FS_VIEW);
            progOut = program(VS, FS_OUT);
            quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);

            texRaw = tex(segW / 2, segH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null, false);
            texTap = floatTex(vw, vh, rc.tap);
            texW = floatTex(vw, vh, rc.w);
            texCx = floatTex(yw, 1, RemapCoords.resizeCoefs(vw, yw));
            texCy = floatTex(yh, 1, RemapCoords.resizeCoefs(vh, yh));
            ByteBuffer lut = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int k = 0; k < 256; k++) lut.putFloat(k * 4, k / 255f);      // float32 bytes, little endian (ARM / x86)
            texLut = tex(256, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, lut, false);
            texView = tex(vw, vh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null, false);
            texTensor = tex(inW * 3, inH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null, false);
            texPrev = tex(yw, yh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null, false);
            fboView = fbo(texView);
            fboTensor = fbo(texTensor);
            fboPrev = fbo(texPrev);
            GLES20.glDisable(GLES20.GL_DITHER);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);
            check("init");
        } finally { end(); }
    }

    void begin() {
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new IllegalStateException("eglMakeCurrent 0x" + Integer.toHexString(EGL14.eglGetError()));
    }

    void end() { EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT); }

    /** upload one camera segment: segW x segH YUYV = (segW/2) x segH RGBA texels. Call between begin()/end(). */
    void upload(ByteBuffer yuyv) {
        yuyv.position(0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texRaw);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, segW / 2, segH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, yuyv);
    }

    /** pass 1 + pass 2 -> out (inW*inH*3 float32, native order). Call between begin()/end(). */
    void renderTensor(ByteBuffer out) {
        drawView();
        drawOut(fboTensor, inW * 3, inH, 0f);
        out.position(0);
        GLES20.glReadPixels(0, 0, inW * 3, inH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, out);
        out.position(0);
        check("renderTensor");
    }

    /** RGBA yw x yh of the view resized like the model input (no letterbox). Needs renderTensor() first (reuses its view). */
    void renderPreview(ByteBuffer out) {
        drawOut(fboPrev, yw, yh, 1f);
        out.position(0);
        GLES20.glReadPixels(0, 0, yw, yh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, out);
        out.position(0);
        check("renderPreview");
    }

    /** debug / self-test: the pass-1 view as RGBA vw x vh */
    void readView(ByteBuffer out) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboView);
        out.position(0);
        GLES20.glReadPixels(0, 0, vw, vh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, out);
        out.position(0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void drawView() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboView);
        GLES20.glViewport(0, 0, vw, vh);
        GLES20.glUseProgram(progView);
        bind(progView, "uRaw", 0, texRaw);
        bind(progView, "uTap", 1, texTap);
        bind(progView, "uW", 2, texW);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progView, "uRawSize"), segW / 2f, segH);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progView, "uViewSize"), vw, vh);
        drawQuad(progView);
    }

    private void drawOut(int fb, int w, int h, float mode) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(progOut);
        bind(progOut, "uView", 0, texView);
        bind(progOut, "uCx", 1, texCx);
        bind(progOut, "uCy", 2, texCy);
        bind(progOut, "uLut", 3, texLut);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progOut, "uViewSize"), vw, vh);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progOut, "uYolo"), yw, yh);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progOut, "uTop"), top);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progOut, "uPad"), pad);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progOut, "uMode"), mode);
        drawQuad(progOut);
    }

    private void drawQuad(int prog) {
        int a = GLES20.glGetAttribLocation(prog, "aPos");
        GLES20.glEnableVertexAttribArray(a);
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(a);
    }

    private static void bind(int prog, String name, int unit, int tex) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, name), unit);
    }

    private int floatTex(int w, int h, float[] data) {
        ByteBuffer b = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder());
        b.asFloatBuffer().put(data);
        b.position(0);
        return tex(w, h, es >= 3 ? GLES30.GL_RGBA32F : GLES20.GL_RGBA, GLES20.GL_FLOAT, b, true);
    }

    private int tex(int w, int h, int internal, int type, ByteBuffer data, boolean isFloat) {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, internal, w, h, 0, GLES20.GL_RGBA, type, data);
        check(isFloat ? "float texture " + w + "x" + h : "texture " + w + "x" + h);
        return t[0];
    }

    private static int fbo(int tex) {
        int[] f = new int[1];
        GLES20.glGenFramebuffers(1, f, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0);
        int st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("framebuffer incomplete 0x" + Integer.toHexString(st));
        return f[0];
    }

    private static int program(String vs, String fs) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs));
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("compile: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private static void check(String what) {
        int e = GLES20.glGetError();
        if (e != GLES20.GL_NO_ERROR) throw new IllegalStateException(what + ": GL error 0x" + Integer.toHexString(e));
    }

    void release() {
        try {
            if (ctx != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
                EGL14.eglDestroyContext(dpy, ctx);
            }
            // no eglTerminate: the display is process-wide and TFLite's GPU delegate may still use it
        } catch (Throwable ignored) {}
        ctx = EGL14.EGL_NO_CONTEXT; surf = EGL14.EGL_NO_SURFACE; dpy = EGL14.EGL_NO_DISPLAY;
    }
}
