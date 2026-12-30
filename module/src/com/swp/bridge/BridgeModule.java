package com.swp.bridge;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 「自定义超级壁纸」接入模块的 libxposed API 102 入口。
 *
 * <p>原 SwpBridge 模块用 legacy Xposed API 82（assets/xposed_init + IXposedHookLoadPackage），
 * 并入 Hyper幕启 后改用与 com.qtanim.module.Main / SystemUIUnlockModule 相同的
 * modern libxposed 入口：由 META-INF/xposed/java_init.list 发现，按包名分发到
 * {@link BridgeEntry#handle}。
 *
 * <p>作用域（见 META-INF/xposed/scope.list）：
 * com.android.thememanager、com.miui.miwallpaper、com.miui.aod、
 * com.android.systemui、com.swp.starfall.scene、android（system_server）。
 */
public class BridgeModule extends XposedModule {

    private static final String TAG = "SWP-BRIDGE";

    private static final String TM = "com.android.thememanager";
    private static final String WP = "com.miui.miwallpaper";
    private static final String AOD = "com.miui.aod";
    private static final String SYSUI = "com.android.systemui";
    private static final String SCENE = "com.swp.starfall.scene";
    private static final String ANDROID = "android";

    /** 本进程是否已安装过 hook（防 onSystemServerStarting / onPackageReady 重复触发）。 */
    private static volatile boolean sHandled = false;

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (!(TM.equals(pkg) || WP.equals(pkg) || AOD.equals(pkg) || SYSUI.equals(pkg) || SCENE.equals(pkg))) {
            return;
        }
        handleOnce(pkg, param.getDefaultClassLoader());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        handleOnce(ANDROID, param.getClassLoader());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        // 兜底：部分框架只在 packageReady 阶段才回调 android 包
        if (ANDROID.equals(param.getPackageName())) {
            handleOnce(ANDROID, param.getClassLoader());
        }
    }

    private void handleOnce(String pkg, ClassLoader cl) {
        if (sHandled) {
            return;
        }
        sHandled = true;
        try {
            BridgeEntry.handle(this, pkg, cl);
        } catch (Throwable t) {
            try {
                Log.e(TAG, "BridgeEntry.handle(" + pkg + ") failed", t);
            } catch (Throwable ignored) {
            }
        }
    }
}
