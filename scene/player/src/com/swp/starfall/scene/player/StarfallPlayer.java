package com.swp.starfall.scene.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.AssetManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;

import com.xiaomi.filamentplayer.FilamentPlayer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Replacement FilamentPlayer for the Starfall super-wallpaper scene.
 * Renders iOS LayeredAnimation (.tendies) ported scenes with GLES2 and drives
 * Lock/Unlock/AOD transitions from the MIUI super-wallpaper state messages.
 */
public class StarfallPlayer extends FilamentPlayer implements SensorEventListener {
    private static final String TAG = "StarfallPlayer";
    private static final String ACTION_RELOAD = "com.swp.starfall.scene.action.RELOAD_STYLE";
    private static final String ACTION_SPEED = "com.swp.starfall.scene.action.RELOAD_SPEED";
    /** 同一进程里的播放器实例（正式壁纸 + 预览），样式切换时一起热重载。 */
    private static final CopyOnWriteArrayList<StarfallPlayer> INSTANCES = new CopyOnWriteArrayList<StarfallPlayer>();
    private static volatile boolean reloadReceiverRegistered;

    private static final int MSG_NONE = 0;

    // Do NOT use inline initializers for these fields: onInit() runs inside super() before subclass field init.
    private Object lock;
    private Context appContext;
    private volatile SurfaceHolder holder;
    private volatile boolean running;
    private volatile boolean active;
    private volatile boolean dirty;
    private Thread renderThread;
    private StarfallRenderer renderer;

    private volatile SceneModel scene;
    private float[][] fromVals;
    private float[][] toVals;
    private float[][] frameVals;
    private String[] frameImgs;
    private float[][] frameClip;
    private float[][] frameMask;
    private float[][] frameMult;
    private float[][] frameFmat;
    private double[] stateEnterClock;
    private int fromState = SceneModel.LOCK;
    private final java.util.List<StarfallRenderer.Particle> particles = new java.util.ArrayList<StarfallRenderer.Particle>();
    private volatile long transStartNanos;
    private volatile float transDur;
    private volatile int curState;

    private SensorManager sensorManager;
    private Sensor accSensor;
    private volatile float rawTiltX;
    private volatile float rawTiltY;
    private float tiltX;
    private float tiltY;
    private boolean hasSensor;          // 当前是否已向 SensorManager 注册监听
    private boolean sensorReady;        // 设备是否存在加速度/重力传感器
    private Handler mainHandler;
    private boolean sceneHasParallax;   // 场景是否有视差层（无则完全不需要传感器）
    private long lastTiltDirtyNanos;
    private final java.util.List<StarfallRenderer.Particle> particlePool = new java.util.ArrayList<StarfallRenderer.Particle>();
    /**
     * 满帧帧预算：120Hz（8.33ms）。配合 EGL swapInterval=1 的 vsync 阻塞排帧：
     * 屏幕支持 120Hz 时动画/过渡跑到 120fps；swap 已阻塞到 vsync 时不再额外等待；
     * 只有 swap 提前返回（无 vsync 节流）时才由软件补足到 8.33ms，避免空转烧电。
     */
    private static final long FRAME_BUDGET_NS = 8_333_333L;
    /** 完全静止/息屏（无动画、无过渡、无待重绘）时的休眠周期：状态/偏移变化会 notifyAll 立即唤醒。 */
    private static final long IDLE_WAIT_NS = 250_000_000L;

    private volatile boolean powerSave;
    private float deskOffset;
    private long lastDrawNanos;
    private boolean sceneLoadFailed;
    /** 动画速度倍率（1.0 = 样式原始速度）：过渡时长除以它，循环相位按它推进。 */
    private volatile float animSpeed;
    private double animClock;
    private long lastClockNanos;

    public StarfallPlayer(Context context, SurfaceHolder surfaceHolder, Context displayContext) {
        super(context, surfaceHolder, displayContext);
    }

