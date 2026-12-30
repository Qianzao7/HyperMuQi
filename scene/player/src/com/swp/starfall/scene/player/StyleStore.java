package com.swp.starfall.scene.player;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 样式包存储（设备加密存储 / device-protected，两个进程都可访问，direct boot 下也可读）：
 *   files/styles/<id>/scene.json + img/* + preview.jpg + manifest.json
 *   files/styles/builtin/ 内置样式（从 assets/starfall 释放）
 *   files/selected_style.txt 当前选中的样式 id
 */
public final class StyleStore {
    private static final String TAG = "StarfallStyle";
    public static final String BUILTIN = "builtin";
    private static final String SELECTED = "selected_style.txt";
    private static final String SPEED = "anim_speed.txt";
    /** 动画速度倍率范围（1.0 = 样式原始速度）。 */
    public static final float SPEED_MIN = 0.4f;
    public static final float SPEED_MAX = 2.4f;

    private StyleStore() {
    }

    public static Context storage(Context c) {
        try {
            Context dp = c.createDeviceProtectedStorageContext();
            if (dp != null) return dp;
        } catch (Throwable ignored) {
        }
        return c;
    }

    public static File filesDir(Context c) {
        return storage(c).getFilesDir();
    }

    public static File stylesDir(Context c) {
        File d = new File(filesDir(c), "styles");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File styleDir(Context c, String id) {
        return new File(stylesDir(c), id);
    }

    public static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9_]{1,32}")
                && !"import".equals(id) && !"preview".equals(id);
    }

    public static String getSelectedId(Context c) {
        try {
            File f = new File(filesDir(c), SELECTED);
            if (f.isFile()) {
                String s = new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8).trim();
                if (validId(s)) return s;
            }
        } catch (Throwable ignored) {
        }
        return BUILTIN;
    }

    public static void setSelectedId(Context c, String id) {
        try {
            File f = new File(filesDir(c), SELECTED);
            try (OutputStream os = new FileOutputStream(f)) {
                os.write(id.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            Log.w(TAG, "setSelectedId failed", t);
        }
    }

    public static float getAnimSpeed(Context c) {
        try {
            File f = new File(filesDir(c), SPEED);
            if (f.isFile()) {
                float v = Float.parseFloat(new String(readAll(new FileInputStream(f)),
                        StandardCharsets.UTF_8).trim());
                if (v >= SPEED_MIN && v <= SPEED_MAX) return v;
            }
        } catch (Throwable ignored) {
        }
        return 1.0f;
    }

    public static void setAnimSpeed(Context c, float v) {
        try {
            if (v < SPEED_MIN) v = SPEED_MIN;
            if (v > SPEED_MAX) v = SPEED_MAX;
            File f = new File(filesDir(c), SPEED);
            try (OutputStream os = new FileOutputStream(f)) {
                os.write(String.valueOf(v).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            Log.w(TAG, "setAnimSpeed failed", t);
        }
    }

    public static File findSceneDir(Context c, String id) {
        if (!validId(id)) return null;
        try {
            File d = styleDir(c, id);
            if (new File(d, "scene.json").isFile()) return d;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 把内置 assets/starfall 释放到 files/styles/builtin；App 升级后版本变化会重新释放。 */
    public static void ensureBuiltin(Context c) {
        try {
            Context st = storage(c);
            File dst = styleDir(c, BUILTIN);
            int current = 0;
            try {
                PackageInfo pi = st.getPackageManager().getPackageInfo(st.getPackageName(), 0);
                current = (int) (pi.getLongVersionCode() & 0x7fffffffL);
            } catch (Throwable ignored) {
            }
            File ver = new File(dst, ".builtin_version");
            boolean ok = new File(dst, "scene.json").isFile()
                    && new File(dst, "manifest.json").isFile()
                    && new File(dst, "preview.jpg").isFile();
            if (ok && ver.isFile()) {
                try {
                    String v = new String(readAll(new FileInputStream(ver)), StandardCharsets.UTF_8).trim();
                    if (!String.valueOf(current).equals(v)) ok = false;
                } catch (Throwable ignored) {
                }
            } else {
                ok = false;
            }
            if (ok) return;
            deleteRecursive(dst);
            if (!dst.mkdirs() && !dst.isDirectory()) return;
            copyAssetDir(st, "starfall", dst);
            if (!new File(dst, "scene.json").isFile() || !new File(dst, "manifest.json").isFile()) {
                Log.w(TAG, "builtin extract incomplete at " + dst);
                return;
            }
            try (OutputStream os = new FileOutputStream(ver)) {
                os.write(String.valueOf(current).getBytes(StandardCharsets.UTF_8));
            }
            Log.i(TAG, "builtin style extracted -> " + dst);
        } catch (Throwable t) {
            Log.w(TAG, "ensureBuiltin failed", t);
        }
    }

    /** 递归释放 assets 目录到 dstDir（文件写入 dstDir/<文件名>，目录建子目录）。 */
    private static void copyAssetDir(Context c, String assetPath, File dstDir) throws Exception {
        String[] list = c.getAssets().list(assetPath);
        if (list == null || list.length == 0) {
            copyAssetFile(c, assetPath, new File(dstDir, new File(assetPath).getName()));
            return;
        }
        if (!dstDir.exists() && !dstDir.mkdirs()) {
            throw new Exception("mkdir failed " + dstDir);
        }
        for (String name : list) {
            String child = assetPath + "/" + name;
            String[] sub = c.getAssets().list(child);
            if (sub != null && sub.length > 0) {
                File subDir = new File(dstDir, name);
                if (!subDir.exists() && !subDir.mkdirs()) throw new Exception("mkdir failed " + subDir);
                copyAssetDir(c, child, subDir);
            } else {
                copyAssetFile(c, child, new File(dstDir, name));
            }
        }
    }

    private static void copyAssetFile(Context c, String assetPath, File out) throws Exception {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = c.getAssets().open(assetPath);
             OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
        }
    }

    public static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) {
                for (File c : cs) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
