package com.swp.starfall.scene.player;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;

/** Lightweight scene description parsed from assets/starfall/scene.json. */
public final class SceneModel {
    public static final int LOCK = 0;
    public static final int UNLOCK = 1;
    public static final int SLEEP = 2;

    public static final int P_X = 0;
    public static final int P_Y = 1;
    public static final int P_ROT = 2;
    public static final int P_W = 3;
    public static final int P_H = 4;
    public static final int P_OPACITY = 5;
    public static final int P_UVX = 6;
    public static final int P_UVY = 7;
    public static final int NP = 8;

    /** 混合模式编号（与工坊 style_studio.html 导出的 "blend" 字符串对应） */
    public static final int BL_NORMAL = 0;
    public static final int BL_ADD = 1;
    public static final int BL_OVERLAY = 2;
    public static final int BL_SOFT_LIGHT = 3;
    public static final int BL_HARD_LIGHT = 4;
    public static final int BL_MULTIPLY = 5;
    public static final int BL_SCREEN = 6;
    public static final int BL_DARKEN = 7;
    public static final int BL_LIGHTEN = 8;
    public static final int BL_DIFFERENCE = 9;
    public static final int BL_EXCLUSION = 10;
    public static final int BL_COLOR_DODGE = 11;
    public static final int BL_COLOR_BURN = 12;

    public static final class Loop {
        public int prop;
        public float[] values;
        public float duration;
        public boolean autoreverse;
        public int timing; // 0 linear, 1 easeIn, 2 easeInOut, 3 easeOut, 4 step
        public float begin;
        public boolean once;
        public float[] keyTimes;
        public int state = -1;       // 归属状态（LOCK/UNLOCK/SLEEP），-1 表示常驻
        public int count = 0;        // >0: 播放次数（含 1）；0 表示无限循环
        public boolean hold;         // count 次播完后停在末帧（fillMode forwards/both）
        public boolean fillBehind;   // begin 前先显示首帧（fillMode backwards/both）
    }

    public static final class Layer {
        public String id;
        public String image;
        public float[] base = new float[NP];
        public float[][] states = new float[3][NP];
        public Loop[] loops = new Loop[0];
        public float parallaxX;
        public float parallaxY;
        public boolean blendAdd;
        public int blendMode = 0;          // 0 normal, 1 add, 2 overlay ... 12 color-burn
        public float[] mult = new float[]{1f, 1f, 1f};
        public float[][] stateMult = new float[3][];
        public float[] fmat;               // 20 floats, base filter matrix (nullable)
        public float[][] stateFmat = new float[3][]; // nullable entries
        public float[] uv = new float[]{0f, 0f, 1f, 1f};
        public boolean hasUv;
        public boolean urepeat;
        public String[] frameImages;       // nullable
        public float frameDuration;
        public boolean frameAuto;
        public float frameBegin;
        public boolean scrub;
        public float[] stateT;             // per state clock (seconds), nullable
        public boolean hasClip;            // 最内层 masksToBounds 裁剪（圆角矩形/圆形遮罩）
        public float[] clipBase = new float[]{0f, 0f, 0f, 0f, 0f, 0f}; // x,y,w,h,rot,r（场景坐标）
        public float[][] clipStates = new float[3][6];
        public boolean hasMask;            // 组的 <mask> 软边圆角矩形遮挡（x,y,w,h,rot,blur）
        public float[] maskBase = new float[]{0f, 0f, 0f, 0f, 0f, 0f};
        public float[][] maskStates = new float[3][6];
    }

    public static final class Cell {
        public String image;
        public String name = "";
        public float birthRate = 1f, lifetime = 1f, lifetimeRange = 0f;
        public float velocity = 0f, velocityRange = 0f;
        public float emissionLatitude = 0f, emissionLongitude = 0f, emissionRange = 0f;
        public float spin = 0f, spinRange = 0f;
        public float scale = 1f, scaleRange = 0f, scaleSpeed = 0f;
        public float alphaSpeed = 0f, alphaRange = 0f;
        public float xAcceleration = 0f, yAcceleration = 0f;
        public float rotation = 0f, rotationRange = 0f;
        public float contentsScale = 1f;
        public float[] color; // nullable rgb 0..1
    }

