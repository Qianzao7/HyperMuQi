package com.swp.bridge;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.View;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


/**
 * 阶段二桥接（试验）：
 * 1) 在主题壁纸的超级壁纸列表里追加「星陨 Starfall」条目（复制地球条目的预览图，id/包名换成场景包）；
 * 2) 在壁纸主服务的静态场景清单里加入我们的场景包和组件，让恢复/AOD 等路径把它当作超级壁纸。
 * 同时打详细日志，方便定位卡在哪一步。
 */
public class BridgeEntry {

    private static final String TAG = "SWP-BRIDGE";

    /** 由 BridgeModule 在入口处注入；所有匿名 Hook 通过该静态字段访问 libxposed。 */
    private static io.github.libxposed.api.XposedModule module;
    private static final String TM = "com.android.thememanager";
    private static final String WP = "com.miui.miwallpaper";
    private static final String AOD = "com.miui.aod";
    private static final String SYSUI = "com.android.systemui";
    private static final String SCENE = "com.swp.starfall.scene";
    private static final String ANDROID = "android";
    private static final String SCENE_ID = "starfall";
    private static final String SCENE_CLS = SCENE + ".superwallpaper.StarfallSuperWallpaper";

    // ===== v2.16 息屏直解一步 + 锁屏零延迟 =====
    // 亮屏源头（system_server PowerManagerService.wakeUp）同步读出唤醒原因并广播到场景进程：
    // 生物识别唤醒 -> 场景跳过 Lock，留在 SLEEP/AOD 等解锁直接一步到桌面；
    // 非生物识别唤醒（电源键/通知等）-> 不做任何暂扣，立即按 2.3 原样发 Lock，锁屏零延迟。
    private static final String ACTION_WAKE_REASON = "com.qtanim.module.WAKE_REASON";
    private static final long WAKE_EVIDENCE_WINDOW_MS = 1500L;
    private static final long SKIP_LOCK_FALLBACK_MS = 900L;
    private static volatile long sBiometricWakeAt = 0L;
    private static volatile long sSkipLockGen = 0L;
    private static volatile long sSkipLockAt = 0L;
    private static volatile long sLastWakeBroadcastAt = 0L;
    private static volatile long sLastWakeEvidenceAt = 0L;
    private static volatile boolean sLastWakeEvidenceBio = false;
    private static volatile String sLastWakeEvidenceVia = "";
    private static volatile boolean sWakeRecvReady = false;
    private static volatile Object sEngineRef = null;
    private static volatile Object sSwRef = null;
    private static volatile Handler sEngineHandler = null;
    private static volatile Method sGoingAwayMethod = null;
    private static final ThreadLocal<Boolean> sSkippingLock = new ThreadLocal<>();

    // ===== v2.20 解锁过渡动画延迟：基准值 + 双向微调 =====
    // 两个滑块（存在 qtanim SharedPreferences，经广播/Provider 下发到场景进程）：
    //   anim_aod_desk_adj  : 息屏直解动画偏移（ms，正=更晚/负=更早），实际延迟 = 基准 120 + 偏移；
    //   anim_lock_desk_adj : 锁屏解锁动画偏移（ms，正=更晚/负=更早），实际延迟 = 基准 100 + 偏移；
    // 偏移 0 即基准值；实际延迟夹在 0..800ms。
    private static final String ACTION_PREFS = "com.qtanim.module.PREFS";
    private static final String ACTION_UNLOCK_EARLY = "com.qtanim.module.UNLOCK_EARLY";
    private static final String KEY_AOD_DESK_ADJ = "anim_aod_desk_adj";
    private static final String KEY_LOCK_DESK_ADJ = "anim_lock_desk_adj";
    private static final long BASE_AOD_DELAY_MS = 120L;
    private static final long BASE_LOCK_DELAY_MS = 100L;
    private static final long ANIM_DELAY_MAX_MS = 800L;
    private static final long LOCK_EARLY_FALLBACK_MS = 900L;
    private static volatile long sAnimAodAdjMs = 0L;
    private static volatile long sAnimLockAdjMs = 0L;
    private static volatile long sAnimAodDelayMs = BASE_AOD_DELAY_MS;
    private static volatile long sAnimLockDelayMs = BASE_LOCK_DELAY_MS;
    private static volatile long sLockEarlyGen = 0L;

    // ===== 息屏三态恢复（v2.8）=====
    // 系统侧继续保留：aod_using_super_wallpaper=0 + 全屏 AOD 支持门（AOD 插件/SystemUI 输出
    // 系统级全屏 AOD 内容：锁屏时钟 + 通知）；
    // 场景进程恢复原厂 AOD 分支：isAodOpened/isAodUsingSuperWallpaperStyle -> true，
    // goingtosleep -> onGoingToSleep -> goToAodState -> "AOD_*" -> StarfallPlayer SLEEP 态，
    // 样式自带的息屏素材/循环 + 三态（桌面/锁屏/息屏）Spring 过渡动画全部保留；
    // AOD 命令与 AOD/ForceAOD 消息不再拦截丢弃。

    /**
     * 模块入口（由 libxposed 的 BridgeModule 调用）。
     *
     * @param m  libxposed 模块实例（用于 hook / log）
     * @param pkg 当前进程包名（system_server 传入 "android"）
     * @param cl  目标进程的 ClassLoader
     */
    static void handle(final io.github.libxposed.api.XposedModule m, final String pkg, final ClassLoader cl) {
        module = m;
        if (!(TM.equals(pkg) || WP.equals(pkg) || AOD.equals(pkg) || SYSUI.equals(pkg) || SCENE.equals(pkg) || ANDROID.equals(pkg))) return;
        log("loaded in " + pkg + " pid=" + android.os.Process.myPid());
        new BridgeEntry().dispatch(pkg, cl);
        // 不再让超级壁纸接管 AOD：把「正在使用超级壁纸 AOD 样式」开关清零，
        // 并延迟再清一次（等 Application/SystemUI 上下文就绪，防系统启动时回写）。
        if (!SCENE.equals(pkg)) scheduleClearSuperWallpaperAod(pkg);
    }

    private void dispatch(final String pkg, final ClassLoader cl) {
        try {
            if (TM.equals(pkg)) hookThemeManager(cl);
            else if (WP.equals(pkg)) hookMain(cl);
            else if (SCENE.equals(pkg)) hookScene(cl);
            else if (AOD.equals(pkg)) hookAod(cl);
            else if (SYSUI.equals(pkg)) hookSysUi(cl);
            else if (ANDROID.equals(pkg)) hookAndroid(cl);
        } catch (Throwable t) {
            log("hook group failed in " + pkg + ": " + Log.getStackTraceString(t));
        }
    }

    // ---------------- 主题壁纸：注入条目 ----------------

