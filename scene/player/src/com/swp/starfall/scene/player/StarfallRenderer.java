package com.swp.starfall.scene.player;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** EGL + OpenGL ES 2.0 layered renderer for the ported iOS specked scenes. */
public final class StarfallRenderer {
    private static final String TAG = "StarfallRenderer";

    public static final class Particle {
        public String image;
        public float x, y;       // 场景坐标（左上原点）
        public float scale;      // 纹理像素 → 场景单位的乘数
        public float rot;
        public float alpha;
        public float[] color;    // nullable rgb
    }

    private static final String VERT =
            "attribute vec2 aUnit;\n" +
            "uniform vec2 uCenter;\n" +
            "uniform vec2 uHalf;\n" +
            "uniform float uRot;\n" +
            "uniform vec2 uSceneCenter;\n" +
            "uniform vec2 uSceneHalf;\n" +
            "varying vec2 vUv;\n" +
            "varying vec2 vScene;\n" +
            "varying vec2 vScreen;\n" +
            "void main() {\n" +
            "  float c = cos(uRot), s = sin(uRot);\n" +
            "  vec2 q = vec2(c * aUnit.x - s * aUnit.y, s * aUnit.x + c * aUnit.y);\n" +
            "  gl_Position = vec4(uCenter.x + q.x * uHalf.x, uCenter.y - q.y * uHalf.y, 0.0, 1.0);\n" +
            "  vScene = uSceneCenter + q * uSceneHalf;\n" +
            "  vUv = aUnit + 0.5;\n" +
            "  vScreen = gl_Position.xy * 0.5 + 0.5;\n" +
            "}\n";