    public static final class Emitter {
        public String id;
        public String name;
        public float x, y, w, h, opacity = 1f, rot;
        public boolean shapeRect;
        public boolean scrub;
        public float[] stateT;
        public float[] stateX = new float[3];
        public float[] stateY = new float[3];
        public float[] stateOpacity = new float[3];
        public boolean[] hasX = new boolean[3];
        public boolean[] hasY = new boolean[3];
        public boolean[] hasOpacity = new boolean[3];
        public HashMap<String, Float>[] stateCells = new HashMap[3];
        public Cell[] cells = new Cell[0];
    }

    public final List<Layer> layers = new ArrayList<Layer>();
    public final List<Emitter> emitters = new ArrayList<Emitter>();
    /** 该场景对应的资源读取器（assets 或外部样式目录），渲染器加载贴图时使用。 */
    public SceneSource source;
    public float width = 390f;
    public float height = 844f;
    public float springDamping = 28f;
    public float springMass = 1f;
    public float springStiffness = 300f;
    public float springDuration = 0.85f;
    public float sleepDim = 0.0f;
    public boolean hasLoops = false;
    /** 场景是否有持续动画（循环 / 逐帧 / 发射器 / 帧图），决定静止后是否降帧。 */
    public boolean hasMotion = false;
    /** 是否存在视差图层（px/py != 0）：决定是否需要加速度传感器（无则完全注销，省电）。 */
    public boolean hasParallax = false;