    @Override
    protected void onInit(Context context, SurfaceHolder surfaceHolder, Context displayContext) {
        lock = new Object();
        Context app = context.getApplicationContext();
        appContext = app != null ? app : context;
        holder = surfaceHolder;
        curState = SceneModel.LOCK;
        running = true;
        active = true;
        dirty = true;
        animSpeed = StyleStore.getAnimSpeed(appContext);
        animClock = 0;
        lastClockNanos = 0L;
        stateEnterClock = new double[3];
        frameVals = new float[0][];
        INSTANCES.add(this);
        ensureReloadReceiver(appContext);
        Log.i(TAG, "onInit");
        MiLog("onInit");
        renderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                renderLoop();
            }
        }, "StarfallGL");
        renderThread.setDaemon(true);
        renderThread.start();
        mainHandler = new Handler(Looper.getMainLooper());
        initSensor();
    }

    /** 只查询设备是否有传感器，不注册监听（注册由 updateSensor 按需控制）。 */
    private void initSensor() {
        try {
            sensorManager = (SensorManager) appContext.getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager == null) return;
            accSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accSensor == null) accSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
            sensorReady = (accSensor != null);
        } catch (Throwable t) {
            Log.w(TAG, "sensor unavailable", t);
            sensorReady = false;
        }
    }

    /**
     * 视差传感器按需注册：只在「壁纸可见 + 桌面态 + 场景确实有视差层 + 非省电」时开启。
     * 锁屏/息屏/无 Parallax 的场景（.tendies 导出多数 px=py=0）完全不占用加速度传感器。
     */
    private void updateSensor() {
        final boolean want = active && sensorReady && scene != null && sceneHasParallax
                && curState == SceneModel.UNLOCK && !powerSave;
        final Handler h = mainHandler;
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                applySensor(want);
            }
        });
    }

    private void applySensor(boolean want) {
        if (want == hasSensor) return;
        try {
            if (want) {
                sensorManager.registerListener(this, accSensor, SensorManager.SENSOR_DELAY_UI, mainHandler);
                hasSensor = true;
            } else {
                sensorManager.unregisterListener(this);
                hasSensor = false;
                rawTiltX = 0f;
                rawTiltY = 0f;
            }
        } catch (Throwable t) {
            hasSensor = false;
            Log.w(TAG, "sensor toggle failed", t);
        }
    }

    /** 停止时立即注销（不经过主线程队列，避免进程退出前仍持有传感器监听）。 */
    private void stopSensor() {
        if (sensorManager != null && hasSensor) {
            try {
                sensorManager.unregisterListener(this);
            } catch (Throwable ignored) {
            }
        }
        hasSensor = false;
        rawTiltX = 0f;
        rawTiltY = 0f;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length < 2) return;
        float ax = event.values[0];
        float ay = event.values[1];
        float tx = -ax / 9.0f;
        float ty = ay / 9.0f;
        if (tx > 1f) tx = 1f;
        if (tx < -1f) tx = -1f;
        if (ty > 1f) ty = 1f;
        if (ty < -1f) ty = -1f;
        rawTiltX = tx;
        rawTiltY = ty;
        // 静止壁纸的视差需要重绘来体现：仅在「桌面态 + 有视差 + 当前未在循环动画」时限频标脏
        if (active && scene != null && sceneHasParallax && curState == SceneModel.UNLOCK) {
            boolean loopsNow = scene.hasMotion && !powerSave;
            if (!loopsNow) {
                long now = System.nanoTime();
                if (now - lastTiltDirtyNanos > 100_000_000L) {
                    lastTiltDirtyNanos = now;
                    dirty = true;
                    if (lock != null) {
                        synchronized (lock) {
                            lock.notifyAll();
                        }
                    }
                }
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    @Override
    public void displayChanged(int rotation, SurfaceHolder newHolder) {
        if (newHolder != null) {
            holder = newHolder;
        }
        dirty = true;
        synchronized (lock) {
            lock.notifyAll();
        }
        Log.i(TAG, "displayChanged rot=" + rotation);
    }

    @Override
    public void sendMessage(String message) {
        if (message == null) return;
        isPreview = message.startsWith("IsPreview_") && message.endsWith("true");
        if (message.startsWith("IsPreview_")) return;
        if (message.startsWith("IsPowerSaveMode_")) {
            powerSave = message.endsWith("true");
            lowLoadMode = powerSave;
            dirty = true;
            updateSensor();
            if (lock != null) {
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
            return;
        }
        if (message.startsWith("Offset_")) {
            try {
                float v = Float.parseFloat(message.substring(7));
                if (Math.abs(v - deskOffset) > 0.03f) {
                    deskOffset = v;
                    if (curState == SceneModel.UNLOCK) {
                        dirty = true;
                        synchronized (lock) {
                            lock.notifyAll();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        int st = -1;
        boolean animate = true;
        if (message.equals("Lock") || message.equals("ForceLock")) {
            st = SceneModel.LOCK;
        } else if (message.equals("ForceStaticLock")) {
            st = SceneModel.LOCK;
            animate = false;
        } else if (message.equals("Desk") || message.equals("ForceLand") || message.equals("ForceDesk")) {
            st = SceneModel.UNLOCK;
        } else if (message.equals("ForceStaticDesk") || message.equals("ForceStaticLand")) {
            st = SceneModel.UNLOCK;
            animate = false;
        } else if (message.equals("AOD") || message.equals("ForceAOD")
                || message.equals("AOD_0") || message.equals("AOD_1") || message.equals("AOD_2")) {
            st = SceneModel.SLEEP;
        } else if (message.equals("ForceStaticAOD")) {
            st = SceneModel.SLEEP;
            animate = false;
        }
        if (st >= 0) {
            requestState(st, animate && !powerSave);
            updateSensor();
            Log.i(TAG, "state msg=" + message + " -> " + st + " animate=" + animate);
            MiLog("msg " + message + " -> state=" + st + " animate=" + animate);
        } else if (message.startsWith("ForceStatic") || message.startsWith("AODOffset")
                || message.startsWith("Refresh_") || message.startsWith("Land_")
                || message.startsWith("SysRes_") || message.startsWith("Zoom")
                || message.startsWith("Day") || message.startsWith("Night")) {
            // accepted, no visual effect
        }
    }

    private void requestState(int newState, boolean animate) {
        synchronized (lock) {
            if (scene == null) {
                curState = newState;
                if (stateEnterClock != null) stateEnterClock[newState] = animClock;
                dirty = true;
                lock.notifyAll();
                return;
            }
            long now = System.nanoTime();
            int n = scene.layers.size();
            if (fromVals == null || fromVals.length != n) {
                fromVals = new float[n][SceneModel.NP];
                toVals = new float[n][SceneModel.NP];
                for (int i = 0; i < n; i++) {
                    System.arraycopy(scene.layers.get(i).states[curState], 0, toVals[i], 0, SceneModel.NP);
                    System.arraycopy(toVals[i], 0, fromVals[i], 0, SceneModel.NP);
                }
                transDur = 0f;
            }
            boolean transitioning = toVals != null && transDur > 0f
                    && (now - transStartNanos) < (long) (transDur * 1e9f);
            float ease = 0f;
            if (transitioning) {
                float p = (now - transStartNanos) / (transDur * 1e9f);
                ease = SceneModel.springEase(p, scene.springDamping, scene.springMass, scene.springStiffness,
                        scene.springDuration > 0f ? scene.springDuration : transDur);
            }
            for (int i = 0; i < n; i++) {
                float[] start = fromVals[i];
                float[] prevTarget = toVals[i];
                if (transitioning) {
                    for (int k = 0; k < SceneModel.NP; k++) {
                        start[k] = start[k] + (prevTarget[k] - start[k]) * ease;
                    }
                } else {
                    System.arraycopy(prevTarget, 0, start, 0, SceneModel.NP);
                }
                float[] next = scene.layers.get(i).states[newState];
                System.arraycopy(next, 0, prevTarget, 0, SceneModel.NP);
            }
            transStartNanos = now;
            float sp = animSpeed;
            if (sp < 0.05f) sp = 1f;
            transDur = animate && scene.springDuration > 0f ? scene.springDuration / sp : 0f;
            fromState = curState;
            curState = newState;
            if (stateEnterClock != null) stateEnterClock[newState] = animClock;
            dirty = true;
            lock.notifyAll();
        }
    }

    @Override
    public void pause() {
        active = false;
        updateSensor();
        if (lock != null) {
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    @Override
    public void resume() {
        active = true;
        dirty = true;
        updateSensor();
        if (lock != null) {
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    @Override
    public void quit() {
        stop();
    }

    @Override
    public void destroy() {
        stop();
    }

    @Override
    public void lowMemory() {
        // nothing heavy cached besides textures; keep them for seamless wallpaper
    }

    private void stop() {
        if (lock == null) return;
        synchronized (lock) {
            if (!running) return;
            running = false;
            lock.notifyAll();
        }
        stopSensor();
        INSTANCES.remove(this);
        Thread t = renderThread;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(1200);
            } catch (InterruptedException ignored) {
            }
        }
    }

    /** 同时写入宿主日志 tag，方便用现有日志工具抓取。 */
    public static void MiLog(String msg) {
        Log.i("MiWallpaper-StarfallSuperWallpaper", "StarfallPlayer: " + msg);
    }

    private static void ensureReloadReceiver(Context app) {
        if (reloadReceiverRegistered) return;
        synchronized (StarfallPlayer.class) {
            if (reloadReceiverRegistered) return;
            try {
                BroadcastReceiver rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        String act = intent == null ? null : intent.getAction();
                        if (ACTION_SPEED.equals(act)) {
                            Log.i(TAG, "speed reload broadcast");
                            MiLog("speed reload broadcast");
                            notifySpeedChanged();
                            return;
                        }
                        Log.i(TAG, "reload style broadcast: " + (act == null ? "null" : act));
                        MiLog("reload style broadcast");
                        notifyStyleChanged();
                    }
                };
                IntentFilter fi = new IntentFilter(ACTION_RELOAD);
                fi.addAction(ACTION_SPEED);
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(rx, fi, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(rx, fi);
                }
                reloadReceiverRegistered = true;
            } catch (Throwable t) {
                Log.w(TAG, "register reload receiver failed", t);
            }
        }
    }

    /** 由 StyleProvider 发广播触发：丢弃已加载场景，下一帧按新选中的样式重新加载。 */
    public static void notifyStyleChanged() {
        for (StarfallPlayer p : INSTANCES) {
            try {
                p.reloadStyle();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 由 StyleProvider 发广播触发：只重读动画速度，不重载场景、不打断当前画面。 */
    public static void notifySpeedChanged() {
        for (StarfallPlayer p : INSTANCES) {
            try {
                p.reloadSpeed();
            } catch (Throwable ignored) {
            }
        }
    }

    private void reloadSpeed() {
        if (lock == null) return;
        synchronized (lock) {
            animSpeed = StyleStore.getAnimSpeed(appContext);
            dirty = true;
            lock.notifyAll();
        }
        Log.i(TAG, "anim speed = " + animSpeed);
        MiLog("anim speed " + animSpeed);
    }

    private void reloadStyle() {
        if (lock == null) return;
        synchronized (lock) {
            scene = null;
            sceneHasParallax = false;
            sceneLoadFailed = false;
            fromVals = null;
            toVals = null;
            frameVals = new float[0][];
            frameImgs = null;
            frameMult = null;
            frameFmat = null;
            particles.clear();
            transDur = 0f;
            transStartNanos = 0L;
            dirty = true;
            lock.notifyAll();
        }
        updateSensor();
        Log.i(TAG, "style reload requested");
        MiLog("style reload requested");
    }

    private void ensureSceneLoaded() {
        if (scene != null || sceneLoadFailed) return;
        try {
            Context ctx = appContext;
            String id = StyleStore.getSelectedId(ctx);
            File dir = StyleStore.findSceneDir(ctx, id);
            final SceneSource src;
            final String origin;
            if (dir != null) {
                src = new SceneSource() {
                    @Override
                    public InputStream open(String path) throws Exception {
                        return new FileInputStream(new File(dir, path));
                    }
                };
                origin = "file:" + id;
            } else {
                final AssetManager am = ctx.getAssets();
                src = new SceneSource() {
                    @Override
                    public InputStream open(String path) throws Exception {
                        return am.open("starfall/" + path);
                    }
                };
                origin = "assets";
            }
            byte[] data = StyleStore.readAll(src.open("scene.json"));
            SceneModel m = SceneModel.parse(data);
            m.source = src;
            synchronized (lock) {
                scene = m;
                sceneHasParallax = m.hasParallax;
                int n = m.layers.size();
                fromVals = new float[n][SceneModel.NP];
                toVals = new float[n][SceneModel.NP];
                for (int i = 0; i < n; i++) {
                    float[] s = m.layers.get(i).states[curState];
                    System.arraycopy(s, 0, toVals[i], 0, SceneModel.NP);
                    System.arraycopy(s, 0, fromVals[i], 0, SceneModel.NP);
                }
                transDur = 0f;
                frameVals = new float[n][SceneModel.NP];
                frameImgs = new String[n];
                frameClip = new float[n][7];
                frameMask = new float[n][7];
                frameMult = new float[n][3];
                frameFmat = new float[n][];
                particles.clear();
                fromState = curState;
                if (stateEnterClock == null) stateEnterClock = new double[3];
                stateEnterClock[0] = animClock; stateEnterClock[1] = animClock; stateEnterClock[2] = animClock;
                animSpeed = StyleStore.getAnimSpeed(ctx);
            }
            if (renderer != null) renderer.setScene(m);
            updateSensor();
            Log.i(TAG, "scene loaded: style=" + origin + " layers=" + m.layers.size() + " loops=" + m.hasLoops
                    + " speed=" + animSpeed);
            MiLog("scene loaded style=" + origin + " layers=" + m.layers.size() + " loops=" + m.hasLoops
                    + " speed=" + animSpeed);
        } catch (Throwable t) {
            sceneLoadFailed = true;
            Log.e(TAG, "load scene failed", t);
            MiLog("load scene failed: " + t);
        }
    }

    private boolean transitionActive(long now) {
        return toVals != null && transDur > 0f && (now - transStartNanos) < (long) (transDur * 1e9f);
    }

    private void computeFrame(long now) {
        synchronized (lock) {
            if (scene == null) return;
            // 循环动画用「动画时钟」：按真实时间 × 速度倍率推进，调速度时平滑接续、不跳相位
            if (lastClockNanos == 0L) lastClockNanos = now;
            double dt = (now - lastClockNanos) * 1e-9;
            lastClockNanos = now;
            if (dt < 0) dt = 0;
            else if (dt > 0.25) dt = 0.25;
            float sp = animSpeed;
            if (sp < 0.05f) sp = 1f;
            animClock += dt * sp;
            double sec = animClock;
            boolean trans = toVals != null && transDur > 0f;
            float ease = 1f;
            if (trans) {
                float p = (now - transStartNanos) / (transDur * 1e9f);
                if (p <= 0f) ease = 0f;
                else if (p < 1f) ease = SceneModel.springEase(p, scene.springDamping, scene.springMass, scene.springStiffness,
                        scene.springDuration > 0f ? scene.springDuration : transDur);
                else ease = 1f;
            }
            int n = scene.layers.size();
            if (frameVals == null || frameVals.length != n) {
                frameVals = new float[n][SceneModel.NP];
            }
            if (frameImgs == null || frameImgs.length != n) frameImgs = new String[n];
            if (frameClip == null || frameClip.length != n) frameClip = new float[n][7];
            if (frameMask == null || frameMask.length != n) frameMask = new float[n][7];
            if (frameMult == null || frameMult.length != n) frameMult = new float[n][3];
            if (frameFmat == null || frameFmat.length != n) frameFmat = new float[n][];
            int stA = trans ? fromState : curState;
            int stB = curState;
            for (int i = 0; i < n; i++) {
                SceneModel.Layer L = scene.layers.get(i);
                float[] out = frameVals[i];
                if (trans && fromVals != null) {
                    float[] f = fromVals[i];
                    float[] t = toVals[i];
                    for (int k = 0; k < SceneModel.NP; k++) {
                        out[k] = f[k] + (t[k] - f[k]) * ease;
                    }
                } else if (toVals != null) {
                    System.arraycopy(toVals[i], 0, out, 0, SceneModel.NP);
                } else {
                    System.arraycopy(L.states[curState], 0, out, 0, SceneModel.NP);
                }
                // 由 state timeOffset 驱动的 scrub 图层：动画时间取状态里的 timeOffset（过渡时插值）
                double clock = sec;
                if (L.scrub && L.stateT != null && L.stateT.length >= 3) {
                    double ta = L.stateT[stA], tb = L.stateT[stB];
                    clock = ta + (tb - ta) * (trans ? ease : 1.0);
                }
                for (int j = 0; j < L.loops.length; j++) {
                    SceneModel.Loop lp = L.loops[j];
                    if (lp.state >= 0 && lp.state != curState) continue;
                    double ltime = clock;
                    if (lp.state >= 0 && !(L.scrub && L.stateT != null) && stateEnterClock != null) {
                        ltime = sec - stateEnterClock[lp.state];
                    }
                    out[lp.prop] += SceneModel.loopValue(lp, ltime);
                }
                if (L.image == null && L.frameImages != null) L.image = L.frameImages[0];
                if (L.frameImages != null && L.frameImages.length > 1) {
                    double dur = L.frameDuration > 0.001f ? L.frameDuration : 1.0;
                    double tt = clock + L.frameBegin;
                    double cyc = dur * (L.frameAuto ? 2.0 : 1.0);
                    double ph = tt % cyc;
                    if (ph < 0) ph += cyc;
                    double u = ph / dur;
                    if (L.frameAuto && u > 1.0) u = 2.0 - u;
                    int nf = L.frameImages.length;
                    int fi = (int) Math.floor(u * nf);
                    if (fi >= nf) fi = nf - 1;
                    if (fi < 0) fi = 0;
                    frameImgs[i] = L.frameImages[fi];
                } else {
                    frameImgs[i] = null;
                }
                // 裁剪（masksToBounds 圆角矩形/圆形遮罩）：按状态插值
                float[] fc = frameClip[i];
                if (L.hasClip) {
                    float[] cA = L.clipStates[stA], cB = L.clipStates[stB];
                    float cT = trans ? ease : 1f;
                    for (int k = 0; k < 6; k++) fc[k] = cA[k] + (cB[k] - cA[k]) * cT;
                    fc[6] = 1f;
                } else {
                    fc[6] = 0f;
                }
                // <mask> 软边圆角遮挡：按状态插值（x,y,w,h,rot,blur）
                float[] fmk = frameMask[i];
                if (L.hasMask) {
                    float[] mA = L.maskStates[stA], mB = L.maskStates[stB];
                    float mT = trans ? ease : 1f;
                    for (int k = 0; k < 6; k++) fmk[k] = mA[k] + (mB[k] - mA[k]) * mT;
                    fmk[6] = 1f;
                } else {
                    fmk[6] = 0f;
                }
                // 颜色：mult 插值，fmat 按过渡进度切换
                float[] ma = L.stateMult[stA] != null ? L.stateMult[stA] : L.mult;
                float[] mb = L.stateMult[stB] != null ? L.stateMult[stB] : L.mult;
                float[] fm = frameMult[i];
                for (int k = 0; k < 3; k++) fm[k] = ma[k] + (mb[k] - ma[k]) * (trans ? ease : 1f);
                float[] fa = L.stateFmat[stA] != null ? L.stateFmat[stA] : L.fmat;
                float[] fb = L.stateFmat[stB] != null ? L.stateFmat[stB] : L.fmat;
                frameFmat[i] = (trans && ease < 0.45f) ? fa : fb;

                if (out[SceneModel.P_OPACITY] < 0f) out[SceneModel.P_OPACITY] = 0f;
                if (out[SceneModel.P_OPACITY] > 1f) out[SceneModel.P_OPACITY] = 1f;
                if (L.parallaxX != 0f || L.parallaxY != 0f) {
                    float px = -tiltX * L.parallaxX;
                    float py = tiltY * L.parallaxY;
                    if (curState == SceneModel.UNLOCK) {
                        // 桌面左右滑动页面时 Offset_0..50，带动图层轻微横向视差
                        float norm = (deskOffset - 50f) / 50f;
                        if (norm > 1.2f) norm = 1.2f;
                        if (norm < -1.2f) norm = -1.2f;
                        px += -norm * L.parallaxX * 1.6f;
                    }
                    out[SceneModel.P_X] += px;
                    out[SceneModel.P_Y] += py;
                }
            }
            computeParticles(sec, stA, stB, trans, ease);
        }
    }

    private static float hash01(int i, float salt) {
        double x = Math.sin(i * 12.9898 + salt * 78.233) * 43758.5453;
        return (float) (x - Math.floor(x));
    }

    private static float cellParam(SceneModel.Cell C, java.util.HashMap<String, Float> sc, String key, float dv) {
        if (sc != null) {
            Float v = sc.get(C.name + "|" + key);
            if (v != null) return v;
            v = sc.get("*|" + key);
            if (v != null) return v;
        }
        switch (key) {
            case "birthRate": return C.birthRate;
            case "lifetime": return C.lifetime;
            case "lifetimeRange": return C.lifetimeRange;
            case "velocity": return C.velocity;
            case "velocityRange": return C.velocityRange;
            case "emissionLatitude": return C.emissionLatitude;
            case "emissionLongitude": return C.emissionLongitude;
            case "emissionRange": return C.emissionRange;
            case "spin": return C.spin;
            case "spinRange": return C.spinRange;
            case "scale": return C.scale;
            case "scaleRange": return C.scaleRange;
            case "scaleSpeed": return C.scaleSpeed;
            case "alphaSpeed": return C.alphaSpeed;
            case "alphaRange": return C.alphaRange;
            case "xAcceleration": return C.xAcceleration;
            case "yAcceleration": return C.yAcceleration;
            case "rotation": return C.rotation;
            case "rotationRange": return C.rotationRange;
            case "contentsScale": return C.contentsScale;
            default: return dv;
        }
    }

    private void computeParticles(double sec, int stA, int stB, boolean trans, float ease) {
        particles.clear();
        if (scene == null || scene.emitters.isEmpty()) return;
        float sw = scene.width, sh = scene.height;
        int budget = 280;
        int eIdx = 0;
        for (SceneModel.Emitter E : scene.emitters) {
            eIdx++;
            float exa = E.stateX[stA], eya = E.stateY[stA], opa = E.stateOpacity[stA];
            float exb = E.stateX[stB], eyb = E.stateY[stB], opb = E.stateOpacity[stB];
            float ex = exa + (exb - exa) * (trans ? ease : 1f);
            float ey = eya + (eyb - eya) * (trans ? ease : 1f);
            float eop = opa + (opb - opa) * (trans ? ease : 1f);
            if (eop <= 0.004f) continue;
            double tE = sec;
            if (E.scrub && E.stateT != null && E.stateT.length >= 3) {
                double ta = E.stateT[stA], tb = E.stateT[stB];
                tE = ta + (tb - ta) * (trans ? ease : 1.0);
            }
            int stName = (trans && ease >= 0.5f) ? stB : stA;
            java.util.HashMap<String, Float> scell = E.stateCells[stName];
            int ci = 0;
            for (SceneModel.Cell C : E.cells) {
                ci++;
                if (budget <= 0) break;
                float birth = cellParam(C, scell, "birthRate", 1f);
                float life0 = cellParam(C, scell, "lifetime", 1f);
                float lifeR = cellParam(C, scell, "lifetimeRange", 0f);
                if (birth <= 0.0001f || life0 <= 0f) continue;
                double maxAge = Math.max(0.05f, life0 + Math.abs(lifeR) * 0.5f);
                int maxP = Math.min(40, Math.max(1, (int) Math.ceil(birth * maxAge)));
                if (maxP > budget) maxP = budget;
                budget -= maxP;
                float cs = cellParam(C, scell, "contentsScale", 1f);
                float sc0 = cellParam(C, scell, "scale", 1f);
                float scSp = cellParam(C, scell, "scaleSpeed", 0f);
                float v0 = cellParam(C, scell, "velocity", 0f);
                float vR = cellParam(C, scell, "velocityRange", 0f);
                float lon0 = cellParam(C, scell, "emissionLongitude", 0f);
                float lonR = cellParam(C, scell, "emissionRange", 0f);
                float lat0 = cellParam(C, scell, "emissionLatitude", 0f);
                float spin = cellParam(C, scell, "spin", 0f);
                float rot0 = cellParam(C, scell, "rotation", 0f);
                float rotR = cellParam(C, scell, "rotationRange", 0f);
                float aSp = cellParam(C, scell, "alphaSpeed", 0f);
                float aR = cellParam(C, scell, "alphaRange", 0f);
                float xa = cellParam(C, scell, "xAcceleration", 0f);
                float ya = cellParam(C, scell, "yAcceleration", 0f);
                float seed = 3.1f + ci * 17.3f + eIdx * 31.7f;
                double phase = birth > 0 ? tE * birth : 0;
                int nNow = (int) Math.floor(phase);
                int maxJ = Math.min(maxP * 2 + 2, maxP + (int) Math.ceil(life0 * birth) + 2);
                for (int j = 0; j < maxJ; j++) {
                    int pk = nNow - j;
                    float rA = hash01(pk, seed), rB = hash01(pk, seed + 1.3f), rC = hash01(pk, seed + 2.9f), rD = hash01(pk, seed + 4.7f);
                    float life = life0 + (rA - 0.5f) * lifeR;
                    if (life <= 0) continue;
                    double age = tE - (pk) / (double) birth;
                    if (age < 0 || age > life) continue;
                    float ox = ex, oy = ey;
                    if (E.shapeRect) {
                        ox += (rB - 0.5f) * E.w;
                        oy += (rC - 0.5f) * E.h;
                    }
                    float vel = v0 + (hash01(pk, seed + 6.1f) - 0.5f) * vR;
                    float lon = lon0 + E.rot + (rC - 0.5f) * lonR;
                    float vx = (float) (vel * Math.cos(lat0) * Math.cos(lon));
                    float vy = (float) (vel * Math.cos(lat0) * Math.sin(lon));
                    float px = (float) (ox + vx * age + 0.5f * xa * age * age);
                    float py = (float) (oy - vy * age - 0.5f * ya * age * age);
                    float scR = cellParam(C, scell, "scaleRange", 0f);
                    float scs = sc0 + (hash01(pk, seed + 3.7f) - 0.5f) * scR + scSp * (float) age;
                    if (scs <= 0.001f) continue;
                    float psc = cs * scs;
                    if (psc <= 0.0001f) continue;
                    // 仅做宽松裁剪（贴近屏幕外一个视口高度/宽度才裁掉，避免小尺寸贴图边缘闪断）
                    if (px < -sw * 0.5f || px > sw * 1.5f || py < -sh * 0.5f || py > sh * 1.5f) continue;
                    float rot = rot0 + spin * (float) age + (hash01(pk, seed + 8.3f) - 0.5f) * rotR;
                    float al = 1f + aSp * (float) age + (rD - 0.5f) * aR;
                    if (al > 1f) al = 1f;
                    if (al < 0f) al = 0f;
                    al *= eop;
                    if (al <= 0.004f) continue;
                    // 复用 Particle 对象池：粒子每帧重生，避免每帧几十个对象进 GC
                    int pi = particles.size();
                    StarfallRenderer.Particle p;
                    if (pi < particlePool.size()) {
                        p = particlePool.get(pi);
                    } else {
                        p = new StarfallRenderer.Particle();
                        particlePool.add(p);
                    }
                    p.image = C.image;
                    p.x = px; p.y = py; p.scale = psc; p.rot = rot; p.alpha = al;
                    p.color = C.color;
                    particles.add(p);
                }
            }
        }
    }

    private void renderLoop() {
        if (renderer == null) {
            renderer = new StarfallRenderer(appContext.getAssets());
        }
        try {
            while (running) {
                long loopStart = System.nanoTime();
                SurfaceHolder h = holder;
                if (!active || h == null) {
                    synchronized (lock) {
                        try { lock.wait(500); } catch (InterruptedException ignored) { }
                    }
                    continue;
                }
                if (!renderer.ensureSurface(h)) {
                    try { Thread.sleep(80); } catch (InterruptedException ignored) { }
                    continue;
                }
                ensureSceneLoaded();
                if (scene != null) renderer.setScene(scene);
                long now = System.nanoTime();
                boolean sleeping = curState == SceneModel.SLEEP;
                boolean loopsNow = scene != null && scene.hasMotion && !sleeping && !powerSave;
                long periodic = sleeping ? Long.MAX_VALUE : 400_000_000L;
                boolean should = dirty || scene == null || loopsNow || transitionActive(now)
                        || (now - lastDrawNanos) > periodic;
                if (should) {
                    ensureSceneLoaded();
                    if (scene != null) {
                        computeFrame(now);
                        renderer.draw(scene, frameVals, sleeping, frameImgs, frameMult, frameFmat, frameClip, frameMask, particles);
                        if (renderer.swapBuffers()) {
                            dirty = false;
                            lastDrawNanos = now;
                        } else {
                            renderer.recoverFromSwapFailure();
                            try { Thread.sleep(60); } catch (InterruptedException ignored) { }
                            continue;
                        }
                    }
                }
                // 帧节奏：循环动画 / 状态过渡 / 即时重绘按 120Hz 预算（8.33ms）排帧；若 eglSwapBuffers
                // 已被 vsync 阻塞到下一帧（elapsed 已达到预算）则不再额外等待，避免错过下一个 vsync；
                // 只有完全静止（无循环、无过渡、无待重绘；含息屏/省电）时低频休眠等 notifyAll 唤醒。
                long nowNs = System.nanoTime();
                boolean inTrans = transitionActive(nowNs);
                long elapsedNs = nowNs - loopStart;
                long budgetNs = (loopsNow || inTrans || dirty) ? FRAME_BUDGET_NS : IDLE_WAIT_NS;
                long waitNs = budgetNs - elapsedNs;
                if (waitNs > 0) {
                    synchronized (lock) {
                        try {
                            lock.wait(waitNs / 1_000_000L, (int) (waitNs % 1_000_000L));
                        } catch (InterruptedException ignored) { }
                    }
                }
                // smooth tilt
                float dt = Math.min(0.05f, Math.max(0.005f, elapsedNs / 1_000_000_000f));
                float k = Math.min(1f, dt * 6f);
                tiltX += (rawTiltX - tiltX) * k;
                tiltY += (rawTiltY - tiltY) * k;
            }
        } catch (Throwable t) {
            Log.e(TAG, "render loop crashed", t);
        } finally {
            try {
                renderer.release();
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "render loop exit");
        }
    }
}