    private static final String FRAG =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
            "precision highp float;\n" +
            "#else\n" +
            "precision mediump float;\n" +
            "#endif\n" +
            "uniform sampler2D uTex;\n" +
            "uniform sampler2D uBack;\n" +
            "uniform float uAlpha;\n" +
            "uniform vec4 uUv;\n" +
            "uniform float uRep;\n" +
            "uniform vec3 uMult;\n" +
            "uniform float uUseF;\n" +
            "uniform vec4 uFR0;\n" +
            "uniform vec4 uFR1;\n" +
            "uniform vec4 uFR2;\n" +
            "uniform float uClipOn;\n" +
            "uniform vec4 uClipRect;\n" +
            "uniform vec3 uClipRot;\n" +
            "uniform float uMode;\n" +
            "uniform float uComposite;\n" +
            "uniform float uMaskOn;\n" +
            "uniform vec4 uMaskRect;\n" +
            "uniform vec3 uMaskRot;\n" +
            "varying vec2 vUv;\n" +
            "varying vec2 vScene;\n" +
            "varying vec2 vScreen;\n" +
            "vec3 blendFn(vec3 b, vec3 s, float m) {\n" +
            "  if (m < 2.5) {\n" +
            "    vec3 hi = 1.0 - 2.0 * (1.0 - b) * (1.0 - s);\n" +
            "    return mix(2.0 * b * s, hi, step(0.5, b));\n" +
            "  } else if (m < 3.5) {\n" +
            "    vec3 d = mix(sqrt(max(b, 0.0)), ((16.0 * b - 12.0) * b + 4.0) * b, step(b, vec3(0.25)));\n" +
            "    vec3 lo = b - (1.0 - 2.0 * s) * b * (1.0 - b);\n" +
            "    vec3 hi = b + (2.0 * s - 1.0) * (d - b);\n" +
            "    return mix(lo, hi, step(0.5, s));\n" +
            "  } else if (m < 4.5) {\n" +
            "    vec3 hi = 1.0 - 2.0 * (1.0 - b) * (1.0 - s);\n" +
            "    return mix(2.0 * b * s, hi, step(0.5, s));\n" +
            "  } else if (m < 5.5) return b * s;\n" +
            "  else if (m < 6.5) return b + s - b * s;\n" +
            "  else if (m < 7.5) return min(b, s);\n" +
            "  else if (m < 8.5) return max(b, s);\n" +
            "  else if (m < 9.5) return abs(b - s);\n" +
            "  else if (m < 10.5) return b + s - 2.0 * b * s;\n" +
            "  else if (m < 11.5) {\n" +
            "    vec3 r = clamp(b / max(1.0 - s, 0.0001), 0.0, 1.0);\n" +
            "    r = mix(r, vec3(1.0), step(0.9999, s));\n" +
            "    return r * step(0.0001, b);\n" +
            "  } else {\n" +
            "    vec3 r = 1.0 - min(vec3(1.0), (1.0 - b) / max(s, 0.0001));\n" +
            "    r = mix(r, vec3(1.0), step(0.9999, b));\n" +
            "    r = mix(r, vec3(0.0), vec3(step(s, vec3(0.00001))));\n" +
            "    return clamp(r, 0.0, 1.0);\n" +
            "  }\n" +
            "}\n" +
            "void main() {\n" +
            "  if (uComposite > 0.5 && uMaskOn > 0.5) {\n" +
            "    vec4 fg = texture2D(uTex, vUv);\n" +
            "    vec2 d = vScene - uMaskRect.xy;\n" +
            "    vec2 p = vec2(uMaskRot.x * d.x + uMaskRot.y * d.y, -uMaskRot.y * d.x + uMaskRot.x * d.y);\n" +
            "    vec2 qc = abs(p) - uMaskRect.zw;\n" +
            "    float sd = length(max(qc, 0.0)) + min(max(qc.x, qc.y), 0.0);\n" +
            "    float wd = max(uMaskRot.z * 1.2, 0.5);\n" +
            "    float ma = smoothstep(wd, -wd, sd);\n" +
            "    float ea = clamp(fg.a * ma, 0.0, 1.0);\n" +
            "    vec3 fc = fg.rgb / max(fg.a, 0.0001);\n" +
            "    vec3 base = texture2D(uBack, vScreen).rgb;\n" +
            "    vec3 res;\n" +
            "    if (uMode > 1.5) res = mix(base, blendFn(base, fc, uMode), ea);\n" +
            "    else if (uMode > 0.5) res = base + fc * ea;\n" +
            "    else res = mix(base, fc, ea);\n" +
            "    gl_FragColor = vec4(clamp(res, 0.0, 1.0), 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  if (uClipOn > 0.5) {\n" +
            "    vec2 d = vScene - uClipRect.xy;\n" +
            "    vec2 p = vec2(uClipRot.x * d.x + uClipRot.y * d.y, -uClipRot.y * d.x + uClipRot.x * d.y);\n" +
            "    vec2 qc = abs(p) - (uClipRect.zw - uClipRot.z);\n" +
            "    float dd = length(max(qc, 0.0)) + min(max(qc.x, qc.y), 0.0) - uClipRot.z;\n" +
            "    if (dd > 0.25) discard;\n" +
            "  }\n" +
            "  vec2 uv = uUv.xy + vUv * uUv.zw;\n" +
            "  if (uRep > 0.5) uv = fract(uv);\n" +
            "  vec4 c = texture2D(uTex, uv);\n" +
            "  float a = c.a;\n" +
            "  vec3 rgb = c.rgb / max(a, 0.0001);\n" +
            "  if (uUseF > 0.5) {\n" +
            "    vec4 v = vec4(rgb, 1.0);\n" +
            "    rgb = vec3(dot(uFR0, v), dot(uFR1, v), dot(uFR2, v));\n" +
            "  }\n" +
            "  rgb = clamp(rgb * uMult, 0.0, 1.0);\n" +
            "  float oa = clamp(a * uAlpha, 0.0, 1.0);\n" +
            "  if (uComposite > 0.5) {\n" +
            "    vec3 base = texture2D(uBack, vScreen).rgb;\n" +
            "    vec3 res;\n" +
            "    if (uMode > 1.5) res = mix(base, blendFn(base, rgb, uMode), oa);\n" +
            "    else if (uMode > 0.5) res = base + rgb * oa;\n" +
            "    else res = mix(base, rgb, oa);\n" +
            "    gl_FragColor = vec4(clamp(res, 0.0, 1.0), 1.0);\n" +
            "    return;\n" +
            "  }\n" +
            "  gl_FragColor = vec4(rgb * oa, oa);\n" +
            "}\n";