    public static SceneModel parse(byte[] data) throws Exception {
        JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
        SceneModel m = new SceneModel();
        m.width = (float) root.optDouble("width", 390.0);
        m.height = (float) root.optDouble("height", 844.0);
        m.sleepDim = (float) root.optDouble("sleepDim", 0.0);
        JSONObject trans = root.optJSONObject("transition");
        if (trans != null) {
            m.springDamping = (float) trans.optDouble("damping", m.springDamping);
            m.springMass = (float) trans.optDouble("mass", m.springMass);
            m.springStiffness = (float) trans.optDouble("stiffness", m.springStiffness);
            m.springDuration = (float) trans.optDouble("duration", m.springDuration);
        }
        JSONArray arr = root.optJSONArray("layers");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Layer L = new Layer();
                L.id = o.optString("id", "layer" + i);
                L.image = o.optString("image", "");
                L.base[P_X] = (float) o.optDouble("x", 0);
                L.base[P_Y] = (float) o.optDouble("y", 0);
                L.base[P_ROT] = (float) o.optDouble("rot", 0);
                L.base[P_W] = (float) o.optDouble("w", 0);
                L.base[P_H] = (float) o.optDouble("h", 0);
                L.base[P_OPACITY] = (float) o.optDouble("opacity", 1.0);
                L.base[P_UVX] = 0f;
                L.base[P_UVY] = 0f;
                L.parallaxX = (float) o.optDouble("px", 0);
                L.parallaxY = (float) o.optDouble("py", 0);
                if (L.parallaxX != 0f || L.parallaxY != 0f) m.hasParallax = true;
                L.blendMode = blendModeIndex(o.optString("blend", ""));
                L.blendAdd = (L.blendMode == BL_ADD);
                float[] bm = readFloats(o.optJSONArray("mult"));
                if (bm != null && bm.length >= 3) {
                    L.mult = new float[]{bm[0], bm[1], bm[2]};
                }
                float[] bf = readFloats(o.optJSONArray("fmat"));
                if (bf != null && bf.length >= 20) L.fmat = bf;
                float[] buv = readFloats(o.optJSONArray("uv"));
                if (buv != null && buv.length >= 4) {
                    L.hasUv = true;
                    L.uv = new float[]{buv[0], buv[1], buv[2], buv[3]};
                }
                L.urepeat = o.optBoolean("urepeat", false);
                JSONObject fr = o.optJSONObject("frames");
                if (fr != null) {
                    JSONArray fi = fr.optJSONArray("images");
                    if (fi != null && fi.length() > 1) {
                        L.frameImages = new String[fi.length()];
                        for (int k = 0; k < fi.length(); k++) L.frameImages[k] = fi.optString(k, "");
                        L.frameDuration = (float) fr.optDouble("duration", 1.0);
                        L.frameAuto = fr.optBoolean("autoreverse", false);
                        L.frameBegin = (float) fr.optDouble("begin", 0.0);
                        m.hasMotion = true;
                    }
                }
                L.scrub = o.optBoolean("scrub", false);
                float[] stt = readFloats(o.optJSONArray("stateT"));
                if (stt != null && stt.length >= 3) L.stateT = stt;
                JSONArray cla = o.optJSONArray("clips");
                if (cla != null && cla.length() > 0) {
                    JSONObject co = cla.optJSONObject(cla.length() - 1);
                    if (co != null) {
                        L.hasClip = true;
                        readClipInto(co, L.clipBase);
                        for (int s = 0; s < 3; s++) System.arraycopy(L.clipBase, 0, L.clipStates[s], 0, 6);
                        JSONObject cst = co.optJSONObject("states");
                        if (cst != null) {
                            applyClipState(cst.optJSONObject("Locked"), L.clipStates[LOCK]);
                            applyClipState(cst.optJSONObject("Unlock"), L.clipStates[UNLOCK]);
                            applyClipState(cst.optJSONObject("Sleep"), L.clipStates[SLEEP]);
                        }
                    }
                }

                JSONObject mko = o.optJSONObject("mask");
                if (mko != null) {
                    L.hasMask = true;
                    readMaskInto(mko, L.maskBase);
                    for (int s = 0; s < 3; s++) System.arraycopy(L.maskBase, 0, L.maskStates[s], 0, 6);
                    JSONObject mst = mko.optJSONObject("states");
                    if (mst != null) {
                        applyMaskState(mst.optJSONObject("Locked"), L.maskStates[LOCK]);
                        applyMaskState(mst.optJSONObject("Unlock"), L.maskStates[UNLOCK]);
                        applyMaskState(mst.optJSONObject("Sleep"), L.maskStates[SLEEP]);
                    }
                }
                JSONObject st = o.optJSONObject("states");
                for (int s = 0; s < 3; s++) {
                    System.arraycopy(L.base, 0, L.states[s], 0, NP);
                }
                if (st != null) {
                    applyState(st.optJSONObject("Locked"), L.states[LOCK], L, LOCK);
                    applyState(st.optJSONObject("Unlock"), L.states[UNLOCK], L, UNLOCK);
                    applyState(st.optJSONObject("Sleep"), L.states[SLEEP], L, SLEEP);
                }

                JSONArray loops = o.optJSONArray("loops");
                if (loops != null && loops.length() > 0) {
                    List<Loop> list = new ArrayList<Loop>();
                    for (int j = 0; j < loops.length(); j++) {
                        JSONObject lo = loops.getJSONObject(j);
                        Loop lp = new Loop();
                        String prop = lo.optString("prop", "");
                        if ("x".equals(prop)) lp.prop = P_X;
                        else if ("y".equals(prop)) lp.prop = P_Y;
                        else if ("rot".equals(prop)) lp.prop = P_ROT;
                        else if ("w".equals(prop)) lp.prop = P_W;
                        else if ("h".equals(prop)) lp.prop = P_H;
                        else if ("opacity".equals(prop)) lp.prop = P_OPACITY;
                        else if ("uvx".equals(prop)) lp.prop = P_UVX;
                        else if ("uvy".equals(prop)) lp.prop = P_UVY;
                        else continue;
                        JSONArray va = lo.optJSONArray("values");
                        if (va == null || va.length() == 0) continue;
                        lp.values = new float[va.length()];
                        for (int k = 0; k < va.length(); k++) lp.values[k] = (float) va.optDouble(k, 0);
                        lp.duration = (float) lo.optDouble("duration", 1.0);
                        if (lp.duration <= 0.001f) continue;
                        lp.autoreverse = lo.optBoolean("autoreverse", false);
                        lp.begin = (float) lo.optDouble("begin", 0.0);
                        lp.once = lo.optBoolean("once", false);
                        lp.state = stateIndex(lo.optString("st", ""));
                        lp.count = lo.optInt("count", 0);
                        lp.hold = lo.optBoolean("hold", false);
                        lp.fillBehind = lo.optBoolean("fillBehind", false);
                        lp.keyTimes = readFloats(lo.optJSONArray("keyTimes"));
                        String timing = lo.optString("timing", "linear").toLowerCase();
                        if (timing.contains("step") || timing.contains("discrete")) lp.timing = 4;
                        else if (timing.contains("easeinout")) lp.timing = 2;
                        else if (timing.contains("easein")) lp.timing = 1;
                        else if (timing.contains("easeout")) lp.timing = 3;
                        else lp.timing = 0;
                        list.add(lp);
                    }
                    if (!list.isEmpty()) {
                        L.loops = list.toArray(new Loop[0]);
                        m.hasLoops = true;
                        m.hasMotion = true;
                    }
                }
                m.layers.add(L);
            }
        }
        // ---- emitters ----
        JSONArray ea = root.optJSONArray("emitters");
        if (ea != null) {
            for (int i = 0; i < ea.length(); i++) {
                JSONObject eo = ea.getJSONObject(i);
                Emitter E = new Emitter();
                E.id = eo.optString("id", "em" + i);
                E.name = eo.optString("name", "");
                E.x = (float) eo.optDouble("x", 0);
                E.y = (float) eo.optDouble("y", 0);
                E.w = (float) eo.optDouble("w", 0);
                E.h = (float) eo.optDouble("h", 0);
                E.opacity = (float) eo.optDouble("opacity", 1.0);
                E.rot = (float) eo.optDouble("rot", 0.0);
                E.shapeRect = "rect".equalsIgnoreCase(eo.optString("shape", "point"));
                E.scrub = eo.optBoolean("scrub", false);
                float[] stt = readFloats(eo.optJSONArray("stateT"));
                if (stt != null && stt.length >= 3) E.stateT = stt;
                for (int s = 0; s < 3; s++) {
                    E.stateX[s] = E.x;
                    E.stateY[s] = E.y;
                    E.stateOpacity[s] = E.opacity;
                }
                JSONArray cells = eo.optJSONArray("cells");
                if (cells != null) {
                    List<Cell> cl = new ArrayList<Cell>();
                    for (int c = 0; c < cells.length(); c++) {
                        JSONObject co = cells.getJSONObject(c);
                        Cell C = new Cell();
                        C.image = co.optString("image", "");
                        if (C.image.length() == 0) continue;
                        C.name = co.optString("name", "");
                        C.birthRate = (float) co.optDouble("birthRate", 1);
                        C.lifetime = (float) co.optDouble("lifetime", 1);
                        C.lifetimeRange = (float) co.optDouble("lifetimeRange", 0);
                        C.velocity = (float) co.optDouble("velocity", 0);
                        C.velocityRange = (float) co.optDouble("velocityRange", 0);
                        C.emissionLatitude = (float) co.optDouble("emissionLatitude", 0);
                        C.emissionLongitude = (float) co.optDouble("emissionLongitude", 0);
                        C.emissionRange = (float) co.optDouble("emissionRange", 0);
                        C.spin = (float) co.optDouble("spin", 0);
                        C.spinRange = (float) co.optDouble("spinRange", 0);
                        C.scale = (float) co.optDouble("scale", 1);
                        C.scaleRange = (float) co.optDouble("scaleRange", 0);
                        C.scaleSpeed = (float) co.optDouble("scaleSpeed", 0);
                        C.alphaSpeed = (float) co.optDouble("alphaSpeed", 0);
                        C.alphaRange = (float) co.optDouble("alphaRange", 0);
                        C.xAcceleration = (float) co.optDouble("xAcceleration", 0);
                        C.yAcceleration = (float) co.optDouble("yAcceleration", 0);
                        C.rotation = (float) co.optDouble("rotation", 0);
                        C.rotationRange = (float) co.optDouble("rotationRange", 0);
                        C.contentsScale = (float) co.optDouble("contentsScale", 1);
                        float[] col = readFloats(co.optJSONArray("color"));
                        if (col != null && col.length >= 3) C.color = new float[]{col[0], col[1], col[2]};
                        cl.add(C);
                    }
                    E.cells = cl.toArray(new Cell[0]);
                }
                JSONObject est = eo.optJSONObject("states");
                if (est != null) {
                    for (int s = 0; s < 3; s++) {
                        String sn = s == 0 ? "Locked" : (s == 1 ? "Unlock" : "Sleep");
                        JSONObject so = est.optJSONObject(sn);
                        if (so == null) continue;
                        if (so.has("x")) { E.hasX[s] = true; E.stateX[s] = (float) so.optDouble("x", E.x); }
                        if (so.has("y")) { E.hasY[s] = true; E.stateY[s] = (float) so.optDouble("y", E.y); }
                        if (so.has("opacity")) { E.hasOpacity[s] = true; E.stateOpacity[s] = (float) so.optDouble("opacity", E.opacity); }
                        JSONObject cm = so.optJSONObject("cells");
                        if (cm != null) {
                            HashMap<String, Float> hm = new HashMap<String, Float>();
                            Iterator<String> it = cm.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                hm.put(k, (float) cm.optDouble(k, 0));
                            }
                            E.stateCells[s] = hm;
                        }
                    }
                }
                if (E.cells.length > 0) {
                    m.emitters.add(E);
                    m.hasMotion = true;
                }
            }
        }
        return m;
    }

    private static float[] readFloats(JSONArray a) {
        if (a == null) return null;
        float[] f = new float[a.length()];
        for (int i = 0; i < a.length(); i++) f[i] = (float) a.optDouble(i, 0);
        return f;
    }

    private static void applyState(JSONObject o, float[] out, Layer L, int si) {
        if (o == null) return;
        if (o.has("x")) out[P_X] = (float) o.optDouble("x", out[P_X]);
        if (o.has("y")) out[P_Y] = (float) o.optDouble("y", out[P_Y]);
        if (o.has("rot")) out[P_ROT] = (float) o.optDouble("rot", out[P_ROT]);
        if (o.has("w")) out[P_W] = (float) o.optDouble("w", out[P_W]);
        if (o.has("h")) out[P_H] = (float) o.optDouble("h", out[P_H]);
        if (o.has("opacity")) out[P_OPACITY] = (float) o.optDouble("opacity", out[P_OPACITY]);
        if (o.has("uvx")) out[P_UVX] = (float) o.optDouble("uvx", out[P_UVX]);
        if (o.has("uvy")) out[P_UVY] = (float) o.optDouble("uvy", out[P_UVY]);
        float[] m = readFloats(o.optJSONArray("mult"));
        if (m != null && m.length >= 3) L.stateMult[si] = new float[]{m[0], m[1], m[2]};
        float[] f = readFloats(o.optJSONArray("fmat"));
        if (f != null && f.length >= 20){
            if (si == SLEEP) f = neutralSleepFmat(f);
            L.stateFmat[si] = f;
        }
    }

    /**
     * iOS 原生壁纸 Sleep（息屏/AOD）状态的色矩阵多为“亮度化 + 单通道强偏置”（标准矩阵蓝通道偏置 +0.928），
     * 字面套用会让息屏画面整体偏蓝；对三行 RGB 系数相同、通道偏置差 > 0.25 的矩阵，偏置统一取中位数（中性变暗）。
     * 与工坊 extract 阶段 cmNeutralSleep 规则一致，便于旧导出包同样生效。
     */
    private static float[] neutralSleepFmat(float[] m) {
        for (int c = 0; c < 4; c++) {
            if (Math.abs(m[c] - m[5 + c]) > 1e-4f || Math.abs(m[c] - m[10 + c]) > 1e-4f) return m;
        }
        float b0 = m[4], b1 = m[9], b2 = m[14];
        float mx = Math.max(b0, Math.max(b1, b2)), mn = Math.min(b0, Math.min(b1, b2));
        if (mx - mn <= 0.25f) return m;
        float med = b0 + b1 + b2 - mx - mn;
        float[] out = m.clone();
        out[4] = med; out[9] = med; out[14] = med;
        return out;
    }

    /** Normalized damped-spring response in [0..1] (can overshoot 1 slightly). */
    public static float springEase(float p, float c, float mass, float k, float duration) {
        if (p <= 0f) return 0f;
        if (p >= 1f) return 1f;
        float t = p * duration;
        if (mass <= 0f) mass = 1f;
        if (k <= 0f) return p;
        float w0 = (float) Math.sqrt(k / mass);
        float zeta = c / (2f * (float) Math.sqrt(k * mass));
        if (zeta < 0.999f) {
            float wd = w0 * (float) Math.sqrt(1f - zeta * zeta);
            double decay = Math.exp(-zeta * w0 * t);
            return 1f - (float) (decay * (Math.cos(wd * t) + (zeta * w0 / wd) * Math.sin(wd * t)));
        }
        return 1f - (float) (Math.exp(-w0 * t) * (1f + w0 * t));
    }

    private static void readClipInto(JSONObject o, float[] dst) {
        dst[0] = (float) o.optDouble("x", 0);
        dst[1] = (float) o.optDouble("y", 0);
        dst[2] = (float) o.optDouble("w", 0);
        dst[3] = (float) o.optDouble("h", 0);
        dst[4] = (float) o.optDouble("rot", 0);
        dst[5] = (float) o.optDouble("r", 0);
    }

    private static void applyClipState(JSONObject o, float[] dst) {
        if (o == null) return;
        if (o.has("x")) dst[0] = (float) o.optDouble("x", dst[0]);
        if (o.has("y")) dst[1] = (float) o.optDouble("y", dst[1]);
        if (o.has("w")) dst[2] = (float) o.optDouble("w", dst[2]);
        if (o.has("h")) dst[3] = (float) o.optDouble("h", dst[3]);
        if (o.has("rot")) dst[4] = (float) o.optDouble("rot", dst[4]);
        if (o.has("r")) dst[5] = (float) o.optDouble("r", dst[5]);
    }

    private static int blendModeIndex(String s) {
        if (s == null) return BL_NORMAL;
        s = s.trim().toLowerCase();
        if (s.length() == 0 || "normal".equals(s) || "source-over".equals(s)) return BL_NORMAL;
        if ("add".equals(s) || "pluslighter".equals(s) || "plus-lighter".equals(s)) return BL_ADD;
        if (s.indexOf("overlay") >= 0) return BL_OVERLAY;
        if (s.indexOf("soft") >= 0) return BL_SOFT_LIGHT;
        if (s.indexOf("hard") >= 0) return BL_HARD_LIGHT;
        if (s.indexOf("multiply") >= 0) return BL_MULTIPLY;
        if (s.indexOf("screen") >= 0) return BL_SCREEN;
        if (s.indexOf("darken") >= 0) return BL_DARKEN;
        if (s.indexOf("lighten") >= 0) return BL_LIGHTEN;
        if (s.indexOf("difference") >= 0) return BL_DIFFERENCE;
        if (s.indexOf("exclusion") >= 0) return BL_EXCLUSION;
        if (s.indexOf("dodge") >= 0) return BL_COLOR_DODGE;
        if (s.indexOf("burn") >= 0) return BL_COLOR_BURN;
        return BL_NORMAL;
    }

    private static void readMaskInto(JSONObject o, float[] dst) {
        dst[0] = (float) o.optDouble("x", 0);
        dst[1] = (float) o.optDouble("y", 0);
        dst[2] = (float) o.optDouble("w", 0);
        dst[3] = (float) o.optDouble("h", 0);
        dst[4] = (float) o.optDouble("rot", 0);
        dst[5] = (float) o.optDouble("blur", 0);
    }

    private static void applyMaskState(JSONObject o, float[] dst) {
        if (o == null) return;
        if (o.has("x")) dst[0] = (float) o.optDouble("x", dst[0]);
        if (o.has("y")) dst[1] = (float) o.optDouble("y", dst[1]);
        if (o.has("w")) dst[2] = (float) o.optDouble("w", dst[2]);
        if (o.has("h")) dst[3] = (float) o.optDouble("h", dst[3]);
        if (o.has("rot")) dst[4] = (float) o.optDouble("rot", dst[4]);
        if (o.has("blur")) dst[5] = (float) o.optDouble("blur", dst[5]);
    }

    private static int stateIndex(String name) {
        if (name == null) return -1;
        if ("Locked".equalsIgnoreCase(name)) return LOCK;
        if ("Unlock".equalsIgnoreCase(name)) return UNLOCK;
        if ("Sleep".equalsIgnoreCase(name)) return SLEEP;
        return -1;
    }

    public static float loopValue(Loop lp, double nowSeconds) {
        int n = lp.values.length;
        if (n == 0) return 0f;
        if (n == 1) return lp.values[0];
        double dur = lp.duration > 0.001f ? lp.duration : 1.0;
        double tt = nowSeconds + lp.begin;
        double cycle = dur * (lp.autoreverse ? 2.0 : 1.0);
        double u = 0;
        boolean skip = false;
        if (lp.count > 0) {
            double total = cycle * lp.count;
            if (tt <= 0) {
                if (lp.fillBehind) u = 0;
                else skip = true;
            } else if (tt >= total) {
                if (lp.hold) u = lp.autoreverse ? 0 : 1;
                else skip = true;
            } else {
                double ph0 = tt % cycle;
                u = ph0 / dur;
                if (lp.autoreverse && u > 1.0) u = 2.0 - u;
            }
        } else if (lp.once) {
            if (tt <= 0) u = 0;
            else if (tt >= cycle) u = lp.autoreverse ? 0 : 1;
            else {
                u = (tt % cycle) / dur;
                if (lp.autoreverse && u > 1.0) u = 2.0 - u;
            }
        } else {
            double ph = tt % cycle;
            if (ph < 0) ph += cycle;
            if (tt < 0) ph = 0;
            u = ph / dur;
            if (lp.autoreverse) {
                if (u > 1.0) u = 2.0 - u;
            } else {
                u = u - Math.floor(u);
            }
        }
        if (skip) return 0f;
        float[] kt = lp.keyTimes;
        if (lp.timing == 4) {
            if (kt != null && kt.length == n) {
                int idx = 0;
                for (int i = 0; i < n; i++) {
                    if (u >= kt[i] - 1e-5) idx = i;
                }
                return lp.values[idx];
            }
            int si = (int) Math.floor(u * n);
            if (si >= n) si = n - 1;
            if (si < 0) si = 0;
            return lp.values[si];
        }
        if (kt != null && kt.length == n) {
            if (u <= kt[0]) return lp.values[0];
            for (int i = 0; i < n - 1; i++) {
                if (u <= kt[i + 1]) {
                    double span = Math.max(1e-6, kt[i + 1] - kt[i]);
                    double fr = (u - kt[i]) / span;
                    return (float) (lp.values[i] + (lp.values[i + 1] - lp.values[i]) * fr);
                }
            }
            return lp.values[n - 1];
        }
        float eased;
        switch (lp.timing) {
            case 1: eased = (float) (u * u); break;
            case 2: eased = (float) (u * u * (3.0 - 2.0 * u)); break;
            case 3: eased = (float) (1.0 - (1.0 - u) * (1.0 - u)); break;
            default: eased = (float) u; break;
        }
        float f = eased * (n - 1);
        int i0 = (int) Math.floor(f);
        if (i0 >= n - 1) return lp.values[n - 1];
        if (i0 < 0) return lp.values[0];
        float frac = f - i0;
        return lp.values[i0] + (lp.values[i0 + 1] - lp.values[i0]) * frac;
    }
}
