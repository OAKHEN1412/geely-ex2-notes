package com.oakhen.perfbench;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ConfigurationInfo;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Arrays;

/** Device facts relevant to (a) the TFLite delegates and (b) a MapLibre map, which needs OpenGL ES 3.0. */
final class GlInfo {
    private GlInfo() {}

    static String describe(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" / ").append(Build.DEVICE).append('\n');
        sb.append("android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append("), build ").append(Build.DISPLAY).append('\n');
        sb.append("hardware/board: ").append(Build.HARDWARE).append(" / ").append(Build.BOARD).append('\n');
        sb.append("SUPPORTED_ABIS: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
        sb.append("  (32/64 bit lists) abis64=").append(Arrays.toString(Build.SUPPORTED_64_BIT_ABIS)).append(" abis32=").append(Arrays.toString(Build.SUPPORTED_32_BIT_ABIS)).append('\n');
        sb.append("this process is 64-bit: ").append(android.os.Process.is64Bit()).append(", os.arch=").append(System.getProperty("os.arch")).append('\n');
        sb.append("cpu cores (availableProcessors): ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        sb.append("cpuinfo: ").append(cpuInfoSummary()).append('\n');
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ConfigurationInfo ci = am.getDeviceConfigurationInfo();
            sb.append("reqGlEsVersion (ActivityManager): 0x").append(Integer.toHexString(ci.reqGlEsVersion)).append(" = ").append(ci.getGlEsVersion()).append('\n');
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            sb.append("RAM: total ").append(mi.totalMem >> 20).append(" MB, avail ").append(mi.availMem >> 20).append(" MB\n");
        } catch (Throwable t) {
            sb.append("ActivityManager info failed: ").append(t).append('\n');
        }
        sb.append(egl());
        return sb.toString();
    }

    private static String cpuInfoSummary() {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String l; int n = 0; String hw = null, impl = null;
            java.util.TreeSet<String> parts = new java.util.TreeSet<>();
            while ((l = r.readLine()) != null) {
                if (l.startsWith("processor")) n++;
                else if (l.startsWith("Hardware")) hw = l.substring(l.indexOf(':') + 1).trim();
                else if (l.startsWith("CPU part")) parts.add(l.substring(l.indexOf(':') + 1).trim());
                else if (l.startsWith("CPU implementer")) impl = l.substring(l.indexOf(':') + 1).trim();
                else if (l.startsWith("model name") && hw == null) hw = l.substring(l.indexOf(':') + 1).trim();
            }
            sb.append(n).append(" logical, hardware=").append(hw).append(", implementer=").append(impl).append(", parts=").append(parts);
        } catch (Throwable t) {
            sb.append("unreadable (").append(t.getMessage()).append(')');
        }
        return sb.toString();
    }

    /** Create an offscreen EGL context (ES3 first, then ES2) and read glGetString. */
    private static String egl() {
        StringBuilder sb = new StringBuilder();
        EGLDisplay dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return "EGL: no display / init failed\n";
        sb.append("EGL: version ").append(ver[0]).append('.').append(ver[1]).append(", vendor=").append(EGL14.eglQueryString(dpy, EGL14.EGL_VENDOR)).append('\n');
        int[][] attempts = {{3, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */}, {3, EGL14.EGL_OPENGL_ES2_BIT /* legacy way: ES2 bit + client version 3 */}, {2, EGL14.EGL_OPENGL_ES2_BIT}};
        boolean es3ok = false;
        for (int[] at : attempts) {
            int es = at[0];
            if (es == 2 && es3ok) break;
            int renderable = at[1];
            int[] attr = {EGL14.EGL_RENDERABLE_TYPE, renderable, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1];
            int[] n = new int[1];
            if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0) || n[0] == 0) {
                sb.append("ES").append(es).append(": no EGL config\n");
                continue;
            }
            EGLContext ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, es, EGL14.EGL_NONE}, 0);
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
                sb.append("ES").append(es).append(": eglCreateContext failed, eglError=0x").append(Integer.toHexString(EGL14.eglGetError())).append('\n');
                continue;
            }
            EGLSurface s = EGL14.eglCreatePbufferSurface(dpy, cfg[0], new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(dpy, s, s, ctx)) {
                sb.append("ES").append(es).append(": eglMakeCurrent failed 0x").append(Integer.toHexString(EGL14.eglGetError())).append('\n');
            } else {
                sb.append("ES").append(es).append(" context OK\n");
                sb.append("  GL_VERSION  = ").append(GLES20.glGetString(GLES20.GL_VERSION)).append('\n');
                sb.append("  GL_RENDERER = ").append(GLES20.glGetString(GLES20.GL_RENDERER)).append('\n');
                sb.append("  GL_VENDOR   = ").append(GLES20.glGetString(GLES20.GL_VENDOR)).append('\n');
                sb.append("  GLSL        = ").append(GLES20.glGetString(0x8B8C /* GL_SHADING_LANGUAGE_VERSION */)).append('\n');
                String ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
                sb.append("  extensions  = ").append(ext == null ? 0 : ext.split(" ").length).append(" (float-render: ")
                        .append(ext != null && (ext.contains("GL_EXT_color_buffer_float") || ext.contains("GL_EXT_color_buffer_half_float"))).append(")\n");
                int[] v = new int[1];
                GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, v, 0);
                sb.append("  MAX_TEXTURE_SIZE = ").append(v[0]).append('\n');
                if (es == 3) sb.append("  => OpenGL ES 3.0 context is available (MapLibre OK)\n");
            }
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (s != null) EGL14.eglDestroySurface(dpy, s);
            EGL14.eglDestroyContext(dpy, ctx);
            if (es3ok) break;
        }
        // do NOT eglTerminate: the display is shared with the rest of the process
        return sb.toString();
    }
}