    private final AssetManager assets;
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surface = EGL14.EGL_NO_SURFACE;
    private Surface currentAndroidSurface;
    private boolean currentOk;
    private int width;
    private int height;

    private int program;
    private int aUnit;
    private int uCenter;
    private int uHalf;
    private int uRot;
    private int uSceneCenter;
    private int uSceneHalf;
    private int uClipOn;
    private int uClipRect;
    private int uClipRot;
    private int uAlpha;
    private int uTex;
    private int uUv;
    private int uRep;
    private int uMult;
    private int uUseF;
    private int uFR0;
    private int uFR1;
    private int uFR2;
    private int uBack;
    private int uMode;
    private int uComposite;
    private int uMaskOn;
    private int uMaskRect;
    private int uMaskRot;
    private FloatBuffer quad;

    private SceneModel loadedScene;
    private HashMap<String, Integer> texMap = new HashMap<String, Integer>();
    private HashMap<String, int[]> texSize = new HashMap<String, int[]>();
    private int blackTex;
    private int glGeneration;

    // 离屏/背景快照纹理（用于 <mask> 软边遮罩与高级混合模式）
    private int workTex;
    private int workFbo;
    private int backTex;
    private int offW;
    private int offH;
    private boolean offOk;

    public StarfallRenderer(AssetManager assets) {
        this.assets = assets;
    }

    public boolean isReady() {
        return display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT
                && surface != EGL14.EGL_NO_SURFACE && program != 0;
    }

    public void setScene(SceneModel scene) {
        if (scene != loadedScene) {
            loadedScene = scene;
            texMap = null;
        }
    }

