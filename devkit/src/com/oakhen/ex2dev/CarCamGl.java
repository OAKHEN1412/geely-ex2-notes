package com.oakhen.ex2dev;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * แปลงเฟรมดิบ YUYV 5120×800 (4 กล้อง) → ตาราง 2×2 ลง Surface ของ MediaCodec ด้วย GPU
 *
 * ทำไมไม่ทำใน Java: ROM นี้ปิด JIT ทั้งเครื่อง (dalvik.vm.usejit=false) + แอปเป็น debuggable
 * → ลูปทีละพิกเซลวิ่งแบบ interpreter ~380 ms/เฟรม (CPU 100% 1 คอร์, ได้แค่ ~2.3 fps)
 * ทาง GPU: CPU แค่อัปโหลด texture (memcpy 8 MB) แล้ว shader ทำที่เหลือ
 *
 * texture = RGBA 2560×800: 1 texel = 2 พิกเซล (Y0 U Y1 V) · เลือก Y ตามคู่/คี่ของพิกเซล · BT.601 limited → RGB
 * ทุกเมธอดต้องเรียกจากเธรดเดียวกัน (เธรดที่สร้าง — EGL context ผูกกับเธรด)
 */
final class CarCamGl {
    private static final int TW = CarCam.RW / 2, TH = CarCam.RH;
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VS =
            "attribute vec2 aPos; varying vec2 vUv;\n"
            + "void main(){ vUv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5); gl_Position = vec4(aPos, 0.0, 1.0); }\n";
    // vUv: (0,0) = มุมซ้ายบนของภาพผลลัพธ์ · ช่อง 2×2: [หน้า หลัง / ซ้าย ขวา] = segment 0 1 / 2 3
    private static final String FS =
            "precision highp float; varying vec2 vUv; uniform sampler2D uTex;\n"
            + "void main(){\n"
            + "  vec2 g = vUv * 2.0; vec2 c = floor(min(g, vec2(1.0))); vec2 l = g - c;\n"
            + "  float seg = c.y * 2.0 + c.x;\n"
            + "  float px = floor((seg + l.x) * 1280.0);\n"                       // พิกเซลต้นทาง 0..5119
            + "  float tx = floor(px * 0.5);\n"
            + "  float ty = floor(l.y * 800.0);\n"
            + "  vec4 t = texture2D(uTex, vec2((tx + 0.5) / 2560.0, (ty + 0.5) / 800.0));\n"
            + "  float y = mod(px, 2.0) < 0.5 ? t.r : t.b;\n"
            + "  float u = t.g - 0.5, v = t.a - 0.5; y = (y - 0.0625) * 1.164;\n"
            + "  gl_FragColor = vec4(clamp(vec3(y + 1.596 * v, y - 0.391 * u - 0.813 * v, y + 2.018 * u), 0.0, 1.0), 1.0);\n"
            + "}\n";

    private EGLDisplay mDpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext mCtx = EGL14.EGL_NO_CONTEXT;
    private EGLSurface mSurf = EGL14.EGL_NO_SURFACE;
    private int mProg, mTex, mPos;
    private final FloatBuffer mQuad;
    private final int mW, mH;

    CarCamGl(Surface s, int w, int h) {
        mW = w; mH = h;
        mDpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        if (!EGL14.eglInitialize(mDpy, v, 0, v, 1)) throw new RuntimeException("eglInitialize");
        int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        EGLConfig[] cfg = new EGLConfig[1]; int[] n = new int[1];
        if (!EGL14.eglChooseConfig(mDpy, attr, 0, cfg, 0, 1, n, 0) || n[0] < 1) throw new RuntimeException("eglChooseConfig");
        mCtx = EGL14.eglCreateContext(mDpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (mCtx == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("eglCreateContext");
        mSurf = EGL14.eglCreateWindowSurface(mDpy, cfg[0], s, new int[]{EGL14.EGL_NONE}, 0);
        if (mSurf == EGL14.EGL_NO_SURFACE) throw new RuntimeException("eglCreateWindowSurface");
        if (!EGL14.eglMakeCurrent(mDpy, mSurf, mSurf, mCtx)) throw new RuntimeException("eglMakeCurrent");

        mProg = GLES20.glCreateProgram();
        GLES20.glAttachShader(mProg, shader(GLES20.GL_VERTEX_SHADER, VS));
        GLES20.glAttachShader(mProg, shader(GLES20.GL_FRAGMENT_SHADER, FS));
        GLES20.glLinkProgram(mProg);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(mProg, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(mProg));
        mPos = GLES20.glGetAttribLocation(mProg, "aPos");

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        mTex = t[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mTex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, TW, TH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);

        mQuad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        mQuad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    /** วาดเฟรมลง Surface ของ encoder พร้อมเวลา (ns, นับจากต้นไฟล์) */
    void draw(ByteBuffer raw, long ptsNs) {
        GLES20.glViewport(0, 0, mW, mH);
        GLES20.glUseProgram(mProg);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mTex);
        raw.position(0);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, TW, TH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, raw);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(mProg, "uTex"), 0);
        GLES20.glEnableVertexAttribArray(mPos);
        GLES20.glVertexAttribPointer(mPos, 2, GLES20.GL_FLOAT, false, 0, mQuad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        EGLExt.eglPresentationTimeANDROID(mDpy, mSurf, ptsNs);
        EGL14.eglSwapBuffers(mDpy, mSurf);
    }

    void release() {
        try {
            if (mDpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(mDpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (mSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(mDpy, mSurf);
                if (mCtx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(mDpy, mCtx);
                EGL14.eglReleaseThread();
                // ไม่ eglTerminate: display เดียวกันใช้ร่วมกับ UI ของแอป (HWUI) — terminate แล้ว UI พัง
            }
        } catch (Throwable ignored) {}
        mDpy = EGL14.EGL_NO_DISPLAY; mCtx = EGL14.EGL_NO_CONTEXT; mSurf = EGL14.EGL_NO_SURFACE;
    }
}