    private void hookThemeManager(final ClassLoader cl) {
        // 不再让超级壁纸接管 AOD：主题管理应用超级壁纸后会通过这两个方法发
        // SUPER_WALLPAPER_APPLY_STATE_CHANGED 状态广播，com.miui.aod 收到后把
        // Settings.Secure["aod_using_super_wallpaper"] 置 1 并切到超级壁纸 AOD 样式
        // （息屏显示壁纸自带 AOD 场景 + 超级壁纸时钟、不显示锁屏时钟/通知）。
        // 这里直接吞掉广播；混淆方法名随版本可能不同，找不到就跳过（还有 SystemUI 侧安全设置拦截兜底）。
        hookBlockedVoid(cl, "com.android.thememanager.settings.superwallpaper.utils.AodUtils",
                "h", "TM:AodUtils.h(AOD apply broadcast)",
                Context.class, boolean.class, float.class, float.class, float.class, float.class, String.class);
        hookBlockedVoid(cl, "com.android.thememanager.util.WallpaperUtils",
                "y9n", "TM:WallpaperUtils.y9n(AOD apply broadcast)", String[].class);
        hookSecureAodSuperWallpaperGate(cl, "TM");

        // 1) 列表加载后追加条目
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.settings.superwallpaper.activity.data.SuperWallpaperResourceDataLoader",
                    cl, "p", Context.class, new Xp.Hook() {
                        @Override
                        public void after(Xp.Param param) {
                            try {
                                injectEntry(param);
                            } catch (Throwable t) {
                                log("TM inject failed: " + Log.getStackTraceString(t));
                            }
                        }
                    });
        } catch (Throwable t) {
            log("TM hook loader.p failed: " + t);
        }

        // 2) g(id) 查询结果
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.settings.superwallpaper.activity.data.SuperWallpaperResourceDataLoader",
                    cl, "g", String.class, new Xp.Hook() {
                        @Override
                        public void after(Xp.Param param) {
                            if (SCENE_ID.equals(param.args[0])) {
                                Object r = param.getResult();
                                log("TM loader.g(" + SCENE_ID + ") -> " + (r == null ? "null" : r.getClass().getSimpleName()));
                            }
                        }
                    });
        } catch (Throwable t) {
            log("TM hook loader.g failed: " + t);
        }

        // 3) 应用入口
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.wallpaper.WallpaperController",
                    cl, "dr", ComponentName.class,
                    Xp.findClass("com.android.thememanager.settings.superwallpaper.activity.data.SuperWallpaperSummaryData", cl),
                    int.class, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("TM WallpaperController.dr component=" + param.args[0] + " pos=" + param.args[2]);
                        }

                        @Override
                        public void after(Xp.Param param) {
                            log("TM WallpaperController.dr done throwable=" + param.getThrowable());
                        }
                    });
        } catch (Throwable t) {
            log("TM hook WallpaperController.dr failed: " + t);
        }

        // 3b) 点击“已安装”条目后的详情跳转
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.settings.superwallpaper.download.SuperDownloadCore",
                    cl, "cdj", android.app.Activity.class,
                    Xp.findClass("com.android.thememanager.settings.superwallpaper.activity.data.SuperWallpaperSummaryData", cl),
                    new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            Object d = param.args[1];
                            log("TM SuperDownloadCore.cdj data=" + (d == null ? "null" : describeData2(d)));
                        }
                    });
        } catch (Throwable t) {
            log("TM hook cdj failed: " + t);
        }

        // 3c) 详情页创建
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.superwallpaper.activity.UnitySuperWallpaperDetailActivity",
                    cl, "onCreate", Bundle.class, new Xp.Hook() {
                        @Override
                        public void after(Xp.Param param) {
                            log("TM UnityDetail.onCreate finished=" + Xp.callMethod(param.thisObject, "isFinishing"));
                        }
                    });
        } catch (Throwable t) {
            log("TM hook UnityDetail failed: " + t);
        }

        // 4) 旧路径 ni7
        try {
            Xp.findAndHookMethod(module, 
                    "com.android.thememanager.basemodule.utils.HideSdkDependencyUtils",
                    cl, "ni7", android.app.WallpaperManager.class, ComponentName.class,
                    new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("TM ni7 component=" + param.args[1]);
                        }
                    });
        } catch (Throwable t) {
            log("TM hook ni7 failed: " + t);
        }
    }

    private void injectEntry(Xp.Param param) {
        Object res = param.getResult();
        if (!(res instanceof Object[])) {
            log("TM inject: result not array: " + res);
            return;
        }
        Object[] arr = (Object[]) res;
        Object earth = null;
        for (Object o : arr) {
            if (o == null) continue;
            Object id = Xp.getObjectField(o, "s");
            if (SCENE_ID.equals(id)) {
                log("TM inject: entry already present, skip");
                return;
            }
            if ("earth".equals(id)) earth = o;
        }
        if (earth == null) {
            log("TM inject: no earth entry found, size=" + arr.length);
            return;
        }
        Object clone = cloneParcelable(earth);
        Xp.setObjectField(clone, "s", SCENE_ID);
        Xp.setObjectField(clone, "i", SCENE);
        try { Xp.setObjectField(clone, "z", SCENE); } catch (Throwable ignored) {}
        try { Xp.setObjectField(clone, "p", "幕启·自定义超级壁纸容器"); } catch (Throwable ignored) {}
        try { Xp.setObjectField(clone, "h", "自研场景 · 接入测试"); } catch (Throwable ignored) {}
        try { Xp.setObjectField(clone, "l", true); } catch (Throwable ignored) {}
        try { Xp.setObjectField(clone, "r", true); } catch (Throwable ignored) {}
        try { Xp.setObjectField(clone, "c", null); } catch (Throwable ignored) {}
        try {
            log("TM inject: clone fields r=" + Xp.getObjectField(clone, "r")
                    + " l=" + Xp.getObjectField(clone, "l")
                    + " c=" + Xp.getObjectField(clone, "c")
                    + " i=" + Xp.getObjectField(clone, "i")
                    + " s=" + Xp.getObjectField(clone, "s")
                    + " z=" + Xp.getObjectField(clone, "z"));
        } catch (Throwable t) {
            log("TM inject: field peek failed " + t);
        }

        Object[] out = (Object[]) Array.newInstance(arr.getClass().getComponentType(), arr.length + 1);
        System.arraycopy(arr, 0, out, 0, arr.length);
        out[arr.length] = clone;
        param.setResult(out);

        // 同步写进加载器内部 map，供 g(id) 使用
        try {
            Object loader = param.thisObject;
            Object mapObj = Xp.getObjectField(loader, "toq");
            if (mapObj instanceof Map) {
                //noinspection unchecked
                ((Map<Object, Object>) mapObj).put(SCENE_ID, clone);
                log("TM inject: map updated, size=" + ((Map<?, ?>) mapObj).size());
            }
        } catch (Throwable t) {
            log("TM inject map failed: " + t);
        }
        log("TM inject: appended " + SCENE_ID + " -> " + SCENE + ", new len=" + out.length);

        // 关键：p() 内部是在我们注入之前调用 SuperDownloadCore.h(data) 建立下载/安装任务的，
        // 必须为追加的条目补建任务；r=true 时任务初始状态为 InstallOrUpdateSuccess，
        // 列表项才是“已安装”，点击才会走 ClickDetail 打开预览页（否则会被当作需要下载，点了没反应）。
        try {
            Class<?> coreCls = Xp.findClass(
                    "com.android.thememanager.settings.superwallpaper.download.SuperDownloadCore", param.thisObject.getClass().getClassLoader());
            Object core = Xp.callStaticMethod(coreCls, "x2");
            Object one = Array.newInstance(clone.getClass(), 1);
            Array.set(one, 0, clone);
            Xp.callMethod(core, "h", one);
            log("TM inject: SuperDownloadCore.h registered task for " + SCENE);
        } catch (Throwable t) {
            log("TM inject: register download task failed: " + Log.getStackTraceString(t));
        }
    }

    private static Object cloneParcelable(Object src) {
        Parcel p = Parcel.obtain();
        try {
            ((Parcelable) src).writeToParcel(p, 0);
            p.setDataPosition(0);
            Object creator = Xp.getStaticObjectField(src.getClass(), "CREATOR");
            return Xp.callMethod(creator, "createFromParcel", p);
        } finally {
            p.recycle();
        }
    }

    // ---------------- 壁纸主包：放行静态清单 ----------------

    private void hookMain(final ClassLoader cl) {
        // 不再让超级壁纸接管 AOD：壁纸主服务把超级壁纸应用状态广播给 SystemUI/AOD 的入口
        hookBlockedVoid(cl, "com.miui.miwallpaper.server.MiuiWallpaperManagerService",
                "J", "WP:MiuiWallpaperManagerService.J(AOD apply broadcast)", String[].class);
        hookSecureAodSuperWallpaperGate(cl, "WP");

        // 把场景包/组件加进写死的清单
        try {
            Class<?> swu = Class.forName("com.miui.miwallpaper.utils.SuperWallpaperUtils", true, cl);
            Object bObj = Xp.getStaticObjectField(swu, "b");
            if (bObj instanceof List) {
                //noinspection unchecked
                List<Object> list = (List<Object>) bObj;
                if (!list.contains(SCENE)) list.add(SCENE);
                log("WP SuperWallpaperUtils.b -> " + list);
            }
            Object cObj = Xp.getStaticObjectField(swu, "c");
            if (cObj instanceof List) {
                //noinspection unchecked
                List<Object> list = (List<Object>) cObj;
                ComponentName cn = new ComponentName(SCENE, SCENE_CLS);
                if (!list.contains(cn)) list.add(cn);
                log("WP SuperWallpaperUtils.c -> " + list);
            }
        } catch (Throwable t) {
            log("WP add static lists failed: " + Log.getStackTraceString(t));
        }

        // W(updateWallpaperComponent)
        try {
            Xp.findAndHookMethod(module, 
                    "com.miui.miwallpaper.server.MiuiWallpaperManagerService",
                    cl, "W",
                    Xp.findClass("com.miui.miwallpaper.server.MiuiWallpaperData", cl),
                    boolean.class, boolean.class, String[].class,
                    new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("WP service.W enter data=" + describeData(param.args[0]));
                        }

                        @Override
                        public void after(Xp.Param param) {
                            log("WP service.W exit result=" + param.getResult() + " throwable=" + param.getThrowable());
                        }
                    });
        } catch (Throwable t) {
            log("WP hook W failed: " + t);
        }

        // R(component)
        try {
            Xp.findAndHookMethod(module, 
                    "com.miui.miwallpaper.server.MiuiWallpaperManagerService",
                    cl, "R", android.app.WallpaperManager.class, ComponentName.class, int.class,
                    new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("WP service.R component=" + param.args[1] + " which=" + param.args[2]);
                        }

                        @Override
                        public void after(Xp.Param param) {
                            log("WP service.R result=" + param.getResult() + " throwable=" + param.getThrowable());
                        }
                    });
        } catch (Throwable t) {
            log("WP hook R failed: " + t);
        }

        // P() 恢复/同步
        try {
            Xp.findAndHookMethod(module, 
                    "com.miui.miwallpaper.server.MiuiWallpaperManagerService",
                    cl, "P", new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("WP service.P enter");
                        }

                        @Override
                        public void after(Xp.Param param) {
                            log("WP service.P exit throwable=" + param.getThrowable());
                        }
                    });
        } catch (Throwable t) {
            log("WP hook P failed: " + t);
        }

        // 框架 WallpaperManager 的返回细节（R 里是反射调用，异常会被吞成 false）
        try {
            Xp.findAndHookMethod(module, 
                    "android.app.WallpaperManager", cl, "setWallpaperComponentWithFlags",
                    ComponentName.class, int.class, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("WP WallpaperManager.setComponentWithFlags enter " + param.args[0] + " flags=" + param.args[1]);
                        }

                        @Override
                        public void after(Xp.Param param) {
                            log("WP WallpaperManager.setComponentWithFlags exit result=" + param.getResult()
                                    + " throwable=" + param.getThrowable());
                            if (param.getThrowable() != null) {
                                log("WP throwable stack: " + Log.getStackTraceString(param.getThrowable()));
                            }
                        }
                    });
        } catch (Throwable t) {
            log("WP hook WallpaperManager failed: " + t);
        }

        // 提供者 call 日志
        try {
            Xp.findAndHookMethod(module, 
                    "com.miui.superwallpaper.SuperWallpaperResourceProvider",
                    cl, "call", String.class, String.class, Bundle.class,
                    new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            log("WP provider.call " + param.args[0] + "/" + param.args[1]);
                        }
                    });
        } catch (Throwable t) {
            log("WP hook provider.call failed: " + t);
        }
    }

    private static String describeData2(Object d) {
        try {
            return "id=" + Xp.getObjectField(d, "s")
                    + " pkg=" + Xp.getObjectField(d, "i")
                    + " r=" + Xp.getObjectField(d, "r")
                    + " l=" + Xp.getObjectField(d, "l")
                    + " c=" + Xp.getObjectField(d, "c");
        } catch (Throwable t) {
            return "(" + t + ")";
        }
    }

    private static String describeData(Object data) {
        if (data == null) return "null";
        try {
            return "type=" + Xp.getObjectField(data, "b")
                    + " component=" + Xp.getObjectField(data, "d")
                    + " pkg=" + Xp.getObjectField(data, "j")
                    + " which=" + Xp.getObjectField(data, "a");
        } catch (Throwable t) {
            return "(" + t + ")";
        }
    }

    // ---------------- 系统框架（system_server） ----------------

    private void hookAndroid(ClassLoader cl) {
        try {
            Class<?> svc = Class.forName("com.android.server.wallpaper.WallpaperManagerService", false, cl);
            log("ANDROID WallpaperManagerService found in system_server");
            Xp.hookAllMethods(module, svc, "setWallpaperComponent", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " args=" + java.util.Arrays.toString(param.args));
                }

                @Override
                public void after(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " exit result=" + param.getResult()
                            + " throwable=" + param.getThrowable());
                    if (param.getThrowable() != null) {
                        log("ANDROID throwable: " + Log.getStackTraceString(param.getThrowable()));
                    }
                }
            });
            Xp.hookAllMethods(module, svc, "setWallpaperComponentInternal", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " args=" + java.util.Arrays.toString(param.args));
                }

                @Override
                public void after(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " exit result=" + param.getResult()
                            + " throwable=" + param.getThrowable());
                }
            });
            // 关键：WallpaperManagerService 在绑定场景前会检查目标包是否持有 AMBIENT_WALLPAPER
            // （该权限为 signature|privileged，第三方包不可能真正持有）。这里对星陨场景包返回 GRANTED。
            final String AMBIENT = "android.permission.AMBIENT_WALLPAPER";
            try {
                Class<?> pms = Class.forName("com.android.server.pm.PackageManagerService", false, cl);
                Xp.hookAllMethods(module, pms, "checkPermission", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        if (param.args.length == 3 && AMBIENT.equals(param.args[0]) && SCENE.equals(param.args[1])) {
                            log("ANDROID grant " + AMBIENT + " -> " + param.args[1]);
                            param.setResult(android.content.pm.PackageManager.PERMISSION_GRANTED);
                        }
                    }
                });
                log("ANDROID hooked PackageManagerService.checkPermission");
            } catch (Throwable t) {
                log("ANDROID hook PackageManagerService failed: " + t);
            }
            try {
                Class<?> permSvc = Class.forName("com.android.server.pm.permission.PermissionManagerService", false, cl);
                Xp.hookAllMethods(module, permSvc, "checkPermission", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        if (param.args.length == 4 && SCENE.equals(param.args[0]) && AMBIENT.equals(param.args[1])) {
                            log("ANDROID grant(PMS) " + AMBIENT + " -> " + param.args[0]);
                            param.setResult(android.content.pm.PackageManager.PERMISSION_GRANTED);
                        }
                    }
                });
                log("ANDROID hooked PermissionManagerService.checkPermission");
            } catch (Throwable t) {
                log("ANDROID hook PermissionManagerService failed: " + t);
            }

            // 兜底：其他名字里带 Component 的方法
            Xp.hookAllMethods(module, svc, "setWallpaperComponentWithFlags", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " args=" + java.util.Arrays.toString(param.args));
                }

                @Override
                public void after(Xp.Param param) {
                    log("ANDROID " + param.method.getName() + " exit result=" + param.getResult()
                            + " throwable=" + param.getThrowable());
                }
            });
        } catch (Throwable t) {
            log("ANDROID hook WallpaperManagerService failed: " + t);
        }
        hookWakeReason(cl);
    }

    /** system_server：hook PowerManagerService 的亮屏入口，按唤醒原因判断是否生物识别唤醒。 */
    private void hookWakeReason(ClassLoader cl) {
        final String[] names = {"wakeUp", "wakeUpNoUpdateLocked", "wakeUpInternal"};
        try {
            Class<?> pms = loadSystemClass("com.android.server.power.PowerManagerService", cl);
            int n = 0;
            for (String name : names) {
                try {
                    Xp.hookAllMethods(module, pms, name, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            try {
                                String raw = rawArgs(param.args);
                                boolean bio = isBioWakeArgs(param.args);
                                log("ANDROID pms " + param.method.getName() + " args=" + raw + " bio=" + bio);
                                long now = SystemClock.elapsedRealtime();
                                if (now - sLastWakeBroadcastAt >= 40L) {
                                    sLastWakeBroadcastAt = now;
                                    sendWakeReasonBroadcast(param.thisObject, param.method.getName(), raw, bio, "ANDROID");
                                }
                            } catch (Throwable t) {
                                log("ANDROID pms wake hook err: " + t);
                            }
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    log("ANDROID pms hook " + name + " skipped: " + t);
                }
            }
            log("ANDROID wake reason hooks=" + n + " pid=" + android.os.Process.myPid());
            if (n > 0) {
                // 安装成功也广播一条（场景进程若已在运行就能看到；同时确认系统框架作用域是否生效）
                sendWakeReasonBroadcast(null, "hookInstalled n=" + n, "[]", false, "ANDROID");
            }
        } catch (Throwable t) {
            log("ANDROID hook PowerManagerService failed: " + t);
        }
    }

    /** 系统框架类加载：优先模块传入的 classLoader，失败再试系统 ClassLoader（system_server 类在 services.jar）。 */
    private static Class<?> loadSystemClass(String name, ClassLoader cl) throws ClassNotFoundException {
        Throwable err = null;
        if (cl != null) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable t) {
                err = t;
            }
        }
        try {
            return Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable t) {
            if (err != null) throw new ClassNotFoundException(name + " (cl=" + err + ", sys=" + t + ")", t);
            throw new ClassNotFoundException(name, t);
        }
    }

    /** 任一 int 参数为 17（WAKE_REASON_BIOMETRIC）或字符串参数含生物特征关键词即判为生物识别唤醒。 */
    private static boolean isBioWakeArgs(Object[] args) {
        if (args == null) return false;
        for (Object a : args) {
            if (a instanceof Integer) {
                if (((Integer) a).intValue() == 17) return true;
            } else if (a instanceof String) {
                String s = ((String) a).toLowerCase();
                if (s.contains("finger") || s.contains("biometric") || s.contains("face")
                        || s.contains("udfps") || s.contains("iris")) return true;
            }
        }
        return false;
    }

    private static String rawArgs(Object[] args) {
        if (args == null) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            Object a = args[i];
            if (a instanceof String) sb.append('"').append(a).append('"');
            else sb.append(a);
        }
        return sb.append(']').toString();
    }

    private static void sendWakeReasonBroadcast(Object srcObj, String method, String raw, boolean bio, String fromTag) {
        try {
            Context ctx = null;
            if (srcObj instanceof Context) {
                ctx = (Context) srcObj;
            } else if (srcObj != null) {
                try {
                    Object c = Xp.getObjectField(srcObj, "mContext");
                    if (c instanceof Context) ctx = (Context) c;
                } catch (Throwable ignored) {
                }
            }
            if (ctx == null) {
                try {
                    Object c = Xp.getObjectField(srcObj, "mContext");
                    if (c instanceof Context) ctx = (Context) c;
                } catch (Throwable ignored) {
                }
            }
            if (ctx == null) ctx = appContext();
            if (ctx == null) {
                log(fromTag + " wake reason broadcast: ctx null");
                return;
            }
            Intent it = new Intent(ACTION_WAKE_REASON);
            it.setPackage(SCENE);
            it.putExtra("biometric", bio);
            it.putExtra("method", fromTag + ":" + method);
            it.putExtra("details", raw);
            it.addFlags(0x10000000);
            ctx.sendBroadcast(it);
            log(fromTag + " wake reason broadcast -> " + SCENE + " bio=" + bio + " via=" + method);
        } catch (Throwable t) {
            log(fromTag + " wake reason broadcast failed: " + t);
        }
    }

    /** SystemUI 进程：hook PowerManager.wakeUp 全部重载（客户端调用点），提前判断是否生物识别唤醒。 */
    private void hookSysUiWake(final ClassLoader cl) {
        try {
            Class<?> pm = Xp.findClass("android.os.PowerManager", cl);
            int n = 0;
            for (Method m : pm.getDeclaredMethods()) {
                if (!"wakeUp".equals(m.getName())) continue;
                try {
                    Xp.install(module, m, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param param) {
                            try {
                                String raw = rawArgs(param.args);
                                boolean bio = isBioWakeArgs(param.args);
                                long now = SystemClock.elapsedRealtime();
                                log("SYSUI power wakeUp args=" + raw + " bio=" + bio);
                                if (now - sLastWakeBroadcastAt >= 30L) {
                                    sLastWakeBroadcastAt = now;
                                    sendWakeReasonBroadcast(null, "PowerManager.wakeUp", raw, bio, "SYSUI");
                                }
                            } catch (Throwable t) {
                                log("SYSUI wakeUp hook err: " + t);
                            }
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    log("SYSUI hook PowerManager." + m.getName() + " failed: " + t);
                }
            }
            log("SYSUI power wakeUp hooks=" + n);
        } catch (Throwable t) {
            log("SYSUI hook PowerManager failed: " + t);
        }

    }

    // ---------------- 场景进程：唤醒证据接收与解屏动画提前触发 ----------------

    /** 场景进程：接收亮屏源头（SystemUI PowerManager.wakeUp / system_server）广播的唤醒原因。 */
    private static void installWakeReasonReceiver(final Object engine, final Object swObj) {
        try {
            Context ctx = null;
            try {
                Object c = Xp.getObjectField(engine, "mContext");
                if (c instanceof Context) ctx = (Context) c;
            } catch (Throwable ignored) {
            }
            if (ctx == null && swObj instanceof Context) ctx = (Context) swObj;
            if (ctx == null) ctx = appContext();
            if (ctx == null) {
                log("SCENE wake receiver: ctx null");
                return;
            }
            BroadcastReceiver rcv = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        if (intent == null) return;
                        String action = intent.getAction();
                        if (ACTION_PREFS.equals(action)) {
                            boolean has = false;
                            int a = (int) sAnimAodAdjMs;
                            int l = (int) sAnimLockAdjMs;
                            if (intent.hasExtra(KEY_AOD_DESK_ADJ)) {
                                a = intent.getIntExtra(KEY_AOD_DESK_ADJ, a);
                                has = true;
                            }
                            if (intent.hasExtra(KEY_LOCK_DESK_ADJ)) {
                                l = intent.getIntExtra(KEY_LOCK_DESK_ADJ, l);
                                has = true;
                            }
                            if (has) applyAnimPrefsValues(a, l, "prefs-broadcast");
                            return;
                        }
                        if (ACTION_UNLOCK_EARLY.equals(action)) {
                            String type = intent.getStringExtra("type");
                            log("SCENE unlockEarly evidence type=" + type);
                            handleUnlockEarly(type);
                            return;
                        }
                        boolean bio = intent.getBooleanExtra("biometric", false);
                        String details = intent.getStringExtra("details");
                        String mth = intent.getStringExtra("method");
                        long now = SystemClock.elapsedRealtime();
                        sLastWakeEvidenceAt = now;
                        sLastWakeEvidenceBio = bio;
                        sLastWakeEvidenceVia = mth;
                        if (bio) sBiometricWakeAt = now;
                        log("SCENE wake evidence recv bio=" + bio + " via=" + mth + " details=" + details);
                    } catch (Throwable t) {
                        log("SCENE wake receiver err: " + t);
                    }
                }
            };
            IntentFilter f = new IntentFilter(ACTION_WAKE_REASON);
            f.addAction(ACTION_PREFS);
            f.addAction(ACTION_UNLOCK_EARLY);
            try {
                ctx.registerReceiver(rcv, f, Context.RECEIVER_EXPORTED);
            } catch (Throwable t) {
                ctx.registerReceiver(rcv, f);
            }
            sWakeRecvReady = true;
            log("SCENE wake reason receiver registered ctx=" + ctx.getClass().getName());
            loadAnimPrefsAsync(ctx);
        } catch (Throwable t) {
            log("SCENE installWakeReasonReceiver failed: " + t);
        }
    }

    /** 跳过了 Lock 但生物识别最终没通过（仍停锁屏）时，兜底补发 Lock 显示锁屏画面。 */
    private static void scheduleSkipLockFallback(final Object sw, final long gen) {
        try {
            final Handler h = (Handler) Xp.getObjectField(sw, "mHandler");
            if (h == null) {
                log("SCENE skipLock fallback: mHandler null");
                return;
            }
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (gen != sSkipLockGen) return;
                        KeyguardManager km = keyguardOf(sw);
                        boolean locked = km != null && km.isKeyguardLocked();
                        boolean screenOn = true;
                        try {
                            screenOn = Xp.getBooleanField(sw, "mScreenOn");
                        } catch (Throwable ignored) {
                        }
                        String ev = (String) Xp.getObjectField(sw, "mStateEvent");
                        if (!locked || !screenOn) {
                            log("SCENE skipLock fallback cancel gen=" + gen + " locked=" + locked
                                    + " screenOn=" + screenOn + " ev=" + ev);
                            if (!locked) {
                                sSkipLockGen = 0L;
                                sSkipLockAt = 0L;
                            }
                            return;
                        }
                        sSkipLockGen = 0L;
                        sSkipLockAt = 0L;
                        log("SCENE skipLock fallback: still locked after " + SKIP_LOCK_FALLBACK_MS
                                + "ms -> resend Lock (ev=" + ev + ")");
                        Xp.callMethod(sw, "sendFilamentMessage", "Lock");
                    } catch (Throwable t) {
                        log("SCENE skipLock fallback err: " + t);
                    }
                }
            }, SKIP_LOCK_FALLBACK_MS);
        } catch (Throwable t) {
            log("SCENE scheduleSkipLockFallback failed: " + t);
        }
    }

    /** v2.18：跳过 Lock 后不等 keyguard gone，亮屏瞬间就触发 AOD→桌面（onKeyguardGoingAway），让过渡动画与解锁并行。 */
    private static void triggerEarlyGoingAway(final Object sw, final long gen) {
        try {
            final Method ga = sGoingAwayMethod;
            final Object engine = sEngineRef;
            final Handler h = sEngineHandler;
            if (ga == null || engine == null || h == null) {
                log("SCENE earlyDesk: refs missing (ga=" + (ga != null) + " engine=" + (engine != null)
                        + " handler=" + (h != null) + ")");
                return;
            }
            final long delay = sAnimAodDelayMs;
            log("SCENE earlyDesk: scheduled in " + delay + "ms (gen=" + gen + ")");
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (gen != sSkipLockGen) return;
                        String wsNow = (String) Xp.getObjectField(engine, "mWallpaperState");
                        String evNow = (String) Xp.getObjectField(sw, "mStateEvent");
                        if ("show_desk".equals(wsNow) || "Desk".equals(evNow)) {
                            log("SCENE earlyDesk: already desk (state=" + wsNow + " event=" + evNow + "), skip duplicate");
                            return;
                        }
                        KeyguardManager km = keyguardOf(sw);
                        boolean locked = km != null && km.isKeyguardLocked();
                        log("SCENE earlyDesk: trigger onKeyguardGoingAway at wake (gen=" + gen + ", locked=" + locked
                                + ", delay=" + delay + "ms)");
                        ga.invoke(engine);
                        log("SCENE earlyDesk: onKeyguardGoingAway invoked ok");
                    } catch (Throwable t) {
                        log("SCENE earlyDesk err: " + t);
                    }
                }
            }, delay);
        } catch (Throwable t) {
            log("SCENE triggerEarlyGoingAway failed: " + t);
        }
    }

    /** 读取滑块偏移并换算为实际延迟（基准 + 偏移，夹在 0..800ms），只对变化打日志。 */
    private static void applyAnimPrefsValues(int aodAdj, int lockAdj, String from) {
        long aAdj = clampAdjMs(aodAdj);
        long lAdj = clampAdjMs(lockAdj);
        long a = clampDelayMs(BASE_AOD_DELAY_MS + aAdj);
        long l = clampDelayMs(BASE_LOCK_DELAY_MS + lAdj);
        boolean changed = (a != sAnimAodDelayMs) || (l != sAnimLockDelayMs);
        sAnimAodAdjMs = aAdj;
        sAnimLockAdjMs = lAdj;
        sAnimAodDelayMs = a;
        sAnimLockDelayMs = l;
        if (changed) {
            log("SCENE anim cfg updated from " + from + ": aodAdj=" + aAdj + "ms->delay=" + a
                    + "ms lockAdj=" + lAdj + "ms->delay=" + l + "ms");
        }
    }

    private static long clampAdjMs(int v) {
        if (v < -500) return -500L;
        if (v > 500) return 500L;
        return (long) v;
    }

    private static long clampDelayMs(long v) {
        if (v < 0) return 0L;
        if (v > ANIM_DELAY_MAX_MS) return ANIM_DELAY_MAX_MS;
        return v;
    }

    /** 场景进程启动时异步从模块 ContentProvider 拉一次当前配置（不阻塞主线程）。 */
    private static void loadAnimPrefsAsync(final Context ctx) {
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Bundle b = ctx.getContentResolver().call(
                                android.net.Uri.parse("content://com.qtanim.module.status"),
                                "prefs", null, null);
                        if (b == null) {
                            log("SCENE anim cfg provider: null bundle (keep defaults)");
                            return;
                        }
                        int a = b.getInt(KEY_AOD_DESK_ADJ, (int) sAnimAodAdjMs);
                        int l = b.getInt(KEY_LOCK_DESK_ADJ, (int) sAnimLockAdjMs);
                        log("SCENE anim cfg provider: aodAdj=" + a + "ms lockAdj=" + l + "ms");
                        applyAnimPrefsValues(a, l, "provider");
                    } catch (Throwable t) {
                        log("SCENE anim cfg provider err: " + t);
                    }
                }
            }, "SWP-anim-cfg").start();
        } catch (Throwable t) {
            log("SCENE loadAnimPrefsAsync err: " + t);
        }
    }

    /**
     * 锁屏解锁预告（SystemUI 指纹识别通过/上滑解锁）：锁屏态下提前触发 锁屏→桌面 过渡，
     * 延迟由滑块 anim_lock_desk_adj（基准 100ms + 偏移）控制；若超时仍锁着则补发 ForceLock 还原锁屏画面。
     */
    private static void handleUnlockEarly(final String type) {
        final Object engine = sEngineRef;
        final Object sw = sSwRef;
        final Handler h = sEngineHandler;
        final Method ga = sGoingAwayMethod;
        if (engine == null || sw == null || h == null || ga == null) {
            log("SCENE unlockEarly: refs missing (engine=" + (engine != null) + " sw=" + (sw != null)
                    + " h=" + (h != null) + " ga=" + (ga != null) + ")");
            return;
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    String ws = (String) Xp.getObjectField(engine, "mWallpaperState");
                    String ev = (String) Xp.getObjectField(sw, "mStateEvent");
                    boolean lockLike = "Lock".equals(ev) || "ForceLock".equals(ev);
                    if (!"show_lock".equals(ws) || !lockLike) {
                        log("SCENE unlockEarly ignored type=" + type + " state=" + ws + " event=" + ev);
                        return;
                    }
                    final long gen = ++sLockEarlyGen;
                    final long delay = sAnimLockDelayMs;
                    log("SCENE unlockEarly type=" + type + " -> trigger goingAway in " + delay + "ms (gen=" + gen + ")");
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (gen != sLockEarlyGen) return;
                                String wsNow = (String) Xp.getObjectField(engine, "mWallpaperState");
                                String evNow = (String) Xp.getObjectField(sw, "mStateEvent");
                                if ("show_desk".equals(wsNow) || "Desk".equals(evNow)) {
                                    sLockEarlyGen = 0L;
                                    log("SCENE unlockEarly: already desk (state=" + wsNow + " event=" + evNow + "), skip duplicate");
                                    return;
                                }
                                log("SCENE unlockEarly: trigger onKeyguardGoingAway (gen=" + gen + ", delay=" + delay + "ms)");
                                ga.invoke(engine);
                                log("SCENE unlockEarly: onKeyguardGoingAway invoked ok");
                            } catch (Throwable t) {
                                log("SCENE unlockEarly trigger err: " + t);
                            }
                        }
                    }, delay);
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (gen != sLockEarlyGen) return;
                                KeyguardManager km = keyguardOf(sw);
                                boolean locked = km != null && km.isKeyguardLocked();
                                if (!locked) {
                                    sLockEarlyGen = 0L;
                                    log("SCENE unlockEarly fallback: unlocked ok gen=" + gen);
                                    return;
                                }
                                String ws2 = (String) Xp.getObjectField(engine, "mWallpaperState");
                                if ("show_lock".equals(ws2)) {
                                    log("SCENE unlockEarly fallback: still locked but wallpaper=show_lock gen=" + gen);
                                    return;
                                }
                                sLockEarlyGen = 0L;
                                log("SCENE unlockEarly fallback: still locked after " + LOCK_EARLY_FALLBACK_MS
                                        + "ms, state=" + ws2 + " -> resend ForceLock");
                                Xp.callMethod(sw, "sendFilamentMessage", "ForceLock");
                            } catch (Throwable t) {
                                log("SCENE unlockEarly fallback err: " + t);
                            }
                        }
                    }, delay + LOCK_EARLY_FALLBACK_MS);
                } catch (Throwable t) {
                    log("SCENE handleUnlockEarly err: " + t);
                }
            }
        });
    }

    private void hookScene(final ClassLoader cl) {
        try {
            final Class<?> sw = Xp.findClass("com.miui.miwallpaper.basesuperwallpaper.SuperWallpaper", cl);
            final Class<?> eng = Xp.findClass("com.miui.miwallpaper.basesuperwallpaper.SuperWallpaper$SuperWallpaperEngine", cl);

            Xp.findAndHookMethod(module, sw, "onCreate", new Xp.Hook() {
                @Override
                public void after(Xp.Param param) {
                    log("SCENE SuperWallpaper.onCreate this=" + param.thisObject.getClass().getName()
                            + " throwable=" + param.getThrowable());
                }
            });

            // 状态事件命令：android.wallpaper.goingtosleep / wakingup / keyguardgoingaway / action_aod ...
            // v2.8：恢复原厂三态切换（桌面/锁屏/息屏 Sleep 态）。不再吞掉 AOD 命令，让基类走
            // onGoingToSleep -> goToAodState -> "AOD_*" 的原厂路径，场景自带的息屏素材和
            // 过渡动画完整保留；系统级全屏 AOD 内容仍由系统侧门控（aod_using_super_wallpaper=0
            // + 全屏 AOD 支持门）保证。
            Xp.hookAllMethods(module, eng, "onCommand", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    String action = String.valueOf(param.args[0]);
                    boolean preview = param.args.length > 5 && Boolean.TRUE.equals(param.args[5]);
                    long wNow = SystemClock.elapsedRealtime();
                    long wAgo = sLastWakeEvidenceAt > 0 ? (wNow - sLastWakeEvidenceAt) : -1L;
                    log("SCENE Engine.onCommand action=" + action + " preview=" + preview
                            + " state=" + stateOfEngine(param.thisObject)
                            + (action != null && action.endsWith("wakingup")
                            ? " recvReady=" + sWakeRecvReady + " evidBio=" + sLastWakeEvidenceBio
                              + " evidAgo=" + wAgo + "ms via=" + sLastWakeEvidenceVia : ""));
                }
            });

            // AOD 场景门：场景进程内强制认为「AOD 已开启 + 使用超级壁纸 AOD 样式」。
            // 系统侧 aod_using_super_wallpaper 已被本模块清零（保证 AOD 插件走全屏 AOD/锁屏样式内容），
            // 但场景进程要按原厂分支进入 SLEEP 态：goingtosleep -> goToAodState -> "AOD_*"
            // -> StarfallPlayer.requestState(SLEEP, animate=true)。
            try {
                Class<?> aodUtils = Xp.findClass("com.miui.miwallpaper.baselib.utils.AodUtils", cl);
                Xp.findAndHookMethod(module, aodUtils, "isAodUsingSuperWallpaperStyle", Context.class,
                        new Xp.Hook() {
                            @Override
                            public void before(Xp.Param param) {
                                param.setResult(true);
                            }
                        });
                Xp.findAndHookMethod(module, aodUtils, "isAodOpened", Context.class,
                        new Xp.Hook() {
                            @Override
                            public void before(Xp.Param param) {
                                param.setResult(true);
                            }
                        });
                log("SCENE AodUtils.isAodUsingSuperWallpaperStyle/isAodOpened -> true (scene AOD/Sleep restored)");
            } catch (Throwable t) {
                log("SCENE hook AodUtils gates failed: " + t);
            }

            Xp.hookAllMethods(module, eng, "onVisibilityChanged", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("SCENE Engine.onVisibilityChanged visible=" + param.args[0] + " state=" + stateOfEngine(param.thisObject));
                }
            });

            Xp.hookAllMethods(module, eng, "onAmbientModeChanged", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("SCENE Engine.onAmbientModeChanged inAmbient=" + param.args[0] + " state=" + stateOfEngine(param.thisObject));
                }
            });

            Xp.hookAllMethods(module, sw, "assignSuperWallpaperState", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("SCENE assignState event=" + param.args[0] + " " + stateOfSw(param.thisObject));
                }

                @Override
                public void after(Xp.Param param) {
                    log("SCENE assignState done " + stateOfSw(param.thisObject));
                }
            });

            Xp.hookAllMethods(module, sw, "gotoAod", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("SCENE gotoAod " + stateOfSw(param.thisObject));
                }
            });

            Xp.hookAllMethods(module, sw, "screenOff", new Xp.Hook() {
                @Override
                public void before(Xp.Param param) {
                    log("SCENE screenOff " + stateOfSw(param.thisObject));
                }
            });

            // (C) 进入 AOD 时，基类 sendAodYInitPosBroadcast 会反射调用 BroadcastOptions.setInteractive(boolean)，
            //     本机框架没有这个隐藏方法 → 抛 NoSuchMethodException → "com.miui.miwallpaper.aod_init_positon"
            //     广播从未发出。息屏端收不到壁纸 AOD 位置事件，时钟/通知容器就会一直处于 pending 隐藏状态。
            //     这里整段替换成直接 sendBroadcast（并顺手补上写安全设置，失败只记日志）。
            try {
                Xp.findAndHookMethod(module, sw, "sendAodYInitPosBroadcast", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        param.setResult(null);
                        try {
                            Context ctx = (Context) Xp.callMethod(param.thisObject, "getBaseContext");
                            int cur = Xp.getIntField(param.thisObject, "mAodYPos");
                            int pos = 0;
                            try {
                                Class<?> aodUtils = Xp.findClass("com.miui.miwallpaper.baselib.utils.AodUtils", cl);
                                pos = (int) Xp.callStaticMethod(aodUtils, "getNextAodYPos", ctx, cur);
                            } catch (Throwable t) {
                                log("SCENE getNextAodYPos failed: " + t);
                            }
                            if (pos <= 0) {
                                pos = ctx.getResources().getDisplayMetrics().heightPixels / 2;
                            }
                            Intent it = new Intent("com.miui.miwallpaper.aod_init_positon");
                            it.putExtra("aod_position", pos);
                            // 注意：不能 setPackage("com.miui.aod")。息屏 Doze 插件实际跑在 com.android.systemui 进程，
                            // 接收器是用 SystemUI 的 Context 动态注册的，指定包名会投递不到。
                            it.addFlags(0x10000000); // Intent.FLAG_RECEIVER_FOREGROUND
                            ctx.sendBroadcast(it);
                            log("SCENE aod_init_positon sent pos=" + pos + " (cur=" + cur + ", bypass BroadcastOptions)");
                            try {
                                Class<?> su = Xp.findClass("com.miui.miwallpaper.basesuperwallpaper.SuperWallpaperUtils", cl);
                                Object r = Xp.callStaticMethod(su, "setSuperWallpaperPosition", ctx, pos);
                                log("SCENE setSuperWallpaperPosition -> " + r);
                            } catch (Throwable t) {
                                log("SCENE setSuperWallpaperPosition skipped: " + t);
                            }
                        } catch (Throwable t) {
                            log("SCENE aod_init_positon send failed: " + t);
                        }
                    }
                });
                log("SCENE hooked sendAodYInitPosBroadcast");
            } catch (Throwable t) {
                log("SCENE hook sendAodYInitPosBroadcast failed: " + t);
            }

            // (A) AOD 亮屏进入锁屏时，基类在 isAodOpened && 使用超级壁纸样式 && 系统认为类型为 super_wallpaper
            //     时才发 "Lock"（带转场）；否则发 "ForceLock"（直接跳变）。我们的包类型记录可能不是 super_wallpaper，
            //     导致 AOD→锁屏没有动画。这里在从 AOD 状态亮屏且锁屏仍锁定时，把 ForceLock 换成 Lock。
            // v2.15：动画逻辑完全恢复 2.3 原样 —— 只做 ForceLock->Lock 补丁，不加暂扣/跳过/证据判断。
            try {
                Xp.findAndHookMethod(module, sw, "sendFilamentMessage", String.class, new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        try {
                            String msg = (String) param.args[0];
                            if (!"Lock".equals(msg) && !"ForceLock".equals(msg)) return;
                            String prev = (String) Xp.getObjectField(param.thisObject, "mStateEvent");
                            boolean preview = Xp.getBooleanField(param.thisObject, "mIsPreview");
                            KeyguardManager km = keyguardOf(param.thisObject);
                            boolean locked = km != null && km.isKeyguardLocked();
                            if ("ForceLock".equals(msg) && !preview && locked && prev != null && prev.toUpperCase().startsWith("AOD")) {
                                param.args[0] = "Lock";
                                log("SCENE patch ForceLock -> Lock (from " + prev + ", keyguard locked)");
                            }
                            // v2.16：生物识别唤醒证据新鲜 -> 跳过 Lock，留在 SLEEP/AOD 等解锁一步直达桌面
                            long now = SystemClock.elapsedRealtime();
                            long bioAgo = now - sBiometricWakeAt;
                            if (!preview && sBiometricWakeAt > 0 && bioAgo >= 0 && bioAgo <= WAKE_EVIDENCE_WINDOW_MS) {
                                sBiometricWakeAt = 0L;
                                sSkippingLock.set(Boolean.TRUE);
                                param.setResult(null);
                                long gen = ++sSkipLockGen;
                                sSkipLockAt = now;
                                log("SCENE skip " + param.args[0] + " (biometric wake " + bioAgo + "ms ago, prev=" + prev
                                        + ", locked=" + locked + ") -> stay AOD/SLEEP, wait for unlock");
                                scheduleSkipLockFallback(param.thisObject, gen);
                                // v2.18：解屏动画不再等 keyguard 真正消失（约 +500ms），亮屏瞬间就开始 AOD→桌面过渡，
                                // 与系统解锁过程并行，解锁完成时动画已基本到位，避免「解了锁才开始动画」。
                                triggerEarlyGoingAway(param.thisObject, gen);
                            }
                        } catch (Throwable t) {
                            log("SCENE sendFilamentMessage hook error: " + t);
                        }
                    }

                    @Override
                    public void after(Xp.Param param) {
                        if (Boolean.TRUE.equals(sSkippingLock.get())) {
                            sSkippingLock.remove();
                            log("SCENE sent=SKIPPED " + stateOfSw(param.thisObject));
                            return;
                        }
                        if (param.args != null && param.args.length > 0 && param.args[0] instanceof String) {
                            log("SCENE sent=" + param.args[0] + " " + stateOfSw(param.thisObject));
                        }
                    }
                });
            } catch (Throwable t) {
                log("SCENE hook sendFilamentMessage failed: " + t);
            }

            // (B) 锁屏状态解锁进入桌面时，系统没有把 android.wallpaper.keyguardgoingaway 命令送到场景引擎
            //     （日志里只有 wakingup/goingtosleep）。场景自己的广播接收器也收不到 USER_PRESENT。
            //     用 50ms 轮询 KeyguardManager：屏幕解锁且当前仍是 Lock 态时，主动调用引擎的 onKeyguardGoingAway()。
            // v2.15：恢复 2.3 原样（不再装解屏广播接收器、不再提前广播/证据判断）。
            try {
                Xp.findAndHookMethod(module, eng, "onCreate", SurfaceHolder.class, new Xp.Hook() {
                    @Override
                    public void after(Xp.Param param) {
                        try {
                            installWakeReasonReceiver(param.thisObject, Xp.getObjectField(param.thisObject, "this$0"));
                        } catch (Throwable t) {
                            log("SCENE install wake receiver err: " + t);
                        }
                        startUnlockWatcher(param.thisObject, eng);
                    }
                });
            } catch (Throwable t) {
                log("SCENE hook Engine.onCreate failed: " + t);
            }

            // (D)(E) v2.8 已移除：不再改写 SceneModel 的 SLEEP 态，也不再放慢/延迟息屏动画。
            //     场景的 SLEEP 态素材（样式自带息屏画面/循环）与三态 Spring 过渡按原厂逻辑运行。

            log("SCENE hooked events");
        } catch (Throwable t) {
            log("SCENE hook onCreate failed: " + Log.getStackTraceString(t));
        }
    }
    private static String stateOfSw(Object sw) {
        try {
            return "mState=" + Xp.getIntField(sw, "mState")
                    + " mPreState=" + Xp.getIntField(sw, "mPreState")
                    + " mStateEvent=" + Xp.getObjectField(sw, "mStateEvent")
                    + " screenOn=" + Xp.getBooleanField(sw, "mScreenOn")
                    + " screenOff=" + Xp.getBooleanField(sw, "mScreenOff")
                    + " hadUnlocked=" + Xp.getBooleanField(sw, "mHadUnLocked");
        } catch (Throwable t) {
            return "state?(" + t + ")";
        }
    }

    private static String stateOfEngine(Object eng) {
        try {
            return Xp.getObjectField(eng, "mWallpaperState") + "";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static KeyguardManager keyguardOf(Object sw) {
        try {
            Object eng = Xp.getObjectField(sw, "mSuperWallpaperEngine");
            if (eng != null) {
                Object km = Xp.getObjectField(eng, "mKeyguardManager");
                if (km instanceof KeyguardManager) return (KeyguardManager) km;
                Object ctx = Xp.getObjectField(eng, "mContext");
                if (ctx instanceof Context) return (KeyguardManager) ((Context) ctx).getSystemService(Context.KEYGUARD_SERVICE);
            }
            if (sw instanceof Context) return (KeyguardManager) ((Context) sw).getSystemService(Context.KEYGUARD_SERVICE);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void startUnlockWatcher(final Object engine, final Class<?> baseEng) {
        try {
            final Object sw = Xp.getObjectField(engine, "this$0");
            final Handler h = (Handler) Xp.getObjectField(sw, "mHandler");
            if (h == null) {
                log("SCENE watcher: mHandler is null");
                return;
            }
            // 关键：真实引擎是子类 EarthSuperWallpaper$EarthEngine，onKeyguardGoingAway 是基类里的 private 方法。
            // Xp.callMethod(engine, ...) 会按运行时子类找方法而抛 NoSuchMethodError，必须用基类的 Method。
            final Method goingAway = Xp.findMethodExact(baseEng, "onKeyguardGoingAway");
            goingAway.setAccessible(true);
            sEngineRef = engine;
            sSwRef = sw;
            sEngineHandler = h;
            sGoingAwayMethod = goingAway;
            h.postDelayed(new Runnable() {
                private boolean loggedFail = false;

                @Override
                public void run() {
                    long nextMs = 300L;   // 默认慢档（约 3Hz）：日常桌面态/息屏不再 20Hz 空转
                    try {
                        String ev = (String) Xp.getObjectField(sw, "mStateEvent");
                        String ws = (String) Xp.getObjectField(engine, "mWallpaperState");
                        KeyguardManager km = keyguardOf(sw);
                        boolean locked = km != null && km.isKeyguardLocked();
                        long now = SystemClock.elapsedRealtime();
                        boolean skipPending = sSkipLockGen > 0 && now - sSkipLockAt <= 3000L;
                        boolean lockLike = "Lock".equals(ev) || "ForceLock".equals(ev) || skipPending;
                        boolean stateOk = "show_lock".equals(ws) || (skipPending && "show_aod".equals(ws));
                        boolean screenOn = true;
                        try {
                            screenOn = Xp.getBooleanField(sw, "mScreenOn");
                        } catch (Throwable ignored) {
                        }
                        // 仅「亮屏 + 仍处锁屏事件/show_lock（或跳过锁屏的 3s 窗口）」需要 50ms 精细轮询
                        // 以捕捉解锁瞬间；息屏 AOD、桌面态、已解锁时降到 300ms，减少常驻唤醒。
                        if (screenOn && lockLike && stateOk) nextMs = 50L;
                        if (!locked && lockLike && stateOk) {
                            log("SCENE watcher: keyguard gone while event=" + ev + " state=" + ws + " skip=" + skipPending + " -> onKeyguardGoingAway");
                            if (skipPending) {
                                sSkipLockGen = 0L;
                                sSkipLockAt = 0L;
                            }
                            goingAway.invoke(engine);
                            log("SCENE watcher: onKeyguardGoingAway invoked ok");
                        }
                        loggedFail = false;
                    } catch (Throwable t) {
                        if (!loggedFail) {
                            log("SCENE watcher tick error: " + Log.getStackTraceString(t));
                            loggedFail = true;
                        }
                    }
                    try {
                        h.postDelayed(this, nextMs);
                    } catch (Throwable ignored) {
                    }
                }
            }, 80);
            log("SCENE unlock watcher started");
        } catch (Throwable t) {
            log("SCENE startUnlockWatcher failed: " + Log.getStackTraceString(t));
        }
    }

    // ---------------- 息屏（com.miui.aod 的 Doze 插件）：时钟/通知显示护航 ----------------
    // 关键：MIUIAod.apk 只是 SystemUI 的 Doze 插件（com.android.systemui.action.PLUGIN_DOZE），
    // DozeHost / AODView / AODUpdatePositionController / SuperWallpaperReceiver 实际运行在
    // com.android.systemui 进程里（由插件 ClassLoader 加载），所以要在 SystemUI 进程里等插件类加载后再挂钩。

    private static final String[] AOD_TARGETS = new String[]{
            "com.miui.aod.DozeHost",
            "com.miui.aod.AODView",
            "com.miui.aod.AODUpdatePositionController",
            "com.miui.aod.superwallpaper.SuperWallpaperReceiver",
            "com.miui.aod.doze.DozeServicePluginImpl",
            "com.miui.aod.Utils"
    };
    private static final java.util.Set<String> AOD_HOOKED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private void hookSysUi(final ClassLoader cl) {
        // v2.17：SystemUI 进程侧亮屏源头判断（与 system_server 侧互为备份/兜底）。
        // 指纹/人脸解锁在 AOD 上通常由 SystemUI 的解锁控制器调 PowerManager.wakeUp 亮屏。
        hookSysUiWake(cl);
        // ===== 不再让超级壁纸接管 AOD：全屏 AOD / 和锁屏样式一致 交还系统 =====
        // (1) 任何进程把 Settings.Secure["aod_using_super_wallpaper"] 写成 1 都在此被改成 0。
        //     AOD 插件收到应用状态广播后会写这个键，置 1 后息屏变成超级壁纸 AOD 样式
        //     （壁纸 AOD 场景 + 超级壁纸时钟、没有锁屏时钟/通知）。
        hookSecureAodSuperWallpaperGate(cl, "SYSUI");

        // (2) 全屏 AOD 壁纸类型支持门：超级壁纸占锁屏时 MiuiFullAodManager.onWallpaperChanged()
        //     会把 isWallpaperTypeSupport 置 false（多排除了 super_wallpaper），随后 updateSettings()
        //     写 full_screen_aod_support=0 / full_screen_aod_disable_reason|=2 / full_screen_aod_on=0，
        //     全屏 AOD（和锁屏样式一致）被系统关掉。这里只去掉 super_wallpaper 排除项，其他判断保留。
        try {
            Class<?> fullAod = Xp.findClass("com.android.keyguard.fullaod.MiuiFullAodManager", cl);
            Xp.findAndHookMethod(module, fullAod, "onWallpaperChanged", new Xp.Hook() {
                @Override
                public void after(Xp.Param param) {
                    try {
                        Object mgr = Xp.getObjectField(param.thisObject, "mMiuiKeyguardWallPaperManager");
                        boolean defTheme = Boolean.TRUE.equals(Xp.callMethod(mgr, "isDefaultLockScreenTheme"));
                        boolean miuiComp = Boolean.TRUE.equals(Xp.callMethod(mgr, "isMiuiWallpaperComponentUsing"));
                        boolean support = defTheme && miuiComp;
                        Xp.setObjectField(param.thisObject, "isWallpaperTypeSupport", Boolean.valueOf(support));
                        log("SYSUI fullAOD isWallpaperTypeSupport -> " + support
                                + " (defTheme=" + defTheme + " miuiComp=" + miuiComp + ")");
                        // 让原厂逻辑按修正后的值重算 settings（full_screen_aod_support/disable_reason）
                        try {
                            Xp.callMethod(param.thisObject, "updateSettings");
                        } catch (Throwable t) {
                            log("SYSUI fullAOD updateSettings skipped: " + t);
                        }
                        try {
                            Context c = appContext();
                            if (c != null) {
                                log("SYSUI fullAOD settings: support=" + Settings.Secure.getInt(
                                        c.getContentResolver(), "full_screen_aod_support", -1)
                                        + " disable_reason=" + Settings.Secure.getInt(
                                        c.getContentResolver(), "full_screen_aod_disable_reason", -1)
                                        + " on=" + Settings.Secure.getInt(
                                        c.getContentResolver(), "full_screen_aod_on", -1));
                            }
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable t) {
                        log("SYSUI fullAOD onWallpaperChanged patch err: " + t);
                    }
                }
            });
            log("SYSUI hooked MiuiFullAodManager.onWallpaperChanged");
        } catch (Throwable t) {
            log("SYSUI hook MiuiFullAodManager skipped: " + t);
        }

        try {
            Xp.install(module, Xp.findMethodExact(ClassLoader.class, "loadClass", String.class), new Xp.Hook() {
                @Override
                public void after(Xp.Param param) {
                    onClassLoaded(param);
                }
            });
            log("SYSUI hooked ClassLoader.loadClass(String) (waiting for MIUIAod plugin classes)");
        } catch (Throwable t) {
            log("SYSUI hook ClassLoader.loadClass(String) failed: " + Log.getStackTraceString(t));
        }
        try {
            Xp.install(module, Xp.findMethodExact(ClassLoader.class, "loadClass", String.class, boolean.class), new Xp.Hook() {
                @Override
                public void after(Xp.Param param) {
                    onClassLoaded(param);
                }
            });
            log("SYSUI hooked ClassLoader.loadClass(String,boolean)");
        } catch (Throwable t) {
            log("SYSUI hook ClassLoader.loadClass(String,boolean) failed: " + Log.getStackTraceString(t));
        }
        // 保险：如果插件类此前已经加载（模块热加载等场景），尝试直接找一次
        for (String n : AOD_TARGETS) {
            try {
                Class<?> c = Xp.findClassIfExists(n, cl);
                if (c != null) installAodHook(c);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void onClassLoaded(Xp.Param param) {
        try {
            if (param.hasThrowable() || param.args == null || param.args.length == 0) return;
            Object nameObj = param.args[0];
            if (!(nameObj instanceof String)) return;
            String name = (String) nameObj;
            if (!isAodTarget(name) || AOD_HOOKED.contains(name)) return;
            Object res = param.result;
            if (!(res instanceof Class)) return;
            installAodHook((Class<?>) res);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAodTarget(String name) {
        for (String t : AOD_TARGETS) {
            if (t.equals(name)) return true;
        }
        return false;
    }

    private void hookAod(final ClassLoader cl) {
        hookSecureAodSuperWallpaperGate(cl, "AOD");
        // aod 设置/Provider 等自身进程里的类（若存在同样挂上，便于日志完整）
        for (String n : AOD_TARGETS) {
            try {
                Class<?> c = Xp.findClassIfExists(n, cl);
                if (c != null) installAodHook(c);
            } catch (Throwable ignored) {
            }
        }
        log("AOD hookAod done (own process)");
    }

    private static void installAodHook(final Class<?> cls) {
        final String n = cls.getName();
        synchronized (AOD_HOOKED) {
            if (AOD_HOOKED.contains(n)) return;
            AOD_HOOKED.add(n);
        }
        try {
            if ("com.miui.aod.DozeHost".equals(n)) {
                Xp.hookAllMethods(module, cls, "prepareAodViewAndShow", new Xp.Hook() {
                    @Override
                    public void after(Xp.Param param) {
                        final Object h = param.thisObject;
                        postAodCheck(h, 300, "prepare+0.3s");
                        postAodCheck(h, 1200, "prepare+1.2s");
                    }
                });
                Xp.hookAllMethods(module, cls, "onCommand", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        try {
                            log("AOD DozeHost.onCommand " + param.args[0] + " " + (param.args.length > 1 ? param.args[1] : ""));
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("SYSUI hooked DozeHost cl=" + cls.getClassLoader());
            } else if ("com.miui.aod.AODUpdatePositionController".equals(n)) {
                Xp.hookAllMethods(module, cls, "onSuperWallpaperPositionEvent", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        try {
                            Object ev = param.args[0];
                            int pos = Xp.getIntField(ev, "position");
                            Object host = Xp.getObjectField(param.thisObject, "mHost");
                            boolean dozing = Xp.getBooleanField(host, "mDozingRequested");
                            int h = ((Context) Xp.getObjectField(param.thisObject, "mContext"))
                                    .getResources().getDisplayMetrics().heightPixels;
                            log("AOD positionEvent pos=" + pos + " screenH=" + h + " dozing=" + dozing);
                            if (pos <= 0) {
                                int fixed = h / 2;
                                param.args[0] = Xp.newInstance(ev.getClass(), fixed);
                                log("AOD positionEvent clamp " + pos + " -> " + fixed);
                            }
                        } catch (Throwable t) {
                            log("AOD positionEvent hook err: " + t);
                        }
                    }
                });
                log("SYSUI hooked AODUpdatePositionController cl=" + cls.getClassLoader());
            } else if ("com.miui.aod.superwallpaper.SuperWallpaperReceiver".equals(n)) {
                Xp.hookAllMethods(module, cls, "onReceive", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        try {
                            Intent it = (Intent) param.args[1];
                            String a = it == null ? "null" : it.getAction();
                            if ("com.miui.miwallpaper.aod_init_positon".equals(a)) {
                                log("AOD onReceive aod_init_positon position=" + it.getIntExtra("aod_position", -1));
                            } else {
                                log("AOD onReceive action=" + a);
                            }
                        } catch (Throwable t) {
                            log("AOD onReceive log err: " + t);
                        }
                    }
                });
                log("SYSUI hooked SuperWallpaperReceiver cl=" + cls.getClassLoader());
            } else if ("com.miui.aod.AODView".equals(n)) {
                Xp.hookAllMethods(module, cls, "makeNormalPanel", new Xp.Hook() {
                    @Override
                    public void after(Xp.Param param) {
                        try {
                            Object sw = Xp.getObjectField(param.thisObject, "mStyleInfo");
                            log("AOD AODView.makeNormalPanel style=" + (sw == null ? "null" : sw.getClass().getSimpleName())
                                    + " mode=" + Xp.getIntField(param.thisObject, "mMode"));
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("SYSUI hooked AODView cl=" + cls.getClassLoader());
            } else if ("com.miui.aod.Utils".equals(n)) {
                // 全屏 AOD 支持门：锁屏被超级壁纸占用后 full_screen_aod_support 可能被写成 0，
                // 导致「息屏样式 - 和锁屏样式一致」被禁用/拒绝。这里让支持判断恒为 true。
                Xp.hookAllMethods(module, cls, "isFullAodSupport", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        param.setResult(true);
                    }
                });
                log("SYSUI hooked com.miui.aod.Utils.isFullAodSupport -> true");
            } else if ("com.miui.aod.doze.DozeServicePluginImpl".equals(n)) {
                Xp.hookAllMethods(module, cls, "onDreamingStarted", new Xp.Hook() {
                    @Override
                    public void before(Xp.Param param) {
                        log("AOD plugin onDreamingStarted args=" + (param.args == null ? 0 : param.args.length));
                        try {
                            ensureAodHooksFromPlugin(param.thisObject, "dreaming");
                            scheduleClearSuperWallpaperAod("dreaming");
                            Object host = Xp.callMethod(param.thisObject, "getHost");
                            if (host != null) {
                                postAodCheck(host, 900, "dream+0.9s");
                                postAodCheck(host, 1500, "dream+1.5s");
                                postAodCheck(host, 2400, "dream+2.4s");
                            }
                        } catch (Throwable t) {
                            log("AOD dreaming ensure err: " + t);
                        }
                    }
                });
                log("SYSUI hooked DozeServicePluginImpl cl=" + cls.getClassLoader());
            }
        } catch (Throwable t) {
            synchronized (AOD_HOOKED) {
                AOD_HOOKED.remove(n);
            }
            log("AOD install (" + n + ") failed: " + Log.getStackTraceString(t));
        }
    }

    /**
     * 进入息屏时由 DozeServicePluginImpl.onDreamingStarted 调用：插件类（DozeHost/AODView/位置控制器等）
     * 是由 MIUIAod 插件的 ClassLoader 懒加载的，模块启动时还拿不到它们，ClassLoader.loadClass 钩子也
     * 拦不全，所以这里直接在插件实例所在 ClassLoader 里显式加载并安装钩子，保证在 AODView 创建前就位。
     */
    private static void ensureAodHooksFromPlugin(final Object plugin, final String where) {
        try {
            final ClassLoader cl = plugin.getClass().getClassLoader();
            for (String n : AOD_TARGETS) {
                try {
                    Class<?> c = Xp.findClassIfExists(n, cl);
                    if (c == null) c = Class.forName(n, false, cl);
                    if (c != null) installAodHook(c);
                } catch (Throwable t) {
                    log("AOD ensure[" + where + "] " + n + " err: " + t);
                }
            }
            log("AOD ensure[" + where + "] done hooked=" + AOD_HOOKED.size());
        } catch (Throwable t) {
            log("AOD ensure[" + where + "] failed: " + Log.getStackTraceString(t));
        }
    }

    private static void postAodCheck(final Object host, long delayMs, final String where) {
        try {
            new Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        boolean needWall = Xp.getBooleanField(host, "mNeedShowWallpaper");
                        boolean pending = Xp.getBooleanField(host, "mPendingContainerVisible");
                        boolean dozing = Xp.getBooleanField(host, "mDozingRequested");
                        boolean aodVisible = Xp.getBooleanField(host, "mIsAodVisible");
                        View container = (View) Xp.getObjectField(host, "mContainer");
                        View aodView = (View) Xp.getObjectField(host, "mAODView");
                        log("AOD state[" + where + "] needShowWallpaper=" + needWall + " pending=" + pending
                                + " dozing=" + dozing + " aodVisible=" + aodVisible
                                + " containerVis=" + (container == null ? "null" : container.getVisibility())
                                + " aodVis=" + (aodView == null ? "null" : (aodView.getVisibility() + "/alpha=" + aodView.getAlpha())));
                        if (needWall && dozing && aodVisible && container != null) {
                            boolean fixed = false;
                            if (pending || container.getVisibility() != View.VISIBLE) {
                                Xp.callMethod(host, "resetPendingVisible");
                                container.setVisibility(View.VISIBLE);
                                container.setAlpha(1f);
                                fixed = true;
                            }
                            // 粘性 PositionEvent(0) 会把时钟容器上移半屏高，若仍残留这种大偏移则复位
                            int screenH = container.getContext().getResources().getDisplayMetrics().heightPixels;
                            float ty = container.getTranslationY();
                            float tx = container.getTranslationX();
                            if (ty < -screenH / 4f || ty > screenH / 4f) {
                                container.setTranslationY(0f);
                                fixed = true;
                                log("AOD fallback[" + where + "]: reset container translationY " + ty + " -> 0");
                            }
                            if (Math.abs(tx) > screenH / 3f) {
                                container.setTranslationX(0f);
                                fixed = true;
                            }
                            if (fixed && aodView != null) {
                                try {
                                    Xp.callMethod(aodView, "updateClockViewVisible");
                                } catch (Throwable ignored) {
                                }
                            }
                            if (fixed) {
                                log("AOD fallback[" + where + "]: forced clock container visible");
                            }
                        }
                    } catch (Throwable t) {
                        log("AOD state check err: " + t);
                    }
                }
            }, delayMs);
        } catch (Throwable t) {
            log("AOD post check failed: " + t);
        }
    }

    // ================= 原生全屏 AOD：阻止超级壁纸接管 AOD =================

    /**
     * 安全设置门：任何进程把 Settings.Secure["aod_using_super_wallpaper"] 写成 1 都改成 0。
     * 该键为 1 时 com.miui.aod 会走「超级壁纸 AOD 样式」：息屏显示壁纸的 AOD 场景 +
     * 超级壁纸专用时钟布局（没有锁屏时钟/消息通知）。置 0 后 AOD 交还系统正常样式；
     * 开启「全屏 AOD / 和锁屏样式一致」时即显示锁屏画面 + 锁屏时钟 + 通知。
     */
    private void hookSecureAodSuperWallpaperGate(ClassLoader cl, final String where) {
        try {
            Xp.findAndHookMethod(module, "android.provider.Settings$Secure", cl, "putInt",
                    android.content.ContentResolver.class, String.class, int.class, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param p) {
                            if ("aod_using_super_wallpaper".equals(p.args[1])
                                    && Integer.valueOf(1).equals(p.args[2])) {
                                p.args[2] = Integer.valueOf(0);
                                log(where + ": block aod_using_super_wallpaper 1 -> 0");
                            }
                        }
                    });
            log(where + ": hooked Settings.Secure.putInt(aod_using_super_wallpaper gate)");
        } catch (Throwable t) {
            log(where + ": hook Settings.Secure.putInt failed: " + t);
        }
        try {
            Xp.findAndHookMethod(module, "android.provider.Settings$Secure", cl, "putIntForUser",
                    android.content.ContentResolver.class, String.class, int.class, int.class, new Xp.Hook() {
                        @Override
                        public void before(Xp.Param p) {
                            if ("aod_using_super_wallpaper".equals(p.args[1])
                                    && Integer.valueOf(1).equals(p.args[2])) {
                                p.args[2] = Integer.valueOf(0);
                                log(where + ": block aod_using_super_wallpaper(forUser) 1 -> 0");
                            }
                        }
                    });
        } catch (Throwable t) {
            log(where + ": hook Settings.Secure.putIntForUser skipped: " + t);
        }
    }

    /** 直接吞掉某个方法（before 里 setResult(null)，原方法不执行）；找不到方法只记日志。 */
    private void hookBlockedVoid(ClassLoader cl, String className, String methodName, final String tag,
                                 Class<?>... parameterTypes) {
        try {
            Object[] args = new Object[parameterTypes.length + 1];
            System.arraycopy(parameterTypes, 0, args, 0, parameterTypes.length);
            args[parameterTypes.length] = new Xp.Hook() {
                @Override
                public void before(Xp.Param p) {
                    log(tag + " blocked");
                    p.setResult(null);
                }
            };
            Xp.findAndHookMethod(module, className, cl, methodName, args);
            log(tag + " hooked");
        } catch (Throwable t) {
            log(tag + " hook skipped: " + t);
        }
    }

    private static Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void scheduleClearSuperWallpaperAod(final String where) {
        try {
            Handler h = new Handler(android.os.Looper.getMainLooper());
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    clearSuperWallpaperAod(where + "+0.3s");
                }
            }, 300L);
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    clearSuperWallpaperAod(where + "+3s");
                }
            }, 3000L);
        } catch (Throwable t) {
            log("AOD clear schedule(" + where + ") failed: " + t);
        }
    }

    /** 把已残留的 aod_using_super_wallpaper=1 清零（需 WRITE_SECURE_SETTINGS；SystemUI 等系统进程可写）。 */
    private static void clearSuperWallpaperAod(String where) {
        try {
            Context c = appContext();
            if (c == null) {
                log("AOD clear(" + where + "): appContext=null");
                return;
            }
            int v = Settings.Secure.getInt(c.getContentResolver(), "aod_using_super_wallpaper", 0);
            if (v != 0) {
                boolean ok = Settings.Secure.putInt(c.getContentResolver(), "aod_using_super_wallpaper", 0);
                log("AOD clear(" + where + "): aod_using_super_wallpaper " + v + " -> 0 ok=" + ok);
            } else {
                log("AOD clear(" + where + "): aod_using_super_wallpaper already 0");
            }
        } catch (Throwable t) {
            log("AOD clear(" + where + ") err: " + t);
        }
    }

    private static void log(String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
        try {
            Xp.xlog(module, TAG + ": " + msg);
        } catch (Throwable ignored) {
        }
    }
}