    public boolean ensureSurface(SurfaceHolder holder) {
        if (holder == null) return false;
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) return false;
        try {
            if (display == EGL14.EGL_NO_DISPLAY) {
                initEgl();
            }
            if (display == EGL14.EGL_NO_DISPLAY) return false;
            boolean needSurface = surface == EGL14.EGL_NO_SURFACE || currentAndroidSurface != s;
            if (needSurface) {
                destroySurfaceOnly();
                int[] attribs = new int[]{EGL14.EGL_NONE};
                surface = EGL14.eglCreateWindowSurface(display, config, s, attribs, 0);
                if (surface == EGL14.EGL_NO_SURFACE) {
                    Log.e(TAG, "eglCreateWindowSurface failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
                    return false;
                }
                currentAndroidSurface = s;
                currentOk = false;
            }
            if (!currentOk) {
                if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                    Log.e(TAG, "eglMakeCurrent failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
                    destroySurfaceOnly();
                    return false;
                }
                // 明确开启 vsync 节流：120Hz 屏上由 swapBuffers 按 vsync 排帧（满帧但不会无上限空转耗电）
                EGL14.eglSwapInterval(display, 1);
                currentOk = true;
                int[] w = new int[1];
                int[] h = new int[1];
                EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, w, 0);
                EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, h, 0);
                if (w[0] != width || h[0] != height) {
                    width = w[0];
                    height = h[0];
                    Log.i(TAG, "surface " + width + "x" + height);
                    StarfallPlayer.MiLog("surface " + width + "x" + height);
                }
            }
            if (program == 0) {
                setupGl();
            }
            return program != 0 && width > 0 && height > 0;
        } catch (Throwable t) {
            Log.e(TAG, "ensureSurface error", t);
            return false;
        }
    }

    private EGLConfig config;

    private void initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) {
            Log.e(TAG, "no EGL display");
            return;
        }
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) {
            Log.e(TAG, "eglInitialize failed");
            display = EGL14.EGL_NO_DISPLAY;
            return;
        }
        int[] cfgAttribs = new int[]{
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, num, 0) || num[0] <= 0) {
            Log.e(TAG, "eglChooseConfig failed");
            destroyEgl();
            return;
        }
        config = configs[0];
        int[] ctxAttribs = new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.e(TAG, "eglCreateContext failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
            destroyEgl();
            return;
        }
        glGeneration++;
    }

    private void setupGl() {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERT);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAG);
        if (vs == 0 || fs == 0) return;
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, linked, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (linked[0] == 0) {
            Log.e(TAG, "program link failed: " + GLES20.glGetProgramInfoLog(p));
            GLES20.glDeleteProgram(p);
            return;
        }
        program = p;
        aUnit = GLES20.glGetAttribLocation(program, "aUnit");
        uCenter = GLES20.glGetUniformLocation(program, "uCenter");
        uHalf = GLES20.glGetUniformLocation(program, "uHalf");
        uRot = GLES20.glGetUniformLocation(program, "uRot");
        uSceneCenter = GLES20.glGetUniformLocation(program, "uSceneCenter");
        uSceneHalf = GLES20.glGetUniformLocation(program, "uSceneHalf");
        uClipOn = GLES20.glGetUniformLocation(program, "uClipOn");
        uClipRect = GLES20.glGetUniformLocation(program, "uClipRect");
        uClipRot = GLES20.glGetUniformLocation(program, "uClipRot");
        uAlpha = GLES20.glGetUniformLocation(program, "uAlpha");
        uTex = GLES20.glGetUniformLocation(program, "uTex");
        uBack = GLES20.glGetUniformLocation(program, "uBack");
        uUv = GLES20.glGetUniformLocation(program, "uUv");
        uRep = GLES20.glGetUniformLocation(program, "uRep");
        uMult = GLES20.glGetUniformLocation(program, "uMult");
        uUseF = GLES20.glGetUniformLocation(program, "uUseF");
        uFR0 = GLES20.glGetUniformLocation(program, "uFR0");
        uFR1 = GLES20.glGetUniformLocation(program, "uFR1");
        uFR2 = GLES20.glGetUniformLocation(program, "uFR2");
        uMode = GLES20.glGetUniformLocation(program, "uMode");
        uComposite = GLES20.glGetUniformLocation(program, "uComposite");
        uMaskOn = GLES20.glGetUniformLocation(program, "uMaskOn");
        uMaskRect = GLES20.glGetUniformLocation(program, "uMaskRect");
        uMaskRot = GLES20.glGetUniformLocation(program, "uMaskRot");
        float[] q = new float[]{-0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f};
        quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(q).position(0);
        texMap = null;
        int[] bt = new int[1];
        GLES20.glGenTextures(1, bt, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bt[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        ByteBuffer px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        px.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 255).position(0);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
        blackTex = bt[0];
        offW = 0;
        offH = 0;
        offOk = false;
        workTex = 0;
        workFbo = 0;
        backTex = 0;
    }

    private void deleteOffscreen() {
        try {
            if (workFbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{workFbo}, 0);
            if (workTex != 0) GLES20.glDeleteTextures(1, new int[]{workTex}, 0);
            if (backTex != 0) GLES20.glDeleteTextures(1, new int[]{backTex}, 0);
        } catch (Throwable ignored) {
        }
        workFbo = 0;
        workTex = 0;
        backTex = 0;
        offW = 0;
        offH = 0;
        offOk = false;
    }

    private void ensureOffscreen() {
        if (offW == width && offH == height && workFbo != 0 && workTex != 0 && backTex != 0) return;
        deleteOffscreen();
        offW = width;
        offH = height;
        if (width <= 0 || height <= 0) return;
        try {
            int[] t = new int[2];
            GLES20.glGenTextures(2, t, 0);
            backTex = t[0];
            workTex = t[1];
            for (int k = 0; k < 2; k++) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[k]);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            }
            int[] f = new int[1];
            GLES20.glGenFramebuffers(1, f, 0);
            workFbo = f[0];
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, workFbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, workTex, 0);
            offOk = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE;
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        } catch (Throwable t) {
            Log.e(TAG, "ensureOffscreen error", t);
            offOk = false;
        }
    }

    /** 把当前主帧缓冲（GL 坐标）拷到 backTex，供混合模式/遮罩合成读取背景。 */
    private void snapshotBack() {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex);
        GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "shader compile failed: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    private int loadOne(SceneModel scene, String image) {
        if (image == null || image.length() == 0) return 0;
        InputStream in = null;
        Bitmap bmp = null;
        try {
            if (scene.source != null) in = scene.source.open(image);
            else in = assets.open("starfall/" + image);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPremultiplied = true;
            bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp == null) {
                Log.e(TAG, "decode failed: " + image);
                return 0;
            }
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
            texSize.put(image, new int[]{bmp.getWidth(), bmp.getHeight()});
            return ids[0];
        } catch (Throwable t) {
            Log.e(TAG, "load texture error " + image, t);
            StarfallPlayer.MiLog("texture fail " + image + " " + t);
            return 0;
        } finally {
            if (bmp != null) bmp.recycle();
            if (in != null) {
                try { in.close(); } catch (Exception ignored) { }
            }
        }
    }

    private void loadTextures(SceneModel scene) {
        if (scene == null) return;
        if (texMap != null) {
            try {
                for (Integer id : texMap.values()) {
                    if (id != null && id != 0) {
                        GLES20.glDeleteTextures(1, new int[]{id}, 0);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        texMap = new HashMap<String, Integer>();
        texSize = new HashMap<String, int[]>();
        LinkedHashSet<String> names = new LinkedHashSet<String>();
        for (SceneModel.Layer L : scene.layers) {
            if (L.image != null && L.image.length() > 0) names.add(L.image);
            if (L.frameImages != null) {
                for (String fn : L.frameImages) if (fn != null && fn.length() > 0) names.add(fn);
            }
        }
        for (SceneModel.Emitter E : scene.emitters) {
            for (SceneModel.Cell C : E.cells) {
                if (C.image != null && C.image.length() > 0) names.add(C.image);
            }
        }
        for (String nm : names) {
            int id = loadOne(scene, nm);
            if (id != 0) texMap.put(nm, id);
        }
        loadedScene = scene;
    }

    private void setColorMatrix(float[] f) {
        if (f != null && f.length >= 20) {
            GLES20.glUniform1f(uUseF, 1f);
            GLES20.glUniform4f(uFR0, f[0], f[1], f[2], f[4]);
            GLES20.glUniform4f(uFR1, f[5], f[6], f[7], f[9]);
            GLES20.glUniform4f(uFR2, f[10], f[11], f[12], f[14]);
        } else {
            GLES20.glUniform1f(uUseF, 0f);
            GLES20.glUniform4f(uFR0, 1f, 0f, 0f, 0f);
            GLES20.glUniform4f(uFR1, 0f, 1f, 0f, 0f);
            GLES20.glUniform4f(uFR2, 0f, 0f, 1f, 0f);
        }
    }

    /** 设置当前图层四边形的位置/旋转/UV/裁剪/颜色 uniform（不含纹理绑定与混合状态）。 */
    private void setLayerUniforms(SceneModel.Layer L, float[] v, float[] clip, float alpha,
                                  float cx, float cy, float hx, float hy, float hOff, float vOff,
                                  float[] fm, float[] ff) {
        GLES20.glUniform2f(uCenter, cx, cy);
        GLES20.glUniform2f(uHalf, hx, hy);
        GLES20.glUniform1f(uRot, v[SceneModel.P_ROT]);
        GLES20.glUniform2f(uSceneCenter, v[SceneModel.P_X] + hOff, v[SceneModel.P_Y] + vOff);
        GLES20.glUniform2f(uSceneHalf, v[SceneModel.P_W], v[SceneModel.P_H]);
        if (clip != null && clip.length >= 7 && clip[6] > 0.5f && clip[2] > 0f && clip[3] > 0f) {
            GLES20.glUniform1f(uClipOn, 1f);
            GLES20.glUniform4f(uClipRect, clip[0], clip[1], clip[2] * 0.5f, clip[3] * 0.5f);
            GLES20.glUniform3f(uClipRot, (float) Math.cos(clip[4]), (float) Math.sin(clip[4]), clip[5]);
        } else {
            GLES20.glUniform1f(uClipOn, 0f);
        }
        GLES20.glUniform1f(uAlpha, alpha);
        GLES20.glUniform3f(uMult, fm[0], fm[1], fm[2]);
        setColorMatrix(ff);
        if (L.hasUv) {
            GLES20.glUniform4f(uUv, L.uv[0] + v[SceneModel.P_UVX], L.uv[1] + v[SceneModel.P_UVY], L.uv[2], L.uv[3]);
            GLES20.glUniform1f(uRep, L.urepeat ? 1f : 0f);
        } else {
            GLES20.glUniform4f(uUv, 0f, 0f, 1f, 1f);
            GLES20.glUniform1f(uRep, 0f);
        }
    }

    public void draw(SceneModel scene, float[][] vals, boolean sleeping,
                     String[] frameImgs, float[][] frameMult, float[][] frameFmat,
                     float[][] frameClip, float[][] frameMask, List<Particle> particles) {
        if (!isReady() || scene == null || vals == null) return;
        if (texMap == null || loadedScene != scene) {
            loadTextures(scene);
        }
        if (texMap == null) return;

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, width, height);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        ensureOffscreen();
        GLES20.glUseProgram(program);
        GLES20.glEnableVertexAttribArray(aUnit);
        GLES20.glVertexAttribPointer(aUnit, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glUniform1i(uTex, 0);
        GLES20.glUniform1i(uBack, 1);
        GLES20.glUniform1f(uComposite, 0f);
        GLES20.glUniform1f(uMode, 0f);
        GLES20.glUniform1f(uMaskOn, 0f);
        GLES20.glUniform1f(uClipOn, 0f);
        GLES20.glUniform2f(uSceneCenter, 0f, 0f);
        GLES20.glUniform2f(uSceneHalf, 1f, 1f);
        GLES20.glUniform4f(uClipRect, 0f, 0f, 1f, 1f);
        GLES20.glUniform3f(uClipRot, 1f, 0f, 0f);

        // cover：按屏幕与场景的较大缩放比铺满整屏（短边裁切、居中），避免长屏上下/左右黑边
        float sx = Math.max(width / scene.width, height / scene.height);
        float hOff = (width / sx - scene.width) * 0.5f;
        float vOff = (height / sx - scene.height) * 0.5f;
        float a = 2f * sx / width;
        float b = 2f * sx / height;
        float fsCx = 1f / a;             // 全屏四边形在 scene 空间的映射（用于遮罩坐标）
        float fsCy = 1f / b;
        float fsHx = 2f / a;
        float fsHy = -2f / b;

        int n = Math.min(scene.layers.size(), vals.length);
        for (int i = 0; i < n; i++) {
            SceneModel.Layer L = scene.layers.get(i);
            String img = (frameImgs != null && i < frameImgs.length && frameImgs[i] != null) ? frameImgs[i] : L.image;
            Integer texObj = img != null ? texMap.get(img) : null;
            if (texObj == null) continue;
            int tex = texObj;
            float[] v = vals[i];
            float alpha = v[SceneModel.P_OPACITY];
            if (alpha <= 0.003f) continue;
            if (alpha > 1f) alpha = 1f;
            float w = v[SceneModel.P_W];
            float h = v[SceneModel.P_H];
            if (w <= 0f || h <= 0f) continue;

            float cx = a * (v[SceneModel.P_X] + hOff) - 1f;
            float cy = 1f - b * (v[SceneModel.P_Y] + vOff);
            float hx = a * w;
            float hy = b * h;
            float[] clip = (frameClip != null && i < frameClip.length) ? frameClip[i] : null;
            float[] fm = (frameMult != null && i < frameMult.length) ? frameMult[i] : L.mult;
            float[] ff = (frameFmat != null && i < frameFmat.length) ? frameFmat[i] : L.fmat;
            int mode = L.blendMode;
            float[] mk = (frameMask != null && i < frameMask.length) ? frameMask[i] : null;
            boolean useMask = L.hasMask && mk != null && mk.length >= 7 && mk[6] > 0.5f
                    && mk[2] > 0.5f && mk[3] > 0.5f && offOk && workFbo != 0 && backTex != 0 && workTex != 0;
            boolean adv = mode >= 2;

            if (useMask) {
                // 1) 图层先离屏画到 workTex（清为透明，保留预乘 RGBA）
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, workFbo);
                GLES20.glViewport(0, 0, width, height);
                GLES20.glDisable(GLES20.GL_BLEND);
                GLES20.glClearColor(0f, 0f, 0f, 0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                setLayerUniforms(L, v, clip, alpha, cx, cy, hx, hy, hOff, vOff, fm, ff);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                // 2) 回主画面并快照当前背景
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                GLES20.glViewport(0, 0, width, height);
                snapshotBack();
                // 3) 全屏合成：workTex × 软边圆角遮罩，按透明度与混合模式叠到背景快照上
                GLES20.glEnable(GLES20.GL_BLEND);
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ZERO);
                GLES20.glUniform2f(uCenter, 0f, 0f);
                GLES20.glUniform2f(uHalf, 2f, 2f);
                GLES20.glUniform1f(uRot, 0f);
                GLES20.glUniform2f(uSceneCenter, fsCx, fsCy);
                GLES20.glUniform2f(uSceneHalf, fsHx, fsHy);
                GLES20.glUniform1f(uClipOn, 0f);
                GLES20.glUniform4f(uUv, 0f, 0f, 1f, 1f);
                GLES20.glUniform1f(uRep, 0f);
                GLES20.glUniform1f(uAlpha, 1f);
                GLES20.glUniform3f(uMult, 1f, 1f, 1f);
                setColorMatrix(null);
                GLES20.glUniform1f(uComposite, 1f);
                GLES20.glUniform1f(uMode, adv ? (float) mode : (L.blendAdd ? 1f : 0f));
                GLES20.glUniform1f(uMaskOn, 1f);
                GLES20.glUniform4f(uMaskRect, mk[0], mk[1], mk[2] * 0.5f, mk[3] * 0.5f);
                GLES20.glUniform3f(uMaskRot, (float) Math.cos(mk[4]), (float) Math.sin(mk[4]), mk[5]);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, workTex);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glUniform1f(uComposite, 0f);
                GLES20.glUniform1f(uMaskOn, 0f);
                GLES20.glUniform1f(uMode, 0f);
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                continue;
            }
            if (adv) {
                // 高级混合模式：快照背景，图层四边形直接与背景快照混合并写出不透明结果
                snapshotBack();
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ZERO);
                setLayerUniforms(L, v, clip, alpha, cx, cy, hx, hy, hOff, vOff, fm, ff);
                GLES20.glUniform1f(uComposite, 1f);
                GLES20.glUniform1f(uMode, (float) mode);
                GLES20.glUniform1f(uMaskOn, 0f);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backTex);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glUniform1f(uComposite, 0f);
                GLES20.glUniform1f(uMode, 0f);
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                continue;
            }
            // 普通 / 叠加（add）直接按预乘混合绘制
            GLES20.glBlendFunc(GLES20.GL_ONE, L.blendAdd ? GLES20.GL_ONE : GLES20.GL_ONE_MINUS_SRC_ALPHA);
            setLayerUniforms(L, v, clip, alpha, cx, cy, hx, hy, hOff, vOff, fm, ff);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        // ---- 粒子 ----
        if (particles != null && !particles.isEmpty()) {
            GLES20.glUniform1f(uClipOn, 0f);
            GLES20.glUniform1f(uComposite, 0f);
            GLES20.glUniform1f(uMaskOn, 0f);
            GLES20.glUniform1f(uMode, 0f);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glUniform4f(uUv, 0f, 0f, 1f, 1f);
            GLES20.glUniform1f(uRep, 0f);
            setColorMatrix(null);
            for (int pi = 0; pi < particles.size(); pi++) {
                Particle p = particles.get(pi);
                if (p.alpha <= 0.003f) continue;
                Integer texObj = p.image != null ? texMap.get(p.image) : null;
                if (texObj == null) continue;
                int[] sz = texSize.get(p.image);
                if (sz == null) continue;
                float pw = sz[0] * p.scale;
                float ph = sz[1] * p.scale;
                if (pw <= 0.1f || ph <= 0.1f) continue;
                float cx = a * (p.x + hOff) - 1f;
                float cy = 1f - b * (p.y + vOff);
                GLES20.glUniform2f(uCenter, cx, cy);
                GLES20.glUniform2f(uHalf, a * pw, b * ph);
                GLES20.glUniform1f(uRot, -p.rot);
                GLES20.glUniform1f(uAlpha, p.alpha);
                if (p.color != null && p.color.length >= 3) GLES20.glUniform3f(uMult, p.color[0], p.color[1], p.color[2]);
                else GLES20.glUniform3f(uMult, 1f, 1f, 1f);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texObj);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            }
        }
        // AOD / 息屏态：在画面上叠一层黑色遮罩（仅当场景显式配置 sleepDim）
        if (sleeping && scene.sleepDim > 0.01f && blackTex != 0) {
            GLES20.glUniform1f(uClipOn, 0f);
            float dim = scene.sleepDim;
            if (dim > 0.99f) dim = 0.99f;
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glUniform2f(uCenter, 0f, 0f);
            GLES20.glUniform2f(uHalf, 2f, 2f);
            GLES20.glUniform1f(uRot, 0f);
            GLES20.glUniform1f(uAlpha, dim);
            GLES20.glUniform4f(uUv, 0f, 0f, 1f, 1f);
            GLES20.glUniform1f(uRep, 0f);
            GLES20.glUniform3f(uMult, 1f, 1f, 1f);
            setColorMatrix(null);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blackTex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        GLES20.glDisableVertexAttribArray(aUnit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
    }

    public boolean swapBuffers() {
        if (display == EGL14.EGL_NO_DISPLAY || surface == EGL14.EGL_NO_SURFACE) return false;
        try {
            if (!EGL14.eglSwapBuffers(display, surface)) {
                Log.w(TAG, "eglSwapBuffers failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void destroySurfaceOnly() {
        if (surface != EGL14.EGL_NO_SURFACE && display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
        }
        surface = EGL14.EGL_NO_SURFACE;
        currentAndroidSurface = null;
        currentOk = false;
    }

    private void destroyEgl() {
        destroySurfaceOnly();
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglTerminate(display);
        }
        display = EGL14.EGL_NO_DISPLAY;
        context = EGL14.EGL_NO_CONTEXT;
        program = 0;
        texMap = null;
        width = 0;
        height = 0;
        workFbo = 0;
        workTex = 0;
        backTex = 0;
        offW = 0;
        offH = 0;
        offOk = false;
    }

    /** Called when swap failed: drop the window surface, keep GL context/textures if possible. */
    public void recoverFromSwapFailure() {
        try {
            destroySurfaceOnly();
        } catch (Throwable ignored) {
        }
    }

    public void release() {
        try {
            if (texMap != null && display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE) {
                for (Integer id : texMap.values()) {
                    if (id != null && id != 0) GLES20.glDeleteTextures(1, new int[]{id}, 0);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (blackTex != 0 && display != EGL14.EGL_NO_DISPLAY && surface != EGL14.EGL_NO_SURFACE) {
                GLES20.glDeleteTextures(1, new int[]{blackTex}, 0);
            }
            blackTex = 0;
            deleteOffscreen();
            if (program != 0 && display != EGL14.EGL_NO_DISPLAY && surface != EGL14.EGL_NO_SURFACE) {
                GLES20.glDeleteProgram(program);
            }
        } catch (Throwable ignored) {
        }
        destroyEgl();
    }

    public int getGeneration() {
        return glGeneration;
    }
}
